#pragma once

#include <array>
#include <cstdint>
#include <span>

#include "packet.h"

namespace mc::net::modern778 {

// Only for the explicit 26.3 view of an immutable 26.4 noise world.
// A missing entry invalidates any chunk that uses it. Never map to air.
class Projection777 {
public:
    static constexpr std::size_t map_size = 12 + 2 * (37840 + 68);
    static constexpr std::uint16_t unavailable = 65535;
    bool load(std::span<const std::uint8_t> bytes);
    int display(int state) const noexcept {
        if (!loaded_ || state < 0 || static_cast<std::size_t>(state) >= states_.size()) return -1;
        const auto id = states_[static_cast<std::size_t>(state)];
        return id == unavailable ? -1 : id;
    }
    bool append_chunk(WriteBuffer& out, std::span<const std::uint8_t> source) const;

private:
    bool loaded_ = false;
    std::array<std::uint16_t, 37840> states_{};
    std::array<std::uint16_t, 68> biomes_{};
};

std::int64_t biome_seed_777(std::int64_t seed);

}  // namespace mc::net::modern778
