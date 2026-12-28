// ============================================================================
//  /fillbiome 群系覆盖（区块级稀疏覆盖 + 侧车持久化 + 重发通知）
//
//  背景：区块群系来自两处：存档区块的 region NBT（ChunkSideData.biomes）或
//  worldgen 生成区块的 chunk_biome_cells()。`/fillbiome` 需要在**任意**来源的
//  区块上覆盖 4×4×4 cell 的群系并让客户端看到（重发 Level Chunk With Light），
//  且重启后保持。本模块以"每区块稀疏覆盖表"（cell index -> wire biome id）保存
//  修改：编码时叠加在基础群系之上（不改动原 base），因此无需知道 base 来源，
//  未修改的 cell 保持原群系。
//
//  布局：24 段 × 64 cell（段内索引 (ly*4+lz)*4+lx），cell 序号 = si*64 + 段内；
//  wire biome id ∈ [0,64]（与 chunk_packet 的 BiomeId 一致）。
//
//  持久化：`<world>/biomes.dat`（由 store 在 load_region 时传入 region 目录推导；
//  二进制，小端）：
//      magic "MCBIOME1" (8B) | u32 chunk_count
//      每区块：i32 cx | i32 cz | u32 entry_count | entry_count × (u16 cell, u8 wire_id)
//  任何覆盖写入后立即原子写回（先 .tmp 再替换）；读失败/损坏时明确告警并保持空表
//  （不静默把损坏文件当成功：调用方日志可见）。
//
//  重发：覆盖写入后 bump generation（chunk_packet 的线程局部侧数据缓存据此失效），
//  并通知 acceptor 给所有在线连接设置 chunk 重发标志（连接线程在 ≤200ms 循环内重发
//  其当前已发送的全部区块）。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

namespace mc::biomeoverrides {

constexpr int kSections = 24;
constexpr int kCellsPerSection = 64;
constexpr int kCellsPerChunk = kSections * kCellsPerSection; // 1536
constexpr int kMinY = -64;
constexpr int kMaxY = 319;

/** fill_region 结果码（与 JNI / Java 命令共用）。 */
enum FillStatus : int {
    kOk = 0,
    kNotLoaded = -1,      // 区域内有区块未装载/越界（vanilla "That position is not loaded"）
    kInvalid = -2,        // 参数/范围非法
    kPersistFailed = -3,  // 已应用到内存并触发重发，但侧车写回失败
};

/** 由 store 在 load_region 时调用：记录 region 目录 → 侧车路径；路径变化时重载覆盖表。 */
void set_region_dir(const std::string& region_dir);

/**
 * 应用 /fillbiome（已量化的 bbox：min/max 均为 4 的倍数且 min <= max）。
 * 以步长 4 遍历原点 (x,y,z) ∈ [min..max]（4×4×4 cell 原点），把所有 cell 设为 wire_id；
 * 先校验涉及区块均已装载（全有或全无），再写入覆盖、bump generation、请求 chunk 重发、落盘。
 *
 * @param out_cells  成功时写入设置的 cell 数（= 原点个数）
 * @param out_chunks 成功时写入涉及的区块数
 * @param err        非空时写错误详情（可为 nullptr）
 */
FillStatus fill_region(int min_x, int min_y, int min_z, int max_x, int max_y, int max_z,
                       int wire_id, int* out_cells, int* out_chunks, std::string* err);

/**
 * 群系标签填充（/fillbiome ... #tag）：wire_ids 为该 tag 的已注册群系 id 集合（1..64）。
 * 单成员等价 fill_region；多成员时对每个 4×4×4 cell 以 (bx,by,bz) 确定性哈希从集合中选一个
 * （vanilla 用 level.random 逐 cell 随机；本实现确定性可复现，保证每 cell 均属于 tag 集合）。
 * 其余校验/覆盖/重发/落盘语义与 fill_region 相同。
 */
FillStatus fill_region_multi(int min_x, int min_y, int min_z, int max_x, int max_y, int max_z,
                             const int* wire_ids, int id_count, int* out_cells,
                             int* out_chunks, std::string* err);

/**
 * 把该区块的覆盖叠加到 cells（24×64 字节，段主序）；返回被覆盖的段位掩码（无覆盖 = 0）。
 * 线程安全（与 fill_region/set_region_dir 共用互斥锁）。
 */
std::uint32_t apply_chunk(int cx, int cz, std::uint8_t* cells_1536);

/** 覆盖代际号：每次覆盖变更/重载递增（chunk 侧数据缓存据此失效）。 */
std::uint64_t generation();

/** 当前有覆盖的区块数（诊断/探针用）。 */
std::size_t chunk_count();

/** 强制落盘（无 region 目录时返回 true，不写文件）。 */
bool save(std::string* err);

/** 清空全部状态（自测/切换世界用）。 */
void reset();

} // namespace mc::biomeoverrides
