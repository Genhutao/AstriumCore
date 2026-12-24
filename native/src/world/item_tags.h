#pragma once
// 第 138 轮（round 100）：真实物品标签成员查询（vanilla core datapack item tags）。
//
// 数据来源：客户端 1.21.11 jar 的 data/minecraft/tags/item/**.json（198 个 tag），
// 由 tools/codegen/gen-item-tags/gen_item_tags.py 递归展开嵌套 tag 后生成
// native/src/world/item_tags_data.cpp（198 真实 tag + 22 个影子 ItemTags 字段名别名）。
// 只覆盖 minecraft 命名空间的 **item** 标签；方块/实体/流体等其它标签注册表与数据包
// 自定义标签不在本表内（查询返回 0，不伪造）。
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// tag_id 形如 "minecraft:logs"（也接受影子字段名别名如 "minecraft:armor_enchantable"）；
// item_id 形如 "minecraft:oak_log"。
// 返回 1 = 该物品真实属于该 item tag；0 = 不属于 / 未知 tag / 未知物品。
int mc_item_tag_contains(const char* tag_id, const char* item_id);

// 该 tag id 是否在表中（真实 item tag 或影子 ItemTags 字段名别名）。
int mc_item_tag_is_known(const char* tag_id);

// 表内 tag 条目数（含别名；诊断/探针用）。
uint32_t mc_item_tag_count(void);

#ifdef __cplusplus
}
#endif
