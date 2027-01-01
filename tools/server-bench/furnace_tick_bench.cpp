// Compile against the matching C++ bridge headers/library. Pass a fixture
// region directory containing chunk (0,0). Only the in-memory copy is edited.
#include "bridge/blockentity.h"
#include "datapack/datapack.h"
#include "bridge/store.h"
#include "mcchajian/registry/api.h"

#include <array>
#include <chrono>
#include <cstdio>
#include <memory>
#include <stdexcept>
#include <vector>

namespace {
using namespace mc::containers;
using Clock = std::chrono::steady_clock;
constexpr int count = 256;

void require(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

Position position(int index) { return {index & 15, 200, index >> 4}; }

Snapshot read_one(mc_chunk_store* store, int i) {
    Snapshot snap;
    require(read(store, position(i), Kind::furnace, snap) == Status::ok, "read");
    return snap;
}

void bench(const char* region) {
    std::unique_ptr<mc_chunk_store, decltype(&mc_store_destroy)> owner(mc_store_create(), mc_store_destroy);
    auto* store = owner.get();
    mc_store_stats stats{};
    require(store && mc_store_load_region(store, region, 0, 0, 1, 1, &stats) == 0, "load");
    require(mc_datapack_recipes_load_vanilla() > 0, "recipes");
    const auto furnace = mc_reg_block_default_state(mc_reg_find_block("furnace"));
    require(kind_of_state(furnace) == Kind::furnace, "furnace state");
    for (int i = 0; i < count; ++i) {
        require(apply_block(store, position(i), 0, furnace) == Status::ok, "place");
    }

    std::vector<FurnaceTickChange> changes;
    const auto run = [&](const char* label, int ticks, int expected) {
        int modified = 0;
        const auto begin = Clock::now();
        for (int t = 0; t < ticks; ++t) modified += tick_furnaces(store, changes);
        const double ms = std::chrono::duration<double, std::milli>(Clock::now() - begin).count();
        require(modified == expected * ticks, "missing change");
        std::printf("%s %d %d %d %.6f\n", label, count, ticks, modified, ms / ticks);
    };
    run("idle_warm", 5, 0);
    run("idle", 300, 0);
    const std::array<SlotEdit, 2> items{{
        {0, {"minecraft:raw_iron", 16, {}}}, {1, {"minecraft:coal", 2, {}}}}};
    for (int i = 0; i < count; ++i) {
        require(commit(store, position(i), read_one(store, i).revision, items) == Status::ok, "insert");
    }
    run("ignite", 1, count);
    run("progress", 198, count);
    run("finish", 1, count);
    run("steady", 600, count);
    for (int i = 0; i < count; ++i) {
        const auto result = read_one(store, i);
        require(result.slots[0].count == 12 && result.slots[1].count == 1 &&
                result.slots[2].id == "minecraft:iron_ingot" && result.slots[2].count == 4 &&
                result.timers.lit_time_remaining == 801 && !result.timers.cooking_time_spent,
                "wrong fuel balance or output");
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
