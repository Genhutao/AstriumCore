#include "dragon_egg.h"

#include "collision_shapes.h"
#include "furnace_data.h"
#include "gameplay_rules.h"
#include "../bridge/itemdrop.h"
#include "../bridge/store.h"
#include "../net/paired_block.h"

#include <array>
#include <atomic>
#include <bit>
#include <cmath>
#include <map>
#include <mutex>
#include <new>

extern "C" int mc_reg_gen_state_replaceable(std::uint32_t state);

namespace mc::dragon_egg {
namespace {
std::uint32_t default_state(const char* name) noexcept {
    const auto id = mc_reg_find_block(name);
    return id < 0 ? UINT32_MAX : mc_reg_block_default_state(static_cast<std::uint32_t>(id));
}

bool air(std::uint32_t value) noexcept {
    static const auto cave = default_state("cave_air"), outside = default_state("void_air");
    return !value || value == cave || value == outside;
}

bool replaceable(std::uint32_t value) noexcept {
    return air(value) || mc_reg_gen_state_replaceable(value) != 0;
}

bool free_below(std::uint32_t value) noexcept {
    if (replaceable(value)) return true;
    static const auto fire = mc_reg_find_block("fire"), soul = mc_reg_find_block("soul_fire"),
                      water = mc_reg_find_block("water"), lava = mc_reg_find_block("lava");
    const auto id = static_cast<int>(mc_reg_block_of_state(value));
    return id == fire || id == soul || id == water || id == lava;
}

bool resident(const mc_chunk_store* store, int dim, Pos p) noexcept {
    return store && valid(dim, p) && mc_store_dimension(store) == dim &&
           mc_store_chunk_is_loaded(store, p.x >> 4, p.z >> 4);
}

std::uint32_t at(const mc_chunk_store* store, Pos p) noexcept {
    return mc_store_get(store, p.x, p.y, p.z);
}

void update(int dim, Pos p, std::uint32_t before, std::uint32_t after) {
    net::play_light_mark_change_dim(dim, p.x, p.y, p.z, before, after);
    net::play_broadcast_block_update(p.x, p.y, p.z, after, dim);
}

struct Fall {
    std::uint64_t due;
    Pos source;
    double y;
    double speed = 0;
    unsigned ticks = 0;
};
using Key = std::array<int, 3>;
constexpr Key key(Pos p) noexcept { return {p.x, p.y, p.z}; }

// Only source blocks are durable until the landing transaction succeeds.
// Closing the world during a fall therefore cannot create an unowned item or
// lose the egg. Reloading its section schedules it again. No background
// reader keeps a section pointer, and transient / read-only stores don't tick.
// Keep one ticket per cell. The ordered queue is stable for equal due times,
// so even a long fall or full item pool cannot starve the next coordinates.
class Schedule {
    using Timeline = std::multimap<std::uint64_t, Fall>;
    Timeline ordered;
    std::map<Key, Timeline::iterator> by_cell;
public:
    bool contains(Pos p) const { return by_cell.contains(key(p)); }
    bool empty() const { return ordered.empty(); }
    void erase(Pos p) {
        auto it = by_cell.find(key(p));
        if (it == by_cell.end()) return;
        ordered.erase(it->second);
        by_cell.erase(it);
    }
    void put(const Fall& task, bool replace) {
        const auto k = key(task.source);
        auto old = by_cell.find(k);
        if (old != by_cell.end() && !replace) return;
        auto next = ordered.emplace(task.due, task);
        if (old != by_cell.end()) {
            ordered.erase(old->second);
            old->second = next;
            return;
        }
        try { by_cell.emplace(k, next); }
        catch (...) { ordered.erase(next); throw; }
    }
    bool pop(std::uint64_t time, Fall& out) {
        auto it = ordered.begin();
        if (it == ordered.end() || it->first > time) return false;
        out = it->second;
        by_cell.erase(key(out.source));
        ordered.erase(it);
        return true;
    }
};
std::mutex queue_mutex;
std::map<mc_chunk_store*, Schedule> pending;
std::uint64_t now = 0;

void schedule(mc_chunk_store* store, Pos p, bool replacement) noexcept {
    try {
        std::lock_guard lock(queue_mutex);
        const Fall task{now + kDelay, p, static_cast<double>(p.y)};
        pending[store].put(task, replacement);
    } catch (const std::bad_alloc&) {
        // The block is still present. A support change or reload can retry.
    }
}

// Called under the store's write mutex. Reserve before clearing the egg, then
// publish only after a strict exchange. A full pool leaves the source intact.
bool remove(mc_chunk_store* store, int dim, Pos p, int y, bool drop) {
    mc_itemdrop_batch batch;
    if (drop && rules::enabled(rules::Id::EntityDrops)) {
        static const int item = furnace_item_id_by_name("minecraft:dragon_egg");
        const mc_itemdrop_batch_entry e{item, 1, nullptr, 0};
        if (batch.reserve(p.x + .5, y + .25, p.z + .5, &e, 1, nullptr, dim) != MC_ITEMDROP_OK)
            return false;
    }
    if (!store_detail::compare_exchange(store, p.x, p.y, p.z, state(), 0)) return false;
    (void)mc_world_dirty_mark_block_dim(dim, p.x, p.y, p.z);
    batch.publish(dim);
    return true;
}

// The moving footprint is 0.98 wide. Test the swept vertical interval so a
// terminal-velocity egg cannot skip a floor or the top face of a partial block.
double surface(const mc_chunk_store* store, Pos p, int min_y, double start, double end) {
    const int first = (std::min)(p.y - 1, static_cast<int>(std::floor(start)));
    const int last = (std::max)(min_y, static_cast<int>(std::floor(end)) - 1);
    double highest = -1e9;
    for (int y = first; y >= last; --y) {
        const auto value = mc_store_get(store, p.x, y, p.z);
        if (air(value)) continue;
        const auto b = collision::bounds(value, p.x, y, p.z);
        highest = (std::max)(highest, b.surface(p.x + .01, p.z + .01, p.x + .99, p.z + .99, start));
    }
    return highest;
}

void advance(mc_chunk_store* store, int dim, Fall f) {
    const auto p = f.source;
    const int low = bottom(dim);
    if (!resident(store, dim, p)) return;
    std::unique_lock write(net::play_store_write_mutex());
    if (!is_egg(at(store, p))) return;
    {
        // Another writer may have put a different egg here after dequeue.
        std::lock_guard lock(queue_mutex);
        const auto it = pending.find(store);
        if (it != pending.end() && it->second.contains(p)) return;
    }
    if (p.y > low && !free_below(mc_store_get(store, p.x, p.y - 1, p.z))) return;
    const auto retry = [&](unsigned delay) {
        std::lock_guard lock(queue_mutex);
        f.due = now + delay;
        pending[store].put(f, false);
    };
    const double next = f.y + (f.speed - .04);
    const double hit = surface(store, p, low, f.y, next);
    if (hit < next && next > low - 64 && f.ticks < 600) {
        f.y = next;
        f.speed = (f.speed - .04) * .98;
        ++f.ticks;
        retry(1);
        return;
    }

    // A void fall cannot place a block below the legal build range. A torch
    // occupying the landing cell, or a bottom slab stopping the entity inside
    // its own cell, instead drops one item without erasing the obstruction.
    const bool lost = hit < next;
    const Pos to{p.x, lost ? low : static_cast<int>(std::floor(hit)), p.z};
    if (!lost && to.y >= p.y) return;
    const auto before = at(store, to);
    const bool place = !lost && replaceable(before) && to.y > low &&
                       !free_below(mc_store_get(store, to.x, to.y - 1, to.z));
    if (place) {
        const net::PairedBlock transaction{p.x,p.y,p.z,to.x,to.y,to.z,state(),0,before,state(),dim};
        if (!transaction.commit_locked(store)) { retry(kDelay); return; }
    } else if (!remove(store, dim, p, to.y, !lost)) {
        retry(kDelay);
        return;
    }
    write.unlock();
    update(dim, p, state(), 0);
    if (place) update(dim, to, before, state());
}
} // namespace

std::uint32_t state() noexcept {
    static const auto egg = default_state("dragon_egg");
    return egg;
}
bool is_egg(std::uint32_t value) noexcept { return value && value <= 65535 && value == state(); }

std::optional<Pos> destination(int dim, Pos from, std::uint64_t seed) {
    const auto* store = mc_store_dimension_store(dim);
    if (!resident(store, dim, from) || !is_egg(at(store, from))) return {};
    return choose(dim, from, seed, [&](Pos to) {
        return mc_store_chunk_is_loaded(store, to.x >> 4, to.z >> 4) && air(at(store, to));
    });
}

bool move(int dim, Pos from, Pos to) {
    auto* store = mc_store_dimension_store(dim);
    if (!within_range(dim, from, to) || !resident(store, dim, from) || !resident(store, dim, to))
        return false;
    const auto target = at(store, to);
    if (!air(target) || !is_egg(at(store, from))) return false;
    const net::PairedBlock transaction{from.x,from.y,from.z,to.x,to.y,to.z,state(),0,target,state(),dim};
    if (!transaction.commit(store)) return false;
    update(dim, from, state(), 0);
    update(dim, to, target, state());
    return true;
}

void changed(mc_chunk_store* store, int x, int y, int z, std::uint32_t before,
             std::uint32_t after) noexcept {
    if (!store || before == after) return;
    const int dim = mc_store_dimension(store);
    const Pos p{x, y, z};
    if (!valid(dim, p)) return;
    if (is_egg(before)) {
        std::lock_guard lock(queue_mutex);
        const auto it = pending.find(store);
        if (it != pending.end()) it->second.erase(p);
    }
    if (is_egg(after)) {
        if (y == bottom(dim) || free_below(mc_store_get(store, x, y - 1, z))) schedule(store, p, true);
    } else if (free_below(after)) {
        const Pos above{x, y + 1, z};
        if (valid(dim, above) && is_egg(at(store, above))) schedule(store, above, false);
    }
}

void loaded(mc_chunk_store* store, int cx, int cz, std::uint32_t sections) noexcept {
    if (!store || cx < -65536 || cx >= 65536 || cz < -65536 || cz >= 65536) return;
    const auto egg = state();
    while (sections) {
        const int si = std::countr_zero(sections);
        sections &= sections - 1;
        const auto* section = mc_store_section_ptr(store, cx, cz, si);
        if (!section) continue;
        for (int i = 0; i < 4096; ++i) {
            if (std::atomic_ref<const std::uint16_t>(section[i]).load(std::memory_order_relaxed) != egg)
                continue;
            changed(store, cx*16 + (i & 15), si*16 - 64 + (i >> 8), cz*16 + ((i >> 4) & 15), 0, egg);
        }
    }
}

void tick() {
    // A large custom map may contain thousands of suspended eggs. Bound work
    // per dimension and keep callbacks out of the scheduling lock.
    {
        std::lock_guard lock(queue_mutex);
        ++now;
        if (pending.empty()) return;
    }
    for (int dim = 0; dim < 3; ++dim) {
        auto* store = mc_store_dimension_store(dim);
        if (!store) continue;
        std::array<Fall, 256> jobs;
        std::size_t count = 0;
        {
            std::lock_guard lock(queue_mutex);
            const auto it = pending.find(store);
            if (it == pending.end()) continue;
            auto& work = it->second;
            while (count < jobs.size() && work.pop(now, jobs[count])) ++count;
            if (work.empty()) pending.erase(it);
        }
        for (std::size_t i = 0; i < count; ++i) advance(store, dim, jobs[i]);
    }
}

void forget(mc_chunk_store* store) noexcept {
    std::lock_guard lock(queue_mutex);
    pending.erase(store);
}
void reset() {
    std::lock_guard lock(queue_mutex);
    pending.clear();
    now = 0;
}
} // namespace mc::dragon_egg
