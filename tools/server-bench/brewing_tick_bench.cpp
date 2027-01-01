// Link this benchmark to the matching bridge DLL. The fixture stays read-only.
// Each sample times the entire container tick, including discovery and selection.
#include "bridge/blockentity.h"
#include "bridge/store.h"
#include "mcchajian/registry/api.h"
#include "world/brewing_rules.h"

#include <array>
#include <chrono>
#include <cstdio>
#include <memory>
#include <stdexcept>
#include <utility>
#include <vector>

namespace {
using namespace mc::containers;
using Clock = std::chrono::steady_clock;
constexpr int stands = 256;

void require(bool ok, const char* why) {
    if (!ok) throw std::runtime_error(why);
}

Position position(int i) { return {i & 15, 200, i >> 4}; }

Stack potion(const char* name) {
    std::vector<std::uint8_t> data(512);
    const auto n = brewing_build_payload("minecraft:potion", name, data.data(), data.size());
    require(n && n <= data.size(), "encode potion");
    data.resize(n);
    return {"minecraft:potion", 1, std::move(data)};
}

void bench(const char* region) {
    std::unique_ptr<mc_chunk_store, decltype(&mc_store_destroy)> owner(mc_store_create(), mc_store_destroy);
    auto* store = owner.get();
    mc_store_stats stats{};
    require(store && !mc_store_load_region(store, region, 0, 0, 1, 1, &stats), "load fixture");
    const auto stand = mc_reg_block_default_state(mc_reg_find_block("brewing_stand"));
    for (int i = 0; i < stands; ++i) {
        require(apply_block(store, position(i), 0, stand) == Status::ok, "place stand");
    }
    const auto current = [store](int i) {
        Snapshot snap;
        require(read(store, position(i), Kind::brewing_stand, snap) == Status::ok, "read stand");
        return snap;
    };
    const auto run = [&](const char* label, int ticks, int time, int fuel) {
        const auto start = Clock::now();
        for (int t = 0; t < ticks; ++t) require(mc_container_tick(store) >= 0, "tick");
        const auto elapsed = std::chrono::duration<double, std::milli>(Clock::now() - start);
        for (int i = 0; i < stands; ++i) {
            const auto snap = current(i);
            require(snap.brew_time == time && snap.brew_fuel == fuel, "wrong brew timers");
        }
        std::printf("%s %d %d %d %.6f\n", label, stands, ticks, time, elapsed.count() / ticks);
    };
    run("warm", 5, 0, 0);
    run("idle", 300, 0, 0);
    const auto water = potion("minecraft:water");
    const std::array<SlotEdit, 5> ingredients{{
        {0, water}, {1, water}, {2, water}, {3, {"minecraft:nether_wart", 1, {}}},
        {4, {"minecraft:blaze_powder", 1, {}}}}};
    for (int i = 0; i < stands; ++i)
        require(commit(store, position(i), current(i).revision, ingredients) == Status::ok, "fill");
    run("start", 1, 400, 19);
    run("progress", 399, 1, 19);
    run("finish", 1, 0, 19);
    run("spent", 100, 0, 19);
    const auto result = potion("minecraft:awkward");
    for (int i = 0; i < stands; ++i) {
        const auto snap = current(i);
        require(snap.slots[0] == result && snap.slots[1] == result && snap.slots[2] == result &&
                !snap.slots[3].count && !snap.slots[4].count, "wrong potions or material balance");
    }
    forget(store);
}
} // namespace

int main(int argc, char** argv) try {
    require(argc == 2, "pass the fixture region path");
    bench(argv[1]);
} catch (const std::exception& e) {
    std::fprintf(stderr, "FAIL %s\n", e.what());
    return 1;
}
