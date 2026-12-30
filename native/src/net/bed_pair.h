#pragma once

#include <cmath>
#include <cstdint>
#include <cstring>
#include <optional>
#include <string>
#include <string_view>

#include "paired_block.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"

namespace mc::net::beds {

inline bool is_bed(std::uint32_t state) {
    if (!state || state > 0xffffU) return false;
    const auto block = mc_reg_block_of_state_exact(state);
    const char* name = block < mc_reg_block_count() ? mc_reg_block_name(block) : nullptr;
    return name && std::string_view(name).ends_with("_bed");
}

using Pair = mc::net::PairedBlock;

struct Direction {
    const char* name;
    int x, z;
};
inline constexpr Direction kDirections[] = {
    {"south", 0, 1}, {"west", -1, 0}, {"north", 0, -1}, {"east", 1, 0}
};

inline std::optional<Pair> placement(mc_chunk_store* store, int x, int y, int z, float yaw,
                                     std::uint32_t before, std::uint32_t item) {
    if (!is_bed(item) || !std::isfinite(yaw)) return std::nullopt;
    const auto quadrant = static_cast<int>(std::floor(std::fmod(yaw, 360.0F) / 90.0F + 0.5F));
    const auto& facing = kDirections[(quadrant + 4) & 3];
    Pair pair{x, y, z, x + facing.x, y, z + facing.z, before, 0U, 0U, 0U, mc_store_dimension(store)};
    if (!pair.loaded(store)) return std::nullopt;
    const auto block = mc_reg_block_of_state_exact(item);
    const char* keys[] = {"facing", "occupied", "part"};
    const char* vals[] = {facing.name, "false", "foot"};
    pair.after = mc_reg_state_of(block, keys, vals, 3);
    vals[2] = "head";
    pair.other_after = mc_reg_state_of(block, keys, vals, 3);
    if (!pair.after || !pair.other_after || pair.after == pair.other_after ||
        mc_reg_block_of_state_exact(pair.after) != block ||
        mc_reg_block_of_state_exact(pair.other_after) != block) return std::nullopt;
    pair.other_before = mc_store_get(store, pair.other_x, y, pair.other_z);
    return pair;
}

inline std::string_view property(std::uint32_t state, const char* key) {
    const char* keys[4]{};
    const char* values[4]{};
    const auto count = mc_reg_state_props(state, keys, values, 4);
    for (std::uint32_t i = 0; i < count && i < 4; ++i) {
        if (keys[i] && values[i] && std::strcmp(keys[i], key) == 0) return values[i];
    }
    return {};
}

inline std::optional<Pair> removal(mc_chunk_store* store, int x, int y, int z, std::uint32_t state) {
    const auto facing = property(state, "facing");
    const auto part = property(state, "part");
    if (part != "foot" && part != "head") return std::nullopt;
    const int sign = part == "foot" ? 1 : -1;
    for (const auto& dir : kDirections) {
        if (facing != dir.name) continue;
        Pair pair{x, y, z, x + sign * dir.x, y, z + sign * dir.z, state, 0U, 0U, 0U,
                  mc_store_dimension(store)};
        if (!pair.loaded(store)) return std::nullopt;
        const auto other = mc_store_get(store, pair.other_x, y, pair.other_z);
        pair.other_before = other;
        if (mc_reg_block_of_state_exact(other) != mc_reg_block_of_state_exact(state) ||
            property(other, "facing") != facing ||
            property(other, "part") != (sign == 1 ? "head" : "foot")) {
            // A command may have produced an orphan. Remove only the clicked
            // half and leave any new neighbor exactly as it is.
            pair.other_after = other;
        }
        return pair;
    }
    return std::nullopt;
}

}  // namespace mc::net::beds
