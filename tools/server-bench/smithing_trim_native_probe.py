#!/usr/bin/env python3
"""Verify the native smithing_trim recipe records against the vanilla 1.21.11 data pack.

Loads the recipe table through the built bridge DLL (the same table the smithing planner
reads) and compares every smithing_trim record with the original jar JSON. Also checks the
trim pattern/material wire tables, which must match the shipped registries in order.

Expectations come only from the vanilla jar and the decompiled data pack, never from the
implementation.
"""
import argparse
import ctypes
import json
import re
import sys
import tempfile
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_DLL = ROOT / 'build/native/msvc-x64-rel/mcchajian_bridge.dll'
DEFAULT_JAR = Path('J:/MC-chajian/build/tmp/server-1.21.11.jar')
DATA = Path('J:/MC-chajian/build/tmp/decompiled/data/minecraft')


class RecipeInfo(ctypes.Structure):
    _fields_ = [('id', ctypes.c_char * 128), ('type', ctypes.c_char * 48),
                ('namespace_id', ctypes.c_char * 64), ('result', ctypes.c_char * 64),
                ('result_count', ctypes.c_uint32), ('ingredient_count', ctypes.c_uint32),
                ('supported', ctypes.c_uint32), ('reserved', ctypes.c_uint32)]


class RecipeRecord(ctypes.Structure):
    _fields_ = [('info', RecipeInfo), ('ingredients', (ctypes.c_char * 64) * 9)]


def text(arr):
    return bytes(arr).decode('utf8', 'replace').rstrip('\x00')


def vanilla_trims(jar):
    """template -> (pattern, base, addition) for every smithing_trim recipe in the jar."""
    rows = {}
    with ZipFile(jar) as z:
        for path in sorted(z.namelist()):
            if not (path.startswith('data/minecraft/recipe/') and path.endswith('.json')):
                continue
            r = json.loads(z.read(path))
            if r.get('type') != 'minecraft:smithing_trim':
                continue
            rows[r['template']] = (r['pattern'], r['base'], r['addition'])
    return rows


def cpp_table(path, name):
    src = path.read_text(encoding='utf-8')
    m = re.search(name + r'\{(.*?)\};', src, re.S)
    assert m, f'{name} not found in {path}'
    return re.findall(r'"(minecraft:[^"]+)"', m.group(1))


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--dll', type=Path, default=DEFAULT_DLL)
    ap.add_argument('--jar', type=Path, default=DEFAULT_JAR)
    ap.add_argument('--data', type=Path, default=DATA)
    args = ap.parse_args()
    if not args.jar.is_file():
        print('SKIP: vanilla jar not available at ' + str(args.jar))
        return 2
    if not args.dll.is_file():
        print('SKIP: bridge DLL not built at ' + str(args.dll))
        return 2

    lib = ctypes.CDLL(str(args.dll))
    lib.mc_datapack_recipes_load.restype = ctypes.c_int
    lib.mc_datapack_recipes_load.argtypes = [ctypes.c_char_p]
    lib.mc_datapack_recipe_count.restype = ctypes.c_int
    lib.mc_datapack_recipe_records.restype = ctypes.POINTER(RecipeRecord)

    tmp = Path(tempfile.mkdtemp(prefix='trim-native-', dir=ROOT / 'build'))
    total = lib.mc_datapack_recipes_load(str(tmp).encode())
    if total <= 0:
        print('SKIP: recipe table not loadable through the DLL')
        return 2
    records = lib.mc_datapack_recipe_records()

    failures = []

    def check(cond, message):
        if cond:
            print('PASS ' + message)
        else:
            print('FAIL ' + message)
            failures.append(message)

    # 1) Record-level comparison against the jar.
    want = vanilla_trims(args.jar)
    got = {}
    for i in range(total):
        rec = records[i]
        if text(rec.info.type) != 'minecraft:smithing_trim':
            continue
        got[text(rec.ingredients[0])] = (text(rec.ingredients[3]), text(rec.ingredients[1]),
                                         text(rec.ingredients[2]))
    check(len(got) == len(want) == 18,
          f'table holds all 18 vanilla smithing_trim recipes (got {len(got)}, jar {len(want)})')
    mismatched = [k for k in want if got.get(k) != want[k]]
    for key in mismatched[:3]:
        print(f'  {key}: got {got.get(key)!r} want {want[key]!r}')
    check(not mismatched,
          'every record carries the vanilla template/base/addition/pattern (slot 3 = pattern)')

    # 2) Wire tables must match the shipped registries, order included.
    smithing_cpp = ROOT / 'native/src/world/smithing.cpp'
    patterns = cpp_table(smithing_cpp, 'kTrimPatterns')
    materials = cpp_table(smithing_cpp, 'kTrimMaterials')
    data_patterns = sorted('minecraft:' + p.stem for p in (args.data / 'trim_pattern').glob('*.json'))
    data_materials = sorted('minecraft:' + p.stem for p in (args.data / 'trim_material').glob('*.json'))
    check(patterns == data_patterns, 'kTrimPatterns matches the trim_pattern registry (18, order)')
    check(materials == data_materials,
          'kTrimMaterials matches the trim_material registry (11, order)')

    # 3) Materials are registry ids, not item ids: the item table must come from the tag.
    tag_path = args.data / 'tags/item/trim_materials.json'
    tag_items = json.loads(tag_path.read_text(encoding='utf-8'))['values']
    item_table = cpp_table(smithing_cpp, 'kTrimMaterialItems')
    check(item_table == tag_items,
          'kTrimMaterialItems matches #minecraft:trim_materials (gold -> gold_ingot, etc.)')
    check('minecraft:gold_ingot' in item_table and 'minecraft:gold' not in item_table,
          'material lookup uses real item ids, not registry ids')

    print('RESULT: ' + ('PASS' if not failures else f'FAIL ({len(failures)})'))
    return 0 if not failures else 1


if __name__ == '__main__':
    sys.exit(main())
