// ============================================================================
//  区块池装载（冻结接口；实现由 native/src/bridge/worldload.cpp 提供）
//  契约：docs/contracts/chunk-pool-v1.md
// ============================================================================
#pragma once

#include <cstdint>

#include "mcchajian/bridge/abi.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_world_stats {
    uint64_t chunks_loaded;
    uint64_t blocks_written;
    uint64_t state_fallbacks;
    char     error[256];
} mc_world_stats;

int      mc_world_load(mc_bridge* b, const char* region_dir, mc_world_stats* out);

// 第12轮：可指定区域边长（area×area 区块，1..64）；area<=0 时按默认 4。
int      mc_world_load_area(mc_bridge* b, const char* region_dir, int area, mc_world_stats* out);
uint64_t mc_world_hash(const mc_bridge* b);

// 规范化字符串哈希（契约 docs/contracts/blockstring-v1.md）
uint64_t mc_world_string_hash(mc_bridge* b);

#ifdef __cplusplus
}
#endif