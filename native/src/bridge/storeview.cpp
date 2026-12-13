// ============================================================================
//  Store 视图镜像 v1（P7c）+ v2 段指针表（P8，A-3 整改）实现
//  契约：docs/contracts/store-view-v1.md / docs/contracts/store-view-v2.md（冻结）
//  接口：native/src/bridge/storeview.h（冻结，只读）
//
//  v1 形态（64 B 对齐的独立内存）：
//    +0   u64 magic   = 0x4D43535456495A31 ("MCSTVIZ1")
//    +8   u64 abi     = 1
//    +16  u64 chunks_x
//    +24  u64 chunks_z
//    +32  u64 chunk_table_off = 128
//    +40  u64 sections_off    = 128 + chunks*8
//    +48  u64 bytes
//    +56  u64 reserved
//    +64..127 保留
//    +128 chunk table：chunks_x*chunks_z × 8B（u32 cx, u32 cz），(cz 外层, cx 内层)
//    ...  sections：每区块 24 段 × 4096 × u16，段内 local=(ly*16+lz)*16+lx
//
//  未装载区块 / 未装载段由 mc_store_section_ptr 返回 nullptr，镜像保持清零即为 air。
//  P9b-2 起按段整段 memcpy（镜像与段内布局同为 local=(ly*16+lz)*16+lx），与逐格
//  mc_store_get 逐字节等价；段内语义（负坐标、空段、越界区块）由段指针查询保证。
// ============================================================================
#include "storeview.h"

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <vector>

#include "layout.h"
#include "store.h"

#if defined(_WIN32)
#  ifndef WIN32_LEAN_AND_MEAN
#    define WIN32_LEAN_AND_MEAN
#  endif
#  include <windows.h>
#else
#  include <sys/mman.h>
#endif

namespace {

constexpr std::uint64_t kMagic         = 0x4D43535456495A31ULL; // "MCSTVIZ1"
constexpr std::uint64_t kAbi           = 1ULL;
constexpr std::uint64_t kHeaderBytes   = 128ULL;
constexpr std::uint64_t kChunkTableOff = 128ULL;
constexpr std::uint64_t kTableEntry    = 8ULL;    // u32 cx + u32 cz
constexpr std::uint64_t kSections      = 24ULL;   // y -64..319 -> 24 段
constexpr std::uint64_t kBlocksPerSec  = 4096ULL; // 16×16×16
constexpr std::uint64_t kSectionBytes  = kBlocksPerSec * 2ULL;      // u16
constexpr std::uint64_t kChunkBytes    = kSections * kSectionBytes; // 24*4096*2
constexpr std::uint64_t kMaxChunks     = 4096ULL; // 与 store 装载上限一致

// v2 段指针表（契约 store-view-v2 §2）：不复制段内容，只存 store 内部段首地址。
constexpr std::uint64_t kPtrMagic      = 0x4D43535456495054ULL; // "MCSTVIPT"
constexpr std::uint64_t kPtrAbi        = 2ULL;
constexpr std::uint64_t kPtrEntryBytes = 8ULL; // 每段一个 u64 指针（0 = 未分配 = air）

// ---- R3（P0）：表级代际 / epoch 回收 --------------------------------------
// 槽位布局不变（仍是 8 B u64 指针），代际放在 v2 头的保留区 +64..127：
//   +56 u64 origin          chunk 原点（契约 store-view-v2，不变）
//   +64 u64 epoch           当前代际（0 = 旧视图 / 未启用代际协议 -> 读者走旧路径）
//   +72 u64 retired_pending 待回收段数（诊断镜像）
//   +80 u64 reader_slots    共享读者 epoch 槽位地址（进程 VA，0 = 无）
//   +88 u64 reader_capacity 槽位数
// 为什么不用每槽 16 B {ptr,gen}：那会把 16 区块指针区从 3,072 B 翻到 6,144 B 并
// 改变 MCLAYOUT VIEW 字节数（3,328 -> 6,400），破坏既有 5 道门禁逐字断言；表级
// epoch 的防护等价（指针变更必然伴随 epoch++），且允许导出的字节数保持 abi=2 契约。
constexpr std::uint64_t kHdrOriginOff     = 56ULL;
constexpr std::uint64_t kHdrEpochOff      = 64ULL;
constexpr std::uint64_t kHdrRetiredOff    = 72ULL;
constexpr std::uint64_t kHdrReadersOff    = 80ULL;
constexpr std::uint64_t kHdrReaderCapOff  = 88ULL;

// Java 读者不发布槽位时（当前单 tick 线程架构）的宽限：段退役后至少越过 2 个
// epoch（>= 2 个 tick 边界）才真正 free，覆盖"unload 在 tick 边界、Java 读在 tick 内"
// 的契约。未来多 Java tick 线程必须给每个 worker 发布 reader 槽位（见 QSBR 部分）。
constexpr std::uint64_t kJavaGraceEpochs = 2ULL;

// QSBR：共享读者 epoch 槽位。0 = 不活跃；否则 = 读者进入读区时发布的 epoch。
constexpr int kMaxReaders = 64;
alignas(64) std::atomic<std::uint64_t> g_reader_slots[kMaxReaders];
std::atomic<int> g_reader_next{0};
thread_local int t_reader_slot = -1;

// 全局代际（单调递增，恒 >= 1）：任何指针表结构变更（段分配/失效/视图重建）都 ++。
std::atomic<std::uint64_t> g_epoch{1};

// retire 列表：释放不立刻 delete[]，先进列表；epoch 越过宽限期且读者都离开后才 free。
std::mutex               g_retire_mu;
struct retired_seg {
    void*         ptr;
    std::uint64_t retire_epoch;
};
std::vector<retired_seg>   g_retired;
std::atomic<std::uint64_t> g_retired_pending{0};
std::atomic<std::uint64_t> g_retired_freed{0};

// v2 当前视图基址（由宿主在 build_ptr 成功后登记；nullptr = 未启用）。
// 仅单线程（宿主 tick 内）使用，无需原子。
void* g_ptr_view_base = nullptr;

std::uint64_t now_epoch() noexcept {
    return g_epoch.load(std::memory_order_acquire);
}

// 把当前全局 epoch 写进视图头（writer: release；读者 acquire 读）。
void publish_view_epoch(void* base, std::uint64_t epoch) noexcept {
    if (base == nullptr) {
        return;
    }
    auto* hdr = static_cast<std::uint64_t*>(base);
    if (hdr[0] != kPtrMagic || hdr[1] != kPtrAbi) {
        return;
    }
    std::atomic_ref<std::uint64_t>(hdr[8]).store(epoch, std::memory_order_release);
}

void flush_retired_locked() noexcept; // 定义在 alloc 工具之后

void set_error(mc_store_view_stats* out, const char* msg) {
    if (out != nullptr) {
        std::snprintf(out->error, sizeof(out->error), "%s", msg);
    }
}

// 分配一段 64 B 对齐、且已清零的独立内存；失败返回 nullptr。
void* alloc_zero(std::uint64_t bytes) {
#if defined(_WIN32)
    void* p = ::VirtualAlloc(nullptr, static_cast<SIZE_T>(bytes),
                             MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
    return p; // 新提交页恒为零
#else
    void* p = ::mmap(nullptr, static_cast<std::size_t>(bytes),
                     PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (p == MAP_FAILED) {
        return nullptr;
    }
    return p; // MAP_ANONYMOUS 恒为零
#endif
}

void alloc_free(void* p) {
    if (p == nullptr) {
        return;
    }
#if defined(_WIN32)
    ::VirtualFree(p, 0, MEM_RELEASE);
#else
    ::munmap(p, 0); // 本进程内仅用于失败回滚，长度忽略
#endif
}

// ---------------------------------------------------------------- R3：回收实现
bool no_active_reader_before(std::uint64_t epoch) noexcept {
    // true = 不存在"进入读区时发布的 epoch <= epoch"的活跃读者（即没有旧读者可能
    // 持有 retire_epoch 之前的指针）。
    for (int i = 0; i < kMaxReaders; ++i) {
        const std::uint64_t v = g_reader_slots[i].load(std::memory_order_acquire);
        if (v != 0ULL && v <= epoch) {
            return false;
        }
    }
    return true;
}

void sync_pending_to_view() noexcept {
    if (g_ptr_view_base == nullptr) {
        return;
    }
    auto* hdr = static_cast<std::uint64_t*>(g_ptr_view_base);
    if (hdr[0] != kPtrMagic || hdr[1] != kPtrAbi) {
        return;
    }
    std::atomic_ref<std::uint64_t>(hdr[9]).store(
        g_retired_pending.load(std::memory_order_relaxed), std::memory_order_release);
}

void flush_retired_locked() noexcept { // 调用方必须持有 g_retire_mu
    if (g_retired.empty()) {
        return;
    }
    const std::uint64_t e = now_epoch();
    const bool no_view = (g_ptr_view_base == nullptr); // 无 v2 视图 = 无 Java 读者
    std::size_t kept = 0;
    std::size_t freed = 0;
    for (std::size_t i = 0; i < g_retired.size(); ++i) {
        const retired_seg& r = g_retired[i];
        const bool ok = no_view ||
                        (e >= r.retire_epoch + kJavaGraceEpochs &&
                         no_active_reader_before(r.retire_epoch));
        if (ok) {
            delete[] static_cast<std::uint16_t*>(r.ptr);
            ++freed;
        } else {
            g_retired[kept++] = r;
        }
    }
    g_retired.resize(kept);
    g_retired_pending.store(static_cast<std::uint64_t>(kept), std::memory_order_relaxed);
    if (freed != 0) {
        g_retired_freed.fetch_add(freed, std::memory_order_relaxed);
    }
}

// 当前 v2 视图的指针槽数量（0 = 未启用 / 非 v2）。表只含 chunks*24 个 u64。
std::size_t view_slot_count(void* base) noexcept {
    if (base == nullptr) {
        return 0;
    }
    auto* hdr = static_cast<std::uint64_t*>(base);
    if (hdr[0] != kPtrMagic || hdr[1] != kPtrAbi) {
        return 0;
    }
    const std::uint64_t chunks_x = hdr[2];
    const std::uint64_t chunks_z = hdr[3];
    if (chunks_x == 0ULL || chunks_z == 0ULL || chunks_x * chunks_z > kMaxChunks) {
        return 0;
    }
    return static_cast<std::size_t>(chunks_x * chunks_z * kSections);
}

} // namespace

extern "C" void* mc_store_view_build(mc_chunk_store* s, int cx0, int cz0, int cx1, int cz1,
                                     mc_store_view_stats* out) {
    if (out != nullptr) {
        *out = mc_store_view_stats{};
    }
    if (s == nullptr) {
        set_error(out, "null store");
        return nullptr;
    }
    if (cx1 <= cx0 || cz1 <= cz0) {
        set_error(out, "invalid chunk range");
        return nullptr;
    }

    const std::int64_t nx = static_cast<std::int64_t>(cx1) - static_cast<std::int64_t>(cx0);
    const std::int64_t nz = static_cast<std::int64_t>(cz1) - static_cast<std::int64_t>(cz0);
    const std::uint64_t chunks =
        static_cast<std::uint64_t>(nx) * static_cast<std::uint64_t>(nz);
    if (chunks == 0ULL || chunks > kMaxChunks) {
        set_error(out, "chunk area exceeds 4096 limit");
        return nullptr;
    }

    const std::uint64_t sections_off  = kChunkTableOff + chunks * kTableEntry;
    const std::uint64_t payload_bytes = chunks * kChunkBytes;       // chunks*24*4096*2
    const std::uint64_t total_bytes   = sections_off + payload_bytes;

    void* base = alloc_zero(total_bytes);
    if (base == nullptr) {
        set_error(out, "out of memory");
        return nullptr;
    }
    if ((reinterpret_cast<std::uintptr_t>(base) & 63ULL) != 0ULL) {
        alloc_free(base);
        set_error(out, "mirror not 64B aligned");
        return nullptr;
    }

    auto* bytes = static_cast<std::uint8_t*>(base);

    // ---- 头（8 × u64）-------------------------------------------------------
    auto* hdr = reinterpret_cast<std::uint64_t*>(bytes);
    hdr[0] = kMagic;
    hdr[1] = kAbi;
    hdr[2] = static_cast<std::uint64_t>(nx); // chunks_x
    hdr[3] = static_cast<std::uint64_t>(nz); // chunks_z
    hdr[4] = kChunkTableOff;
    hdr[5] = sections_off;
    // 头字段 bytes 与 stats.bytes 统一为 payload（sections 区）大小，Java 按此做边界校验
    hdr[6] = payload_bytes;
    hdr[7] = 0ULL;        // reserved

    // ---- chunk table（cz 外层，cx 内层）-----------------------------------
    auto* table = reinterpret_cast<std::uint32_t*>(bytes + kChunkTableOff);
    for (std::int64_t czl = 0; czl < nz; ++czl) {
        for (std::int64_t cxl = 0; cxl < nx; ++cxl) {
            const std::uint64_t idx =
                static_cast<std::uint64_t>(czl) * static_cast<std::uint64_t>(nx) +
                static_cast<std::uint64_t>(cxl);
            table[idx * 2U + 0U] = static_cast<std::uint32_t>(cx0 + static_cast<int>(cxl));
            table[idx * 2U + 1U] = static_cast<std::uint32_t>(cz0 + static_cast<int>(czl));
        }
    }

    // ---- sections：按段 8 KB memcpy 摊平 -----------------------------------
    //  镜像与段内布局完全一致（local=(ly*16+lz)*16+lx），且镜像 section i 对应
    //  世界 y ∈ [i*16-64, i*16-64+15]，正是 store 的 sections[i]（(y+64)>>4 == i），
    //  故整段拷贝与逐格 mc_store_get 逐字节等价。
    //  未分配段（store 侧 nullptr = 全 air）不拷，镜像保持 alloc_zero 的清零即 air。
    auto* sec_u16 = reinterpret_cast<std::uint16_t*>(bytes + sections_off);
    for (std::int64_t czl = 0; czl < nz; ++czl) {
        const int cz = cz0 + static_cast<int>(czl);
        for (std::int64_t cxl = 0; cxl < nx; ++cxl) {
            const int cx = cx0 + static_cast<int>(cxl);
            const std::uint64_t chunk_index =
                static_cast<std::uint64_t>(czl) * static_cast<std::uint64_t>(nx) +
                static_cast<std::uint64_t>(cxl);
            std::uint16_t* chunk_base =
                sec_u16 + chunk_index * (kSections * kBlocksPerSec);

            for (std::uint64_t section = 0; section < kSections; ++section) {
                const std::uint16_t* src =
                    mc_store_section_ptr(s, cx, cz, static_cast<int>(section));
                if (src == nullptr) {
                    continue; // 未装载区块 / 未分配段 -> 保持清零（air）
                }
                std::memcpy(chunk_base + section * kBlocksPerSec, src,
                            static_cast<std::size_t>(kSectionBytes));
            }
        }
    }

    if (out != nullptr) {
        out->chunks = chunks;
        out->bytes  = payload_bytes;
        out->error[0] = '\0';
    }
    return base;
}

// ============================================================================
//  v2：段指针表（零副本，契约 store-view-v2）
//
//  形态（64 B 对齐的独立内存，头 128 B + chunk table + 指针区）：
//    +0   u64 magic   = 0x4D43535456495054 ("MCSTVIPT")
//    +8   u64 abi     = 2
//    +16  u64 chunks_x
//    +24  u64 chunks_z
//    +32  u64 chunk_table_off = 128
//    +40  u64 sections_off    = 128 + chunks*8
//    +48  u64 bytes            = chunks*24*8（指针区大小）
//    +56  u64 reserved         = 0
//    +64..127 保留
//    +128 chunk table：chunks × 8B（u32 cx, u32 cz），(cz 外层, cx 内层)
//    ...  sections：chunks × 24 × u64，值为 mc_store_section_ptr(...)；0 = 未分配 = air
//
//  与 v1 不同：段内数据不复制，Java 经指针直读 store 段（段内布局 local=(ly*16+lz)*16+lx）。
//  16 区块常驻 3,072 B（v1 为 3,145,728 B）。
// ============================================================================
extern "C" void* mc_store_view_build_ptr(mc_chunk_store* s, int cx0, int cz0, int cx1, int cz1,
                                          mc_store_view_stats* out) {
    if (out != nullptr) {
        *out = mc_store_view_stats{};
    }
    if (s == nullptr) {
        set_error(out, "null store");
        return nullptr;
    }
    if (cx1 <= cx0 || cz1 <= cz0) {
        set_error(out, "invalid chunk range");
        return nullptr;
    }

    const std::int64_t nx = static_cast<std::int64_t>(cx1) - static_cast<std::int64_t>(cx0);
    const std::int64_t nz = static_cast<std::int64_t>(cz1) - static_cast<std::int64_t>(cz0);
    const std::uint64_t chunks =
        static_cast<std::uint64_t>(nx) * static_cast<std::uint64_t>(nz);
    if (chunks == 0ULL || chunks > kMaxChunks) {
        set_error(out, "chunk area exceeds 4096 limit");
        return nullptr;
    }

    const std::uint64_t sections_off  = kChunkTableOff + chunks * kTableEntry;
    const std::uint64_t payload_bytes = chunks * kSections * kPtrEntryBytes; // chunks*24*8
    const std::uint64_t total_bytes   = sections_off + payload_bytes;

    void* base = alloc_zero(total_bytes);
    if (base == nullptr) {
        set_error(out, "out of memory");
        return nullptr;
    }
    if ((reinterpret_cast<std::uintptr_t>(base) & 63ULL) != 0ULL) {
        alloc_free(base);
        set_error(out, "pointer table not 64B aligned");
        return nullptr;
    }

    auto* bytes = static_cast<std::uint8_t*>(base);

    // ---- 头（8 × u64）-------------------------------------------------------
    auto* hdr = reinterpret_cast<std::uint64_t*>(bytes);
    hdr[0] = kPtrMagic;
    hdr[1] = kPtrAbi;
    hdr[2] = static_cast<std::uint64_t>(nx); // chunks_x
    hdr[3] = static_cast<std::uint64_t>(nz); // chunks_z
    hdr[4] = kChunkTableOff;
    hdr[5] = sections_off;
    // 头字段 bytes 与 stats.bytes 统一为指针区（sections 区）大小，Java 按此做边界校验
    hdr[6] = payload_bytes;
    // hdr[7]：chunk 原点（低 32 = cx0，高 32 = cz0），供 refresh_slot 做 O(1) 索引。
    // Java 不读该字段（契约 store-view-v2 只规定 magic/abi/chunks/offsets/bytes），故向后兼容。
    hdr[7] = (static_cast<std::uint64_t>(static_cast<std::uint32_t>(cx0))) |
             (static_cast<std::uint64_t>(static_cast<std::uint32_t>(cz0)) << 32);
    // R3（P0）：保留区放表级代际 / retire 诊断 / 共享读者槽位（见文件头说明）。
    hdr[8]  = now_epoch();                    // +64 epoch（非 0 -> 代际协议可用）
    hdr[9]  = 0ULL;                           // +72 retired_pending（诊断镜像）
    hdr[10] = static_cast<std::uint64_t>(
        reinterpret_cast<std::uintptr_t>(g_reader_slots)); // +80 读者槽位地址
    hdr[11] = static_cast<std::uint64_t>(kMaxReaders);     // +88 槽位数

    // ---- chunk table（cz 外层，cx 内层）-----------------------------------
    auto* table = reinterpret_cast<std::uint32_t*>(bytes + kChunkTableOff);
    for (std::int64_t czl = 0; czl < nz; ++czl) {
        for (std::int64_t cxl = 0; cxl < nx; ++cxl) {
            const std::uint64_t idx =
                static_cast<std::uint64_t>(czl) * static_cast<std::uint64_t>(nx) +
                static_cast<std::uint64_t>(cxl);
            table[idx * 2U + 0U] = static_cast<std::uint32_t>(cx0 + static_cast<int>(cxl));
            table[idx * 2U + 1U] = static_cast<std::uint32_t>(cz0 + static_cast<int>(czl));
        }
    }

    // ---- sections：直接登记 store 段首地址（0 = 未分配/越界 = air）---------
    auto* secs = reinterpret_cast<std::uint64_t*>(bytes + sections_off);
    for (std::int64_t czl = 0; czl < nz; ++czl) {
        const int cz = cz0 + static_cast<int>(czl);
        for (std::int64_t cxl = 0; cxl < nx; ++cxl) {
            const int cx = cx0 + static_cast<int>(cxl);
            const std::uint64_t chunk_index =
                static_cast<std::uint64_t>(czl) * static_cast<std::uint64_t>(nx) +
                static_cast<std::uint64_t>(cxl);
            std::uint64_t* chunk_secs = secs + chunk_index * kSections;

            for (std::uint64_t section = 0; section < kSections; ++section) {
                const std::uint16_t* ptr =
                    mc_store_section_ptr(s, cx, cz, static_cast<int>(section));
                chunk_secs[section] =
                    (ptr == nullptr)
                        ? 0ULL
                        : static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(ptr));
            }
        }
    }

    if (out != nullptr) {
        out->chunks = chunks;
        out->bytes  = payload_bytes;
        out->error[0] = '\0';
    }
    return base;
}

// ============================================================================
//  v2 指针表刷新（设计缺口修补：build 时快照无法包含之后按需分配的段）
//
//  store 的段是懒分配的（空段 = nullptr）。若 build_ptr 之后发生写，commit 会为该段
//  new[] 一块 8 KB 并把 ch->sections[section] 换掉，但指针表里的旧值仍是 0（或旧地址）
//  → Java 读己之写会读到 air。故 storeSet 每次 commit 后就地重填整张表：
//  表仅 chunks*24*8 B（16 区块 = 3,072 B），微秒级；原地写，不重新分配。
// ============================================================================
// ============================================================================
//  R3（P0）：视图登记 / 失效 / 代际
//
//  视图重建契约（B2）：新视图建立后，旧视图必须：清空全部指针槽（不释放段——段由
//  新视图继续引用）→ 推进 epoch → magic 置 0（让 mc_store_view_bytes()/refresh 变
//  空操作），随后重新登记 MCLAYOUT VIEW 条目（旧 base/bytes 必须被覆盖，不能留陈旧值）。
// ============================================================================

// 让一个 v2 视图失效（槽清 0 + epoch++ + magic=0）；不动段本身。
void detach_view(void* base) noexcept {
    if (base == nullptr) {
        return;
    }
    auto* hdr = static_cast<std::uint64_t*>(base);
    if (hdr[0] != kPtrMagic || hdr[1] != kPtrAbi) {
        return;
    }
    const std::size_t slots = view_slot_count(base);
    auto* secs = reinterpret_cast<std::uint64_t*>(
        static_cast<std::uint8_t*>(base) + static_cast<std::size_t>(hdr[5]));
    for (std::size_t i = 0; i < slots; ++i) {
        std::atomic_ref<std::uint64_t>(secs[i]).store(0ULL, std::memory_order_release);
    }
    // 先清指针、再推进代际：读者看到新 epoch 时必然也能看到已清零的槽位。
    const std::uint64_t e = g_epoch.fetch_add(1, std::memory_order_acq_rel) + 1;
    publish_view_epoch(base, e);
    std::atomic_ref<std::uint64_t>(hdr[0]).store(0ULL, std::memory_order_release); // magic=0
}

extern "C" void mc_store_view_set_current_ptr(void* base) {
    if (base == g_ptr_view_base) {
        if (base != nullptr) {
            mc_layout_reregister_after_rebuild(); // 幂等：视图未变也要保证清单新鲜
        }
        return;
    }
    detach_view(g_ptr_view_base);
    g_ptr_view_base = base;
    // 视图重建 -> 清单必须重注册（B2：旧 base/bytes 不能留在清单里）。
    mc_layout_reregister_after_rebuild();
}

// ============================================================================
//  B1：布局清单只读访问器（只读；不改变任何状态、不分配内存）
// ============================================================================
extern "C" void* mc_store_view_ptr(void) {
    return g_ptr_view_base;
}

extern "C" std::uint64_t mc_store_view_bytes(void) {
    if (g_ptr_view_base == nullptr) {
        return 0ULL;
    }
    const auto* hdr = static_cast<const std::uint64_t*>(g_ptr_view_base);
    if (hdr[0] != kPtrMagic || hdr[1] != kPtrAbi) {
        return 0ULL; // 非本模块发布的 v2 视图（或已释放）-> 大小未知
    }
    // v2 布局：头 128 B + chunk table（chunks*8）之后是指针区（chunks*24*8）。
    //   hdr[5] = sections_off = 头 + chunk table 的总字节
    //   hdr[6] = bytes        = 指针区字节
    const std::uint64_t head_and_table = hdr[5];
    const std::uint64_t payload        = hdr[6];
    if (head_and_table > (~static_cast<std::uint64_t>(0)) - payload) {
        return 0ULL; // 防御：头被破坏导致回绕
    }
    return head_and_table + payload;
}

extern "C" void mc_store_view_refresh_slot(mc_chunk_store* s, int cx, int cz, int section) {
    if (s == nullptr || g_ptr_view_base == nullptr) {
        return;
    }
    if (section < 0 || section >= 24) {
        return;
    }
    auto* hdr = static_cast<std::uint64_t*>(g_ptr_view_base);
    if (hdr[0] != kPtrMagic || hdr[1] != 2) {
        return;   // 非 v2 视图 -> 空操作
    }
    // O(1)：用头里的 chunk 原点直接算局部索引，不扫 chunk table。
    const std::uint64_t origin = hdr[7];
    const std::int64_t x0 = static_cast<std::int32_t>(static_cast<std::uint32_t>(origin & 0xFFFFFFFFull));
    const std::int64_t z0 = static_cast<std::int32_t>(static_cast<std::uint32_t>(origin >> 32));
    const std::int64_t chunks_x = static_cast<std::int64_t>(hdr[2]);
    const std::int64_t chunks_z = static_cast<std::int64_t>(hdr[3]);
    const std::int64_t cxl = static_cast<std::int64_t>(cx) - x0;
    const std::int64_t czl = static_cast<std::int64_t>(cz) - z0;
    if (cxl < 0 || cxl >= chunks_x || czl < 0 || czl >= chunks_z) {
        return;   // 不在本视图范围内
    }
    const std::uint64_t sections_off = hdr[5];
    const std::uint64_t idx =
        (static_cast<std::uint64_t>(czl) * static_cast<std::uint64_t>(chunks_x) +
         static_cast<std::uint64_t>(cxl)) * 24ull + static_cast<std::uint64_t>(section);
    auto* slots = reinterpret_cast<std::uint64_t*>(
        static_cast<std::uint8_t*>(g_ptr_view_base) + sections_off);
    const std::uint16_t* ptr = mc_store_section_ptr(s, cx, cz, section);
    const std::uint64_t next =
        (ptr == nullptr) ? 0ULL : static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(ptr));
    const std::uint64_t prev =
        std::atomic_ref<std::uint64_t>(slots[idx]).load(std::memory_order_acquire);
    if (prev == next) {
        return; // 指针未变：不是结构变更，不推进代际（避免每个写都让读者重试）
    }
    // 写者顺序：先发布新指针（release），再推进 epoch（release）。读者若在两次 epoch
    // 读之间看到指针变化 -> e1 != e2 -> 重试；若没看到 epoch 变化 -> 新指针本身是有效段
    // （段在 retire 前不会 free），读到的是"新指针 + 旧 epoch"仍安全。
    std::atomic_ref<std::uint64_t>(slots[idx]).store(next, std::memory_order_release);
    const std::uint64_t e = g_epoch.fetch_add(1, std::memory_order_acq_rel) + 1;
    publish_view_epoch(g_ptr_view_base, e);
}
extern "C" void mc_store_view_refresh_ptrs(mc_chunk_store* s) {
    if (s == nullptr || g_ptr_view_base == nullptr) {
        return;
    }
    auto* bytes = static_cast<std::uint8_t*>(g_ptr_view_base);
    auto* hdr   = reinterpret_cast<const std::uint64_t*>(bytes);
    if (hdr[0] != kPtrMagic || hdr[1] != kPtrAbi) {
        return; // 不是本模块发布的 v2 视图（或已被释放）-> 不碰
    }
    const std::uint64_t nx        = hdr[2];
    const std::uint64_t nz        = hdr[3];
    const std::uint64_t sec_off   = hdr[5];
    const std::uint64_t chunks    = nx * nz;
    if (nx == 0ULL || nz == 0ULL || chunks > kMaxChunks) {
        return;
    }

    // chunk table 里存着每个槽位的世界区块坐标 (cz 外层, cx 内层)，按它遍历即可，
    // 不必知道 build 时的 cx0/cz0。
    const auto* table = reinterpret_cast<const std::uint32_t*>(bytes + kChunkTableOff);
    auto* secs        = reinterpret_cast<std::uint64_t*>(bytes + sec_off);
    bool changed = false;
    for (std::uint64_t index = 0; index < chunks; ++index) {
        const int cx = static_cast<int>(table[index * 2U + 0U]);
        const int cz = static_cast<int>(table[index * 2U + 1U]);
        std::uint64_t* chunk_secs = secs + index * kSections;
        for (std::uint64_t section = 0; section < kSections; ++section) {
            const std::uint16_t* ptr =
                mc_store_section_ptr(s, cx, cz, static_cast<int>(section));
            const std::uint64_t next =
                (ptr == nullptr)
                    ? 0ULL
                    : static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(ptr));
            const std::uint64_t prev =
                std::atomic_ref<std::uint64_t>(chunk_secs[section]).load(std::memory_order_acquire);
            if (prev == next) {
                continue;
            }
            std::atomic_ref<std::uint64_t>(chunk_secs[section])
                .store(next, std::memory_order_release);
            changed = true;
        }
    }
    if (changed) {
        const std::uint64_t e = g_epoch.fetch_add(1, std::memory_order_acq_rel) + 1;
        publish_view_epoch(g_ptr_view_base, e);
    }
}
// ============================================================================
//  R3（P0）：代际 / QSBR 读者 / 释放前失效 / retire 回收 —— 外部 API
// ============================================================================
extern "C" void mc_store_view_epoch_bump(void) {
    const std::uint64_t e = g_epoch.fetch_add(1, std::memory_order_acq_rel) + 1;
    publish_view_epoch(g_ptr_view_base, e);
    mc_store_view_retire_flush(); // 越过宽限期的退役段在这里真正 free
}

extern "C" std::uint64_t mc_store_view_epoch(void) {
    return now_epoch();
}

extern "C" int mc_store_view_reader_enter(void) {
    if (t_reader_slot < 0) {
        const int idx = g_reader_next.fetch_add(1, std::memory_order_acq_rel);
        if (idx < 0 || idx >= kMaxReaders) {
            return -1;
        }
        t_reader_slot = idx;
    }
    g_reader_slots[t_reader_slot].store(now_epoch(), std::memory_order_release);
    return t_reader_slot;
}

extern "C" void mc_store_view_reader_leave(int slot) {
    if (slot < 0 || slot >= kMaxReaders) {
        return;
    }
    g_reader_slots[slot].store(0ULL, std::memory_order_release);
    mc_store_view_retire_flush(); // 最后一个旧读者离开后即可回收
}

extern "C" void mc_store_view_invalidate_all(mc_chunk_store* s) {
    // 单 store / 单视图 1:1（契约）；参数保留给未来多 store 过滤。
    (void)s;
    if (g_ptr_view_base == nullptr) {
        return;
    }
    auto* hdr = static_cast<std::uint64_t*>(g_ptr_view_base);
    if (hdr[0] != kPtrMagic || hdr[1] != kPtrAbi) {
        return; // v1 镜像 / 已失效视图：没有指针槽可失效
    }
    const std::size_t slots = view_slot_count(g_ptr_view_base);
    auto* secs = reinterpret_cast<std::uint64_t*>(
        static_cast<std::uint8_t*>(g_ptr_view_base) + static_cast<std::size_t>(hdr[5]));
    // 先清全部指针槽（release），再推进 epoch：读者看到新 epoch 时必能看到清零槽位，
    // 从而不可能把"新 epoch + 旧指针"配对使用。
    for (std::size_t i = 0; i < slots; ++i) {
        std::atomic_ref<std::uint64_t>(secs[i]).store(0ULL, std::memory_order_release);
    }
    const std::uint64_t e = g_epoch.fetch_add(1, std::memory_order_acq_rel) + 1;
    publish_view_epoch(g_ptr_view_base, e);
    sync_pending_to_view();
}

extern "C" void mc_store_view_retire_section(void* ptr) {
    if (ptr == nullptr) {
        return;
    }
    if (g_ptr_view_base == nullptr) {
        // 无 v2 视图 = 无 Java 读者：保持旧行为（立即释放，避免非挂载路径/bench-rounds 泄漏）。
        delete[] static_cast<std::uint16_t*>(ptr);
        g_retired_freed.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    {
        std::lock_guard<std::mutex> lk(g_retire_mu);
        try {
            g_retired.push_back(retired_seg{ptr, now_epoch()});
        } catch (...) {
            // OOM：宁可回收也不能让指针悬空（此时没有读者能再拿到它）。
            delete[] static_cast<std::uint16_t*>(ptr);
            g_retired_freed.fetch_add(1, std::memory_order_relaxed);
            return;
        }
        g_retired_pending.store(static_cast<std::uint64_t>(g_retired.size()),
                                std::memory_order_relaxed);
    }
    mc_store_view_retire_flush();
}

extern "C" void mc_store_view_retire_flush(void) {
    {
        std::lock_guard<std::mutex> lk(g_retire_mu);
        flush_retired_locked();
    }
    sync_pending_to_view();
}

extern "C" void mc_store_view_retire_flush_force(void) {
    std::size_t freed = 0;
    {
        std::lock_guard<std::mutex> lk(g_retire_mu);
        for (const retired_seg& r : g_retired) {
            delete[] static_cast<std::uint16_t*>(r.ptr);
            ++freed;
        }
        g_retired.clear();
        g_retired_pending.store(0ULL, std::memory_order_relaxed);
    }
    if (freed != 0) {
        g_retired_freed.fetch_add(freed, std::memory_order_relaxed);
    }
    sync_pending_to_view();
}

extern "C" std::uint64_t mc_store_view_retired_pending(void) {
    return g_retired_pending.load(std::memory_order_acquire);
}

extern "C" std::uint64_t mc_store_view_retired_freed(void) {
    return g_retired_freed.load(std::memory_order_acquire);
}

extern "C" void* mc_store_view_reader_slots(void) {
    return static_cast<void*>(g_reader_slots);
}

extern "C" std::uint32_t mc_store_view_reader_capacity(void) {
    return static_cast<std::uint32_t>(kMaxReaders);
}

// C++ 读者乐观读（与 Java StoreView 完全同一协议；供 C++ 读者 / 压力测试用）。
extern "C" int mc_store_view_get_u16(void* base, int x, int y, int z, std::uint16_t* out) {
    if (base == nullptr || out == nullptr) {
        return 0;
    }
    auto* hdr = static_cast<std::uint64_t*>(base);
    if (hdr[0] != kPtrMagic || hdr[1] != kPtrAbi) {
        return 0;
    }
    const int yr = y + 64;
    if (yr < 0 || yr >= static_cast<int>(kSections) * 16) {
        return 0;
    }
    const std::uint64_t origin = hdr[7];
    const std::int64_t x0 = static_cast<std::int32_t>(static_cast<std::uint32_t>(origin & 0xFFFFFFFFull));
    const std::int64_t z0 = static_cast<std::int32_t>(static_cast<std::uint32_t>(origin >> 32));
    const std::int64_t chunks_x = static_cast<std::int64_t>(hdr[2]);
    const std::int64_t chunks_z = static_cast<std::int64_t>(hdr[3]);
    const std::int64_t cxl = static_cast<std::int64_t>(x >> 4) - x0;
    const std::int64_t czl = static_cast<std::int64_t>(z >> 4) - z0;
    if (cxl < 0 || cxl >= chunks_x || czl < 0 || czl >= chunks_z) {
        return 0;
    }
    const std::uint64_t section = static_cast<std::uint64_t>(yr >> 4);
    const std::uint64_t idx =
        (static_cast<std::uint64_t>(czl) * static_cast<std::uint64_t>(chunks_x) +
         static_cast<std::uint64_t>(cxl)) * kSections + section;
    auto* secs = reinterpret_cast<std::uint64_t*>(
        static_cast<std::uint8_t*>(base) + static_cast<std::size_t>(hdr[5]));
    const std::size_t local = (static_cast<std::size_t>(yr & 15) * 16U +
                               static_cast<std::size_t>(z & 15)) * 16U +
                              static_cast<std::size_t>(x & 15);
    const std::size_t byte_off = local * sizeof(std::uint16_t);

    for (int attempt = 0; attempt < 16; ++attempt) {
        const std::uint64_t e1 =
            std::atomic_ref<std::uint64_t>(hdr[8]).load(std::memory_order_acquire);
        const std::uint64_t p =
            std::atomic_ref<std::uint64_t>(secs[idx]).load(std::memory_order_acquire);
        const std::uint64_t e2 =
            std::atomic_ref<std::uint64_t>(hdr[8]).load(std::memory_order_acquire);
        if (e1 != e2) {
            continue; // 读窗口里发生了结构变更 -> 重试
        }
        if (p == 0ULL) {
            *out = 0;
            return 1; // air
        }
        const auto* seg = reinterpret_cast<const std::uint8_t*>(
            static_cast<std::uintptr_t>(p));
        *out = *reinterpret_cast<const std::uint16_t*>(seg + byte_off);
        return 1;
    }
    return 0; // 重试耗尽（持续结构变更）：调用方按"暂不可用"处理
}
