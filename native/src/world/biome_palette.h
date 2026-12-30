// NBT stores *local* palette indices, including when a section contains more
// than eight biomes. Only the network representation switches to direct IDs.
#pragma once

#include <algorithm>
#include <array>
#include <bit>
#include <cstddef>
#include <cstdint>

#include "nbt.h"

namespace mc::biomes {

constexpr std::size_t kCells = 64;

inline unsigned palette_bits(std::size_t count) noexcept {
    return count <= 1 ? 0u : std::bit_width(static_cast<unsigned>(count - 1));
}

// Read into fixed-size scratch to avoid allocations on the single-biome path.
// Cell order is (y * 4 + z) * 4 + x. Values never straddle a 64-bit word.
template<class Id, class Resolve>
bool decode(mc_nbt_tag* tag, Id* cells, Resolve resolve) {
    if (!tag) return false;
    const bool compound = mc_nbt_type(tag) == MC_NBT_COMPOUND;
    auto* palette = compound ? mc_nbt_find(tag, "palette") : tag;
    if (!palette || mc_nbt_type(palette) != MC_NBT_LIST) return false;
    const auto n = mc_nbt_count(palette);
    if (n == 0 || n > kCells) return false;
    std::array<Id, kCells> ids;
    for (std::size_t i = 0; i < n; ++i) {
        auto* entry = mc_nbt_at(palette, i);
        if (entry && mc_nbt_type(entry) == MC_NBT_COMPOUND) entry = mc_nbt_find(entry, "Name");
        const char* key = entry ? mc_nbt_get_string(entry) : nullptr;
        if (!key || !*key) return false;
        ids[i] = resolve(key);
    }
    if (n == 1) {
        std::fill_n(cells, kCells, ids[0]);
        return true;
    }
    auto* data = compound ? mc_nbt_find(tag, "data") : nullptr;
    const auto bits = palette_bits(n);
    const auto per_word = 64u / bits;
    const auto words = (kCells + per_word - 1) / per_word;
    if (!data || mc_nbt_type(data) != MC_NBT_LONG_ARRAY || mc_nbt_array_len(data) < words) {
        return false;
    }
    const auto mask = (std::uint64_t{1} << bits) - 1;
    std::size_t i = 0;
    for (std::size_t w = 0; w < words; ++w) {
        auto word = static_cast<std::uint64_t>(mc_nbt_array_at(data, w, 0));
        for (unsigned j = 0; j < per_word && i < kCells; ++j) {
            const auto index = static_cast<std::size_t>(word & mask);
            if (index >= n) return false;
            cells[i++] = ids[index];
            word >>= bits;
        }
    }
    return true;
}

}  // namespace mc::biomes
