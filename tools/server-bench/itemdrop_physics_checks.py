"""Exercise real item rows and one-tick movement against a private in-memory fixture."""
from __future__ import annotations

import argparse
import ctypes as ct
import math
import os
from pathlib import Path
import shutil
import statistics
import tempfile
import time

from container_hopper_probe import DEFAULT_DLL, ItemView, ROOT, configure


def check(ok, *why):
    if not ok:
        raise AssertionError(why)


def close(value, expected):
    check(math.isclose(value, expected, abs_tol=1.e-7), value, expected)


def exercise(lib, store):
    def block(name, **properties):
        index = lib.mc_reg_find_block(name.encode())
        check(index >= 0, name)
        if not properties:
            return lib.mc_reg_block_default_state(index)
        texts = ct.c_char_p * len(properties)
        names = texts(*(key.encode() for key in properties))
        values = texts(*(str(value).encode() for value in properties.values()))
        result = lib.mc_reg_state_of(index, names, values, len(names))
        check(result and lib.mc_reg_block_of_state(result) == index, name, properties)
        return result

    def put(x, y, z, state):
        lib.mc_store_apply_silent(store, x, y, z, state)
        check(lib.mc_store_get(store, x, y, z) == state, x, y, z, state)

    def drop(x, y, z, vx=0., vy=0., vz=0.):
        slot = lib.mc_itemdrop_spawn(store, x, y, z, 1, 1)
        check(slot >= 0, 'spawn', slot)
        check(lib.mc_itemdrop_set_velocity(slot, vx, vy, vz) == 0, 'set velocity')
        return slot

    def advance(slot, count=1):
        for _ in range(count):
            lib.mc_itemdrop_tick(store, .05)
        return read(slot)

    def read(slot):
        row = ItemView()
        check(lib.mc_itemdrop_view_at(slot, ct.byref(row)), 'inactive', slot)
        check(row.age_ticks > 0, 'not advanced', slot)
        return row

    def done(slot):
        lib.mc_itemdrop_despawn(slot)
        check(not lib.mc_itemdrop_active_count(), 'leaked drop')

    stone = block('stone')
    water = block('water')
    for x in range(5, 12):
        for z in range(4, 14):
            for y in range(236, 246):
                put(x, y, z, 0)
            put(x, 236, z, stone)
    slot = drop(7.5, 241, 7.5, .2, .1, -.3)
    row = advance(slot)
    close(row.x, 7.7)
    close(row.y, 241.06)
    close(row.z, 7.2)
    close(row.vx, .196)
    close(row.vy, .0588)
    close(row.vz, -.294)
    check(row.age_ticks == 1 and row.pickup_delay == 9, row.age_ticks, row.pickup_delay)
    done(slot)
    print('PASS air order, damping, age and pickup delay')

    for name, drag in [('water', .99), ('lava', .95), ('seagrass', .99), ('bubble_column', .99)]:
        put(7, 240, 7, block(name))
        slot = drop(7.5, 240.5, 7.5, .2)
        row = advance(slot)
        close(row.x, 7.5 + .2 * drag)
        close(row.y, 240.5005)
        close(row.vy, .00049)
        close(row.vx, .2 * drag * .98)
        done(slot)
    for level in range(16):
        put(7, 240, 7, block('water', level=level))
        height = (8 - level if level < 8 else 8) / 9.
        for dy in (-.003, .003):
            slot = drop(7.5, 240 + height - .1 + dy, 7.5)
            row = advance(slot)
            close(row.vy, .00049 if dy < 0 else -.0392)
            done(slot)
    put(7, 240, 7, water)
    put(7, 241, 7, water)
    slot = drop(7.5, 240.85, 7.5)
    close(advance(slot).vy, .00049)
    done(slot)
    # The item's footprint just overlaps water but its centre lies in the next dry column.
    for edge, wet in [(8.119, True), (8.129, False)]:
        slot = drop(edge, 240.5, 7.5)
        close(advance(slot).vy, .00049 if wet else -.0392)
        done(slot)
    print('PASS water and lava friction, plants, levels 0..15, fluid continuation and edges')

    for name, coefficient in [('stone', .6), ('slime_block', .8), ('ice', .98), ('blue_ice', .989),
                              ('frosted_ice', .98), ('packed_ice', .98)]:
        put(7, 236, 7, block(name))
        slot = drop(7.5, 237., 7.5, .125)
        row = advance(slot)
        check(row.flags & 1, 'not grounded', name, row.y)
        close(row.y, 237.)
        close(row.x, 7.625)
        close(row.vx, .125 * .98 * coefficient)
        row = advance(slot)
        close(row.x, 7.625 + .125 * .98 * coefficient)
        done(slot)
    put(7, 236, 7, stone)
    slot = drop(7.5, 237., 7.5)
    check(advance(slot, 5).flags & 1, 'settled')
    put(7, 237, 7, water)
    row = advance(slot)
    check(not row.flags & 1 and row.vy > 0, 'water added over resting item', row.y, row.vy)
    # A bobbing item deliberately oscillates. Compare the full trajectory instead
    # of requiring a particular height on a single tick.
    expected, vy = 237.0005, .00049
    heights = []
    for _ in range(200):
        vy += .0005 if expected + .1 < 237 + 8/9 else -.04
        expected += vy
        vy *= .98
        row = advance(slot)
        check(abs(row.y - expected) < 1.e-5, 'surface bob', row.y, expected)
        heights.append(row.y)
    check(max(heights) > 237.78 and max(heights[-100:]) > 237.78, 'did not resurface')
    done(slot)
    print('PASS ground drag, ice, slime and refloating a resting drop')

    # Adjacent slots and chunks deliberately use identical local coordinates.
    # Water appearing over just one column must wake only the overlapping
    # items; removing it and then breaking supports must take effect immediately.
    for y in (-16, -1, 239, 240, 241):
        positions = [(2.5, 5.5), (3.5, 5.5), (18.5, 5.5), (4.5, 5.5),
                     (6.9, 5.9), (15.9, 5.5), (16.1, 7.5)]
        wet = [(3, 5), (18, 5), (7, 6), (16, 5), (15, 7)]
        for x, z in positions:
            put(int(x), y - 2, int(z), 0)
            put(int(x), y - 1, int(z), stone)
            put(int(x), y, int(z), 0)
        for x, z in wet:
            put(x, y, z, 0)
        slots = [drop(x, float(y), z) for x, z in positions]
        advance(slots[0], 3)
        check(all(read(n).flags & 1 for n in slots), 'rest before flood', y)
        for x, z in wet:
            put(x, y, z, water)
        advance(slots[0])
        for index, n in enumerate(slots):
            close(read(n).vy, 0 if index in (0, 3) else .00049)
        for x, z in wet:
            put(x, y, z, 0)
        advance(slots[0])
        check(all(read(n).flags & 1 for n in slots), 'drained drops not grounded', y)
        put(2, y - 1, 5, 0)
        advance(slots[0])
        close(read(slots[0]).vy, -.0392)
        check(all(read(n).flags & 1 for n in slots[1:]), 'cross-column fall', y)
        for n in slots:
            lib.mc_itemdrop_despawn(n)
        check(not lib.mc_itemdrop_active_count(), 'drop cleanup')
    print('PASS resting rows, neighbouring water, drainage and support removal across chunks and sections')

    for z in range(8, 14):
        for y in range(237, 240):
            put(9, y, z, water)
    for z in (5, 6, 7):
        for y in range(237, 240):
            put(9, y, z, stone)
    # Measured side of a fishing catch, unmodified vanilla impulse. The bank is one block high.
    distance, dy = 4.6, .44
    slot = drop(9.5, 240 - dy, 6.5 + distance, 0., .1 * dy + .08 * math.sqrt(math.hypot(distance, dy)),
                -.1 * distance)
    row = advance(slot, 10)
    check(row.pickup_delay == 0 and math.hypot(row.z - 6.5, row.y - 240) <= 1.5, 'missed bank', row.y, row.z)
    done(slot)
    print('PASS fishing catch reaches player pickup radius without boosting initial velocity')


def benchmark(lib, store):
    # Different IDs avoid merge churn. Tick batches keep ctypes overhead out
    # of the measurement, and the drops stay far below the despawn age.
    stone = lib.mc_reg_block_default_state(lib.mc_reg_find_block(b'stone'))
    for label, y, fraction in [('centred', 241, .5), ('section boundary', 240, .5), ('edge', 241, .03)]:
        slots = []
        for i in range(100):
            x, z = 1 + i % 10, 1 + i // 10
            lib.mc_store_apply_silent(store, x, y - 1, z, stone)
            lib.mc_store_apply_silent(store, x, y, z, 0)
            n = lib.mc_itemdrop_spawn(store, x + fraction, float(y), z + .5, i + 1, 1)
            check(n >= 0 and lib.mc_itemdrop_set_velocity(n, 0, 0, 0) == 0, 'benchmark spawn', i)
            slots.append(n)
        lib.mc_itemdrop_tick(store, 1.)
        view = ItemView()
        for n in slots:
            check(lib.mc_itemdrop_view_at(n, ct.byref(view)) and view.flags & 1, 'not settled', n)
        timings = []
        for _ in range(10):
            started = time.perf_counter_ns()
            for _ in range(15):
                lib.mc_itemdrop_tick(store, 1.)
            timings.append((time.perf_counter_ns() - started) / 300)
        check(lib.mc_itemdrop_active_count() == len(slots), 'benchmark lost drops')
        for n in slots:
            lib.mc_itemdrop_despawn(n)
        yield label, statistics.median(timings)


def fixture(args, dll, action):
    lib = configure(dll)
    lib.mc_itemdrop_ensure_init()
    lib.mc_itemdrop_tick.argtypes = [ct.c_void_p, ct.c_double]
    lib.mc_itemdrop_set_velocity.argtypes = [ct.c_int, ct.c_double, ct.c_double, ct.c_double]
    with tempfile.TemporaryDirectory(prefix='itemdrop-physics-', dir=args.out) as tmp:
        path = Path(tmp) / 'region'
        path.mkdir()
        shutil.copy2(args.world_dir / 'region/r.0.0.mca', path)
        store = lib.mc_store_create()
        check(store, 'store')
        try:
            check(lib.mc_store_load_region(store, os.fsencode(path), 0, 0, 2, 1, None) == 0, 'load')
            return action(lib, store)
        finally:
            lib.mc_store_destroy(store)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dll', type=Path, default=DEFAULT_DLL)
    parser.add_argument('--world-dir', type=Path, default=ROOT / 'fixtures/world-20261209')
    parser.add_argument('--out', type=Path)
    parser.add_argument('--benchmark-vs', type=Path, help='also compare resting ticks against this baseline DLL')
    args = parser.parse_args()
    fixture(args, args.dll, exercise)
    if args.benchmark_vs:
        trials = {}
        for dll in (args.benchmark_vs, args.dll, args.dll, args.benchmark_vs):
            for label, elapsed in fixture(args, dll, lambda lib, store: list(benchmark(lib, store))):
                trials.setdefault(label, {}).setdefault(dll, []).append(elapsed)
        for label, values in trials.items():
            old, new = [statistics.median(values[path]) for path in (args.benchmark_vs, args.dll)]
            print(f'100 resting drops, {label}: {old:.0f} -> {new:.0f} ns/tick ({new / old - 1:+.1%})')
