"""Offline saved-light regression for the production bridge, using Python stdlib only.

From the repository root after building the bridge:
    python -B native/tests/sparse_saved_light.py build/native/msvc-x64-rel/mcchajian_bridge.dll

For the archived R2 comparison, add the following arguments:
    --pregen build/tmp/traffic/flat-pregen/vanilla-poc-1/world/region
    --capture build/tmp/traffic/round5/paper/capture/conn01/capture.jsonl
    --capture build/tmp/traffic/round1/bukkit/capture/conn01/capture.jsonl
"""
import argparse
import ctypes as ct
import io
import json
import os
from pathlib import Path
import struct
import tempfile
import zlib

from flat_chunk_completion import FIXTURE, decode_record, region_record

SECTION_BYTES = 2048
SKY = bytes(range(256)) * 8
BLOCK = bytes(reversed(range(256))) * 8
ZERO = bytes(SECTION_BYTES)


def nbt_string(value):
    value = value.encode('ascii')
    return struct.pack('>H', len(value)) + value


def named(kind, name, value):
    return bytes([kind]) + nbt_string(name) + value


def array(name, value):
    return named(7, name, struct.pack('>i', len(value)) + value)


def section(y, *tags):
    return named(1, 'Y', struct.pack('b', y)) + b''.join(tags) + b'\0'


def write_region(path, sections, **overrides):
    metadata = {
        'DataVersion': (3, struct.pack('>i', 4671)),
        'Status': (8, nbt_string('minecraft:full')),
        'isLightOn': (1, b'\x01'),
        'xPos': (3, bytes(4)),
        'zPos': (3, bytes(4)),
        'yPos': (3, struct.pack('>i', -4)),
    }
    metadata.update(overrides)
    fields = b''.join(named(value[0], name, value[1]) for name, value in metadata.items()
                      if value is not None)
    fields += named(9, 'sections', bytes([10]) + struct.pack('>i', len(sections)) + b''.join(sections))
    payload = b'\x02' + zlib.compress(named(10, '', fields + b'\0'))
    record = struct.pack('>I', len(payload)) + payload
    count = (len(record) + 4095) // 4096
    path.write_bytes(struct.pack('>I', (2 << 8) | count) + bytes(8188)
                     + record.ljust(count * 4096, b'\0'))


def configure(path):
    lib = ct.CDLL(str(path.resolve()))
    ptr, i, u, size = ct.c_void_p, ct.c_int, ct.c_uint32, ct.c_size_t
    signatures = {
        'create': (ptr,), 'destroy': (None, ptr), 'reset': (None, ptr),
        'load_region': (i, ptr, ct.c_char_p, i, i),
        'saved_authoritative': (i, ptr), 'has_data': (i, ptr),
        'sky_mask': (u, ptr), 'block_mask': (u, ptr),
        'sky': (ptr, ptr, i), 'block': (ptr, ptr, i),
        'set_sky': (i, ptr, i, i, i, i, i),
        'set_block': (i, ptr, i, i, i, i, i),
        'selftest': (i, ptr, size),
        'compute': (i, ptr, ptr, i, i),
    }
    signatures = {'mc_light_' + name: signature for name, signature in signatures.items()}
    signatures.update({
        'mc_store_create': (ptr,),
        'mc_store_destroy': (None, ptr),
        'mc_store_load_region': (i, ptr, ct.c_char_p, i, i, i, i, ptr),
        'mc_net_encode_chunk_data_light': (i, ptr, ptr, i, i, ptr, size, ct.POINTER(size)),
    })
    for name, (restype, *argtypes) in signatures.items():
        fn = getattr(lib, name)
        fn.restype, fn.argtypes = restype, argtypes
    return lib


def encoded_light(lib, light, x, z):
    # The encoder's null store emits air geometry, allowing this test to inspect
    # the independently supplied light payload with a known zero-entity prefix.
    encode = lib.mc_net_encode_chunk_data_light
    size = ct.c_size_t()
    assert encode(None, light, x, z, None, 0, ct.byref(size)) == -3
    buf = ct.create_string_buffer(size.value)
    assert encode(None, light, x, z, buf, len(buf), ct.byref(size)) == 0
    packet = io.BytesIO(buf.raw[:size.value])

    def varint():
        val = 0
        for shift in range(0, 35, 7):
            byte, = packet.read(1)
            val |= (byte & 127) << shift
            if byte < 128:
                return val
        raise ValueError('Malformed VarInt')

    assert struct.unpack('>ii', packet.read(8)) == (x, z)
    for _ in range(varint()):
        varint()  # Heightmap type.
        packet.read(8 * varint())
    packet.read(varint())  # Section payload.
    assert varint() == 0  # Block entity count.
    masks = tuple(int.from_bytes(packet.read(8 * varint()), 'big') for _ in range(4))
    layers = tuple([packet.read(varint()) for _ in range(varint())] for _ in range(2))
    assert packet.read() == b''
    return masks, layers


def verify(lib, light, region, x, z, authoritative):
    disk = decode_record(region_record(region, x, z))
    assert lib.mc_light_load_region(light, os.fsencode(region), x, z) == 0
    assert lib.mc_light_saved_authoritative(light) == authoritative, (region, x, z)
    layers = []
    for kind in ('sky', 'block'):
        name = kind.title() + 'Light'
        stored = {s['Y'] + 5: s[name] for s in disk['sections'] if name in s}
        assert getattr(lib, 'mc_light_' + kind + '_mask')(light) == sum(1 << idx for idx in stored)
        for idx in range(26):
            ptr = getattr(lib, 'mc_light_' + kind)(light, idx)
            actual = ct.string_at(ptr, SECTION_BYTES) if ptr else None
            assert actual == stored.get(idx), (kind, idx)
        layers.append(stored)
    return layers


def verify_synthetic(lib, light):
    # Write sections out of order and retain explicit zero versus absent layers.
    sections = [section(1, array('BlockLight', BLOCK)), section(-4, array('SkyLight', SKY)),
                section(-5, array('SkyLight', ZERO)), section(-3, array('SkyLight', b'\xff' * SECTION_BYTES))]
    with tempfile.TemporaryDirectory(prefix='sparse-saved-light-') as tmp:
        region = Path(tmp)
        path = region / 'r.0.0.mca'
        write_region(path, sections)
        verify(lib, light, region, 0, 0, 1)
        assert encoded_light(lib, light, 0, 0) == ((6, 64, 1, 0), ([SKY, b'\xff' * SECTION_BYTES], [BLOCK]))
        for setter in (lib.mc_light_set_sky, lib.mc_light_set_block):
            verify(lib, light, region, 0, 0, 1)
            assert setter(light, 1, 0, 0, 0, 0) == 0
            assert lib.mc_light_saved_authoritative(light) == 0
        verify(lib, light, region, 0, 0, 1)
        lib.mc_light_reset(light)
        assert lib.mc_light_saved_authoritative(light) == lib.mc_light_has_data(light) == 0
        verify(lib, light, region, 0, 0, 1)
        assert lib.mc_light_load_region(light, os.fsencode(region), 0, 1) == -2
        assert lib.mc_light_saved_authoritative(light) == lib.mc_light_has_data(light) == 0
        for override in (
            {'isLightOn': (1, b'\0')}, {'isLightOn': None}, {'isLightOn': (3, struct.pack('>i', 1))},
            {'DataVersion': (3, struct.pack('>i', 4670))}, {'DataVersion': None},
            {'Status': (8, nbt_string('minecraft:light'))}, {'Status': None},
            {'xPos': (3, struct.pack('>i', 1))}, {'yPos': (3, struct.pack('>i', 0))},
            {'starlight.light_version': (3, struct.pack('>i', 10))},
        ):
            write_region(path, sections, **override)
            verify(lib, light, region, 0, 0, 0)
        for invalid_sections in (
            [section(-4)], sections + [section(1)], sections + [section(21, array('BlockLight', BLOCK))],
            sections + [section(2, array('SkyLight', b'\xff'))],
        ):
            write_region(path, invalid_sections)
            assert lib.mc_light_load_region(light, os.fsencode(region), 0, 0) == 0
            assert lib.mc_light_saved_authoritative(light) == 0
        verify(lib, light, FIXTURE / 'region', 3, 3, 0)
    store = lib.mc_store_create()
    assert store
    try:
        region = FIXTURE / 'region'
        assert lib.mc_store_load_region(store, os.fsencode(region), 3, 3, 4, 4, None) == 0
        assert lib.mc_light_compute(light, store, 3, 3) == 0
        assert lib.mc_light_saved_authoritative(light) == 0
        assert lib.mc_light_sky_mask(light) == lib.mc_light_block_mask(light) == (1 << 26) - 1
        (sky, block, empty_sky, empty_block), layers = encoded_light(lib, light, 3, 3)
        assert sky & empty_sky == block & empty_block == 0
        assert sky | empty_sky == block | empty_block == (1 << 26) - 1
        assert tuple(map(len, layers)) == (sky.bit_count(), block.bit_count())
    finally:
        lib.mc_store_destroy(store)
    print('Synthetic, unlit fixture, and full-compute mask checks passed')


def verify_archive(lib, light, pregen, captures):
    x, z = 0, -2
    sky, block = verify(lib, light, pregen, x, z, 1)
    assert sorted(sky) == [1, 2] and block == {}
    masks, layers = encoded_light(lib, light, x, z)
    assert masks == (6, 0, 0, 0) and layers == ([sky[1], sky[2]], [])
    for capture in captures:
        with capture.open(encoding='utf-8') as records:
            fields = next(row['fields'] for line in records if (row := json.loads(line)).get('name') == 'map_chunk'
                          and (row['fields']['x'], row['fields']['z']) == (x, z))
        assert fields['skyLightMask'] == [6] and fields['blockLightMask'] == []
        assert layers == (list(map(bytes, fields['skyLight'])), list(map(bytes, fields['blockLight'])))
        assert fields['emptySkyLightMask'] == [1] and fields['emptyBlockLightMask'] == [7]
        print(f'{capture.parents[2].name}: archived nonempty light masks and arrays matched at ({x}, {z})')
    print(f'Mojang pregen light matched saved arrays and omitted absent layers at ({x}, {z})')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('bridge', type=Path)
    parser.add_argument('--pregen', type=Path)
    parser.add_argument('--capture', type=Path, action='append', default=[])
    args = parser.parse_args()
    if args.capture and args.pregen is None:
        parser.error('--capture requires --pregen')
    lib = configure(args.bridge)
    light = lib.mc_light_create()
    assert light
    try:
        verify_synthetic(lib, light)
        if args.pregen:
            verify_archive(lib, light, args.pregen, args.capture)
        report = ct.create_string_buffer(256)
        assert lib.mc_light_selftest(report, len(report)) == 0, report.value
        print(report.value.decode('utf-8'))
    finally:
        lib.mc_light_destroy(light)


if __name__ == '__main__':
    main()
