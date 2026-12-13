"""Windows 1.21.11 smoke: saved biome/NBT freshness across oversized MCA reads.

From the repo root (Python 3.12+):
  python -B native/tests/region_side_cache_refresh_test.py DLL SHA256 build/tmp/region-side-cache-refresh-r25-RUN

Use a new output directory for each pinned DLL. No cache internals or timing
thresholds are used: this checks wire correctness, not cache residency or speed.
"""

import argparse
import ctypes as c
import hashlib
import json
import os
from pathlib import Path
import struct
import zlib

from region_packet_route_bench import BIOMES, LARGE_SECTOR, SECTOR, bind, sha, string, tag


POINTS = ((30, 0), (31, 0), (32, 0))  # two in r.0.0, one in r.1.0
A, B, C = POINTS
REGIONS = ((A, B), (C,))
ROUTE = (A, B, A, C, B, C, A, B, C)
FIXED_MTIME_NS = 1_700_000_000_000_000_000
PLAIN = (BIOMES[0], None)


def side_values(version, flip):
    return {point: (BIOMES[(i + flip) % 2], f'cache-{version}-{point[0]}')
            for i, point in enumerate(POINTS)}


def record(point, side):
    x, z = point
    biome, marker = side
    section = (tag(1, 'Y', b'\0') +
               tag(10, 'block_states', tag(9, 'palette', struct.pack('>BI', 10, 1) +
                   tag(8, 'Name', string('minecraft:stone')) + b'\0') + b'\0') +
               tag(10, 'biomes', tag(9, 'palette', struct.pack('>BI', 8, 1) +
                   string(biome)) + b'\0') + b'\0')
    root = tag(9, 'sections', struct.pack('>BI', 10, 1) + section)
    if marker is not None:
        entity = (tag(8, 'id', string('minecraft:chest')) +
                  tag(3, 'x', struct.pack('>i', x * 16)) +
                  tag(3, 'y', struct.pack('>i', 1)) +
                  tag(3, 'z', struct.pack('>i', z * 16)) +
                  tag(8, 'CustomName', string(marker)) + b'\0')
        root += tag(9, 'block_entities', struct.pack('>BI', 10, 1) + entity)
    packed = zlib.compress(tag(10, '', root + b'\0'))
    block = struct.pack('>IB', len(packed) + 1, 2) + packed
    assert len(block) <= SECTOR
    return block.ljust(SECTOR, b'\0')


def write_region(path, points, sides, first_sector, omitted=()):
    header = bytearray(2 * SECTOR)
    sectors = []
    for i, point in enumerate(points):
        if point in omitted:
            # Unallocated slot in an otherwise ordinary region, not malformed NBT.
            sectors.append(bytes(SECTOR))
            continue
        x, z = point
        slot = (z & 31) * 32 + (x & 31)
        struct.pack_into('>I', header, slot * 4, ((first_sector + i) << 8) | 1)
        sectors.append(record(point, sides[point]))
    with path.open('xb') as f:
        f.write(header)
        f.seek(first_sector * SECTOR)
        f.write(b''.join(sectors))
    os.utime(path, ns=(FIXED_MTIME_NS, FIXED_MTIME_NS))
    size = path.stat().st_size
    assert size == (first_sector + len(points)) * SECTOR
    assert (size > 32 * 1024 * 1024) == (first_sector == LARGE_SECTOR)


def fixture(root, sides, first_sector):
    root.mkdir()
    for rx, points in enumerate(REGIONS):
        write_region(root / f'r.{rx}.0.mca', points, sides, first_sector)


def move_fixture(src, dst):
    # Moves are only between files in the same freshly created fixture directory.
    assert src.is_absolute() and dst.is_absolute() and src.parent == dst.parent
    assert src.resolve() == src and dst.resolve() == dst
    src.replace(dst)


def file_id(stat):
    return stat.st_dev, stat.st_ino


def same_size_and_mtime(before, after):
    assert (after.st_size, after.st_mtime_ns) == (before.st_size, before.st_mtime_ns)


def replace_region(path, points, sides, omitted=()):
    stage = path.with_suffix('.stage')
    before = path.stat()
    write_region(stage, points, sides, LARGE_SECTOR, omitted)
    os.utime(stage, ns=(before.st_atime_ns, before.st_mtime_ns))
    same_size_and_mtime(before, stage.stat())
    move_fixture(stage, path)
    after = path.stat()
    same_size_and_mtime(before, after)
    assert file_id(before) != file_id(after), 'expected atomic replacement with a different file ID'
    return {'size_bytes': after.st_size, 'mtime_ns': after.st_mtime_ns, 'file_id_changed': True}


def rewrite_last_region(path, side):
    before = path.stat()
    with path.open('r+b') as f:
        f.seek(LARGE_SECTOR * SECTOR)  # C is the only record in this file.
        f.write(record(C, side))
    os.utime(path, ns=(before.st_atime_ns, before.st_mtime_ns))
    after = path.stat()
    same_size_and_mtime(before, after)
    assert file_id(before) == file_id(after), 'expected in-place rewrite of the same file ID'
    return {'size_bytes': after.st_size, 'mtime_ns': after.st_mtime_ns, 'file_id_changed': False}


def smoke(dll_path, digest, out):
    actual = sha(dll_path)
    assert actual == digest, f'DLL SHA-256 mismatch: expected {digest}, observed {actual}'
    out.mkdir()  # Refuse to reuse any old output or mutate a pre-existing world.
    versions = {'initial': side_values('initial', 0), 'changed': side_values('changed', 1),
                'fallback': dict.fromkeys(POINTS, PLAIN), 'restored': side_values('restored', 0),
                'alternate': side_values('alternate', 1)}
    primary = out / 'primary'
    alternate = out / 'alternate'
    fixture(primary, versions['initial'], LARGE_SECTOR)
    fixture(alternate, versions['alternate'], LARGE_SECTOR)
    r0, r1 = (primary / f'r.{rx}.0.mca' for rx in range(2))

    dll = c.CDLL(str(dll_path))
    create = bind(dll, 'mc_store_create', c.c_void_p)
    destroy = bind(dll, 'mc_store_destroy', None, c.c_void_p)
    load = bind(dll, 'mc_store_load_region', c.c_int, c.c_void_p, c.c_char_p,
                c.c_int, c.c_int, c.c_int, c.c_int, c.c_void_p)
    encode = bind(dll, 'mc_net_encode_chunk_data', c.c_int, c.c_void_p, c.c_int, c.c_int,
                  c.c_void_p, c.c_size_t, c.POINTER(c.c_size_t))
    store = create()
    assert store, 'mc_store_create failed'
    buf = c.create_string_buffer(393216)
    n = c.c_size_t()
    reference = {}
    stages = {}

    def load_world(world):
        rc = load(store, os.fsencode(world), 30, 0, 33, 1, None)
        assert rc == 0, (world, rc)

    def frame(point):
        rc = encode(store, *point, buf, len(buf), c.byref(n))
        assert rc == 0 and 8 <= n.value <= len(buf), (point, rc, n.value)
        wire = buf[:n.value]
        assert struct.unpack_from('>ii', wire) == point
        return wire

    def check(stage, states):
        expected = dict(zip(POINTS, states, strict=True))
        for point in ROUTE:
            key = expected[point]
            actual = frame(point)
            target = reference[key][point]
            assert actual == target, (stage, point, key, hashlib.sha256(actual).hexdigest(),
                                      hashlib.sha256(target).hexdigest())
        stages[stage] = {'checked_frames': len(ROUTE), 'expected': {
            str(point): {'reference': key, 'sha256': hashlib.sha256(reference[key][point]).hexdigest()}
            for point, key in expected.items()}}

    try:
        # Reference encodes use ordinary compact MCAs, not the oversized cache.
        # All fixture variants, including fallback, load identical stone blocks.
        for key, sides in versions.items():
            world = out / f'ref-{key}'
            fixture(world, sides, 2)
            load_world(world)
            reference[key] = {}
            for point in POINTS:
                wire = frame(point)
                marker = sides[point][1]
                if marker is None:
                    assert b'CustomName' not in wire, (key, point)
                else:
                    assert wire.count(tag(8, 'CustomName', string(marker))) == 1, (key, point)
                reference[key][point] = wire
        for point in POINTS:
            assert len({frames[point] for frames in reference.values()}) == len(versions), point

        # Mutate only saved side data from here until the directory-switch stage.
        # All loads and encodes execute synchronously on this one Python thread.
        load_world(primary)
        check('warm', ('initial',) * 3)
        replacements = {'r0_both': replace_region(r0, REGIONS[0], versions['changed'])}
        check('replacement_same_size_mtime', ('changed', 'changed', 'initial'))
        rewrite = rewrite_last_region(r1, versions['changed'][C])
        check('rewrite_same_id_size_mtime', ('changed',) * 3)
        replacements['r0_empty_slot'] = replace_region(r0, REGIONS[0], versions['changed'], (B,))
        check('empty_slot', ('changed', 'fallback', 'changed'))
        parked = r1.with_suffix('.parked')
        move_fixture(r1, parked)
        assert not r1.exists()
        check('missing_region', ('changed', 'fallback', 'fallback'))
        replacements['r0_restored'] = replace_region(r0, REGIONS[0], versions['restored'])
        rewrite_last_region(parked, versions['restored'][C])
        move_fixture(parked, r1)
        check('restored_after_fallback', ('restored',) * 3)
        load_world(alternate)
        check('other_source_dir', ('alternate',) * 3)
        load_world(primary)
        check('back_to_primary_dir', ('restored',) * 3)
    finally:
        destroy(store)

    assert sha(dll_path) == digest, 'DLL changed during the smoke test'
    result = {'dll': str(dll_path), 'dll_sha256': digest, 'route': ROUTE,
              'replacement_metadata': replacements, 'rewrite_metadata': rewrite,
              'checked_frames': sum(stage['checked_frames'] for stage in stages.values()),
              'stages': stages}
    (out / 'summary.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    print(f"PASS {result['checked_frames']} byte-exact frames in {len(stages)} stages; DLL SHA-256 {digest}")
    print(out / 'summary.json')


def main():
    if not __debug__:
        raise SystemExit('Run without -O / PYTHONOPTIMIZE so assertions execute.')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('dll', type=Path)
    parser.add_argument('sha256')
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    out = args.output.resolve()
    own_root = Path(__file__).resolve().parents[2] / 'build' / 'tmp'
    if out.parent != own_root.resolve() or not out.name.startswith('region-side-cache-refresh-r25-'):
        parser.error('Output must be a new build/tmp/region-side-cache-refresh-r25-* directory.')
    smoke(args.dll.resolve(strict=True), args.sha256.lower(), out)


if __name__ == '__main__':
    main()
