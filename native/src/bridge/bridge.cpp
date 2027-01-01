// ============================================================================
//  共享内存桥 —— ABI v1 实现（native/src/bridge）
//
//  内存布局（全部取自冻结契约 native/include/mcchajian/bridge/abi.h）：
//    base + 0    : mc_bridge_header（128 B，全 uint64）
//    base + 128  : 命令环 ring   （cmd_cap * 32 B）
//    base + ...  : 事件环 events （ev_cap  * 32 B，起始 64 B 对齐）
//
//  并发模型：多生产者 / 单消费者（P17 起）
//    - commands_pushed   ：Java 写（release）；本侧只读（acquire）
//    - commands_consumed ：本侧写（release）；Java 读（acquire）
//    - events_pushed     ：**多生产者**（宿主 tick 线程 + N5 连接线程）经
//                          “预留序号 -> 写记录 -> 有序发布”推进（release）；
//                          Java 只读（acquire），永远读到连续、完整的记录。
//    - events_reserved / events_ready：仅本进程使用（见 mc_bridge 句柄）。
//    - tick_index        ：单写者（宿主 tick 线程），Java 诊断读。
// ============================================================================
#include "mcchajian/bridge/abi.h"
#include "mcchajian/bridge/impl/bridge_impl.h"

#include "world.h"      // 世界块 v1 布局/初始化/提交（native/src/bridge 私有）
#include "worldload.h"  // mc_world_hash（P4b：EV_TICK.b 世界哈希缓存）
#include "layout.h"     // R3（B2）：destroy 后撤销清单条目

#include <atomic>
#include <cstring>
#include <new>

#ifdef _WIN32
#include <windows.h>
#else
#include <sys/mman.h>
#endif

namespace {

// 当前桥（P0 单桥单进程）；用原子指针以覆盖宿主登记与 JNI 读取分处不同线程的时序。
std::atomic<mc_bridge*> g_current{nullptr};

// 64 字节对齐的系统分配。VirtualAlloc / mmap 均返回页对齐内存（>= 64 B）。
void* os_alloc(std::size_t bytes) noexcept {
#ifdef _WIN32
    return ::VirtualAlloc(nullptr, bytes, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
#else
    void* p = ::mmap(nullptr, bytes, PROT_READ | PROT_WRITE,
                     MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (p == MAP_FAILED) {
        return nullptr;
    }
    return p;
#endif
}

void os_free(void* p, std::size_t bytes) noexcept {
    if (p == nullptr) {
        return;
    }
#ifdef _WIN32
    (void)bytes;
    ::VirtualFree(p, 0, MEM_RELEASE);
#else
    ::munmap(p, bytes);
#endif
}

// ---- 事件推送内核（契约 events-v1 §1/§2 / P17 多生产者）--------------------
//  内存布局仍是 Java 侧硬编码的 ABI v1：记录 32 B，events_pushed（偏移 24）是
//  Java 可见的“已完整写入”的连续水位，JSON 侧消费 [events_consumed, events_pushed)。
//  单生产者时“load + store”够用；N5 起连接线程经 mc_bridge_push_event 成为第二个
//  生产者，必须换成多生产者协议。这里把“写记录”和“发布水位”拆开：
//    1) 预留序号：对进程内 events_reserved 做 CAS 预留（一次可预留一段）。环满
//       （reserved - consumed >= capacity）时不预留、直接丢并累加 events_dropped；
//       这样不会留下“永远不可能发布”的空洞，也不会覆盖未消费记录。
//    2) 写记录：只写自己预留的槽，写完把 events_ready[seq & mask] = seq+1（release）。
//    3) 有序发布：从 events_pushed 起逐条看 ready == seq+1，连续地把 events_pushed
//       CAS 推进（release）。被更慢的生产者挡住的记录只是“暂缓发布”，绝不丢；
//       Java 因此永远读不到“type 来自 A、a/b 来自 B”的撕裂记录。
//  正常（不丢包）时没有任何等待：每个生产者只做一次预留 CAS + 少量发布 CAS。
void publish_ready_events(mc_bridge* b) noexcept {
    mc_bridge_header* h = b->header;
    const std::uint64_t mask = static_cast<std::uint64_t>(b->ev_capacity) - 1ULL;
    for (;;) {
        const std::uint64_t p = mcchajian::bridge::detail::load_acquire(h->events_pushed);
        // 从当前水位开始找“连续已写完”的最远位置（一条 CAS 推进一整段）。
        std::uint64_t m = p;
        while (b->events_ready[m & mask].load(std::memory_order_acquire) == m + 1ULL) {
            ++m;
        }
        if (m == p) {
            return; // 下一条还没写完：交给写它的生产者发布，本线程不必等
        }
        std::uint64_t expected = p;
        (void)std::atomic_ref<std::uint64_t>(h->events_pushed)
            .compare_exchange_weak(expected, m, std::memory_order_acq_rel,
                                   std::memory_order_acquire);
        // CAS 失败说明别的线程也在发布：重读水位继续（幂等，不会重复发布）。
    }
}

// 预留 [0, want) 个连续序号；返回实际预留数（0 = 环满）。base_out = 首个序号。
void reserve_events(mc_bridge* b, std::uint64_t want, std::uint64_t* base_out,
                    std::uint64_t* granted_out) noexcept {
    *base_out    = 0;
    *granted_out = 0;
    if (b == nullptr || b->header == nullptr || want == 0ULL) {
        return;
    }
    const std::uint64_t cap = static_cast<std::uint64_t>(b->ev_capacity);
    std::atomic<std::uint64_t>& reserved = b->events_reserved;
    for (;;) {
        const std::uint64_t r        = reserved.load(std::memory_order_acquire);
        const std::uint64_t consumed =
            mcchajian::bridge::detail::load_acquire(b->header->reserved[1]); // Java 写
        const std::uint64_t outstanding = (r >= consumed) ? (r - consumed) : 0ULL;
        if (outstanding >= cap) {
            return; // 环满：不预留（保持 reserved - consumed <= capacity 的不变式）
        }
        const std::uint64_t room = cap - outstanding;
        const std::uint64_t k    = (want < room) ? want : room;
        std::uint64_t expected   = r;
        if (reserved.compare_exchange_weak(expected, r + k, std::memory_order_acq_rel,
                                           std::memory_order_acquire)) {
            *base_out    = r;
            *granted_out = k;
            return;
        }
    }
}

void add_dropped(mc_bridge* b, std::uint64_t n) noexcept {
    if (b == nullptr || b->header == nullptr || n == 0ULL) {
        return;
    }
    // 多生产者并发加：必须原子 RMW（旧实现 load+store 会互相覆盖）。
    (void)std::atomic_ref<std::uint64_t>(b->header->reserved[2])
        .fetch_add(n, std::memory_order_relaxed);
}

void push_events_impl(mc_bridge* b, const mc_event* evs, std::size_t n,
                      std::uint64_t* sequence = nullptr) noexcept {
    if (b == nullptr || b->header == nullptr || evs == nullptr || n == 0 ||
        b->ev_capacity == 0 || b->events == nullptr || b->events_ready == nullptr) {
        return;
    }
    const std::uint64_t mask = static_cast<std::uint64_t>(b->ev_capacity) - 1ULL;
    std::size_t done = 0;
    while (done < n) {
        std::uint64_t base = 0;
        std::uint64_t granted = 0;
        reserve_events(b, static_cast<std::uint64_t>(n - done), &base, &granted);
        if (granted == 0ULL) {
            add_dropped(b, static_cast<std::uint64_t>(n - done)); // 环满：剩余丢弃
            return;
        }
        if (sequence && !done) *sequence = base + 1;
        for (std::uint64_t k = 0; k < granted; ++k) {
            const std::uint64_t seq = base + k;
            b->events[seq & mask] = evs[done + static_cast<std::size_t>(k)];
            b->events_ready[seq & mask].store(seq + 1ULL, std::memory_order_release);
        }
        done += static_cast<std::size_t>(granted);
        publish_ready_events(b);
    }
}

// ---- 世界块定位：bridge header reserved[0] = world_offset；0 表示无世界块 -----
unsigned char* world_block_ptr(mc_bridge* b) noexcept {
    if (b == nullptr || b->base == nullptr || b->header == nullptr) {
        return nullptr;
    }
    const std::uint64_t off = b->header->reserved[0];
    if (off == 0) {
        return nullptr;
    }
    return static_cast<unsigned char*>(b->base) + static_cast<std::size_t>(off);
}

// 世界哈希缓存有效标记：mc_world_load 成功时在 world 头 reserved0 存 mc_world_hash
// 结果、reserved1 存本标记；world_init 会把两者清零，故未装载世界时读到 0。
constexpr std::uint64_t kWorldHashValid = 1ULL;

// 取当前世界哈希低 64 位（未装载世界 -> 0）。
std::uint64_t world_hash_low64(mc_bridge* b) noexcept {
    unsigned char* wb = world_block_ptr(b);
    if (wb == nullptr) {
        return 0;
    }
    auto* wh = reinterpret_cast<mcchajian::bridge::world::header*>(wb);
    if (wh->magic != mcchajian::bridge::world::kMagic) {
        return 0;
    }
    if (wh->reserved1 != kWorldHashValid) {
        return 0; // 尚未成功装载
    }
    return wh->reserved0;
}

// 提交覆盖层前后：EV_BLOCK 需要携带“应用前的旧 state”（契约 events-v2 §2）。
// 因此在 commit_overlay 写 blocks 之前先采集本次将被实际应用的记录及其旧值，
// 提交后再逐条推送，reserved = 旧 state。
// 与 commit_overlay 的截断/越界过滤保持一致：只采集/推送真正写进 blocks 的记录。
constexpr std::uint64_t kEvBlock = 2ULL;

struct PreparedBlockEvent {
    std::uint64_t index;     // a = x | (z<<6) | (y<<12)
    std::uint64_t new_state; // b = 新 state
    std::uint64_t old_state; // reserved = 应用前旧 state
};

// 提交前采集：读取 blocks 中的旧值（此时尚未应用）。
// 同一批内若多次命中同一 index，后一条的旧值取前一条的新值，与 commit_overlay
// 的顺序写语义一致。
std::size_t collect_block_events(mc_bridge* b, PreparedBlockEvent* out,
                                 std::size_t cap) noexcept {
    using namespace mcchajian::bridge::world;
    using mcchajian::bridge::detail::load_acquire;
    using mcchajian::bridge::detail::load_relaxed;
    unsigned char* wb = world_block_ptr(b);
    if (wb == nullptr) {
        return 0;
    }
    auto* wh = reinterpret_cast<header*>(wb);
    if (wh->magic != kMagic || wh->abi != kAbi) {
        return 0; // 头未就绪/损坏：commit_overlay 也不会提交
    }
    const std::uint64_t pushed    = load_acquire(wh->overlay_pushed);
    const std::uint64_t committed = load_relaxed(wh->overlay_committed);
    if (pushed <= committed) {
        return 0;
    }
    std::uint64_t start = committed;
    if (pushed - committed > kOverlayCap) {
        start = pushed - kOverlayCap; // 与 commit_overlay 的防御截断一致
    }
    const std::uint64_t mask = kOverlayCap - 1ULL;
    const auto* records = reinterpret_cast<const overlay_record*>(
        wb + static_cast<std::size_t>(kOverlayOff));
    const auto* blocks = reinterpret_cast<const std::uint32_t*>(
        wb + static_cast<std::size_t>(kBlocksOff));
    const std::uint64_t dim_mask = kDim - 1ULL;
    std::size_t n = 0;
    for (std::uint64_t seq = start; seq < pushed && n < cap; ++seq) {
        const overlay_record& rec = records[static_cast<std::size_t>(seq & mask)];
        const std::uint64_t x = rec.x;
        const std::uint64_t y = rec.y;
        const std::uint64_t z = rec.z;
        if ((x | y | z) > dim_mask) {
            continue; // 越界记录 commit_overlay 未应用 -> 不采集/不推事件
        }
        const std::uint64_t index = x | (z << 6) | (y << 12);
        std::uint64_t old_state = blocks[static_cast<std::size_t>(index)];
        for (std::size_t k = 0; k < n; ++k) {
            if (out[k].index == index) { // 同批重复写：旧值取上一条的新值
                old_state = out[k].new_state;
            }
        }
        out[n].index     = index;
        out[n].new_state = rec.state;
        out[n].old_state = old_state;
        ++n;
    }
    return n;
}

// 提交后批量推 EV_BLOCK：a=index，b=新 state，reserved=应用前旧 state。
void push_block_events(mc_bridge* b, const PreparedBlockEvent* evs,
                       std::size_t count) noexcept {
    if (b == nullptr || evs == nullptr || count == 0) {
        return;
    }
    // 批量预留 + 有序发布：一次 RMW 预留整批，避免逐条抢水位。分 256 条一组，
    // 限制栈上事件缓冲（一次覆盖层提交最多 kOverlayCap 条）。
    mc_event batch[256];
    for (std::size_t off = 0; off < count; off += 256) {
        const std::size_t n = (count - off < 256) ? (count - off) : 256;
        for (std::size_t i = 0; i < n; ++i) {
            const PreparedBlockEvent& src = evs[off + i];
            batch[i].type     = kEvBlock;
            batch[i].a        = src.index;
            batch[i].b        = src.new_state;
            batch[i].reserved = src.old_state;
        }
        push_events_impl(b, batch, n);
    }
}

} // namespace

// ---------------------------------------------------------------- 生命周期
extern "C" mc_bridge* mc_bridge_create(std::size_t command_capacity,
                                       std::size_t event_capacity) {
    using namespace mcchajian::bridge::detail;

    const std::size_t cmd_cap = normalize_capacity(command_capacity);
    const std::size_t ev_cap  = normalize_capacity(event_capacity);

    // 布局 + 溢出保护（防止容量异常导致 total 回绕）。
    const std::size_t ring_offset = MC_BRIDGE_HEADER_BYTES;
    if (cmd_cap > (SIZE_MAX - ring_offset) / MC_BRIDGE_RECORD_BYTES) {
        return nullptr;
    }
    const std::size_t ring_bytes   = cmd_cap * MC_BRIDGE_RECORD_BYTES;
    const std::size_t event_offset = align_up(ring_offset + ring_bytes, kAlign64);
    if (ev_cap > (SIZE_MAX - event_offset) / MC_BRIDGE_RECORD_BYTES) {
        return nullptr;
    }
    const std::size_t event_bytes = ev_cap * MC_BRIDGE_RECORD_BYTES;

    // 世界块 v1：追加在事件环之后（同一块内存，64 B 对齐）。
    using mcchajian::bridge::world::kTotalBytes;
    const std::size_t world_offset = align_up(event_offset + event_bytes, kAlign64);
    if (kTotalBytes > SIZE_MAX - world_offset) {
        return nullptr;
    }
    const std::size_t total = world_offset + static_cast<std::size_t>(kTotalBytes);
    if (total == 0) {
        return nullptr;
    }

    void* base = os_alloc(total);
    if (base == nullptr) {
        return nullptr;
    }
    std::memset(base, 0, total); // VirtualAlloc/mmap 本就清零，显式再清一次

    auto* b = new (std::nothrow) mc_bridge();
    if (b == nullptr) {
        os_free(base, total);
        return nullptr;
    }

    b->base         = base;
    b->total_bytes  = total;
    b->cmd_capacity = cmd_cap;
    b->ev_capacity  = ev_cap;
    b->ring_offset  = ring_offset;
    b->event_offset = event_offset;

    // P17：多生产者事件环的进程内状态（不占共享内存，ABI v1 不变）：
    // events_ready[i] 记录“槽 i 里最新写入的序号 + 1”，用于按序发布 events_pushed。
    b->events_ready = new (std::nothrow) std::atomic<std::uint64_t>[ev_cap];
    if (b->events_ready == nullptr) {
        delete b;
        os_free(base, total);
        return nullptr;
    }
    for (std::size_t i = 0; i < ev_cap; ++i) {
        b->events_ready[i].store(0, std::memory_order_relaxed);
    }

    auto* bytes = static_cast<unsigned char*>(base);
    b->header = reinterpret_cast<mc_bridge_header*>(bytes);
    b->ring   = reinterpret_cast<mc_command*>(bytes + ring_offset);
    b->events = reinterpret_cast<mc_event*>(bytes + event_offset);

    mc_bridge_header* h = b->header;
    h->abi_version      = MC_BRIDGE_ABI_VERSION;
    h->total_bytes      = total;
    h->tick_index       = 0;
    h->events_pushed    = 0;
    h->commands_pushed  = 0;
    h->commands_consumed = 0;
    h->event_capacity   = ev_cap;
    h->event_offset     = event_offset;
    h->ring_capacity    = cmd_cap;
    h->ring_offset      = ring_offset;
    h->ring_record_size = MC_BRIDGE_RECORD_BYTES;
    h->heartbeat_us     = 0;
    // reserved[0]（偏移 96）= world_offset；0 表示无世界。契约 world-layout-v1 §1。
    h->reserved[0]      = static_cast<std::uint64_t>(world_offset);

    // 初始化世界块头 + 填充初始方块模式（world-layout-v1 §2）。
    mcchajian::bridge::world::world_init(b);

    // 便利：若尚无当前桥则自动登记，宿主仍可显式 set_current 覆盖。
    mc_bridge* expected = nullptr;
    (void)g_current.compare_exchange_strong(expected, b,
                                            std::memory_order_acq_rel,
                                            std::memory_order_relaxed);
    return b;
}

extern "C" void mc_bridge_destroy(mc_bridge* b) {
    if (b == nullptr) {
        return;
    }
    mc_bridge* expected = b;
    (void)g_current.compare_exchange_strong(expected, nullptr,
                                            std::memory_order_acq_rel,
                                            std::memory_order_relaxed);

    void*       base  = b->base;
    std::size_t total = b->total_bytes;
    delete[] b->events_ready; // P17：多生产者事件环的进程内 ready 标记
    b->events_ready = nullptr;
    delete b;
    os_free(base, total);
    // R3（B2）：区域已释放，清单不得继续持有陈旧 base/bytes（审查缺口）。
    // 内部会撤销 BRIDGE / WORLD / EVENTRING 并重发布。
    mc_layout_reregister_after_rebuild();
}

extern "C" void* mc_bridge_base(mc_bridge* b) {
    return (b != nullptr) ? b->base : nullptr;
}

extern "C" std::size_t mc_bridge_bytes(mc_bridge* b) {
    return (b != nullptr) ? b->total_bytes : 0;
}

// ---------------------------------------------------------------- 当前桥
extern "C" void mc_bridge_set_current(mc_bridge* b) {
    g_current.store(b, std::memory_order_release);
}

extern "C" mc_bridge* mc_bridge_current(void) {
    return g_current.load(std::memory_order_acquire);
}

// ---------------------------------------------------------------- tick 生命周期
extern "C" void mc_bridge_begin_tick(mc_bridge* b, std::uint64_t tick_index) {
    if (b == nullptr || b->header == nullptr) {
        return;
    }
    // 1) 先提交上一 tick 由 Java 写入的覆盖层（world-layout-v1 §2.2）；
    //    提交前采集每条实际应用记录的旧 state，提交后为每条推一条 EV_BLOCK
    //    （a=index，b=新 state，reserved=应用前旧 state；events-v2 §2）。
    PreparedBlockEvent pending[mcchajian::bridge::world::kOverlayCap];
    const std::size_t pending_count =
        collect_block_events(b, pending, mcchajian::bridge::world::kOverlayCap);
    mcchajian::bridge::world::commit_overlay(b);
    push_block_events(b, pending, pending_count);
    // tick_index 只被本进程写、无跨线程并发读者依赖 -> relaxed
    mcchajian::bridge::detail::store_relaxed(b->header->tick_index, tick_index);
    // 2) 再推 EV_TICK：a=tick，b=世界哈希低 64（未装载世界为 0）。
    {
        mc_event ev{};
        ev.type = MC_EV_TICK;
        ev.a    = tick_index;
        ev.b    = world_hash_low64(b);
        push_events_impl(b, &ev, 1);
    }
}

extern "C" std::uint64_t mc_bridge_push_tracked_event(mc_bridge* b, const mc_event* ev) {
    std::uint64_t sequence = 0;
    push_events_impl(b, ev, 1, &sequence);
    return sequence;
}

extern "C" void mc_bridge_push_event(mc_bridge* b, const mc_event* ev) {
    if (b == nullptr || b->header == nullptr || ev == nullptr || b->ev_capacity == 0) {
        return;
    }
    // 多生产者入口：连接线程（N5 破块/放块）与宿主 tick 线程可能并发调用。
    // 保留 reserved（EV_BLOCK / EV_BLOCK2 的「前值」语义靠它传递）。
    push_events_impl(b, ev, 1);
}

// ---------------------------------------------------------------- 命令消费
extern "C" std::size_t mc_bridge_drain_commands(mc_bridge* b,
                                                mc_command* out,
                                                std::size_t max) {
    if (b == nullptr || b->header == nullptr || out == nullptr ||
        max == 0 || b->cmd_capacity == 0) {
        return 0;
    }
    using namespace mcchajian::bridge::detail;

    // 生产者写 commands_pushed（release）-> 这里 acquire 读取，保证能看到完整记录
    const std::uint64_t pushed = load_acquire(b->header->commands_pushed);
    const std::uint64_t consumed = load_relaxed(b->header->commands_consumed);
    if (pushed <= consumed) {
        return 0;
    }

    const std::uint64_t avail = pushed - consumed;
    const std::size_t   mask  = b->cmd_capacity - 1;
    const std::size_t   n = (avail < static_cast<std::uint64_t>(max))
                                ? static_cast<std::size_t>(avail)
                                : max;

    for (std::size_t i = 0; i < n; ++i) {
        const std::size_t idx = static_cast<std::size_t>(consumed + i) & mask;
        out[i] = b->ring[idx];
    }

    // 消费位点 release 发布，Java 侧 acquire 看到后可复用这些槽位
    store_release(b->header->commands_consumed, consumed + n);
    return n;
}

// ---------------------------------------------------------------- 内部：命令提交
namespace mcchajian::bridge::detail {

std::size_t normalize_capacity(std::size_t requested) noexcept {
    if (requested <= 1) {
        return 1;
    }
    std::size_t p = 1;
    while (p < requested) {
        const std::size_t next = p << 1;
        if (next == 0) { // 溢出保护：保持当前已是 2 的幂的最大值
            break;
        }
        p = next;
    }
    return p;
}

std::int64_t submit_command(mc_bridge* b,
                            std::uint64_t op,
                            std::uint64_t a,
                            std::uint64_t b2) noexcept {
    if (b == nullptr || b->header == nullptr || b->cmd_capacity == 0) {
        return -1;
    }
    // 本函数运行在 Java tick 生产者线程：commands_pushed 是"自己写"的计数器
    const std::uint64_t pushed = load_relaxed(b->header->commands_pushed);
    const std::uint64_t consumed = load_acquire(b->header->commands_consumed);

    if (pushed - consumed >= static_cast<std::uint64_t>(b->cmd_capacity)) {
        return -1; // 环满：背压，不阻塞、不覆盖
    }

    const std::size_t mask = b->cmd_capacity - 1;
    const std::size_t idx  = static_cast<std::size_t>(pushed) & mask;
    mc_command& slot = b->ring[idx];
    slot.op  = op;
    slot.a   = a;
    slot.b   = b2;
    slot.seq = pushed;

    // 发布：写完整记录后 commands_pushed = seq + 1（release）
    store_release(b->header->commands_pushed, pushed + 1);
    return static_cast<std::int64_t>(pushed);
}

// ---- P17：对外暴露的多生产者事件推送（定义在匿名命名空间内核之上）----------
void push_events(mc_bridge* b, const mc_event* evs, std::size_t n) noexcept {
    push_events_impl(b, evs, n);
}

bool event_ring_full(mc_bridge* b) noexcept {
    if (b == nullptr || b->header == nullptr || b->ev_capacity == 0) {
        return true;
    }
    const std::uint64_t reserved = b->events_reserved.load(std::memory_order_acquire);
    const std::uint64_t consumed = load_acquire(b->header->reserved[1]);
    const std::uint64_t outstanding = (reserved >= consumed) ? (reserved - consumed) : 0ULL;
    return outstanding >= static_cast<std::uint64_t>(b->ev_capacity);
}

void add_event_dropped(mc_bridge* b, std::uint64_t n) noexcept {
    add_dropped(b, n);
}

} // namespace mcchajian::bridge::detail
