#ifdef NDEBUG
#undef NDEBUG
#endif
#include "blockupdates.h"
#include "blockupdates_internal.h"
#include "redstone_contacts.h"
#include <algorithm>
#include <array>
#include "redstone.h"
#include "store.h"
#include "wire_replay.h"
#include <cassert>
#include <cstdio>
#include <memory>

using mc::world::can_skip_wire_replay;
static uint32_t unchanged(void*, int, int, int, uint32_t s, uint32_t, uint32_t, uint32_t) { return s; }
static uint32_t oscillate(void*, int x, int y, int z, uint32_t s, uint32_t, uint32_t, uint32_t) {
    return (x == 0 || x == 1) && y == 0 && z == 0 ? s ^ 1u : s;
}


// Saturate the heap, drain in due/sequence order, then reuse every slot.
// Coordinates repeat with independent deadlines and kinds.
static void schedule_regression() {
    using namespace mc::world;
    constexpr int capacity = 4096;
    assert(mc_world_updates_init(capacity) == 0);
    struct Tick { int due, x, y, z; uint32_t kind; };
    auto expected = std::make_unique<std::array<Tick, capacity>>();
    struct Checks {
        const Tick* next;
        const Tick* end;
        int now;
    } check{};
    mc_world_iface api{nullptr,
        [](void*, int, int, int) -> uint32_t { return 0; }, nullptr};
    mc_world_updates_set_rule([](void* ctx, int x, int y, int z, uint32_t s, uint32_t, uint32_t,
                                  uint32_t kind) -> uint32_t {
        auto& c = *static_cast<Checks*>(ctx);
        assert(dispatching_scheduled_tick() && c.next != c.end);
        const auto& e = *c.next++;
        assert(e.due == c.now && e.x == x && e.y == y && e.z == z && e.kind == kind);
        return s;
    }, &check);
    for (int round = 0; round < 5; ++round) {
        const int begin = round * 64;
        for (int i = 0; i < capacity; ++i) {
            auto& e = (*expected)[i];
            e = {begin + (i * 31 % 47), i % 113 - 56, i % 3, -2,
                 static_cast<uint32_t>(i % 5 + 1)};
            assert(mc_world_updates_schedule_at(e.x, e.y, e.z, e.due, e.kind) == 0);
            assert(has_scheduled_tick_due(e.x, e.y, e.z, e.kind, e.due));
            assert(!has_scheduled_tick_due(e.x, e.y, e.z, e.kind, begin - 1));
        }
        assert(mc_world_updates_schedule_at(0, 0, 0, begin, 42) == -2);
        assert(!has_scheduled_tick(0, 0, 0, 42));
        std::stable_sort(expected->begin(), expected->end(),
                         [](const Tick& a, const Tick& b) { return a.due < b.due; });
        check = {expected->data(), expected->data() + capacity, begin};
        for (; check.now < begin + 47; ++check.now) {
            mc_world_updates_tick(check.now, &api, nullptr, nullptr);
            assert(!dispatching_scheduled_tick());
            assert(check.next == check.end || check.next->due > check.now);
            for (auto* p = check.next; p != check.end; ++p) {
                assert(has_scheduled_tick(p->x, p->y, p->z, p->kind));
                assert(!has_scheduled_tick_due(p->x, p->y, p->z, p->kind, check.now));
            }
        }
        assert(check.next == check.end);
        for (const auto& e : *expected) assert(!has_scheduled_tick(e.x, e.y, e.z, e.kind));
    }
    // Neighbor replay retains the cause kind but must never claim the timer.
    assert(mc_world_updates_init(1) == 0);
    unsigned counts[2]{};
    api.set_state = [](void*, int, int, int, uint32_t) { return 1; };
    mc_world_updates_set_rule([](void* ctx, int, int, int, uint32_t s, uint32_t, uint32_t,
                                  uint32_t kind) -> uint32_t {
        const bool timer = dispatching_scheduled_tick();
        assert(kind == 88);
        ++static_cast<unsigned*>(ctx)[timer ? 0 : 1];
        return timer ? s + 1u : s;
    }, counts);
    for (int tick = 1; tick <= 4; ++tick) {
        assert(mc_world_updates_schedule_at(1, 2, 3, tick, 88) == 0);
        assert(mc_world_updates_tick(tick, &api, nullptr, nullptr) == 1);
    }
    assert(counts[0] == 4 && counts[1] == 4);
    mc_world_updates_shutdown();
    assert(!has_scheduled_tick(1, 2, 3, 88));
}

static void contact_regression() {
    using mc::redstone::Contacts;
    auto grid = std::make_unique<Contacts>();
    std::array<double, Contacts::max_players> xs{}, ys{}, zs{};
    for (int i = 0; i < Contacts::max_players; ++i) xs[i] = 3.0 * i - 7000.0;
    grid->reset(xs.data(), ys.data(), zs.data(), Contacts::max_players);
    assert(grid->cells().size() == Contacts::capacity);
    for (const auto& c : grid->cells())
        assert(grid->find(c.x, c.y, c.z) == &c && c.plates == 1 && c.low);
    grid->clear();
    assert(!grid->find(-7000, 0, 0));
    // Compare every cell to the direct intersection test on mixed negative
    // coordinates, including the strict vertical boundaries of both wire boxes.
    const double levels[] = {-0.02, -0.01, 0, 0.159, 0.16, 0.49, 0.5, 0.99, 1.12};
    for (int i = 0; i < Contacts::max_players; ++i) {
        xs[i] = (i * 107 % 1193 - 605) * 0.01;
        ys[i] = levels[i % std::size(levels)];
        zs[i] = (i * 359 % 1451 - 719) * 0.01;
    }
    grid->reset(xs.data(), ys.data(), zs.data(), Contacts::max_players);
    size_t total = 0;
    for (int x = -8; x <= 7; ++x) for (int y = -1; y <= 2; ++y) for (int z = -9; z <= 8; ++z) {
        bool wire = false, low = false;
        int plate = 0;
        for (int i = 0; i < Contacts::max_players; ++i) {
            if (ys[i] < y - 0.01 || ys[i] >= y + 0.5) continue;
            if (xs[i] > x - 0.3 && xs[i] < x + 1.3 && zs[i] > z - 0.3 && zs[i] < z + 1.3) {
                wire = true;
                if (ys[i] < y + 0.16) low = true;
            }
            if (xs[i] > x + 0.5 - 0.7 && xs[i] < x + 0.5 + 0.7 &&
                zs[i] > z + 0.5 - 0.7 && zs[i] < z + 0.5 + 0.7) ++plate;
        }
        const auto* c = grid->find(x, y, z);
        assert((c != nullptr) == wire);
        if (wire) {
            ++total;
            assert(c->low == low && c->plates == plate);
        }
    }
    assert(total == grid->cells().size());
    grid->reset(nullptr, nullptr, nullptr, 5);
    assert(grid->cells().empty());
}

int main() {
    schedule_regression();
    contact_regression();
    std::puts("PASS 20480 indexed deadlines, neighbor provenance, full contact grid and direct oracle");
    std::unique_ptr<mc_chunk_store, decltype(&mc_store_destroy)> store(mc_store_create(), mc_store_destroy);
    assert(store);
    const auto reset = [&] {
        assert(mc_world_updates_init(64) == 0 && !can_skip_wire_replay());
        assert(mc_world_updates_install_torch_support_rule(store.get()) == 0);
        assert(mc_redstone_install(store.get()) == 0 && !can_skip_wire_replay());
        mc::world::enable_wire_dedup();
        assert(can_skip_wire_replay());
    };
    reset();
    assert(mc_world_updates_add_rule(unchanged, nullptr) == 4 && !can_skip_wire_replay());
    reset();
    mc_world_updates_set_rule(unchanged, nullptr);
    for (int i = 1; i < 4; ++i) assert(mc_world_updates_add_rule(unchanged, nullptr) == i);
    assert(!can_skip_wire_replay()); // 槽数相同，但插件已替换规则。
    reset();
    assert(mc_world_updates_install_torch_support_rule(store.get()) == 0 && !can_skip_wire_replay());
    reset();
    for (int x = 0; x < 64; ++x) assert(mc_world_updates_schedule(x, 0, 0, 5, 0) == 0);
    assert(can_skip_wire_replay());
    assert(mc_world_updates_schedule(64, 0, 0, 5, 0) == -2 && !can_skip_wire_replay());
    reset();
    for (int x = 0; x < 11; ++x) mc_world_updates_notify(x*4, 0, 0, 0, 1);
    assert(!can_skip_wire_replay());
    reset();
    // 两个相邻方块互相翻转，原有递归上限必须在同一 tick 截断。
    mc_world_updates_set_rule(oscillate, nullptr);
    uint32_t bits[2]{};
    mc_world_iface api{bits, [](void* p, int x, int y, int z) -> uint32_t {
        return (x == 0 || x == 1) && y == 0 && z == 0 ? static_cast<uint32_t*>(p)[x] : 0u;
    }, [](void* p, int x, int, int, uint32_t s) {
        assert(x == 0 || x == 1);
        static_cast<uint32_t*>(p)[x] = s;
        return 1;
    }};
    assert(mc_world_updates_notify(-1,0,0,0,1) == 6);
    assert(mc_world_updates_tick(1,&api,nullptr,nullptr) == 2*MC_WORLD_UPDATES_RECURSION_LIMIT);
    mc_world_update_stats stats{};
    mc_world_updates_stats(&stats);
    assert(stats.dropped > 0 && !stats.pending && !bits[0] && !bits[1]);
    reset();
    mc_world_updates_shutdown();
    assert(!can_skip_wire_replay());
    std::puts("PASS replacement, extra rules, heap/FIFO overflow, recursion, reinit, shutdown");
}
