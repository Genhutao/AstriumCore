// ============================================================================
//  native/src/world/light.h —— 区块光照引擎（Anvil 读取 + BFS 传播）
//
//  纯 C++（C ABI），不依赖 net/host；供 chunk_packet / acceptor 在发
//  `Level Chunk With Light` 前取到真实光照段。实现见 light.cpp。
//
//  数据形态（与线缆布局 1:1，26 段）：
//    section_index 0      = 世界下方边界段（y = -80..-65）  —— 本引擎派生值：
//                           sky 全 0、block 全 0
//    section_index 1..24  = 世界段 0..23（world y = -64 + 16*i .. -64 + 16*i + 15）
//    section_index 25     = 世界上方边界段（y = 320..335）  —— 本引擎派生值：
//                           sky 全 15、block 全 0
//  每段 2048 字节 = 4096 格 × 4bit（低半字节 = 偶数格，与 anvil/协议一致）。
//  世界段共 24 段 × 4096 格 × 4bit × 2 类（sky/block），外加 2 个边界段。
//
//  **无数据语义（不伪造）**：
//    - mc_light_create()/mc_light_reset() 后是"无数据"，不是"全黑"；
//    - 存档里某 section 没有 SkyLight/BlockLight 标签 -> 该段 present 位 = 0，
//      mc_light_sky()/mc_light_block() 返回 nullptr（绝不返回一块全 0 假装黑）；
//    - mc_light_has_data() 返回 0 表示"这个区块根本没有光照数据"；
//    - mc_light_get_sky/block 对无数据段返回 -1（区别于"值是 0"）。
//
//  计算传播使用原版 1.21.11 的方块状态光学数据。
//    - 相邻两面的遮挡并集覆盖整个公共面时，光不能越过此边。
//    - 天空光 15 在每列最高阻挡边上形成种子。两类光的普通传播在六个方向上
//      均按 max(1, 目的格透明度) 衰减。
//    - 邻域为横向曼哈顿距离 14 格。可读取未常驻的存档邻区。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// 段常量（与协议 774 的 26 个光照数组一一对应）
#define MC_LIGHT_SECTIONS 26
#define MC_LIGHT_WORLD_SECTIONS 24
#define MC_LIGHT_SECTION_BYTES 2048
#define MC_LIGHT_MIN_Y (-64)
#define MC_LIGHT_MAX_Y 319
#define MC_LIGHT_HALO 14 // 最大非零横向光传播距离

// mc_light_has_data() 的返回值（位集；0 = 完全无数据）
#define MC_LIGHT_HAS_SKY 0x0001u   // 至少一个段带 sky 数据
#define MC_LIGHT_HAS_BLOCK 0x0002u // 至少一个段带 block 数据
#define MC_LIGHT_ALL_SKY 0x0004u   // 26 段 sky 全有数据
#define MC_LIGHT_ALL_BLOCK 0x0008u // 26 段 block 全有数据
#define MC_LIGHT_FROM_SAVE 0x0010u // 数据来自 mc_light_load_region()
#define MC_LIGHT_COMPUTED 0x0020u  // 数据来自 mc_light_compute()
#define MC_LIGHT_SAVE_UNLIT 0x0040u // 存档 isLightOn==0，数组仅供原始读取
#define MC_LIGHT_SAVE_STALE 0x0080u // 存档没有有效的 isLightOn 标签（新鲜度未知）
#define MC_LIGHT_SAVE_AUTHORITATIVE 0x0100u // 可信的 1.21.11 原版存档光照，可为稀疏布局

// 错误码（负值）
#define MC_LIGHT_OK 0
#define MC_LIGHT_ERR_ARG (-1)      // 参数非法（lc/store/dir 为空，坐标越界等）
#define MC_LIGHT_ERR_NO_CHUNK (-2) // region 里没有该区块 / store 未装载该区块
#define MC_LIGHT_ERR_IO (-3)       // 打开/读取 region 文件失败
#define MC_LIGHT_ERR_FORMAT (-4)   // 解压失败 / NBT 结构非法 / 缺 sections
#define MC_LIGHT_ERR_ARRAY (-5)    // 预留：严格模式下 light 数组长度 != 2048 的返回值。
                                   // 当前实现按"该段无数据"处理并计入 stats.malformed，
                                   // 不返回此码（其余段照常解码，不让一块坏数据毁全区块）。
#define MC_LIGHT_ERR_INTERNAL (-6) // 内存分配失败等

typedef struct mc_light_chunk mc_light_chunk;

// 统计信息（mc_light_stats_get 填充；不透明的内部统计，用于验收/诊断）
typedef struct mc_light_stats {
    uint32_t sections_sky;   // 26 段中带 sky 数据的段数
    uint32_t sections_block; // 26 段中带 block 数据的段数
    uint32_t malformed;      // 长度非 2048 而被丢弃的 light 数组个数
    uint32_t sky_min;        // 有数据段内的最小值（无数据时 0）
    uint32_t sky_max;        // 有数据段内的最大值
    uint32_t block_min;
    uint32_t block_max;
    uint64_t computed_ns; // 最近一次 mc_light_compute 的耗时（ns；0=未计算）
    int32_t chunk_x;      // 最近一次 load/compute 的区块坐标（INT32_MIN=未设置）
    int32_t chunk_z;
} mc_light_stats;

// ------------------------------------------------------------------ 生命周期
mc_light_chunk* mc_light_create(void); // 失败返回 nullptr（内存不足）
void mc_light_destroy(mc_light_chunk* lc); // nullptr 安全
// 清成"无数据"状态（不是全黑）：present 掩码/flags/统计全部清零。
void mc_light_reset(mc_light_chunk* lc);

// -------------------------------------------------------- 读取存档光照（Anvil）
// 从 <region_dir>/r.<cx>>5>.<cz>>5>.mca 读该区块的 sections[].SkyLight / BlockLight。
//   - 成功返回 MC_LIGHT_OK（即使整块没有任何 light 标签：那是"无数据"，不是失败）；
//   - 区块不存在（位置表为 0 / region 文件不存在）返回 MC_LIGHT_ERR_NO_CHUNK；
//   - 解压或 NBT 结构非法返回 MC_LIGHT_ERR_FORMAT；
//   - 某 section 的 light 数组长度 != 2048：丢弃该段数据（present=0）并计入
//     stats.malformed，仍返回 MC_LIGHT_OK（其余段照常）。
int mc_light_load_region(mc_light_chunk* lc, const char* region_dir, int cx, int cz);

// 仅成功读到与请求坐标匹配、已点亮的 1.21.11 完整区块且至少含一个有效光照数组时返回 1。
// 验证存档结构和元数据。调用方须根据实时方块变更判断该存档能否当作当前光照。
// 稀疏段保留原始掩码。缺少的数组保持 nullptr，显式全 0 的数组仍然有数据。
int mc_light_saved_authoritative(const mc_light_chunk* lc);

// -------------------------------------------------------- 计算传播（BFS）
// 用 store 里该区块的方块状态重算 sky/block light（BFS）。
//   - 读的是 mc_store_section_ptr 视图（已提交段内 u16，与 chunk_packet 发送方块
//     数据用的是同一份数据）；通过 mc_store_set 写进 overlay 但**未 commit** 的
//     方块不计入 —— 需要先 mc_store_commit；
//   - store 未装载该区块 -> MC_LIGHT_ERR_NO_CHUNK，lc 被清成"无数据"；
//   - 成功 -> 26 段 present 全 1，flags 置 MC_LIGHT_COMPUTED，
//     边界段 0/25 用派生值（下方全 0；上方 sky=15/block=0）；
//   - 跨区块传播读取横向曼哈顿距离 14 格内的可用邻区。
int mc_light_compute(mc_light_chunk* lc, struct mc_chunk_store* store, int cx, int cz);

// 比较两个状态的透明度、发光和遮挡。返回 1 表示光学属性变化。
int mc_light_state_changes(uint32_t old_state, uint32_t new_state);
// Emission alone cannot change a column's direct or scattered skylight.
int mc_light_sky_changes(uint32_t old_state, uint32_t new_state);
// Cheap direct-sky test on loaded columns. For rain, pass the motion-blocking
// height flags so transparent roofs still keep the cells below them dry.
int mc_light_exposed(const struct mc_chunk_store* store, int x, int y, int z,
                     const uint8_t* rain_barriers);

// -------------------------------------------------------- 网络层取数（供 chunk_packet）
// section_index ∈ [0, 26)：返回该段 2048 字节指针；索引非法/该段无数据/lc 为空
// 一律返回 nullptr（调用方不得把 nullptr 当全 0 用，应据掩码决定是否发数组）。
const uint8_t* mc_light_block(mc_light_chunk* lc, int section_index);
const uint8_t* mc_light_sky(mc_light_chunk* lc, int section_index);

// 0 = 完全无数据（没有任何段带 light 数据）；否则是 MC_LIGHT_HAS_SKY | HAS_BLOCK
// （有数据时还会带 ALL_SKY/ALL_BLOCK）。**只反映"有没有数据"**，不含来源位。
int mc_light_has_data(mc_light_chunk* lc);

// 完整 flags（数据存在位、来源位、存档可信度位）。
// flags==0 表示"无数据且不知道来源"；无数据但来自存档时可能是
// MC_LIGHT_FROM_SAVE|MC_LIGHT_SAVE_* 而不含 HAS_* 位。
int mc_light_flags(mc_light_chunk* lc);

// 段掩码：bit i = section_index i 有该类数据（i ∈ [0,26)）。
uint32_t mc_light_sky_mask(mc_light_chunk* lc);
uint32_t mc_light_block_mask(mc_light_chunk* lc);

// -------------------------------------------------------- 单格读写（诊断/测试）
// 返回 0..15；该段无数据或参数非法返回 -1（"无数据" != "值为 0"）。
int mc_light_get_sky(mc_light_chunk* lc, int section_index, int lx, int ly, int lz);
int mc_light_get_block(mc_light_chunk* lc, int section_index, int lx, int ly, int lz);
// -------------------------------------------------------- 世界坐标单格只读查询（JNI 热路径）
// 输入世界坐标 (x, y, z)，内部换算 section/lx/ly/lz 后读 4bit nibble；不分配、不加锁。
// 返回 0..15；无数据/越界**不伪造 0/15**，返回下面的负错误码：
#define MC_LIGHT_AT_OK 0
#define MC_LIGHT_AT_Y_OUT (-1)   // y 不在世界高度 [-64, 319]
#define MC_LIGHT_AT_NO_DATA (-2) // 该段没有该类光照数据（或 lc 为空）
// 单类查询（sky / block）：成功 0..15，失败 MC_LIGHT_AT_Y_OUT / MC_LIGHT_AT_NO_DATA。
int mc_light_sky_at(mc_light_chunk* lc, int x, int y, int z);
int mc_light_block_at(mc_light_chunk* lc, int x, int y, int z);
// 一次取两者（省一次坐标换算）：成功返回 sky | (block << 4)（0..255，天然非负）；
// 失败返回负错误码（sky 或 block 任一无数据即 MC_LIGHT_AT_NO_DATA）。
int mc_light_at(mc_light_chunk* lc, int x, int y, int z);

// 写单格（level 0..15）。对无数据段会先把该段标记为有数据（再写入）。
// 返回 MC_LIGHT_OK / MC_LIGHT_ERR_ARG。
int mc_light_set_sky(mc_light_chunk* lc, int section_index, int lx, int ly, int lz,
                     int level);
int mc_light_set_block(mc_light_chunk* lc, int section_index, int lx, int ly, int lz,
                       int level);

// 统计快照；lc/out 为空返回 MC_LIGHT_ERR_ARG。
int mc_light_stats_get(mc_light_chunk* lc, mc_light_stats* out);

// -------------------------------------------------------- 增量光照（单方块变更）
//  增量域缓存每格的光学配置、天空光和方块光，以及每列的直接天空光起点。
//  单格变更更新两条相关的垂直边，并用移除/重加队列更新受影响的传播路径。
//
//  语义：结果与对同一 store 状态重跑 mc_light_compute 逐格一致
//  （`mc_light_domain_verify` 可直接逐格比对；`--world-tick-probe` 会打印差异数）。
//  不一致时返回负错误码，调用方应退化到 mc_light_domain_build（全量）。
//
//  线程模型：与 mc_light_compute 相同（单线程；宿主的 tick 线程独占），不加锁。
typedef struct mc_light_domain mc_light_domain;

// 创建/销毁域缓存（create 失败返回 nullptr；destroy(nullptr) 安全）。
mc_light_domain* mc_light_domain_create(void);
void mc_light_domain_destroy(mc_light_domain* d);

// 全量构建某区块的 BFS 域（等价 mc_light_compute 的域，只是不打包进 lc）。
// 成功返回 MC_LIGHT_OK；store 未装载该区块返回 MC_LIGHT_ERR_NO_CHUNK。
int mc_light_domain_build(mc_light_domain* d, struct mc_chunk_store* store, int cx, int cz);

// 单方块变更增量重算（读取 store 的**已提交**方块；调用前变更应已写入 store）。
//   - (x,z) 必须落在本域对应区块（否则返回 MC_LIGHT_ERR_ARG，调用方重新 build）；
//   - 域内缓存的光学配置与 old_state 不一致（外部绕过本 API 直写了 store）
//     时返回 MC_LIGHT_ERR_NO_CHUNK，调用方重新 build（避免把增量算错）；
//   - out_ns 非空时写入本次耗时（纳秒，只含增量重算，不含打包/编码）。
// 返回 MC_LIGHT_OK 或负错误码。
int mc_light_domain_apply_change(mc_light_domain* d, struct mc_chunk_store* store,
                                 int x, int y, int z, uint32_t old_state,
                                 uint32_t new_state, uint64_t* out_ns);

// 把域内光照打包进 lc（26 段全量，flags = COMPUTED 系列；与 mc_light_compute 的
// lc 逐段一致）。lc 为空 / 域未构建返回 MC_LIGHT_ERR_ARG。
int mc_light_domain_export(mc_light_domain* d, mc_light_chunk* lc);

// 域对应的区块坐标；未构建时 cx/cz 写 INT32_MIN，返回 0；成功返回 1。
int mc_light_domain_chunk(const mc_light_domain* d, int* cx, int* cz);

// 单格查询（世界坐标）：成功返回 0 并写 sky/block（0..15）；越界/未构建返回 -1。
int mc_light_domain_get(const mc_light_domain* d, int x, int y, int z, int* out_sky,
                        int* out_block);

// 等价性自检：用 store 当前状态重新全量构建一份临时域，与本域逐格比对（本区块
// 16×16×384 的 sky + block）。成功返回 0；有差异返回 1 并写差异计数；
// 参数非法/未构建返回 -1。用于验收"增量 == 全量"。
int mc_light_domain_verify(const mc_light_domain* d, struct mc_chunk_store* store,
                           uint64_t* out_sky_diff, uint64_t* out_block_diff,
                           int* out_first_x, int* out_first_y, int* out_first_z,
                           int* out_first_sky_a, int* out_first_sky_b);

// -------------------------------------------------------- 段 <-> 世界坐标映射
// 段内 ly(0..15) 对应的世界 y；参数非法返回 INT32_MIN（<stdint.h> 的宏值）。
int32_t mc_light_world_y(int section_index, int ly);
// 世界 y 所在段索引（0..25）；y 越界返回 -1。
int mc_light_section_of_y(int world_y);

// -------------------------------------------------------- 内置自检
// 构造纯内存场景（全 air 区块 + 石头遮挡 + 火把）验证：无数据语义、天空光、
// 方块光衰减、边界段派生值。不依赖 store/region，不改变默认输出。
// 成功返回 0 并把摘要写入 msg（可为 nullptr）；失败返回负错误码并写原因。
int mc_light_selftest(char* msg, size_t msg_cap);

#ifdef __cplusplus
}
#endif
