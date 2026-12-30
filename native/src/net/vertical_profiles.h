#pragma once

#include <cmath>
#include <cstdint>

#include "../../gen/vertical_profiles.gen.h"

namespace mc::net::vertical {

inline std::uint8_t index_of(std::uint32_t state) noexcept {
    return state < detail::index.size() ? detail::index[state] : 0;
}

inline bool full_collision(std::uint32_t state) noexcept {
    return state < detail::index.size() &&
        (detail::solid[state >> 6] & (std::uint64_t{1} << (state & 63U))) != 0;
}

inline bool is_lower(std::uint32_t state) noexcept {
    const auto& profile = detail::profiles[index_of(state)];
    return ((state - profile.first) & profile.stride) != 0;
}

inline std::uint32_t opposite(std::uint32_t state) noexcept {
    const auto& profile = detail::profiles[index_of(state)];
    if (profile.stride == 0) return 0;
    return profile.first + ((state - profile.first) ^ profile.stride);
}

// Both sides use three lower choices (air, solid, matching lower door)
// and two upper choices (air, solid). An unrelated open door is not a partner.
inline int obstruction(std::uint32_t held, std::uint32_t low, std::uint32_t high) noexcept {
    const bool partner = is_lower(low) && index_of(low) == index_of(held);
    return (partner ? 4 : full_collision(low) ? 2 : 0) + (full_collision(high) ? 1 : 0);
}

// Sample 1..36 encodes horizontal direction and the hit relative to the new cell.
// Keep an exact center distinct from either side of the hinge.
inline std::uint8_t sample(float yaw, float local_x, float local_z) noexcept {
    if (!std::isfinite(yaw) || !std::isfinite(local_x) || !std::isfinite(local_z)) return 0;
    const auto turn = static_cast<int>(std::floor(std::fmod(yaw, 360.0f) / 90.0f + 0.5f)) & 3;
    const auto zone = [](float offset) { return offset < 0.5f ? 0 : offset == 0.5f ? 1 : 2; };
    return static_cast<std::uint8_t>(1 + turn * 9 + zone(local_x) * 3 + zone(local_z));
}

inline std::uint32_t lower(std::uint32_t held, std::uint8_t hit, bool powered, int left, int right) noexcept {
    const auto& profile = detail::profiles[index_of(held)];
    if (held == 0 || profile.base != held || !hit || hit > 36 ||
        left < 0 || left >= 6 || right < 0 || right >= 6) return 0;
    if (profile.stride == 1) return held;
    const int turn = (hit - 1) / 9;
    const auto mask = detail::hinges[turn * 36 + left * 6 + right];
    const int hinge = (mask >> ((hit - 1) % 9)) & 1;
    const int shift = detail::shifts[turn * 4 + (powered ? 2 : 0) + hinge];
    return static_cast<std::uint32_t>(static_cast<int>(held) + shift);
}

} // namespace mc::net::vertical
