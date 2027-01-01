#pragma once

#include <compare>
#include <cstdint>

namespace mc::net {

// The same rounded view is used for chunk publication and entity visibility.
// A zero radius means that the connection has not finished sending the view.
struct PlayChunkScope {
    int cx = 0, cz = 0, radius = 0;
    int prior_cx = 0, prior_cz = 0, prior_radius = 0;
    auto operator<=>(const PlayChunkScope&) const = default;

    // During an incremental send keep the overlap live. Dropping the entire
    // view loses relative deltas for actors that never actually left it.
    constexpr PlayChunkScope retained_from(PlayChunkScope old) const noexcept {
        if (old.radius <= 0 || radius <= 0) return {};
        return {cx, cz, radius, old.cx, old.cz, old.radius};
    }

    constexpr bool covers(int x, int z) const noexcept {
        return within(cx, cz, radius, x, z);
    }

    constexpr bool contains(int x, int z) const noexcept {
        return covers(x, z) && (!prior_radius || within(prior_cx, prior_cz, prior_radius, x, z));
    }

private:
    static constexpr bool within(int center_x, int center_z, int distance, int x, int z) noexcept {
        if (distance <= 0) return false;
        auto dx = static_cast<std::int64_t>(x) - center_x;
        auto dz = static_cast<std::int64_t>(z) - center_z;
        if (dx < 0) dx = -dx;
        if (dz < 0) dz = -dz;
        const auto r = static_cast<std::int64_t>(distance);
        if (dx > r + 1 || dz > r + 1) return false;
        dx = dx > 2 ? dx - 2 : 0;
        dz = dz > 2 ? dz - 2 : 0;
        return dx * dx + dz * dz < r * r;
    }
};

} // namespace mc::net
