#pragma once

#include <cmath>
#include <cstdint>

#include "../../gen/placement_profiles.gen.h"

namespace mc::net::placement {

// Positive is a concrete candidate, zero delegates to the existing item resolver,
// negative means the sampled placement is unavailable in this context.
inline constexpr int rejected = -1;

inline bool source_water(std::uint32_t state) noexcept {
    return state < detail::by_default.size() &&
           (detail::water[state >> 6] & (std::uint64_t{1} << (state & 63U))) != 0;
}

inline int oriented(std::uint32_t held, std::uint32_t target, int face, float yaw,
                    float cursor_y) noexcept {
    if (held >= detail::by_default.size()) return 0;
    const auto code = detail::by_default[held];
    if (code == 0) return 0;
    if (face < 0 || face > 5 || !std::isfinite(yaw) || !std::isfinite(cursor_y)) return rejected;
    // Reduce before the conversion to int, including for finite but enormous packet rotations.
    const auto heading = std::fmod(yaw, 360.0f);
    const int turn = static_cast<int>(std::floor(heading / 90.0f + 0.5f)) & 3;
    const int index = (source_water(target) ? 48 : 0) + (cursor_y > 0.5f ? 24 : 0) + face * 4 + turn;
    const int delta = detail::shapes[detail::models[code].shape][index];
    return delta == -128 ? rejected : static_cast<int>(held) + delta;
}

inline int combine(std::uint32_t held, std::uint32_t existing, int face, float cursor_y,
                   bool direct, bool secondary) noexcept {
    if (held >= detail::by_default.size() || existing >= detail::by_default.size()) return 0;
    const auto& model = detail::models[detail::by_default[held]];
    if (model.count == 0) return 0;
    const int position = static_cast<int>(existing) - static_cast<int>(held) - model.first;
    if (position < 0 || position >= model.count) return 0;
    if (face < 0 || face > 5 || !std::isfinite(cursor_y)) return rejected;
    const int index = (direct ? 0 : 24) + (secondary ? 12 : 0) + (cursor_y > 0.5f ? 6 : 0) + face;
    const int delta = detail::merges[detail::slots[model.slot + position]][index];
    return delta == -128 ? rejected : static_cast<int>(existing) + delta;
}

} // namespace mc::net::placement
