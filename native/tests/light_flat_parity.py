"""Compare all 52 packed light sections against an independent full domain build."""
import argparse
import ctypes as ct
import hashlib
import json
import os
from pathlib import Path
import statistics
import tempfile
import time

from light_halo import configure, configure_domain, state, write_air_world


def require(value, context):
    if not value:
        raise AssertionError(context)


def compute(bridge, runs):
    lib = configure(bridge)
    configure_domain(lib)
    for name in ('mc_light_sky', 'mc_light_block'):
        fn = getattr(lib, name)
        fn.argtypes, fn.restype = [ct.c_void_p, ct.c_int], ct.c_void_p
    store, result = lib.mc_store_create(), lib.mc_light_create()
    domain, expected = lib.mc_light_domain_create(), lib.mc_light_create()
    require(store and result and domain and expected, 'allocation')
    timing = {}
    digest = hashlib.sha256()
    checks = 0
    try:
        blocks = {key: state(lib, key) for key in ('stone', 'dirt', 'glass', 'glowstone', 'torch',
                                                    'water', 'oak_slab', 'ice', 'lava', 'oak_stairs')}
        with tempfile.TemporaryDirectory(prefix='light-plane-') as directory:
            write_air_world(Path(directory))

            def reset():
                require(lib.mc_store_load_region(store, os.fsencode(directory), -1, -1, 3, 3, None) == 0,
                        'load synthetic store')

            def put(x, y, z, block):
                value = 0 if block == 'air' else blocks[block]
                require(lib.mc_store_apply_silent(store, x, y, z, value), (x, y, z, block))

            def full():
                require(lib.mc_light_compute(result, store, 0, 0) == 0, 'light computation')

            def compare(label, measure=False):
                nonlocal checks
                full()
                # Building a live-edit domain always materializes the full halo and
                # runs propagation. The packed single-chunk shortcut cannot serve it.
                require(lib.mc_light_domain_build(domain, store, 0, 0) == 0, 'domain')
                require(lib.mc_light_domain_export(domain, expected) == 0, 'export')
                for layer in ('sky', 'block'):
                    get = getattr(lib, 'mc_light_' + layer)
                    mask = getattr(lib, 'mc_light_' + layer + '_mask')
                    require(mask(expected) == mask(result) == (1 << 26) - 1, (label, layer, 'mask'))
                    for index in range(26):
                        reference, actual = get(expected, index), get(result, index)
                        require(reference and actual, (label, layer, index, 'missing'))
                        data = ct.string_at(actual, 2048)
                        require(ct.string_at(reference, 2048) == data, (label, layer, index))
                        digest.update(data)
                        checks += 1
                if measure:
                    times = []
                    for _ in range(runs):
                        before = time.perf_counter_ns()
                        full()
                        times.append((time.perf_counter_ns() - before) / 1000)
                    timing[label] = round(statistics.median(times), 2)

            reset()
            compare('air', True)
            for floor in (-64, -63, -61, -49, -48, -33, -17, -1, 0, 1, 319):
                reset()
                for x in range(-16, 32):
                    for z in range(-16, 32):
                        put(x, floor, z, 'stone' if (x + z) & 1 else 'dirt')
                compare(f'plane_{floor}', floor in (-61, -49, 0, 319))
                if floor == -61:
                    for y in (-64, -63, -62):
                        for x in range(-16, 32):
                            for z in range(-16, 32):
                                put(x, y, z, 'stone')
                    compare('flat_four_layers', True)
                    for x, z in ((0, 0), (-1, 5), (16, 15), (15, -1), (15, 16)):
                        for block in ('air', 'glass', 'water', 'oak_slab', 'ice', 'oak_stairs',
                                      'torch', 'glowstone', 'lava'):
                            put(x, floor, z, block)
                            compare(f'edge_{x}_{z}_{block}')
                        put(x, floor, z, 'stone')
                    put(1, floor - 1, 1, 'glowstone')
                    compare('sealed_emitter')
                    put(1, floor - 1, 1, 'stone')
                    put(8, floor + 1, 6, 'torch')
                    compare('above_emitter', True)
                else:
                    put(15, floor, 9, 'air')
                    compare(f'open_{floor}')
            return dict(checks=checks, bytes_checked=checks * 2048,
                        sha256=digest.hexdigest(), median_us=timing)
    finally:
        lib.mc_light_destroy(result)
        lib.mc_light_destroy(expected)
        lib.mc_light_domain_destroy(domain)
        lib.mc_store_destroy(store)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('bridge', type=Path)
    parser.add_argument('--runs', type=int, default=150)
    parser.add_argument('--out', type=Path)
    args = parser.parse_args()
    if args.runs < 1:
        parser.error('runs must be positive')
    result = compute(args.bridge, args.runs)
    if args.out:
        args.out.write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', result)


if __name__ == '__main__':
    main()
