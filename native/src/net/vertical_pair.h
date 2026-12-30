#pragma once

#include <optional>

#include "paired_block.h"
#include "vertical_profiles.h"
#include "../world/redstone.h"

namespace mc::net::vertical {

// Reserve both expected cells. Never read a cold section as an empty space.
inline std::optional<PairedBlock> placement(mc_chunk_store* store, int x, int y, int z,
                                             std::uint32_t before, std::uint32_t held) {
    if (!held || detail::profiles[index_of(held)].base != held) return std::nullopt;
    PairedBlock pair{x, y, z, x, y + 1, z, before, held, 0, opposite(held), mc_store_dimension(store)};
    if (!pair.loaded(store)) return std::nullopt;
    pair.other_before = mc_store_get(store, x, pair.other_y, z);
    return pair;
}

// Called by the server tick before listeners, never from the packet reader. Adjacent
// placements earlier in this tick must be visible to the paired-door hinge decision.
inline bool resolve(mc_chunk_store* store, PairedBlock& pair, std::uint8_t hit) {
    if (!hit || hit > 36) return false;
    const auto held = pair.after;
    if (detail::profiles[index_of(held)].stride == 1) return true;
    const int turn = (hit - 1) / 9;
    constexpr int left_x[] = {1, 0, -1, 0};
    constexpr int left_z[] = {0, 1, 0, -1};
    const auto side = [&](int sign) {
        const int x = pair.x + sign * left_x[turn];
        const int z = pair.z + sign * left_z[turn];
        if (!mc_store_chunk_is_loaded(store, x >> 4, z >> 4)) return -1;
        return obstruction(held, mc_store_get(store, x, pair.y, z),
                           mc_store_get(store, x, pair.other_y, z));
    };
    const int left = side(1);
    const int right = side(-1);
    if (left < 0 || right < 0) return false;
    const bool powered = mc_redstone_has_neighbor_signal(store, pair.x, pair.y, pair.z) ||
                         mc_redstone_has_neighbor_signal(store, pair.x, pair.other_y, pair.z);
    const auto placed = lower(held, hit, powered, left, right);
    if (!placed) return false;
    pair.after = placed;
    pair.other_after = opposite(placed);
    return true;
}

inline std::optional<PairedBlock> removal(mc_chunk_store* store, int x, int y, int z,
                                           std::uint32_t state) {
    if (!index_of(state)) return std::nullopt;
    PairedBlock pair{x, y, z, x, y + (is_lower(state) ? 1 : -1), z, state, 0, 0, 0, mc_store_dimension(store)};
    if (!pair.loaded(store)) return std::nullopt;
    pair.other_before = mc_store_get(store, x, pair.other_y, z);
    // Commands can leave unrelated blocks and mismatched doors above or below an orphan.
    if (pair.other_before != opposite(state)) pair.other_after = pair.other_before;
    return pair;
}

} // namespace mc::net::vertical
