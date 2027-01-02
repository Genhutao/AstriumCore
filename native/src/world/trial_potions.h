#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>

namespace mc::mobs::trials {

inline constexpr int silverfish = 114;
inline constexpr int slime = 117;

// A cramming limit of zero disables the cap. Both rolls ignore the amplifier.
inline int slime_count(int limit, int nearby) noexcept {
    return limit < 1 ? 2 : (std::clamp)(limit - nearby, 0, 2);
}
inline int infested_count(double roll, std::uint64_t random) noexcept {
    return roll <= .1 ? 1 + static_cast<int>(random & 1u) : 0;
}

struct Launch { double x,y,z; };

// Rotate the victim's look vector within a horizontal half-circle.
inline Launch silverfish_velocity(float yaw, float pitch, double turn) noexcept {
    constexpr double radians = 3.14159265358979323846 / 180.;
    const double direction = (yaw + (turn - .5) * 180.) * radians;
    const double tilt = pitch * radians;
    return {-.3 * std::cos(tilt) * std::sin(direction), -.45 * std::sin(tilt),
            .3 * std::cos(tilt) * std::cos(direction)};
}

} // namespace mc::mobs::trials
