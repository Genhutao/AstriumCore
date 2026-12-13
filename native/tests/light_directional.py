"""Run controlled directional/sky-source tests against a built bridge."""
import argparse
import ctypes as ct
from pathlib import Path
import os
import random
import tempfile

from light_halo import configure, configure_domain, parity, write_air_world

AIR = 0
STONE = 1
WATER = 86
FURNACE_LIT = 5126
FURNACE_UNLIT = 5127
FENCE_DRY = 6795
GLOWSTONE = 6815
SLAB_TOP, SLAB_BOTTOM = 13129, 13131
SLAB_WET_BOTTOM, SLAB_DOUBLE = 13130, 13133


def run(dll):
    lib = configure(dll)
    configure_domain(lib)
    lib.mc_light_state_changes.restype = ct.c_int
    lib.mc_light_state_changes.argtypes = [ct.c_uint32, ct.c_uint32]
    assert lib.mc_light_state_changes(SLAB_TOP, SLAB_BOTTOM) == 1
    assert lib.mc_light_state_changes(SLAB_BOTTOM, SLAB_WET_BOTTOM) == 1
    assert lib.mc_light_state_changes(FURNACE_LIT, FURNACE_UNLIT) == 1
    assert lib.mc_light_state_changes(AIR, FENCE_DRY) == 0
    store, light, domain = lib.mc_store_create(), lib.mc_light_create(), lib.mc_light_domain_create()
    assert store and light and domain, (store, light, domain)
    try:
        with tempfile.TemporaryDirectory(prefix='directional-light-') as saved:
            path = Path(saved)
            write_air_world(path)
            assert lib.mc_store_load_region(store, os.fsencode(path), -1, -1, 2, 2, None) == 0
            states = {}

            def place(x, y, z, state):
                old = states.get((x, y, z), AIR)
                if old != state:
                    assert lib.mc_store_apply_silent(store, x, y, z, state) == 1
                    states[x, y, z] = state
                return old

            def alter(x, y, z, state):
                old = place(x, y, z, state)
                assert lib.mc_light_domain_apply_change(domain, store, x, y, z, old, state, None) == 0
                parity(lib, domain, store)
                assert lib.mc_light_domain_export(domain, light) == 0

            def sky(x, y, z):
                return lib.mc_light_sky_at(light, x, y, z)

            def block(x, y, z):
                return lib.mc_light_block_at(light, x, y, z)

            assert lib.mc_light_domain_build(domain, store, 0, 0) == 0
            alter(4, 68, 4, SLAB_BOTTOM)
            assert [sky(4, y, 4) for y in (67, 68, 69)] == [14, 15, 15]
            alter(4, 68, 4, SLAB_TOP)
            assert [sky(4, y, 4) for y in (67, 68, 69)] == [14, 14, 15]
            alter(4, 68, 4, AIR)
            assert [sky(4, y, 4) for y in (67, 68, 69)] == [15, 15, 15]
            alter(4, 70, 4, SLAB_BOTTOM)
            alter(4, 68, 4, SLAB_TOP)
            alter(4, 70, 4, AIR)  # Old top edge opens, scan discovers an earlier blocker.
            assert [sky(4, y, 4) for y in (68, 69, 70)] == [14, 15, 15]
            alter(4, 68, 4, AIR)

            # The same floor in all adjacent columns still supplies downwards light.
            for x in range(5, 12):
                for z in range(5, 12):
                    place(x, 72, z, WATER)
            assert lib.mc_light_domain_build(domain, store, 0, 0) == 0
            assert lib.mc_light_domain_export(domain, light) == 0
            assert [sky(8, y, 8) for y in (70, 71, 72, 73)] == [12, 13, 14, 15]
            alter(8, 72, 8, AIR)
            assert [sky(8, y, 8) for y in (70, 71, 72, 73)] == [15, 15, 15, 15]
            alter(8, 72, 8, WATER)
            assert [sky(8, y, 8) for y in (70, 71, 72, 73)] == [12, 13, 14, 15]

            alter(4, 64, 2, FURNACE_LIT)
            assert [block(x, 64, 2) for x in (4, 5, 6)] == [13, 12, 11]
            alter(4, 64, 2, FURNACE_UNLIT)
            assert [block(x, 64, 2) for x in (4, 5, 6)] == [0, 0, 0]

            # Complementary vertical halves close their shared horizontal face.
            alter(4, 64, 2, GLOWSTONE)
            alter(5, 64, 2, SLAB_TOP)
            alter(6, 64, 2, SLAB_BOTTOM)
            assert [block(x, 64, 2) for x in (4, 5, 6)] == [15, 14, 11]
            alter(6, 64, 2, SLAB_TOP)
            assert [block(x, 64, 2) for x in (4, 5, 6)] == [15, 14, 13]

            alter(8, 319, 8, WATER)
            assert [sky(8, y, 8) for y in (318, 319)] == [14, 14]
            alter(8, 319, 8, SLAB_BOTTOM)
            assert [sky(8, y, 8) for y in (318, 319)] == [14, 15]
            alter(8, 319, 8, AIR)
            assert [sky(8, y, 8) for y in (318, 319)] == [15, 15]

            rng = random.Random(774)
            for _ in range(150):
                x, z = rng.randint(4, 8), rng.randint(3, 7)
                y = rng.choice([-64, -63, 63, 64, 65, 66, 318, 319])
                new = rng.choice([AIR, STONE, WATER, SLAB_TOP, SLAB_BOTTOM, SLAB_WET_BOTTOM,
                                  SLAB_DOUBLE, GLOWSTONE, FURNACE_LIT, FENCE_DRY])
                alter(x, y, z, new)
    finally:
        lib.mc_light_domain_destroy(domain)
        lib.mc_light_destroy(light)
        lib.mc_store_destroy(store)
    print('Direction, ordinary sky loss, complementary faces, state emitters, and 150 incremental parity cases passed')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('bridge', type=Path)
    run(parser.parse_args().bridge)
