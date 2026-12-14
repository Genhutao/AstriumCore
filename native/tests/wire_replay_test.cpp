#include "blockupdates.h"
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

int main() {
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
