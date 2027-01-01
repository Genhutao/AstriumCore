"""Compare native cooking lookups to a local 1.21.11 vanilla server JAR.

Run in a fresh process. The bridge uses a process-wide boot-time recipe table.
The test never executes code from the JAR and only reads recipe and tag JSON.
"""
from __future__ import annotations

import argparse
import ctypes as c
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile

KINDS = ('minecraft:smelting', 'minecraft:blasting', 'minecraft:smoking')


def expand(archive, ingredient, active=frozenset()):
    if isinstance(ingredient, list):
        for value in ingredient:
            yield from expand(archive, value, active)
    elif isinstance(ingredient, str) and ingredient.startswith('#'):
        if ingredient in active:
            raise ValueError('cyclic tag ' + ingredient)
        namespace, path = ingredient[1:].split(':', 1)
        data = json.loads(archive.read(f'data/{namespace}/tags/item/{path}.json'))
        yield from expand(archive, data['values'], active | {ingredient})
    elif isinstance(ingredient, str):
        yield ingredient
    else:
        raise ValueError(f'unexpected item reference {ingredient!r}')


def read_recipes(server):
    expected, count = {}, 0
    with ZipFile(server) as archive:
        for path in sorted(archive.namelist()):
            if not (path.startswith('data/minecraft/recipe/') and path.endswith('.json')):
                continue
            recipe = json.loads(archive.read(path))
            if recipe['type'] not in KINDS:
                continue
            count += 1
            family = KINDS.index(recipe['type'])
            result = recipe['result']
            out = result['id'], result.get('count', 1)
            for item in expand(archive, recipe['ingredient']):
                if expected.setdefault((family, item), out) != out:
                    raise ValueError(f'overlapping recipes for {item}')
    if count != 107:
        raise ValueError(f'expected 107 furnace-family recipes in 1.21.11, got {count}')
    return expected


def bridge(path):
    dll = c.CDLL(str(path.resolve()))

    def bind(name, out, *args):
        f = getattr(dll, name)
        f.restype, f.argtypes = out, args

    bind('mc_datapack_recipes_load_vanilla', c.c_int)
    bind('mc_datapack_recipes_load', c.c_int, c.c_char_p)
    bind('furnace_item_name_by_id', c.c_char_p, c.c_int)
    bind('furnace_item_is_smeltable_id', c.c_int, c.c_int, c.c_int)
    bind('furnace_find_recipe', c.c_int, c.c_int, c.c_char_p, c.c_char_p,
         c.c_size_t, c.POINTER(c.c_int))
    return dll


def lookup(dll, family, item, capacity=64):
    buf = c.create_string_buffer(b'untouched', 64)
    count = c.c_int(-7)
    ok = dll.furnace_find_recipe(family, item.encode(), buf, capacity, c.byref(count))
    if ok:
        return buf.value.decode(), count.value
    if buf.value != b'untouched' or count.value != -7:
        raise ValueError('lookup changed caller output on failure')
    return None


def verify_pack(dll, root, failures):
    folder = root / 'datapacks' / 'test'
    recipes = folder / 'data' / 'probe' / 'recipe'
    recipes.mkdir(parents=True)
    (folder / 'pack.mcmeta').write_text(json.dumps({
        'pack': {'pack_format': 94, 'description': 'cooking probe'}}), encoding='utf-8')
    recipe = recipes / 'ingots.json'
    options = ['probe:raw', 'minecraft:clay_ball', 'minecraft:oak_log']
    data = dict(type=KINDS[0], ingredient=options, result=dict(id='minecraft:copper_ingot', count=2),
                cookingtime=7, experience=1.25)
    recipe.write_text(json.dumps(data), encoding='utf-8')
    for name, field, value in [('zero', 'cookingtime', 0), ('negative', 'experience', -3),
                               ('fraction', 'cookingtime', 0.2), ('overflow', 'cookingtime', 32768)]:
        invalid = dict(data, ingredient=f'probe:{name}')
        invalid[field] = value
        (recipes / (name + '.json')).write_text(json.dumps(invalid), encoding='utf-8')
    for key, result in [('minecraft:copper_ingot', 2), ('minecraft:diamond', 1)]:
        data['result'] = dict(id=key, count=result)
        recipe.write_text(json.dumps(data), encoding='utf-8')
        if dll.mc_datapack_recipes_load(str(root).encode()) < 0:
            raise ValueError('failed to load scratch datapack')
        for item in options:
            if lookup(dll, 0, item) != (key, result):
                failures.append(f'boot reload of {item} expected {key} x {result}')
            if lookup(dll, 1, item) is not None:
                failures.append(f'wrong family for {item}')
        for name in ('zero', 'negative', 'fraction', 'overflow'):
            if lookup(dll, 0, 'probe:' + name) is not None:
                failures.append(f'accepted invalid recipe {name}')
    if dll.mc_datapack_recipes_load_vanilla() < 0 or lookup(dll, 0, 'probe:raw') is not None:
        failures.append('unloaded datapack is still active')
    if lookup(dll, 0, 'minecraft:oak_log') != ('minecraft:charcoal', 1):
        failures.append('vanilla tag lookup not restored')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--bridge', type=Path, required=True)
    parser.add_argument('--server-jar', type=Path, required=True)
    args = parser.parse_args()
    os.environ.pop('MCCHAJIAN_MODS_DIR', None)
    os.environ.pop('MCCHAJIAN_RECIPE_DUMP', None)
    expected = read_recipes(args.server_jar)
    dll = bridge(args.bridge)
    if dll.mc_datapack_recipes_load_vanilla() <= 0:
        raise ValueError('failed to load vanilla data')
    failures, hits = [], 0
    for item_id in range(1505):
        item = dll.furnace_item_name_by_id(item_id).decode()
        for family in range(len(KINDS)):
            actual = lookup(dll, family, item)
            target = expected.get((family, item))
            by_id = dll.furnace_item_is_smeltable_id(item_id, family)
            if actual != target or by_id != int(target is not None):
                failures.append(f'{KINDS[family]} {item} expected {target}, got {actual} flag {by_id}')
            if actual:
                hits += 1
    if hits != len(expected):
        failures.append(f'got {hits} matches, expected {len(expected)}')
    for bad in (-1, 1505, 0x7fff_ffff):
        if dll.furnace_item_is_smeltable_id(bad, 0):
            failures.append(f'unexpected ingredient id {bad}')
    for family, cap in [(-1, 64), (3, 64), (0, 0), (0, len('minecraft:glass'))]:
        if lookup(dll, family, 'minecraft:sand', cap) is not None:
            failures.append(f'accepted invalid family/capacity {family} {cap}')
    print(f'4515 item/family pairs, {hits}/{len(expected)} matches, {len(failures)} vanilla errors')
    with TemporaryDirectory(prefix='astrium-cooking-') as directory:
        verify_pack(dll, Path(directory), failures)
    for failure in failures[:8]:
        print('FAIL', failure)
    if failures:
        raise SystemExit(f'FAIL {len(failures)} differences')
    print('PASS cooking lookup, buffer bounds, alternative inputs, custom items and serial reloads')


if __name__ == '__main__':
    main()
