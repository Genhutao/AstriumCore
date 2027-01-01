#pragma once

#include <algorithm>
#include <array>
#include <bit>
#include <cstdint>
#include <iterator>
#include <string_view>

#include "../../gen/spawn_rules.gen.h"
#include "legacy_random.h"

namespace mc::spawning {

inline constexpr index::Profile profile(std::uint32_t state) noexcept {
    if (state>=index::states) return {};
    const unsigned page=index::pages[state>>index::shift];
    return index::profiles[index::lookup[(page<<index::shift)+(state&((1u<<index::shift)-1))]];
}

inline constexpr const index::Biome* resolve(int id,std::string_view name) noexcept {
    if (static_cast<std::size_t>(id)<std::size(index::biomes) && index::biomes[id].key==name)
        return &index::biomes[id];
    const auto* it=std::lower_bound(std::begin(index::biomes),std::end(index::biomes),name,
            [](const auto& row,std::string_view key) { return row.key<key; });
    return it!=std::end(index::biomes) && it->key==name ? it : nullptr;
}

inline constexpr const index::Entry* choose(index::Pool pool,unsigned roll) noexcept {
    if (roll>=pool.total) return nullptr;
    for (unsigned i=pool.start;i<static_cast<unsigned>(pool.start)+pool.count;++i)
        if (roll<index::entries[i].cumulative) return &index::entries[i];
    return nullptr;
}

inline constexpr bool dark(int light,int darkening,bool storm,unsigned sun_roll,unsigned threshold) noexcept {
    if (light<0 || light>255 || darkening<0 || darkening>15 || sun_roll>=32 || threshold>=8) return false;
    // Overworld monster_spawn_block_light_limit=0. A full thunderstorm uses
    // an independent sky correction for the local brightness test.
    const auto sky=light&15;
    return (light>>4)==0 && sky<=static_cast<int>(sun_roll) &&
           sky-(storm?10:darkening)<=static_cast<int>(threshold);
}

// Full sky alone puts the site above both the creature and monster
// thresholds. A local block source can only raise brightness further.
// Thunder uses a different sky correction for the monster test.
inline constexpr bool daylight_decides(int darkening,bool storm) noexcept {
    return !storm && darkening>=0 && 15-darkening>8;
}

inline constexpr int brightness(int light,int darkening) noexcept {
    if (light<0 || light>255) return -1;
    return std::max((light&15)-darkening,light>>4);
}

inline constexpr bool slime_chunk(std::uint64_t seed,int cx,int cz) noexcept {
    // Promote each wrapped Java int separately. The Z square is promoted
    // before its coefficient, unlike the X square.
    constexpr auto widen=[](std::uint32_t v) {
        return static_cast<std::uint64_t>(std::bit_cast<std::int32_t>(v));
    };
    const auto x=static_cast<std::uint32_t>(cx),z=static_cast<std::uint32_t>(cz);
    const auto salt=seed+widen(x*x*4987142u)+widen(x*5947611u)+widen(z*z)*4392871ULL+widen(z*389711u);
    return mc::random::Legacy(salt^987234911ULL).bounded(10)==0;
}

inline constexpr double moon(std::int64_t day) noexcept {
    constexpr double phase[]{1.,.75,.5,.25,0.,.25,.5,.75};
    return phase[static_cast<unsigned>(day)&7u];
}

template<class Player>
inline bool outside_players(const Player* players,int count,int x,int y,int z) noexcept {
    for (int i=0;i<count;++i) {
        const double dx=x+.5-players[i].x,dy=y-players[i].y,dz=z+.5-players[i].z;
        if (dx*dx+dy*dy+dz*dz<=24.*24.) return false;
    }
    return true;
}
} // namespace mc::spawning
