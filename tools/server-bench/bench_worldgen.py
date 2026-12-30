"""Compare cold chunk generation and raw section/biome contents on isolated empty stores.

No live world, network listener or Java runtime is required. Workloads include known
structure sites, chunk seams, negative coordinates, distant chunks and multiple seeds.
"""
import argparse
import ctypes as ct
import hashlib
import json
import os
from pathlib import Path
import random
import statistics
import tempfile
import time

from worldgen_probe import Bridge, STRUCTURE_ANCHORS, STRUCTURE_DIMENSIONS, generated_chunk_list

SEEDS = (2357701890557313181, -1, 0, -(1 << 63), (1 << 63) - 1)
DIMENSIONS = ('overworld', 'the_nether', 'the_end')


def coordinates(dimension, size):
    known = [(x // 16, z // 16) for (x, z), dim in zip(STRUCTURE_ANCHORS, STRUCTURE_DIMENSIONS)
             if dim == dimension]
    if dimension == 0:
        known.extend(generated_chunk_list())
    if dimension == 1:
        known.extend((x, 0) for x in range(-7, 8))
    if dimension == 2:
        known.append((7, 6))
    known.extend((x, z) for x in range(-3, 4) for z in range(-3, 4))
    known.extend([(-65535, 65535), (65535, -65535)])
    rng = random.Random(20261229)
    result = dict.fromkeys(known)
    while len(result) < size:
        result[(rng.randint(-10000, 10000), rng.randint(-10000, 10000))] = None
    return list(result)[:size]


def end_digest(bridge, store, cx, cz, legacy):
    """Only accept the exact retired End marker, never other out-of-range data."""
    digest = hashlib.sha256()
    marker = bytes(1024) + int(bridge.state('bedrock')).to_bytes(2, 'little') + bytes(7166)
    for si in range(24):
        ptr = bridge.lib.mc_store_section_ptr(store, cx, cz, si)
        if si == 20 and legacy:
            if not ptr or ct.string_at(ptr, 8192) != marker:
                raise AssertionError(('unexpected legacy End marker', cx, cz))
            ptr = None
        if (si < 4 or si >= 20) and ptr:
            raise AssertionError(('unexpected out-of-range section', cx, cz, si))
        digest.update(ct.string_at(ptr, 8192) if ptr else bytes(8))
    return digest.hexdigest()


def measure(bridge, path, dim, seed, coords, legacy=None):
    os.environ['MCCHAJIAN_WORLDGEN_SEED'] = str(seed)
    path.mkdir(parents=True, exist_ok=True)
    store = bridge.new_store(path, 0, 0, 1, 1, dimension=dim)
    try:
        actual_seed = bridge.lib.mc_store_worldgen_seed(store)
        if seed != actual_seed:
            raise RuntimeError(f'seed {seed} was not propagated to store ({actual_seed})')
        durations, contents = [], []
        for x, z in coords:
            start = time.perf_counter_ns()
            rc, err = bridge.load_chunk(store, x, z)
            durations.append(time.perf_counter_ns() - start)
            if rc != 0:
                raise RuntimeError(f'{seed}/{dim}/{x},{z}: chunk load rc={rc} {err}')
            cells = bridge.store_biome_cells(store, x, z)
            if not cells:
                raise RuntimeError(f'{seed}/{dim}/{x},{z}: worldgen did not produce biome cells')
            digest = (end_digest(bridge, store, x, z, legacy) if dim == 2 and legacy is not None
                      else bridge.digest(store, x, z))
            contents.append(digest + hashlib.sha256(cells).hexdigest())
        return durations, contents
    finally:
        bridge.close_stores()


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--dll', type=Path, default=Path('build/native/msvc-x64-rel/mcchajian_bridge.dll'))
    ap.add_argument('--baseline', type=Path)
    ap.add_argument('--out', type=Path)
    ap.add_argument('--seeds', type=int, default=3)
    ap.add_argument('--chunks', type=int, default=128)
    ap.add_argument('--rounds', type=int, default=3)
    ap.add_argument('--legacy-end-marker', action='store_true',
                    help='require the old hidden y=258 marker only in the baseline and compare all other blocks')
    args = ap.parse_args()
    if args.legacy_end_marker and not args.baseline:
        ap.error('--legacy-end-marker needs a baseline DLL')
    if not (0 < args.seeds <= len(SEEDS) and 0 < args.chunks < 4096 and args.rounds > 0):
        ap.error('seeds 1..5, chunks 1..4095 and positive rounds required')
    binaries = {'current': args.dll}
    if args.baseline:
        binaries['baseline'] = args.baseline
    bridges = {k: Bridge(v) for k, v in binaries.items()}
    for b in bridges.values():
        b.lib.mc_store_worldgen_seed.argtypes = [ct.c_void_p]
        b.lib.mc_store_worldgen_seed.restype = ct.c_int64
    report = dict(seeds=SEEDS[:args.seeds], rounds=args.rounds,
                  hashes={k: hashlib.sha256(v.read_bytes()).hexdigest() for k, v in binaries.items()},
                  dimensions={}, legacy_end_marker=args.legacy_end_marker, mismatches=[])
    os.environ['MCCHAJIAN_WORLDGEN'] = '1'
    with tempfile.TemporaryDirectory(prefix='astrium-terrain-') as tmp:
        for dim, name in enumerate(DIMENSIONS):
            coords = coordinates(dim, args.chunks)
            ref = {}
            times = {k: [] for k in bridges}
            folder = Path(tmp) / ('', 'DIM-1', 'DIM1')[dim] / 'region'
            for n in range(args.rounds):
                keys = list(bridges) if n % 2 else list(reversed(bridges))
                for key in keys:
                    batch = []
                    for seed in report['seeds']:
                        legacy = (key == 'baseline') if args.legacy_end_marker else None
                        samples, contents = measure(bridges[key], folder, dim, seed, coords, legacy)
                        batch.extend(samples)
                        first = ref.setdefault(seed, contents)
                        if first != contents:
                            report['mismatches'].extend(
                                [name, key, n, seed, x, z, a, b]
                                for (x, z), a, b in zip(coords, first, contents) if a != b)
                    times[key].append(batch)
            result = dict(chunks_per_round=args.seeds * len(coords),
                          content_sha256=hashlib.sha256(json.dumps(ref).encode()).hexdigest())
            for key, batches in times.items():
                samples = sorted(statistics.median(q) for q in zip(*batches))
                result[key] = dict(median_us=round(statistics.median(samples) / 1e3, 2),
                                   p95_us=round(samples[int(.95 * (len(samples) - 1))] / 1e3, 2),
                                   total_ms=round(statistics.median(map(sum, batches)) / 1e6, 3))
            if args.baseline and not report['mismatches']:
                result['speedup'] = round(result['baseline']['total_ms'] / result['current']['total_ms'], 3)
            report['dimensions'][name] = result
            print(name, result, flush=True)
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps(report, indent=2), encoding='utf-8')
    print('mismatches:', len(report['mismatches']), report['mismatches'][:1])
    return int(bool(report['mismatches']))


if __name__ == '__main__':
    raise SystemExit(main())
