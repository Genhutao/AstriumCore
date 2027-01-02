// ============================================================================
//  动态区块池 v1（P4a-1）实现
//  契约：docs/contracts/chunk-store-v1.md（冻结）
//
//  形态：
//    - 稀疏区块表：按装载范围 [cx0,cx1)×[cz0,cz1) 建线性表（grid）；
//      每个区块 24 个段指针（段 = 16×16×16 = 4096 × u16 = 8 KB），按需分配。
//    - 空段（全 air）不分配 -> sections[i] == nullptr。
//    - 启动网格只读；按需装载的区块另由稀疏索引发布，发布后一直保留到清理。
//    - 上限 MAX_CHUNKS = 4096，超出返回错误而非崩溃。
//
//  并发模型（P17：N5 让连接线程与宿主 tick 线程同时写 store）：
//    - **读**：mc_store_get / mc_store_section_ptr 全无锁，先查启动网格再查稀疏索引，
//      **段指针用 atomic acquire 读**（sections[si].load(acquire)，与发布端
//      release/CAS 配对；见下方 store_chunk 的“指针槽读写协议”与审计 #7），
//      段内 u16 用对齐普通访问（2B 单拷贝原子，并发写同一格 = 契约内的“后写者赢”，
//      与 Java 直写同一假设）。
//    - **写**：段内 u16 用 atomic store（多线程写同一格 = 良定义的“后写者赢”）；
//      段“按需分配”用原子 CAS：同一段只会被安装一次，输者释放自己的副本后复用赢家
//      的段 -> 不会出现“后写者覆盖指针、前者写入落进泄漏段”的静默丢失。
//    - **不同区块/不同段/同段不同格可完全并行**：写热路径没有锁、没有共享计数器
//      （sections_allocated 只在真正分配时做一次 fetch_add）。
//    - 生命周期（load/destroy）仍为**静止期约定**：只允许在没有并发读写时调用
//      （store_clear 会释放段、grid 和稀疏索引）。仅按需装载可与读写并行。
//
//  解码复用 anvil.cpp 追加的 anvil_visit_chunk（只读，不改变 probe 行为）。
//  坐标：anvil 回调的 y 已是「存档 y + 64」偏移（= (sectionY+4)*16+ly），
//        即世界底部 y=-64 对应回调 y=0；段索引 sy = y >> 4 ∈ [0,24)。
// ============================================================================
#include "store.h"
#include "modblocks.h"
#include "biome_overrides.h"
#include "blockentity.h"
#include "chunk_metadata.h"
#include "chunk_extras.h"
#include "structure_starts.h"
#include "nbt.h"
#include "packet_light_cache.h"
#include "storeview.h"
#include "play_state.h"  // P0：Java setDropItems(false) 下行通知的登记/消费接口 + flags 常量

#include <algorithm>
#include <array>
#include <atomic>
#include <bit>
#include <cstdlib>
#include <chrono>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <new>
#include <string>
#include <unordered_map>
#include <vector>

#if defined(_WIN32)
#  ifndef WIN32_LEAN_AND_MEAN
#    define WIN32_LEAN_AND_MEAN
#  endif
#  include <windows.h>
#else
#  include <sys/mman.h>
#endif

#include "anvil.h"
#include "leveldat.h"
#include "classic_754.h"
#include <filesystem>
#include "worldsave.h"
#include "dragon_egg.h"
#include "rose_index.h"
#include "wither_rose.h"
#include "end_gateway.h"
#include "blaze_spawner.h"
#include "beacon.h"
#include "../../gen/light_data.gen.h"
#include "sign_text.h"
#include "nether_fortress.h"
#include "nether_portal.h"
#include "forceload.h"
#include "mcchajian/bridge/abi.h"
#include "mcchajian/bridge/impl/bridge_impl.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "threadpool.h"
#include "world.h"
#include "worldgen.h"  // P0：缺失 overworld 区块的确定性程序化生成


// 本实现是纯内存热路径（mc_store_get 基准要求 ns/op ≤ 10）。宿主 Debug 预设为
// /Od，函数调用与分支开销会使单次 get 超过阈值；本文件自带数据/逻辑极简，
// 仅对本 TU 重新开启默认优化（不影响其他翻译单元或 ABI）。
#if defined(_MSC_VER)
#pragma runtime_checks("", off)
#pragma optimize("", on)
#endif

#if defined(_MSC_VER)
#define MC_HOT __forceinline
#else
#define MC_HOT inline
#endif

namespace {

constexpr int          kSections       = 24;      // y -64..319 -> 24 段
constexpr std::size_t  kBlocksPerSec   = 4096;    // 16×16×16
constexpr std::size_t  kSectionBytes   = kBlocksPerSec * sizeof(std::uint16_t); // 8192
constexpr int          kChunkShift     = 4;       // 16 = 1<<4
constexpr int          kChunkLimit     = (1 << 20) / 16; // 区块坐标 ±2^16（x,z 世界域 ±2^20）
constexpr int          kMinY           = -64;
constexpr int          kMaxY           = 319;     // 24 段覆盖 y -64..319
constexpr std::size_t  kMaxChunks      = 4096;
constexpr std::size_t  kLazyBuckets    = 1024;
constexpr std::size_t  kMissingBuckets = 4096;
constexpr std::size_t  kLoadStripes    = 64;
// Both bucket arrays are indexed by the same hash. A collision in either
// array must select the same mutex, including for unrelated coordinates.
static_assert(kLazyBuckets % kLoadStripes == 0 && kMissingBuckets % kLoadStripes == 0);
constexpr auto         kMissingTtl     = std::chrono::seconds(30);
constexpr std::uint32_t kInvalidBlock  = 0xFFFFFFFFU;

// P8b-2 覆盖层容量（契约 store-event-v1 §2：1024 条 × 16 B）
constexpr std::size_t  kOverlayCap     = 1024;

// P8b-2 事件类型（契约 store-event-v1 §3）：EV_BLOCK2=3（legacy 窗口内仍发它）；
// 窗口外发 EV_BLOCK2_WIDE=5（abi.h；P0 宽坐标，append-only 新增 type，不改 type 3 语义）。
// 常量直接引用 abi.h 的 MC_EV_BLOCK2 / MC_EV_BLOCK2_WIDE，不再本地重复定义。

// P8b-2 覆盖层记录：{u32 x, u32 y, u32 z, u32 state} = 16 B
// 写由 mc_store_set 追加进覆盖层；提交时逐条落到段内 u16。
struct store_overlay_record {
    std::uint32_t x;
    std::uint32_t y;
    std::uint32_t z;
    std::uint32_t state;
};

// 段指针槽：写者是“按需分配”的并发路径（多线程首次写同一段），读者是热路径
// mc_store_get。安装用 CAS（慢路径、每段一次）：同一段只会被安装一次，输者释放
// 自己的副本 -> 无泄漏、无静默丢失。
//
// 指针槽的读写协议（审计 #7，**注释即实现**）：
//   · 发布：store_section_alloc 的 CAS 成功分支是 release（acq_rel）——段清零 +
//     首格写入先于指针对读者可见；装载/填充（静止期）路径用 release store。
//   · 读取：热路径与 store_section_impl / store_apply_block_ex **一律 acquire**
//     （sections[si].load(std::memory_order_acquire)）。普通 load 只在 x86-64 TSO
//     上碰巧成立；ARM64 等弱内存序架构上读者可能看到“指针已发布、段内容尚不可见”，
//     mc_store_get 对刚写过的方块返回 air（真实丢数据），形式上也属数据竞争（UB）。
//   · 段内 u16：对齐普通 load/store（2B 单拷贝原子，同一格并发写 = “后写者赢”）。
//     指针 acquire 已经建立“段可见性”，故 u16 不需额外内存序；与 Java 直写段内
//     u16 的既有假设一致，见 docs/contracts/store-view-v2.md §7。
//
// 为什么槽类型是 std::atomic<std::uint16_t*> 而不是“普通指针 + atomic_ref”：
//   本 TU 在 Debug (/Od) 构建下不内联任何函数，atomic_ref 的构造 + load 会编成
//   **两次**函数调用（实测热路径 6.3 -> 13.5 ns，打穿 p4a 的 ns_per_op<=15 门限）；
//   改成原子成员后每个读取点只有一次 load 调用（Release 下内联为一条 mov），
//   在保持“真实 acquire（全架构正确）”的同时把 /Od 的额外开销压到最小。
struct store_chunk {
    std::atomic<std::uint16_t*> sections[kSections]{}; // nullptr = 全 air（未分配）
    // Sticky, per section. Store writers can skip gravity probes in every
    // chunk that has never contained a dragon egg.
    std::atomic<std::uint32_t> egg_sections{0};
    std::atomic<std::uint32_t> portal_sections{0};
    std::atomic<std::uint32_t> rose_sections{0};
    std::atomic<mc::flat::Completion> flat_completion{mc::flat::Completion::none};
    // P0：该区块是否由 worldgen 生成（仅生成区块为 true；发布前写、发布后只读）。
    // chunk_packet 的群系钩子据此只在生成区块上写真实群系，存档区块字节不变。
    bool generated_by_worldgen = false;
    // Internal only. Publish the new version after a successful block change.
    std::atomic<std::uint64_t> light_revision{1};
    // False for generated terrain, flat completion of an absent slot and
    // mod-only chunks. They have no saved record for the v1 side tables.
    bool has_saved_record = false;
    // The owning metadata mutex guards these fields after publication.
    mc::chunkdata::Snapshot extras;
    std::atomic<unsigned char> spawner_status{0}; // 0 none, 1 blank, 2 active
    std::uint64_t last_inhabited_step = 0;
    bool activity_pending = false;
    bool activity_saved = false;
};

// Nodes and links are immutable after publication. Block writes affect only
// their chunk's sections, so they never need the cold-load mutex.
struct lazy_chunk {
    int cx;
    int cz;
    store_chunk* chunk;
    lazy_chunk* next;
};

struct missing_chunk {
    int cx = kChunkLimit; // sentinel outside the supported world
    int cz = 0;
    std::chrono::steady_clock::time_point expires{};
};

MC_HOT std::uint32_t chunk_hash(int cx, int cz) noexcept {
    auto h = (static_cast<std::uint32_t>(cx) * 0x9E3779B1u) ^
             (static_cast<std::uint32_t>(cz) * 0x85EBCA77u);
    return h ^ (h >> 16);
}

MC_HOT bool chunk_coord_valid(int cx, int cz) noexcept {
    return cx >= -kChunkLimit && cx < kChunkLimit &&
           cz >= -kChunkLimit && cz < kChunkLimit;
}

} // namespace

// 句柄（C ABI 冻结接口的不透明类型；此处给出内部定义）。
struct mc_chunk_store {
    // R13：装载时未能解析的 palette 项数量（>0 时禁止写回，避免把未知方块写成空气）
    std::atomic<std::uint64_t> saved_unresolved{0};
    // 稀疏线性表：覆盖装载范围的矩形网格，元素为 chunk 指针或 nullptr。
    int                     min_cx = 0;
    int                     min_cz = 0;
    int                     nx     = 0;
    int                     nz     = 0;
    store_chunk**           grid   = nullptr;   // nx*nz

    // A stripe owns its append-only index chains and expiring negative cache.
    // Other stripes may decode or generate terrain concurrently.
    std::array<std::mutex, kLoadStripes> chunk_load_mu;
    std::array<std::atomic<lazy_chunk*>, kLazyBuckets> lazy_chunks{};
    std::array<missing_chunk, kMissingBuckets> missing_chunks{};
    std::atomic<std::uint64_t> chunks_loaded{0};
    // 真实段分配数（CAS 成功才 +1）：多线程可同时分配不同区块的段 -> 原子计数。
    std::atomic<std::uint64_t> sections_allocated{0};

    // P8b-2 覆盖层（契约 store-event-v1 §2）：1024 × 16 B，满 -> set 返回 0（背压）。
    store_overlay_record    overlay[kOverlayCap] = {};
    int                     overlay_count = 0;
    // 只覆盖“set + commit”成对语义的小锁：覆盖层是顺序语义，且只有宿主/JVM tick
    // 线程使用；段写入本身走无锁 CAS，不受此锁影响（不降低写并行度）。
    std::mutex              overlay_mu;

    // P8b-2 事件绑定（契约 store-event-v1 §3）：非空时 commit 逐条发 EV_BLOCK2。
    mc_bridge*              bridge = nullptr;

    // P11-2：源 region 目录（写回时读回原 chunk 用；只读访问器见 mc_store_source_dir）。
    std::string             source_dir;
    std::shared_ptr<mc::biomeoverrides::State> biome_overrides;
    mc::metadata::State metadata;
    std::shared_ptr<mc::structures::SearchIndex> structure_index; // host tick only
    std::uint64_t inhabited_step = 0;
    std::vector<std::pair<int, int>> active_changes;
    mc::tickets::State tickets;
    mc::lighting::PacketLightCache packet_light;
    // 模组方块侧车（第 25 轮）：chunk_key -> 尚未落地的运行时方块条目。
    // 加载时/运行时方块注册后应用到已装载区块；未装载区块保留条目等待加载。
    std::mutex              modblocks_mu;
    bool                    modblocks_loaded = false;
    // Immutable between load_region and quiescent clear. No per-chunk lock
    // for the usual case of a world without a mod block sidecar.
    bool                    has_modblock_entries = false;
    std::unordered_map<std::uint64_t, std::vector<mc::modblocks::Entry>> modblocks;
    mc::flat::Preset        flat_preset;
    bool                    flat_overworld = false;
    bool                    classic_754 = false; // explicitly set before loading, as for dimension

    // P0 动态世界生成：装载时解析一次（env 开关 / overworld / flat / seed）。
    // worldgen_active() = worldgen_enabled && flat_preset.data_version == 0；
    // flat 世界永不生成（保持既有 flat/missing/negative-cache 行为）。
    bool                    worldgen_enabled = false;
    std::int64_t            worldgen_seed = mc::worldgen::kDefaultSeed;
    std::atomic<bool>       has_dragon_eggs{false};
    mc::roses::Index<store_chunk> roses;
    mc::chunkdata::Beacons broken_beacons; // guarded by metadata.mutex
    std::atomic<std::uint32_t> active_spawner_chunks{0};
    // B2：维度（0=overworld / 1=nether / 2=end）；装载前由 mc_store_set_dimension 设置。
    int                     dimension = 0;
};

namespace {

void set_error(mc_store_stats* out, const char* msg) {
    if (out != nullptr) {
        std::snprintf(out->error, sizeof(out->error), "%s", msg);
    }
}

// Retire published segments for the Java pointer view. Private decode buffers
// have never been published and can be freed immediately on error.
void destroy_chunk(store_chunk* ch, bool published) noexcept {
    if (ch == nullptr) return;
    for (auto& section : ch->sections) {
        auto* seg = section.load(std::memory_order_relaxed);
        if (seg == nullptr) continue;
        if (published) {
            mc_store_view_retire_section(seg);
        } else {
            delete[] seg;
        }
    }
    delete ch;
}

// 释放所有段与区块，并重置表结构（保留句柄本身）。
void store_clear(mc_chunk_store* s) noexcept {
    if (s == nullptr) {
        return;
    }
    s->roses.clear();
    s->broken_beacons.clear();
    mc::dragon_egg::forget(s);
    mc::nether_portal::forget(s);
    s->has_dragon_eggs.store(false, std::memory_order_relaxed);
    s->active_spawner_chunks.store(0, std::memory_order_relaxed);
    // R3（P0，审查 B1/B2）：**释放前先失效** —— v2 指针表是 Java 直读入口，段被
    // delete[] 后表里仍是旧 VA 即悬垂。顺序：清空全部指针槽 + epoch++（读者此后读不到
    // 旧指针），再把段挂进 retire 列表（epoch 宽限期后才真正 free）。
    mc_store_view_invalidate_all(s);
    s->metadata.attrs.reset();
    s->metadata.entities.clear();
    s->inhabited_step = 0;
    s->active_changes.clear();
    s->structure_index.reset();
    s->tickets.clear();
    s->packet_light.clear();
    if (s->grid != nullptr) {
        const std::size_t cells =
            static_cast<std::size_t>(s->nx) * static_cast<std::size_t>(s->nz);
        for (std::size_t i = 0; i < cells; ++i) {
            destroy_chunk(s->grid[i], true);
        }
        delete[] s->grid;
        s->grid = nullptr;
    }
    for (auto& bucket : s->lazy_chunks) {
        auto* node = bucket.exchange(nullptr, std::memory_order_relaxed);
        while (node != nullptr) {
            auto* next = node->next;
            destroy_chunk(node->chunk, true);
            delete node;
            node = next;
        }
    }
    s->missing_chunks.fill(missing_chunk{});
    s->saved_unresolved.store(0, std::memory_order_relaxed);
    s->min_cx = 0;
    s->min_cz = 0;
    s->nx = 0;
    s->nz = 0;
    s->chunks_loaded = 0;
    s->sections_allocated.store(0, std::memory_order_relaxed);
    s->overlay_count = 0; // 覆盖层随装载清空（bridge 绑定时效跨装载保持）
    s->source_dir.clear(); // P11-2：源目录随内容失效（装载成功后再记录）
    s->modblocks_loaded = false;
    s->has_modblock_entries = false;
    s->modblocks.clear();
    s->flat_preset = {};
    s->flat_overworld = false;
    s->worldgen_enabled = false;
    s->worldgen_seed = mc::worldgen::kDefaultSeed;
}

// P0：该 store 的缺失 overworld 区块是否走 worldgen。
// flat 世界（flat_preset.data_version != 0，含 fixture world-20261209）永不生成。
bool worldgen_active(const mc_chunk_store* s) noexcept {
    return s != nullptr && s->worldgen_enabled && s->flat_preset.data_version == 0;
}

struct load_ctx {
    store_chunk*   chunk           = nullptr; // 当前区块（惰性分配）
    std::uint64_t* unresolved      = nullptr;
    std::uint64_t* blocks_written  = nullptr;
    std::uint32_t  section_mask    = 0;
    std::uint32_t  egg_sections    = 0;
    std::uint32_t  portal_sections = 0;
    std::uint32_t  rose_sections = 0;
    std::uint32_t  beacon_sections = 0;
    std::uint32_t  spawner_sections = 0;
};

std::uint16_t rose_state() noexcept {
    static const auto state = []() -> std::uint16_t {
        const int id = mc_reg_find_block("wither_rose");
        return id < 0 ? UINT16_MAX :
            static_cast<std::uint16_t>(mc_reg_block_default_state(static_cast<unsigned>(id)));
    }();
    return state;
}

// 每个方块回调：把非 air 状态写入对应段（段按需分配）。
void visit_block(void* user, int x, int y, int z, mc::anvil::PaletteEntry& entry) {
    auto* ctx = static_cast<load_ctx*>(user);
    if (ctx == nullptr) {
        return;
    }

    const auto block_index = entry.block_index;
    if (block_index == kInvalidBlock) {
        if (ctx->unresolved != nullptr) {
            ++(*ctx->unresolved);
        }
        return; // 名字未命中 -> 按 air 处理
    }
    // 未知名字仍按格计数。已知项首次使用才解析，空气和默认值也能复用。
    auto state = entry.cached_state;
    if (state == 0xFFFFFFFFU) {
        state = mc_reg_state_of(block_index, entry.keys, entry.vals, entry.n_props);
        if (state == 0) state = mc_reg_block_default_state(block_index);
        entry.cached_state = state;
        // Palette entries are section-local. Inspect each resolved entry
        // once, not every decoded cell or every chunk on each player join.
        static const auto egg = mc::dragon_egg::state();
        if (state == egg && static_cast<unsigned>(y) < 384u)
            ctx->egg_sections |= 1u << (y >> kChunkShift);
        static const auto gate = static_cast<unsigned>(mc_reg_find_block("nether_portal"));
        if (block_index == gate && static_cast<unsigned>(y) < 384u)
            ctx->portal_sections |= 1u << (y >> kChunkShift);
        if (state == rose_state() && static_cast<unsigned>(y) < 384u)
            ctx->rose_sections |= 1u << (y >> kChunkShift);
        if (state == mc::beacons::state() && static_cast<unsigned>(y) < 384u)
            ctx->beacon_sections |= 1u << (y >> kChunkShift);
        if (state == mc::spawners::state() && static_cast<unsigned>(y) < 384u)
            ctx->spawner_sections |= 1u << (y >> kChunkShift);
    }
    if (state == 0 || state > 0xFFFFU) {
        return; // air（或不可表示）不写入
    }

    const int sy = y >> kChunkShift; // 段索引 [0,24)
    if (sy < 0 || sy >= kSections) {
        return;
    }
    const int ly = y & 15;
    const int lx = x & 15;
    const int lz = z & 15;
    const std::size_t idx =
        (static_cast<std::size_t>(ly) * 16U + static_cast<std::size_t>(lz)) * 16U +
        static_cast<std::size_t>(lx);

    if (ctx->chunk == nullptr) {
        ctx->chunk = new store_chunk();
    }
    // No readers can see the chunk until the decode has completed.
    std::uint16_t* sec = ctx->chunk->sections[sy].load(std::memory_order_relaxed);
    if (sec == nullptr) {
        std::uint16_t* fresh = new std::uint16_t[kBlocksPerSec]();
        ctx->chunk->sections[sy].store(fresh, std::memory_order_relaxed);
        sec = fresh;
        ctx->section_mask |= std::uint32_t{1} << sy;
    }
    sec[idx] = static_cast<std::uint16_t>(state);
    if (ctx->blocks_written != nullptr) {
        ++(*ctx->blocks_written);
    }
}

#include "spawner_store.inl"

// Some worlds contain block-only beacons. Scan just the sections whose
// decoded palette contained one and do not dirty a chunk on a read.
void load_beacons(store_chunk& chunk, int cx, int cz, std::uint32_t sections) {
    using namespace mc::beacons;
    auto& extra = chunk.extras;
    if (extra.invalid_beacons) return;
    auto rows = std::make_shared<Beacons>();
    if (extra.beacons) {
        *rows = *extra.beacons;
        for (const auto& row : *rows) {
            if ((row.x >> 4) != cx || (row.z >> 4) != cz) {
                extra.invalid_beacons = true;
                return;
            }
        }
    }
    while (sections) {
        const int sy = std::countr_zero(sections);
        sections &= sections - 1;
        const auto* blocks = chunk.sections[sy].load(std::memory_order_relaxed);
        if (!blocks) continue;
        for (int i = 0; i < static_cast<int>(kBlocksPerSec); ++i) {
            if (blocks[i] != state()) continue;
            const Pos pos{cx*16+(i&15),sy*16-64+(i>>8),cz*16+((i>>4)&15)};
            if (locate(*rows,pos)!=rows->end()) continue;
            if (rows->size() >= kMaxRows || !initial(pos,rows->emplace_back())) {
                extra.invalid_beacons = true;
                return;
            }
            rows->back().changed = false;
        }
    }
    if (!rows->empty()) extra.beacons=std::move(rows);
}

// Callers publishing terrain can request flat completion. Read-only lighting
// snapshots pass no preset and decode exactly the saved block states.
int decode_chunk(const char* region_dir, int cx, int cz, load_ctx& ctx, mc_anvil_stats& st,
                 const mc::flat::Preset* preset, bool allow_missing, std::uint64_t load_id = 0) {
    int rc;
    try {
        bool can_finish = false;
        mc::chunkdata::Snapshot extras;
        rc = mc::anvil::visit_palette_chunk(region_dir, cx, cz, &visit_block, &ctx, &st,
                                            preset, &can_finish, load_id, &extras);
        const bool present = st.chunks_read != 0;
        const bool finish = rc == 0 && ctx.chunk == nullptr && preset != nullptr &&
            (present ? can_finish : allow_missing && preset->structures_disabled);
        if (rc == 0 && (present || finish) && ctx.chunk == nullptr) {
            ctx.chunk = new store_chunk();
        }
        if (present && ctx.chunk) {
            ctx.chunk->has_saved_record = true;
            ctx.chunk->extras = std::move(extras);
        }
        if (finish) {
            const int height = preset->classic_754 ? mc::classic754::kHeight : mc::flat::kHeight;
            const int first = preset->classic_754 ? mc::classic754::kSectionBase : 0;
            for (int y = 0; y < height && preset->layers[y] != 0; ++y) {
                const int sy = first + (y >> kChunkShift);
                auto* section = ctx.chunk->sections[sy].load(std::memory_order_relaxed);
                if (section == nullptr) {
                    section = new std::uint16_t[kBlocksPerSec]();
                    ctx.chunk->sections[sy].store(section, std::memory_order_relaxed);
                    ctx.section_mask |= std::uint32_t{1} << sy;
                }
                constexpr int kBlocksPerLayer = 16 * 16;
                std::fill_n(section + (y & 15) * kBlocksPerLayer, kBlocksPerLayer, preset->layers[y]);
                if (ctx.blocks_written != nullptr) *ctx.blocks_written += kBlocksPerLayer;
            }
            ctx.chunk->flat_completion.store(present ? mc::flat::Completion::existing :
                                                      mc::flat::Completion::missing,
                                             std::memory_order_relaxed);
        }
    } catch (const std::bad_alloc&) {
        rc = 1;
        std::snprintf(st.error, sizeof(st.error), "out of memory");
    } catch (...) {
        rc = 1;
        std::snprintf(st.error, sizeof(st.error), "exception while loading chunk");
    }
    if (rc != 0) {
        destroy_chunk(ctx.chunk, false);
        ctx.chunk = nullptr;
    }
    return rc;
}

// ---- P0：缺失 overworld 区块的确定性世界生成（worldgen） --------------------
// 生成器通过 emit 回调按本地坐标把非空气方块写给 store；段按需分配，布局与
// visit_block 完全一致（local=(ly*16+lz)*16+lx，ly=y&15，sy=y>>4）。
struct worldgen_emit_ctx {
    store_chunk*  chunk        = nullptr;
    std::uint32_t section_mask = 0;
};

std::uint16_t* worldgen_section(void* user, int sy) {
    auto* ctx = static_cast<worldgen_emit_ctx*>(user);
    if (!ctx->chunk) ctx->chunk = new store_chunk();
    auto& slot = ctx->chunk->sections[sy];
    auto* blocks = slot.load(std::memory_order_relaxed);
    if (!blocks) {
        blocks = new std::uint16_t[kBlocksPerSec]();
        slot.store(blocks, std::memory_order_relaxed);
        ctx->section_mask |= std::uint32_t{1} << sy;
    }
    return blocks;
}

void worldgen_emit(void* user, int lx, int y, int lz, std::uint16_t state) {
    auto* ctx = static_cast<worldgen_emit_ctx*>(user);
    if (ctx == nullptr || state == 0) return;
    // 第 127 轮：0xFFFF = 内部 carve 哨兵（结构挖空空气，如地下矿井走廊）。
    // 合法方块 state 均 < 0xFFFF；carve 在 terrain 发射之后把对应格清 0。
    const bool carve = (state == 0xFFFFu);
    // 与 visit_block 相同的段内布局：yr = 世界 y + 64（世界底 y=-64 → 0）。
    // （anvil 回调的 y 已带 +64 偏移；worldgen 回调传的是真实世界 y，这里补偏移。）
    const int yr = y + 64;
    const int sy = yr >> kChunkShift;
    if (sy < 0 || sy >= kSections) return;
    const int ly = yr & 15;
    const std::size_t idx =
        (static_cast<std::size_t>(ly) * 16U + static_cast<std::size_t>(lz)) * 16U +
        static_cast<std::size_t>(lx);
    if (carve && !(ctx->section_mask & (std::uint32_t{1} << sy))) return;
    auto* sec = worldgen_section(user, sy);
    sec[idx] = carve ? 0 : state;
}

// 生成 (cx,cz) 到 ctx.chunk。失败：释放半成品、写 error、返回 1。
int generate_worldgen_chunk(int dimension, std::int64_t seed, int cx, int cz, load_ctx& ctx,
                            char* error, std::size_t error_n, bool collect_pieces = true) {
    worldgen_emit_ctx emit;
    try {
        std::vector<mc::structures::Piece> pieces;
        mc::worldgen::ChunkSink sink{&emit, &worldgen_emit, &worldgen_section,
                                     collect_pieces ? &pieces : nullptr};
        char werr[160] = {};
        if (mc::worldgen::generate_chunk_dim(seed, dimension, cx, cz, sink, werr,
                                             sizeof(werr)) != 0) {
            destroy_chunk(emit.chunk, false);
            if (error != nullptr && error_n != 0) {
                std::snprintf(error, error_n, "%s", werr[0] != '\0' ? werr : "worldgen failed");
            }
            return 1;
        }
        if (emit.chunk && !pieces.empty()) {
            auto& extra = emit.chunk->extras;
            extra.structures = mc::structures::generate(cx, cz, pieces);
            extra.replace_structures = true;
        }
        if (dimension == 1 && emit.chunk) {
            for (const auto& wing : mc::worldgen::fortress::wings) {
                const int x = wing.x, z = wing.cage_z();
                if ((x >> 4) != cx || (z >> 4) != cz) continue;
                constexpr int y = 67;
                const auto* section = emit.chunk->sections[(y+64)>>4].load(std::memory_order_relaxed);
                if (!section || !mc::spawners::state() ||
                    section[((y&15)<<8) | ((z&15)<<4) | (x&15)] != mc::spawners::state()) continue;
                if (!mc::spawners::initial({x,y,z},emit.chunk->extras)) {
                    destroy_chunk(emit.chunk, false);
                    if (error && error_n) std::snprintf(error,error_n,"cannot encode fortress spawner");
                    return 1;
                }
            }
        }
        // The End contains true void. Publish an empty chunk with no sections,
        // not an out-of-world bedrock block to get a non-null callback.
        if (!emit.chunk && dimension == static_cast<int>(mc::worldgen::Dim::End)) {
            emit.chunk = new store_chunk();
        }
    } catch (const std::bad_alloc&) {
        destroy_chunk(emit.chunk, false);
        if (error != nullptr && error_n != 0) std::snprintf(error, error_n, "out of memory");
        return 1;
    } catch (...) {
        destroy_chunk(emit.chunk, false);
        if (error != nullptr && error_n != 0) {
            std::snprintf(error, error_n, "exception during worldgen");
        }
        return 1;
    }
    if (emit.chunk == nullptr) {
        if (error != nullptr && error_n != 0) {
            std::snprintf(error, error_n, "worldgen produced empty chunk");
        }
        return 1;
    }
    emit.chunk->generated_by_worldgen = true;
    ctx.chunk = emit.chunk;
    ctx.section_mask = emit.section_mask;
    return 0;
}

// ---- M1：并行装载的任务上下文 ------------------------------------------------
//  每个 chunk 只写自己的 grid[li] 与自己的计数器（天然隔离），装载后按 grid
//  顺序汇总，保证统计/错误与串行版逐位一致。index == grid 线性下标。
struct store_load_task {
    std::uint64_t               load_id    = 0;
    mc_chunk_store*             s          = nullptr;
    const char*                 region_dir = nullptr;
    int                         cx0        = 0;
    int                         cz0        = 0;
    int                         nx         = 0;
    std::vector<std::uint64_t>* unresolved = nullptr;
    std::vector<std::uint64_t>* written    = nullptr;
    std::vector<int>*           rcs        = nullptr;
    std::vector<mc_anvil_stats>* stats     = nullptr;
};

// 模组方块侧车应用（定义在文件后部：需要 lookup_chunk / store_section_alloc）。
void modblocks_ensure_loaded(mc_chunk_store* s);
void modblocks_apply_chunk(mc_chunk_store* s, int cx, int cz, store_chunk*& ch);

void store_load_one_chunk(void* user, int index) {
    auto* t = static_cast<store_load_task*>(user);
    if (t == nullptr || t->s == nullptr || t->s->grid == nullptr || t->region_dir == nullptr ||
        t->nx <= 0 || t->unresolved == nullptr || t->written == nullptr ||
        t->rcs == nullptr || t->stats == nullptr) {
        return;
    }
    const std::size_t li = static_cast<std::size_t>(index);
    const int cx = t->cx0 + index % t->nx;
    const int cz = t->cz0 + index / t->nx;

    load_ctx ctx;
    ctx.unresolved     = &(*t->unresolved)[li];
    ctx.blocks_written = &(*t->written)[li];
    // 段数统计以装载后按 grid 重数为准（与旧实现同口径），装载期不累加。

    (*t->rcs)[li] = decode_chunk(t->region_dir, cx, cz, ctx, (*t->stats)[li], &t->s->flat_preset, false, t->load_id);
    if ((*t->rcs)[li] == 0) {
        // 模组方块侧车：已注册的运行时方块还原进区块；未注册的留待注册后应用。
        modblocks_apply_chunk(t->s, cx, cz, ctx.chunk);
    }
    if (ctx.chunk && ctx.beacon_sections) load_beacons(*ctx.chunk,cx,cz,ctx.beacon_sections);
    if (ctx.chunk && ctx.rose_sections)
        t->s->roses.loaded(*ctx.chunk, ctx.rose_sections);
    t->s->grid[li] = ctx.chunk;
    if (ctx.chunk && (ctx.spawner_sections || ctx.chunk->extras.spawners)) {
        load_spawners(*ctx.chunk,cx,cz,ctx.spawner_sections);
        index_spawners(*t->s,*ctx.chunk);
    }
    if (ctx.chunk && ctx.portal_sections)
        ctx.chunk->portal_sections.store(ctx.portal_sections, std::memory_order_relaxed);
    if (ctx.chunk && ctx.egg_sections) {
        t->s->has_dragon_eggs.store(true, std::memory_order_relaxed);
        ctx.chunk->egg_sections.store(ctx.egg_sections, std::memory_order_relaxed);
        mc::dragon_egg::loaded(t->s, cx, cz, ctx.egg_sections);
    }
}

// 定位世界方块数组（world-layout-v1 只读视图）；失败返回 nullptr。
const std::uint32_t* world_blocks(const mc_bridge* b) noexcept {
    if (b == nullptr || b->base == nullptr || b->header == nullptr) {
        return nullptr;
    }
    const std::uint64_t off = b->header->reserved[0];
    if (off == 0) {
        return nullptr;
    }
    const auto* wb = static_cast<const unsigned char*>(b->base) +
                     static_cast<std::size_t>(off);
    return reinterpret_cast<const std::uint32_t*>(
        wb + static_cast<std::size_t>(mcchajian::bridge::world::kBlocksOff));
}

} // namespace

// P8b-4a：当前 store 单例。host attach 分支写入，JNI storeSet 与每 tick 的
// commit 读取；默认 nullptr（未 attach 时 storeSet 返回 0）。
namespace {
mc_chunk_store* g_store_current = nullptr;
thread_local mc_chunk_store* tls_store_current = nullptr;
mc_chunk_store* g_dimension_stores[3] = {nullptr, nullptr, nullptr};
}  // namespace

// ------------------------------------------------------------------ lifecycle
extern "C" mc_chunk_store* mc_store_create(void) {
    return new (std::nothrow) mc_chunk_store();
}

void mc::classic754::use_store(mc_chunk_store* store) noexcept {
    if (store && !store->grid) store->classic_754 = true;
}

bool mc::classic754::enabled(const mc_chunk_store* store) noexcept {
    return store && store->classic_754;
}

static bool store_y_valid(const mc_chunk_store* s, int y) noexcept {
    // The common vertical range is valid in every terrain profile. Consult
    // the dedicated classic profile only for extended-height coordinates.
    if (static_cast<unsigned>(y) < mc::classic754::kHeight) return true;
    return y >= kMinY && y <= kMaxY && !s->classic_754;
}

extern "C" void mc_store_destroy(mc_chunk_store* s) {
    if (s == nullptr) {
        return;
    }
    // Destruction is quiescent, as for store_clear. Avoid leaving global or
    // current-thread bindings pointing at an address a new store may reuse.
    if (g_store_current == s) g_store_current = nullptr;
    if (tls_store_current == s) tls_store_current = nullptr;
    for (auto& binding : g_dimension_stores) {
        if (binding == s) binding = nullptr;
    }
    mc::containers::forget(s);
    store_clear(s);
    mc::store_detail::forget_view_owner(s);
    delete s;
}

// ------------------------------------------------------------------ load
extern "C" int mc_store_load_region(mc_chunk_store* s, const char* region_dir,
                                    int cx0, int cz0, int cx1, int cz1,
                                    mc_store_stats* out) {
    if (out != nullptr) {
        *out = mc_store_stats{};
    }
    if (s == nullptr || region_dir == nullptr) {
        set_error(out, "invalid argument");
        return 1;
    }
    if (cx1 <= cx0 || cz1 <= cz0) {
        set_error(out, "invalid chunk range");
        return 1;
    }
    // 世界域约束：x,z ∈ [-2^20, 2^20) 对应区块坐标 ∈ [-2^16, 2^16]。
    // 装载时守住该边界，则 mc_store_get 的"区块索引命中即坐标在域内"成立。
    if (cx0 < -kChunkLimit || cx1 > kChunkLimit ||
        cz0 < -kChunkLimit || cz1 > kChunkLimit) {
        set_error(out, "region outside world bounds (x,z in [-2^20, 2^20))");
        return 1;
    }

    const long long nx = static_cast<long long>(cx1) - cx0;
    const long long nz = static_cast<long long>(cz1) - cz0;
    if (nx <= 0 || nz <= 0 ||
        static_cast<unsigned long long>(nx) * static_cast<unsigned long long>(nz) >
            kMaxChunks) {
        set_error(out, "chunk area exceeds 4096 limit");
        return 1;
    }

    // 单次装载：先清空旧内容（重复调用安全）。
    mc::containers::forget(s);
    store_clear(s);

    // P11-2：记录源 region 目录（写回时据此读回原 chunk 的其它标签）。
    try {
        s->source_dir = region_dir;
        s->flat_preset = mc::flat::load_preset(region_dir);
        auto path = std::filesystem::path(region_dir).lexically_normal();
        if (!path.has_filename()) path = path.parent_path();
        auto root = path.parent_path();
        if (root.filename() == "DIM-1" || root.filename() == "DIM1") root = root.parent_path();
        const bool dedicated = std::filesystem::exists(root / mc::classic754::kMarker);
        if (dedicated != s->classic_754 ||
            (s->dimension == 0 && s->flat_preset.classic_754 != s->classic_754)) {
            set_error(out, "dedicated 754 store and world profile disagree");
            return 1;
        }
        // P0 动态世界生成：开关/种子只在装载时解析一次。flat 世界（含 fixture
        // world-20261209）永不生成；非-flat 真实存档默认开启。详见 worldgen.h。
        const auto wg = mc::worldgen::resolve_config(
            region_dir, s->flat_preset.data_version != 0, s->dimension);
        s->worldgen_enabled = wg.enabled;
        s->flat_overworld = wg.flat_overworld;
        s->worldgen_seed = wg.seed;
        s->biome_overrides = mc::biomeoverrides::load(s->source_dir);
    } catch (...) {
        set_error(out, "out of memory");
        return 1;
    }

    s->min_cx = cx0;
    s->min_cz = cz0;
    s->nx = static_cast<int>(nx);
    s->nz = static_cast<int>(nz);
    const std::size_t cells =
        static_cast<std::size_t>(s->nx) * static_cast<std::size_t>(s->nz);
    s->grid = new (std::nothrow) store_chunk*[cells]();
    if (s->grid == nullptr) {
        store_clear(s);
        set_error(out, "out of memory");
        return 1;
    }

    // M1：并行装载（cz×cx -> 线性 chunk 下标）。每个 chunk 只写自己的 grid 槽位与
    // 自己的计数器；装载后按 grid 顺序汇总（统计求和、错误取第一个失败 chunk），
    // 与串行版逐位一致。线程数=1 / 未启动线程池时 parallel_for 直接串行执行。
    const std::size_t cell_count = cells;
    std::vector<std::uint64_t> unresolved(cell_count, 0);
    std::vector<std::uint64_t> written(cell_count, 0);
    std::vector<int> rcs(cell_count, 0);
    std::vector<mc_anvil_stats> stats(cell_count);

    // One explicit batch per API call, even if two stores reload concurrently.
    static std::atomic<std::uint64_t> next_load_id{1};
    store_load_task task;
    task.load_id    = next_load_id.fetch_add(1, std::memory_order_relaxed);
    task.s          = s;
    task.region_dir = region_dir;
    task.cx0        = s->min_cx;
    task.cz0        = s->min_cz;
    task.nx         = s->nx;
    task.unresolved = &unresolved;
    task.written    = &written;
    task.rcs        = &rcs;
    task.stats      = &stats;
    // 模组方块侧车在并行装载前一次性读入（避免多线程首次加载竞态）。
    modblocks_ensure_loaded(s);
    s->has_modblock_entries = !s->modblocks.empty();
    mc_threadpool_parallel_for(static_cast<int>(cell_count), &store_load_one_chunk, &task);

    std::uint64_t unresolved_total = 0;
    std::uint64_t blocks_written = 0;
    std::uint64_t chunks_loaded = 0;
    for (std::size_t i = 0; i < cell_count; ++i) {
        if (rcs[i] != 0) {
            const int cx = cx0 + static_cast<int>(i % static_cast<std::size_t>(s->nx));
            const int cz = cz0 + static_cast<int>(i / static_cast<std::size_t>(s->nx));
            if (out != nullptr) {
                const mc_anvil_stats& st = stats[i];
                std::snprintf(out->error, sizeof(out->error),
                              "%s (chunk %d,%d)",
                              st.error[0] != '\0' ? st.error : "chunk read failed",
                              cx, cz);
            }
            store_clear(s);
            return rcs[i];
        }
        unresolved_total += unresolved[i];
        blocks_written   += written[i];
        if (stats[i].chunks_read > 0) {
            ++chunks_loaded;
        }
    }

    // P13-2：诚实统计 —— 按网格**实际分配结果**数一遍（而不是按装载范围矩形）。
    // chunks_loaded 只说明"文件里存在这个区块"（全 air 区块也算），容易被读成
    // "有数据的区块"；下面两个计数给出真正有内容的量。
    std::uint64_t chunks_with_data = 0;
    std::uint64_t resident = 0;
    std::uint64_t sections_used = 0;
    for (std::size_t i = 0; i < cells; ++i) {
        const store_chunk* ch = s->grid[i];
        if (ch == nullptr) {
            continue;
        }
        ++resident;
        std::uint64_t non_empty = 0;
        for (int si = 0; si < kSections; ++si) {
            if (ch->sections[si].load(std::memory_order_acquire) != nullptr) {
                ++non_empty;
            }
        }
        sections_used += non_empty;
        if (non_empty != 0) {
            ++chunks_with_data;
        }
    }

    const auto expires = std::chrono::steady_clock::now() + kMissingTtl;
    for (std::size_t i = 0; i < cell_count; ++i) {
        // 生成区块不走 negative cache（它们不是"region 里没有"的缺失，而是可生成）。
        if (s->grid[i] == nullptr && !s->flat_preset.structures_disabled &&
            !worldgen_active(s)) {
            const int cx = cx0 + static_cast<int>(i % static_cast<std::size_t>(s->nx));
            const int cz = cz0 + static_cast<int>(i / static_cast<std::size_t>(s->nx));
            s->missing_chunks[chunk_hash(cx, cz) % kMissingBuckets] = {cx, cz, expires};
        }
    }

    // 装载完成：按网格实际分配结果重置计数（装载期是静止期，无并发写）。
    s->chunks_loaded.store(resident, std::memory_order_relaxed);
    s->sections_allocated.store(sections_used, std::memory_order_relaxed);
    s->saved_unresolved.store(unresolved_total, std::memory_order_relaxed);

    try {
        std::vector<std::pair<int, int>> finished;
        for (std::size_t i = 0; i < cells; ++i) {
            const auto* chunk = s->grid[i];
            if (chunk != nullptr && chunk->flat_completion.load(std::memory_order_relaxed) !=
                                        mc::flat::Completion::none) {
                finished.emplace_back(cx0 + static_cast<int>(i % static_cast<std::size_t>(s->nx)),
                                      cz0 + static_cast<int>(i / static_cast<std::size_t>(s->nx)));
            }
        }
        if (!finished.empty()) mc::worldsave::mark_dirty_chunks(finished);
    } catch (const std::bad_alloc&) {
        store_clear(s);
        set_error(out, "out of memory tracking flat chunk completion");
        return 1;
    }

    if (out != nullptr) {
        out->chunks_loaded      = chunks_loaded;
        out->sections_allocated = sections_used;
        out->bytes_allocated    =
            sections_used * static_cast<std::uint64_t>(kSectionBytes);
        out->blocks_written     = blocks_written;
        out->palette_unresolved = unresolved_total;
        out->chunks_with_data   = chunks_with_data;
        out->sections_used      = sections_used;
    }
    return 0;
}

// ------------------------------------------------------------------ get
namespace {

MC_HOT bool in_preload_grid(const mc_chunk_store* s, int cx, int cz) noexcept {
    // Unsigned subtraction also accepts arbitrary int inputs without overflow.
    return static_cast<unsigned>(cx) - static_cast<unsigned>(s->min_cx) <
               static_cast<unsigned>(s->nx) &&
           static_cast<unsigned>(cz) - static_cast<unsigned>(s->min_cz) <
               static_cast<unsigned>(s->nz);
}

MC_HOT store_chunk* lookup_chunk(const mc_chunk_store* s, int cx, int cz) noexcept {
    if (in_preload_grid(s, cx, cz)) {
        auto* ch = s->grid[static_cast<std::size_t>((cz - s->min_cz) * s->nx +
                                                  (cx - s->min_cx))];
        if (ch != nullptr) return ch;
    }
    const auto& bucket = s->lazy_chunks[chunk_hash(cx, cz) % kLazyBuckets];
    for (auto* node = bucket.load(std::memory_order_acquire); node != nullptr; node = node->next) {
        if (node->cx == cx && node->cz == cz) return node->chunk;
    }
    return nullptr;
}

MC_HOT std::uint32_t store_get_impl(const mc_chunk_store* s, int x, int y, int z) {
    if (s == nullptr) {
        return 0;
    }
    // y 域检查：[-64,319]，一次无符号比较。
    if (!store_y_valid(s, y)) {
        return 0;
    }

    const int cx = x >> kChunkShift; // 算术右移 = floor 除法（含负坐标）
    const int cz = z >> kChunkShift;
    const store_chunk* ch = lookup_chunk(s, cx, cz);
    if (ch == nullptr) {
        return 0; // 越界 / 未装载 -> air
    }

    const int yr = y + 64;                 // 世界底部偏移 [0,384)
    // 段指针槽必须 acquire 读（见 store_chunk 的“指针槽读写协议”）：发布端是
    // release/CAS，普通 load 在 ARM64 上可能“指针可见、段内容不可见” -> 读到 air。
    const std::uint16_t* sec =
        ch->sections[yr >> kChunkShift].load(std::memory_order_acquire);
    if (sec == nullptr) {
        return 0; // 空段
    }
    const std::size_t idx =
        ((static_cast<std::size_t>(yr & 15) * 16U +
          static_cast<std::size_t>(z & 15)) * 16U) +
        static_cast<std::size_t>(x & 15);
    return std::atomic_ref<const std::uint16_t>(sec[idx]).load(std::memory_order_relaxed);
}
} // namespace

bool mc::roses::active(mc_chunk_store* store) {
    return store && store->roses.active(rose_state());
}

std::uint32_t mc::roses::sections(const mc_chunk_store* store, int cx, int cz) noexcept {
    const auto* chunk = lookup_chunk(store,cx,cz);
    return chunk ? chunk->rose_sections.load(std::memory_order_acquire) : 0u;
}

bool mc::roses::present(const mc_chunk_store* store, int x, int y, int z) noexcept {
    return store_get_impl(store,x,y,z) == rose_state();
}

extern "C" std::uint32_t mc_store_get(const mc_chunk_store* s, int x, int y, int z) {
    return store_get_impl(s, x, y, z);
}

// Callers serialize block writers. Validate both complete cuboids before any masked skip
// or early mismatch. mc_store_get otherwise maps an unloaded cell to indistinguishable air.
namespace {
MC_HOT bool store_air(std::uint32_t state) noexcept {
    if (state == 0) return true;
    const auto default_state = [](const char* name) -> std::uint32_t {
        const auto block = mc_reg_find_block(name);
        return block < 0 ? UINT32_MAX : mc_reg_block_default_state(static_cast<std::uint32_t>(block));
    };
    static const auto cave_air = default_state("cave_air");
    static const auto void_air = default_state("void_air");
    return state == cave_air || state == void_air;
}
}

extern "C" std::uint64_t mc_store_resident_count(const mc_chunk_store* s) {
    return s ? s->chunks_loaded.load(std::memory_order_relaxed) : 0;
}

extern "C" int mc_store_surface_y(const mc_chunk_store* s, int x, int z) {
    if (!s) return kMinY;
    const bool tall = s->dimension == 0 && !s->classic_754;
    const int floor_y = tall ? kMinY : 0;
    const int ceiling_y = tall ? kMaxY : 255;
    const auto* chunk = lookup_chunk(s, x >> 4, z >> 4);
    if (!chunk) return floor_y;
    const auto column = ((z & 15) << 4) | (x & 15);
    for (int section = (ceiling_y - kMinY) >> 4; section >= (floor_y - kMinY) >> 4; --section) {
        const auto* data = chunk->sections[section].load(std::memory_order_acquire);
        if (!data) continue;
        for (int ly = 15; ly >= 0; --ly) {
            const auto state = std::atomic_ref<const std::uint16_t>(data[(ly << 8) + column])
                                   .load(std::memory_order_relaxed);
            if (!store_air(state)) return kMinY + (section << 4) + ly;
        }
    }
    return floor_y;
}

extern "C" int mc_store_compare_blocks(const mc_chunk_store* s, int sx, int sy, int sz,
                                       int dx, int dy, int dz, int nx, int ny, int nz, int masked) {
    if (!s) return -3;
    if (nx < 1 || ny < 1 || nz < 1 || nx > 32768 || ny > 32768 || nz > 32768 ||
        static_cast<std::int64_t>(nx) * ny * nz > 32768 || (masked != 0 && masked != 1)) {
        return -2;
    }
    const int dim = mc_store_dimension(s);
    if (dim < 0) return -3;
    const bool tall = dim == 0 && !s->classic_754;
    const auto bounded = [&](int x, int y, int z) {
        return x >= -30000000 && x <= 30000000 - nx && z >= -30000000 && z <= 30000000 - nz &&
               y >= (tall ? -64 : 0) && y <= (tall ? 320 : 256) - ny;
    };
    if (!bounded(sx, sy, sz) || !bounded(dx, dy, dz)) return -2;
    const auto loaded = [&](int x, int z) {
        for (int cz = z >> 4; cz <= (z + nz - 1) >> 4; ++cz) {
            for (int cx = x >> 4; cx <= (x + nx - 1) >> 4; ++cx) {
                if (!lookup_chunk(s, cx, cz)) return false;
            }
        }
        return true;
    };
    if (!loaded(sx, sz) || !loaded(dx, dz)) return -3;
    const bool identical = sx == dx && sy == dy && sz == dz;
    if (!masked && identical) return nx * ny * nz;
    int count = 0;
    std::uint32_t last_state = UINT32_MAX;
    auto kind = mc::containers::Kind::none;
    auto budget = mc::containers::CommandCompareBudget{};
    for (int y = 0; y < ny; ++y) {
        for (int z = 0; z < nz; ++z) {
            for (int x = 0; x < nx; ++x) {
                const auto state = store_get_impl(s, sx + x, sy + y, sz + z);
                if (masked && store_air(state)) continue;
                ++count;
                if (identical) continue;
                if (state != store_get_impl(s, dx + x, dy + y, dz + z)) return -1;
                if (state == 0) continue;
                if (state != last_state) {
                    last_state = state;
                    kind = mc::containers::kind_of_state(state);
                }
                if (kind != mc::containers::Kind::none) {
                    const int equal = mc::containers::compare_command_data(s, kind,
                            {sx + x, sy + y, sz + z}, {dx + x, dy + y, dz + z}, budget);
                    if (equal < 0) return -4;
                    if (equal == 0) return -1;
                }
            }
        }
    }
    return count;
}

// ------------------------------------------------- section ptr（P9b-2）
// 只读取段首地址，供 store 视图镜像按段 memcpy 摊平（镜像与段内布局同为
// local=(ly*16+lz)*16+lx，故逐字节等价于逐格 mc_store_get）。
// 未装载区块 / 区块索引越界 / section 越界 / 该段未分配（全 air）-> nullptr，
// 调用方保持目标区清零即为 air 语义。不修改 store，也不动 last_chunk 缓存。
namespace {

const std::uint16_t* store_section_impl(const mc_chunk_store* s, int cx, int cz,
                                        int section) noexcept {
    if (s == nullptr || s->grid == nullptr) {
        return nullptr;
    }
    if (static_cast<unsigned>(section) >= static_cast<unsigned>(kSections)) {
        return nullptr; // 段索引 [0,24)
    }
    const store_chunk* ch = lookup_chunk(s, cx, cz);
    if (ch == nullptr) {
        return nullptr;
    }
    // acquire 读指针槽：发布端 release 保证“看到指针 = 看到段内容”。
    return ch->sections[section].load(std::memory_order_acquire); // nullptr = 全 air（未分配）
}

} // namespace

extern "C" const std::uint16_t* mc_store_section_ptr(const mc_chunk_store* s, int cx,
                                                     int cz, int section) {
    return store_section_impl(s, cx, cz, section);
}

// ------------------------------------------------------- set / commit（P8b-2）
// 写一个方块（契约 docs/contracts/store-event-v1.md §2）：
//   mc_store_set 只把 (x,y,z,state) 追加进覆盖层（1024 × 16 B），不直接改段；
//   覆盖层满 -> 返回 0（背压）。坐标越界（y ∉ [-64,319]，或 x/z 落在装载范围外）
//   或区块未装载 -> 返回 0（与 P8b-1 一致：不写、不分配）。
//   mc_store_commit 再逐条把记录落到段内 u16（P8b-1 的写语义）：已装载区块内尚未
//   分配的段按需分配（8 KB，属该区块内部填充，非区块分配）；写入值本就是 0 时
//   语义等价于空气 -> 不分配段。
namespace {

// 与 store_get_impl 共享区块索引；未装载 / 越界返回 nullptr。
store_chunk* store_find_chunk(mc_chunk_store* s, int cx, int cz) noexcept {
    return lookup_chunk(s, cx, cz);
}

// 按需分配一个段：CAS 竞争安装，输者释放自己的副本并复用赢家的段。
// 这修掉旧实现的“多线程同时看到 nullptr -> 各 new 一块 -> 后写者覆盖指针 ->
// 前者写入落到泄漏缓冲区（静默丢失）”竞争；同时保证 sections_allocated 只 +1。
// 慢路径（每段一生只走一次），用 atomic 成员的 CAS 提供 acq_rel 发布/竞争；
// **读取端必须用 sections[si].load(acquire) 与本发布配对**（审计 #7）。
//
// 首格 idx 在**发布之前**写入（fresh[idx] = v）：读者一旦看到已发布的段指针，
// 首格内容必然已就绪 —— “写后可立即读”的跨线程可见性由此成立（否则 CAS 发布
// 时该段还是全 air，并发读者会短暂读到 air）。wrote_early = true 表示本线程赢得了
// 分配并且值已写好（调用方无需再写一次）。
std::uint16_t* store_section_alloc(mc_chunk_store* s, store_chunk* ch, int si,
                                   std::size_t idx, std::uint16_t v,
                                   bool* wrote_early) noexcept {
    *wrote_early = false;
    std::uint16_t* fresh = new (std::nothrow) std::uint16_t[kBlocksPerSec]();
    if (fresh == nullptr) {
        return nullptr;
    }
    fresh[idx] = v; // 发布前写入：此时段地址尚未对任何读者可见
    std::atomic<std::uint16_t*>& slot = ch->sections[si];
    std::uint16_t* expected = nullptr;
    if (slot.compare_exchange_strong(expected, fresh, std::memory_order_acq_rel,
                                     std::memory_order_acquire)) {
        s->sections_allocated.fetch_add(1, std::memory_order_relaxed);
        *wrote_early = true;
        return fresh;
    }
    delete[] fresh;  // 竞争失败：释放自己的副本（不泄漏），复用对方已发布的段
    return expected; // 失败时 expected 已被写成槽内实际值
}

std::shared_ptr<const mc::chunkdata::Gateways> update_gateways(
        const mc::chunkdata::Snapshot&, mc::gateways::Pos, mc::chunkdata::Bytes, std::uint64_t);

void note_gateway_change(mc_chunk_store* store, store_chunk* chunk, int x, int y, int z,
                         std::uint32_t after) {
    std::unique_lock guard(store->metadata.mutex);
    auto& extra = chunk->extras;
    if (extra.invalid_gateways || mc_store_get(store, x, y, z) != after) return;
    mc::chunkdata::Bytes bytes;
    if (after == mc::gateways::state() &&
        !mc::gateways::initial(mc_store_dimension(store), {x, y, z}, bytes)) return;
    extra.gateways = update_gateways(extra, {x, y, z}, std::move(bytes), mc::chunkdata::next_tile_instance());
    extra.replace_gateways = true;
}

inline bool portal_block(std::uint32_t state) noexcept {
    static const auto gate=static_cast<unsigned>(mc_reg_find_block("nether_portal"));
    return state && mc_reg_block_of_state_exact(state)==gate;
}

inline bool portal_support(std::uint32_t before) noexcept {
    if (!before) return false;
    static const auto obsidian=mc_reg_block_default_state(static_cast<unsigned>(mc_reg_find_block("obsidian")));
    return before==obsidian || portal_block(before);
}

// Most edits have no associated side tables. Check two bits before doing
// registry lookups or touching chunk-specific metadata. Include the complete
// loaded state range for multi-state portals and signs.
bool special_cells(std::uint32_t before, std::uint32_t after) noexcept {
    static const auto special=[] {
        std::array<std::uint64_t,1024> bits{};
        auto mark=[&](std::uint32_t s) {
            if (s && s<=UINT16_MAX) bits[s>>6] |= std::uint64_t{1}<<(s&63);
        };
        mark(rose_state());
        mark(mc::beacons::state());
        mark(mc::gateways::state());
        mark(mc::spawners::state());
        mark(mc::dragon_egg::state());
        const auto count=std::min<std::size_t>(65536,mc_reg_state_table_len());
        for (std::uint32_t s=1;s<count;++s)
            if (portal_support(s) || mc::signs::ordinary(s)) mark(s);
        return bits;
    }();
    return (before | after)>UINT16_MAX ||
           ((special[before>>6]>>(before&63) | special[after>>6]>>(after&63)) & 1) != 0;
}

bool publish_sign(mc::chunkdata::Snapshot& extra, mc::chunkdata::Sign sign) {
    if (extra.invalid_signs) return false;
    auto next = std::make_shared<mc::chunkdata::Signs>();
    if (extra.signs) *next = *extra.signs;
    auto iter = mc::signs::locate(*next, {sign.x, sign.y, sign.z});
    if (iter == next->end()) {
        if (next->size() >= mc::signs::kMaxRows) return false;
        next->push_back(std::move(sign));
    } else *iter = std::move(sign);
    std::size_t size = 32;
    for (const auto& row : *next) {
        if (row.data) size += row.data->size();
        if (size > mc::signs::kLimit) return false;
    }
    extra.signs = std::move(next);
    return true;
}

void note_sign_change(mc_chunk_store* store, store_chunk* chunk, int x, int y, int z,
                      std::uint32_t before, std::uint32_t after) {
    // Rotation and waterlogging retain the row. A replacement creates a
    // fresh immutable identity, even if the text was already empty.
    if (mc_reg_block_of_state_exact(before) == mc_reg_block_of_state_exact(after)) return;
    mc::chunkdata::Sign sign{x, y, z, {}, {}, false, true};
    if (mc::signs::ordinary(after) && !mc::signs::initial({x, y, z}, sign)) return;
    std::unique_lock guard(store->metadata.mutex);
    auto& extra = chunk->extras;
    if (mc_store_get(store, x, y, z) == after && publish_sign(extra, std::move(sign)))
        extra.replace_signs = true;
}

void note_beacon_change(mc_chunk_store* store, store_chunk* chunk, mc::beacons::Pos p,
                        std::uint32_t after) {
    using namespace mc::beacons;
    Beacon row;
    row.x=p.x; row.y=p.y; row.z=p.z; row.changed=true;
    if (after == state() && !initial(p,row)) return;
    std::unique_lock guard(store->metadata.mutex);
    auto& extra = chunk->extras;
    if (extra.invalid_beacons || store_get_impl(store,p.x,p.y,p.z)!=after) return;
    auto rows = std::make_shared<Beacons>();
    if (extra.beacons) *rows=*extra.beacons;
    auto it = locate(*rows,p);
    if (it == rows->end()) {
        if (rows->size() >= kMaxRows) return;
        rows->push_back(std::move(row));
    } else {
        if (!row.data && it->data && it->levels > 0 && store->broken_beacons.size() < kMaxRows) {
            auto& removed=store->broken_beacons.emplace_back();
            removed.x=p.x; removed.y=p.y; removed.z=p.z; removed.levels=it->levels;
        }
        *it=std::move(row);
    }
    extra.beacons=std::move(rows);
    extra.replace_beacons=true;
}

void note_special_cell_change(mc_chunk_store* store, store_chunk* chunk, int x, int y, int z,
                     std::uint32_t before, std::uint32_t after) {
    if (!special_cells(before,after) && !chunk->egg_sections.load(std::memory_order_relaxed)) return;
    const auto flower = rose_state();
    if (before == flower || after == flower) {
        const int offset = ((y & 15)*16 + (z & 15))*16 + (x & 15);
        store->roses.update(*chunk,(y+64)>>4,offset,flower);
    }
    if (portal_block(after))
        chunk->portal_sections.fetch_or(1u << ((y + 64) >> kChunkShift), std::memory_order_release);
    if (portal_support(before)) mc::nether_portal::changed(store,{x,y,z});
    if (before != after && (before == mc::beacons::state() || after == mc::beacons::state()))
        note_beacon_change(store,chunk,{x,y,z},after);
    if (before == mc::gateways::state() || after == mc::gateways::state())
        note_gateway_change(store, chunk, x, y, z, after);
    if (mc::signs::ordinary(before) || mc::signs::ordinary(after))
        note_sign_change(store, chunk, x, y, z, before, after);
    if (before != after && (before == mc::spawners::state() || after == mc::spawners::state()))
        note_spawner_change(*store,*chunk,{x,y,z},after);
    static const auto egg = mc::dragon_egg::state();
    const auto here = 1u << ((y + 64) >> kChunkShift);
    const auto above = 1u << ((y + 65) >> kChunkShift);
    if (after == egg) {
        store->has_dragon_eggs.store(true, std::memory_order_relaxed);
        chunk->egg_sections.fetch_or(here, std::memory_order_relaxed);
    } else if (before != egg && !(chunk->egg_sections.load(std::memory_order_relaxed) & above)) return;
    mc::dragon_egg::changed(store, x, y, z, before, after);
}

// Compare and replace one state. Section allocation publishes the first value atomically.
int store_apply_block_ex(mc_chunk_store* s, int x, int y, int z, std::uint32_t state,
                         std::uint32_t expected) {
    if (s == nullptr || s->grid == nullptr) {
        return 0;
    }
    // 段元素是 u16：超出可表示范围的状态无法写入（不截断，避免静默错值）。
    if (state > 0xFFFFU) {
        return 0;
    }
    // y 域检查：[-64,319]，一次无符号比较。
    if (!store_y_valid(s, y)) {
        return 0;
    }

    // x,z 的区块索引范围检查（与 get 一致，同时覆盖 ±2^20 世界域）。
    const int cx = x >> kChunkShift; // 算术右移 = floor 除法（含负坐标）
    const int cz = z >> kChunkShift;
    store_chunk* ch = lookup_chunk(s, cx, cz);
    if (ch == nullptr) {
        return 0; // 越界 / 未装载区块
    }

    const int yr = y + 64;                 // 与 get 相同：世界底部偏移 [0,384)
    const int si = yr >> kChunkShift;
    const std::size_t idx =
        ((static_cast<std::size_t>(yr & 15) * 16U +
          static_cast<std::size_t>(z & 15)) * 16U) +
        static_cast<std::size_t>(x & 15);

    // acquire 读指针槽：并发连接线程可能刚按需分配并 release 发布本段；
    // 读到非空指针后其内容（清零 + 首格）必然可见，下面的前值读取才成立。
    std::uint16_t* sec = ch->sections[si].load(std::memory_order_acquire);
    const std::uint16_t v = static_cast<std::uint16_t>(state);
    if (sec == nullptr) {
        if (expected != 0) return 0;
        if (v == 0) return 1;
        bool wrote_early = false;
        sec = store_section_alloc(s, ch, si, idx, v, &wrote_early);
        if (sec == nullptr) return 0;
        if (wrote_early) {
            ch->light_revision.fetch_add(1, std::memory_order_release);
            note_special_cell_change(s, ch, x, y, z, expected, state);
            return 1;
        }
    }
    auto previous = static_cast<std::uint16_t>(expected);
    if (!std::atomic_ref<std::uint16_t>(sec[idx]).compare_exchange_strong(
            previous, v, std::memory_order_relaxed)) return 0;
    if (expected != state) {
        ch->light_revision.fetch_add(1, std::memory_order_release);
        note_special_cell_change(s, ch, x, y, z, expected, state);
    }
    return 1;
}

// ============================================================================
//  模组方块侧车应用（lookup_chunk / store_section_alloc 之后）
// ============================================================================

std::uint64_t modblocks_key(int cx, int cz) noexcept {
    return (static_cast<std::uint64_t>(static_cast<std::uint32_t>(cx)) << 32) |
           static_cast<std::uint64_t>(static_cast<std::uint32_t>(cz));
}

void modblocks_ensure_loaded(mc_chunk_store* s) {
    if (s == nullptr || s->source_dir.empty()) {
        return;
    }
    std::lock_guard<std::mutex> lock(s->modblocks_mu);
    if (s->modblocks_loaded) {
        return;
    }
    s->modblocks_loaded = true;
    const std::string path = mc::modblocks::sidecar_path_for_region_dir(s->source_dir);
    std::vector<mc::modblocks::Entry> entries;
    std::string err;
    if (!mc::modblocks::load(path, entries, err)) {
        std::fprintf(stderr, "[modblocks] 侧车读取失败（模组方块不会还原）: %s\n", err.c_str());
        return;
    }
    if (!err.empty()) {
        std::fprintf(stderr, "[modblocks] 侧车加载警告: %s\n", err.c_str());
    }
    for (auto& e : entries) {
        s->modblocks[modblocks_key(e.cx, e.cz)].push_back(std::move(e));
    }
}

// 把一个侧车条目写进区块；返回 true = 已处理（写入或域外丢弃），false = 方块尚未注册（保留等待）。
bool modblocks_write_entry(mc_chunk_store* s, store_chunk*& ch, const mc::modblocks::Entry& e) {
    const int32_t bi = mc_reg_runtime_find_block(e.name.c_str());
    if (bi < 0) {
        return false;
    }
    const std::uint32_t state = mc_reg_runtime_default_state(static_cast<std::uint32_t>(bi));
    if (state == 0u || state > 0xFFFFu) {
        return false;
    }
    if (e.x < -1048576 || e.x >= 1048576 || e.z < -1048576 || e.z >= 1048576 ||
        !store_y_valid(s, e.y)) {
        return true; // 域外条目：丢弃（不保留）
    }
    const int sy = (e.y + 64) >> kChunkShift;
    if (sy < 0 || sy >= kSections) {
        return true;
    }
    if (ch == nullptr) {
        ch = new (std::nothrow) store_chunk();
        if (ch == nullptr) {
            return false;
        }
    }
    const int yr = e.y + 64;
    const std::size_t idx =
        ((static_cast<std::size_t>(yr & 15) * 16U +
          static_cast<std::size_t>(e.z & 15)) * 16U) +
        static_cast<std::size_t>(e.x & 15);
    bool wrote_early = false;
    std::uint16_t* sec = store_section_alloc(s, ch, sy, idx,
                                             static_cast<std::uint16_t>(state), &wrote_early);
    if (sec == nullptr) {
        return false;
    }
    if (!wrote_early) {
        std::atomic_ref<std::uint16_t>(sec[idx]).store(static_cast<std::uint16_t>(state),
                                                       std::memory_order_relaxed);
    }
    ch->light_revision.fetch_add(1, std::memory_order_release);
    return true;
}

// 对一块已解码/已装载区块应用侧车条目；全部未注册时原样保留。
void modblocks_apply_chunk(mc_chunk_store* s, int cx, int cz, store_chunk*& ch) {
    if (!s || !s->has_modblock_entries) return;
    std::lock_guard<std::mutex> lock(s->modblocks_mu);
    auto it = s->modblocks.find(modblocks_key(cx, cz));
    if (it == s->modblocks.end()) {
        return;
    }
    std::vector<mc::modblocks::Entry> pending;
    for (const auto& e : it->second) {
        if (!modblocks_write_entry(s, ch, e)) {
            pending.push_back(e);
        }
    }
    if (pending.size() == it->second.size()) {
        return; // 全部未注册：保留等待
    }
    if (pending.empty()) {
        s->modblocks.erase(it);
    } else {
        it->second = std::move(pending);
    }
}

// 运行时方块注册后：把已装载区块中等待该名字的条目落地；未装载区块保留。
void modblocks_apply_registered(mc_chunk_store* s, const char* name) {
    if (s == nullptr || name == nullptr || name[0] == '\0') {
        return;
    }
    modblocks_ensure_loaded(s);
    std::lock_guard<std::mutex> lock(s->modblocks_mu);
    for (auto it = s->modblocks.begin(); it != s->modblocks.end();) {
        const std::uint64_t key = it->first;
        const int cx = static_cast<int>(static_cast<std::int32_t>(key >> 32));
        const int cz = static_cast<int>(static_cast<std::int32_t>(key & 0xFFFFFFFFULL));
        bool any_match = false;
        for (const auto& e : it->second) {
            if (e.name == name) {
                any_match = true;
                break;
            }
        }
        if (!any_match) {
            ++it;
            continue;
        }
        store_chunk* ch = lookup_chunk(s, cx, cz);
        if (ch == nullptr) {
            ++it; // 区块尚未装载：保留条目，加载时应用
            continue;
        }
        std::vector<mc::modblocks::Entry> pending;
        for (const auto& e : it->second) {
            if (e.name == name) {
                (void)modblocks_write_entry(s, ch, e);
            } else {
                pending.push_back(e);
            }
        }
        if (pending.empty()) {
            it = s->modblocks.erase(it);
        } else {
            it->second = std::move(pending);
            ++it;
        }
    }
}

} // namespace

int mc::store_detail::compare_exchange(mc_chunk_store* store, int x, int y, int z,
                                       std::uint32_t expected, std::uint32_t desired) {
    if (expected > 0xFFFFU || !store_apply_block_ex(store, x, y, z, desired, expected)) return 0;
    const int section = (y + 64) >> kChunkShift;
    mc_store_view_refresh_slot(store, x >> kChunkShift, z >> kChunkShift, section);
    return 1;
}

extern "C" int mc_store_set(mc_chunk_store* s, int x, int y, int z,
                            std::uint32_t state) {
    if (s == nullptr || s->grid == nullptr) {
        return 0;
    }
    // 段元素是 u16：超出可表示范围的状态无法写入（不截断，避免静默错值）。
    if (state > 0xFFFFU) {
        return 0;
    }
    // y 域检查：[-64,319]，一次无符号比较。
    if (!store_y_valid(s, y)) {
        return 0;
    }
    // x,z 的区块索引范围检查（与 get 一致）：越界 / 未装载区块 -> 不写。
    const int cx = x >> kChunkShift; // 算术右移 = floor 除法（含负坐标）
    const int cz = z >> kChunkShift;
    if (store_find_chunk(s, cx, cz) == nullptr) {
        return 0;
    }
    // 覆盖层是顺序语义（set 追加 + commit 批量落地）：用只覆盖覆盖层的锁保护；
    // 段写入本身是 CAS/原子写，不受这把锁影响（连接线程写段不会排队在这把锁上）。
    std::lock_guard<std::mutex> guard(s->overlay_mu);
    // 背压：覆盖层满 -> 返回 0（契约 store-event-v1 §2）。
    if (static_cast<std::size_t>(s->overlay_count) >= kOverlayCap) {
        return 0;
    }
    store_overlay_record& rec = s->overlay[s->overlay_count];
    rec.x     = static_cast<std::uint32_t>(x);
    rec.y     = static_cast<std::uint32_t>(y);
    rec.z     = static_cast<std::uint32_t>(z);
    rec.state = state;
    ++s->overlay_count;
    return 1;
}

namespace {
// EV_BLOCK2 reserved bit 63 marks a committed container lifecycle transition.
constexpr std::uint64_t kCommittedContainerTransition = 1ULL << 63;

mc_event committed_block_event(int x, int y, int z, std::uint32_t before,
                               std::uint32_t after, bool container_transition) {
    mc_event event{};
    if (mc_bridge_block_pos_fits_legacy(x, y, z)) {
        event.type = MC_EV_BLOCK2;
        event.a = mc_bridge_pack_block_pos_legacy(x, y, z);
    } else {
        event.type = MC_EV_BLOCK2_WIDE;
        event.a = mc_bridge_pack_block_pos(x, y, z);
    }
    event.b = after;
    event.reserved = static_cast<std::uint64_t>(before) |
        (container_transition ? kCommittedContainerTransition : 0);
    return event;
}

bool has_furnace_timer(mc::containers::Kind kind) {
    using mc::containers::Kind;
    return kind == Kind::furnace || kind == Kind::blast_furnace || kind == Kind::smoker;
}

int apply_store_write(mc_chunk_store* s, int x, int y, int z, std::uint32_t desired,
                      std::uint32_t& old_out, bool& container_transition) {
    if (s == nullptr || desired > 0xFFFFU) return 0;
    const auto after = mc::containers::kind_of_state(desired);
    for (int attempt = 0; attempt < 8; ++attempt) {
        const std::uint32_t old = mc_store_get(s, x, y, z);
        const auto before = mc::containers::kind_of_state(old);
        // A plugin can change the lit property without replacing the furnace.
        // Notify the repository so an idle cached furnace revalidates that bit.
        // Rotation or waterlogging preserves the tile. A different shulker
        // color shares the same storage layout but has a new identity.
        const bool recolored = before == mc::containers::Kind::shulker_box && before == after &&
            old != desired && mc_reg_block_of_state_exact(old) != mc_reg_block_of_state_exact(desired);
        if (before == after && !recolored && (old == desired || !has_furnace_timer(after))) {
            if (mc::store_detail::compare_exchange(s, x, y, z, old, desired)) {
                old_out = old;
                container_transition = false;
                return 1;
            }
            if (mc_store_get(s, x, y, z) == old) return 0;
            continue;
        }
        const auto result = mc::containers::apply_block(s, {x, y, z}, old, desired);
        if (result == mc::containers::Status::ok) {
            old_out = old;
            container_transition = before != after || recolored;
            return 1;
        }
        if (result != mc::containers::Status::stale || mc_store_get(s, x, y, z) == old) return 0;
    }
    return 0;
}
}  // namespace

// ------------------------------------------------------------------ commit
// 逐条应用覆盖层（契约 store-event-v1 §2/§3）：读旧值 -> 写段 -> 发 EV_BLOCK2。
// 返回实际提交（真正写进段内）的条数。覆盖层提交后清空。
static int commit_overlay(mc_chunk_store* s, const store_overlay_record* synchronous) {
    if (s == nullptr) {
        return 0;
    }
    // P15：commit 同时充当命令环的背压释放点。慢路径 storeSet（段未分配 / 环满回退）
    // 会同步调用本函数，此时先 drain 已直写完成的快路径记录 -> 环被及时腾空，稳态写
    // 不会因 16384 条上限退化成每写一次 JNI。先 drain 再应用覆盖层也保持了程序顺序：
    // 环里的快路径记录一定早于本次覆盖层里的回退记录。正常 tick 边界路径下环已被
    // 上游显式 drain 清空，此处是一次 acquire 读的零开销空操作。
    (void) mc_store_cmd_ring_drain(s);
    std::lock_guard<std::mutex> guard(s->overlay_mu);
    int applied = 0;
    int synchronous_applied = 0;
    const int queued = s->overlay_count;
    // 事件批量推送（每 256 条一次）：多生产者安全的事件环 push 不再逐条抢水位。
    mc_event ev_batch[256];
    std::size_t bn = 0;
    for (int i = 0; i < queued + (synchronous != nullptr); ++i) {
        const store_overlay_record rec = i == queued ? *synchronous : s->overlay[i];
        const int x = static_cast<int>(rec.x);
        const int y = static_cast<int>(rec.y);
        const int z = static_cast<int>(rec.z);
        // 前值：用原子 exchange 在写的同时取精确旧值（事件 reserved）。同批重复写
        // 同一坐标时，前一条已落段，本条取到的即前一条的新值（与顺序写语义一致）。
        std::uint32_t old_state = 0;
        bool container_transition = false;
        if (!apply_store_write(s, x, y, z, rec.state, old_state, container_transition)) {
            continue; // 未实际应用（越界 / 分配失败）-> 不计入、不发事件
        }
        ++applied;
        if (i == queued) synchronous_applied = 1;
        if (s->bridge == nullptr) {
            continue; // 未绑定 bridge -> 只提交，不发事件
        }
        // P0 坐标修复（append-only，两种编码都**不截断**真实坐标）：
        //   · 坐标落在 legacy 6 位窗口（x,z∈[0,63]）→ 仍发 type=3 + 冻结的旧公式
        //     （x|z<<6|(y+64)<<12），既有消费者/门禁（p8b2 依赖 raw a=65/20805/524287）逐位不变；
        //   · 坐标超出窗口（负数或 ≥64）→ 发 type=5 宽坐标（x:26|z:26<<26|(y+64):9<<52）。
        ev_batch[bn++] = committed_block_event(x, y, z, old_state, rec.state, container_transition);
        if (bn == sizeof(ev_batch) / sizeof(ev_batch[0])) {
            mcchajian::bridge::detail::push_events(s->bridge, ev_batch, bn);
            bn = 0;
        }
    }
    s->overlay_count = 0;
    if (s->bridge != nullptr && bn != 0) {
        mcchajian::bridge::detail::push_events(s->bridge, ev_batch, bn);
    }
    return synchronous ? synchronous_applied : applied;
}

extern "C" int mc_store_commit(mc_chunk_store* s) {
    return commit_overlay(s, nullptr);
}

void mc::store_detail::announce_block(mc_chunk_store* store, int x, int y, int z,
                                       std::uint32_t before, std::uint32_t after) {
    if (!store || !store->bridge) return;
    auto event = committed_block_event(x, y, z, before, after,
        mc::containers::kind_of_state(before) != mc::containers::kind_of_state(after));
    mcchajian::bridge::detail::push_events(store->bridge, &event, 1);
}

int mc::store_detail::write_now(mc_chunk_store* s, int x, int y, int z, std::uint32_t state) {
    if (s == nullptr || state > 0xFFFFU || !store_y_valid(s, y) ||
        store_find_chunk(s, x >> kChunkShift, z >> kChunkShift) == nullptr) {
        return 0;
    }
    const store_overlay_record record{static_cast<std::uint32_t>(x), static_cast<std::uint32_t>(y),
                                      static_cast<std::uint32_t>(z), state};
    return commit_overlay(s, &record);
}

// A-7：静默写（不改覆盖层、不发事件），仅用于取消回滚。
extern "C" int mc_store_apply_silent(mc_chunk_store* s, int x, int y, int z, std::uint32_t state) {
    if (s == nullptr || state > 0xFFFFu) {
        return 0;
    }
    const auto old = mc_store_get(s, x, y, z);
    if (store_apply_block_ex(s, x, y, z, state, old) == 0) {
        return 0;
    }
    const int section = (y + 64) >> 4;
    if (section >= 0 && section < 24) {
        mc_store_view_refresh_slot(s, x >> 4, z >> 4, section);
    }
    return 1;
}

// ------------------------------------------- P14-1：确定性密实填充（密集世界）
// 把 grid 中**已装载区块**的 24 段 × 4096 格全部写成非 air state：
//   state = 1 + ((xu*31 + yu*17 + zu*7 + pattern_seed) % (mc_reg_state_count()-1))
// 图案只由世界坐标与 pattern_seed 决定，与遍历顺序无关 -> 可复现；+1 保证不落到 0(air)。
//
// 约定：
//   - 只处理真实存在的 chunk（未装载区块保持空气，不计入返回/统计）；
//   - 段一律按需分配（24 段全部分配 —— 这才是"密实"），sections_allocated 同步累加；
//   - 返回实际写入格数（16 区块 = 16×24×4096 = 1,572,864）；无效入参 / 无可填充区块 -> 0。
//   - 负坐标处理：y ∈ [-64,319] 先 +1024 再转 u32（规格建议的写法）；
//     x,z 世界域 ±2^20，负 int -> u32 是 C++ 明确定义的取模转换，再按 u32 运算回绕，
//     全程无有符号溢出 / 无 UB。
extern "C" std::uint64_t mc_store_fill_dense(mc_chunk_store* s,
                                             std::uint32_t pattern_seed) {
    if (s == nullptr || s->grid == nullptr || s->nx <= 0 || s->nz <= 0) {
        return 0;
    }
    const std::uint32_t state_count = mc_reg_state_count();
    if (state_count <= 1u) {
        return 0; // 注册表只有 air：无非 air 状态可写
    }
    const std::uint32_t span = state_count - 1u; // 目标 state ∈ [1, state_count)

    std::uint64_t written  = 0;
    std::uint64_t sections = 0;
    for (int cz = s->min_cz; cz < s->min_cz + s->nz; ++cz) {
        for (int cx = s->min_cx; cx < s->min_cx + s->nx; ++cx) {
            const int li = (cz - s->min_cz) * s->nx + (cx - s->min_cx);
            store_chunk* ch = s->grid[static_cast<std::size_t>(li)];
            if (ch == nullptr) {
                continue; // 文件不存在的区块：不凭空创建，保持空气
            }
            const int base_x = cx * 16;
            const int base_z = cz * 16;
            for (int sy = 0; sy < kSections; ++sy) {
                // 填充是启动期/静止期工具，但段指针仍按统一协议读写（acquire 读 /
                // release 发布），避免任何并发读者看到半初始化段。
                std::uint16_t* sec = ch->sections[sy].load(std::memory_order_acquire);
                if (sec == nullptr) {
                    std::uint16_t* fresh = new (std::nothrow) std::uint16_t[kBlocksPerSec]();
                    if (fresh == nullptr) {
                        continue; // 分配失败：跳过该段（返回值如实反映已写部分）
                    }
                    ch->sections[sy].store(fresh, std::memory_order_release);
                    sec = fresh;
                    ++sections;
                }
                const int base_y = sy * 16 - 64; // 段 sy 覆盖存档 y = -64+sy*16 .. +15
                for (int ly = 0; ly < 16; ++ly) {
                    const int y = base_y + ly;
                    const std::uint32_t yu =
                        static_cast<std::uint32_t>(y + 1024); // 先偏移再转，避免负值歧义
                    for (int lz = 0; lz < 16; ++lz) {
                        const int z = base_z + lz;
                        const std::uint32_t zu = static_cast<std::uint32_t>(z);
                        const std::size_t row =
                            (static_cast<std::size_t>(ly) * 16U +
                             static_cast<std::size_t>(lz)) * 16U;
                        for (int lx = 0; lx < 16; ++lx) {
                            const int x = base_x + lx;
                            const std::uint32_t xu = static_cast<std::uint32_t>(x);
                            std::uint32_t v =
                                xu * 31u + yu * 17u + zu * 7u + pattern_seed;
                            v = 1u + (v % span); // [1, state_count-1]，永不为 air
                            sec[row + static_cast<std::size_t>(lx)] =
                                static_cast<std::uint16_t>(v);
                            ++written;
                        }
                    }
                }
            }
            ch->light_revision.fetch_add(1, std::memory_order_release);
        }
    }
    s->sections_allocated.fetch_add(sections, std::memory_order_relaxed); // 与 grid 实际分配保持一致（诚实统计）
    return written;
}

// 填充 / 写入后的当前统计（重数已装载区块，O(区块数×24)）。与装载期 mc_store_stats 的
// chunks_with_data / sections_used 同口径，供 [storefill] 行报告"填满后有多少数据"。
extern "C" void mc_store_current_stats(mc_chunk_store* s,
                                       std::uint64_t* chunks_with_data,
                                       std::uint64_t* sections_used) {
    std::uint64_t n_chunks   = 0;
    std::uint64_t n_sections = 0;
    const auto count_chunk = [&](const store_chunk* chunk) {
        if (chunk == nullptr) return;
        std::uint64_t non_empty = 0;
        for (const auto& section : chunk->sections) {
            if (section.load(std::memory_order_acquire) != nullptr) {
                ++non_empty;
            }
        }
        n_sections += non_empty;
        if (non_empty != 0) ++n_chunks;
    };
    if (s != nullptr && s->grid != nullptr) {
        const auto cells = static_cast<std::size_t>(s->nx) * static_cast<std::size_t>(s->nz);
        for (std::size_t i = 0; i < cells; ++i) {
            count_chunk(s->grid[i]);
        }
        for (const auto& bucket : s->lazy_chunks) {
            for (auto* node = bucket.load(std::memory_order_acquire); node; node = node->next) {
                count_chunk(node->chunk);
            }
        }
    }
    if (chunks_with_data != nullptr) {
        *chunks_with_data = n_chunks;
    }
    if (sections_used != nullptr) {
        *sections_used = n_sections;
    }
}

// 绑定 bridge（契约 store-event-v1 §3）：绑定后 commit 逐条发 EV_BLOCK2。
extern "C" void mc_store_bind_bridge(mc_chunk_store* s, struct mc_bridge* b) {
    if (s == nullptr) {
        return;
    }
    s->bridge = b;
}

// ============================================================================
//  P15：Java→C++ 写通知环（SPSC；单生产者 Java tick 线程 / 单消费者 C++ 宿主）
//
//  Java 直写 store 段内 u16 后，把"发生了什么"写进本环；宿主在 tick 边界 drain，
//  逐条生成 EV_BLOCK2（b=环里的新值、reserved=环里的前值）并标脏（刷新 v2 指针槽）。
//  布局（Java 侧 BridgeLayout 同值，8 × u64 头 + 16384 × 32 B 记录 = 512 KiB）：
//    +0  u64 magic   = 0x4D43434D44524731 ("MCCMDRG1")
//    +8  u64 abi     = 1
//    +16 u64 capacity= 16384（记录条数；P16：1024 → 16384，512 KiB）
//    +24 u64 head    （消费者推进，C++ 写）
//    +32 u64 tail    （生产者推进，Java 写）
//    +40 u64 dropped （**通知环自身**丢弃数：生产者越界等防御性丢记录，C++ 写；
//                     与 drain 时"事件环满导致的事件丢弃"分列，后者计入桥头
//                     reserved[2] = events_dropped，见 bridge.cpp）
//    +48 u64 reserved
//    +56 u64 reserved
//    +64 记录区，每条 32 B：
//      +0 u32 x  +4 u32 y  +8 u32 z  +12 u32 newState  +16 u32 oldState
//      +20 u32 flags(0)  +24 u64 seq（生产者写，可作可见性凭据）
//
//  内存序与 bridge 命令环同风格：生产者写完记录 -> release 写 tail；消费者 acquire
//  读 tail，消费完 -> release 写 head。Java 侧若环满则回退 JNI storeSet（事件不丢），
//  故正常运行时 dropped 恒为 0；C++ 侧仍对"生产者越界"做防御性截断并记 dropped。
//  环首次调用时分配、进程内稳定、永不释放（Java 侧地址经环境变量注入一次）。
// ============================================================================
namespace {

constexpr std::uint64_t kCmdRingMagic    = 0x4D43434D44524731ULL; // "MCCMDRG1"
constexpr std::uint64_t kCmdRingAbi      = 1ULL;
constexpr std::uint64_t kCmdRingCapacity = 16384ULL;
constexpr std::size_t   kCmdRingHeaderWords = 8;
constexpr std::size_t   kCmdRingRecordBytes = 32;
constexpr std::size_t   kCmdRingRecordWords = kCmdRingRecordBytes / sizeof(std::uint64_t);
constexpr std::size_t   kCmdRingWords =
    kCmdRingHeaderWords + static_cast<std::size_t>(kCmdRingCapacity) * kCmdRingRecordWords;

// 头部字下标（Word = u64）
constexpr std::size_t kRingMagic    = 0;
constexpr std::size_t kRingAbi      = 1;
constexpr std::size_t kRingCapacity = 2;
constexpr std::size_t kRingHead     = 3;
constexpr std::size_t kRingTail     = 4;
constexpr std::size_t kRingDropped  = 5;

// 记录按 4 × u64 解读（避免对 u32 字段做非原子访问）
constexpr std::size_t kRecordW0 = 0; // x | (y<<32)
constexpr std::size_t kRecordW1 = 1; // z | (newState<<32)
constexpr std::size_t kRecordW2 = 2; // oldState | (flags<<32)
constexpr std::size_t kRecordW3 = 3; // seq

// alignas(64)：与 storeview 镜像同风格，保证 Java 侧按 64 B 对齐假设直写。
struct alignas(64) cmd_ring_block {
    std::uint64_t w[kCmdRingWords];
};
static_assert(sizeof(cmd_ring_block) ==
                  kCmdRingHeaderWords * sizeof(std::uint64_t) +
                      kCmdRingCapacity * kCmdRingRecordBytes,
              "cmd ring size freeze");

std::atomic<cmd_ring_block*> g_cmd_ring{nullptr};

void* cmd_ring_alloc_zero() {
#if defined(_WIN32)
    // 新提交页恒为零；VirtualAlloc 返回 64 KB 对齐，天然满足 alignas(64)。
    return ::VirtualAlloc(nullptr, sizeof(cmd_ring_block), MEM_COMMIT | MEM_RESERVE,
                          PAGE_READWRITE);
#else
    void* p = ::mmap(nullptr, sizeof(cmd_ring_block), PROT_READ | PROT_WRITE,
                     MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    return (p == MAP_FAILED) ? nullptr : p;
#endif
}

void cmd_ring_free(void* p) {
    if (p == nullptr) {
        return;
    }
#if defined(_WIN32)
    ::VirtualFree(p, 0, MEM_RELEASE);
#else
    ::munmap(p, sizeof(cmd_ring_block));
#endif
}

// 取环（首次调用时分配）。分配失败返回 nullptr；多线程同时首次调用也安全。
cmd_ring_block* cmd_ring_get_or_init() {
    cmd_ring_block* r = g_cmd_ring.load(std::memory_order_acquire);
    if (r != nullptr) {
        return r;
    }
    void* raw = cmd_ring_alloc_zero();
    if (raw == nullptr) {
        return nullptr;
    }
    if ((reinterpret_cast<std::uintptr_t>(raw) % alignof(cmd_ring_block)) != 0) {
        cmd_ring_free(raw);
        return nullptr;
    }
    auto* cand = static_cast<cmd_ring_block*>(raw); // 已清零
    std::atomic_ref<std::uint64_t>(cand->w[kRingAbi]).store(kCmdRingAbi,
                                                            std::memory_order_relaxed);
    std::atomic_ref<std::uint64_t>(cand->w[kRingCapacity]).store(kCmdRingCapacity,
                                                                std::memory_order_relaxed);
    // magic 用 release 发布：Java 读到 magic == kCmdRingMagic 时头与记录区已就绪。
    std::atomic_ref<std::uint64_t>(cand->w[kRingMagic]).store(kCmdRingMagic,
                                                              std::memory_order_release);
    cmd_ring_block* expected = nullptr;
    if (g_cmd_ring.compare_exchange_strong(expected, cand, std::memory_order_acq_rel,
                                          std::memory_order_acquire)) {
        return cand;
    }
    cmd_ring_free(cand); // 竞争失败：归还自己的副本，用对方发布的环
    return expected;
}

} // namespace

extern "C" std::uint64_t* mc_store_cmd_ring(void) {
    cmd_ring_block* r = cmd_ring_get_or_init();
    return (r == nullptr) ? nullptr : r->w;
}

extern "C" std::uint32_t mc_store_cmd_ring_capacity(void) {
    cmd_ring_block* r = cmd_ring_get_or_init();
    return (r == nullptr) ? 0U : static_cast<std::uint32_t>(kCmdRingCapacity);
}

extern "C" std::uint64_t mc_store_cmd_ring_drain(mc_chunk_store* s) {
    if (s == nullptr) {
        return 0;
    }
    // R3（P0）：drain 是 tick 边界 -> 推进 v2 视图代际并回收已过宽限期的退役段。
    // 读者（Java StoreView）的乐观读以该代际为"结构变更门闩"：指针表变更必伴随 epoch++。
    mc_store_view_epoch_bump();
    // Lite 空轮询不创建共享环。生产者必须先取得已发布的地址，未发布时无记录可消费。
    static const bool lite = [] {
        const char* value = std::getenv("ASTRIUM_LITE");
        return value && std::strcmp(value, "1") == 0;
    }();
    cmd_ring_block* r = lite ? g_cmd_ring.load(std::memory_order_acquire) : cmd_ring_get_or_init();
    if (r == nullptr) {
        return 0;
    }
    using word_ref = std::atomic_ref<std::uint64_t>;
    if (word_ref(r->w[kRingMagic]).load(std::memory_order_acquire) != kCmdRingMagic ||
        word_ref(r->w[kRingAbi]).load(std::memory_order_relaxed) != kCmdRingAbi) {
        return 0; // 未初始化 / 损坏：不消费
    }
    const std::uint64_t cap = word_ref(r->w[kRingCapacity]).load(std::memory_order_relaxed);
    if (cap == 0 || cap > kCmdRingCapacity) {
        return 0;
    }

    std::uint64_t head = word_ref(r->w[kRingHead]).load(std::memory_order_relaxed);
    const std::uint64_t tail = word_ref(r->w[kRingTail]).load(std::memory_order_acquire);
    if (tail < head) {
        return 0; // 生产者位点异常（不应发生）：不动 head，下 tick 再试
    }
    std::uint64_t avail = tail - head;
    if (avail > cap) {
        // 生产者越过容量（防御）：只消费最近 cap 条，更旧的计入 dropped。
        const std::uint64_t lost = avail - cap;
        (void) word_ref(r->w[kRingDropped]).fetch_add(lost, std::memory_order_relaxed);
        head = tail - cap;
        avail = cap;
    }
    if (avail == 0) {
        return 0;
    }

    // ---- 事件推送的批处理（性能）------------------------------------------
    // 多生产者：连接线程经 mc_bridge_push_event 与本线程（tick / JNI drain）同时推事件。
    // 因此不再直接写 events_pushed / 事件槽（旧单生产者写法会丢事件、计数回退、撕裂
    // 记录），而是把整批记录交给 detail::push_events：预留序号 -> 写完整记录 ->
    // 有序发布 events_pushed（Java 只能读到“已完整写入”的连续水位）。
    mc_bridge* const br = s->bridge;
    mc_bridge_header* const hdr = (br != nullptr) ? br->header : nullptr;
    const bool ev_ready = (hdr != nullptr && br->events != nullptr && br->ev_capacity != 0);
    using mcchajian::bridge::detail::add_event_dropped;
    using mcchajian::bridge::detail::event_ring_full;
    using mcchajian::bridge::detail::push_events;
    const bool events_full = ev_ready && event_ring_full(br);
    const bool emit_events = ev_ready && !events_full;
    if (events_full) add_event_dropped(br, avail);
    // Apply container lifecycles even when no consumer can receive block events.

    mc_event ev_batch[256];
    std::size_t ev_bn = 0;
    for (std::uint64_t seq = head; seq < tail; ++seq) {
        std::uint64_t* slot =
            r->w + kCmdRingHeaderWords +
            static_cast<std::size_t>(seq % cap) * kCmdRingRecordWords;
        // tail 的 acquire 已与生产者的 release 配对：随后的 relaxed 读能拿到完整记录。
        const std::uint64_t w0 = word_ref(slot[kRecordW0]).load(std::memory_order_relaxed);
        const std::uint64_t w1 = word_ref(slot[kRecordW1]).load(std::memory_order_relaxed);
        const std::uint64_t w2 = word_ref(slot[kRecordW2]).load(std::memory_order_relaxed);
        (void) word_ref(slot[kRecordW3]).load(std::memory_order_relaxed); // seq：可见性凭据
        const std::uint32_t x         = static_cast<std::uint32_t>(w0 & 0xFFFFFFFFULL);
        const std::uint32_t y         = static_cast<std::uint32_t>(w0 >> 32);
        const std::uint32_t z         = static_cast<std::uint32_t>(w1 & 0xFFFFFFFFULL);
        const std::uint32_t new_state = static_cast<std::uint32_t>(w1 >> 32);
        const std::uint32_t old_state = static_cast<std::uint32_t>(w2 & 0xFFFFFFFFULL);
        // P0：w2 高 32 位 = 通知种类 flags（历史上恒 0 = 普通直写通知）。
        // flags == kCmdRingFlagDropGuard 是 Java setDropItems(false) 的下行通知：
        // 不写、不发事件，只登记"该坐标破块不掉落"，由连接线程 sweep 消费。
        const std::uint32_t flags = static_cast<std::uint32_t>(w2 >> 32);

        const int xi = static_cast<int>(static_cast<std::int32_t>(x));
        const int yi = static_cast<int>(static_cast<std::int32_t>(y));
        const int zi = static_cast<int>(static_cast<std::int32_t>(z));

        if ((flags & mc::net::kCmdRingFlagKindMask) == mc::net::kCmdRingFlagDropGuard) {
            mc::net::play_note_block_break_drop_suppressed(xi, yi, zi, static_cast<int>(flags & 0xFFU));
            continue;  // 通知记录：不是方块写入，不标脏、不推 EV_BLOCK2
        }

        // Synchronous fallback can drain earlier writes before the next save or tick.
        // Register them while their ring slots still belong to this consumer.
        (void)mc_world_dirty_mark_block(xi, yi, zi);
        // Java's direct store view publishes the cell before this ring entry,
        // bypassing store_apply_block_ex. Include support edits even when
        // the event ring is full. No chunk lookup in an egg-free store.
        if (old_state != new_state && store_y_valid(s, yi) &&
            (special_cells(old_state,new_state) || s->has_dragon_eggs.load(std::memory_order_relaxed))) {
            if (auto* ch = lookup_chunk(s, xi >> kChunkShift, zi >> kChunkShift))
                note_special_cell_change(s, ch, xi, yi, zi, old_state, new_state);
        }
        const auto before = mc::containers::kind_of_state(old_state);
        const auto after = mc::containers::kind_of_state(new_state);
        const bool notify = before != after || (old_state != new_state && has_furnace_timer(after));
        const bool container_transition = notify &&
            mc::containers::block_changed(s, {xi, yi, zi}, before, after) == mc::containers::Status::ok &&
            before != after;
        if (!emit_events) continue;

        // 环记录只可能来自 Java 对**已分配段**的直写，
        // 已分配段的 v2 指针槽在 build_ptr / commit 时已发布，无需逐条刷新。只有段指针
        // 意外为空（防御）才用 mc_store_get 核对并刷新该单槽 —— 与 commit 的标脏语义一致。
        const int cx = xi >> kChunkShift;
        const int cz = zi >> kChunkShift;
        const int section = (yi + 64) >> kChunkShift;
        if (section >= 0 && section < kSections &&
            store_section_impl(s, cx, cz, section) == nullptr) {
            (void) mc_store_get(s, xi, yi, zi);
            mc_store_view_refresh_slot(s, cx, cz, section);
        }

        // 打包公式与 mc_store_commit 完全一致（P0：legacy 窗口内 type=3 旧公式，
        // 窗口外 type=5 宽坐标）；b = 新 state；reserved = 前值。
        ev_batch[ev_bn++] = committed_block_event(xi, yi, zi, old_state, new_state, container_transition);
        if (ev_bn == sizeof(ev_batch) / sizeof(ev_batch[0])) {
            push_events(br, ev_batch, ev_bn);
            ev_bn = 0;
        }
    }
    if (ev_bn != 0) {
        push_events(br, ev_batch, ev_bn);
    }

    // 消费位点 release 发布：Java 侧 acquire 可见后即可复用这些槽位。
    word_ref(r->w[kRingHead]).store(tail, std::memory_order_release);
    return avail;
}

// 覆盖层是否已满（测试用）：1 = 满（下一条 set 返回 0）。
extern "C" int mc_store_overlay_full(mc_chunk_store* s) {
    if (s == nullptr) {
        return 0;
    }
    return (static_cast<std::size_t>(s->overlay_count) >= kOverlayCap) ? 1 : 0;
}

extern "C" int mc_store_has_chunk(const mc_chunk_store* s, int cx, int cz) {
    return s != nullptr && lookup_chunk(s, cx, cz) != nullptr;
}

mc::tickets::State& mc::tickets::state(mc_chunk_store* store) noexcept {
    return store->tickets;
}

std::shared_ptr<mc::structures::SearchIndex>& mc::structures::search_index(mc_chunk_store* store) {
    return store->structure_index;
}

mc::metadata::State& mc::metadata::state(mc_chunk_store* store) noexcept {
    return store->metadata;
}

const mc::metadata::State& mc::metadata::state(const mc_chunk_store* store) noexcept {
    return store->metadata;
}

mc::lighting::PacketLightCache& mc::lighting::packet_cache(mc_chunk_store* store) noexcept {
    return store->packet_light;
}

void mc::lighting::revisions(const mc_chunk_store* store, int cx, int cz, Revisions& out) noexcept {
    std::size_t i = 0;
    for (int dz = -1; dz <= 1; ++dz) {
        for (int dx = -1; dx <= 1; ++dx) {
            const auto* chunk = lookup_chunk(store, cx + dx, cz + dz);
            out[i++] = chunk ? chunk->light_revision.load(std::memory_order_acquire) : 0;
        }
    }
}

void mc::chunkdata::advance(mc_chunk_store* store, std::span<const PlayerPoint> players,
                            int simulation_distance, Beacons* active_beacons) {
    if (!store || players.empty()) return;
    const int radius = std::clamp(simulation_distance, 0, 8);
    std::unique_lock guard(store->metadata.mutex);
    const auto step = ++store->inhabited_step;
    if (active_beacons && !store->broken_beacons.empty()) {
        active_beacons->insert(active_beacons->end(),store->broken_beacons.begin(),store->broken_beacons.end());
        store->broken_beacons.clear();
    }
    for (const auto& p : players) {
        if (!(std::abs(p.x) <= 30000000 && std::abs(p.z) <= 30000000)) continue;
        const int pcx = static_cast<int>(std::floor(p.x / 16.0));
        const int pcz = static_cast<int>(std::floor(p.z / 16.0));
        for (int cz = pcz - radius; cz <= pcz + radius; ++cz) {
            const double dz = cz * 16 + 8 - p.z;
            for (int cx = pcx - radius; cx <= pcx + radius; ++cx) {
                const double dx = cx * 16 + 8 - p.x;
                if (dx * dx + dz * dz >= 128.0 * 128.0) continue;
                auto* chunk = lookup_chunk(store, cx, cz);
                if (!chunk || chunk->last_inhabited_step == step) continue;
                chunk->last_inhabited_step = step;
                auto& extra = chunk->extras;
                if (active_beacons && extra.beacons && !extra.invalid_beacons) {
                    for (const auto& row : *extra.beacons)
                        if (row.data && (row.x >> 4)==cx && (row.z >> 4)==cz)
                            active_beacons->push_back(row);
                }
                if (extra.invalid_time || extra.inhabited == INT64_MAX) continue;
                if (!chunk->activity_pending) {
                    store->active_changes.emplace_back(cx, cz);
                    chunk->activity_pending = true;
                }
                ++extra.inhabited;
                extra.replace_time = true;
            }
        }
    }
}

bool mc::chunkdata::has_activity(const mc_chunk_store* store) {
    if (!store) return false;
    std::shared_lock guard(store->metadata.mutex);
    return !store->active_changes.empty();
}

std::vector<mc::chunkdata::TimeUpdate> mc::chunkdata::capture_activity(const mc_chunk_store* store) {
    std::vector<TimeUpdate> result;
    std::shared_lock guard(store->metadata.mutex);
    result.reserve(store->active_changes.size());
    for (const auto [cx, cz] : store->active_changes) {
        const auto* chunk = lookup_chunk(store, cx, cz);
        if (!chunk) continue;
        const bool needs_terrain = !chunk->activity_saved &&
            (!chunk->has_saved_record || chunk->flat_completion.load(std::memory_order_acquire) !=
                                         mc::flat::Completion::none);
        result.push_back({cx, cz, chunk->extras.inhabited, needs_terrain});
    }
    return result;
}

void mc::chunkdata::acknowledge_activity(mc_chunk_store* store, std::span<const TimeUpdate> saved) {
    if (saved.empty()) return;
    std::unique_lock guard(store->metadata.mutex);
    // The region I/O runs without the metadata lock. Keep new arrivals and any
    // ticks accrued after capture in the queue, including on the same chunk.
    for (const auto& update : saved) {
        auto* chunk = lookup_chunk(store, update.cx, update.cz);
        if (!chunk) continue;
        chunk->activity_saved = true;
        if (chunk->extras.inhabited == update.ticks) chunk->activity_pending = false;
    }
    std::erase_if(store->active_changes, [store](const auto& coord) {
        const auto* chunk = lookup_chunk(store, coord.first, coord.second);
        return !chunk || !chunk->activity_pending;
    });
}

bool mc::chunkdata::read(const mc_chunk_store* store, int cx, int cz, Snapshot& result) {
    const auto* chunk = store ? lookup_chunk(store, cx, cz) : nullptr;
    if (!chunk) return false;
    std::shared_lock guard(store->metadata.mutex);
    result = chunk->extras;
    return true;
}

std::uint32_t mc::gateways::state() noexcept {
    static const auto block = mc_reg_find_block("end_gateway");
    static const auto id = block < 0 ? UINT32_MAX : mc_reg_block_default_state(static_cast<std::uint32_t>(block));
    return id;
}

namespace {
bool gateway_snapshot(int dim, mc::gateways::Pos p, const mc::chunkdata::Snapshot& extra,
                      mc::chunkdata::Bytes& bytes) {
    if (extra.invalid_gateways) return false;
    if (const auto& rows = extra.gateways) {
        const auto iter = mc::gateways::locate(*rows, p);
        if (iter != rows->end() && !iter->nbt.empty()) {
            bytes = iter->nbt;
            return true;
        }
    }
    // Pre-migration worlds may have the block but no saved tile.
    return mc::gateways::initial(dim, p, bytes);
}

std::uint64_t gateway_owner(const mc::chunkdata::Snapshot& extra, mc::gateways::Pos p) {
    if (extra.invalid_gateways) return 0;
    if (const auto& rows = extra.gateways) {
        const auto it = mc::gateways::locate(*rows, p);
        if (it != rows->end()) return it->nbt.empty() ? 0 : it->instance;
    }
    return 1; // Block-only gateway with implicit initial NBT.
}

std::shared_ptr<const mc::chunkdata::Gateways> update_gateways(
        const mc::chunkdata::Snapshot& extra, mc::gateways::Pos p, mc::chunkdata::Bytes bytes,
        std::uint64_t instance) {
    using namespace mc::chunkdata;
    auto rows = std::make_shared<Gateways>();
    if (extra.gateways) *rows = *extra.gateways;
    auto iter = mc::gateways::locate(*rows, p);
    if (iter != rows->end()) {
        iter->nbt = std::move(bytes);
        iter->changed = true;
        iter->instance = instance;
    } else rows->push_back({p.x, p.y, p.z, std::move(bytes), true, instance});
    return rows;
}
}

bool mc::gateways::read(const mc_chunk_store* store, Pos at, Bytes& result) {
    chunkdata::Snapshot extra;
    if (!store || !valid(at) || mc_store_get(store, at.x, at.y, at.z) != state() ||
        !chunkdata::read(store, at.x >> 4, at.z >> 4, extra) ||
        !gateway_snapshot(mc_store_dimension(store), at, extra, result)) return false;
    Target decoded;
    return decode(result, at, decoded);
}

std::uint64_t mc::chunkdata::tile_instance(const mc_chunk_store* store, int x, int y, int z) {
    const auto* chunk = store ? lookup_chunk(store, x >> 4, z >> 4) : nullptr;
    if (!chunk) return 0;
    std::shared_lock guard(store->metadata.mutex);
    const auto& extra = chunk->extras;
    const auto state = mc_store_get(store, x, y, z);
    if (state == gateways::state()) return gateway_owner(extra, {x, y, z});
    if (state != spawners::state() || extra.invalid_spawners || !extra.spawners) return 0;
    const auto it = spawners::locate(*extra.spawners, {x, y, z});
    return it != extra.spawners->end() && it->delay >= -1 && it->data ? it->instance : 0;
}

bool mc::chunkdata::set_gateway(mc_chunk_store* store, int x, int y, int z, const Bytes& expected,
                                Bytes proposal) {
    return set_gateway(store, x, y, z, 0, expected, std::move(proposal));
}

bool mc::chunkdata::set_gateway(mc_chunk_store* store, int x, int y, int z, std::uint64_t instance,
                                const Bytes& expected, Bytes proposal) {
    const gateways::Pos p{x, y, z};
    auto* chunk = store ? lookup_chunk(store, x >> 4, z >> 4) : nullptr;
    gateways::Target decoded;
    if (!chunk || !gateways::valid(p) || !gateways::decode(proposal, p, decoded)) return false;
    const auto dim = mc_store_dimension(store);
    std::unique_lock guard(store->metadata.mutex);
    auto& extra = chunk->extras;
    Bytes before;
    const auto owner = gateway_owner(extra, p);
    if (!owner || (instance && instance != owner) || mc_store_get(store, x, y, z) != gateways::state() ||
        !gateway_snapshot(dim, p, extra, before) || before != expected) return false;
    if (proposal == before) return true;
    auto replacement = update_gateways(extra, p, std::move(proposal), owner);
    std::size_t total = 32;
    for (const auto& row : *replacement) {
        total += row.nbt.size();
        if (total > gateways::kLimit) return false;
    }
    if (mc_world_dirty_mark_chunk_dim(dim, x >> 4, z >> 4) != MC_WS_OK) return false;
    extra.gateways = std::move(replacement);
    extra.replace_gateways = true;
    return true;
}

bool mc::signs::read(mc_chunk_store* store, Pos p, std::uint32_t state, Sign& out) {
    if (!store || !valid(p) || !ordinary(state)) return false;
    auto* chunk = lookup_chunk(store, p.x >> 4, p.z >> 4);
    if (!chunk) return false;
    std::unique_lock guard(store->metadata.mutex);
    auto& extra = chunk->extras;
    if (extra.invalid_signs || mc_store_get(store, p.x, p.y, p.z) != state) return false;
    if (extra.signs) {
        const auto it = locate(*extra.signs, p);
        if (it != extra.signs->end()) {
            if (!it->data || !it->display) return false;
            out = *it;
            return true;
        }
    }
    // Block-only signs in older saves have no row. Supply the blank editor
    // view without scheduling a save merely because a player looked at it.
    if (!initial(p, out)) return false;
    out.changed = false;
    return publish_sign(extra, out);
}

bool mc::signs::write(mc_chunk_store* store, std::uint32_t state, const Sign& expected, Sign proposal) {
    const Pos p{expected.x, expected.y, expected.z};
    if (!store || !valid(p) || !ordinary(state) || !expected.editable || !expected.data ||
        !proposal.changed || !proposal.data || !proposal.display || !proposal.editable ||
        p != Pos{proposal.x, proposal.y, proposal.z}) return false;
    auto* chunk = lookup_chunk(store, p.x >> 4, p.z >> 4);
    if (!chunk) return false;
    const int dim = mc_store_dimension(store);
    std::unique_lock guard(store->metadata.mutex);
    auto& extra = chunk->extras;
    if (!extra.signs || extra.invalid_signs || mc_store_get(store, p.x, p.y, p.z) != state) return false;
    const auto it = locate(*extra.signs, p);
    if (it == extra.signs->end() || it->data != expected.data || !it->editable) return false;
    if (*it->data == *proposal.data) return true;
    auto next = extra;
    if (!publish_sign(next, std::move(proposal)) ||
        mc_world_dirty_mark_chunk_dim(dim, p.x >> 4, p.z >> 4) != MC_WS_OK) return false;
    extra.signs = std::move(next.signs);
    extra.replace_signs = true;
    return true;
}

bool mc::spawners::read(const mc_chunk_store* store, Pos p, Bytes& out) {
    chunkdata::Snapshot extra;
    if (!store || !valid(p) || !chunkdata::read(store,p.x>>4,p.z>>4,extra) ||
        !extra.spawners || extra.invalid_spawners || mc_store_get(store,p.x,p.y,p.z) != state()) return false;
    const auto iter = locate(*extra.spawners,p);
    return iter != extra.spawners->end() && iter->delay >= -1 && bytes(*iter,out);
}

bool mc::spawners::write(mc_chunk_store* store, Pos p, const Bytes& expected, const Bytes& proposal) {
    return write(store, p, 0, expected, proposal);
}

bool mc::spawners::write(mc_chunk_store* store, Pos p, std::uint64_t instance,
                         const Bytes& expected, const Bytes& proposal) {
    if (!store || !valid(p) || expected.empty() || proposal.empty()) return false;
    auto* chunk = lookup_chunk(store,p.x>>4,p.z>>4);
    if (!chunk) return false;
    std::unique_lock guard(store->metadata.mutex);
    auto& extra = chunk->extras;
    if (extra.invalid_spawners || !extra.spawners || mc_store_get(store,p.x,p.y,p.z) != state()) return false;
    const auto it = locate(*extra.spawners,p);
    Bytes before;
    if (it == extra.spawners->end() || it->delay < -1 || (instance && instance != it->instance) ||
        !bytes(*it,before) || expected != before) return false;
    if (proposal == before) return true;
    auto next = std::make_shared<Spawners>(*extra.spawners);
    if (!put(*next,p,proposal)) return false;
    std::size_t total = 32;
    for (const auto& entry : *next) {
        if (entry.data) total += entry.data->size();
        if (total > chunkdata::kMaxBytes) return false;
    }
    if (mc_world_dirty_mark_chunk_dim(mc_store_dimension(store),p.x>>4,p.z>>4) != MC_WS_OK) return false;
    extra.spawners = std::move(next);
    extra.replace_spawners = true;
    index_spawners(*store,*chunk);
    return true;
}

#include "beacon_store.inl"

bool mc::chunkdata::has_spawners(const mc_chunk_store* store) noexcept {
    return store && store->active_spawner_chunks.load(std::memory_order_acquire) != 0;
}

std::shared_ptr<const mc::chunkdata::Spawners> mc::chunkdata::spawners_in(
        const mc_chunk_store* store, int cx, int cz, bool active_only) {
    const auto* chunk = store ? lookup_chunk(store,cx,cz) : nullptr;
    if (!chunk || chunk->spawner_status.load(std::memory_order_acquire) < (active_only ? 2 : 1) ||
        !mc_store_chunk_is_loaded(store,cx,cz)) return {};
    std::shared_lock guard(store->metadata.mutex);
    return chunk->extras.spawners;
}

bool mc::chunkdata::set_spawner_delay(mc_chunk_store* store, const Spawner& expected, int delay) {
    const spawners::Pos p{expected.x,expected.y,expected.z};
    if (!store || !spawners::valid(p) || !expected.data || delay < 0 || delay > 32767) return false;
    auto* chunk = lookup_chunk(store,p.x>>4,p.z>>4);
    if (!chunk) return false;
    std::unique_lock guard(store->metadata.mutex);
    auto& extra = chunk->extras;
    if (extra.invalid_spawners || !extra.spawners ||
        mc_store_get(store,p.x,p.y,p.z) != spawners::state()) return false;
    const auto it = spawners::locate(*extra.spawners,p);
    if (it == extra.spawners->end() || it->data != expected.data || it->delay != expected.delay) return false;
    if (it->delay == delay) return true;
    auto next = std::make_shared<Spawners>(*extra.spawners);
    auto& row = (*next)[static_cast<std::size_t>(it - extra.spawners->begin())];
    row.delay = delay;
    row.changed = true;
    return publish_spawner_timers(store,p.x>>4,p.z>>4,extra,std::move(next));
}

// A listener can replace a neighbour while the simulation holds an older
// snapshot. Compare each requested row and skip only the cells that changed.
void mc::chunkdata::advance_spawners(mc_chunk_store* store, int cx, int cz, const Spawners& expected,
                                     std::span<const std::uint16_t> indices) {
    auto* chunk = store ? lookup_chunk(store,cx,cz) : nullptr;
    if (!chunk || indices.empty()) return;
    std::unique_lock guard(store->metadata.mutex);
    auto& extra = chunk->extras;
    if (extra.invalid_spawners || !extra.spawners) return;
    std::shared_ptr<Spawners> next;
    for (const auto i : indices) {
        if (i >= expected.size() || i >= extra.spawners->size()) continue;
        const auto& before = expected[i];
        const auto& row = next ? (*next)[i] : (*extra.spawners)[i];
        if (row.delay <= 0 || row.entity_type < 0 || row.instance != before.instance ||
            row.delay != before.delay || !row.data || row.data != before.data ||
            (row.x>>4) != cx || (row.z>>4) != cz ||
            mc_store_get(store,row.x,row.y,row.z) != spawners::state()) continue;
        if (!next) next = std::make_shared<Spawners>(*extra.spawners);
        auto& changed = (*next)[i];
        --changed.delay;
        changed.changed = true;
    }
    if (next) (void)publish_spawner_timers(store,cx,cz,extra,std::move(next));
}

bool mc::chunkdata::set_values(mc_chunk_store* store, int cx, int cz, Bytes bytes) {
    auto* chunk = store ? lookup_chunk(store, cx, cz) : nullptr;
    if (!chunk || bytes.size() > kMaxBytes) return false;
    std::shared_ptr<const Bytes> replacement;
    if (!bytes.empty()) {
        constexpr std::size_t name_size = sizeof(kValues) - 1;
        if (bytes.size() < 4U + name_size || bytes[0] != MC_NBT_COMPOUND ||
            bytes[1] != 0 || bytes[2] != name_size ||
            std::memcmp(bytes.data() + 3, kValues, name_size) != 0) return false;
        std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)> tag(
            mc_nbt_parse(bytes.data(), bytes.size()), mc_nbt_free);
        if (!tag || mc_nbt_serialized_size(tag.get()) != bytes.size()) return false;
        replacement = std::make_shared<const Bytes>(std::move(bytes));
    }
    std::unique_lock guard(store->metadata.mutex);
    auto& extra = chunk->extras;
    if (extra.invalid_values) return false;
    if (!replacement ? !extra.values : extra.values && *extra.values == *replacement) return true;
    // Dirty capture releases its index lock before reading the metadata snapshot.
    // An allocation failure in mark_chunk must leave both API and store unchanged.
    if (mc_world_dirty_mark_chunk_dim(mc_store_dimension(store), cx, cz) != MC_WS_OK) return false;
    extra.values = std::move(replacement);
    extra.replace_values = true;
    return true;
}

bool mc::chunkdata::set_structure_data(mc_chunk_store* store, int cx, int cz, const char* key,
                                       bool generated, bool add_reference,
                                       std::span<const std::uint8_t> values) {
    auto* chunk = store ? lookup_chunk(store, cx, cz) : nullptr;
    Snapshot before;
    if (!chunk || !read(store, cx, cz, before) || before.invalid_structures) return false;
    auto next = structures::update(before.structures, key, generated, add_reference, values);
    if (!next) return false;
    std::unique_lock guard(store->metadata.mutex);
    auto& extra = chunk->extras;
    if (extra.structures != before.structures) return false;
    if (*next == *extra.structures) return true;
    if (mc_world_dirty_mark_chunk_dim(mc_store_dimension(store), cx, cz) != MC_WS_OK) return false;
    extra.structures = std::move(next);
    extra.replace_structures = true;
    return true;
}

bool mc::chunkdata::set_time(mc_chunk_store* store, int cx, int cz, std::int64_t ticks) {
    auto* chunk = store ? lookup_chunk(store, cx, cz) : nullptr;
    if (!chunk || ticks < 0) return false;
    std::unique_lock guard(store->metadata.mutex);
    auto& extra = chunk->extras;
    if (extra.invalid_time) return false;
    if (extra.inhabited == ticks) return true;
    if (mc_world_dirty_mark_chunk_dim(mc_store_dimension(store), cx, cz) != MC_WS_OK) return false;
    extra.inhabited = ticks;
    extra.replace_time = true;
    return true;
}

bool mc::metadata::has_saved_record(const mc_chunk_store* store, int cx, int cz) noexcept {
    const auto* ch = lookup_chunk(store, cx, cz);
    return ch && ch->has_saved_record;
}

extern "C" void mc_store_visit_chunks(const mc_chunk_store* s,
                                       mc_store_chunk_visitor visitor, void* ctx) {
    if (s == nullptr || visitor == nullptr) {
        return;
    }
    // 预载矩形：行优先（cz 外层、cx 内层），与既有 chunk_bounds 口径一致。
    if (s->grid != nullptr) {
        for (int cz = s->min_cz; cz < s->min_cz + s->nz; ++cz) {
            for (int cx = s->min_cx; cx < s->min_cx + s->nx; ++cx) {
                const std::size_t idx =
                    static_cast<std::size_t>(cz - s->min_cz) * static_cast<std::size_t>(s->nx) +
                    static_cast<std::size_t>(cx - s->min_cx);
                if (s->grid[idx] != nullptr) {
                    visitor(ctx, cx, cz);
                }
            }
        }
    }
    // lazy 按需装载：桶序 + 链序。节点发布后 next 不再变化，acquire 读桶头即可
    // 安全遍历；与预载矩形重复的坐标在 insert 前已去重（lookup_chunk 命中即返回）。
    for (auto& bucket : s->lazy_chunks) {
        for (auto* node = bucket.load(std::memory_order_acquire); node != nullptr;
             node = node->next) {
            if (node->chunk != nullptr) {
                visitor(ctx, node->cx, node->cz);
            }
        }
    }
}

extern "C" uint32_t mc_store_chunk_section_mask(const mc_chunk_store* s, int cx, int cz) {
    if (s == nullptr) {
        return 0;
    }
    const store_chunk* ch = lookup_chunk(s, cx, cz);
    if (ch == nullptr) {
        return 0;
    }
    std::uint32_t mask = 0;
    for (int si = 0; si < kSections; ++si) {
        if (ch->sections[si].load(std::memory_order_acquire) != nullptr) {
            mask |= (std::uint32_t{1} << si);
        }
    }
    return mask;
}

static int load_requested_chunk(mc_chunk_store* s, int cx, int cz, char* error,
                                std::size_t error_n, bool generate) {
    if (error != nullptr && error_n != 0) {
        error[0] = 0;
    }
    const auto fail = [&](const char* message) {
        if (error != nullptr && error_n != 0) {
            std::snprintf(error, error_n, "%s", message);
        }
        return MC_STORE_CHUNK_ERROR;
    };
    if (s == nullptr) {
        return MC_STORE_CHUNK_MISSING;
    }
    if (!chunk_coord_valid(cx, cz)) return MC_STORE_CHUNK_MISSING;
    if (lookup_chunk(s, cx, cz)) return MC_STORE_CHUNK_LOADED;
    if (s->source_dir.empty()) return MC_STORE_CHUNK_MISSING;

    const auto hash = chunk_hash(cx, cz);
    std::lock_guard guard(s->chunk_load_mu[hash % kLoadStripes]);
    // A racing connection may already have published this exact coordinate.
    if (lookup_chunk(s, cx, cz)) return MC_STORE_CHUNK_LOADED;
    auto& missing = s->missing_chunks[hash % kMissingBuckets];
    // worldgen 开启时缺失区块可生成；negative cache 只用于"确实无源"的既有路径。
    const bool can_generate = generate && worldgen_active(s);
    if (generate && !can_generate && missing.cx == cx && missing.cz == cz &&
        missing.expires > std::chrono::steady_clock::now()) {
        return MC_STORE_CHUNK_MISSING;
    }

    std::uint64_t unresolved = 0;
    load_ctx ctx;
    ctx.unresolved = &unresolved;
    mc_anvil_stats stats{};
    if (decode_chunk(s->source_dir.c_str(), cx, cz, ctx, stats, &s->flat_preset, generate) != 0) {
        return fail(stats.error[0] ? stats.error : "chunk read failed");
    }
    if (ctx.chunk == nullptr && can_generate) {
        // 缺失的 overworld 区块（region 无记录、非 flat preset）→ 确定性生成。
        // 已有存档区块（含全 air 区块）已在上方 decode 命中，绝不覆盖。
        char gen_error[256] = {};
        if (generate_worldgen_chunk(s->dimension, s->worldgen_seed, cx, cz, ctx,
                                    gen_error, sizeof(gen_error)) != 0) {
            return fail(gen_error[0] != '\0' ? gen_error : "worldgen failed");
        }
    }
    const auto note_missing = [&] {
        if (generate) missing = missing_chunk{cx, cz, std::chrono::steady_clock::now() + kMissingTtl};
        return MC_STORE_CHUNK_MISSING;
    };
    if (!ctx.chunk && !s->has_modblock_entries) return note_missing();

    // Capacity is shared by all stripes. Reserve before consuming mod block
    // entries, and release the reservation on a miss or publication failure.
    auto occupied = s->chunks_loaded.load(std::memory_order_relaxed);
    do {
        if (occupied >= kMaxChunks) {
            destroy_chunk(ctx.chunk, false);
            return fail("store capacity exceeds 4096 loaded chunks");
        }
    } while (!s->chunks_loaded.compare_exchange_weak(occupied, occupied + 1,
                                                     std::memory_order_relaxed));
    struct Reservation {
        mc_chunk_store* store;
        ~Reservation() {
            if (store) store->chunks_loaded.fetch_sub(1, std::memory_order_relaxed);
        }
    } reservation{s};
    auto& bucket = s->lazy_chunks[hash % kLazyBuckets];
    auto* node = new (std::nothrow) lazy_chunk{cx, cz, ctx.chunk,
                                             bucket.load(std::memory_order_relaxed)};
    if (!node) {
        destroy_chunk(ctx.chunk, false);
        return fail("out of memory indexing loaded chunk");
    }
    if (s->has_modblock_entries) {
        try {
            modblocks_apply_chunk(s, cx, cz, ctx.chunk);
        } catch (const std::bad_alloc&) {
            delete node;
            destroy_chunk(ctx.chunk, false);
            return fail("out of memory restoring mod block entries");
        }
        if (!ctx.chunk) {
            delete node;
            return note_missing();
        }
        node->chunk = ctx.chunk;
    }
    if (ctx.chunk && ctx.portal_sections)
        ctx.chunk->portal_sections.store(ctx.portal_sections, std::memory_order_relaxed);
    if (ctx.egg_sections) {
        s->has_dragon_eggs.store(true, std::memory_order_relaxed);
        ctx.chunk->egg_sections.store(ctx.egg_sections, std::memory_order_relaxed);
    }
    if (ctx.beacon_sections) load_beacons(*ctx.chunk,cx,cz,ctx.beacon_sections);
    if (ctx.spawner_sections || ctx.chunk->extras.spawners)
        load_spawners(*ctx.chunk,cx,cz,ctx.spawner_sections);
    if (ctx.chunk->flat_completion.load(std::memory_order_relaxed) != mc::flat::Completion::none) {
        struct Publication {
            std::atomic<lazy_chunk*>& bucket;
            lazy_chunk* node;
            mc_chunk_store* store;
            std::uint32_t flowers;
        } publication{bucket, node, s, ctx.rose_sections};
        try {
            // A dirty flush must see both the mark and the resident chunk.
            mc::worldsave::publish_dirty_chunk(cx, cz, &publication, [](void* context) noexcept {
                const auto& p = *static_cast<Publication*>(context);
                if (p.flowers) p.store->roses.loaded(*p.node->chunk,p.flowers);
                if (p.node->chunk->extras.spawners) index_spawners(*p.store,*p.node->chunk);
                p.bucket.store(p.node, std::memory_order_release);
            });
        } catch (const std::bad_alloc&) {
            delete node;
            destroy_chunk(ctx.chunk, false);
            return fail("out of memory tracking flat chunk completion");
        }
    } else {
        if (ctx.rose_sections) s->roses.loaded(*ctx.chunk,ctx.rose_sections);
        if (ctx.chunk->extras.spawners) index_spawners(*s,*ctx.chunk);
        bucket.store(node, std::memory_order_release);
    }
    reservation.store = nullptr;
    if (ctx.egg_sections) mc::dragon_egg::loaded(s, cx, cz, ctx.egg_sections);
    const auto sections = static_cast<std::uint64_t>(std::popcount(ctx.section_mask));
    s->sections_allocated.fetch_add(sections, std::memory_order_relaxed);
    s->saved_unresolved.fetch_add(unresolved, std::memory_order_release);
    if (in_preload_grid(s, cx, cz)) {
        // A concurrent mutation can allocate a formerly empty segment and
        // refresh that pointer. Publish only the segments this load created.
        for (int section = 0; section < kSections; ++section) {
            if ((ctx.section_mask & (std::uint32_t{1} << section)) != 0) {
                mc_store_view_refresh_slot(s, cx, cz, section);
            }
        }
    }
    return MC_STORE_CHUNK_LOADED;
}

int mc::store_detail::snapshot_light_chunk(const mc_chunk_store* store, int cx, int cz,
                                           LightChunkSnapshot& out, char* error,
                                           std::size_t error_n) {
    if (error != nullptr && error_n != 0) error[0] = '\0';
    out.sections_.fill(nullptr);
    for (auto& section : out.owned_) section.reset();
    out.resident_ = false;
    if (store == nullptr || !chunk_coord_valid(cx, cz)) return MC_STORE_CHUNK_MISSING;

    static_assert(kSections == std::tuple_size_v<decltype(out.sections_)>);
    const auto use_resident = [&](const store_chunk* chunk) {
        for (int i = 0; i < kSections; ++i) {
            out.sections_[i] = chunk->sections[i].load(std::memory_order_acquire);
        }
        out.resident_ = true;
        return MC_STORE_CHUNK_LOADED;
    };
    if (const auto* chunk = lookup_chunk(store, cx, cz)) return use_resident(chunk);
    if (store->source_dir.empty()) return MC_STORE_CHUNK_MISSING;

    load_ctx ctx;
    mc_anvil_stats stats{};
    const int rc = decode_chunk(store->source_dir.c_str(), cx, cz, ctx, stats, nullptr, false);
    // A concurrent lazy load can publish while the disk read is in flight.
    if (const auto* chunk = lookup_chunk(store, cx, cz)) {
        destroy_chunk(ctx.chunk, false);
        return use_resident(chunk);
    }
    if (rc != 0) {
        if (error != nullptr && error_n != 0) {
            std::snprintf(error, error_n, "%s", stats.error[0] ? stats.error : "chunk read failed");
        }
        return MC_STORE_CHUNK_ERROR;
    }
    if (ctx.chunk == nullptr && worldgen_active(store)) {
        // 生成区块的光照邻区：只读 transient 生成（不入 store、不标脏、不发布），
        // 与存档邻区的 transient 解码同语义。仅 worldgen 生效的存档走到这里。
        char gen_error[256] = {};
        if (generate_worldgen_chunk(store->dimension, store->worldgen_seed, cx, cz, ctx,
                                    gen_error, sizeof(gen_error), false) != 0) {
            if (error != nullptr && error_n != 0) {
                std::snprintf(error, error_n, "%s",
                              gen_error[0] != '\0' ? gen_error : "worldgen failed");
            }
            return MC_STORE_CHUNK_ERROR;
        }
    }
    if (ctx.chunk == nullptr) return MC_STORE_CHUNK_MISSING;

    for (int i = 0; i < kSections; ++i) {
        auto* section = ctx.chunk->sections[i].load(std::memory_order_relaxed);
        out.owned_[i].reset(section);
        out.sections_[i] = section;
    }
    delete ctx.chunk; // The snapshot now owns the private decode buffers.
    return MC_STORE_CHUNK_LOADED;
}

const mc::flat::Preset& mc::store_detail::flat_preset(const mc_chunk_store* store) {
    return store->flat_preset;
}

bool mc::store_detail::is_flat_overworld(const mc_chunk_store* store) noexcept {
    return store && store->dimension == 0 && store->flat_overworld;
}

mc::flat::Completion mc::store_detail::flat_completion(const mc_chunk_store* store, int cx, int cz) {
    const auto* chunk = lookup_chunk(store, cx, cz);
    return chunk ? chunk->flat_completion.load(std::memory_order_acquire) : mc::flat::Completion::none;
}

void mc::store_detail::flat_saved(mc_chunk_store* store, int cx, int cz) {
    if (auto* chunk = lookup_chunk(store, cx, cz)) {
        chunk->flat_completion.store(mc::flat::Completion::none, std::memory_order_release);
    }
}

// ------------------------------------------------ P11-2 写回用只读访问器
extern "C" int mc_store_load_chunk(mc_chunk_store* s, int cx, int cz,
                                    char* error, std::size_t error_n) {
    return load_requested_chunk(s, cx, cz, error, error_n, true);
}

extern "C" int mc_store_load_saved_chunk(mc_chunk_store* s, int cx, int cz,
                                          char* error, std::size_t error_n) {
    return load_requested_chunk(s, cx, cz, error, error_n, false);
}

// Skip portal-free sections, including in the return search (up to 17x17
// chunks). A saved portal pins only its own chunk. Searching for a destination
// must never generate or publish all the intervening terrain.
std::uint32_t mc::store_detail::portal_sections(mc_chunk_store* s, int cx, int cz, bool saved) {
    if (!s || !chunk_coord_valid(cx, cz)) return 0;
    const auto mask = [&] {
        const auto* chunk = lookup_chunk(s, cx, cz);
        return chunk ? chunk->portal_sections.load(std::memory_order_acquire) : 0u;
    };
    if (!saved || lookup_chunk(s, cx, cz) || s->source_dir.empty()) return mask();
    load_ctx ctx;
    mc_anvil_stats stats{};
    const auto rc = decode_chunk(s->source_dir.c_str(), cx, cz, ctx, stats, nullptr, false);
    destroy_chunk(ctx.chunk, false);
    if (rc == 0 && ctx.portal_sections)
        (void)mc_store_load_saved_chunk(s, cx, cz, nullptr, 0);
    return mask();
}

extern "C" int mc_store_chunk_exists(const mc_chunk_store* s, int cx, int cz) {
    if (!s || !chunk_coord_valid(cx, cz)) return 0;
    if (lookup_chunk(s, cx, cz)) return 1;
    if (s->source_dir.empty()) return 0;
    // Probe using the same checked Anvil decoder as actual loads. This also
    // handles oversized regions without pinning their contents or accepting
    // a corrupt location entry. Never modify the negative cache or the store.
    load_ctx ctx;
    std::uint64_t unresolved = 0;
    ctx.unresolved = &unresolved;
    mc_anvil_stats stats{};
    const int rc = decode_chunk(s->source_dir.c_str(), cx, cz, ctx, stats, nullptr, false);
    const bool present = rc == 0 && stats.chunks_read != 0;
    destroy_chunk(ctx.chunk, false);
    return present ? 1 : 0;
}

extern "C" const char* mc_store_source_dir(const mc_chunk_store* s) {
    if (s == nullptr) {
        return "";
    }
    return s->source_dir.c_str(); // 空目录 -> ""（c_str 安全）
}

extern "C" int mc_store_chunk_bounds(const mc_chunk_store* s,
                                     int* cx0, int* cz0, int* cx1, int* cz1) {
    if (s == nullptr || cx0 == nullptr || cz0 == nullptr ||
        cx1 == nullptr || cz1 == nullptr) {
        return 0;
    }
    if (s->grid == nullptr || s->nx <= 0 || s->nz <= 0) {
        return 0; // 未装载
    }
    *cx0 = s->min_cx;
    *cz0 = s->min_cz;
    *cx1 = s->min_cx + s->nx;
    *cz1 = s->min_cz + s->nz;
    return 1;
}

// ------------------------------------------------------------------ hash
// 顺序：(cz 外层, cx 内层) -> 段 Y 升序 -> z -> y -> x；u16 扩 u32 小端 FNV-1a64。
extern "C" std::uint64_t mc_store_hash(const mc_chunk_store* s) {
    constexpr std::uint64_t kFnvOffset = 0xcbf29ce484222325ULL;
    constexpr std::uint64_t kFnvPrime  = 0x100000001b3ULL;

    if (s == nullptr || s->grid == nullptr) {
        return kFnvOffset;
    }

    // Order resident chunks by coordinate regardless of how they were loaded.
    struct chunk_entry {
        int cx;
        int cz;
        const store_chunk* chunk;
    };
    std::array<chunk_entry, kMaxChunks> loaded;
    std::size_t count = 0;
    for (int cz = s->min_cz; cz < s->min_cz + s->nz; ++cz) {
        for (int cx = s->min_cx; cx < s->min_cx + s->nx; ++cx) {
            const int index = (cz - s->min_cz) * s->nx + (cx - s->min_cx);
            const store_chunk* chunk = s->grid[static_cast<std::size_t>(index)];
            if (chunk != nullptr) loaded[count++] = {cx, cz, chunk};
        }
    }
    for (const auto& bucket : s->lazy_chunks) {
        for (auto* node = bucket.load(std::memory_order_acquire); node; node = node->next) {
            loaded[count++] = {node->cx, node->cz, node->chunk};
        }
    }
    std::sort(loaded.begin(), loaded.begin() + count, [](const auto& left, const auto& right) {
        return left.cz < right.cz || (left.cz == right.cz && left.cx < right.cx);
    });

    std::uint64_t h = kFnvOffset;
    for (std::size_t i = 0; i < count; ++i) {
        for (const auto& section : loaded[i].chunk->sections) {
            const std::uint16_t* sec = section.load(std::memory_order_acquire);
            if (sec == nullptr) continue;
            for (int lz = 0; lz < 16; ++lz) {
                for (int ly = 0; ly < 16; ++ly) {
                    for (int lx = 0; lx < 16; ++lx) {
                        const auto index = static_cast<std::size_t>((ly * 16 + lz) * 16 + lx);
                        const auto state = std::atomic_ref<const std::uint16_t>(sec[index])
                                               .load(std::memory_order_relaxed);
                        h ^= state & 0xFFu;
                        h *= kFnvPrime;
                        h ^= state >> 8;
                        h *= kFnvPrime;
                        h *= kFnvPrime; // high bytes of the zero-extended u32
                        h *= kFnvPrime;
                    }
                }
            }
        }
    }
    return h;
}

// ------------------------------------------------------------------ crosscheck
// 与 world-layout-v1 的 64³ WorldView 逐块比对。
// 世界 y（0..63）对应存档 y = 世界 y - 64。
extern "C" int mc_store_crosscheck(const mc_chunk_store* s, struct mc_bridge* b,
                                   char* msg, unsigned long long n) {
    const std::uint32_t* blocks = world_blocks(b);
    if (s == nullptr || blocks == nullptr) {
        if (msg != nullptr && n > 0) {
            std::snprintf(msg, static_cast<std::size_t>(n), "store or world unavailable");
        }
        return 1;
    }

    constexpr int kDim = 64;
    std::uint64_t diff = 0;
    std::uint64_t total = 0;

    // 有差异时记录前 5 个坐标及双方取值（air 对 air 视为一致）。
    constexpr int kMaxSample = 5;
    int sample_n = 0;
    int sx[kMaxSample] = {0}, syv[kMaxSample] = {0}, sz[kMaxSample] = {0};
    std::uint32_t se[kMaxSample] = {0}, sg[kMaxSample] = {0};

    for (int wy = 0; wy < kDim; ++wy) {          // 世界 y 0..63
        const int sy = wy - 64;                  // 存档 y = 世界 y - 64（-64..-1）
        for (int z = 0; z < kDim; ++z) {
            for (int x = 0; x < kDim; ++x) {
                const std::uint32_t expect =
                    blocks[static_cast<std::size_t>(x) |
                           (static_cast<std::size_t>(z) << 6) |
                           (static_cast<std::size_t>(wy) << 12)];
                const std::uint32_t got = mc_store_get(s, x, sy, z);
                if (got != expect) {
                    if (sample_n < kMaxSample) {
                        sx[sample_n] = x;
                        syv[sample_n] = wy;
                        sz[sample_n] = z;
                        se[sample_n] = expect;
                        sg[sample_n] = got;
                        ++sample_n;
                    }
                    ++diff;
                }
                ++total;
            }
        }
    }

    if (msg != nullptr && n > 0) {
        int written = std::snprintf(msg, static_cast<std::size_t>(n),
                                    "diff=%llu total=%llu\n",
                                    static_cast<unsigned long long>(diff),
                                    static_cast<unsigned long long>(total));
        if (diff != 0 && written > 0 && static_cast<std::size_t>(written) < n) {
            for (int i = 0; i < sample_n; ++i) {
                const int w = std::snprintf(
                    msg + written, static_cast<std::size_t>(n) - static_cast<std::size_t>(written),
                    "  [%d] (x=%d,y=%d,z=%d) world=%u store=%u\n",
                    i, sx[i], syv[i], sz[i],
                    static_cast<unsigned>(se[i]), static_cast<unsigned>(sg[i]));
                if (w <= 0 || static_cast<std::size_t>(w) >= n - static_cast<std::size_t>(written)) {
                    break;
                }
                written += w;
            }
        }
    }
    return diff == 0 ? 0 : 1;
}

// ------------------------------------------------------------------ bench
extern "C" int mc_store_bench(const mc_chunk_store* s, char* msg,
                              unsigned long long n) {
    if (s == nullptr || s->grid == nullptr) {
        if (msg != nullptr && n > 0) {
            std::snprintf(msg, static_cast<std::size_t>(n), "store not loaded");
        }
        return 1;
    }

    const int span_x = s->nx * 16;
    const int span_z = s->nz * 16;
    const int base_x = s->min_cx * 16;
    const int base_z = s->min_cz * 16;
    const bool pow2_x = (span_x & (span_x - 1)) == 0;
    const bool pow2_z = (span_z & (span_z - 1)) == 0;
    const std::uint32_t mask_x = static_cast<std::uint32_t>(span_x - 1);
    const std::uint32_t mask_z = static_cast<std::uint32_t>(span_z - 1);

    constexpr std::size_t kOps = 1000000;
    // 预生成伪随机坐标（生成过程不计入计时）：x,z ∈ 装载范围，y ∈ [-64,63]。
    int* xs = new (std::nothrow) int[kOps];
    int* ys = new (std::nothrow) int[kOps];
    int* zs = new (std::nothrow) int[kOps];
    if (xs == nullptr || ys == nullptr || zs == nullptr) {
        delete[] xs;
        delete[] ys;
        delete[] zs;
        if (msg != nullptr && n > 0) {
            std::snprintf(msg, static_cast<std::size_t>(n), "out of memory");
        }
        return 1;
    }
    {
        std::uint64_t rng = 0x9E3779B97F4A7C15ULL;
        for (std::size_t i = 0; i < kOps; ++i) {
            rng ^= rng << 13;
            rng ^= rng >> 7;
            rng ^= rng << 17;
            const std::uint32_t rx = static_cast<std::uint32_t>(rng);
            const std::uint32_t rz = static_cast<std::uint32_t>(rng >> 32);
            xs[i] = base_x + static_cast<int>(pow2_x ? (rx & mask_x)
                                                     : (rx % static_cast<std::uint32_t>(span_x)));
            zs[i] = base_z + static_cast<int>(pow2_z ? (rz & mask_z)
                                                     : (rz % static_cast<std::uint32_t>(span_z)));
            ys[i] = -64 + static_cast<int>((rx >> 20) & 0x7FU);
        }
    }

    volatile std::uint32_t sink = 0;
    std::uint32_t acc = 0;
    long long best_ns = -1;
    constexpr int kReps = 5; // 取 5 次重复的最小值，滤除调度抖动（标准微基准做法）
    for (int rep = 0; rep < kReps; ++rep) {
        const auto t0 = std::chrono::steady_clock::now();
        for (std::size_t i = 0; i < kOps; ++i) {
            acc ^= store_get_impl(s, xs[i], ys[i], zs[i]);
        }
        const auto t1 = std::chrono::steady_clock::now();
        const long long d =
            std::chrono::duration_cast<std::chrono::nanoseconds>(t1 - t0).count();
        if (best_ns < 0 || d < best_ns) {
            best_ns = d;
        }
    }
    sink = acc;
    (void)sink;
    delete[] xs;
    delete[] ys;
    delete[] zs;

    const long long total_ns = (best_ns < 0) ? 0 : best_ns;
    const double ns_per_op =
        (kOps > 0) ? (static_cast<double>(total_ns) / static_cast<double>(kOps)) : 0.0;

    if (msg != nullptr && n > 0) {
        std::snprintf(msg, static_cast<std::size_t>(n),
                      "ops=%llu ns_per_op=%.2f total_ns=%lld\n",
                      static_cast<unsigned long long>(kOps), ns_per_op, total_ns);
    }
    return 0;
}

// ------------------------------------------------------------------ current
extern "C" void mc_store_set_current(mc_chunk_store* s) {
    g_store_current = s;
}

extern "C" mc_chunk_store* mc_store_current(void) {
    return tls_store_current != nullptr ? tls_store_current : g_store_current;
}

extern "C" void mc_store_set_thread_current(mc_chunk_store* s) {
    tls_store_current = s;
}

extern "C" int mc_store_dimension(const mc_chunk_store* s) {
    if (s == nullptr) return -1;
    if (s->dimension < 0 || s->dimension > 2) return -1;
    return s->dimension;
}

extern "C" int mc_store_worldgen_enabled(const mc_chunk_store* s) {
    return s != nullptr && s->worldgen_enabled ? 1 : 0;
}

extern "C" std::int64_t mc_store_worldgen_seed(const mc_chunk_store* s) {
    return s != nullptr ? s->worldgen_seed : mc::worldgen::kDefaultSeed;
}

extern "C" void mc_store_set_dimension(mc_chunk_store* s, int dim) {
    if (s == nullptr) return;
    if (dim < 0 || dim > 2) return;
    s->dimension = dim;
}

extern "C" void mc_store_register_dimension(int dim, mc_chunk_store* s) {
    if (dim < 0 || dim > 2) return;
    g_dimension_stores[dim] = s;
    if (s != nullptr) s->dimension = dim;
}

extern "C" mc_chunk_store* mc_store_dimension_store(int dim) {
    if (dim < 0 || dim > 2) return nullptr;
    return g_dimension_stores[dim];
}

// 模组方块持久化：运行时方块注册后由 regstate_runtime.cpp 调用（g_mutex 之外）。
extern "C" void mc_store_on_runtime_block_registered(const char* name) {
    mc_chunk_store* s = mc_store_current();
    if (s == nullptr || name == nullptr || name[0] == '\0') {
        return;
    }
    modblocks_apply_registered(s, name);
}

// R13：装载期未解析 palette 项计数（0 = 干净；>0 时写回必须拒绝，否则会不可逆丢块）
extern "C" std::uint64_t mc_store_palette_unresolved(const mc_chunk_store* s) {
    return (s == nullptr) ? 0 : s->saved_unresolved.load(std::memory_order_acquire);
}

mc::biomeoverrides::State* mc::biomeoverrides::state(const mc_chunk_store* store) noexcept {
    return store ? store->biome_overrides.get() : nullptr;
}

// Return the true origin of a loaded chunk without sampling any noise.
extern "C" int mc_store_chunk_source(const mc_chunk_store* s, int cx, int cz) {
    if (!s || !chunk_coord_valid(cx, cz)) return 0;
    const auto* ch = lookup_chunk(s, cx, cz);
    return ch == nullptr ? 0 : ch->generated_by_worldgen ? 2 : 1;
}

// /fillbiome：区块是否已装载/生成（lookup_chunk 非空；越界/未载入返回 0）。
extern "C" int mc_store_chunk_is_loaded(const mc_chunk_store* s, int cx, int cz) {
    if (s == nullptr || !chunk_coord_valid(cx, cz)) return 0;
    return lookup_chunk(s, cx, cz) != nullptr ? 1 : 0;
}

// P0：worldgen 生成区块的群系 cells（供 chunk_packet.cpp 的 0x2C 群系钩子）。
// 仅当该坐标是**本 store 中由 worldgen 生成的区块**时写 24×64 cells 并返回 1；
// 存档区块（generated_by_worldgen=false）、未装载/越界返回 0（调用方回退既有侧数据）。
// 线程模型：与 mc_store_get 相同（无锁读；生成区块发布用 release，lookup 用 acquire）。
extern "C" int mc_worldgen_store_chunk_biomes(const mc_chunk_store* s, int cx, int cz,
                                              std::uint8_t* out_24x64) {
    if (s == nullptr || out_24x64 == nullptr || !chunk_coord_valid(cx, cz)) return 0;
    const store_chunk* ch = lookup_chunk(s, cx, cz);
    if (ch == nullptr || !ch->generated_by_worldgen) return 0;
    mc::worldgen::chunk_biome_cells_dim(s->worldgen_seed, s->dimension, cx, cz, out_24x64);
    return 1;
}
