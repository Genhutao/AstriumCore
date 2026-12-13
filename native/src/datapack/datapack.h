// ============================================================================
//  datapack / 汇总扫描入口
//
//  mc_datapack_scan：发现 world 下所有 datapack，按官方目录约定分类计数：
//    recipes     data/<ns>/recipe(s)/**.json
//    loot_tables data/<ns>/loot_table(s)/**.json
//    tags        data/<ns>/tags|tag/**.json
//    functions   data/<ns>/function(s)/**.mcfunction
//  计数只做路径分类（不解析内容），解析配方请用 recipe.h。
// ============================================================================
#pragma once

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_datapack_stats {
    uint32_t packs_loaded;
    uint32_t recipes;
    uint32_t loot_tables;
    uint32_t tags;
    uint32_t functions;
    char     error[256]; // 失败/警告原因（成功时为空串）
} mc_datapack_stats;

// 扫描 <world_dir>/datapacks。返回 0 = 扫描完成（统计已写）；
// 负值 = 参数非法或无法列举 datapacks 目录（error 有原因）。
// 单个包/文件读取失败只记 error，不中断整体扫描。
int mc_datapack_scan(const char* world_dir, mc_datapack_stats* out);

// ============================================================================
//  配方扁平化导出（0 JNI）
//
//  数据源：与 mc_datapack_load_recipes 同一套解析器（json / ziprd / pack / recipe）。
//  支持类型（C++ 已解析）：crafting_shaped / crafting_shapeless / smelting。
//  其它类型（smithing_* / campfire_cooking / blasting / smoking / stonecutting /
//  crafting_special_* ...）**不进入**配方表，只按类型累计到 unsupported 表，
//  供调用方明确打印「类型 X 未支持」——绝不伪造。
//
//  表内存布局（小端，进程内稳定，ABI 冻结；Java 侧可逐字节直读）：
//    +0    mc_recipe_table_header                    (64 B)
//    +64   mc_recipe_record[recipe_count]            (每条 sizeof(mc_recipe_record))
//    ...   mc_recipe_unsupported_type[unsupported_count]
//  总字节数 = mc_datapack_recipe_table_bytes()。
//  表由本模块持有，进程生命周期内不释放；重复 load 会重建并重新发布环境变量。
//
//  0 拷贝：字符串以定长 char 数组内联在记录里（UTF-8 / NUL 结尾），Java 侧
//  用 Unsafe 直读进程内存即 0 拷贝；C 访问器（_get / _ingredient）按需拷贝。
//  发布：mc_datapack_recipes_load 成功后写环境变量 MCCHAJIAN_RECIPE_TABLE
//  （十进制地址，Java 侧 0 JNI 直读入口）。
// ============================================================================

#define MC_DP_RECIPE_ID_MAX   128
#define MC_DP_RECIPE_TYPE_MAX 48
#define MC_DP_RECIPE_NS_MAX   64
#define MC_DP_RECIPE_ITEM_MAX 64
#define MC_DP_RECIPE_SLOTS    9

// 一条已支持配方的扁平信息（"id/type/namespace/result"）。
typedef struct mc_recipe_info {
    char     id[MC_DP_RECIPE_ID_MAX];        // "ns:path"
    char     type[MC_DP_RECIPE_TYPE_MAX];    // 原始 type，如 "minecraft:crafting_shaped"
    char     namespace_id[MC_DP_RECIPE_NS_MAX]; // id 冒号前的命名空间（C 关键字规避）
    char     result[MC_DP_RECIPE_ITEM_MAX];  // 结果物品 id，如 "minecraft:stone"
    uint32_t result_count;
    uint32_t ingredient_count;
    uint32_t supported;                      // 表中恒为 1（未支持类型不在本表）
    uint32_t reserved;                       // 恒 0（对齐/预留）
} mc_recipe_info;

// 一条配方记录 = 信息 + 9 个原料槽（形状配方按行优先 3 列存放，空白格 ""）。
typedef struct mc_recipe_record {
    mc_recipe_info info;
    char           ingredients[MC_DP_RECIPE_SLOTS][MC_DP_RECIPE_ITEM_MAX];
} mc_recipe_record;

// 一个「类型已知但 C++ 未解析」的配方类型统计。
typedef struct mc_recipe_unsupported_type {
    char     type[MC_DP_RECIPE_TYPE_MAX]; // 原始 type（如 "minecraft:campfire_cooking"）
    uint32_t count;                       // 该类型被跳过的配方文件数
    uint32_t reserved;                    // 恒 0
} mc_recipe_unsupported_type;

#define MC_DP_RECIPE_TABLE_MAGIC 0x4D43525054544231ull // "MCRPTTB1"（小端字节序）
#define MC_DP_RECIPE_TABLE_ABI   1ull

typedef struct mc_recipe_table_header {
    uint64_t magic;             // == MC_DP_RECIPE_TABLE_MAGIC
    uint64_t abi;               // == MC_DP_RECIPE_TABLE_ABI
    uint64_t recipe_count;      // 已支持配方数
    uint64_t unsupported_count; // 未支持类型种数
    uint64_t record_bytes;      // sizeof(mc_recipe_record)
    uint64_t header_bytes;      // sizeof(mc_recipe_table_header)
    uint64_t reserved[2];       // 恒 0
} mc_recipe_table_header;

// 解析 <world_dir>/datapacks 下全部配方（并叠加内嵌原版配方）并构建扁平表，
// 然后发布 MCCHAJIAN_RECIPE_TABLE。返回表中配方数量（>= 0）；-1 = 参数非法 /
// 目录无法列举 / 内嵌原版数据块损坏。
// 必须在 JVM 创建前调用（Java 侧在类初始化时读环境变量）。
// 注意：兼容入口 mc_datapack_load_recipes 内部也会调用本函数（保证旧调用点自动发布）。
int mc_datapack_recipes_load(const char* world_dir);

// 装载**内嵌**的 1.21.11 原版全部配方（1470 条；数据在构建产物里，不依赖运行期
// 文件存在），构建扁平表并发布 MCCHAJIAN_RECIPE_TABLE。**不打印任何内容**。
// 宿主启动、JVM 创建前调用一次；返回配方数量（>= 0），-1 = 数据块损坏/内存不足。
int mc_datapack_recipes_load_vanilla(void);

// 已加载的已支持配方数量；未加载返回 0。
int mc_datapack_recipe_count(void);

// 取第 index 条配方信息（拷贝到 out）。成功 1；越界/参数非法 0。
int mc_datapack_recipe_get(int index, mc_recipe_info* out);

// 取第 index 条配方第 slot 个原料（拷贝为 NUL 结尾字符串；空白格写空串）。
// 成功 1；越界/参数非法 0。
int mc_datapack_recipe_ingredient(int index, int slot, char* out, size_t cap);

// 未支持类型种数 / 取第 index 种统计（拷贝）。成功 1；越界/参数非法 0。
int mc_datapack_recipe_unsupported_count(void);
int mc_datapack_recipe_unsupported_get(int index, mc_recipe_unsupported_type* out);

// 0 拷贝视图：表头 / 记录数组 / 未支持类型数组 / 总字节数。
// 未加载时返回 NULL / 0。
const mc_recipe_table_header* mc_datapack_recipe_table(void);
const mc_recipe_record* mc_datapack_recipe_records(void);
const mc_recipe_unsupported_type* mc_datapack_recipe_unsupported_table(void);
uint64_t mc_datapack_recipe_table_bytes(void);

#ifdef __cplusplus
}
#endif
