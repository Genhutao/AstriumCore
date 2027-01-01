// Build with -std=c++20 -O2 -I native/src -I native/include and link the
// bridge. This uses only the existing C entry points so the same executable
// can measure older builds. Keep MCCHAJIAN_MODS_DIR unset.
#include "datapack/datapack.h"
#include "world/furnace_data.h"
#include "world/furnace_rules.h"

#include <array>
#include <atomic>
#include <barrier>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <thread>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;
struct Query {
    const char* item;
    int id;
    int family;
};
constexpr int count = 512;
using Requests = std::array<Query, count>;

Requests build_queries() {
    Requests queries{};
    std::uint32_t seed = 113;
    for (auto& q : queries) {
        seed = seed * 1664525u + 1013904223u;
        // Half of the requests are typical furnace inputs, the other half
        // are misses. Keep results identical across builds that used only the
        // first alternative of the equipment-to-nugget recipes.
        static const char* const hot[] = {
            "minecraft:raw_iron", "minecraft:salmon", "minecraft:sand", "minecraft:oak_log",
            "minecraft:iron_pickaxe", "minecraft:cod", "minecraft:coal", "minecraft:wet_sponge"};
        const int slot = static_cast<int>((seed >> 1) & 7);
        if (seed & 1) {
            q.item = hot[slot];
            q.id = furnace_item_id_by_name(q.item);
            constexpr int families[]{1, 2, 0, 0, 1, 0, 0, 0};
            q.family = families[slot];
        } else {
            static const char* const misses[]{
                "minecraft:stick", "minecraft:charcoal", "minecraft:diamond_sword", "minecraft:tuff",
                "minecraft:sugar", "minecraft:bread", "minecraft:bowl", "minecraft:glass",
                "minecraft:lava_bucket", "minecraft:sponge", "minecraft:coal", "minecraft:torch",
                "minecraft:oak_sapling", "minecraft:emerald", "minecraft:string", "minecraft:paper"};
            q.item = misses[(seed >> 8) & 15];
            q.id = furnace_item_id_by_name(q.item);
            q.family = static_cast<int>((seed >> 24) % 3);
        }
        if (!q.item || q.id <= 0) std::abort();
    }
    return queries;
}

template<bool ByName>
std::uint64_t run(const Requests& requests, int ops, int offset) {
    std::uint64_t sum = 0;
    char result[MC_DP_RECIPE_ITEM_MAX];
    for (int i = 0; i < ops; ++i) {
        const auto& q = requests[(i + offset) & (count - 1)];
        if constexpr (ByName) {
            int amount = 0;
            if (furnace_find_recipe(q.family, q.item, result, sizeof(result), &amount))
                sum += static_cast<unsigned>(amount + result[10]);
        } else {
            sum += furnace_item_is_smeltable_id(q.id, q.family);
        }
    }
    return sum;
}

template<bool ByName>
void measure(const Requests& requests, int threads, int ops) {
    std::atomic<std::uint64_t> total{};
    Clock::time_point start;
    std::barrier ready(threads, [&]() noexcept { start = Clock::now(); });
    std::vector<std::thread> readers;
    for (int i = 0; i < threads; ++i) {
        readers.emplace_back([&, i] {
            const auto warm = run<ByName>(requests, count * 20, i * 17);
            if (!warm) std::abort();
            ready.arrive_and_wait();
            total.fetch_add(run<ByName>(requests, ops, i * 17), std::memory_order_relaxed);
        });
    }
    for (auto& worker : readers) worker.join();
    const double nanos = std::chrono::duration<double, std::nano>(Clock::now() - start).count();
    std::printf("%s %d %d %llu %.3f\n", ByName ? "name" : "id", threads, ops,
                static_cast<unsigned long long>(total.load()), nanos / (ops * threads));
}
} // namespace

int main() {
    if (mc_datapack_recipes_load_vanilla() <= 0) return 1;
    const auto requests = build_queries();
    for (const int threads : {1, 4}) {
        measure<true>(requests, threads, 1048576 / threads);
        measure<false>(requests, threads, 1048576 / threads);
    }
}
