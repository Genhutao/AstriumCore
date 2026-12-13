// ============================================================================
//  datapack / 包发现（<world>/datapacks/*.zip 与 <world>/datapacks/<dir>/）
//
//  只发现"有效"包：必须能读到并解析 pack.mcmeta（pack 对象）。
//  同时提供统一的文件遍历接口：zip 包按中央目录逐条解压，目录包递归遍历，
//  回调统一拿到 "data/<ns>/..." 形式的相对路径，供 registry/recipe 分类。
//
//  路径均以 UTF-8 保存；条目/文件大小上限见 ziprd.h 的 MC_DP_ZIP_MAX_ENTRY_BYTES。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define MC_DP_MAX_PACKS 64
#define MC_DP_NAME_MAX  128
#define MC_DP_PATH_MAX  768
#define MC_DP_DESC_MAX  256

typedef struct mc_datapack_pack {
    char name[MC_DP_NAME_MAX];    // 包名（zip 去 .zip / 目录名）
    char path[MC_DP_PATH_MAX];    // zip 文件或目录（UTF-8，尽量绝对路径）
    int  is_zip;                  // 1 = zip，0 = 目录
    int  pack_format;             // pack.mcmeta 的 pack_format；缺失为 -1
    char description[MC_DP_DESC_MAX]; // pack.mcmeta description（字符串或 {"text":...}）
} mc_datapack_pack;

typedef struct mc_datapack_packs {
    mc_datapack_pack packs[MC_DP_MAX_PACKS];
    uint32_t         count;
    char             error[256];  // 失败原因 / 警告（成功时为空串）
} mc_datapack_packs;

// 扫 <world_dir>/datapacks。
// 返回 >= 0 = 发现的包数量（写出 out->count）；< 0 = 参数/目录访问失败（写 out->error）。
// world 没有 datapacks 目录时返回 0（正常情况，不是错误）。
int mc_datapack_find_packs(const char* world_dir, mc_datapack_packs* out);

// 遍历一个包内所有文件（相对路径如 "data/test/recipe/x.json"）。
// 单个文件读取失败会跳过并记录 err（不中断整体遍历）。
// 返回 0 = 遍历完成；< 0 = 包无法打开/不是目录（写 err）。
typedef void (*mc_datapack_file_fn)(void* user, const char* rel_path,
                                    const unsigned char* data, size_t size);
int mc_datapack_visit_files(const mc_datapack_pack* pack, mc_datapack_file_fn fn,
                            void* user, char* err, size_t err_cap);

#ifdef __cplusplus
}
#endif
