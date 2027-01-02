// ============================================================================
//  方块更新传播 + 方块刻引擎实现（G1）
//  规格/设计边界见 blockupdates.h 顶部注释。
// ============================================================================
#include "blockupdates.h"
#include "blockupdates_internal.h"
#include "wire_replay.h"

#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <utility>

#include "store.h"                  // 规则钩子的世界读取（与 iface 同一个 store）
#include "mcchajian/registry/api.h" // 方块注册表（torch 识别 / SOLID 支撑判定）

namespace {

// ---------------------------------------------------------------------------
// 常量
// ---------------------------------------------------------------------------
constexpr uint32_t kRecursionLimit = MC_WORLD_UPDATES_RECURSION_LIMIT;
constexpr uint32_t kMaxCapacity = 1u << 18;      // 队列/延迟堆容量上限
constexpr uint32_t kInitialVisitSlots = 1024u;   // 递归访问计数表初始槽位（2 的幂）
constexpr uint32_t kMaxVisitSlots = 1u << 22;    // 访问计数表上限（防失控增长）

constexpr uint8_t kSlotEmpty = 0;
constexpr uint8_t kSlotUsed = 1;
constexpr uint8_t kSlotTomb = 2;

// ---------------------------------------------------------------------------
// 内部结构
// ---------------------------------------------------------------------------
// 待更新队列条目（按登记顺序 FIFO）。
struct PendingEntry {
    int32_t x;
    int32_t y;
    int32_t z;
    uint32_t cause_old;  // 触发本次更新的源方块旧状态
    uint32_t cause_new;  // 触发本次更新的源方块新状态
    uint32_t kind;       // 0 = 邻居更新；其他值保留给上层
};

// 待更新坐标去重表槽位（开放寻址 + 墓碑）。
struct SetSlot {
    int32_t x;
    int32_t y;
    int32_t z;
    uint8_t state;    // kSlotEmpty / kSlotUsed / kSlotTomb
    uint8_t pad[3];   // 显式填充，避免结构体隐式填充差异（无功能作用）
};

// 延迟刻最小堆条目：按 (due, seq) 排序，seq 保证相同 due 时按登记顺序，确定性。
struct SchedEntry {
    int64_t due;
    uint64_t seq;
    int32_t x;
    int32_t y;
    int32_t z;
    uint32_t kind;
    uint32_t prev, next;  // 同桶链：槽号 + 1，0 为空
};

// 递归保护：每个 tick 里每个坐标已处理次数。epoch 变化即视为空槽，免清零。
struct VisitSlot {
    int32_t x;
    int32_t y;
    int32_t z;
    uint32_t epoch;
    uint32_t count;
};

// ---------------------------------------------------------------------------
// 模块状态（单线程）
// ---------------------------------------------------------------------------
struct EngineState {
    bool ready;
    bool dedup_wire;

    // FIFO 环形队列
    uint32_t capacity;
    uint32_t mask;
    PendingEntry* queue;
    uint32_t head;  // 读取位置（单调递增，回绕后减法仍得到正确长度）
    uint32_t tail;  // 写入位置

    // 去重表
    SetSlot* set;
    uint32_t set_size;
    uint32_t set_mask;
    uint32_t set_used;
    uint32_t set_tomb;

    // 延迟刻最小堆
    // 记录地址固定，堆只交换槽号。未使用的堆尾正好是空闲槽栈。
    SchedEntry* scheduled;
    uint32_t* heap;
    uint32_t* schedule_heads;
    bool dispatching_scheduled;
    uint32_t heap_len;
    uint32_t heap_cap;

    // 递归访问计数表
    VisitSlot* visits;
    uint32_t visit_size;
    uint32_t visit_mask;
    uint32_t visit_used;
    uint32_t visit_gen;
    bool visit_exhausted;

    // tick 基准与序号
    uint64_t last_tick;
    bool has_tick;
    bool in_tick;  // 是否正处于 tick 处理中（schedule 的 "下一 tick" 基准用）
    uint64_t seq;

    mc_update_rule rules[MC_WORLD_UPDATES_MAX_RULES];
    void* rule_ctxs[MC_WORLD_UPDATES_MAX_RULES];
    uint32_t rule_count;

    mc_world_update_stats stats;
};

EngineState g{};

// ---------------------------------------------------------------------------
// 小工具
// ---------------------------------------------------------------------------
bool is_pow2(uint32_t v) { return v != 0u && (v & (v - 1u)) == 0u; }

uint32_t mix32(uint32_t h, uint32_t v) {
    h += v * 0x9E3779B9u;
    h ^= h >> 16;
    h *= 0x85EBCA6Bu;
    h ^= h >> 13;
    h *= 0xC2B2AE35u;
    h ^= h >> 16;
    return h;
}

uint32_t hash_coord(int32_t x, int32_t y, int32_t z) {
    uint32_t h = 0x811C9DC5u;
    h = mix32(h, static_cast<uint32_t>(x));
    h = mix32(h, static_cast<uint32_t>(y));
    h = mix32(h, static_cast<uint32_t>(z));
    return h;
}

uint32_t queue_len() { return g.tail - g.head; }  // 无符号回绕下仍等于真实长度

// 把 tick_index 安全收敛到 int64（与延迟刻 due 比较用）。
int64_t clamp_tick(uint64_t tick_index) {
    const uint64_t limit = static_cast<uint64_t>(std::numeric_limits<int64_t>::max());
    if (tick_index > limit) return std::numeric_limits<int64_t>::max();
    return static_cast<int64_t>(tick_index);
}

// ---------------------------------------------------------------------------
// 去重表（开放寻址 + 墓碑；load 超过 3/4 时从队列重建）
// ---------------------------------------------------------------------------
// 返回 1 = 插入成功，0 = 已存在（去重），-1 = 无空槽（调用方按队满处理）。
int set_insert(int32_t x, int32_t y, int32_t z) {
    uint32_t idx = hash_coord(x, y, z) & g.set_mask;
    uint32_t tomb = UINT32_MAX;
    for (uint32_t probe = 0; probe < g.set_size; ++probe) {
        SetSlot& s = g.set[idx];
        if (s.state == kSlotEmpty) {
            const uint32_t dst = (tomb == UINT32_MAX) ? idx : tomb;
            SetSlot& d = g.set[dst];
            if (d.state == kSlotTomb) --g.set_tomb;
            d.x = x;
            d.y = y;
            d.z = z;
            d.state = kSlotUsed;
            ++g.set_used;
            return 1;
        }
        if (s.state == kSlotTomb) {
            if (tomb == UINT32_MAX) tomb = idx;
        } else if (s.x == x && s.y == y && s.z == z) {
            return 0;  // 已存在（去重）
        }
        idx = (idx + 1u) & g.set_mask;
    }
    if (tomb != UINT32_MAX) {
        SetSlot& d = g.set[tomb];
        d.x = x;
        d.y = y;
        d.z = z;
        d.state = kSlotUsed;
        --g.set_tomb;
        ++g.set_used;
        return 1;
    }
    // 理论上不可达：set_size = max(8, 2*capacity) 且队列长度 <= capacity，
    // 重建后 load <= 0.5，总有空槽。保守返回 -1，由调用方计入 dropped。
    return -1;
}

bool set_contains(int32_t x, int32_t y, int32_t z) {
    uint32_t idx = hash_coord(x, y, z) & g.set_mask;
    for (uint32_t probe = 0; probe < g.set_size; ++probe) {
        const SetSlot& s = g.set[idx];
        if (s.state == kSlotEmpty) return false;
        if (s.state == kSlotUsed && s.x == x && s.y == y && s.z == z) return true;
        idx = (idx + 1u) & g.set_mask;
    }
    return false;
}

void set_remove(int32_t x, int32_t y, int32_t z) {
    uint32_t idx = hash_coord(x, y, z) & g.set_mask;
    for (uint32_t probe = 0; probe < g.set_size; ++probe) {
        SetSlot& s = g.set[idx];
        if (s.state == kSlotEmpty) return;
        if (s.state == kSlotUsed && s.x == x && s.y == y && s.z == z) {
            s.state = kSlotTomb;
            --g.set_used;
            ++g.set_tomb;
            return;
        }
        idx = (idx + 1u) & g.set_mask;
    }
}

void set_rebuild_from_queue() {
    std::memset(g.set, 0, static_cast<size_t>(g.set_size) * sizeof(SetSlot));
    g.set_used = 0;
    g.set_tomb = 0;
    const uint32_t len = queue_len();
    for (uint32_t i = 0; i < len; ++i) {
        const PendingEntry& e = g.queue[(g.head + i) & g.mask];
        (void)set_insert(e.x, e.y, e.z);  // 队列内坐标唯一，必成功
    }
}

// ---------------------------------------------------------------------------
// 待更新队列
// ---------------------------------------------------------------------------
enum class EnqueueResult { kEnqueued, kDuplicate, kFull };

EnqueueResult enqueue_pending(int32_t x, int32_t y, int32_t z, uint32_t cause_old,
                              uint32_t cause_new, uint32_t kind) {
    // 常规入队由 set_insert 一次探测完成去重；满队仍须区分重复与丢弃。
    if (queue_len() >= g.capacity) {
        return set_contains(x, y, z) ? EnqueueResult::kDuplicate : EnqueueResult::kFull;
    }
    // 插入前控制负载：used + tomb + 1 <= 3/4 * size；不满足则重建。
    const uint64_t load = static_cast<uint64_t>(g.set_used) + g.set_tomb + 1u;
    if (load * 4u > static_cast<uint64_t>(g.set_size) * 3u) {
        if (set_contains(x, y, z)) return EnqueueResult::kDuplicate;
        set_rebuild_from_queue();
    }
    const int inserted = set_insert(x, y, z);
    if (inserted == 0) return EnqueueResult::kDuplicate;
    if (inserted < 0) return EnqueueResult::kFull;  // 防御：去重表异常满
    PendingEntry& e = g.queue[g.tail & g.mask];
    e.x = x;
    e.y = y;
    e.z = z;
    e.cause_old = cause_old;
    e.cause_new = cause_new;
    e.kind = kind;
    ++g.tail;
    ++g.stats.notified;
    return EnqueueResult::kEnqueued;
}

// 登记单个邻居（坐标做 int64 边界检查，避免 x±1 的 int32 溢出 UB）。
// 返回 1 = 新登记，0 = 重复/越界/未变化，-1 = 队满（已计 dropped）。
int enqueue_neighbor(int64_t nx, int64_t ny, int64_t nz, uint32_t cause_old,
                     uint32_t cause_new, uint32_t kind) {
    if (nx < std::numeric_limits<int32_t>::min() ||
        nx > std::numeric_limits<int32_t>::max() ||
        ny < std::numeric_limits<int32_t>::min() ||
        ny > std::numeric_limits<int32_t>::max() ||
        nz < std::numeric_limits<int32_t>::min() ||
        nz > std::numeric_limits<int32_t>::max()) {
        return 0;
    }
    switch (enqueue_pending(static_cast<int32_t>(nx), static_cast<int32_t>(ny),
                            static_cast<int32_t>(nz), cause_old, cause_new, kind)) {
        case EnqueueResult::kEnqueued:
            return 1;
        case EnqueueResult::kFull:
            ++g.stats.dropped;
            return -1;
        case EnqueueResult::kDuplicate:
        default:
            return 0;
    }
}

// 登记 (x,y,z) 的 6 邻居；返回新登记数。
int enqueue_neighbors(int32_t x, int32_t y, int32_t z, uint32_t cause_old,
                      uint32_t cause_new, uint32_t kind) {
    int count = 0;
    const int64_t bx = x;
    const int64_t by = y;
    const int64_t bz = z;
    // 固定顺序 +x,-x,+y,-y,+z,-z（确定性）。
    const int64_t dxs[6] = {1, -1, 0, 0, 0, 0};
    const int64_t dys[6] = {0, 0, 1, -1, 0, 0};
    const int64_t dzs[6] = {0, 0, 0, 0, 1, -1};
    for (int i = 0; i < 6; ++i) {
        const int r = enqueue_neighbor(bx + dxs[i], by + dys[i], bz + dzs[i],
                                       cause_old, cause_new, kind);
        if (r > 0) ++count;
    }
    return count;
}

// ---------------------------------------------------------------------------
// 延迟刻最小堆
// ---------------------------------------------------------------------------
uint32_t sched_bucket(int32_t x, int32_t y, int32_t z, uint32_t kind) {
    return mix32(hash_coord(x, y, z), kind) & g.mask;
}

bool sched_less(uint32_t ai, uint32_t bi) {
    const SchedEntry& a = g.scheduled[ai];
    const SchedEntry& b = g.scheduled[bi];
    if (a.due != b.due) return a.due < b.due;
    return a.seq < b.seq;
}

void sched_sift_up(uint32_t i) {
    while (i > 0u) {
        const uint32_t parent = (i - 1u) / 2u;
        if (!sched_less(g.heap[i], g.heap[parent])) break;
        std::swap(g.heap[i], g.heap[parent]);
        i = parent;
    }
}

void sched_sift_down(uint32_t i) {
    for (;;) {
        const uint32_t left = i * 2u + 1u;
        const uint32_t right = left + 1u;
        uint32_t best = i;
        if (left < g.heap_len && sched_less(g.heap[left], g.heap[best])) best = left;
        if (right < g.heap_len && sched_less(g.heap[right], g.heap[best])) best = right;
        if (best == i) break;
        std::swap(g.heap[i], g.heap[best]);
        i = best;
    }
}

bool sched_push(int64_t due, int32_t x, int32_t y, int32_t z, uint32_t kind) {
    if (g.heap_len >= g.heap_cap) return false;
    const uint32_t slot = g.heap[g.heap_len];
    SchedEntry& e = g.scheduled[slot];
    auto& head = g.schedule_heads[sched_bucket(x, y, z, kind)];
    e.prev = 0u;
    e.next = head;
    if (head) g.scheduled[head - 1u].prev = slot + 1u;
    head = slot + 1u;
    e.due = due;
    e.seq = g.seq;
    e.x = x;
    e.y = y;
    e.z = z;
    e.kind = kind;
    ++g.seq;
    sched_sift_up(g.heap_len);
    ++g.heap_len;
    return true;
}

SchedEntry sched_pop() {
    const uint32_t slot = g.heap[0];
    const SchedEntry top = g.scheduled[slot];
    if (top.prev) g.scheduled[top.prev - 1u].next = top.next;
    else g.schedule_heads[sched_bucket(top.x, top.y, top.z, top.kind)] = top.next;
    if (top.next) g.scheduled[top.next - 1u].prev = top.prev;
    --g.heap_len;
    std::swap(g.heap[0], g.heap[g.heap_len]);
    if (g.heap_len > 0u) {
        sched_sift_down(0u);
    }
    return top;
}

// ---------------------------------------------------------------------------
// 递归访问计数表
// ---------------------------------------------------------------------------
void visit_put_raw(int32_t x, int32_t y, int32_t z, uint32_t count) {
    uint32_t idx = hash_coord(x, y, z) & g.visit_mask;
    for (uint32_t probe = 0; probe < g.visit_size; ++probe) {
        VisitSlot& s = g.visits[idx];
        if (s.epoch != g.visit_gen) {
            s.x = x;
            s.y = y;
            s.z = z;
            s.epoch = g.visit_gen;
            s.count = count;
            ++g.visit_used;
            return;
        }
        if (s.x == x && s.y == y && s.z == z) {
            s.count = count;
            return;
        }
        idx = (idx + 1u) & g.visit_mask;
    }
}

// 扩容并重新散列当前 epoch 的有效槽位。失败返回 false（调用方转为 dropped）。
bool visit_grow() {
    if (g.visit_size >= kMaxVisitSlots) return false;
    const uint32_t new_size = g.visit_size * 2u;
    VisitSlot* fresh = static_cast<VisitSlot*>(
        std::calloc(static_cast<size_t>(new_size), sizeof(VisitSlot)));
    if (fresh == nullptr) return false;
    VisitSlot* old = g.visits;
    const uint32_t old_size = g.visit_size;
    g.visits = fresh;
    g.visit_size = new_size;
    g.visit_mask = new_size - 1u;
    g.visit_used = 0;
    for (uint32_t i = 0; i < old_size; ++i) {
        if (old[i].epoch == g.visit_gen) {
            visit_put_raw(old[i].x, old[i].y, old[i].z, old[i].count);
        }
    }
    std::free(old);
    return true;
}

// 返回该坐标在本 tick 的已处理次数（含本次）。
uint32_t visit_bump(int32_t x, int32_t y, int32_t z) {
    if (g.visit_exhausted) return kRecursionLimit + 1u;
    if ((static_cast<uint64_t>(g.visit_used) + 1u) * 4u >
        static_cast<uint64_t>(g.visit_size) * 3u) {
        if (!visit_grow()) {
            g.visit_exhausted = true;
            ++g.stats.dropped;
            return kRecursionLimit + 1u;
        }
    }
    uint32_t idx = hash_coord(x, y, z) & g.visit_mask;
    for (uint32_t probe = 0; probe < g.visit_size; ++probe) {
        VisitSlot& s = g.visits[idx];
        if (s.epoch != g.visit_gen) {
            s.x = x;
            s.y = y;
            s.z = z;
            s.epoch = g.visit_gen;
            s.count = 1u;
            ++g.visit_used;
            return 1u;
        }
        if (s.x == x && s.y == y && s.z == z) {
            if (s.count != std::numeric_limits<uint32_t>::max()) ++s.count;
            return s.count;
        }
        idx = (idx + 1u) & g.visit_mask;
    }
    g.visit_exhausted = true;
    return kRecursionLimit + 1u;
}

void visit_begin_tick() {
    g.visit_exhausted = false;
    g.visit_used = 0;
    if (g.visit_gen == std::numeric_limits<uint32_t>::max()) {
        std::memset(g.visits, 0, static_cast<size_t>(g.visit_size) * sizeof(VisitSlot));
        g.visit_gen = 1u;
    } else {
        ++g.visit_gen;
    }
}

// ---------------------------------------------------------------------------
// 单条处理：read -> (rule) -> 写 -> observer -> 若真写入则自动传播 6 邻居
// ---------------------------------------------------------------------------
void process_one(int32_t x, int32_t y, int32_t z, uint32_t cause_old,
                 uint32_t cause_new, uint32_t kind, const mc_world_iface& iface,
                 mc_update_observer obs, void* obs_ctx, uint32_t& applied,
                 bool& aborted) {
    // 递归保护：同一 tick 内同坐标最多处理 K 次，超限丢弃。
    if (visit_bump(x, y, z) > kRecursionLimit) {
        ++g.stats.dropped;
        return;
    }

    // 要求 5：先读 old_state，再写。
    const uint32_t old_state = iface.get_state(iface.ctx, x, y, z);
    if (!g.ready) {  // 防御：get_state 回调里若 shutdown
        aborted = true;
        return;
    }
    uint32_t next_state = old_state;
    // 多规则表：按注册顺序求值；首个"返回 != old_state"的规则胜出并停止
    // （同一坐标只允许一种方块行为写回；返回 old_state = 本规则不插手）。
    if (g.rule_count != 0u) {
        for (uint32_t ri = 0; ri < g.rule_count; ++ri) {
            const uint32_t candidate = g.rules[ri](g.rule_ctxs[ri], x, y, z, old_state,
                                                   cause_old, cause_new, kind);
            if (!g.ready) {  // 规则回调里若 shutdown，立即中止
                aborted = true;
                return;
            }
            if (candidate != old_state) {
                next_state = candidate;
                break;
            }
        }
    }

    bool wrote = false;
    if (next_state != old_state && iface.set_state != nullptr) {
        if (iface.set_state(iface.ctx, x, y, z, next_state) != 0) {
            wrote = true;
            if (applied != std::numeric_limits<uint32_t>::max()) ++applied;
            ++g.stats.applied;
        }
        if (!g.ready) {  // 世界回调里若 shutdown
            aborted = true;
            return;
        }
    }

    if (obs != nullptr) {
        obs(obs_ctx, x, y, z, old_state, wrote ? next_state : old_state);
        if (!g.ready) {
            aborted = true;
            return;
        }
    }

    // 方块更新传播：引擎自己写入成功后，把该坐标的 6 邻居也登记进队列
    // （与调用方 notify 等价）。规则若总是返回新状态，这里形成递归，由 K 次上限截断。
    if (wrote) {
        (void)enqueue_neighbors(x, y, z, old_state, next_state, kind);
    }
}

// ---------------------------------------------------------------------------
// 释放（内部）
// ---------------------------------------------------------------------------
void release_all() {
    std::free(g.queue);
    std::free(g.set);
    std::free(g.scheduled);
    std::free(g.heap);
    std::free(g.schedule_heads);
    std::free(g.visits);
    g = EngineState{};  // 值初始化 = 全 0 / null / false
}

}  // namespace

// ===========================================================================
//  公开 C 接口
// ===========================================================================
// 只在宿主完成内置规则安装后启用。丢过更新时不能假设邻居已全部处理。
void mc::world::enable_wire_dedup() noexcept {
    g.dedup_wire = g.ready && g.rule_count == 4u;
}

bool mc::world::can_skip_wire_replay() noexcept {
    return g.dedup_wire && g.stats.dropped == 0u;
}

bool mc::world::has_scheduled_tick(int x, int y, int z, std::uint32_t kind) noexcept {
    return has_scheduled_tick_due(x, y, z, kind, std::numeric_limits<int64_t>::max());
}

bool mc::world::has_scheduled_tick_due(int x, int y, int z, std::uint32_t kind,
                                       std::int64_t now) noexcept {
    if (!g.ready || g.heap_len == 0u) return false;
    auto link = g.schedule_heads[sched_bucket(x, y, z, kind)];
    while (link != 0u) {
        const SchedEntry& e = g.scheduled[link - 1u];
        if (e.kind == kind && e.x == x && e.y == y && e.z == z && e.due <= now) return true;
        link = e.next;
    }
    return false;
}

bool mc::world::dispatching_scheduled_tick() noexcept {
    return g.dispatching_scheduled;
}

extern "C" {

int mc_world_updates_init(uint32_t capacity) {
    if (!is_pow2(capacity) || capacity > kMaxCapacity) return -1;
    if (g.ready) release_all();
    g = EngineState{};

    const uint32_t set_size = (capacity >= 4u) ? (capacity * 2u) : 8u;

    g.queue = static_cast<PendingEntry*>(
        std::calloc(static_cast<size_t>(capacity), sizeof(PendingEntry)));
    g.set = static_cast<SetSlot*>(
        std::calloc(static_cast<size_t>(set_size), sizeof(SetSlot)));
    g.heap = static_cast<uint32_t*>(std::calloc(capacity, sizeof(uint32_t)));
    g.schedule_heads = static_cast<uint32_t*>(std::calloc(capacity, sizeof(uint32_t)));
    g.scheduled = static_cast<SchedEntry*>(
        std::calloc(static_cast<size_t>(capacity), sizeof(SchedEntry)));
    g.visits = static_cast<VisitSlot*>(
        std::calloc(static_cast<size_t>(kInitialVisitSlots), sizeof(VisitSlot)));

    if (g.queue == nullptr || g.set == nullptr || g.heap == nullptr || g.visits == nullptr ||
        g.scheduled == nullptr || g.schedule_heads == nullptr) {
        release_all();
        return -1;
    }

    g.capacity = capacity;
    g.mask = capacity - 1u;
    g.set_size = set_size;
    g.set_mask = set_size - 1u;
    g.heap_cap = capacity;
    for (uint32_t i = 0; i < capacity; ++i) g.heap[i] = i;
    g.visit_size = kInitialVisitSlots;
    g.visit_mask = kInitialVisitSlots - 1u;
    g.visit_gen = 1u;  // 槽位 calloc 后 epoch==0，一定 != 1
    g.rule_count = 0u;
    g.ready = true;
    return 0;
}

void mc_world_updates_shutdown(void) { release_all(); }

int mc_world_updates_notify(int x, int y, int z, uint32_t old_state, uint32_t new_state) {
    if (!g.ready) return -1;
    return enqueue_neighbors(x, y, z, old_state, new_state, 0u);
}

int mc_world_updates_schedule(int x, int y, int z, uint32_t delay_ticks, uint32_t kind) {
    if (!g.ready) return -1;
    if (g.heap_len >= g.heap_cap) {
        ++g.stats.dropped;
        return -2;
    }

    // delay_ticks=0 => 下一 tick：due = 下一 tick 基准 + delay。
    // 从未 tick 过：基准 -1（第一次 tick 即"下一 tick"）；
    // 在 tick 之外排刻：基准 = last_tick（tick N 之后 delay=0 -> N，tick N+1 执行）；
    // 在 tick 处理中排刻：基准 = last_tick+1（保证 delay=0 不会在本 tick 内执行）。
    int64_t base;
    if (!g.has_tick) {
        base = -1;
    } else {
        const int64_t max_i64 = std::numeric_limits<int64_t>::max();
        base = clamp_tick(g.last_tick);
        if (g.in_tick && base < max_i64) ++base;
    }
    const int64_t max_i64 = std::numeric_limits<int64_t>::max();
    const int64_t delay = static_cast<int64_t>(delay_ticks);  // delay_ticks <= 2^32-1
    const int64_t due = (base > max_i64 - delay) ? max_i64 : (base + delay);

    if (!sched_push(due, x, y, z, kind)) {
        ++g.stats.dropped;
        return -2;
    }
    ++g.stats.scheduled;
    return 0;
}

uint32_t mc_world_updates_tick(uint64_t tick_index, const mc_world_iface* iface,
                               mc_update_observer obs, void* obs_ctx) {
    if (!g.ready) return 0u;
    // 接口为空时安全 no-op（不崩、队列保持）。
    if (iface == nullptr || iface->get_state == nullptr) return 0u;

    g.last_tick = tick_index;
    g.has_tick = true;
    g.in_tick = true;
    visit_begin_tick();

    uint32_t applied = 0u;
    bool aborted = false;
    const int64_t ti = clamp_tick(tick_index);

    // 1) 到期的延迟刻（按 due、登记序号）。
    g.dispatching_scheduled = true;
    while (g.ready && g.heap_len > 0u && g.scheduled[g.heap[0]].due <= ti) {
        const SchedEntry e = sched_pop();
        process_one(e.x, e.y, e.z, 0u, 0u, e.kind, *iface, obs, obs_ctx, applied, aborted);
        if (aborted) {
            g.dispatching_scheduled = false;
            g.in_tick = false;
            return applied;
        }
    }

    g.dispatching_scheduled = false;

    // 2) 待更新队列（FIFO；处理期间新登记的条目在同一 tick 继续处理）。
    while (g.ready && g.head != g.tail) {
        const PendingEntry e = g.queue[g.head & g.mask];
        ++g.head;
        // 先摘掉去重标记，这样本次处理产生的自动传播可以重新登记同一坐标
        // （是否无限循环由递归 K 次上限兜底）。
        set_remove(e.x, e.y, e.z);
        process_one(e.x, e.y, e.z, e.cause_old, e.cause_new, e.kind, *iface, obs,
                    obs_ctx, applied, aborted);
        if (aborted) {
            g.dispatching_scheduled = false;
            g.in_tick = false;
            return applied;
        }
    }

    g.in_tick = false;
    return applied;
}

void mc_world_updates_stats(mc_world_update_stats* out) {
    if (out == nullptr) return;
    if (!g.ready) {
        std::memset(out, 0, sizeof(*out));
        return;
    }
    out->notified = g.stats.notified;
    out->applied = g.stats.applied;
    out->scheduled = g.stats.scheduled;
    out->dropped = g.stats.dropped;
    const uint64_t pending = static_cast<uint64_t>(queue_len()) + g.heap_len;
    out->pending = (pending > std::numeric_limits<uint32_t>::max())
                       ? std::numeric_limits<uint32_t>::max()
                       : static_cast<uint32_t>(pending);
}

void mc_world_updates_set_rule(mc_update_rule rule, void* rule_ctx) {
    g.dedup_wire = false;
    // 单规则语义 = 规则表只剩这一条（保持旧调用方的逐字节行为）。
    g.rule_count = 0u;
    if (rule != nullptr) {
        g.rules[0] = rule;
        g.rule_ctxs[0] = rule_ctx;
        g.rule_count = 1u;
    }
}

int mc_world_updates_add_rule(mc_update_rule rule, void* rule_ctx) {
    if (!g.ready || rule == nullptr) return -1;
    if (g.rule_count >= MC_WORLD_UPDATES_MAX_RULES) return -1;
    g.dedup_wire = false;
    const uint32_t slot = g.rule_count;
    g.rules[slot] = rule;
    g.rule_ctxs[slot] = rule_ctx;
    g.rule_count = slot + 1u;
    return static_cast<int>(slot);
}

uint32_t mc_world_updates_rule_count(void) { return g.ready ? g.rule_count : 0u; }

int mc_world_updates_ready(void) { return g.ready ? 1 : 0; }

uint64_t mc_world_updates_current_tick(int* has_tick) {
    if (has_tick != nullptr) *has_tick = (g.ready && g.has_tick) ? 1 : 0;
    return g.last_tick;
}

int mc_world_updates_schedule_at(int x, int y, int z, int64_t due_tick, uint32_t kind) {
    if (!g.ready) return -1;
    if (g.heap_len >= g.heap_cap) {
        ++g.stats.dropped;
        return -2;
    }
    if (!sched_push(due_tick, x, y, z, kind)) {
        ++g.stats.dropped;
        return -2;
    }
    ++g.stats.scheduled;
    return 0;
}

// ---------------------------------------------------------------------------
//  内置最小规则：立地火把失去支撑 -> air（见 blockupdates.h 的诚实边界声明）。
//  只读 store（不写）；返回值语义见 mc_update_rule：返回 cur_state = 无变化。
// ---------------------------------------------------------------------------
namespace {

extern "C" uint32_t mc_wu_torch_support_rule(void* rule_ctx, int x, int y, int z,
                                             uint32_t cur_state, uint32_t cause_old,
                                             uint32_t cause_new, uint32_t kind) {
    (void)z;
    (void)cause_old;
    (void)cause_new;
    (void)kind;
    static int32_t torch_block = -2; // -2 = 未查询；-1 = 注册表没有 torch
    if (torch_block == -2) {
        torch_block = mc_reg_find_block("torch");
    }
    if (torch_block < 0 || cur_state == 0u) {
        return cur_state;
    }
    if (mc_reg_block_of_state(cur_state & 0xFFFFu) !=
        static_cast<uint32_t>(torch_block)) {
        return cur_state; // 不是立地火把：本规则不插手
    }
    const mc_chunk_store* store = static_cast<const mc_chunk_store*>(rule_ctx);
    if (store == nullptr) {
        return cur_state; // 无世界读取通道：不猜测，不写
    }
    // 下方越界（y == INT32_MIN）按空气处理（调用方 get_state 的越界契约同款）。
    uint32_t below = 0u;
    if (y != std::numeric_limits<int32_t>::min()) {
        below = mc_store_get(store, x, y - 1, z);
    }
    const uint32_t below_block = mc_reg_block_of_state(below & 0xFFFFu);
    if ((mc_reg_flags(below_block) & MC_REG_FLAG_SOLID) == 0u) {
        return 0u; // 失去支撑 -> 空气（引擎负责写世界 + 自动传播 6 邻居）
    }
    return cur_state;
}

} // namespace

int mc_world_updates_install_torch_support_rule(struct mc_chunk_store* store) {
    if (!g.ready || store == nullptr) {
        return -1;
    }
    if (mc_reg_find_block("torch") < 0) {
        return -1; // 注册表没有 torch：绝不安装一条恒等假规则
    }
    g.dedup_wire = false;
    g.rule_ctxs[0] = store;
    g.rules[0] = &mc_wu_torch_support_rule;
    g.rule_count = 1u;
    return 0;
}

}  // extern "C"
