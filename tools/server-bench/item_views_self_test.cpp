// Exercise the production visibility index, per-observer deltas and component
// comparison without the JVM or sockets. --item-views tests actual packet bytes.
#include <array>
#include <cassert>
#include <cstdio>
#include <random>
#include "../../native/src/net/item_observers.h"

namespace mc::net {
namespace {
using namespace item_views;
enum Code : std::uint8_t { spawned = 1, data = 2, moved = 3, removed = 4 };

void emit(WriteBuffer& out, Code code, std::int32_t id) {
    out.append_u8(code);
    out.append_u8(static_cast<std::uint8_t>(id >> 8));
    out.append_u8(static_cast<std::uint8_t>(id));
}

void spawn(WriteBuffer& out, const Entry& entry) { emit(out, spawned, entry.version.id); }

mc_itemdrop_view row(int id, int cx, int cz) {
    mc_itemdrop_view item{};
    item.entity_id = static_cast<std::uint32_t>(id);
    item.slot = id - 1;
    item.item_id = 17;
    item.count = 3;
    item.x = cx * 16 + 0.5;
    item.y = -59;
    item.z = cz * 16 + 0.5;
    item.flags = MC_ITEMDROP_FLAG_ON_GROUND;
    return item;
}

void check_component_changes() {
    Registry registry;
    auto item = row(1, 0, 0);
    const PlayChunkScope scope{0, 0, 2};
    Membership view;
    std::array<std::uint8_t, 3> components{1, 0, 5};
    auto apply = [&](Code expected) {
        registry.finish();
        Publication pub(registry);
        Membership next;
        const auto& frame = pub.frame(scope, view, next, spawn);
        assert(frame.size() == 3 && frame.data()[0] == expected);
        view = std::move(next);
    };
    registry.observe(item, components);
    apply(spawned);
    const auto prior = registry.generation;
    registry.observe(item, components);
    registry.finish();
    assert(registry.generation == prior);
    components[2] = 6;
    registry.observe(item, components);
    registry.finish(); // the old observer missed this update during a view transition
    registry.observe(item, components);
    apply(data);
    item.item_id = 18;
    registry.observe(item, components);
    apply(data);
    registry.observe(item, {});
    apply(data);
    item.x = 16.5;
    registry.observe(item, {});
    apply(moved);
    apply(removed);
    assert(view->empty());
}

void check_grid() {
    constexpr int clients = 256;
    constexpr int count = 4096;
    Registry registry;
    std::array<Membership, clients> old;
    std::size_t announcements = 0;
    std::size_t comparisons = 0;
    for (int tick = 0; tick < 4; ++tick) {
        // The last tick switches to the small, unindexed branch.
        const int rows = tick == 3 ? 41 : count;
        for (int i = 0; i < rows; ++i) {
            auto sample = row(i + 1, i % 64 - 32, i / 64 - 32);
            if (tick == 2 && i % 11 == 0) sample.x += 16;
            if (tick == 2 && i % 7 == 0) ++sample.count;
            registry.observe(sample, {});
        }
        registry.finish();
        Publication pub(registry);
        for (int i = 0; i < clients; ++i) {
            // Exercise shared output for identical footprints, then distinct
            // previous views converging to a single new one.
            PlayChunkScope scope{(i % 4) * 12 - 18, ((i / 4) % 4) * 12 - 18, 2};
            if (tick == 2 || tick == 3) scope = {-29, -29, 2};
            Membership next;
            const auto& frame = pub.frame(scope, old[i], next, spawn);
            assert(frame.size() % 3 == 0);
            std::array<unsigned, count + 1> ops{};
            for (std::size_t pos = 0; pos < frame.size(); pos += 3) {
                const auto op = frame.data()[pos];
                const int id = frame.data()[pos + 1] * 256 + frame.data()[pos + 2];
                assert(id > 0 && id <= count && op >= spawned && op <= removed);
                const auto flag = 1U << op;
                assert(!(ops[id] & flag));
                ops[id] |= flag;
            }
            for (int id = 1; id <= count; ++id) {
                const int n = id - 1;
                const int cx = n % 64 - 32 + ((tick == 2 && n % 11 == 0) ? 1 : 0);
                const int cz = n / 64 - 32;
                const bool before = contains(old[i], id);
                const bool visible = n < rows && scope.contains(cx, cz);
                assert(contains(next, id) == visible);
                ++comparisons;
                unsigned expected = 0;
                if (visible && !before) expected = 1U << spawned;
                if (!visible && before) expected = 1U << removed;
                if (before && visible && tick >= 2) {
                    if (n % 7 == 0) expected |= 1U << data;
                    if (n % 11 == 0) expected |= 1U << moved;
                }
                assert(expected == ops[id]);
                if (tick == 0 && expected) ++announcements;
            }
            old[i] = std::move(next);
        }
    }
    assert(announcements == 49 * clients);
    std::printf("PASS item view index: %zu decisions, %zu visible initial item/viewer pairs of %d candidate pairs\n",
                comparisons, announcements, clients * count);
}
} // namespace

void append_play_remove_entities(WriteBuffer& output, const std::int32_t* ids, std::size_t count) {
    for (std::size_t i = 0; i < count; ++i) emit(output, removed, ids[i]);
}

void append_play_set_entity_data_item(WriteBuffer& output, std::int32_t id, std::int32_t, std::int32_t,
                                      const std::uint8_t*, std::size_t) {
    emit(output, data, id);
}

void append_play_sync_entity_position(WriteBuffer& output, std::int32_t id, double, double, double,
                                      double, double, double, float, float, bool) {
    emit(output, moved, id);
}
} // namespace mc::net

int main() {
    mc::net::check_component_changes();
    mc::net::check_grid();
}
