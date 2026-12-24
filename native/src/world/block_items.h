#pragma once
// 第 139 轮（round 101）：真实 Block.asItem() 的 block → BlockItem 映射。
//
// 数据来源：Paper/Mojang 1.21.11 NMS 探针 tools/codegen/lootgen/probe/BlockItemProbe.java
// （遍历 BuiltInRegistries.ITEM 的 BlockItem 反查 + BuiltInRegistries.BLOCK 全量 1166 方块），
// 由 tools/codegen/lootgen/export_block_items.py 导出 tools/codegen/gen-block-items/block_items.tsv，
// 再由 tools/codegen/gen-block-items/gen_block_items.py 生成 block_items_data.cpp。
// 语义 = 真实 Item.byBlock(block)：有 BlockItem 的方块返回对应物品（1025 个，含 14 个
// item 名 != block 名的别名，如 redstone_wire→redstone、wheat→wheat_seeds）；无 BlockItem
// 的 141 个方块（墙火把/墙告示牌/盆栽/墙旗/技术方块等）返回 minecraft:air。
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// block_name 可传生成表短名（"oak_log"，mc_reg_block_name 的返回值）或完整
// "minecraft:oak_log"；返回完整物品 id（"minecraft:oak_log" / 无 BlockItem 时
// "minecraft:air"）；未知方块返回 NULL（不伪造）。
const char* mc_block_item_id(const char* block_name);

// 该方块是否在表内（1166 个 vanilla 方块）；1 = 在，0 = 未知。
int mc_block_item_is_known(const char* block_name);

// 表内方块条目数（1166；诊断/探针用）。
uint32_t mc_block_item_count(void);

#ifdef __cplusplus
}
#endif
