#pragma once

#include <string_view>
#include "gameplay_sky.h"
#include "light.h"
#include "worldgen.h"

namespace mc::sky {

// The air temperature controls whether precipitation reaches an entity as
// rain. Unknown biomes cannot be treated as a reliable source of water.
inline bool liquid_at(std::string_view key, int y) noexcept {
    if (key.starts_with("minecraft:")) key.remove_prefix(10);
    if (key.empty() || key=="desert" || key.ends_with("badlands") ||
        key=="savanna" || key=="savanna_plateau" || key=="windswept_savanna" ||
        key.starts_with("snowy_") || key=="ice_spikes" || key=="grove" ||
        key=="frozen_peaks" || key=="jagged_peaks" || key=="frozen_river" ||
        key=="frozen_ocean" || key=="the_void" || key=="the_end" ||
        key.starts_with("end_") || key=="small_end_islands" || key=="nether_wastes" ||
        key=="warped_forest" || key=="crimson_forest" || key=="basalt_deltas" ||
        key=="soul_sand_valley") return false;
    // Cool biomes cross the snow line at elevation. These use the sea-level
    // lapse rate, without the small horizontal temperature-noise adjustment.
    if (key.starts_with("windswept_") || key=="stony_shore") return y<=143;
    if (key=="taiga" || key=="old_growth_spruce_taiga") return y<=206;
    if (key=="old_growth_pine_taiga") return y<=270;
    return true;
}

inline bool raining_at(const mc_chunk_store* store, int x, int y, int z,
                       const std::uint8_t* motion_blocking) {
    if (!mc_light_exposed(store,x,y,z,motion_blocking)) return false;
    const auto* key=mc_worldgen_biome_key(mc_worldgen_biome_at_store(store,x,y,z));
    return key && liquid_at(key,y);
}

} // namespace mc::sky
