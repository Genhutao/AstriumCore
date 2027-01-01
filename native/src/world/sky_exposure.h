#pragma once

#include "biome_climate.h"
#include "gameplay_sky.h"
#include "light.h"
#include "worldgen.h"

namespace mc::sky {

// The caller supplies weather intensity and a loaded overworld position.
// A roof and the biome's own precipitation setting are independent checks.
inline climate::Precipitation precipitation_at(const mc_chunk_store* store,int x,int y,int z,
                                              const std::uint8_t* motion_blocking,std::uint64_t salt) {
    if (!mc_light_exposed(store,x,y,z,motion_blocking)) return climate::none;
    const int corner=climate::corner(salt,x,y,z);
    const int bx=((x-2)&~3)+(corner&4);
    const int by=std::clamp(((y-2)&~3)+((corner&2)<<1),-64,319);
    const int bz=((z-2)&~3)+((corner&1)<<2);
    const int id=mc_worldgen_biome_at_store(store,bx,by,bz);
    const auto* key=mc_worldgen_biome_key(id);
    const auto* biome=key ? climate::resolve(id,key) : nullptr;
    return biome ? climate::precipitation(*biome,x,y,z) : climate::unknown;
}

inline bool raining_at(const mc_chunk_store* store,int x,int y,int z,
                       const std::uint8_t* motion_blocking,std::uint64_t salt) {
    return precipitation_at(store,x,y,z,motion_blocking,salt)==climate::rain;
}

} // namespace mc::sky
