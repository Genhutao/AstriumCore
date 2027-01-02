#pragma once

#include "spawn_rules.h"
#include "spawner_types.h"

namespace mc::spawners {
inline constexpr bool lit(Rule kind, int dimension, int packed, int darkening,
                          bool storm, unsigned random) noexcept {
    if (kind==Rule::any_light || kind==Rule::piglin) return true;
    if (packed<0 || packed>255) return false; // Unknown light never means darkness.
    if (kind==Rule::pasture) return mc::spawning::brightness(packed,0)>8;
    if (kind!=Rule::dark) return false;
    const auto sky_roll=random & 31u;
    if (dimension==0)
        return mc::spawning::dark(packed,darkening,storm,sky_roll,(random>>5)&7u);
    if (static_cast<unsigned>(packed&15)>sky_roll) return false;
    // Nether: block light limit 15 and local threshold 7. End: block
    // light limit zero and local threshold 15.
    if (dimension==1) return mc::spawning::brightness(packed,darkening)<=7;
    return dimension==2 && (packed>>4)==0;
}
} // namespace mc::spawners
