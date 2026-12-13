// ============================================================================
//  区块池装载 v1（P3b-1）实现
//  契约：docs/contracts/chunk-pool-v1.md（冻结）
//
//  职责：
//    - mc_world_load：把 region 目录里 [0,4)×[0,4) 区块的段 Y∈[-4,-1)
//      解码进世界块（64×64×64）。装载前整池清零（air）。
//    - mc_world_hash：对 64³ 个 stateId 按 index = x|(z<<6)|(y<<12) 做
//      FNV-1a64（4 字节小端）。
//
//  解码复用 anvil.cpp 中追加的 anvil_visit_chunk（只读、不改变 probe 行为）。
// ============================================================================
#include "worldload.h"

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "anvil.h"
#include "threadpool.h"
#include "mcchajian/bridge/impl/bridge_impl.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "world.h"

// ---- anvil.cpp 追加的单区块解码遍历接口（非冻结；仅供本实现使用） ----------
// x/y/z 为“世界方块坐标”：x=cx*16+lx，y=(sectionY+4)*16+ly，z=cz*16+lz。
// block_index 为注册表方块下标；名字未命中时为 0xFFFFFFFF。
// keys/vals 为 palette 项 Properties 的键值数组（n_props 可为 0）。
typedef void (*anvil_block_visit_fn)(void* ctx,
                                     int x, int y, int z,
                                     std::uint32_t block_index,
                                     const char* const* keys,
                                     const char* const* vals,
                                     std::uint32_t n_props);

extern "C" int anvil_visit_chunk(const char* region_dir, int cx, int cz,
                                 anvil_block_visit_fn visit, void* ctx,
                                 mc_anvil_stats* out);

namespace {

using mcchajian::bridge::world::kBlockCount;
using mcchajian::bridge::world::kBlocksOff;
using mcchajian::bridge::world::kDim;

constexpr std::uint32_t kInvalidBlock = 0xFFFFFFFFU;

// ---- 规范化字符串池（P3c；契约 docs/contracts/blockstring-v1.md） -----------
//
// anvil_visit_chunk 的回调顺序**不保证**是 index 升序：section 在 NBT 列表里
// 的次序任意，且区块循环是 cz 外层、cx 内层。因此不能在装载时直接累乘哈希。
// 方案：装载时把每格的 canonical 字符串 intern 成 u32 id（去重池），装载后
// 再按 index 升序二次遍历 id 表 → 字符串 → FNV-1a64。
//
// 表放在 worldload.cpp 内的私有静态存储：不触碰 world-layout-v1 既有头，
// 也不改变桥区 total_bytes（宿主单桥单进程，静态区够用）。
//
// M1 线程安全（方案 B：细粒度锁）：并行装载时多个工作线程会同时 intern_id。
// 这里用一把 std::mutex 保护池的读改写；id 分配顺序可能与单线程不同，但
// **字符串差分哈希与 id 编号无关**（mc_world_string_hash 是 cell_ids[i] ->
// pool[id] -> 字符串逐字节哈希），因此 `--threads 1/4/8` 的 [strhash] 逐位相同。
// （先按推荐方案 B 落地以保证确定性；不需要按 chunk 顺序重排 id。）
struct strhash_store {
    std::vector<std::uint32_t>                     cell_ids; // 64^3，index 顺序
    std::vector<std::string>                       pool;     // id -> canonical
    std::unordered_map<std::string, std::uint32_t> intern;   // canonical -> id
    mc_bridge*                                     owner = nullptr;
    mutable std::mutex                             mtx;      // 保护 pool/intern

    static constexpr std::uint32_t kAirId = 0;

    void reset(mc_bridge* b) {
        std::lock_guard<std::mutex> lk(mtx);
        cell_ids.assign(static_cast<std::size_t>(kBlockCount), kAirId);
        pool.clear();
        intern.clear();
        owner = b;
        // id 0 固定为空气（未访问到的格子保持该值）。
        pool.emplace_back("minecraft:air");
        intern.emplace(pool.front(), kAirId);
    }

    std::uint32_t intern_id(const std::string& s) {
        std::lock_guard<std::mutex> lk(mtx);
        const auto it = intern.find(s);
        if (it != intern.end()) {
            return it->second;
        }
        const std::uint32_t id = static_cast<std::uint32_t>(pool.size());
        pool.push_back(s);
        intern.emplace(s, id);
        return id;
    }
};

strhash_store g_strhash;

// 由 palette 项构造 canonical 字符串：minecraft:<name>[k=v,...]（键 ASCII 升序）。
// 名字取注册表名（已是去 minecraft: 前缀的小写名），属性取 NBT Properties 原值。
// palette 名字未命中注册表（block_index 无效）按 air 处理，与装载语义一致。
std::string canonical_block(std::uint32_t block_index,
                            const char* const* keys,
                            const char* const* vals,
                            std::uint32_t n_props) {
    if (block_index == kInvalidBlock) {
        return "minecraft:air";
    }
    const char* name = mc_reg_block_name(block_index);
    if (name == nullptr || name[0] == '\0') {
        return "minecraft:air";
    }

    std::string s;
    s.reserve(64);
    s.append("minecraft:");
    s.append(name);
    if (n_props == 0 || keys == nullptr || vals == nullptr) {
        return s;
    }

    std::vector<std::pair<std::string, std::string>> props;
    props.reserve(n_props);
    for (std::uint32_t i = 0; i < n_props; ++i) {
        if (keys[i] == nullptr || vals[i] == nullptr) {
            continue;
        }
        props.emplace_back(std::string(keys[i]), std::string(vals[i]));
    }
    if (props.empty()) {
        return s;
    }
    std::stable_sort(props.begin(), props.end(),
                     [](const std::pair<std::string, std::string>& a,
                        const std::pair<std::string, std::string>& b) {
                         return std::strcmp(a.first.c_str(), b.first.c_str()) < 0;
                     });

    s.push_back('[');
    for (std::size_t i = 0; i < props.size(); ++i) {
        if (i != 0) {
            s.push_back(',');
        }
        s.append(props[i].first);
        s.push_back('=');
        s.append(props[i].second);
    }
    s.push_back(']');
    return s;
}

// 定位世界方块数组；失败返回 nullptr。
std::uint32_t* world_blocks(mc_bridge* b) noexcept {
    if (b == nullptr || b->base == nullptr || b->header == nullptr) {
        return nullptr;
    }
    const std::uint64_t off = b->header->reserved[0];
    if (off == 0) {
        return nullptr;
    }
    auto* wb = static_cast<unsigned char*>(b->base) + static_cast<std::size_t>(off);
    return reinterpret_cast<std::uint32_t*>(wb + static_cast<std::size_t>(kBlocksOff));
}

const std::uint32_t* world_blocks(const mc_bridge* b) noexcept {
    return world_blocks(const_cast<mc_bridge*>(b));
}

// ---- P9b-1：按 palette 项记忆化 -------------------------------------------
//
// anvil 对每个 section 已把 palette 解析成 pal[pi]（每项 = 方块下标 + 属性
// 键值数组），但逐格回调此前仍对**每一格**重复 mc_reg_state_of /
// mc_reg_block_default_state / canonical_block（后者每格 1 个 std::string +
// 2×props 个 std::string + stable_sort + intern 的 map 查找，≈ 6–10 次堆分配）。
// 同一 section 内、属于同一 palette 项的所有格子，其 (block_index, keys,
// vals, n_props) 完全相同，解析结果也必然相同 —— 故按 palette 项缓存即可，
// 内层循环退化为查表。
//
// 识别 palette 项：anvil 保证同一 section 内每项 keys/vals 指向 pal[pi] 内
// 稳定存储（本段不释放），故 (keys, vals, block_index, n_props) 四元组在
// **同一 section 内**唯一标识一个 palette 项；跨 section 时 pal 重新分配、
// 指针可能被复用，因此必须在段切换时使缓存失效。
//
// 段切换检测：anvil 的逐格三层循环固定从段内 (0,0,0) 开始（ly→lz→lx），
// 故每段**首个**回调坐标必为 (cx*16, (sectionY+4)*16, cz*16)，三轴均为 16
// 的倍数；段内其余格子至少一轴偏移 1..15，不可能三轴同时为 16 的倍数。
// 满足即代表进入新段 —— 仅靠指针四元组会因跨段地址复用而误命中，故以此
// 边界刷新 generations，保证缓存严格正确（不依赖内容哈希，无碰撞风险）。
struct pal_cache_entry {
    const char* const* keys   = nullptr;
    const char* const* vals   = nullptr;
    std::uint32_t block_index = 0;
    std::uint32_t n_props     = 0;
    std::uint32_t state       = 0;
    std::uint32_t canon_id    = 0;
    std::uint8_t  fallback    = 0; // 该 palette 项每格是否计一次 state 回退
    std::uint32_t gen         = 0; // 所属 section 代号（== load_ctx::pal_gen 才有效）
};

// 开放寻址哈希表容量（2 的幂）。palette 项通常远少于此；溢出时该项不入表、
// 退化为逐格重算（仍然正确，仅失去加速）。
constexpr std::size_t kPalCacheCap = 8192;

inline std::uint64_t pal_mix64(std::uint64_t x) noexcept {
    x ^= x >> 33;
    x *= 0xff51afd7ed558ccdULL;
    x ^= x >> 33;
    return x;
}

inline std::size_t pal_slot_of(const char* const* keys, const char* const* vals,
                               std::uint32_t block_index,
                               std::uint32_t n_props) noexcept {
    std::uint64_t h = static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(keys));
    h = h * 0x9E3779B97F4A7C15ULL +
        static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(vals));
    h ^= (static_cast<std::uint64_t>(block_index) << 32) | n_props;
    return static_cast<std::size_t>(pal_mix64(h)) & (kPalCacheCap - 1U);
}

struct load_ctx {
    std::uint32_t* blocks   = nullptr;
    std::uint32_t* cell_ids = nullptr; // 64^3 canonical 字符串 id（P3c）
    std::uint64_t  fallbacks = 0;

    // palette 项 → 已解析 stateId / canonical id 的段内缓存（P9b-1）。
    std::vector<pal_cache_entry> pal_slots; // 大小恒为 kPalCacheCap
    std::uint32_t                pal_gen = 0; // 每次进入新 section 自增
};

// 每个方块回调：过滤世界范围 → 属性转 state → 写入世界数组。
void visit_block(void* user, int x, int y, int z, std::uint32_t block_index,
                 const char* const* keys, const char* const* vals,
                 std::uint32_t n_props) {
    auto* ctx = static_cast<load_ctx*>(user);
    if (ctx == nullptr || ctx->blocks == nullptr) {
        return;
    }

    // 段切换：每段首格 (x,y,z) 三轴均为 16 的倍数（见上方说明）。
    if (((static_cast<unsigned>(x) | static_cast<unsigned>(y) |
          static_cast<unsigned>(z)) & 15U) == 0U) {
        ++ctx->pal_gen;
    }

    if (x < 0 || y < 0 || z < 0) {
        return;
    }
    const std::uint64_t ux = static_cast<std::uint64_t>(x);
    const std::uint64_t uy = static_cast<std::uint64_t>(y);
    const std::uint64_t uz = static_cast<std::uint64_t>(z);
    if (ux >= kDim || uy >= kDim || uz >= kDim) {
        return;
    }

    // 段内按 palette 项查缓存（四元组唯一标识一个 palette 项）。
    pal_cache_entry* hit = nullptr;
    std::size_t empty_slot = kPalCacheCap; // 无空槽时保持越界哨兵
    if (!ctx->pal_slots.empty()) {
        std::size_t s = pal_slot_of(keys, vals, block_index, n_props);
        for (std::size_t probe = 0; probe < kPalCacheCap; ++probe) {
            pal_cache_entry& e = ctx->pal_slots[s];
            if (e.gen != ctx->pal_gen) {
                empty_slot = s; // 本段首个空槽，可用于写入
                break;
            }
            if (e.keys == keys && e.vals == vals &&
                e.block_index == block_index && e.n_props == n_props) {
                hit = &e;
                break;
            }
            s = (s + 1U) & (kPalCacheCap - 1U);
        }
    }

    std::uint32_t state = 0;
    std::uint32_t canon_id = 0;
    std::uint8_t  fb = 0;

    if (hit != nullptr) {
        state    = hit->state;
        canon_id = hit->canon_id;
        fb       = hit->fallback;
    } else {
        // 未命中：按 palette 项解析一次（等价于原逐格逻辑）。
        if (block_index == kInvalidBlock) {
            // palette 名字未命中注册表：该方块按 air 处理，每格记一次回退。
            fb = 1;
        } else {
            state = mc_reg_state_of(block_index, keys, vals, n_props);
            const std::uint32_t def = mc_reg_block_default_state(block_index);
            // 非 air 方块解析出 0 视为失败：回退 defaultState 并计数。
            if (state == 0 && def != 0) {
                state = def;
                fb = 1;
            }
        }

        // 保留该 palette 项的 canonical 字符串 id（用于装载后按 index 升序哈希）。
        if (ctx->cell_ids != nullptr) {
            const std::string canon = canonical_block(block_index, keys, vals, n_props);
            canon_id = g_strhash.intern_id(canon);
        }

        if (empty_slot != kPalCacheCap) {
            pal_cache_entry& e = ctx->pal_slots[empty_slot];
            e.keys        = keys;
            e.vals        = vals;
            e.block_index = block_index;
            e.n_props     = n_props;
            e.state       = state;
            e.canon_id    = canon_id;
            e.fallback    = fb;
            e.gen         = ctx->pal_gen;
        }
    }

    ctx->fallbacks += fb;

    const std::uint64_t index = ux | (uz << 6) | (uy << 12);
    ctx->blocks[static_cast<std::size_t>(index)] = state;

    if (ctx->cell_ids != nullptr) {
        ctx->cell_ids[static_cast<std::size_t>(index)] = canon_id;
    }
}

void set_error(mc_world_stats* out, const char* msg) {
    if (out != nullptr) {
        std::snprintf(out->error, sizeof(out->error), "%s", msg);
    }
}

// ---- M1：并行装载的任务上下文 ------------------------------------------------
//  每个工作线程一份 load_ctx（独立 pal_slots / fallbacks / pal_gen），避免共享写；
//  目标世界数组按格天然隔离（一个格只属于一个 chunk），可安全并发写。
//  约定：index 按 cz 外层、cx 内层编码（与旧串行循环顺序一致）。
struct load_task {
    const char*                region_dir = nullptr;
    int                        area       = 0;
    std::vector<load_ctx>*     ctxs       = nullptr; // 每工作线程一份
    std::vector<mc_anvil_stats>* stats    = nullptr; // 每 chunk 一份（错误信息按序取）
    std::vector<int>*          rcs        = nullptr; // 每 chunk 一份
};

void load_one_chunk(void* user, int index) {
    auto* t = static_cast<load_task*>(user);
    if (t == nullptr || t->ctxs == nullptr || t->stats == nullptr || t->rcs == nullptr ||
        t->area <= 0) {
        return;
    }
    const int cx = index % t->area;
    const int cz = index / t->area;
    const int wi = mc_threadpool_worker_index();
    load_ctx& ctx = (*t->ctxs)[(wi >= 0) ? static_cast<std::size_t>(wi) : 0U];
    mc_anvil_stats& st = (*t->stats)[static_cast<std::size_t>(index)];
    try {
        (*t->rcs)[static_cast<std::size_t>(index)] =
            anvil_visit_chunk(t->region_dir, cx, cz, &visit_block, &ctx, &st);
    } catch (...) {
        // 线程池也会兜底吞异常；这里显式落一个失败码，避免"部分装载"被当成成功。
        (*t->rcs)[static_cast<std::size_t>(index)] = 1;
        std::snprintf(st.error, sizeof(st.error), "exception while loading chunk");
    }
}

} // namespace

// ------------------------------------------------------------------ mc_world_load
extern "C" int mc_world_load_area(mc_bridge* b, const char* region_dir, int area, mc_world_stats* out) {
    if (area <= 0) { area = 4; }
    // 注意：世界块只有 64³（=4×4 区块 × 64 高）。area>4 会多读区块文件，
    // 但落在世界块外的格会被 visit_block 丢弃，故对块数组无影响；保留该参数
    // 仅用于"按更大范围读 region"的探测场景，默认路径恒为 4。
    if (area > 64) { area = 64; }
    if (out != nullptr) {
        *out = mc_world_stats{};
    }
    if (b == nullptr || region_dir == nullptr) {
        set_error(out, "invalid argument");
        return 1;
    }
    std::uint32_t* blocks = world_blocks(b);
    if (blocks == nullptr) {
        set_error(out, "world block missing (reserved[0]=0)");
        return 1;
    }

    // 装载前整池清零（air），并重置字符串池（air 占 id 0）。
    std::memset(blocks, 0, static_cast<std::size_t>(kBlockCount) * sizeof(std::uint32_t));
    g_strhash.reset(b);

    // M1：并行装载。每工作线程独立 load_ctx（palette 记忆化缓存不跨线程共享），
    // 世界块按格隔离写。线程数=1 / 未启动线程池时 parallel_for 直接串行执行，
    // 与旧代码路径等价（[hash]/[strhash] 逐位一致由单测门禁保证）。
    const int total = area * area;
    const int nthreads = mc_threadpool_threads();
    const std::size_t ctx_count = (nthreads > 1) ? static_cast<std::size_t>(nthreads) : 1U;
    std::vector<load_ctx> ctxs(ctx_count);
    for (std::size_t i = 0; i < ctxs.size(); ++i) {
        ctxs[i].blocks   = blocks;
        ctxs[i].cell_ids = g_strhash.cell_ids.data();
        ctxs[i].pal_slots.assign(kPalCacheCap, pal_cache_entry{});
    }
    std::vector<mc_anvil_stats> stats(static_cast<std::size_t>(total));
    std::vector<int> rcs(static_cast<std::size_t>(total), 0);

    load_task task;
    task.region_dir = region_dir;
    task.area       = area;
    task.ctxs       = &ctxs;
    task.stats      = &stats;
    task.rcs        = &rcs;
    mc_threadpool_parallel_for(total, &load_one_chunk, &task);

    // 按 chunk 顺序汇总（与串行版一致：错误取第一个失败 chunk，统计为求和）。
    std::uint64_t chunks_loaded = 0;
    for (int index = 0; index < total; ++index) {
        const mc_anvil_stats& st = stats[static_cast<std::size_t>(index)];
        if (rcs[static_cast<std::size_t>(index)] != 0) {
            const int cx = index % area;
            const int cz = index / area;
            if (out != nullptr) {
                std::snprintf(out->error, sizeof(out->error), "%s (chunk %d,%d)",
                              st.error[0] != '\0' ? st.error : "chunk read failed",
                              cx, cz);
            }
            return rcs[static_cast<std::size_t>(index)];
        }
        if (st.chunks_read > 0) {
            ++chunks_loaded;
        }
    }
    std::uint64_t fallbacks = 0;
    for (std::size_t i = 0; i < ctxs.size(); ++i) {
        fallbacks += ctxs[i].fallbacks;
    }

    if (out != nullptr) {
        out->chunks_loaded   = chunks_loaded;
        out->blocks_written  = static_cast<std::uint64_t>(kBlockCount);
        out->state_fallbacks = fallbacks;
    }

    // EV_TICK.b 世界哈希缓存（P4b，events-v1 §1）：装载完成后把状态哈希写入
    // world 头 reserved0，并在 reserved1 写有效标记。world_init 会清零二者，
    // 故未装载世界时 begin_tick 读到的 EV_TICK.b 为 0。装载后失效重算即重新写此处。
    if (b->base != nullptr && b->header != nullptr && b->header->reserved[0] != 0) {
        auto* wh = reinterpret_cast<mcchajian::bridge::world::header*>(
            static_cast<unsigned char*>(b->base) +
            static_cast<std::size_t>(b->header->reserved[0]));
        wh->reserved0 = mc_world_hash(b);
        wh->reserved1 = 1ULL; // 与 bridge.cpp 的 kWorldHashValid 一致
    }
    return 0;
}

// ------------------------------------------------------------------ mc_world_hash
extern "C" std::uint64_t mc_world_hash(const mc_bridge* b) {
    constexpr std::uint64_t kFnvOffset = 0xcbf29ce484222325ULL;
    constexpr std::uint64_t kFnvPrime  = 0x100000001b3ULL;

    const std::uint32_t* blocks = world_blocks(b);
    if (blocks == nullptr) {
        return kFnvOffset;
    }

    std::uint64_t h = kFnvOffset;
    const std::size_t count = static_cast<std::size_t>(kBlockCount);
    for (std::size_t i = 0; i < count; ++i) {
        const std::uint32_t v = blocks[i];
        h ^= static_cast<std::uint64_t>(v & 0xFFU);
        h *= kFnvPrime;
        h ^= static_cast<std::uint64_t>((v >> 8) & 0xFFU);
        h *= kFnvPrime;
        h ^= static_cast<std::uint64_t>((v >> 16) & 0xFFU);
        h *= kFnvPrime;
        h ^= static_cast<std::uint64_t>((v >> 24) & 0xFFU);
        h *= kFnvPrime;
    }
    return h;
}

// ------------------------------------------------------- mc_world_string_hash
// 规范化字符串差分哈希（契约 docs/contracts/blockstring-v1.md §2）：
//   h = 0xcbf29ce484222325
//   for index 0..262143（index = x | (z<<6) | (y<<12)，x 最快、y 最慢）:
//       for byte b in utf8(canonical): h = (h ^ b) * 0x100000001b3
//       h = (h ^ 0x00) * 0x100000001b3      // 每方块追加 0x00 分隔
extern "C" std::uint64_t mc_world_string_hash(mc_bridge* b) {
    constexpr std::uint64_t kFnvOffset = 0xcbf29ce484222325ULL;
    constexpr std::uint64_t kFnvPrime  = 0x100000001b3ULL;

    // 未装载 / 桥不匹配 / 表未就绪：返回初值。
    if (b == nullptr || g_strhash.owner != b || g_strhash.pool.empty() ||
        g_strhash.cell_ids.size() != static_cast<std::size_t>(kBlockCount)) {
        return kFnvOffset;
    }

    std::uint64_t h = kFnvOffset;
    const std::size_t count = static_cast<std::size_t>(kBlockCount);
    for (std::size_t i = 0; i < count; ++i) {
        const std::uint32_t id = g_strhash.cell_ids[i];
        if (static_cast<std::size_t>(id) >= g_strhash.pool.size()) {
            continue; // 不应发生：防御
        }
        const std::string& s = g_strhash.pool[id];
        for (const char ch : s) {
            h ^= static_cast<std::uint64_t>(static_cast<unsigned char>(ch));
            h *= kFnvPrime;
        }
        // 每个方块字符串后追加 0x00（XOR 0 不改变值，保留乘法以符合契约）。
        h ^= 0ULL;
        h *= kFnvPrime;
    }
    return h;
}

// 兼容旧调用：固定 4x4（既有门禁与 P3c 基线依赖该默认）
extern "C" int mc_world_load(mc_bridge* b, const char* region_dir, mc_world_stats* out) {
    return mc_world_load_area(b, region_dir, 4, out);
}
