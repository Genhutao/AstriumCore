"""Offline production storage regression test (standard library only).

Run from the repository root after building the native bridge:
    python native/tests/flat_chunk_completion.py build/native/msvc-x64-debug/mcchajian_bridge.dll

All writes go to temporary copies. The test does not start the host or a client.
"""
import ctypes as ct
import gzip
import io
import os
from pathlib import Path
import shutil
import struct
import sys
import tempfile
import zlib


FIXTURE = Path(__file__).resolve().parents[2] / 'fixtures' / 'world-20261209'


def nbt(raw):
    """Independently decode disk NBT, including metadata the store does not expose."""
    stream = io.BytesIO(raw)

    def number(fmt):
        return struct.unpack('>' + fmt, stream.read(struct.calcsize(fmt)))[0]

    def string():
        return stream.read(number('H')).decode('utf-8', errors='replace')

    def tag(kind):
        if 1 <= kind <= 6:
            return number('bhiqfd'[kind - 1])
        if kind == 7:
            return stream.read(number('i'))
        if kind == 8:
            return string()
        if kind == 9:
            child = number('B')
            return [tag(child) for _ in range(number('i'))]
        if kind == 10:
            fields = {}
            while child := number('B'):
                name = string()
                fields[name] = tag(child)
            return fields
        if kind in (11, 12):
            return [number('i' if kind == 11 else 'q') for _ in range(number('i'))]
        raise ValueError(f'Unexpected NBT tag {kind}')

    assert number('B') == 10
    string()
    return tag(10)


def region_record(region_dir, x, z):
    path = region_dir / f'r.{x >> 5}.{z >> 5}.mca'
    if not path.exists():
        return None
    data = path.read_bytes()
    entry = struct.unpack_from('>I', data, 4 * ((z & 31) * 32 + (x & 31)))[0]
    if not entry:
        return None
    off = (entry >> 8) * 4096
    size, compression = struct.unpack_from('>IB', data, off)
    return compression, data[off + 5:off + 4 + size]


def decode_record(record):
    compression, payload = record
    if compression == 1:
        return nbt(gzip.decompress(payload))
    if compression == 2:
        return nbt(zlib.decompress(payload))
    assert compression == 3
    return nbt(payload)


class SaveStats(ct.Structure):
    _fields_ = [(name, ct.c_uint64) for name in (
        'chunks_written', 'chunks_created', 'chunks_deleted', 'chunks_preserved',
        'sections_replaced', 'timestamps_updated', 'bytes_out',
    )] + [('error', ct.c_char * 256), ('code', ct.c_int32), ('reserved', ct.c_int32)]


def configure(dll_path):
    # The bridge does not start a JVM. Use the native toolchain runtime rather
    # than adding the JDK's private C++ runtime to Python's DLL search path.
    lib = ct.CDLL(str(dll_path.resolve()))
    ptr, integer, string, u32 = ct.c_void_p, ct.c_int, ct.c_char_p, ct.c_uint32
    signatures = {
        'mc_store_create': (ptr,),
        'mc_store_destroy': (None, ptr),
        'mc_store_load_region': (integer, ptr, string, integer, integer, integer, integer, ptr),
        'mc_store_load_chunk': (integer, ptr, integer, integer, ptr, ct.c_size_t),
        'mc_store_section_ptr': (ct.POINTER(ct.c_uint16), ptr, integer, integer, integer),
        'mc_store_get': (u32, ptr, integer, integer, integer),
        'mc_store_apply_silent': (integer, ptr, integer, integer, integer, u32),
        'mc_world_dirty_mark_chunk': (integer, integer, integer),
        'mc_world_dirty_clear': (None,),
        'mc_world_dirty_count': (ct.c_uint64,),
        'mc_world_dirty_flush': (integer, ptr, string, integer, ct.POINTER(SaveStats)),
        'mc_reg_find_block': (u32, string),
        'mc_reg_block_default_state': (u32, u32),
    }
    for name, (result, *args) in signatures.items():
        func = getattr(lib, name)
        func.restype, func.argtypes = result, args
    return lib


def test(lib, temp):
    world = temp / 'world'
    shutil.copytree(FIXTURE, world)
    region = world / 'region'
    region_arg = os.fsencode(region)

    def state(name):
        return lib.mc_reg_block_default_state(lib.mc_reg_find_block(name.encode()))

    def store_for(x, z):
        lib.mc_world_dirty_clear()
        store = lib.mc_store_create()
        assert store and lib.mc_store_load_region(store, region_arg, x, z, x + 1, z + 1, None) == 0
        return store

    def load(store, x, z, expected=0):
        error = ct.create_string_buffer(256)
        actual = lib.mc_store_load_chunk(store, x, z, error, len(error))
        assert actual == expected, (x, z, actual, error.value)

    def flush(store, count):
        stats = SaveStats()
        assert lib.mc_world_dirty_count() == count
        rc = lib.mc_world_dirty_flush(store, region_arg, 2, ct.byref(stats))
        assert rc == 0, (rc, stats.error)
        assert stats.chunks_written == count and lib.mc_world_dirty_count() == 0

    def section(store, x, z):
        p = lib.mc_store_section_ptr(store, x, z, 0)
        return list(p[:4096]) if p else [0] * 4096

    before = {c: region_record(region, *c) for c in ((0, 6), (1, 6), (4, 5), (0, 0), (8, 8))}
    early = decode_record(before[(0, 6)])
    assert early['Status'] == 'minecraft:biomes'
    assert early['structures'] == {'References': {}, 'starts': {}}
    assert decode_record(before[(1, 6)])['structures']['References']
    bedrock, dirt, grass, stone, cobble = map(state, ('bedrock', 'dirt', 'grass_block', 'stone', 'cobblestone'))
    layers = [bedrock, dirt, dirt, dirt, grass] + [0] * 11
    store = store_for(0, 0)
    try:
        load(store, 0, 6)
        assert section(store, 0, 6) == [value for value in layers for _ in range(256)]
        load(store, 1, 6)
        assert not any(section(store, 1, 6))
        load(store, 4, 5)
        assert section(store, 4, 5) == [value for value in layers for _ in range(256)]
        load(store, 40, 40, expected=1)  # Registry structures enabled and no saved record.
        assert lib.mc_store_apply_silent(store, 0, -59, 96, stone)
        load(store, 0, 6)
        assert lib.mc_store_get(store, 0, -59, 96) == stone
        flush(store, 1)
        completed = decode_record(region_record(region, 0, 6))
        assert completed['Status'] == 'minecraft:full'
        assert completed['isLightOn'] == 0 and 'Heightmaps' not in completed
        for key in ('structures', 'LastUpdate', 'InhabitedTime', 'DataVersion', 'PostProcessing'):
            assert completed[key] == early[key], key
        for c in ((1, 6), (4, 5), (0, 0), (8, 8)):
            assert region_record(region, *c) == before[c], c
        # Ordinary dirty saves after completion preserve all live edits.
        assert lib.mc_store_apply_silent(store, 1, -59, 96, cobble)
        assert lib.mc_world_dirty_mark_chunk(0, 6) == 0
        flush(store, 1)
    finally:
        lib.mc_store_destroy(store)

    store = store_for(0, 6)
    try:
        assert lib.mc_world_dirty_count() == 0
        assert lib.mc_store_get(store, 0, -59, 96) == stone
        assert lib.mc_store_get(store, 1, -59, 96) == cobble
    finally:
        lib.mc_store_destroy(store)
    print('PASS frozen chunk completion, round-trip and neighboring source records')

    # Restore the partial records to test preload, then change the actual
    # level.dat options to disable structures and replace the top layer.
    shutil.copy2(FIXTURE / 'region' / 'r.0.0.mca', region / 'r.0.0.mca')
    level = world / 'level.dat'
    raw = gzip.decompress(level.read_bytes())
    flag = b'\x01\x00\x11generate_features\x01'
    grass_tag = b'\x00\x15minecraft:grass_block'
    assert raw.count(flag) == 1 and raw.count(grass_tag) == 1
    raw = raw.replace(flag, flag[:-1] + b'\x00').replace(grass_tag, b'\x00\x0fminecraft:stone')
    level.write_bytes(gzip.compress(raw))

    # Coordinates in the existing r.0.0.mca, well beyond saved terrain.
    assert region_record(region, 31, 31) is None
    assert region_record(region, 30, 31) is None
    with (region / 'r.0.0.mca').open('r+b') as f:
        f.seek(4 * (31 * 32 + 30))
        f.write(b'\0\0\0\1')  # malformed location is not an empty slot
    store = store_for(0, 6)
    try:
        assert lib.mc_store_get(store, 0, -60, 96) == stone
        load(store, 30, 31, expected=2)
        # Restore the malformed test slot before flushing the region.
        with (region / 'r.0.0.mca').open('r+b') as f:
            f.seek(4 * (31 * 32 + 30))
            f.write(b'\0' * 4)
        load(store, 31, 31)
        load(store, 40, 40)
        assert lib.mc_store_get(store, 496, -60, 496) == stone
        assert lib.mc_store_get(store, 640, -60, 640) == stone
        assert lib.mc_store_get(store, 640, -59, 640) == 0
        flush(store, 3)
        for x, z in ((31, 31), (40, 40)):
            created = decode_record(region_record(region, x, z))
            assert created['Status'] == 'minecraft:full'
            assert created['sections'][0]['biomes']['palette'] == ['minecraft:plains']
    finally:
        lib.mc_store_destroy(store)
    print('PASS level.dat layer variation, preload, missing slots and malformed location rejection')

    # Feature-enabled flat has no native completion recipe.
    feature = b'\x01\x00\x08features\x00'
    assert raw.count(feature) == 1
    level.write_bytes(gzip.compress(raw.replace(feature, feature[:-1] + b'\x01')))
    shutil.copy2(FIXTURE / 'region' / 'r.0.0.mca', region / 'r.0.0.mca')
    store = store_for(0, 6)
    try:
        assert not any(section(store, 0, 6)) and lib.mc_world_dirty_count() == 0
        load(store, 41, 41, expected=1)
        assert region_record(region, 0, 6) == before[(0, 6)]
    finally:
        lib.mc_store_destroy(store)
    print('PASS unsupported feature settings preserve the original chunk')


if __name__ == '__main__':
    if len(sys.argv) != 2:
        raise SystemExit(f'Usage: {sys.argv[0]} <native bridge DLL or shared object>')
    bridge = configure(Path(sys.argv[1]))
    with tempfile.TemporaryDirectory(prefix='r2-flat-') as directory:
        test(bridge, Path(directory))
