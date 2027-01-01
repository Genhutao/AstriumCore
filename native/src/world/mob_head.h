#pragma once

#include <cstdint>
#include <memory>
#include <span>
#include <vector>

#include "item_stack_limits.h"

namespace mc::mobs {

// The Java item codec owns the registry-dependent patch. Keep a single
// immutable 774 Slot for save, spawn, durability changes and late observers.
// The common empty case neither allocates nor copies an item every tick.
using HeadBytes = std::vector<std::uint8_t>;
using HeadItem = std::shared_ptr<const HeadBytes>;
inline constexpr std::size_t max_head_bytes = 32768;

inline bool valid_head(std::span<const std::uint8_t> bytes) noexcept {
    if (bytes.empty() || bytes.size() > max_head_bytes) return false;
    const auto number = [&]() -> int {
        int n = 0;
        for (int shift = 0; shift <= 14 && !bytes.empty(); shift += 7) {
            const int b = bytes.front();
            bytes = bytes.subspan(1);
            n |= (b & 127) << shift;
            if (!(b & 128)) return shift && !b ? -1 : n;
        }
        return -1;
    };
    const int count = number();
    if (count < 1 || count > 99) return false;
    const int id = number();
    if (id <= 0 || id >= static_cast<int>(std::size(item_limits::sizes))) return false;
    const int added = number(), removed = number();
    if (added < 0 || removed < 0 || added + removed > 256 ||
        static_cast<std::size_t>(added + removed) > bytes.size()) return false;
    if (!added && !removed) return bytes.empty() && count <= item_limits::sizes[id];
    return true;
}

// Default membership of the backend burn_in_daylight entity type tag.
// Fire immunity is independent, e.g. the wither skeleton.
inline bool default_sunlight(int type) noexcept {
    switch (type) {
        case 16: case 38: case 99: case 115: case 128: case 146:
        case 150: case 151: case 152: case 153:
            return true;
        default: return false;
    }
}

struct HeadState {
    HeadItem item;
    std::int8_t sunlight = -1;
    bool changed() const noexcept { return item || sunlight >= 0; }
    bool burns(int type) const noexcept {
        return sunlight < 0 ? default_sunlight(type) : sunlight != 0;
    }
    bool valid() const noexcept {
        return sunlight >= -1 && sunlight <= 1 && (!item || valid_head(*item));
    }
};

bool edit_head(int dimension, int wire, int op, HeadBytes& value);
HeadItem head_item(std::uint32_t wire);

} // namespace mc::mobs
