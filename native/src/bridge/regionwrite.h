// ============================================================================
//  Anvil 写回 v1（P11-2）
//  契约：docs/contracts/anvil-write-v1.md
//
//  把 store 里已装载的区块写回 region 目录（.mca）：
//    读源 region 的 chunk → miniz 解压 → mc_nbt_parse
//    → 只替换 sections[].block_states（palette + data）
//    → 其余 tag（Heightmaps/biomes/BlockEntities/光照/区块状态…）原样保留
//    → mc_nbt_serialize → zlib(miniz) 压缩 → 重排 region 头写回
//
//  约束：
//   - **绝不写 fixture 原件**：dst 路径包含 "world-20261209" 一律拒绝（返回非 0）；
//   - 只重写 store 已装载的区块；同一 region 文件里未装载的区块按原样拷贝；
//   - 输出 header = 8 KiB 偏移表（u32 大端：高 3 字节 sector 偏移、低 1 字节 sector 数）
//     + 4 KiB 时间戳表；数据区 sector 对齐 4096；
//   - chunk 索引 (cx&31) + (cz&31)*32；region 文件名 r.<cx>>5>.<cz>>5>.mca。
// ============================================================================
#pragma once

#include <cstdint>

#include "store.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_region_write_stats {
    uint64_t chunks_written;    // 重写（替换了 block_states）的区块数
    uint64_t sections_replaced; // 被替换 block_states 的 section 数
    uint64_t bytes_out;         // 写出的 region 文件总字节数
    char     error[256];        // 失败原因（成功时为空）
} mc_region_write_stats;

// 把 store 内容写回 region_dir。成功返回 0；失败返回非 0 并写 out->error。
// out 可为 nullptr（错误信息丢弃）。
int mc_region_write_from_store(mc_chunk_store* s, const char* region_dir,
                               mc_region_write_stats* out);

#ifdef __cplusplus
}
#endif
