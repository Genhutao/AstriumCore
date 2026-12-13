// ============================================================================
//  datapack / 配方解析（data/<ns>/recipe*/**.json）
//
//  支持 1.21.11 原版全部 11 类配方（type 可为 "minecraft:xxx" 或裸 "xxx"）：
//    - crafting_shaped    3×3 以内：pattern + key
//    - crafting_shapeless 9 个以内：ingredients 数组
//    - smelting / blasting / smoking / campfire_cooking / stonecutting
//                         单 ingredient + result
//    - smithing_transform template + base + addition + result
//    - smithing_trim      template + base + addition（官方无 result，result 留空）
//    - crafting_transmute input + material + result
//    - crafting_special_* / crafting_decorated_pot
//                         无 ingredients/result（特殊配方）
//
//  ingredients 语义（与 MC 对齐的简化模型）：
//    - shaped：按行优先填 ingredients[0..8]（3 列）；空白格为 ""；
//              ingredient_count = 非空格子数；
//    - shapeless：ingredients[0..n-1]；ingredient_count = 成功解析的数量；
//    - 单原料类型：ingredients[0]；ingredient_count = 1；
//    - smithing_*：template/base/addition 依次放 ingredients[0..2]；count = 3；
//    - crafting_transmute：input/material 依次放 ingredients[0..1]；count = 2；
//    - crafting_special_*：ingredients 全空；count = 0。
//  物品 id 为 "ns:path"；tag 型原料存成 "#ns:tag"；多候选数组取第一个。
// ============================================================================
#pragma once

#include "datapack.h"

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_recipe {
    char     id[128];          // namespace:path
    char     type[48];         // 原始 type（如 minecraft:crafting_shaped）
    char     result_item[64];
    uint32_t result_count;
    uint32_t ingredient_count; // 见上方语义
    char     ingredients[9][64];
} mc_recipe;

// 单文件解析状态（供扁平化导出层区分「格式错误」与「类型未支持」）。
enum {
    MC_RECIPE_PARSE_FAILED      = 0, // JSON 非法 / 缺字段 / 已支持类型但内容解析失败
    MC_RECIPE_PARSE_OK          = 1, // 已支持类型且解析成功
    MC_RECIPE_PARSE_UNSUPPORTED = 2  // type 合法但 C++ 未解析该类型
};

// 把 "data/<ns>/recipe(s)/<path>.json" 转成 "ns:path"。成功 1；路径不是配方 0。
int mc_datapack_recipe_path_to_id(const char* relative_path, char* out, size_t cap);

// 解析单个配方文件（供扁平化导出层复用；mc_datapack_load_recipes 内部同源）。
// 返回 MC_RECIPE_PARSE_*。status==UNSUPPORTED 时把原始 type 写入 unsupported_type_out。
int mc_datapack_parse_recipe(const unsigned char* data, size_t size, mc_recipe* out,
                             char* unsupported_type_out, size_t unsupported_cap);

// 扫描 world 下所有 datapack，解析支持的配方。
// 返回写出的配方数量（>= 0）；参数非法/扫描失败返回 -1。
// max_out <= 0 或 out 为 NULL 时返回 -1。无法解析的文件静默跳过。
// 兼容入口：内部调用 mc_datapack_recipes_load（构建扁平表 + 发布环境变量），
// 因此旧调用点无需改动即可让 Java 侧看到同一份数据。
int mc_datapack_load_recipes(const char* world_dir, mc_recipe* out, int max_out);

#ifdef __cplusplus
}
#endif
