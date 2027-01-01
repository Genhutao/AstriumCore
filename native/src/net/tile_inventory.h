#pragma once

#include "ender_window.h"
#include <array>
#include <limits>

// A bounded, big-endian snapshot shared with rt.inventory.TileImage.
// Positions are returned in menu order. A slot difference never contains
// the original entity, so foreign keys cannot be replaced accidentally.
namespace mc::net::tile {
inline constexpr std::size_t kFieldLimit = 2 * 1024 * 1024 + 4096;
inline constexpr std::size_t kEditLimit = kFieldLimit + ender::kMaxBytes + 128;

struct EditBuffer {
    containers::TilePatch patch;
    std::array<containers::SlotEdit, 2 * containers::kMaxSlots> slots{};

    bool decode(std::span<const std::uint8_t> bytes, containers::TileRequest& request) {
        if (bytes.size() > kEditLimit) return false;
        Reader in(bytes.data(), bytes.size());
        for (int i = 0; i < (request.revisions[1] ? 2 : 1); ++i) {
            std::int64_t identity, version;
            if (in.read_i64(identity) != CodecError::none || identity <= 0 ||
                in.read_i64(version) != CodecError::none || version < 0) return false;
            request.incarnations[i] = static_cast<containers::Revision>(identity);
            request.slot_revisions[i] = static_cast<containers::Revision>(version);
        }
        std::uint8_t fields;
        if (in.read_u8(fields) != CodecError::none || fields > 127) return false;
        patch.fields = fields;
        using Patch = containers::TilePatch;
        if (fields & Patch::metadata) {
            std::int32_t length;
            const std::uint8_t* data;
            if (in.read_i32(length) != CodecError::none || length < 4 ||
                static_cast<std::size_t>(length) > kFieldLimit ||
                in.read_bytes(static_cast<std::size_t>(length), data) != CodecError::none) return false;
            patch.values.assign(data, data + length);
        }
        const auto number = [&](int& value, int maximum) {
            std::int32_t n;
            if (in.read_i32(n) != CodecError::none || n < 0 || n > maximum) return false;
            value = n;
            return true;
        };
        if ((fields & Patch::furnace_timers) &&
            (!number(patch.timers.lit_time_remaining, INT16_MAX) ||
             !number(patch.timers.lit_total_time, INT16_MAX) ||
             !number(patch.timers.cooking_time_spent, INT16_MAX) ||
             !number(patch.timers.cooking_total_time, INT16_MAX))) return false;
        if ((fields & Patch::cooldown) && !number(patch.transfer_cooldown, INT32_MAX)) return false;
        if ((fields & Patch::brewing_time) && !number(patch.brew_time, INT16_MAX)) return false;
        if ((fields & Patch::fuel) && !number(patch.brew_fuel, INT8_MAX)) return false;
        std::uint64_t seen = 0;
        std::size_t n = 0;
        while (!in.empty()) {
            if (n >= slots.size() ||
                !ender::read_entry(in, static_cast<int>(slots.size()), true, seen, slots[n])) return false;
            ++n;
        }
        request.slots = std::span(slots).first(n);
        request.change = &patch;
        return true;
    }
};

inline bool encode(const containers::TileView& view, WriteBuffer& out) {
    if (!view.count) return true;
    out.append_u8(static_cast<std::uint8_t>(view.count));
    for (int i = 0; i < view.count; ++i) {
        const auto& part = view.parts[i];
        if (part.entity.size() > 16 * 1024 * 1024) return false;
        out.append_i32(part.position.x);
        out.append_i32(part.position.y);
        out.append_i32(part.position.z);
        out.append_i32(static_cast<std::int32_t>(part.state));
        out.append_i64(static_cast<std::int64_t>(part.revision));
        out.append_i64(static_cast<std::int64_t>(part.incarnation));
        out.append_i64(static_cast<std::int64_t>(part.slot_revision));
        out.append_u8(static_cast<std::uint8_t>(part.size));
        out.append_i32(static_cast<std::int32_t>(part.entity.size()));
        if (!part.entity.empty()) out.append(part.entity.data(), part.entity.size());
    }
    return true;
}
} // namespace mc::net::tile
