"""Exercise store-backed light invalidation without starting a host or a client.

Run after building the native bridge:
    python native/tests/saved_light_invalidation.py path/to/mcchajian_bridge.dll
"""
import ctypes as ct
import os
from pathlib import Path
import shutil
import struct
import sys
import tempfile
import zlib

from flat_chunk_completion import FIXTURE, SaveStats, configure, decode_record, region_record


STAMP = 123456789


def text(value):
    data = value.encode()
    return struct.pack('>H', len(data)) + data


def field(kind, key, value):
    return bytes([kind]) + text(key) + value


def integer(key, value):
    return field(3, key, struct.pack('>i', value))


def string(key, value):
    return field(8, key, text(value))


def compound(*fields):
    return b''.join(fields) + b'\0'


def compounds(key, *children):
    return field(9, key, struct.pack('>Bi', 10, len(children)) + b''.join(children))


def make_chunk(x, z, lit=True, uniform_state=None, extra=b''):
    if uniform_state is None:
        # Every packed index selects air. A matching save retains the original
        # palette order and allocation, as well as the compressed bytes.
        states = compound(compounds('palette', compound(string('Name', 'minecraft:stone')),
                                    compound(string('Name', 'minecraft:air'))),
                          field(12, 'data', struct.pack('>i', 256) + b'\x11' * 2048))
    else:
        name, properties = uniform_state
        palette = compound(string('Name', f'minecraft:{name}'),
                           field(10, 'Properties', compound(*(string(k, v) for k, v in properties))))
        states = compound(compounds('palette', palette))

    def light(name, value):
        return field(7, name, struct.pack('>i', 2048) + bytes([value]) * 2048)

    return bytes([10]) + text('') + compound(
        integer('DataVersion', 4671), integer('xPos', x), integer('zPos', z), integer('yPos', -4),
        string('Status', 'minecraft:full'), field(1, 'isLightOn', bytes([lit])),
        integer('LastUpdate', 314), string('custom', 'keep this'),
        field(10, 'Heightmaps', compound(integer('sentinel', 271))),
        compounds('sections',
                  compound(field(1, 'Y', struct.pack('>b', -5)), light('SkyLight', 255)),
                  compound(field(1, 'Y', struct.pack('>b', -4)), field(10, 'block_states', states),
                           light('SkyLight', 255), light('BlockLight', 17), integer('custom', 42)),
                  compound(field(1, 'Y', bytes([20])), light('BlockLight', 17))),
        extra,
    )


def region_path(region, x, z):
    return region / f'r.{x >> 5}.{z >> 5}.mca'


def write_world(region, coordinates, raw_records=None):
    region.mkdir()
    regions = {}
    raw_records = raw_records or {}
    for x, z, lit in coordinates:
        path = region_path(region, x, z)
        data = regions.setdefault(path, bytearray(8192))
        slot = (z & 31) * 32 + (x & 31)
        payload = raw_records.get((x, z))
        if payload is None:
            payload = b'\2' + zlib.compress(make_chunk(x, z, lit))
        assert len(payload) + 4 <= 4096
        struct.pack_into('>I', data, slot * 4, (len(data) // 4096 << 8) | 1)
        struct.pack_into('>I', data, 4096 + slot * 4, STAMP)
        data.extend(struct.pack('>I', len(payload)) + payload + bytes(4092 - len(payload)))
    for path, data in regions.items():
        path.write_bytes(data)


def timestamp(region, x, z):
    slot = (z & 31) * 32 + (x & 31)
    return struct.unpack_from('>I', region_path(region, x, z).read_bytes(), 4096 + slot * 4)[0]


def without_light(root):
    root.pop('isLightOn')
    for section in root['sections']:
        section.pop('SkyLight', None)
        section.pop('BlockLight', None)
    return root


def assert_invalidated(region, coordinate, before, blocks_changed=False):
    saved = decode_record(region_record(region, *coordinate))
    assert saved['isLightOn'] == 0, coordinate
    for section in saved['sections']:
        assert 'SkyLight' not in section and 'BlockLight' not in section, coordinate
    original = without_light(decode_record(before))
    saved = without_light(saved)
    if blocks_changed:
        saved['sections'][1].pop('block_states')
        original['sections'][1].pop('block_states')
    else:
        assert timestamp(region, *coordinate) == STAMP
    assert saved == original, coordinate


def open_store(lib, region, chunk, width=1):
    x, z = chunk
    lib.mc_world_dirty_clear()
    store = lib.mc_store_create()
    assert store and lib.mc_store_load_region(store, os.fsencode(region), x, z, x + width, z + 1, None) == 0
    return store


def flush(lib, store, region, expected=0):
    stats = SaveStats()
    rc = lib.mc_world_dirty_flush(store, os.fsencode(region), 2, ct.byref(stats))
    assert rc == expected, (rc, expected, stats.error)
    return stats


def test_retries(lib, directory):
    region = directory / 'retry'
    owner, same_region, cross_region, diagonal, untrusted = (31, 7), (30, 7), (32, 7), (32, 8), (31, 8)
    chunks = (owner, same_region, cross_region, diagonal, untrusted)
    write_world(region, [(x, z, (x, z) != untrusted) for x, z in chunks])
    before = {c: region_record(region, *c) for c in chunks}
    files = {path: path.read_bytes() for path in region.glob('*.mca')}
    store = open_store(lib, region, owner)
    try:
        assert lib.mc_world_dirty_mark_chunk(*owner) == 0
        assert flush(lib, store, region).chunks_written == 0
        assert all(path.read_bytes() == data for path, data in files.items())

        # More than one voxel from the seam, but only eight blocks from the
        # opposite chunk. The diagonal is sixteen steps away and unaffected.
        pos = (31 * 16 + 8, -61, 7 * 16 + 8)
        state = lib.mc_reg_block_default_state(lib.mc_reg_find_block(b'sea_lantern'))
        assert lib.mc_store_apply_silent(store, *pos, state)
        assert lib.mc_world_dirty_mark_chunk(*owner) == 0
        cross_dest = region_path(region, *cross_region)
        cross_fail = cross_dest.with_name(cross_dest.name + '.tmp')
        cross_fail.mkdir()
        flush(lib, store, region, expected=-2)
        assert lib.mc_world_dirty_count() == 1
        assert all(path.read_bytes() == data for path, data in files.items())
        cross_fail.rmdir()

        owner_dest = region_path(region, *owner)
        owner_fail = owner_dest.with_name(owner_dest.name + '.tmp')
        owner_fail.mkdir()
        flush(lib, store, region, expected=-2)
        assert lib.mc_world_dirty_count() == 1
        assert owner_dest.read_bytes() == files[owner_dest]
        assert_invalidated(region, cross_region, before[cross_region])
        cross_bytes = cross_dest.read_bytes()
        cross_mtime = cross_dest.stat().st_mtime_ns
        owner_fail.rmdir()

        assert flush(lib, store, region).chunks_written == 2
        assert lib.mc_world_dirty_count() == 0
        assert cross_dest.read_bytes() == cross_bytes and cross_dest.stat().st_mtime_ns == cross_mtime
        assert_invalidated(region, owner, before[owner], blocks_changed=True)
        assert_invalidated(region, same_region, before[same_region])
        for chunk in (diagonal, untrusted):
            assert region_record(region, *chunk) == before[chunk]
    finally:
        lib.mc_store_destroy(store)

    store = open_store(lib, region, owner)
    try:
        assert lib.mc_store_get(store, *pos) == state
        assert lib.mc_world_dirty_mark_chunk(*owner) == 0
        assert flush(lib, store, region).chunks_written == 0
    finally:
        lib.mc_store_destroy(store)


def test_negative_corner(lib, directory):
    region = directory / 'corner'
    owner = (-1, -1)
    neighbors = ((0, -1), (-1, 0), (0, 0))
    outside = (-2, -2)
    chunks = (owner, *neighbors, outside)
    write_world(region, [(x, z, True) for x, z in chunks])
    before = {c: region_record(region, *c) for c in chunks}
    store = open_store(lib, region, owner)
    try:
        stone = lib.mc_reg_block_default_state(lib.mc_reg_find_block(b'stone'))
        assert lib.mc_store_apply_silent(store, -1, -62, -1, stone)
        assert lib.mc_world_dirty_mark_chunk(*owner) == 0
        assert flush(lib, store, region).chunks_written == 4
        for chunk in neighbors:
            assert_invalidated(region, chunk, before[chunk])
        assert_invalidated(region, owner, before[owner], blocks_changed=True)
        assert region_record(region, *outside) == before[outside]
    finally:
        lib.mc_store_destroy(store)


def test_directional_and_unsupported(lib, directory):
    region = directory / 'directional'
    owner, reached, starlight, unsupported = (0, 0), (1, 0), (0, -1), (1, -1)
    slab = ('stone_slab', (('type', 'bottom'), ('waterlogged', 'false')))
    raw = {
        owner: b'\2' + zlib.compress(make_chunk(*owner, uniform_state=slab)),
        starlight: b'\2' + zlib.compress(make_chunk(*starlight, extra=integer('starlight.light_version', 1))),
        unsupported: b'\4' + b'unsupported compression bytes',
    }
    chunks = (owner, reached, starlight, unsupported)
    write_world(region, [(x, z, True) for x, z in chunks], raw)
    before = {c: region_record(region, *c) for c in chunks}
    store = open_store(lib, region, owner)
    try:
        lib.mc_reg_state_of.restype = ct.c_uint32
        lib.mc_reg_state_of.argtypes = (ct.c_uint32, ct.POINTER(ct.c_char_p),
                                       ct.POINTER(ct.c_char_p), ct.c_uint32)
        keys = (ct.c_char_p * 2)(b'type', b'waterlogged')
        values = (ct.c_char_p * 2)(b'top', b'false')
        slab_block = lib.mc_reg_find_block(b'stone_slab')
        top = lib.mc_reg_state_of(slab_block, keys, values, 2)
        assert top and lib.mc_store_get(store, 15, -62, 0) != top
        assert lib.mc_store_apply_silent(store, 15, -62, 0, top)
        assert lib.mc_world_dirty_mark_chunk(*owner) == 0
        assert flush(lib, store, region).chunks_written == 2
        assert_invalidated(region, owner, before[owner], blocks_changed=True)
        assert_invalidated(region, reached, before[reached])
        for chunk in (starlight, unsupported):
            assert region_record(region, *chunk) == before[chunk]
    finally:
        lib.mc_store_destroy(store)


def test_export_pending_neighbor(lib, directory):
    source, output = directory / 'source', directory / 'output'
    owner, neighbor = (0, 0), (1, 0)
    write_world(source, [(*owner, True), (*neighbor, True)])
    write_world(output, [(*owner, True)])
    source_file = region_path(source, *owner)
    original = source_file.read_bytes()
    store = open_store(lib, source, owner, width=2)
    try:
        stone = lib.mc_reg_block_default_state(lib.mc_reg_find_block(b'stone'))
        assert lib.mc_store_apply_silent(store, 15, -62, 8, stone)
        lib.mc_world_save_all.restype = ct.c_int
        lib.mc_world_save_all.argtypes = (ct.c_void_p, ct.c_char_p, ct.c_int, ct.POINTER(SaveStats))
        stats = SaveStats()
        assert lib.mc_world_save_all(store, os.fsencode(output), 2, ct.byref(stats)) == 0, stats.error
        assert stats.chunks_written == 2
        for chunk in (owner, neighbor):
            assert decode_record(region_record(output, *chunk))['isLightOn'] == 0
        assert source_file.read_bytes() == original
        output_file = region_path(output, *owner)
        saved = output_file.read_bytes()
        assert lib.mc_world_save_all(store, os.fsencode(output), 2, ct.byref(stats)) == 0, stats.error
        assert stats.chunks_written == 0 and output_file.read_bytes() == saved
    finally:
        lib.mc_store_destroy(store)


def test_flat_export_retry(lib, directory):
    source, output = directory / 'flat-source', directory / 'flat-output'
    shutil.copytree(FIXTURE, source)
    output.mkdir()
    region = source / 'region'
    owner = (0, 6)
    assert decode_record(region_record(region, *owner))['Status'] == 'minecraft:biomes'
    store = open_store(lib, region, owner)
    try:
        lib.mc_world_save_chunk.restype = ct.c_int
        lib.mc_world_save_chunk.argtypes = (ct.c_void_p, ct.c_char_p, ct.c_int, ct.c_int,
                                            ct.c_int, ct.POINTER(SaveStats))
        stats = SaveStats()
        args = (store, os.fsencode(output), *owner, 2, ct.byref(stats))
        assert lib.mc_world_save_chunk(*args) == 0, stats.error
        assert stats.chunks_written == 1
        assert decode_record(region_record(output, *owner))['Status'] == 'minecraft:full'
        assert decode_record(region_record(region, *owner))['Status'] == 'minecraft:biomes'
        assert lib.mc_world_save_chunk(*args) == 0, stats.error
        assert stats.chunks_written == 0
    finally:
        lib.mc_store_destroy(store)


if __name__ == '__main__':
    if len(sys.argv) != 2:
        raise SystemExit(f'Usage: {sys.argv[0]} <native bridge DLL or shared object>')
    bridge = configure(Path(sys.argv[1]))
    with tempfile.TemporaryDirectory(prefix='saved-light-invalidation-') as temporary:
        test_retries(bridge, Path(temporary))
        test_negative_corner(bridge, Path(temporary))
        test_directional_and_unsupported(bridge, Path(temporary))
        test_export_pending_neighbor(bridge, Path(temporary))
        test_flat_export_retry(bridge, Path(temporary))
    print('PASS durable saved-light invalidation, metadata preservation and write retries')
