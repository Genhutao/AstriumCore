#pragma once
// 第 137 轮（round 99）：真实方块标签成员查询（vanilla core datapack block tags）。
//
// 数据来源：客户端 1.21.11 jar 的 data/minecraft/tags/block/**.json（204 个 tag），
// 由 tools/codegen/gen-block-tags/gen_block_tags.py 递归展开嵌套 tag 后生成
// native/src/world/block_tags_data.cpp。只覆盖 minecraft 命名空间的 **block** 标签；
// 物品/实体/流体等其它标签注册表与数据包自定义标签不在本表内（查询返回 0，不伪造）。
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// tag_id 形如 "minecraft:logs"；block_id 形如 "minecraft:oak_log"。
// 返回 1 = 该方块真实属于该 block tag；0 = 不属于 / 未知 tag / 未知方块。
int mc_block_tag_contains(const char* tag_id, const char* block_id);

// 便捷版：block_name 可传生成表短名（如 "oak_log"，mc_reg_block_name 的返回值）或完整
// 标识符（"minecraft:oak_log"）；无 ':' 的短名自动补 "minecraft:" 前缀后查询。
int mc_block_tag_contains_name(const char* tag_id, const char* block_name);

// 该 tag id 是否在表中（真实 block tag 或影子 BlockTags 字段名别名）。
int mc_block_tag_is_known(const char* tag_id);

// 表内 tag 条目数（含别名；诊断/探针用）。
uint32_t mc_block_tag_count(void);

#ifdef __cplusplus
}
#endif
