#pragma once

#include <cstdint>
#include <limits>
#include "../../gen/blast_resistance.gen.h"

namespace mc::blast {

// Immutable official 1.21.11 state data. Never alias a runtime/mod state to
// air: a ray stops at unknown data and the caller must leave that block intact.
inline constexpr bool known(std::uint32_t state) noexcept {
    return state < index::states;
}

namespace detail {
inline constexpr index::Entry get(std::uint32_t state) noexcept {
    if (!known(state)) return {(std::numeric_limits<float>::infinity)(), 0};
    constexpr auto mask = (1u << index::shift) - 1u;
    const auto base = static_cast<unsigned>(index::pages[state >> index::shift]) << index::shift;
    return index::entries[index::codes[base + (state & mask)]];
}
} // namespace detail

// max(block.getExplosionResistance(), fluidState.getExplosionResistance()).
// The caller skips the entire resistance cost for air(), but still charges
// the fixed cost for zero-resistance non-air states such as flowers.
inline constexpr double resistance(std::uint32_t state) noexcept {
    return detail::get(state).value;
}
inline constexpr bool air(std::uint32_t state) noexcept {
    return (detail::get(state).flags & 1u) != 0;
}
// Negative destroy speed, not an arbitrary blast threshold. For example a
// Nether portal is unbreakable with zero resistance. Test known() separately.
inline constexpr bool unbreakable(std::uint32_t state) noexcept {
    return (detail::get(state).flags & 2u) != 0;
}
inline constexpr bool has_fluid(std::uint32_t state) noexcept {
    return (detail::get(state).flags & 4u) != 0;
}

} // namespace mc::blast
