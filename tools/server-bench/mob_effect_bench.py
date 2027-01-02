"""A/B the public mob tick ABI in a sealed one-chunk world. Both DLLs use the same fixture."""
from __future__ import annotations

import argparse
import ctypes as ct
import json
import statistics
import struct
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from potion_storage_checks import effect, world_file

INT, PTR, STR, DBL = ct.c_int, ct.c_void_p, ct.c_char_p, ct.c_double


class Player(ct.Structure):
    _fields_ = [('entity', INT), ('x', DBL), ('y', DBL), ('z', DBL)]


def work(args):
    lib = ct.CDLL(str(args.library.resolve(strict=True)))

    def fn(name, result, *params):
        f = getattr(lib, 'mc_' + name)
        f.argtypes, f.restype = params, result
        return f

    tick = fn('mobs_tick', None, ct.c_uint64, PTR, ct.POINTER(Player), INT, ct.c_int64)
    count = fn('mobs_count', INT)
    put = fn('store_set', INT, PTR, INT, INT, INT, INT)
    save = fn('store_commit', INT, PTR)
    world = fn('store_create', PTR)()
    assert world
    try:
        region = str(args.region.resolve(strict=True)).encode('utf8')
        assert fn('store_load_region', INT, PTR, STR, INT, INT, INT, INT, PTR)(world, region, 0, 0, 1, 1, None) == 0
        assert fn('store_chunk_is_loaded', INT, PTR, INT, INT)(world, 0, 0)
        for y in range(171, 175):
            for x in range(16):
                for z in range(16):
                    solid = y == 171 or x in (0, 15) or z in (0, 15)
                    assert put(world, x, y, z, int(solid))
            save(world)
        assert fn('mobs_init', INT, PTR)(world) == 0
        fn('mobs_set_natural_spawning', None, INT)(0)
        fn('entity_pool', PTR)()
        state = b'\x10\x01' + effect(0, 1, 9600) if args.activity == 'speed' else b'\x00'
        with tempfile.TemporaryDirectory(prefix='effect-bench-') as dirname:
            rows = world_file(b'MCMOB12\n', *([state] * args.count), position=(7.5, 172., 7.5))
            Path(dirname, 'mobs.dat').write_bytes(rows)
            assert fn('mobs_load', INT, STR)(dirname.encode('utf8')) == args.count
        player = ct.byref(Player(8000001, 8., 172., 8.))
        sample_count = 0

        def run(length):
            nonlocal sample_count
            cpu = time.thread_time_ns()
            start = time.perf_counter_ns()
            for _ in range(length):
                sample_count += 1
                tick(sample_count, world, player, 1, 6000)
            elapsed = time.perf_counter_ns() - start
            work = time.thread_time_ns() - cpu
            assert count() == args.count
            return elapsed / length / 1000, work / length / 1000

        run(128)
        samples = [run(args.ticks) for _ in range(args.samples)]
        # A final save also rules out measuring unloaded chunks or paused entities.
        with tempfile.TemporaryDirectory(prefix='effect-verify-') as dirname:
            assert fn('mobs_save', INT, STR)(dirname.encode('utf8')) == args.count
            data = Path(dirname, 'mobs.dat').read_bytes()
            header = 17 if args.activity == 'speed' else 16
            assert data[:8] == (b'MCMOB12\n' if header == 17 else b'MCMOBS5\n')
            assert struct.unpack_from('<i', data, header + 2 + 3 + 4 + 7 * 8 + 2 * 4)[0] == 450 + sample_count
            if args.activity == 'speed':
                assert (b'\x10\x01' + effect(0, 1, 9600 - sample_count)) in data
        return samples
    finally:
        fn('mobs_shutdown', None)()
        fn('store_destroy', None, PTR)(world)


def compare(args):
    result = {'mobs': args.count, 'ticks': args.ticks, 'samples': args.samples, 'repeats': args.repeats}
    for activity in ('none', 'speed'):
        readings = {'baseline': [], 'candidate': []}
        for i in range(args.repeats):
            order = [('baseline', args.baseline), ('candidate', args.library)]
            for version, library in (order[::-1] if i % 2 else order):
                if library is None:
                    continue
                cli = [sys.executable, '-B', '-X', 'utf8', str(Path(__file__).resolve()),
                       '--library', str(library), '--activity', activity, '--region', str(args.region),
                       '--count', str(args.count), '--ticks', str(args.ticks), '--samples', str(args.samples)]
                readings[version].extend(json.loads(subprocess.check_output(cli, text=True).splitlines()[-1]))
        result[activity] = {key: dict(median_us=statistics.median(x[0] for x in values),
                                     median_cpu_us=statistics.median(x[1] for x in values), raw_us=values)
                            for key, values in readings.items() if values}
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--library', type=Path, required=True)
    parser.add_argument('--baseline', type=Path)
    parser.add_argument('--region', type=Path, default=Path('fixtures/world-20261209/region'))
    parser.add_argument('--count', type=int, default=512)
    parser.add_argument('--samples', type=int, default=5)
    parser.add_argument('--ticks', type=int, default=600)
    parser.add_argument('--repeats', type=int, default=4)
    parser.add_argument('--activity', choices=('none', 'speed'), help=argparse.SUPPRESS)
    options = parser.parse_args()
    if not (1 <= options.count <= 512 and min(options.samples, options.ticks, options.repeats) > 0
            and options.samples * options.ticks <= 9000):
        parser.error('Expected 1..512 mobs, positive timings and at most 9000 measured ticks per run')
    print(json.dumps(work(options) if options.activity else compare(options), indent=None if options.activity else 2))
