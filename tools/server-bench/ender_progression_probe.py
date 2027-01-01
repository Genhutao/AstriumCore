#!/usr/bin/env python3
"""Check the procedural resource sample and the real 774 recipe registry in a fresh bridge.

No source regions are opened for writing. This probe checks the resource and
recipe stages, not player inputs. mob_ghast_self_test exercises the actual
kill/drop path; natural_dimension_probe exercises player-facing natural spawns.
"""
from __future__ import annotations

import argparse
from array import array
from collections import Counter
import ctypes as ct
import json
import os
from pathlib import Path
import tempfile

import cooking_lookup_probe as cooking
from worldgen_probe import Bridge, Checks, DEFAULT_DLL, FIXTURE_CANDIDATES, leveldat_seed, stage_world


def recipes(dll, checks):
    craft = dll.crafting_find_recipe
    craft.argtypes = [ct.POINTER(ct.c_char_p), ct.c_char_p, ct.c_size_t, ct.POINTER(ct.c_int)]
    craft.restype = ct.c_int
    count = dll.mc_datapack_recipes_load_vanilla()
    checks.check('progression.vanilla_registry', count > 0, count)

    def recipe(label, goal, amount, *cells):
        grid = (ct.c_char_p * 9)(*[('minecraft:' + v).encode() if v else None for v in cells])
        output = ct.create_string_buffer(128)
        size = ct.c_int()
        ok = craft(grid, output, len(output), ct.byref(size))
        actual = (output.value.decode(), size.value) if ok else None
        expected = ('minecraft:' + goal, amount) if goal else None
        checks.check('progression.' + label, actual == expected,
                     {'grid': cells, 'expected': expected, 'actual': actual})

    planks = 'oak_planks'
    recipe('planks', planks, 4, 'oak_log')
    recipe('workbench', 'crafting_table', 1, planks, planks, '', planks, planks)
    recipe('sticks', 'stick', 4, planks, '', '', planks)
    for material, head in ((planks, 'wooden'), ('cobblestone', 'stone'), ('iron_ingot', 'iron'), ('diamond', 'diamond')):
        item = head + '_pickaxe'
        recipe(item, item, 1, material, material, material, '', 'stick', '', '', 'stick')
    recipe('furnace', 'furnace', 1, *(['cobblestone'] * 4 + [''] + ['cobblestone'] * 4))
    for src, goal in (('oak_log', 'charcoal'), ('raw_iron', 'iron_ingot'), ('iron_ore', 'iron_ingot'),
                      ('deepslate_iron_ore', 'iron_ingot'), ('sand', 'glass'), ('red_sand', 'glass')):
        result = cooking.lookup(dll, 0, 'minecraft:' + src)
        checks.check('progression.smelt_' + src, result == ('minecraft:' + goal, 1), result)
    checks.check('progression.glass_requires_furnace',
                 all(cooking.lookup(dll, oven, 'minecraft:sand') is None for oven in (1, 2)))
    recipe('bucket', 'bucket', 1, 'iron_ingot', '', 'iron_ingot', '', 'iron_ingot')
    recipe('flint_and_steel', 'flint_and_steel', 1, 'iron_ingot', 'flint')
    recipe('powder', 'blaze_powder', 2, 'blaze_rod')
    recipe('pearl', 'ender_eye', 1, 'ender_pearl', 'blaze_powder')
    recipe('shapeless_eye', 'ender_eye', 1, '', '', 'blaze_powder', '', '', '', 'ender_pearl')
    recipe('reject_unpowdered_rod', None, 0, 'ender_pearl', 'blaze_rod')
    crystal = ['glass'] * 9
    crystal[4], crystal[7] = 'ender_eye', 'ghast_tear'
    recipe('end_crystal', 'end_crystal', 1, *crystal)
    for index, substitute in ((0, ''), (4, 'ender_pearl'), (7, 'gunpowder'), (7, '')):
        wrong = crystal.copy()
        wrong[index] = substitute
        recipe(f'reject_crystal_{index}_{substitute or "missing"}', None, 0, *wrong)
    crystal[1], crystal[7] = crystal[7], crystal[1]
    recipe('reject_inverted_crystal', None, 0, *crystal)


def regions(b, fixture, base, checks):
    # Deliberately copy zero region files. A flat fixture spawn must not feed
    # any block into this fresh 9x9 sample of the procedural generator.
    root = stage_world(base / 'generated', fixture, patch_noise=True, region_files=[])
    seed = leveldat_seed(root)
    def census(store, chunks, sections):
        states = Counter()
        for cx, cz in chunks:
            rc, message = b.load_chunk(store, cx, cz)
            if rc:
                raise RuntimeError((cx, cz, message))
            for index in sections:
                ptr = b.lib.mc_store_section_ptr(store, cx, cz, index)
                if ptr:
                    states.update(array('H', ct.string_at(ptr, 8192)))
        blocks = Counter()
        for state, count in states.items():
            blocks[b.block_name(state)] += count
        return blocks

    world = b.new_store(root / 'region', 0, 0, 1, 1)
    blocks = census(world, ((x, z) for x in range(-4, 5) for z in range(-4, 5)), range(24))
    # Fixed seed from world-20261209. A four-crystal resurrection consumes 28
    # sand, four eyes and four tears. A first portal can take twelve more eyes.
    for name, need in (('oak_log', 8), ('stone', 11), ('coal_ore', 5), ('water', 1),
                       ('gravel', 10), ('lava', 10), ('sand', 28), ('end_portal_frame', 12)):
        checks.check('progression.world.' + name, blocks[name] >= need,
                     {'blocks': blocks[name], 'needed': need, 'seed': seed})
    for name, need in (('iron_ore', 7), ('diamond_ore', 3)):
        n = blocks[name] + blocks['deepslate_' + name]
        checks.check('progression.world.' + name, n >= need, n)

    region = root / 'DIM-1' / 'region'
    region.mkdir(parents=True)
    nether = b.new_store(region, 0, 0, 1, 1, dimension=1)
    group = [(x, z) for x in range(-4, 4) for z in range(-2, 3)]
    blocks = census(nether, group, range(4, 12))
    checks.check('progression.nether.ripe_wart', blocks['nether_wart'] == 56, blocks['nether_wart'])
    # Verify a 4x4 body hovering two cells above the cavern floor can actually
    # be sampled in this world. Exclude the boundary and any submerged floor.
    surfaces = {'netherrack', 'basalt', 'blackstone', 'soul_soil'}
    seen = []
    for x in range(-60, 61, 4):
        if len(seen) >= 8:
            break
        for z in range(-28, 45, 4):
            y = next((y for y in range(73, 30, -1) if b.get(nether, x, y, z)), None)
            if y is None or b.block_name(b.get(nether, x, y, z)) not in surfaces:
                continue
            if all(not b.get(nether, x + dx, y + dy, z + dz)
                   for dx in range(-2, 3) for dz in range(-2, 3) for dy in range(1, 7)):
                seen.append((x, y + 3, z))
                break
    checks.check('progression.nether.ghast_clearance', len(seen) >= 2, seen)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dll', type=Path, default=DEFAULT_DLL)
    parser.add_argument('--world-dir', type=Path)
    parser.add_argument('--out', type=Path)
    args = parser.parse_args()
    fixture = args.world_dir or next(p for p in FIXTURE_CANDIDATES if (p / 'level.dat').is_file())
    for key in ('MCCHAJIAN_WORLDGEN', 'MCCHAJIAN_WORLDGEN_SEED'):
        os.environ.pop(key, None)
    checks = Checks()
    recipes(cooking.bridge(args.dll), checks)
    b = Bridge(args.dll)
    if args.out:
        args.out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.out) as staging:
        try:
            regions(b, fixture, Path(staging), checks)
        finally:
            b.close_stores()
    if args.out:
        (args.out / 'progression.json').write_text(json.dumps(checks.rows, indent=2), encoding='utf8')
    print(f'Progression: {len(checks.rows)-checks.failures}/{len(checks.rows)}')
    return int(checks.failures != 0)


if __name__ == '__main__':
    raise SystemExit(main())
