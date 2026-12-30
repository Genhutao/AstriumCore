// Directly exercise the production merge pass. The test installs a local
// callback for fixture patches only. No host, sockets or JVM are required.
#include <cassert>
#include <cstdio>
#include <cstring>
#include <algorithm>
#include "../../native/src/bridge/itemdrop.h"

namespace mcchajian::bridge::hot {
ItemDropBlock g_itemdrop_block{};
}
using namespace mcchajian::bridge::hot;
using mc::item_limits::by_id;
using mc::item_limits::by_name;

static_assert(by_name("minecraft:diamond_sword") == 1 && by_name("elytra") == 1);
static_assert(by_name("minecraft:snowball") == 16 && by_name("egg") == 16);
static_assert(by_name("minecraft:apple") == 64 && by_name("other:egg") == 64);
static_assert(by_id(-1) == 64 && by_id(1505) == 64);

namespace {
struct Hooks final : ItemDropLifecycle {
    bool listen = false;
    bool cancel = false;
    int calls = 0;
    int override_limit = 0;
    bool merge_listeners() noexcept override { return listen; }
    bool expire(int, int, int) noexcept override { return true; }
    int component_limit(int, int) noexcept override { return override_limit; }
    bool merge(int source, int, int target, int, int) noexcept override {
        assert(g_itemdrop_block.extra[source].count <= g_itemdrop_block.extra[target].count);
        ++calls;
        return !cancel;
    }
};

void drop(int slot, int id, int count, int cap = 0) {
    auto& b = g_itemdrop_block;
    b.active[slot / 64] |= std::uint64_t{1} << (slot % 64);
    b.core[slot] = {};
    b.core[slot].id = static_cast<std::uint32_t>(slot + 1);
    auto& e = b.extra[slot];
    e = {};
    e.item_id = id;
    e.count = count;
    if (cap) {
        const std::uint8_t patch[]{1, 0, 1, static_cast<std::uint8_t>(cap)};
        std::memcpy(b.nbt[slot], patch, sizeof(patch));
        e.nbt_len = sizeof(patch);
    }
}

void pair(int item, int a, int b, int cap = 0) {
    drop(0, item, a, cap);
    drop(1, item, b, cap);
    const auto maximum = cap ? cap : by_id(item);
    const bool should_merge = a + b <= maximum && std::max(a, b) < 64;
    const int destination = a < b ? 1 : 0;
    itemdrop_merge_pass();
    const auto expected = should_merge ? std::min(64, a + b) : std::max(a, b);
    const auto& state = g_itemdrop_block;
    assert(state.extra[destination].count == expected);
    assert(state.extra[1 - destination].count == a + b - expected);
    assert(itemdrop_active_count_impl() == (a + b == expected ? 1 : 2));
}
} // namespace

int main() {
    auto& b = g_itemdrop_block;
    b.header.timeout_ticks = MC_ITEMDROP_TIMEOUT_TICKS;
    Hooks hooks;
    itemdrop_events = &hooks;
    int counts[65]{};
    for (int id = 1; id <= 1504; ++id) {
        auto limit = by_id(id);
        assert(limit == 1 || limit == 16 || limit == 64);
        ++counts[limit];
        pair(id, 1, 1);
        pair(id, 1, std::max(1, limit - 1));
        pair(id, limit, 1);
    }
    assert(counts[1] == 244 && counts[16] == 49 && counts[64] == 1211);
    for (int cap = 1; cap <= 99; ++cap) {
        pair(1, 1, 1, cap);
        pair(1, 30, 40, cap);
        pair(1, 45, 7, cap);
        pair(1, 63, 1, cap);
    }
    for (const auto value : {0, 100, 127, 128, 255}) {
        const std::uint8_t patch[]{1, 0, 1, static_cast<std::uint8_t>(value)};
        assert(itemdrop_limit(1, patch, sizeof(patch), 0, 1) == 1);
        assert(itemdrop_limit(1, patch, 3, 0, 1) == 1);
    }
    // Simulate the codec returning a limit after custom_data. Unknown or
    // malformed patches must never be silently treated as stackable.
    const std::uint8_t custom[]{2, 0, 0, 10, 0, 1, 7};
    for (int value : {-1, 0, 1, 7, 99, 100}) {
        hooks.override_limit = value;
        int expected = value == 0 ? 64 : (value < 1 || value > 99) ? 1 : value;
        assert(itemdrop_limit(1, custom, sizeof(custom), 0, 1) == expected);
    }
    std::puts("PASS 1504 prototypes, 99 explicit limits, malformed patches and partial merge conservation");

    hooks.listen = true;
    hooks.cancel = true;
    for (int i = 0; i < static_cast<int>(kItemDropCapacity); ++i) drop(i, 1, 1);
    itemdrop_merge_pass();
    assert(itemdrop_active_count_impl() == static_cast<int>(kItemDropCapacity));
    assert(hooks.calls == static_cast<int>(kItemDropCapacity) - 1);
    hooks.cancel = false;
    hooks.calls = 0;
    itemdrop_merge_pass();
    assert(itemdrop_active_count_impl() == 64);
    assert(hooks.calls == static_cast<int>(kItemDropCapacity) - 64);
    int remaining = 0;
    for (const auto& e : b.extra) remaining += e.count;
    assert(remaining == static_cast<int>(kItemDropCapacity));
    std::puts("PASS dense 4096-row veto and retry, bounded events and exact inventory conservation");
}
