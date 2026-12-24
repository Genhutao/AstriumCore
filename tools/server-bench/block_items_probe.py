#!/usr/bin/env python3
"""Block→BlockItem C ABI probe (ctypes 直调 mcchajian_bridge.dll，无需 JVM/host).

Round 101 (第 139 轮)：验证 native/src/world/block_items_data.cpp 生成的
block→item 表（1166 方块 = 1025 BlockItem + 141 无物品(air)；14 个不同名别名）
与 mc_block_item_id / mc_block_item_is_known / mc_block_item_count。

用法：
  python -B -X utf8 tools/server-bench/block_items_probe.py \
      --dll build/native/msvc-x64-rel/mcchajian_bridge.dll
"""
from __future__ import annotations

import argparse
import ctypes
import sys
from pathlib import Path

# (block, expected item full id); None = unknown block (NULL)
CASES = [
    # 同名 BlockItem
    ('oak_log', 'minecraft:oak_log'),
    ('stone', 'minecraft:stone'),
    ('oak_planks', 'minecraft:oak_planks'),
    ('grass_block', 'minecraft:grass_block'),
    ('chest', 'minecraft:chest'),
    ('furnace', 'minecraft:furnace'),
    ('torch', 'minecraft:torch'),
    ('oak_sign', 'minecraft:oak_sign'),
    ('white_banner', 'minecraft:white_banner'),
    # 14 个 item 名 != block 名的别名
    ('redstone_wire', 'minecraft:redstone'),
    ('wheat', 'minecraft:wheat_seeds'),
    ('tripwire', 'minecraft:string'),
    ('carrots', 'minecraft:carrot'),
    ('potatoes', 'minecraft:potato'),
    ('beetroots', 'minecraft:beetroot_seeds'),
    ('cocoa', 'minecraft:cocoa_beans'),
    ('sweet_berry_bush', 'minecraft:sweet_berries'),
    ('cave_vines', 'minecraft:glow_berries'),
    ('melon_stem', 'minecraft:melon_seeds'),
    ('pumpkin_stem', 'minecraft:pumpkin_seeds'),
    ('powder_snow', 'minecraft:powder_snow_bucket'),
    ('torchflower_crop', 'minecraft:torchflower_seeds'),
    ('pitcher_crop', 'minecraft:pitcher_pod'),
    # 无 BlockItem 的方块 → air（真实 Block.asItem() = Item.byBlock → Items.AIR）
    ('wall_torch', 'minecraft:air'),
    ('redstone_wall_torch', 'minecraft:air'),
    ('soul_wall_torch', 'minecraft:air'),
    ('oak_wall_sign', 'minecraft:air'),
    ('oak_wall_hanging_sign', 'minecraft:air'),
    ('potted_oak_sapling', 'minecraft:air'),
    ('white_wall_banner', 'minecraft:air'),
    ('moving_piston', 'minecraft:air'),
    ('piston_head', 'minecraft:air'),
    ('water', 'minecraft:air'),
    ('lava', 'minecraft:air'),
    ('fire', 'minecraft:air'),
    ('attached_pumpkin_stem', 'minecraft:air'),
    ('candle_cake', 'minecraft:air'),
    ('air', 'minecraft:air'),
    ('cave_air', 'minecraft:air'),
    ('end_portal', 'minecraft:air'),
    # 24 铜类（round 102：block→item 表本就有；身份/物品真实化见 BlockItemsSelfTest）
    ('copper_bars', 'minecraft:copper_bars'),
    ('exposed_copper_bars', 'minecraft:exposed_copper_bars'),
    ('weathered_copper_chain', 'minecraft:weathered_copper_chain'),
    ('oxidized_copper_lantern', 'minecraft:oxidized_copper_lantern'),
    ('waxed_copper_bars', 'minecraft:waxed_copper_bars'),
    ('waxed_exposed_copper_chain', 'minecraft:waxed_exposed_copper_chain'),
    ('waxed_weathered_copper_lantern', 'minecraft:waxed_weathered_copper_lantern'),
    ('waxed_oxidized_copper_bars', 'minecraft:waxed_oxidized_copper_bars'),
    # 完整 id 输入也可
    ('minecraft:oak_log', 'minecraft:oak_log'),
    ('minecraft:redstone_wire', 'minecraft:redstone'),
    # 未知方块（运行时模组方块）→ NULL
    ('not_a_block', None),
    ('modded:custom_block', None),
]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--dll', default='build/native/msvc-x64-rel/mcchajian_bridge.dll')
    args = ap.parse_args()
    lib = ctypes.CDLL(str(Path(args.dll).resolve()))
    lib.mc_block_item_count.restype = ctypes.c_uint32
    lib.mc_block_item_id.argtypes = [ctypes.c_char_p]
    lib.mc_block_item_id.restype = ctypes.c_char_p
    lib.mc_block_item_is_known.argtypes = [ctypes.c_char_p]
    lib.mc_block_item_is_known.restype = ctypes.c_int

    passed = 0
    failed = 0
    count = lib.mc_block_item_count()
    ok = count == 1166
    print(('PASS' if ok else 'FAIL') + ' block-item table count == 1166 (got %d)' % count)
    passed += 1 if ok else 0
    failed += 0 if ok else 1
    for block, want in CASES:
        raw = lib.mc_block_item_id(block.encode())
        got = None if raw is None else raw.decode()
        ok = got == want
        print(('PASS' if ok else 'FAIL') + ' block_item_id(%s) == %r (got %r)'
              % (block, want, got))
        passed += 1 if ok else 0
        failed += 0 if ok else 1
    for block, want in (('oak_log', 1), ('wall_torch', 1), ('redstone_wire', 1),
                        ('not_a_block', 0), ('modded:custom_block', 0)):
        got = lib.mc_block_item_is_known(block.encode())
        ok = got == want
        print(('PASS' if ok else 'FAIL') + ' block_item_is_known(%s) == %d (got %d)'
              % (block, want, got))
        passed += 1 if ok else 0
        failed += 0 if ok else 1
    print('[block-items] %d passed, %d failed; count=%d' % (passed, failed, count))
    print('RESULT: %s (%d checks)' % ('PASS' if failed == 0 else 'FAIL', passed + failed))
    return 0 if failed == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
