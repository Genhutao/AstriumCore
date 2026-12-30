// ============================================================================
//  世界附加数据（冻结接口；实现由 native/src/bridge/attrs.cpp 提供）
//  契约：docs/contracts/world-attrs-v1.md
// ============================================================================
#pragma once

#include <cstdint>

struct mc_chunk_store;

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_attrs_stats {
    uint64_t chunks_with_biomes;
    uint64_t chunks_with_heightmap;
    uint64_t sections_with_light;
    char     error[256];
} mc_attrs_stats;

int mc_attrs_load(struct mc_chunk_store* s, const char* region_dir, mc_attrs_stats* out);

uint32_t mc_attrs_biome(const struct mc_chunk_store* s, int x, int y, int z);
// 该区块是否在 attrs side 表中且带真实群系数据（全 badlands wire id 0 的区块也算；
// 无群系 side 表/未在 region 文件中的区块返回 0）。
int      mc_attrs_has_biomes(const struct mc_chunk_store* s, int cx, int cz);
// 生物群系数值 id -> 命名空间 key（如 "minecraft:plains"）。
// 返回模块内**稳定字符串**（只读；有效性到下一次 mc_attrs_load 为止）；id 未知
// （0 / 超出装载表）返回 nullptr —— 调用方不得把 nullptr 当 "minecraft:plains" 用。
// 线程约束：与 mc_attrs_biome 相同（side 表只在装载时重建，tick 线程只读）。
const char* mc_attrs_biome_name(uint32_t biome_id);
uint32_t mc_attrs_local_id_for_wire(const struct mc_chunk_store* s, int wire_id);
int      mc_attrs_height(const struct mc_chunk_store* s, int x, int z);
uint32_t mc_attrs_light_block(const struct mc_chunk_store* s, int x, int y, int z);
uint32_t mc_attrs_light_sky(const struct mc_chunk_store* s, int x, int y, int z);

#ifdef __cplusplus
}
#endif