#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <map>
#include <memory>
#include <span>
#include <unordered_map>
#include <vector>
#include <utility>
#include "play_chunk_scope.h"
#include "play_state.h"
#include "../bridge/itemdrop.h"

namespace mc::net::item_views {

// Payload and motion change independently. A skipped tick (view transition,
// backpressure) cannot lose an update, even if the count remained the same.
struct Seen {
    std::int32_t id = 0;
    std::uint64_t data = 0, motion = 0;
    bool operator==(const Seen&) const = default;
};

using Sight = std::vector<Seen>;
using Membership = std::shared_ptr<const Sight>;

inline bool contains(const Membership& visible, std::int32_t id) {
    if (!visible) return false;
    const auto it = std::lower_bound(visible->begin(), visible->end(), id,
        [](const Seen& previous, auto wire) { return previous.id < wire; });
    return it != visible->end() && it->id == id;
}

inline void remove_all(WriteBuffer& out, const Membership& visible) {
    if (!visible || visible->empty()) return;
    std::vector<std::int32_t> removed;
    removed.reserve(visible->size());
    for (const auto& item : *visible) removed.push_back(item.id);
    append_play_remove_entities(out, removed.data(), removed.size());
}

struct Entry {
    Seen version;
    mc_itemdrop_view view{};
    std::vector<std::uint8_t> patch;
    mc::drops::PatchPin large;
    int cx = 0, cz = 0;
    double x = 0, y = 0, z = 0;
    bool observed = false;

    void metadata(WriteBuffer& out) const {
        const auto& bytes = large ? large->bytes : patch;
        append_play_set_entity_data_item(out, version.id, view.count, view.item_id, bytes.data(), bytes.size());
    }
    void movement(WriteBuffer& out) const {
        append_play_sync_entity_position(out, version.id, view.x, view.y, view.z,
                view.vx, view.vy, view.vz, 0, 0, (view.flags & MC_ITEMDROP_FLAG_ON_GROUND) != 0);
    }
};

struct Registry {
    std::unordered_map<std::int32_t, Entry> entries;
    std::uint64_t generation = 1;
    std::uint64_t tick = 1;
    bool deferred = false;

    // Called once per live row in this dimension. No per-tick patch allocation
    // for unchanged stacks. An item moving across a chunk edge is sent promptly.
    void observe(const mc_itemdrop_view& sample, std::span<const std::uint8_t> patch,
                 mc::drops::PatchPin large = {}) {
        const auto id = static_cast<std::int32_t>(sample.entity_id);
        auto [iterator, fresh] = entries.try_emplace(id);
        auto& item = iterator->second;
        const auto& prior = item.view;
        const int cx = static_cast<int>(std::floor(sample.x)) >> 4;
        const int cz = static_cast<int>(std::floor(sample.z)) >> 4;
        // Pins identify immutable snapshots, even if a plugin changes a stack
        // without changing its encoded length. No per-tick scan of full boxes.
        const bool components = large != item.large || (!large && (patch.size() != item.patch.size() ||
                (!patch.empty() && std::memcmp(item.patch.data(), patch.data(), patch.size()) != 0)));
        const bool changed = fresh || prior.count != sample.count || prior.item_id != sample.item_id || components;
        const bool crossed = item.cx != cx || item.cz != cz;
        const bool grounded = ((prior.flags ^ sample.flags) & MC_ITEMDROP_FLAG_ON_GROUND) != 0;
        const auto square = [](double x) { return x * x; };
        const auto distance = square(sample.x - item.x) + square(sample.y - item.y) + square(sample.z - item.z);
        const auto impulse = square(sample.vx - prior.vx) + square(sample.vy - prior.vy) + square(sample.vz - prior.vz);
        const bool moving = distance > 1e-6 || impulse > 1e-6;
        const bool sync = fresh || crossed || grounded || impulse > 0.015625 ||
                (moving && (tick - item.version.motion >= 10 || distance >= 4));
        if (changed || sync) ++generation;
        if (components) {
            if (large) item.patch.clear();
            else item.patch.assign(patch.begin(), patch.end());
            item.large = std::move(large);
        }
        if (changed) item.version.data = tick;
        if (sync) {
            item.version.motion = tick;
            item.x = sample.x;
            item.y = sample.y;
            item.z = sample.z;
        }
        item.version.id = id;
        item.cx = cx;
        item.cz = cz;
        item.view = sample;
        item.observed = true;
    }

    void finish() {
        for (auto it = entries.begin(); it != entries.end();) {
            if (!it->second.observed) {
                it = entries.erase(it);
                ++generation;
            } else {
                it->second.observed = false;
                ++it;
            }
        }
        ++tick;
    }
};

// One lazy chunk index per dimension per publication. Nearby observers sharing
// a sent footprint reuse both the immutable state and the encoded packet batch.
class Publication {
    struct Group {
        Membership next, previous;
        WriteBuffer output;
        bool built = false;
    };
    const Registry& registry_;
    std::map<PlayChunkScope, Group> groups_;
    std::vector<const Entry*> index_;

    Membership collect(PlayChunkScope scope) {
        auto result = std::make_shared<Sight>();
        const auto visit = [&](const Entry& row) {
            if (scope.contains(row.cx, row.cz)) result->push_back(row.version);
        };
        if (registry_.entries.size() < 64) {
            for (const auto& entry : registry_.entries) visit(entry.second);
        } else {
            if (index_.empty()) {
                index_.reserve(registry_.entries.size());
                for (const auto& entry : registry_.entries) index_.push_back(&entry.second);
                std::sort(index_.begin(), index_.end(),
                        [](auto* a, auto* b) { return a->cx < b->cx; });
            }
            const auto lo = static_cast<std::int64_t>(scope.cx) - scope.radius - 1;
            const auto hi = static_cast<std::int64_t>(scope.cx) + scope.radius + 1;
            auto row = std::lower_bound(index_.begin(), index_.end(), lo,
                    [](const auto* item, auto x) { return item->cx < x; });
            for (; row != index_.end() && (*row)->cx <= hi; ++row) visit(**row);
        }
        std::sort(result->begin(), result->end(),
                [](const Seen& a, const Seen& b) { return a.id < b.id; });
        return result;
    }

public:
    explicit Publication(const Registry& registry) : registry_(registry) {}

    template <typename Spawn>
    const WriteBuffer& frame(PlayChunkScope scope, const Membership& previous,
                             Membership& next, Spawn append_spawn) {
        auto& group = groups_[scope];
        if (!group.next) group.next = collect(scope);
        next = group.next;
        if (group.built && group.previous == previous) return group.output;
        auto& output = group.output;
        output.clear();
        group.previous = previous;
        group.built = true;
        if (previous && *previous == *next) return output;
        std::vector<std::int32_t> removed;
        std::size_t cursor = 0;
        const auto has_old = [&]() { return previous && cursor < previous->size(); };
        for (const auto& item : *next) {
            while (has_old() && (*previous)[cursor].id < item.id) {
                removed.push_back((*previous)[cursor++].id);
            }
            if (!has_old() || (*previous)[cursor].id != item.id) {
                append_spawn(output, registry_.entries.at(item.id));
                continue;
            }
            const auto& old = (*previous)[cursor++];
            if (old == item) continue;
            const auto& row = registry_.entries.at(item.id);
            if (old.data != item.data) row.metadata(output);
            if (old.motion != item.motion) row.movement(output);
        }
        while (has_old()) removed.push_back((*previous)[cursor++].id);
        if (!removed.empty()) append_play_remove_entities(output, removed.data(), removed.size());
        return output;
    }
};

} // namespace mc::net::item_views
