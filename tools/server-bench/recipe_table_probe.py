"""Exhaustively check vanilla crafting variants, item lookups and table replacement.

Loads a local DLL in a separate process. Input recipes, item IDs and tags come
from extracted vanilla JSON, not the generated flat ABI table. No world is edited.
"""
import argparse
import ctypes as ct
from itertools import product
import json
import os
from pathlib import Path
import statistics
import tempfile
import time

ROOT = Path(__file__).resolve().parents[2]
VANILLA = 'minecraft:'
GRID = ct.c_char_p * 9


def load_library(path):
    lib = ct.CDLL(str(path.resolve()))
    text, integer, size = ct.c_char_p, ct.c_int, ct.c_size_t
    for name, ret, args in (
        ('mc_datapack_recipes_load_vanilla', integer, []),
        ('mc_datapack_recipes_load', integer, [text]),
        ('mc_datapack_recipe_count', integer, []),
        ('crafting_find_recipe', integer, [ct.POINTER(text), text, size, ct.POINTER(integer)]),
        ('furnace_item_in_tag', integer, [text, text]),
        ('furnace_item_id_by_name', integer, [text]),
        ('furnace_item_name_by_id', text, [integer]),
        ('furnace_fuel_ticks', integer, [text, ct.POINTER(integer)])):
        fn = getattr(lib, name)
        fn.argtypes = args
        fn.restype = ret
    if lib.mc_datapack_recipes_load_vanilla() != 1470:
        raise AssertionError('expected the unmodified 1.21.11 registry')
    return lib


def wire(items):
    return GRID(*(item.encode() if item else None for item in items))


def call(lib, data, cap=64):
    buf = ct.create_string_buffer(64)
    count = ct.c_int(-1)
    if lib.crafting_find_recipe(data, buf, cap, ct.byref(count)):
        return buf.value.decode(), count.value
    if buf.value or count.value != -1:
        raise AssertionError('mutated output on failed lookup')
    return None


def choices(value, tags):
    if not value:
        return [None]
    if isinstance(value, list):
        return [item for part in value for item in choices(part, tags)]
    if value.startswith('#minecraft:'):
        return [VANILLA + item for item in tags[value[11:]]]
    return [value]


def samples(recipe, tags):
    # Exercise all translations and mirrors with every tag member and
    # alternative at each position. Other positions use a known match.
    if 'pattern' in recipe:
        pattern = recipe['pattern']
        height, width = len(pattern), len(pattern[0])
        cells = [recipe['key'].get(letter) for row in pattern for letter in row]
        positions = []
        for left, top, mirrored in product(range(4 - width), range(4 - height), (False, True)):
            positions.append([(top + i // width) * 3 + left +
                              (width - 1 - i % width if mirrored else i % width) for i in range(len(cells))])
    elif 'ingredients' in recipe:
        cells = recipe['ingredients']
        positions = [list(range(len(cells))), list(range(8, 8 - len(cells), -1)),
                     [4, 0, 8, 1, 7, 2, 6, 3, 5][:len(cells)]]
    else:
        cells = [recipe['input'], recipe['material']]
        positions = [[0, 1], [4, 8], [8, 2]]
    values = [choices(item, tags) for item in cells]
    initial = [options[0] for options in values]
    emitted = set()
    for order in positions:
        for i, options in enumerate(values):
            for choice in options:
                grid = [None] * 9
                for j, target in enumerate(order):
                    grid[target] = choice if i == j else initial[j]
                row = tuple(grid)
                if row not in emitted:
                    emitted.add(row)
                    yield row


def fixture(lib):
    with tempfile.TemporaryDirectory(prefix='craft-pack-') as folder:
        path = Path(folder) / 'datapacks/custom'
        path.mkdir(parents=True)
        (path / 'pack.mcmeta').write_text(json.dumps({'pack': {'description': 'probe', 'pack_format': 94}}))
        data = path / 'data/minecraft/recipe'
        data.mkdir(parents=True)
        recipe = {'type': 'minecraft:crafting_shapeless',
                  'ingredients': [['probe:red', 'probe:green'], 'probe:red', '#minecraft:planks'],
                  'result': {'id': 'minecraft:emerald', 'count': 3}}
        row = data / 'oak_planks.json'
        row.write_text(json.dumps(recipe))
        if lib.mc_datapack_recipes_load(os.fsencode(folder)) < 0:
            raise AssertionError('failed to load test data pack')
        valid = wire(['probe:red', 'probe:green', 'minecraft:oak_planks'])
        invalid = wire(['probe:green', 'probe:green', 'minecraft:oak_planks'])
        oak = wire(['minecraft:oak_log'])
        assert call(lib, valid) == ('minecraft:emerald', 3), call(lib, valid)
        assert call(lib, valid, 2) is None and call(lib, invalid) is None
        assert call(lib, oak) is None, 'stale vanilla index'
        recipe.update(ingredients=['probe:violet'])
        row.write_text(json.dumps(recipe))
        assert lib.mc_datapack_recipes_load(os.fsencode(folder)) > 0
        assert call(lib, valid) is None, 'stale alternatives'
        assert call(lib, wire(['probe:violet'])) == ('minecraft:emerald', 3)
        row.write_text(json.dumps({'type': 'minecraft:crafting_transmute',
            'input': ['probe:base', 'probe:alternate'], 'material': ['probe:red', 'probe:blue'],
            'result': {'id': 'probe:changed'}}))
        assert lib.mc_datapack_recipes_load(os.fsencode(folder)) > 0
        assert call(lib, wire(['probe:blue', None, 'probe:alternate'])) == ('probe:changed', 1)
        assert call(lib, wire(['probe:red', 'probe:blue'])) is None
        assert lib.mc_datapack_recipes_load_vanilla() == 1470
        assert call(lib, oak) == ('minecraft:oak_planks', 4)
        assert call(lib, valid) is None


def benchmark(lib, rows, rounds):
    fn = lib.crafting_find_recipe
    buf = ct.create_string_buffer(64)
    count = ct.c_int()
    timings = []
    total = 0
    for i in range(rounds + 1):
        start = time.perf_counter_ns()
        hits = 0
        for data in rows:
            hits += fn(data, buf, 64, ct.byref(count))
        elapsed = time.perf_counter_ns() - start
        if i:
            timings.append(elapsed)
        if total and hits != total:
            raise AssertionError('nondeterministic result')
        total = hits
    return {'queries': len(rows), 'hits': total, 'samples': rounds,
            'median_ms': round(statistics.median(timings) / 1e6, 3)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dll', type=Path, required=True)
    parser.add_argument('--baseline', type=Path)
    parser.add_argument('--mcdata', type=Path, default=ROOT / 'reference/mcdata')
    parser.add_argument('--out', type=Path)
    parser.add_argument('--rounds', type=int, default=5)
    parser.add_argument('--transmute', action='store_true')
    args = parser.parse_args()
    os.environ.pop('MCCHAJIAN_MODS_DIR', None)
    os.environ.pop('MCCHAJIAN_RECIPE_DUMP', None)
    read = lambda file: json.loads(file.read_text('utf8'))
    tags, items = (read(args.mcdata / filename) for filename in ('item_tags.json', 'items.json'))
    lib = load_library(args.dll)
    results = {}
    names = {row['name']: row['id'] for row in items}
    assert len(names) == 1505
    fuel = {}
    for name, index in names.items():
        key = (VANILLA + name).encode()
        assert lib.furnace_item_id_by_name(key) == index
        assert lib.furnace_item_name_by_id(index) == key
        ticks = ct.c_int(-1)
        if lib.furnace_fuel_ticks(key, ct.byref(ticks)):
            fuel[name] = ticks.value
        else:
            assert ticks.value == -1
        assert lib.furnace_item_id_by_name(key + b'/unknown') == -1
    assert len(fuel) == 280 and fuel['bamboo'] == 50 and fuel['oak_planks'] == 300
    assert fuel['oak_slab'] == 150 and fuel['white_carpet'] == 67 and fuel['cherry_boat'] == 1200
    assert fuel['spruce_hanging_sign'] == 800 and not set(tags['non_flammable_wood']).intersection(fuel)
    assert not lib.furnace_item_name_by_id(-1) and not lib.furnace_item_name_by_id(1505)
    assert lib.furnace_item_id_by_name(None) == -1
    members = 0
    for tag, group in tags.items():
        keys = (tag.encode(), ('#minecraft:' + tag).encode())
        expected = set(group)
        for name in names:
            item = (VANILLA + name).encode()
            if bool(lib.furnace_item_in_tag(keys[1], item)) != (name in expected):
                raise AssertionError((tag, name))
        for name in group:
            item = (VANILLA + name).encode()
            assert lib.furnace_item_in_tag(keys[0], item)
            assert not lib.furnace_item_in_tag(('probe:' + tag).encode(), item)
            members += 1
    results.update(items=len(items), fuel=len(fuel), tags=len(tags), members=members,
                   tag_tests=len(tags) * len(items))
    print('PASS lookup', results, flush=True)
    cases = {}
    baseline = []
    recipes = alternatives = 0
    unchanged = set()
    for path in sorted((args.mcdata / 'recipes').glob('*.json')):
        recipe = read(path)
        if recipe['type'] not in ('minecraft:crafting_shapeless', 'minecraft:crafting_shaped'):
            if not args.transmute or recipe['type'] != 'minecraft:crafting_transmute':
                continue
        recipes += 1
        result = recipe['result']
        expected = (result['id'], result.get('count', 1))
        ingredients = recipe.get('ingredients', recipe.get('key', {}).values())
        alternatives += sum(isinstance(item, list) for item in ingredients)
        for i, grid in enumerate(samples(recipe, tags)):
            if recipe['type'] == 'minecraft:crafting_transmute' and result['id'] in grid:
                unchanged.add(grid)
                continue
            cases.setdefault(grid, set()).add(expected)
            if i == 0 and recipe['type'] != 'minecraft:crafting_transmute':
                baseline.append(wire(grid))
                miss = list(grid)
                miss[next(j for j, item in enumerate(grid) if item)] = 'probe:unused'
                baseline.append(wire(miss))
    assert recipes == (1058 if args.transmute else 1026)
    bad = []
    for grid, expected in cases.items():
        result = call(lib, wire(grid))
        if result not in expected:
            bad.append((grid, sorted(expected), result))
    if bad:
        print('mismatches', len(bad), len(cases), flush=True)
        print('results affected', sorted(set(x[1][0][0] for x in bad))[:48], flush=True)
        raise AssertionError(bad[:3])
    assert call(lib, wire([])) is None
    if args.transmute:
        assert len(unchanged) == 32 * 3
        for grid in unchanged:
            assert call(lib, wire(grid)) is None, ('identity dye', grid)
    results.update(recipes=recipes, variants=len(cases), alternatives=alternatives,
                   rejected_identity=len(unchanged))
    print('PASS variants', results, flush=True)
    if args.baseline:
        old = load_library(args.baseline)
        results['before'] = benchmark(old, baseline, args.rounds)
    results['after'] = benchmark(lib, baseline, args.rounds)
    print('PASS queries', results, flush=True)
    fixture(lib)
    results['replaced'] = True
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps(results, indent=2) + '\n', encoding='utf8')
    print('PASS recipe replacement')


if __name__ == '__main__':
    main()
