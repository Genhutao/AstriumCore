#pragma once

#include <cstdint>
#include <optional>
#include "end_layout.h"

struct mc_chunk_store;

namespace mc::dragon_egg {
using Pos = end_layout::Pos;

inline constexpr int kAttempts = 1000;
inline constexpr int kDelay = 5;
constexpr int bottom(int dim) noexcept { return dim == 0 ? -64 : 0; }
constexpr bool valid(int dim, Pos p) noexcept {
    return static_cast<unsigned>(dim) < 3 && p.y >= bottom(dim) && p.y < (dim == 0 ? 320 : 256) &&
           p.x >= -1048576 && p.x < 1048576 && p.z >= -1048576 && p.z < 1048576;
}
constexpr bool within_range(int dim, Pos from, Pos to) noexcept {
    return valid(dim, from) && valid(dim, to) && from != to &&
           from.x - 15 <= to.x && to.x <= from.x + 15 &&
           from.y - 7 <= to.y && to.y <= from.y + 7 &&
           from.z - 15 <= to.z && to.z <= from.z + 15;
}

// Keep the six draws sequenced: operand evaluation order of a-b in C++ is
// unspecified. Subtracting two bounded draws gives the triangular distribution.
template<class Accept>
std::optional<Pos> choose(int dim, Pos from, std::uint64_t seed, Accept&& accept) {
    if (!valid(dim, from)) return {};
    end_layout::detail::Legacy rng(seed);
    const auto offset = [&](unsigned limit) {
        const auto left = static_cast<int>(rng.bounded(limit));
        return left - static_cast<int>(rng.bounded(limit));
    };
    for (int i = 0; i < kAttempts; ++i) {
        const Pos to{from.x + offset(16), from.y + offset(8), from.z + offset(16)};
        if (within_range(dim, from, to) && accept(to)) return to;
    }
    return {};
}

// Destination selection has no side effects and never loads a chunk. Offer
// exactly this candidate to the user event. On veto do not retry or call move.
// move revalidates both cells and broadcasts only a successful transaction.
std::uint32_t state() noexcept;
bool is_egg(std::uint32_t value) noexcept;
std::optional<Pos> destination(int dim, Pos from, std::uint64_t seed);
bool move(int dim, Pos from, Pos to);
void tick();
void reset();

// Store integration only. Decode/write threads submit checks; world mutation,
// drops, light and packet publication always run on the host thread.
void loaded(mc_chunk_store* store, int cx, int cz, std::uint32_t sections) noexcept;
void changed(mc_chunk_store* store, int x, int y, int z, std::uint32_t before,
             std::uint32_t after) noexcept;
void forget(mc_chunk_store* store) noexcept;
} // namespace mc::dragon_egg
