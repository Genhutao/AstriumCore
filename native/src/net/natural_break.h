#pragma once

#include "../bridge/itemdrop_payload.h"
#include <cstdint>
#include <span>
#include <vector>

struct mc_chunk_store;

namespace mc::net {
inline constexpr int kMaxNaturalDrops = 128;
inline constexpr int kMaxNaturalPatch = static_cast<int>(mc::drops::kMaxPatchBytes);

struct NaturalDrop {
    int item{}, count{};
    std::vector<std::uint8_t> patch;
};

// Called by the host thread with a snapshot of the queried cell. Never call
// plugin handlers or mutate the player's inventory during this transaction.
bool break_naturally(mc_chunk_store* store, int x, int y, int z, int before, int after,
                     std::uint64_t generation, int sibling, std::span<const NaturalDrop> items,
                     int xp, int effect);
} // namespace mc::net
