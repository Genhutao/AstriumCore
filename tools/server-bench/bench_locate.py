"""Microbenchmark for the public native locate APIs. Compare results, including misses,
before reporting timings. Keep steps deterministic and record binary identities.
"""
import argparse
import ctypes as ct
import hashlib
import json
import math
import random
import statistics
import time
from pathlib import Path


def workload(count, radius, suite, reference):
    if suite == 'biome_hits':
        # Pick targets from the reference DLL on the same 4x4 lattice as the
        # search. The candidate is never allowed to choose its own workload.
        lib = ct.CDLL(str(reference.resolve()))
        biome = lib.mc_worldgen_biome
        biome.argtypes = [ct.c_int64, ct.c_int, ct.c_int]
        biome.restype = ct.c_int
    rnd = random.Random(147)
    seeds = [2357701890557313181, 0, -1, -(1 << 63), (1 << 63) - 1]
    cases = []
    for n in range(count):
        # Include chunk seams, negative coordinates, the map border and several radii.
        x, z = [(0, 0), (-1, -16), (29999999, -29999999)][n] if n < 3 else (
            rnd.randint(-150000, 150000), rnd.randint(-150000, 150000))
        r = radius if n % 3 != 2 else rnd.choice([1, 15, 16, 127, 256])
        if suite == 'biome_hits':
            seed = seeds[n % len(seeds)]
            x, z = (x & ~3) + 2, (z & ~3) + 2
            # Mix known nearby and distant targets. The search can find an
            # earlier instance of the same biome, but every case must hit.
            for dx, dz in [(0, 0), (1, 0), (-5, 4), (13, -20), (-109, 8),
                           (151, -149), (0, 256), (-256, 0)]:
                scale = max(1, math.ceil(4 * math.hypot(dx, dz) / r))
                dx, dz = int(dx / scale) * 4, int(dz / scale) * 4
                assert dx * dx + dz * dz <= r * r
                if abs(x + dx) > 30000000:
                    dx = -dx
                if abs(z + dz) > 30000000:
                    dz = -dz
                target = biome(seed, x + dx, z + dz)
                assert 0 <= target <= 64
                cases.append((seed, 0, target, x, z, r))
            continue
        if suite == 'structure':
            kinds = [(0, k) for k in range(13)]
        elif suite == 'deep':
            kinds = [(0 if k < 17 else 1 if k < 20 else 2, k) for k in range(13, 21)]
        else:
            kinds = [(0, k) for k in (0, 1, 5, 9, 28, 39, 59, 64)] + [(1, 40), (2, 51)]
        cases.extend((seeds[n % len(seeds)], dim, k, x, z, r) for dim, k in kinds)
    return cases


def run(path, cases, rounds, suite):
    lib = ct.CDLL(str(path.resolve()))
    i = ct.c_int
    fn = getattr(lib, 'mc_worldgen_locate_' + ('biome' if suite.startswith('biome') else 'structure'))
    fn.restype = i
    fn.argtypes = [ct.c_int64, i, i, i, i, i, ct.POINTER(i), ct.POINTER(i)]
    x, z = i(), i()
    px, pz = ct.byref(x), ct.byref(z)
    timings = []
    results = []
    for n in range(rounds + 1):
        samples = []
        for idx, case in enumerate(cases):
            start = time.perf_counter_ns()
            rc = fn(*case, px, pz)
            samples.append(time.perf_counter_ns() - start)
            if rc not in (0, 1):
                raise ValueError(f'invalid rc {rc} for {case}')
            result = [rc, x.value, z.value] if rc == 0 else [rc]
            if n == 0:
                results.append(result)
            elif results[idx] != result:
                raise ValueError(f'nondeterministic result for {case}')
        if n:
            timings.append(samples)
    samples = sorted(statistics.median(col) for col in zip(*timings))
    return dict(path=str(path), sha256=hashlib.sha256(path.read_bytes()).hexdigest(),
                hits=sum(r[0] == 0 for r in results),
                total_ms=round(statistics.median(map(sum, timings)) / 1e6, 4),
                p50_us=round(statistics.median(samples) / 1e3, 2),
                p95_us=round(samples[int((len(samples) - 1) * .95)] / 1e3, 2),
                max_us=round(max(samples) / 1e3, 2), results=results)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--dll', type=Path,
                    default=Path('build/native/msvc-x64-rel/mcchajian_bridge.dll'))
    ap.add_argument('--baseline', type=Path)
    ap.add_argument('--suite', choices=['structure', 'deep', 'biome', 'biome_hits'], default='structure')
    ap.add_argument('--origins', type=int, default=12)
    ap.add_argument('--rounds', type=int, default=3)
    ap.add_argument('--radius', type=int, default=1024)
    ap.add_argument('--out', type=Path)
    args = ap.parse_args()
    if min(args.origins, args.rounds) < 1 or not 1 <= args.radius <= 8192:
        ap.error('origins/rounds must be positive and radius 1..8192')
    cases = workload(args.origins, args.radius, args.suite, args.baseline or args.dll)
    report = dict(suite=args.suite, queries=len(cases), rounds=args.rounds, cases=cases)
    if args.baseline:
        report['baseline'] = run(args.baseline, cases, args.rounds, args.suite)
    report['current'] = run(args.dll, cases, args.rounds, args.suite)
    if args.baseline:
        old, new = report['baseline'], report['current']
        report['mismatches'] = [dict(case=case, old=a, new=b)
                                for case, a, b in zip(cases, old['results'], new['results'])
                                if a != b]
        if not report['mismatches'] and new['total_ms']:
            report['speedup'] = round(old['total_ms'] / new['total_ms'], 2)
    if args.suite == 'biome_hits':
        assert report['current']['hits'] == len(cases), 'known biome target missed'
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps(report, indent=2), encoding='utf-8')
    del report['cases']
    for name in ('baseline', 'current'):
        if name in report:
            del report[name]['results']
    print(json.dumps(report, indent=2))
    return int(bool(report.get('mismatches')))


if __name__ == '__main__':
    raise SystemExit(main())
