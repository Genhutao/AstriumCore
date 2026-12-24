#!/usr/bin/env python3
"""Item-tag C ABI probe (ctypes 直调 mcchajian_bridge.dll，无需 JVM/host).

Round 100 (第 138 轮)：验证 native/src/world/item_tags_data.cpp 生成的 vanilla core
datapack item tag 成员表（198 tag + 22 个影子 ItemTags 字段名别名 = 220 表项）与
mc_item_tag_contains / mc_item_tag_is_known / mc_item_tag_count。

用法：
  python -B -X utf8 tools/server-bench/item_tags_probe.py \
      --dll build/native/msvc-x64-rel/mcchajian_bridge.dll
"""
from __future__ import annotations

import argparse
import ctypes
import sys
from pathlib import Path

CASES = [
    # (tag, item, expected)
    ('minecraft:logs', 'minecraft:oak_log', 1),
    ('minecraft:logs', 'minecraft:acacia_wood', 1),
    ('minecraft:logs', 'minecraft:stone', 0),
    ('minecraft:logs', 'minecraft:oak_planks', 0),
    ('minecraft:oak_logs', 'minecraft:oak_log', 1),
    ('minecraft:oak_logs', 'minecraft:oak_log', 1),
    ('minecraft:oak_logs', 'minecraft:birch_log', 0),
    ('minecraft:logs_that_burn', 'minecraft:oak_log', 1),
    ('minecraft:logs_that_burn', 'minecraft:crimson_stem', 0),
    ('minecraft:planks', 'minecraft:oak_planks', 1),
    ('minecraft:planks', 'minecraft:oak_log', 0),
    ('minecraft:arrows', 'minecraft:arrow', 1),
    ('minecraft:arrows', 'minecraft:tipped_arrow', 1),
    ('minecraft:arrows', 'minecraft:bow', 0),
    ('minecraft:stone_tool_materials', 'minecraft:cobblestone', 1),
    ('minecraft:stone_tool_materials', 'minecraft:stone', 0),
    ('minecraft:fox_food', 'minecraft:sweet_berries', 1),
    ('minecraft:fox_food', 'minecraft:glow_berries', 1),
    ('minecraft:fox_food', 'minecraft:apple', 0),
    # nested expansion: enchantable/armor -> #head_armor -> iron_helmet
    ('minecraft:enchantable/head_armor', 'minecraft:iron_helmet', 1),
    ('minecraft:enchantable/head_armor', 'minecraft:iron_boots', 0),
    ('minecraft:enchantable/armor', 'minecraft:iron_helmet', 1),
    ('minecraft:enchantable/armor', 'minecraft:diamond_chestplate', 1),
    ('minecraft:enchantable/armor', 'minecraft:iron_sword', 0),
    ('minecraft:enchantable/bow', 'minecraft:bow', 1),
    ('minecraft:enchantable/bow', 'minecraft:arrow', 0),
    # shadow ItemTags field-name aliases
    ('minecraft:head_armor_enchantable', 'minecraft:iron_helmet', 1),
    ('minecraft:armor_enchantable', 'minecraft:diamond_chestplate', 1),
    ('minecraft:bow_enchantable', 'minecraft:bow', 1),
    ('minecraft:note_block_top_instruments', 'minecraft:zombie_head', 1),
    ('minecraft:noteblock_top_instruments', 'minecraft:zombie_head', 1),
    ('minecraft:noteblock_top_instruments', 'minecraft:stone', 0),
    # copper items are in some item tags (e.g. copper chest armor) but unmapped stack-side
    ('minecraft:enchantable/armor', 'minecraft:copper_helmet', 1),
    ('minecraft:nope', 'minecraft:oak_log', 0),
    ('minecraft:logs', 'minecraft:nope', 0),
    ('minecraft:logs', 'oak_log', 0),  # 表内为完整 id；短名由 Java 侧 ShadowItemNames 提供
]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--dll', default='build/native/msvc-x64-rel/mcchajian_bridge.dll')
    args = ap.parse_args()
    lib = ctypes.CDLL(str(Path(args.dll).resolve()))
    lib.mc_item_tag_count.restype = ctypes.c_uint32
    lib.mc_item_tag_contains.argtypes = [ctypes.c_char_p, ctypes.c_char_p]
    lib.mc_item_tag_contains.restype = ctypes.c_int
    lib.mc_item_tag_is_known.argtypes = [ctypes.c_char_p]
    lib.mc_item_tag_is_known.restype = ctypes.c_int

    passed = 0
    failed = 0
    count = lib.mc_item_tag_count()
    ok = count == 220
    print(('PASS' if ok else 'FAIL') + ' item tag table count == 220 (got %d)' % count)
    passed += 1 if ok else 0
    failed += 0 if ok else 1
    for tag, item, want in CASES:
        got = lib.mc_item_tag_contains(tag.encode(), item.encode())
        ok = got == want
        print(('PASS' if ok else 'FAIL') + ' contains(%s, %s) == %d (got %d)'
              % (tag, item, want, got))
        passed += 1 if ok else 0
        failed += 0 if ok else 1
    for tag, want in (('minecraft:logs', 1), ('minecraft:bow_enchantable', 1),
                      ('minecraft:note_block_top_instruments', 1),
                      ('minecraft:nope', 0)):
        got = lib.mc_item_tag_is_known(tag.encode())
        ok = got == want
        print(('PASS' if ok else 'FAIL') + ' is_known(%s) == %d (got %d)'
              % (tag, want, got))
        passed += 1 if ok else 0
        failed += 0 if ok else 1
    print('[item-tags] %d passed, %d failed; count=%d' % (passed, failed, count))
    print('RESULT: %s (%d checks)' % ('PASS' if failed == 0 else 'FAIL', passed + failed))
    return 0 if failed == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
