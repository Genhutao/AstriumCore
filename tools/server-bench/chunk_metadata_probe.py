"""Exercise per-store saved chunk attributes, block entities and bounded region reads."""
import argparse
import concurrent.futures
import ctypes as ct
import json
import os
from pathlib import Path
import statistics
import struct
import tempfile
import time

from biome_storage_probe import compound, integer, listing, tag, text, write_palette_fixture
from worldgen_probe import Bridge, Checks, DEFAULT_DLL, FIXTURE_CANDIDATES, stage_world


class Stats(ct.Structure):
    _fields_ = [('counts', ct.c_uint64 * 3), ('error', ct.c_char * 256)]


class Entity(ct.Structure):
    _fields_ = [('name', ct.c_char * 64), ('x', ct.c_int32), ('y', ct.c_int32),
                ('z', ct.c_int32), ('items', ct.c_uint32), ('lines', ct.c_uint32)]


def configure(lib):
    p, i, u, n, s = ct.c_void_p, ct.c_int, ct.c_uint32, ct.c_uint64, ct.c_char_p
    signatures = [
        ('mc_attrs_height', i, [p, i, i]), ('mc_attrs_light_block', u, [p, i, i, i]),
        ('mc_attrs_light_sky', u, [p, i, i, i]), ('mc_be_load', i, [p, s, p]),
        ('mc_be_count', n, [p]), ('mc_be_at', i, [p, n, p]),
        ('mc_store_chunk_source', i, [p, i, i])]
    if hasattr(lib, 'mc_load_chunk_metadata'):
        signatures.append(('mc_load_chunk_metadata', i, [p, s, p, p]))
    for name, ret, args in signatures:
        fn = getattr(lib, name)
        fn.argtypes, fn.restype = args, ret


def load(lib, store, region):
    attrs, entities = Stats(), Stats()
    args = store, os.fsencode(region)
    if hasattr(lib, 'mc_load_chunk_metadata'):
        rc = lib.mc_load_chunk_metadata(*args, ct.byref(attrs), ct.byref(entities))
    else:
        rc = lib.mc_attrs_load(*args, ct.byref(attrs))
        rc |= lib.mc_be_load(*args, ct.byref(entities))
    return rc, list(attrs.counts), list(entities.counts)


def fixture_chunk(region, cx, cz, biome, height, light, kind):
    word = sum((height + 65) << (9 * i) for i in range(7))
    heights = compound('Heightmaps', tag(12, 'WORLD_SURFACE', struct.pack('>i37Q', 37, *([word] * 37))))
    section = b''.join(tag(7, key, struct.pack('>i', 2048) + bytes([value * 17]) * 2048)
                       for key, value in (('BlockLight', light), ('SkyLight', 15 - light)))
    be = (tag(8, 'id', text('minecraft:' + kind)) + integer('x', cx * 16)
          + integer('y', 7) + integer('z', cz * 16))
    if kind == 'sign':
        be += compound('front_text', listing('messages', 8, [text('line')] * 4))
    else:
        be += listing('Items', 10, [tag(8, 'id', text('minecraft:apple')) + b'\0'])
    write_palette_fixture(region, [biome], 1, cx=cx, cz=cz, section_data=section,
                          root_data=heights + listing('block_entities', 10, [be + b'\0']))


def query(lib, store, x=0, z=0):
    biome = lib.mc_attrs_biome_name(lib.mc_attrs_biome(store, x, 7, z))
    return (biome.decode() if biome else '', lib.mc_attrs_height(store, x, z),
            lib.mc_attrs_light_block(store, x, 7, z), lib.mc_attrs_light_sky(store, x, 7, z))


def entities(lib, store):
    info = Entity()
    rows = []
    for n in range(lib.mc_be_count(store)):
        if lib.mc_be_at(store, n, ct.byref(info)):
            return None
        rows.append((info.name.decode(), info.x, info.y, info.z, info.items, info.lines))
    return rows


def check_metadata(bridge, fixture, out, checks, result):
    lib = bridge.lib
    configure(lib)
    first, second = [stage_world(out / ('metadata-' + key), fixture, region_files=set(),
                                 patch_noise=True) / 'region' for key in ('a', 'b')]
    fixture_chunk(first, 0, 0, 'minecraft:badlands', 6, 2, 'chest')
    fixture_chunk(first, -33, 36, 'test:salt_marsh', 12, 9, 'sign')
    fixture_chunk(second, 0, 0, 'minecraft:river', 4, 1, 'barrel')
    center = ('minecraft:badlands', 6, 2, 13)
    far = ('test:salt_marsh', 12, 9, 6)
    other = ('minecraft:river', 4, 1, 14)
    records = [('minecraft:sign', -528, 7, 576, 0, 4), ('minecraft:chest', 0, 7, 0, 1, 0)]
    try:
        a = bridge.new_store(first, 0, 0, 1, 1)
        b = bridge.new_store(second, 0, 0, 1, 1)
        checks.check('metadata.lazy_load', bridge.load_chunk(a, -33, 36)[0] == 0)
        ar = load(lib, a, first)
        checks.check('metadata.saved_only', ar == (0, [2, 2, 2], [2, 1, 1]), ar)
        checks.check('metadata.sparse_saved', query(lib, a, -528, 576) == far, query(lib, a, -528, 576))
        checks.check('metadata.sorted_entities', entities(lib, a) == records, entities(lib, a))
        br = load(lib, b, second)
        checks.check('metadata.other_store', br == (0, [1, 1, 1], [1, 1, 0]) and query(lib, b) == other, br)
        checks.check('metadata.first_store_after_second', query(lib, a) == center, query(lib, a))
        checks.check('metadata.entity_isolation', entities(lib, a) == records and
                     entities(lib, b) == [('minecraft:barrel', 0, 7, 0, 1, 0)])
        info = Entity()
        checks.check('metadata.empty', query(lib, a, 177, -1) == ('', -1, 0, 0)
                     and not lib.mc_be_count(None) and lib.mc_be_at(None, 0, ct.byref(info)) < 0
                     and lib.mc_be_at(a, 2, ct.byref(info)) < 0)
        # Both an empty slot in a real region and a fake backup tripped the
        # old whole-directory loader. Neither is a saved record.
        generated = bridge.load_chunk(a, 1, 0)[0] == 0 and lib.mc_store_chunk_source(a, 1, 0) == 2
        checks.check('metadata.generated_slot', generated and load(lib, a, first) == ar
                     and query(lib, a, 16, 0) == ('', -1, 0, 0))
        (first / 'r.0.0.mca.bak').write_bytes((second / 'r.0.0.mca').read_bytes())
        (first / 'r.-2.1.mca.tmp').write_bytes(b'not a region')
        reload_a = load(lib, a, first)
        checks.check('metadata.ignore_backups', reload_a == ar and entities(lib, a) == records
                     and query(lib, a) == center, reload_a)
        checks.check('metadata.split_loading',
                     lib.mc_be_load(a, os.fsencode(first), None) == 0 and entities(lib, a) == records
                     and lib.mc_attrs_load(a, os.fsencode(first), None) == 0 and query(lib, a) == center)

        def read_or_reload(i):
            if i % 4 == 0:
                return all(load(lib, a, first) == ar and load(lib, b, second) == br for _ in range(10))
            return all(query(lib, a) == center and query(lib, b) == other and
                       query(lib, a, -528, 576) == far and entities(lib, a) == records for _ in range(30))

        if hasattr(lib, 'mc_load_chunk_metadata'):
            with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
                checks.check('metadata.concurrent_reload', all(pool.map(read_or_reload, range(12))))
        target = first / 'r.0.0.mca'
        data = target.read_bytes()
        # Leave the payload intact but remove the allocated sector count.
        target.write_bytes(data[:3] + b'\0' + data[4:])
        invalid = load(lib, a, first)
        checks.check('metadata.corrupt_record_rollback', invalid[0] != 0 and query(lib, a) == center
                     and entities(lib, a) == records and query(lib, b) == other, invalid)
        target.write_bytes(data)
        checks.check('metadata.recovered', load(lib, a, first) == ar)
        # Two writes on the same inode can share mtime *and* change time.
        # No sleep or cache flush: a stale successful or failed load is a bug.
        stamp = target.stat().st_mtime_ns
        bad_data = data[:3] + b'\0' + data[4:]
        errors = []
        for cycle in range(32):
            target.write_bytes(bad_data)
            os.utime(target, ns=(stamp, stamp))
            bad = load(lib, a, first)
            if (not bad[0] or query(lib, a) != center or entities(lib, a) != records
                    or query(lib, b) != other):
                errors.append((cycle, 'corrupt', bad))
            target.write_bytes(data)
            os.utime(target, ns=(stamp, stamp))
            good = load(lib, a, first)
            if good != ar or query(lib, a) != center or entities(lib, a) != records:
                errors.append((cycle, 'recovered', good))
        checks.check('metadata.rapid_rewrite', not errors, errors[:3])
        rc = lib.mc_store_load_region(a, os.fsencode(second), 0, 0, 1, 1, None)
        checks.check('metadata.store_clear', rc == 0 and query(lib, a) == ('', -1, 0, 0)
                     and not entities(lib, a) and query(lib, b) == other)
        result['metadata'] = {'counts': ar, 'reload': reload_a, 'corrupt': invalid}
    finally:
        bridge.close_stores()


def io_bytes():
    """Process read requests, including reads satisfied by the OS cache."""
    if os.name == 'nt':
        counters = (ct.c_uint64 * 6)()
        kernel = ct.windll.kernel32
        if kernel.GetProcessIoCounters(ct.c_void_p(-1), ct.byref(counters)):
            return counters[3]
    elif Path('/proc/self/io').exists():
        return int(Path('/proc/self/io').read_text().split('rchar: ')[1].split()[0])
    return 0


def bench(bridge, fixture, out, rounds, size_mb):
    lib = bridge.lib
    configure(lib)
    region = stage_world(out / 'bench', fixture, region_files=set(), patch_noise=True) / 'region'
    fixture_chunk(region, 0, 0, 'minecraft:forest', 6, 2, 'chest')
    # One very large region with a single resident slot. Another region is
    # present on disk only. Neither should be bulk-read for one saved chunk.
    fixture_chunk(region, 43, 0, 'minecraft:desert', 9, 1, 'barrel')
    for file in region.glob('*.mca'):
        with file.open('r+b') as f:
            f.truncate(size_mb * 1024**2)
    elapsed, transferred = [], []
    try:
        store = bridge.new_store(region, 0, 0, 1, 1)
        for i in range(rounds + 1):
            before = io_bytes()
            start = time.perf_counter_ns()
            counts = load(lib, store, region)
            ms = (time.perf_counter_ns() - start) / 1e6
            delta = io_bytes() - before
            if (counts != (0, [1, 1, 1], [1, 1, 0]) or
                    query(lib, store) != ('minecraft:forest', 6, 2, 13) or
                    entities(lib, store) != [('minecraft:chest', 0, 7, 0, 1, 0)]):
                raise AssertionError((counts, query(lib, store), entities(lib, store)))
            if i:
                elapsed.append(ms)
                transferred.append(delta)
    finally:
        bridge.close_stores()
    return dict(size_mib=size_mb, regions=2, resident=1, rounds=rounds, ms=elapsed,
                median_ms=statistics.median(elapsed), read_bytes=transferred,
                median_bytes=statistics.median(transferred), counts=counts)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dll', type=Path, default=DEFAULT_DLL)
    parser.add_argument('--world-dir', '--region', dest='world', type=Path)
    parser.add_argument('--out', type=Path)
    parser.add_argument('--bench', action='store_true')
    parser.add_argument('--bench-only', action='store_true')
    parser.add_argument('--rounds', type=int, default=5)
    parser.add_argument('--size-mib', type=int, default=36)
    args = parser.parse_args()
    if not 1 <= args.rounds <= 100 or not 1 <= args.size_mib <= 256:
        parser.error('rounds must be 1..100, size-mib 1..256')
    fixture = args.world or next(p for p in FIXTURE_CANDIDATES if (p / 'level.dat').is_file())
    if fixture.name == 'region' and (fixture.parent / 'level.dat').is_file():
        fixture = fixture.parent
    if not (fixture / 'level.dat').is_file():
        parser.error('Supply the fixture world containing level.dat')
    bridge = Bridge(args.dll)
    checks = Checks()
    result = {'dll': str(args.dll), 'checks': checks.rows}
    with tempfile.TemporaryDirectory(prefix='astrium-meta-') as tmp:
        if not args.bench_only:
            check_metadata(bridge, fixture, Path(tmp), checks, result)
        if args.bench or args.bench_only:
            result['bench'] = bench(bridge, fixture, Path(tmp), args.rounds, args.size_mib)
            print(json.dumps(result['bench']))
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    print(f'[metadata] passed {len(checks.rows) - checks.failures}/{len(checks.rows)}')
    return int(checks.failures != 0)


if __name__ == '__main__':
    raise SystemExit(main())
