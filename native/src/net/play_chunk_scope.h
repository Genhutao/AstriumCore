#pragma once

#include <compare>
#include <cstdint>

namespace mc::net {

// The same rounded view is used for chunk publication and entity visibility.
// A zero radius means that the connection has not finished sending the view.
struct PlayChunkScope {
    int cx = 0, cz = 0, radius = 0;
    auto operator<=>(const PlayChunkScope&) const = default;

    constexpr bool contains(int x, int z) const noexcept {
        if (radius <= 0) return false;
        auto dx = static_cast<std::int64_t>(x) - cx;
        auto dz = static_cast<std::int64_t>(z) - cz;
        if (dx < 0) dx = -dx;
        if (dz < 0) dz = -dz;
        const auto r = static_cast<std::int64_t>(radius);
        if (dx > r + 1 || dz > r + 1) return false;
        dx = dx > 2 ? dx - 2 : 0;
        dz = dz > 2 ? dz - 2 : 0;
        return dx * dx + dz * dz < r * r;
    }
};

} // namespace mc::net
