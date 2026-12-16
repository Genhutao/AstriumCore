#include "compost.h"

#include "blockentity.h"
#include "itemdrop.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "play_state.h"
#include "store.h"
#include "worldsave.h"

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <iterator>
#include <map>
#include <mutex>
#include <optional>
#include <random>
#include <unordered_set>
#include <utility>

namespace mc::compost {
namespace {
using containers::Position;
struct Ingredient { std::uint16_t id; std::uint8_t percent; };
#include "compost_data.inc"
static_assert(std::size(kIngredients) == 115);
static_assert(std::ranges::is_sorted(kIngredients, {}, &Ingredient::id));

// 不把网络 state id 当成物品 id。只有注册表确实连续编码 level=0..8 才允许 +1。
std::uint32_t base_state() noexcept {
    static const auto base = []() -> std::uint32_t {
        const auto id = mc_reg_find_block("composter");
        if (id < 0) return 0;
        const auto block = static_cast<std::uint32_t>(id);
        const auto first = mc_reg_block_min_state(block);
        if (mc_reg_block_max_state(block) != first + 8) return 0;
        const char* key = "level";
        for (std::uint32_t i = 0; i <= 8; ++i) {
            const char digits[] = {static_cast<char>('0' + i), '\0'};
            const char* value = digits;
            if (mc_reg_state_of(block, &key, &value, 1) != first + i) return 0;
        }
        return first;
    }();
    return base;
}

double roll() {
    thread_local std::mt19937_64 rng(std::random_device{}());
    return std::generate_canonical<double, 53>(rng);
}

// 连接线程只在背包回调内进入这里；tick 不回调 JVM，也不持锁发送 socket 数据。
// 定时记录按坐标唯一，拆桶后重填必须重置截止刻，而不能借用旧桶的剩余时间。
std::mutex mutex;
mc_chunk_store* active_store = nullptr;
std::uint64_t now = 0;
constexpr std::uint64_t kDelay = 20;
std::map<Position, std::uint64_t> deadlines;

bool change(mc_chunk_store* store, Position p, std::uint32_t before, std::uint32_t after,
            std::optional<containers::Revision> generation = {}) {
    if (!store || store != active_store || !base_state()) return false;
    if (containers::apply_block(store, p, before, after, generation) != containers::Status::ok)
        return false;
    // 概率未中也必须用原状态 CAS，不能在并发拆桶后扣物；此时不发虚假红石更新。
    if (before == after) return true;
    // Once the CAS succeeds, reporting failure to InventoryBridge would duplicate items.
    try {
        (void)mc_world_dirty_mark_block(p.x, p.y, p.z);
    } catch (const std::bad_alloc&) {
        std::fputs("[compost] failed to mark committed block dirty: out of memory\n", stderr);
    }
    // The normal light flush transfers neighbor and comparator notifications to the tick thread.
    net::play_light_mark_change(p.x, p.y, p.z, before, after, false);
    net::play_broadcast_block_update(p.x, p.y, p.z, after);
    return true;
}

// Only the world thread visits/clears this set. The store retains loaded chunks for its lifetime.
std::unordered_set<std::uint64_t> visited;
} // namespace

// 预载和 PLAY 延迟装载共用世界刻遍历。存档没有剩余刻字段，首次看到 7 级时重新计满 20 刻。
void visit_chunk(mc_chunk_store* store, int cx, int cz) {
    const auto key = (static_cast<std::uint64_t>(cx) << 32) | static_cast<std::uint32_t>(cz);
    if (!visited.insert(key).second || !base_state()) return;
    const auto full = base_state() + 7;
    for (int section = 0; section < 24; ++section) {
        const auto* cells = mc_store_section_ptr(store, cx, cz, section);
        if (!cells) continue;
        for (int i = 0; i < 4096; ++i) {
            if (std::atomic_ref<const std::uint16_t>(cells[i]).load(std::memory_order_relaxed) != full)
                continue;
            const Position pos{cx * 16 + (i & 15), section * 16 - 64 + (i >> 8),
                               cz * 16 + ((i >> 4) & 15)};
            observe_full(store, pos);
        }
    }
}

int level(std::uint32_t state) noexcept {
    const auto base = base_state();
    return base && state - base <= 8 ? static_cast<int>(state - base) : -1;
}

float chance(int item_id) noexcept {
    const auto* it = std::ranges::lower_bound(kIngredients, item_id, {}, &Ingredient::id);
    return it != std::end(kIngredients) && it->id == item_id ? it->percent / 100.0F : 0.0F;
}

bool raises(int current, float probability) {
    return probability > 0.0F && (current == 0 || roll() < probability);
}

bool insert(mc_chunk_store* store, Position pos, std::uint32_t before,
            std::uint32_t after, std::uint64_t generation) {
    const int current = level(before);
    if (current < 0 || current >= 7 || (after != before && after != before + 1)) return false;
    std::lock_guard guard(mutex);
    if (store != active_store) return false;
    if (level(after) != 7) return change(store, pos, before, after, generation);
    // 先预留定时记录，再 CAS；失败时不覆盖另一名玩家已提交的截止刻。
    const auto [it, added] = deadlines.try_emplace(pos, now + kDelay);
    if (!change(store, pos, before, after, generation)) {
        if (added) deadlines.erase(it);
        return false;
    }
    it->second = now + kDelay;
    return true;
}

bool extract(mc_chunk_store* store, Position pos) {
    // 掉落池满时保留 level 8；多人同时领取也只有 CAS 胜者能发布预留的这一份。
    mc_itemdrop_batch drop;
    constexpr mc_itemdrop_batch_entry bone{kBoneMeal, 1, nullptr, 0};
    const double x = pos.x + 0.5 + (roll() - 0.5) * 0.7;
    const double z = pos.z + 0.5 + (roll() - 0.5) * 0.7;
    if (drop.reserve(x, pos.y + 1.01, z, &bone, 1) != MC_ITEMDROP_OK) return false;
    std::lock_guard guard(mutex);
    if (!change(store, pos, base_state() + 8, base_state())) return false;
    drop.publish();
    return true;
}

void reset(mc_chunk_store* store) {
    std::lock_guard guard(mutex);
    active_store = store;
    now = 0;
    deadlines.clear();
    visited.clear();
}

void observe_full(mc_chunk_store* store, Position pos) {
    std::lock_guard guard(mutex);
    if (store && store == active_store && mc_store_get(store, pos.x, pos.y, pos.z) == base_state() + 7)
        deadlines.try_emplace(pos, now + kDelay);
}

void schedule_hopper_fills(mc_chunk_store* store, HopperFills& fills) {
    if (fills.empty()) return;
    std::lock_guard guard(mutex);
    if (store != active_store) return;
    // 本刻 worldplay 已推进 now。新填满的桶重算截止刻，不沿用同坐标旧桶的剩余时间。
    // CAS 之后只移动已分配的 map 节点，不在提交后分配定时记录。
    for (auto it = fills.begin(); it != fills.end();) {
        const auto pos = it->first;
        if (mc_store_get(store, pos.x, pos.y, pos.z) != base_state() + 7) {
            it = fills.erase(it);
            continue;
        }
        auto node = fills.extract(it++);
        deadlines.insert(std::move(node)).position->second = now + kDelay;
    }
}

void tick(mc_chunk_store* store, std::uint64_t tick_index) {
    std::lock_guard guard(mutex);
    if (store != active_store) return;
    now = tick_index;
    const auto full = base_state() + 7;
    for (auto it = deadlines.begin(); it != deadlines.end();) {
        const auto& [pos, due] = *it;
        if (now >= due) {
            // 不能先读后盲写；即使玩家正好在这一刻换成了其它方块，也不覆盖它。
            const bool matured = change(store, pos, full, full + 1);
            static const bool trace = std::getenv("MCCHAJIAN_COMPOST_TRACE") != nullptr;
            if (trace) {
                std::fprintf(stderr, "[compost] pos=%d,%d,%d start=%llu tick=%llu matured=%d\n",
                    pos.x, pos.y, pos.z, static_cast<unsigned long long>(due - kDelay),
                    static_cast<unsigned long long>(now), static_cast<int>(matured));
            }
        } else if (mc_store_get(store, pos.x, pos.y, pos.z) == full) {
            ++it;
            continue;
        }
        it = deadlines.erase(it);
    }
}
} // namespace mc::compost
