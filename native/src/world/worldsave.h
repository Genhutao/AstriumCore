// ============================================================================
//  完整世界写回（worldsave）—— Anvil region 全语义 + level.dat 安全写回
//
//  背景：native/src/bridge/regionwrite.cpp（P11-2）只实现了「重写 store 里已装载
//  的区块」，语义不完整：
//    · 不能新建原本不存在的区块（新区块槽位）；
//    · 不能删除区块（清 offset）；
//    · 不写时间戳表以外的时间语义、不能选压缩类型；
//    · 直接 fopen("wb") 覆盖写——写一半崩溃 = region 文件损坏；
//    · level.dat 完全只读。
//
//  本模块补齐上述语义（**只增不减**：不改 bridge/regionwrite.*，也不改其契约）：
//    1) region 写回：
//       · 新区块：目标槽位原本为空 -> 写入空槽位并更新 offset/sector 数/时间戳；
//       · 区块删除：offset 清零（header 槽位 0）、时间戳清零；
//       · 时间戳：被写入/新建的区块 = 当前 unix 秒（或调用方给定值）；
//                 未触碰的既有区块原样保留（含原时间戳与原始压缩载荷）；
//       · 压缩：zlib(2) / gzip(1) / none(3) 三选一（新写区块用所选类型；
//               原样保留的区块不做解压-重压，逐字节保留）；
//       · 原子性：先写 <path>.tmp 并 fsync，再 rename 覆盖目标 .mca；
//       · 边界（明确报错，绝不静默截断）：
//           - 区块坐标越界        -> MC_WS_ERR_BOUNDS
//           - 一次编辑区块数 >1024 -> MC_WS_ERR_BOUNDS
//           - 单区块载荷 >1 MiB（255 sector）-> MC_WS_ERR_BOUNDS
//           - 输出 sector offset 超 24 位（0xFFFFFF）-> MC_WS_ERR_BOUNDS
//           - 源 region 头/偏移表损坏（越界、截断、半条目）-> MC_WS_ERR_CORRUPT
//    2) level.dat 写回：
//       · 只改 patch 指定的时间、天气、难度、昼夜循环及世界出生点，保留其余标签；
//       · 写前把原文件备份为 <level.dat>.bak；
//       · gzip 压缩（自校验 CRC32/ISIZE），写后重新解压+解析校验；
//       · 校验失败 -> 从 .bak 还原并返回错误（绝不留下半写文件）；
//       · 成功后打印 "已写回 level.dat（保留 N 个原有标签）"。
//    3) 卸载刷盘：
//       · mc_world_saver_*：显式脏集合 + flush（只写脏区块，供区块池淘汰前调用）
//         + flush_all（全量，等价 mc_world_save_all）；
//       · mc_world_save_all()：store 全部已装载区块全量刷盘。
//       说明：当前 bridge/store.* 没有「区块池淘汰」接口（store 是覆盖装载范围的
//       稀疏网格，无逐区块淘汰），因此本模块提供的是**可被淘汰路径调用的刷盘原语**；
//       把宿主接进本原语需要改 host/**（本任务禁止），见交付说明。
//
//  与既有模块的关系：
//    · 读源 chunk / 注册表 / store 段：只读调用 bridge 的冻结接口
//      （store.h / anvil.h / registry/*），不改其实现；
//    · NBT：本模块自带一个**完整 12 类型**的读写树（level.dat 需要写 Long/Byte，
//      而 bridge/nbt.h 的公共构造 API 只提供 Int/String/LongArray）。chunk 的
//      外科手术式重写也走本树，未识别/未管理标签原样保留。
//
//  错误语义：成功返回 0；失败返回负错误码并在 out->error 写明原因。
//  统计结构体设计为「追加安全」：只在末尾追加字段，旧字段顺序/含义不变。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>
#include "gameplay_rules.h"

#ifdef __cplusplus
extern "C" {
#endif

// ------------------------------------------------------------------ 错误码
#define MC_WS_OK            0
#define MC_WS_ERR_ARG      -1   // 参数为空/非法
#define MC_WS_ERR_IO       -2   // 打开/读取/写入/rename 失败
#define MC_WS_ERR_BOUNDS   -3   // 超出格式上限（坐标/区块数/1MiB/24 位 offset）
#define MC_WS_ERR_CORRUPT  -4   // 源 region / level.dat 损坏（偏移表、gzip、NBT）
#define MC_WS_ERR_DATA     -5   // 所需数据缺失（未装载区块、非 Compound 根等）
#define MC_WS_ERR_VERIFY   -6   // 写后回读校验失败（已尝试还原）

// ------------------------------------------------------------------ 格式常量
#define MC_WS_SECTOR_BYTES          4096u
#define MC_WS_HEADER_BYTES          8192u   // 4 KiB offset 表 + 4 KiB timestamp 表
#define MC_WS_SLOTS_PER_REGION      1024u   // 32 × 32
#define MC_WS_SECTORS_PER_SLOT_MAX  255u    // offset 表低 8 位 sector 数上限
#define MC_WS_MAX_CHUNK_BYTES       (MC_WS_SECTORS_PER_SLOT_MAX * MC_WS_SECTOR_BYTES)
                                    // 1,044,480 B ≈ 1 MiB（>1 MiB 明确报错）
#define MC_WS_MAX_SECTOR_OFFSET     0xFFFFFFu  // offset 表高 24 位
#define MC_WS_MAX_CHUNK_COORD       0x1FFFFF   // |cx|,|cz| <= 2^21-1（明确上限）
#define MC_WS_SECTIONS              24         // y -64..319 -> 24 段
#define MC_WS_BLOCKS_PER_SECTION    4096u      // 16 × 16 × 16
#define MC_WS_DEFAULT_DATA_VERSION  4671       // 1.21.11（与 fixture 一致）
#define MC_WS_ERROR_CAP             256
#define MC_WS_PATH_CAP              512

// 压缩类型（与 Anvil 的 chunk 压缩字节一致；0 = 未知/不压缩）
#define MC_WS_COMPRESS_GZIP 1
#define MC_WS_COMPRESS_ZLIB 2
#define MC_WS_COMPRESS_NONE 3

// ------------------------------------------------------------------ 统计
typedef struct mc_ws_stats {
    // ---- 本次操作写入/新建/删除的区块数（region 口径：被编辑的槽位） ----
    uint64_t chunks_written;      // 写入（新建 + 重写）的区块数
    uint64_t chunks_created;      // 其中原本槽位为空的（新区块）
    uint64_t chunks_deleted;      // 删除的区块数（原本存在的）
    uint64_t chunks_preserved;    // 未触碰、原样保留的既有区块数（输出文件里）
    uint64_t sections_replaced;   // 被替换 block_states 的 section 数
    uint64_t timestamps_updated;  // 更新时间戳的区块数
    uint64_t bytes_out;           // 输出 .mca 总字节数
    // 失败原因（成功时为空串）；错误码见 MC_WS_ERR_*。
    char     error[MC_WS_ERROR_CAP];
    // ---- 追加字段（保持既有字段偏移不变）----
    int32_t  code;                // 内部：最近一次失败的 MC_WS_ERR_*（成功 = 0）
    int32_t  reserved0;
} mc_ws_stats;

// ============================================================================
// 1) 低层 region 镜像 API（测试/复用；内部按 chunk 编辑批处理）
//
//    region 句柄在内存里持有 1024 个槽位：既有槽位保存原始 sector 对齐载荷
//    （不解压不重压，逐字节保留），编辑槽位保存新压缩载荷。commit 时按槽位顺序
//    重新装配 8 KiB 头 + 数据区，原子落盘（.tmp -> rename）。
// ============================================================================

typedef struct mc_ws_region mc_ws_region;

// 打开 region 文件做镜像编辑。文件不存在 = 空 region（成功）；存在但头部/偏移表
// 损坏返回 nullptr 并写 out->error（MC_WS_ERR_CORRUPT）。
mc_ws_region* mc_ws_region_open(const char* path, int compression, mc_ws_stats* out);
void          mc_ws_region_close(mc_ws_region* r);

// 用**已序列化的 chunk NBT**（未压缩）替换/新建一个区块。
// timestamp < 0 表示用当前 unix 秒。返回 MC_WS_OK / 负错误码。
int mc_ws_region_put_raw(mc_ws_region* r, int cx, int cz,
                         const uint8_t* nbt, size_t nbt_len,
                         int64_t timestamp, mc_ws_stats* out);

// 删除一个区块（offset 清零、时间戳清零）。原本不存在 -> 成功但 deleted=0。
int mc_ws_region_delete_slot(mc_ws_region* r, int cx, int cz, mc_ws_stats* out);

// 槽位是否存在（1/0；参数非法 -1）。
int mc_ws_region_slot_present(const mc_ws_region* r, int cx, int cz);

// 原子装配 + 落盘。成功返回 MC_WS_OK 并累加 bytes_out。
int mc_ws_region_commit(mc_ws_region* r, mc_ws_stats* out);

// ============================================================================
// 2) 批量编辑（一次打开/一次原子写）。mc_world_save_all 内部也走这里。
//    n_edits > 1024 明确报错（MC_WS_ERR_BOUNDS）。
// ============================================================================

typedef struct mc_ws_chunk_edit {
    int32_t        cx;
    int32_t        cz;
    const uint8_t* nbt;       // 序列化后的 chunk NBT（未压缩）
    size_t         nbt_len;   // 0 或 nbt==nullptr 表示删除该区块
    int64_t        timestamp; // <0 = 当前 unix 秒；删除时忽略（清零）
} mc_ws_chunk_edit;

// 编辑 region_path 指向的 .mca（不存在则新建）。既有未编辑区块原样保留。
int mc_world_save_edits(const char* region_path,
                        const mc_ws_chunk_edit* edits, size_t n_edits,
                        int compression, mc_ws_stats* out);

// ============================================================================
// 3) 从 store 写回（新区块/删除/时间戳/压缩/原子性 都走上面两层）
// ============================================================================

struct mc_chunk_store;

// Store saves compare captured block states against the saved record. A matching
// record keeps its compressed payload and timestamp. Changed blocks invalidate
// their chunk's saved light. Potential cross-chunk light changes also invalidate
// affected authoritative records on disk, including unloaded neighbors.
// Neighbor edits retain all non-light NBT and the existing region timestamp.
// Same-region light and terrain edits commit together. Cross-region invalidations
// commit before the changed terrain so a partial save can be retried safely.
//
// 写回单个已装载区块：(cx,cz) 必须已装载，否则 MC_WS_ERR_DATA。
// 目标 = region_dir/r.<rx>.<rz>.mca；目标区块缺失时使用 store 的源区块。
int mc_world_save_chunk(struct mc_chunk_store* s, const char* region_dir,
                        int cx, int cz, int compression, mc_ws_stats* out);

// 写回一个 region（rx,rz）内全部已装载区块（其余槽位原样保留）。
int mc_world_save_region_from_store(struct mc_chunk_store* s, const char* region_dir,
                                    int rx, int rz, int compression, mc_ws_stats* out);

// 全量刷盘：store 已装载的全部区块（按 region 分组，逐个原子写回）。
int mc_world_save_all(struct mc_chunk_store* s, const char* region_dir,
                      int compression, mc_ws_stats* out);

// 新建一个原本不存在的区块。states = MC_WS_SECTIONS × MC_WS_BLOCKS_PER_SECTION
// 个 stateId（section sy 的 local=(ly*16+lz)*16+lx）；states==nullptr 表示全 air。
// data_version <= 0 时用 MC_WS_DEFAULT_DATA_VERSION。目标 .mca 里其它区块保留。
int mc_world_save_new_chunk(const char* region_dir, int cx, int cz,
                            const uint16_t* states, size_t state_count,
                            int compression, int32_t data_version,
                            int64_t timestamp, mc_ws_stats* out);

// 删除一个区块（目标 .mca 其余区块保留）。
int mc_world_delete_chunk(const char* region_dir, int cx, int cz, mc_ws_stats* out);

// ============================================================================
// 4) 卸载刷盘（脏集合）
//
//    典型用法（区块池淘汰某区块之前）：
//        mc_world_saver_mark_dirty(sv, cx, cz);   // 该区块被改过
//        mc_world_saver_flush(sv, &st);           // 只写脏区块；失败明确报错
//    说明：store 目前没有逐区块淘汰接口，本原语供宿主卸载路径调用（需改
//    host/**，本任务写域不允许，见交付说明）。
// ============================================================================

typedef struct mc_world_saver mc_world_saver;

mc_world_saver* mc_world_saver_create(struct mc_chunk_store* s, const char* region_dir,
                                      int compression);
void            mc_world_saver_destroy(mc_world_saver* sv);
// 标记 (cx,cz) 为脏（重复标记幂等）。成功 0；参数非法/坐标越界负错误码。
int             mc_world_saver_mark_dirty(mc_world_saver* sv, int cx, int cz);
uint64_t        mc_world_saver_dirty_count(const mc_world_saver* sv);
// 只写脏区块；全部成功后清空脏集合。失败返回负错误码，脏集合保留（可重试）。
int             mc_world_saver_flush(mc_world_saver* sv, mc_ws_stats* out);
// 全量刷盘（忽略脏集合，等价 mc_world_save_all）。
int             mc_world_saver_flush_all(mc_world_saver* sv, mc_ws_stats* out);

// ============================================================================
// 5) level.dat 安全写回
// ============================================================================

// 只管理这些字段；set_* == 0 表示本次不动该字段。
typedef struct mc_ws_leveldat_patch {
    int32_t set_time;
    int64_t time;
    int32_t set_day_time;
    int64_t day_time;
    int32_t set_rain_time;
    int64_t rain_time;
    int32_t set_thunder_time;
    int64_t thunder_time;
    int32_t set_raining;
    int32_t raining;
    int32_t set_thundering;
    int32_t thundering;
    int32_t set_clear_weather_time;
    int64_t clear_weather_time;
    int32_t set_advance_time;
    int32_t advance_time;
    int32_t set_difficulty;
    int32_t difficulty;
    int32_t set_difficulty_locked;
    int32_t difficulty_locked;
    // round 145：运行期 gamerules 写回（set_gamerules=1 时写 game_rules 各条；仍在
    // 现有 game_rules 复合内，缺失则创建；保留其它未受管规则原样）。旧式 GameRules
    // 字符串不在此写回（新式 game_rules 为权威；读取时兼容旧式）。
    int32_t set_gamerules;
    int32_t gr_pvp;                 // Byte  minecraft:pvp
    int32_t gr_do_tile_drops;       // Byte  minecraft:block_drops
    int32_t gr_do_mob_loot;         // Byte  minecraft:mob_drops
    int32_t gr_do_mob_spawning;     // Byte  minecraft:spawn_mobs
    int32_t gr_random_tick_speed;   // Int   minecraft:random_tick_speed
    int32_t gr_do_weather_cycle;    // Byte  minecraft:advance_weather
    int32_t gr_do_fire_tick;        // Int   fire_spread_radius_around_player (!=0 true; 0 false)
    int32_t gr_keep_inventory;      // Byte  minecraft:keep_inventory
    int32_t gr_immediate_respawn;   // Byte  minecraft:immediate_respawn
    int32_t gr_max_block_modifications; // Int minecraft:max_block_modifications (>=1)
} mc_ws_leveldat_patch;

// Separate argument: existing callers pass exactly sizeof(mc_ws_leveldat_patch).
typedef struct mc_ws_spawn_patch {
    int32_t spawn_pos[3];
    float   spawn_yaw;
    float   spawn_pitch;
} mc_ws_spawn_patch;

typedef struct mc_ws_leveldat_stats {
    int32_t valid;            // 1 = 成功
    int32_t original_tags;    // 修改前 Data 的直接子标签数
    int32_t preserved_tags;   // 修改后仍存在的原有标签数（应 == original_tags）
    int32_t tags_added;       // 原本缺失、本次补写的受管字段数
    int32_t fields_written;   // 实际改写的受管字段数
    int32_t data_version;     // 原文件 DataVersion（存在时）
    int64_t time_after;       // 写后回读的 Time
    int64_t day_time_after;   // 写后回读的 DayTime
    char    backup_path[MC_WS_PATH_CAP];  // ".bak" 备份路径
    char    error[MC_WS_ERROR_CAP];
    int32_t code;             // MC_WS_ERR_*
    int32_t reserved0;
} mc_ws_leveldat_stats;

// 读 level.dat（gzip NBT）-> 只改 patch 指定字段 -> 备份 .bak -> 原子写回
// -> 重新解压/解析校验。成功返回 MC_WS_OK 并打印
//   "[worldsave] 已写回 level.dat（保留 N 个原有标签，改写 M 个受管字段）"
// 失败返回负错误码；若已改坏目标文件会尝试从 .bak 还原。
int mc_world_save_leveldat(const char* level_dat_path,
                           const mc_ws_leveldat_patch* patch,
                           mc_ws_leveldat_stats* out);
// Writes both patches in one transaction. A null spawn leaves the record untouched.
int mc_world_save_leveldat_with_spawn(const char* level_dat_path,
                                      const mc_ws_leveldat_patch* patch,
                                      const mc_ws_spawn_patch* spawn,
                                      mc_ws_leveldat_stats* out);

// Extra runtime rule changes are optional. Keep both the original C patch and
// the spawn API layout intact for consumers built against older runtimes.
typedef struct mc_ws_extra_rules {
    int32_t set_natural_regeneration;
    int32_t natural_regeneration;
    int32_t set_fire_spread_radius;
    int32_t fire_spread_radius;
    mc_gameplay_values gameplay;
} mc_ws_extra_rules;
int mc_world_save_leveldat_with_rules(const char* level_dat_path,
                                      const mc_ws_leveldat_patch* patch,
                                      const mc_ws_spawn_patch* spawn,
                                      const mc_ws_extra_rules* rules,
                                      mc_ws_leveldat_stats* out);

// ============================================================================
// 6) 进程级脏区块登记（P0 持久化接线：方块变更 -> 停服/World.save() 落盘）
//
//    背景：store 是内存权威，方块写路径（网络放块/破块/红石交互 + 方块刻引擎）
//    只改 store 段，从不落盘。这里提供**唯一的登记入口**：写成功后 O(1) 把区块
//    坐标记进进程级脏集合（幂等、线程安全）；停服（或 Java World.save()）时一次
//    性 flush，**只写脏区块**（其余槽位逐字节保留，走上面第 2 节的事务写回）。
//
//    · mark 只在写路径上做一次 mutex + set insert（实测 < 100 ns），**绝不写盘**；
//    · flush 是显式调用（停服清理链 / JNI worldSave），**不在 tick 路径**；
//    · flush 采用"快照 + 清空脏集合 + 写盘；失败则回填"：写盘期间新产生的 mark
//      落在新集合里，不会丢；失败时快照回填，可重试。
// ============================================================================

// 块坐标 -> 区块坐标后登记（y 忽略；调用方必须在 store 写成功后调用）。
int      mc_world_dirty_mark_block(int x, int y, int z);
int      mc_world_dirty_mark_chunk(int cx, int cz);
// B2：维度感知脏区块（0=overworld / 1=nether / 2=end）。无 dim 版本按当前
// store（mc_store_current() 的维度，TLS/全局）登记。
int      mc_world_dirty_mark_block_dim(int dim, int x, int y, int z);
int      mc_world_dirty_mark_chunk_dim(int dim, int cx, int cz);
uint64_t mc_world_dirty_count(void);
uint64_t mc_world_dirty_count_dim(int dim);
void     mc_world_dirty_clear(void);
// 读取当前脏集合快照（证据/诊断用；最多 cap 个，返回实际写入 out 的条目数）。
// 不改变脏集合；cx/cz 可为 NULL（只取数量，等价 mc_world_dirty_count）。
size_t   mc_world_dirty_snapshot(int* cx, int* cz, size_t cap);
size_t   mc_world_dirty_snapshot_dim(int dim, int* cx, int* cz, size_t cap);

// Java 直写（插件 Bukkit Block.setType / StoreView 直写段内存，0 JNI）不会经过任何
// C++ store 写函数，只在 Java→C++ 写通知环里留下记录。本函数读取环里**尚未消费**的
// 记录（不推进消费位点，随后由 mc_store_cmd_ring_drain 正常消费），把被改动的区块
// 登记为脏。必须在每次 drain 之前调用（宿主 tick 顶部 drain + Java drainWrites 两处）。
// 返回登记的区块数；环未初始化/损坏返回 0。SPSC 消费侧调用安全。
uint64_t mc_world_dirty_mark_from_ring(void);

// 把当前脏集合快照落盘（只写这些区块）。选区块、复制段状态和容器变更时持有
// 容器仓库锁（仓库 → 脏集合），释放后才编码和写盘。store 写回按快照顺序发布。
// 成功返回 MC_WS_OK，失败返回负错误码并回填脏集合。调用方需保持 store 已装载。
int mc_world_dirty_flush(struct mc_chunk_store* s, const char* region_dir,
                         int compression, mc_ws_stats* out);

#ifdef __cplusplus
}

#include <span>
#include <string>
#include <utility>
#include <vector>

// Shared Anvil reader for the container repository. Missing source chunks return
// MC_WS_ERR_DATA. Invalid framing or decompression returns an error without a tree.
namespace mc::worldsave {
void mark_dirty_chunks(std::span<const std::pair<int, int>> chunks);
void mark_dirty_chunks(int dimension, std::span<const std::pair<int, int>> chunks);
void publish_dirty_chunk(int cx, int cz, void* context, void (*publish)(void*) noexcept);
int read_chunk_nbt(const mc_chunk_store* store, int cx, int cz,
                   std::vector<uint8_t>& nbt, std::string& error);
}
#endif
