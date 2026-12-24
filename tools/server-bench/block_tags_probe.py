#!/usr/bin/env python3
"""Block-tag C ABI probe (纯 ctypes 直调 mcchajian_bridge.dll，无需 JVM/host).

Round 99 (第 137 轮)：验证 native/src/world/block_tags_data.cpp 生成的 vanilla
core datapack block tag 成员表（204 tag / 4494 成员 + 5 个影子 BlockTags 字段名别名）
与 mc_block_tag_contains / mc_block_tag_contains_name / mc_block_tag_is_known。

用法：
  python -B -X utf8 tools/server-bench/block_tags_probe.py \
      --dll build/native/msvc-x64-rel/mcchajian_bridge.dll
"""
from __future__ import annotations

import argparse
import ctypes
import sys
from pathlib import Path

CASES = [
    # (tag, block, expected)
    ('minecraft:logs', 'minecraft:oak_log', 1),
    ('minecraft:logs', 'minecraft:acacia_wood', 1),
    ('minecraft:logs', 'minecraft:stone', 0),
    ('minecraft:logs', 'minecraft:oak_leaves', 0),
    ('minecraft:oak_logs', 'minecraft:oak_log', 1),
    ('minecraft:oak_logs', 'minecraft:birch_log', 0),
    ('minecraft:leaves', 'minecraft:oak_leaves', 1),
    ('minecraft:leaves', 'minecraft:oak_log', 0),
    ('minecraft:fire', 'minecraft:fire', 1),
    ('minecraft:fire', 'minecraft:soul_fire', 1),
    ('minecraft:fire', 'minecraft:torch', 0),
    ('minecraft:stone_bricks', 'minecraft:stone_bricks', 1),
    ('minecraft:stone_bricks', 'minecraft:mossy_stone_bricks', 1),
    ('minecraft:stone_bricks', 'minecraft:stone', 0),
    ('minecraft:crops', 'minecraft:wheat', 1),
    ('minecraft:crops', 'minecraft:carrots', 1),
    ('minecraft:crops', 'minecraft:potatoes', 1),
    ('minecraft:crops', 'minecraft:beetroots', 1),
    ('minecraft:crops', 'minecraft:carrot', 0),
    ('minecraft:dirt', 'minecraft:grass_block', 1),
    ('minecraft:dirt', 'minecraft:stone', 0),
    ('minecraft:replaceable', 'minecraft:air', 1),
    ('minecraft:replaceable', 'minecraft:fire', 1),
    ('minecraft:replaceable', 'minecraft:stone', 0),
    ('minecraft:mineable_with_pickaxe', 'minecraft:stone', 1),
    ('minecraft:mineable/pickaxe', 'minecraft:stone', 1),
    ('minecraft:mineable_with_axe', 'minecraft:oak_log', 1),
    ('minecraft:mineable_with_axe', 'minecraft:stone', 0),
    ('minecraft:mineable_with_hoe', 'minecraft:oak_leaves', 1),
    ('minecraft:mineable_with_shovel', 'minecraft:dirt', 1),
    ('minecraft:dripstone_replaceable', 'minecraft:stone', 1),
    ('minecraft:dripstone_replaceable_blocks', 'minecraft:stone', 1),
    ('minecraft:nope', 'minecraft:stone', 0),
    ('minecraft:logs', 'minecraft:nope', 0),
]

SHORT_NAME_CASES = [
    # mc_reg_block_name 返回短名（无 minecraft: 前缀）时的便捷查询
    ('minecraft:logs', 'oak_log', 1),
    ('minecraft:fire', 'fire', 1),
    ('minecraft:fire', 'soul_fire', 1),
    ('minecraft:fire', 'torch', 0),
    ('minecraft:stone_bricks', 'mossy_stone_bricks', 1),
    ('minecraft:logs', 'minecraft:oak_log', 1),  # 完整 id 原样
]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--dll', default='build/native/msvc-x64-rel/mcchajian_bridge.dll')
    args = ap.parse_args()
    lib = ctypes.CDLL(str(Path(args.dll).resolve()))
    lib.mc_block_tag_count.restype = ctypes.c_uint32
    for fn in ('mc_block_tag_contains', 'mc_block_tag_contains_name'):
        f = getattr(lib, fn)
        f.argtypes = [ctypes.c_char_p, ctypes.c_char_p]
        f.restype = ctypes.c_int
    lib.mc_block_tag_is_known.argtypes = [ctypes.c_char_p]
    lib.mc_block_tag_is_known.restype = ctypes.c_int

    passed = 0
    failed = 0
    count = lib.mc_block_tag_count()
    ok = count == 209
    print(('PASS' if ok else 'FAIL') + ' tag table count == 209 (got %d)' % count)
    passed += 1 if ok else 0
    failed += 0 if ok else 1

    for tag, block, want in CASES:
        got = lib.mc_block_tag_contains(tag.encode(), block.encode())
        ok = got == want
        print(('PASS' if ok else 'FAIL') + ' contains(%s, %s) == %d (got %d)'
              % (tag, block, want, got))
        passed += 1 if ok else 0
        failed += 0 if ok else 1
    for tag, block, want in SHORT_NAME_CASES:
        got = lib.mc_block_tag_contains_name(tag.encode(), block.encode())
        ok = got == want
        print(('PASS' if ok else 'FAIL') + ' contains_name(%s, %s) == %d (got %d)'
              % (tag, block, want, got))
        passed += 1 if ok else 0
        failed += 0 if ok else 1
    for tag, want in (('minecraft:logs', 1), ('minecraft:mineable_with_pickaxe', 1),
                      ('minecraft:nope', 0)):
        got = lib.mc_block_tag_is_known(tag.encode())
        ok = got == want
        print(('PASS' if ok else 'FAIL') + ' is_known(%s) == %d (got %d)'
              % (tag, want, got))
        passed += 1 if ok else 0
        failed += 0 if ok else 1
    print('[block-tags] %d passed, %d failed; count=%d' % (passed, failed, count))
    print('RESULT: %s (%d checks)' % ('PASS' if failed == 0 else 'FAIL', passed + failed))
    return 0 if failed == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
