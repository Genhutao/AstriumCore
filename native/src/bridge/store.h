// ============================================================================
//  动态区块池（冻结接口；实现由 native/src/bridge/store.cpp 提供）
//  契约：docs/contracts/chunk-store-v1.md
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>

#ifdef __cplusplus
#include <array>
#include <memory>
#endif

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_chunk_store mc_chunk_store;

typedef struct mc_store_stats {
    uint64_t chunks_loaded;
    uint64_t sections_allocated;
    uint64_t bytes_allocated;
    uint64_t blocks_written;
    uint64_t palette_unresolved;
    char     error[256];
    // P13-2：诚实统计（**追加在末尾**，既有字段顺序/偏移不变）。
    // chunks_loaded 是装载范围里"文件存在"的区块数（含全 air），容易读成"有数据"；
    // 下面两个按实际分配结果统计：
    //   chunks_with_data = 至少有一个非空段的区块数
    //   sections_used    = 非空段总数（== 实际分配的段数；恒 == sections_allocated）
    uint64_t chunks_with_data;
    uint64_t sections_used;
} mc_store_stats;

mc_chunk_store* mc_store_create(void);
void            mc_store_destroy(mc_chunk_store* s);

int  mc_store_load_region(mc_chunk_store* s, const char* region_dir,
                          int cx0, int cz0, int cx1, int cz1, mc_store_stats* out);

enum mc_store_chunk_load_result {
    MC_STORE_CHUNK_LOADED = 0,
    MC_STORE_CHUNK_MISSING = 1,
    MC_STORE_CHUNK_ERROR = 2,
};

// Resolve an existing Anvil chunk into the authoritative store. Already loaded
// chunks stay resident, including their live mutations, until reload or destroy.
// MISSING covers absent coordinates, lack of a source, and coordinates outside
// the store's supported world. Anvil read/decode errors and store capacity or
// allocation errors return ERROR and fill the optional buffer.
// Concurrent calls are supported. Bulk load and destruction require quiescence.
int mc_store_load_chunk(mc_chunk_store* s, int cx, int cz,
                        char* error, std::size_t error_n);

// 模组方块持久化（modblocks 侧车）：运行时方块注册完成时由注册表调用；把已装载区块中
// 等待该方块的侧车条目落成运行时 state（未装载区块的条目留待区块加载时应用）。
void mc_store_on_runtime_block_registered(const char* name);
// Read-only existence check and explicit load without generating a missing slot.
int mc_store_chunk_exists(const mc_chunk_store* s, int cx, int cz);
int mc_store_load_saved_chunk(mc_chunk_store* s, int cx, int cz, char* error, size_t error_n);

// /fillbiome：区块是否已装载/生成（lookup_chunk 非空；越界/未载入返回 0）。
// 0=unloaded, 1=saved or flat, 2=generated. Does not load the chunk.
int mc_store_chunk_source(const mc_chunk_store* s, int cx, int cz);
int mc_store_chunk_is_loaded(const mc_chunk_store* s, int cx, int cz);
// Live resident count, including lazy chunks and explicitly loaded empty chunks.
uint64_t mc_store_resident_count(const mc_chunk_store* s);
// Highest non-air block in the actual dimension bounds, or its floor for an empty column.
int mc_store_surface_y(const mc_chunk_store* s, int x, int z);

uint32_t mc_store_get(const mc_chunk_store* s, int x, int y, int z);

// /execute if blocks. Caller holds play_store_write_mutex while live block writers exist.
// >=0 matched count, -1 different, -2 invalid bounds, -3 unloaded, -4 unreadable container.
int mc_store_compare_blocks(const mc_chunk_store* s, int sx, int sy, int sz,
                            int dx, int dy, int dz, int nx, int ny, int nz, int masked);

// P9b-2：只读取已分配段的首地址（镜像摊平按段 memcpy 用，段内 local=(ly*16+lz)*16+lx）。
// 未装载区块 / 区块索引越界 / section 越界 / 该段未分配（全 air）一律返回 nullptr。
const uint16_t* mc_store_section_ptr(const mc_chunk_store* s, int cx, int cz, int section);

// 写一个方块（P8b-2）；追加进覆盖层（1024 × 16B），满 / 越界 / 未装载返回 0
int      mc_store_set(mc_chunk_store* s, int x, int y, int z, uint32_t state);

// P8b-2：覆盖层提交 + 事件绑定（契约 docs/contracts/store-event-v1.md）
int      mc_store_commit(mc_chunk_store* s);            // 返回实际提交条数
void     mc_store_bind_bridge(mc_chunk_store* s, struct mc_bridge* b);
int      mc_store_overlay_full(mc_chunk_store* s);      // 1 = 满了（测试用）

// 第14轮：确定性密实填充（每个已装载区块的 24 段 × 4096 格全写非 air state）。
// 用于验证"密集世界"的写回往返与性能（fixture 本身只有 36 个有数据区块）。
uint64_t mc_store_fill_dense(mc_chunk_store* s, uint32_t pattern_seed);

// 填充/写入后的当前统计（重数 grid）：用于 [?storefill] 行诚实地报告"填满后有多少数据"。
// 与装载期 mc_store_stats 的 chunks_with_data / sections_used 同口径：
//   chunks_with_data = 至少有一个非空段的区块数
//   sections_used    = 非空段总数
// 未装载 / 参数为空 -> 两者都写 0（指针为 nullptr 则忽略）。
void mc_store_current_stats(mc_chunk_store* s, uint64_t* chunks_with_data,
                            uint64_t* sections_used);

// R13：装载期未解析 palette 项计数（>0 时写回必须拒绝，否则未知方块会被写成空气）
uint64_t mc_store_palette_unresolved(const mc_chunk_store* s);

// A-7：静默写（写段 + 只刷该槽位、**不发事件**）—— 用于事件取消后的回滚，
// 避免 Java 侧直写权威 store 段而绕过 C++。
int      mc_store_apply_silent(mc_chunk_store* s, int x, int y, int z, uint32_t state);

// ---------------------------------------------------- P15：Java→C++ 写通知环
// Java 直写 store 段内 u16（0 JNI）后，把"发生了什么"追加进本环；C++ 在 tick 边界
// drain，逐条生成 EV_BLOCK2（b=新值、reserved=前值）并标脏（刷新 v2 指针槽）。
//
// 环由 C++ 首次调用 mc_store_cmd_ring() 时分配（64 B 对齐、进程内稳定、永不释放），
// 布局（与 Java 侧 BridgeLayout 一致，8 × u64 头 + 16384 × 32 B 记录 = 512 KiB）：
//   +0  u64 magic   = 0x4D43434D44524731 ("MCCMDRG1")
//   +8  u64 abi     = 1
//   +16 u64 capacity= 16384（记录条数，2 的幂；P16：1024 → 16384）
//   +24 u64 head    （消费者推进，C++ 写）
//   +32 u64 tail    （生产者推进，Java 写）
//   +40 u64 dropped （**通知环自身**的丢弃数：生产者越界等防御性丢记录，C++ 写）
//   +48 u64 reserved
//   +56 u64 reserved
//
// 注意 dropped 分列：本头 +40 只统计"通知环丢记录"；drain 时若 bridge 事件环已满，
// 因此丢掉的**事件**计入桥头 reserved[2]（events_dropped，见 abi.h / bridge.cpp），
// 两者口径不同、互不混算。
//   +64 记录区，每条 32 B：
//     +0 u32 x  +4 u32 y  +8 u32 z  +12 u32 newState  +16 u32 oldState
//     +20 u32 flags(0)  +24 u64 seq（生产者写，可见性凭据）
//
// 未初始化 / 分配失败返回 nullptr；capacity 在未初始化时返回 0。
uint64_t* mc_store_cmd_ring(void);
uint32_t  mc_store_cmd_ring_capacity(void);

// drain 环里 [head, tail) 的全部记录，返回消费条数；逐条发 EV_BLOCK2 + 标脏。
// 以环里的 newState 为准（Java 已直写段内存，此处只发事件），oldState 作 reserved。
// 未绑定 bridge 时只消费不推事件；s 为空返回 0（不消费）。SPSC：生产者 Java tick
// 线程写 tail，消费者宿主线程读 tail(acquire)/写 head(release)。
// P16：Java 在 plugin.onTick 之后、drainEvents 之前经 JNI drainWrites() 显式调用本函数
// （事件同 tick 可见、末 tick 不丢）；宿主 tick 顶部仍保留一次调用作为上一 tick 残留的兜底。
uint64_t mc_store_cmd_ring_drain(mc_chunk_store* s);

// 当前 store 单例（供 JNI 下调用与 host tick 提交使用）
void            mc_store_set_current(mc_chunk_store* s);
mc_chunk_store* mc_store_current(void);

// ---------------------------------------------------- B2：多维度 store（0 overworld / 1 nether / 2 end）
// mc_store_current() 返回**当前线程**的 store：连接线程按玩家所在维度设置 TLS；
// 未设置 TLS 时回退全局当前 store（宿主 tick / Java 桥默认 overworld）。
void            mc_store_set_thread_current(mc_chunk_store* s);
int             mc_store_dimension(const mc_chunk_store* s);          // 0/1/2；空或非法 = -1
// 装载时解析的 worldgen 开关/种子（flat 世界 enabled=0、seed=默认常量）。
int             mc_store_worldgen_enabled(const mc_chunk_store* s);   // 1/0；空 -> 0
std::int64_t    mc_store_worldgen_seed(const mc_chunk_store* s);      // 空 -> 默认种子
void            mc_store_set_dimension(mc_chunk_store* s, int dim);   // 创建后/装载前设置
void            mc_store_register_dimension(int dim, mc_chunk_store* s);
mc_chunk_store* mc_store_dimension_store(int dim);
uint64_t mc_store_hash(const mc_chunk_store* s);
int      mc_store_has_chunk(const mc_chunk_store* s, int cx, int cz);

// ---------------------------------------------------- P11-2 写回用只读访问器
// 源 region 目录（mc_store_load_region 时记录，用于把区块写回时读回原 chunk 的
// 非 block_states 标签）。未装载 / 参数为空 -> ""（绝不返回 nullptr）。
const char* mc_store_source_dir(const mc_chunk_store* s);

// Startup preload rectangle [cx0,cx1)×[cz0,cz1) in chunk coordinates, used by
// the fixed-size view and legacy bulk operations. On-demand loads can lie
// outside it. Returns 0 on an unloaded store or invalid arguments.
int mc_store_chunk_bounds(const mc_chunk_store* s,
                          int* cx0, int* cz0, int* cx1, int* cz1);

// ---------------------------------------------------- 世界模拟迭代访问器
// 遍历当前已装载的全部区块：预载矩形网格 [min_cx,min_cx+nx)×[min_cz,min_cz+nz)
// 中非空 chunk，随后是 lazy 按需装载桶（桶序 + 链序，确定）。
// 约定：只读；调用方不得在 visitor 内破坏 store（装载/写块/销毁）。并发语义：
// 网格与 lazy 链在装载完成后只增不改（lazy 节点发布后 next 不可变），本函数用
// acquire 读取桶头，可与热路径读写并发；但不得与 mc_store_load_region /
// mc_store_destroy 并发（装载/销毁要求静止）。visitor 可为空（no-op）。
typedef void (*mc_store_chunk_visitor)(void* ctx, int cx, int cz);
void mc_store_visit_chunks(const mc_chunk_store* s, mc_store_chunk_visitor visitor, void* ctx);

// 返回 24 位段掩码：bit sy = 段 sy 已分配（可能全 air 但已分配）；未装载返回 0。
// 读法与 mc_store_get 相同（acquire 读段指针）。
uint32_t mc_store_chunk_section_mask(const mc_chunk_store* s, int cx, int cz);

// 交叉校验：对 [0,4)×[0,4)×y[0,64) 与 world-layout-v1 逐块比对
// 成功返回 0；msg 写摘要（可为多行）
int mc_store_crosscheck(const mc_chunk_store* s, struct mc_bridge* b, char* msg, unsigned long long n);

// 基准：1,000,000 次伪随机 get，返回 0 并写 ns/op 到 msg
int mc_store_bench(const mc_chunk_store* s, char* msg, unsigned long long n);

#ifdef __cplusplus
}

namespace mc::flat { struct Preset; enum class Completion; }
namespace mc::store_detail {
// Internal lifecycle hooks. No owner metadata is stored in the shared view.
void forget_view_owner(mc_chunk_store* store);
// Sticky bits are hints only. Recheck both feet and head against live blocks.
std::uint32_t portal_sections(mc_chunk_store* store, int cx, int cz, bool saved);

// One lighting build can keep up to nine of these. A resident view borrows
// store sections. A disk view owns only the sections emitted by the decoder.
class LightChunkSnapshot {
public:
    LightChunkSnapshot() = default;
    LightChunkSnapshot(const LightChunkSnapshot&) = delete;
    LightChunkSnapshot& operator=(const LightChunkSnapshot&) = delete;

    bool resident() const noexcept { return resident_; }
    const std::uint16_t* section(int index) const noexcept {
        return static_cast<unsigned>(index) < sections_.size() ? sections_[index] : nullptr;
    }

private:
    friend int snapshot_light_chunk(const mc_chunk_store*, int, int, LightChunkSnapshot&,
                                    char*, std::size_t);
    std::array<const std::uint16_t*, 24> sections_{};
    std::array<std::unique_ptr<std::uint16_t[]>, 24> owned_{};
    bool resident_ = false;
};

// LOADED includes saved all-air chunks. MISSING includes empty slots, absent
// source and out-of-world coordinates. ERROR gives an optional read diagnostic.
// All section pointers expire when out is destroyed or reused. Resident cells
// are live and must be read atomically. Store reload/destruction require quiescence.
int snapshot_light_chunk(const mc_chunk_store* store, int cx, int cz, LightChunkSnapshot& out,
                         char* error = nullptr, std::size_t error_n = 0);

const mc::flat::Preset& flat_preset(const mc_chunk_store* store);
bool is_flat_overworld(const mc_chunk_store* store) noexcept;
mc::flat::Completion flat_completion(const mc_chunk_store* store, int cx, int cz);
void flat_saved(mc_chunk_store* store, int cx, int cz);
// Synchronous JNI fallback. Returns whether this record reached the store.
int write_now(mc_chunk_store* store, int x, int y, int z, std::uint32_t state);

// Emit the usual bridge event for a block already committed by the repository.
void announce_block(mc_chunk_store* store, int x, int y, int z,
                    std::uint32_t before, std::uint32_t after);

// Called by the container repository while it holds its lifecycle lock.
// Zero means validation/allocation failed or the expected state changed.
int compare_exchange(mc_chunk_store* store, int x, int y, int z,
                     std::uint32_t expected, std::uint32_t desired);
}
#endif