#pragma once

#include <array>

namespace mc::mobs::villager {

// 774 registry order, with NONE and NITWIT left deliberately jobless.
inline constexpr const char* stations[] = {
    nullptr, "blast_furnace", "smoker", "cartography_table", "brewing_stand",
    "composter", "barrel", "fletching_table", "cauldron", "lectern",
    "stonecutter", nullptr, "loom", "smithing_table", "grindstone"
};
inline constexpr std::array<int,12> craftsmen{1,2,3,4,6,7,8,9,10,12,13,14};

} // namespace mc::mobs::villager
