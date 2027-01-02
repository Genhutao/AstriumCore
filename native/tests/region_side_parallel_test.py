"""Byte-exact concurrent region side data across stores, replacements and evictions."""
from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor
import ctypes as c
from hashlib import sha256
import json
import os
from pathlib import Path
import struct
import tempfile
import threading

from region_packet_route_bench import BIOMES, bind, sha, string, tag
from region_side_cache_refresh_test import move_fixture, same_size_and_mtime, write_region

# These coordinates collide in the current set index. Three worlds with
# different immutable images exceed its capacity while worker pins stay live.
POINTS = ((0, 4), (2, 29), (5, 0), (13, 27), (15, 14), (18, 23), (19, 7), (30, 5))
WORKERS = 12


def run(path, out):
    dll = c.CDLL(str(path))
    create = bind(dll, 'mc_store_create', c.c_void_p)
    destroy = bind(dll, 'mc_store_destroy', None, c.c_void_p)
    load = bind(dll, 'mc_store_load_region', c.c_int, c.c_void_p, c.c_char_p,
                c.c_int, c.c_int, c.c_int, c.c_int, c.c_void_p)
    encode = bind(dll, 'mc_net_encode_chunk_data', c.c_int, c.c_void_p, c.c_int, c.c_int,
                  c.c_void_p, c.c_size_t, c.POINTER(c.c_size_t))
    stores, directories = [], []
    local = threading.local()
    result = {'sha256': sha(path), 'workers': WORKERS, 'stages': {}}

    def frame(store, point, marker):
        if not hasattr(local, 'buf'):
            local.buf = c.create_string_buffer(393216)
        size = c.c_size_t()
        rc = encode(store, *point, local.buf, len(local.buf), c.byref(size))
        assert rc == 0 and 8 <= size.value <= len(local.buf), (point, rc, size.value)
        wire = local.buf[:size.value]
        assert struct.unpack_from('>ii', wire) == point
        assert wire.count(tag(8, 'CustomName', string(marker))) == 1, (point, marker)
        return sha256(wire).digest()

    def sides(world, version):
        return {p: (BIOMES[(world + i + version) % 2], f'world-{world}-chunk-{i}-rev-{version}')
                for i, p in enumerate(POINTS)}

    def verify(pool, versions, name):
        sync = threading.Barrier(WORKERS, timeout=30)
        markers = [sides(i, version) for i, version in enumerate(versions)]
        expected = {(world, pt): frame(store, pt, markers[world][pt][1])
                    for world, store in enumerate(stores) for pt in POINTS}
        assert len(set(expected.values())) == len(expected)

        def worker(lane):
            checked = 0
            sync.wait()
            for step in range(192):
                # All callers request the same key on alternate rounds.
                offset = 0 if step & 1 else lane
                world = (step + offset) % len(stores)
                point = POINTS[(step + 3 * offset) % len(POINTS)]
                actual = frame(stores[world], point, markers[world][point][1])
                assert actual == expected[world, point], (name, lane, step, world, point)
                checked += 1
            return checked

        result['stages'][name] = sum(pool.map(worker, range(WORKERS)))

    try:
        for i in range(3):
            directory = out / f'world-{i}'
            directory.mkdir()
            directories.append(directory)
            write_region(directory / 'r.0.0.mca', POINTS, sides(i, 0), 2)
            store = create()
            assert store
            stores.append(store)
            assert load(store, os.fsencode(directory), 0, 0, 31, 30, None) == 0
        with ThreadPoolExecutor(max_workers=WORKERS) as pool:
            verify(pool, (0, 0, 0), 'simultaneous')
            for world in (0, 2):
                live = directories[world] / 'r.0.0.mca'
                staged = live.with_suffix('.stage')
                write_region(staged, POINTS, sides(world, 1), 2)
                same_size_and_mtime(live.stat(), staged.stat())
                move_fixture(staged, live)
            verify(pool, (1, 0, 1), 'replaced')
            # A new file identity alone must not be required for freshness.
            live = directories[1] / 'r.0.0.mca'
            staged = live.with_suffix('.stage')
            before = live.stat()
            write_region(staged, POINTS, sides(1, 1), 2)
            with live.open('r+b') as target:
                target.write(staged.read_bytes())
            os.utime(live, ns=(before.st_atime_ns, before.st_mtime_ns))
            same_size_and_mtime(before, live.stat())
            verify(pool, (1, 1, 1), 'rewritten')
    finally:
        for store in stores:
            destroy(store)
    assert result['sha256'] == sha(path)
    result['checked_frames'] = sum(result['stages'].values())
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', result['checked_frames'], 'byte-exact frames in', len(stores), 'worlds', out)


if __name__ == '__main__':
    if not __debug__:
        raise SystemExit('Enable Python assertions to verify the encoded bytes.')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dll', type=Path, required=True)
    parser.add_argument('--out', type=Path, default=Path('build'))
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    run(args.dll.resolve(strict=True), Path(tempfile.mkdtemp(prefix='side-parallel-', dir=args.out.resolve())))
