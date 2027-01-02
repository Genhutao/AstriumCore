#pragma once

#include <algorithm>
#include <array>
#include <bit>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>
#include "packet.h"
#include "play_state.h"

namespace mc::net::player_views {

inline constexpr double range_blocks = 64.0;

// A move within the same chunk cannot change chunk eligibility. If both the
// old and new player positions of a level fit inside a rectangle whose
// diagonal is at most the tracking radius, no pair can cross the range edge
// either. The caller still reconciles on subscription, epoch or gear changes.
struct MovementBounds {
    struct Bounds {
        double min_x = 0, min_z = 0, max_x = 0, max_z = 0;
        bool started = false, moved = false;

        void include(double x, double z) noexcept {
            if (!started) {
                min_x = max_x = x;
                min_z = max_z = z;
                started = true;
                return;
            }
            min_x = std::min(min_x, x);
            min_z = std::min(min_z, z);
            max_x = std::max(max_x, x);
            max_z = std::max(max_z, z);
        }
    };

    std::array<Bounds, 3> levels{};
    bool crossed = false;

    void observe(int dimension, double old_x, double old_z, double x, double z, int cx, int cz) noexcept {
        if (crossed) return;
        if (dimension < 0 || static_cast<std::size_t>(dimension) >= levels.size()) {
            crossed = true;
            return;
        }
        auto& group = levels[static_cast<std::size_t>(dimension)];
        group.include(x, z);
        if (old_x == x && old_z == z) return;
        if ((static_cast<int>(std::floor(old_x)) >> 4) != cx ||
            (static_cast<int>(std::floor(old_z)) >> 4) != cz) {
            crossed = true;
            return;
        }
        group.moved = true;
        group.include(old_x, old_z);
    }

    bool needs_refresh(bool within_budgets = false) const noexcept {
        if (crossed) return true;
        if (within_budgets) return false;
        for (const auto& group : levels) {
            if (!group.moved) continue;
            const double width = group.max_x - group.min_x;
            const double height = group.max_z - group.min_z;
            if (width * width + height * height > range_blocks * range_blocks) return true;
        }
        return false;
    }
};

// At the last full observer pass, retain the closest player on either
// side of the tracking radius. If every player has moved by less than
// half its own gap, the triangle inequality keeps every pair on its side.
// The saved anchors are never advanced by skipped ticks.
struct RangeMargin {
    double inside2 = 0;
    double outside2 = 4.0 * range_blocks * range_blocks;

    void visit(double distance2) noexcept {
        if (distance2 <= range_blocks * range_blocks) inside2 = std::max(inside2, distance2);
        else outside2 = std::min(outside2, distance2);
    }

    double budget2() const noexcept {
        const double gap = std::min(range_blocks - std::sqrt(inside2), std::sqrt(outside2) - range_blocks);
        // Leave room for rounding at the edge of the playable world.
        const double step = std::max(0.0, gap * .5 - 1.e-7);
        return step * step;
    }
};

struct RangeAnchor {
    double x = 0, z = 0, budget2 = 0;

    bool unchanged(double now_x, double now_z) const noexcept {
        const double dx = now_x - x;
        const double dz = now_z - z;
        return dx * dx + dz * dz <= budget2;
    }
};

constexpr std::size_t slots = 6;
using Wire = std::vector<std::uint8_t>;
using Stacks = std::array<Wire, slots>;
using Uuid = std::array<std::uint8_t, 16>;

// Host-owned. A Java acknowledgement identifies an immutable inventory
// snapshot. Slot versions instead describe the bytes last sent to observers.
struct Equipment {
    Stacks stacks;
    std::array<std::uint64_t, slots> modified{};
    std::int64_t acknowledged = 0;
    std::uint64_t revision = 0;
    std::uint8_t occupied = 0;

    bool replace(Stacks& next, std::int64_t ticket) {
        std::uint8_t changed = 0;
        for (unsigned i = 0; i < slots; ++i) {
            if (stacks[i] != next[i]) changed |= static_cast<std::uint8_t>(1u << i);
        }
        acknowledged = ticket;
        if (!changed) return false;
        ++revision;
        for (unsigned i = 0; i < slots; ++i) {
            auto bit = static_cast<std::uint8_t>(1u << i);
            if (!(changed & bit)) continue;
            modified[i] = revision;
            stacks[i].swap(next[i]);
            if (stacks[i].empty()) occupied &= static_cast<std::uint8_t>(~bit);
            else occupied |= bit;
        }
        return true;
    }

    // Decode completely before changing the acknowledged revision. Invalid or
    // interrupted JNI replies leave the caller able to request the same data.
    bool accept(const Wire& encoded) {
        Reader reader(encoded);
        std::int64_t ticket;
        if (reader.read_i64(ticket) != CodecError::none || ticket <= 0) return false;
        Stacks next;
        for (auto& item : next) {
            std::int32_t length;
            if (reader.read_i32(length) != CodecError::none || length < 0) return false;
            if (!length) continue;
            const std::uint8_t* data = nullptr;
            const auto size = static_cast<std::size_t>(length);
            if (reader.read_bytes(size, data) != CodecError::none) return false;
            Reader stack(data, size);
            std::int32_t count, id;
            if (stack.read_varint(count) != CodecError::none || count <= 0 ||
                    stack.read_varint(id) != CodecError::none || id <= 0 || stack.remaining() < 2) return false;
            item.assign(data, data + size);
        }
        return reader.empty() && replace(next, ticket);
    }

    std::uint8_t mask(std::uint64_t seen) const noexcept {
        if (seen == revision) return 0;
        if (!seen) return occupied;
        std::uint8_t delta = 0;
        for (unsigned i = 0; i < slots; ++i) {
            if (modified[i] > seen) delta |= static_cast<std::uint8_t>(1u << i);
        }
        return delta;
    }

    void encode(WriteBuffer& out, std::int32_t entity, std::uint64_t seen) const {
        auto changed = mask(seen);
        if (!changed) return;
        WriteBuffer payload;
        payload.append_varint(entity);
        while (changed) {
            const unsigned i = std::countr_zero(changed);
            changed &= static_cast<std::uint8_t>(changed - 1u);
            payload.append_u8(static_cast<std::uint8_t>(i | (changed ? 0x80u : 0u)));
            if (stacks[i].empty()) payload.append_u8(0);
            else payload.append(stacks[i].data(), stacks[i].size());
        }
        packet_append(out, kPlayClientboundSetEquipment, payload.raw());
    }
};

struct Seen {
    std::int32_t id;
    std::uint32_t epoch;
    std::uint64_t equipment;
    std::uint64_t pairing;
    std::uint8_t hand;
};

// All mutations and reads share the receiving connection's mob_publish_mutex.
// Keep only successful pairings. Tab-list profiles are independent of distance.
struct Observer {
    std::vector<Seen> players;
    std::vector<Uuid> hidden;
    std::uint64_t next_pairing = 0;
    std::uint64_t own_equipment = 0;

    bool hides(const std::uint8_t* uuid) const noexcept {
        return std::any_of(hidden.begin(), hidden.end(), [&](const Uuid& test) {
            return std::memcmp(test.data(), uuid, test.size()) == 0;
        });
    }

    auto lower(std::int32_t id) const {
        return std::lower_bound(players.begin(), players.end(), id,
                [](const Seen& entry, std::int32_t wanted) { return entry.id < wanted; });
    }

    std::uint64_t pairing(std::int32_t id, std::uint32_t epoch) const {
        const auto found = lower(id);
        return found != players.end() && found->id == id && found->epoch == epoch ? found->pairing : 0;
    }

    // A single viewer's movement batch normally visits subjects in roughly
    // increasing order. Reuse the last lower bound on contiguous runs, and
    // fall back to binary search for sparse movement or reordered logins.
    // A cursor lives only for this immutable publication snapshot.
    std::uint64_t pairing(std::int32_t id, std::uint32_t epoch, std::size_t& cursor) const {
        if (cursor > players.size() || (cursor && players[cursor - 1].id >= id)) {
            cursor = static_cast<std::size_t>(lower(id) - players.begin());
        } else if (cursor < players.size() && players[cursor].id < id) {
            ++cursor;
            if (cursor < players.size() && players[cursor].id < id)
                cursor = static_cast<std::size_t>(lower(id) - players.begin());
        }
        if (cursor == players.size()) return 0;
        const auto& entry = players[cursor];
        return entry.id == id && entry.epoch == epoch ? entry.pairing : 0;
    }

    void remove(WriteBuffer& out, std::int32_t id) {
        const auto found = lower(id);
        if (found != players.end() && found->id == id) {
            append_play_remove_entities(out, &id, 1);
            players.erase(found);
        }
    }

    void reset(WriteBuffer& out) {
        if (!players.empty()) {
            std::vector<std::int32_t> ids;
            ids.reserve(players.size());
            for (const auto& entry : players) ids.push_back(entry.id);
            append_play_remove_entities(out, ids.data(), ids.size());
            players.clear();
        }
        own_equipment = 0;
    }
};

inline void append_hand(WriteBuffer& out, std::int32_t id, std::uint8_t value) {
    WriteBuffer payload;
    payload.append_varint(id);
    payload.append_u8(8); // LivingEntity.DATA_LIVING_ENTITY_FLAGS
    payload.append_u8(0); // BYTE
    payload.append_u8(value);
    payload.append_u8(0xff);
    packet_append(out, kPlayClientboundSetEntityData, payload.raw());
}

} // namespace mc::net::player_views
