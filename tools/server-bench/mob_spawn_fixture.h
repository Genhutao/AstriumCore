#pragma once

// Lightweight store hooks for the three standalone mob executables. No real
// regions are opened; the worldgen and NBT probes exercise the storage path.
#include "chunk_extras.h"
#include "store.h"
#include "worldgen.h"
#include <string_view>

namespace mob_fixture {
inline bool warped = false;
inline std::shared_ptr<const mc::chunkdata::Spawners> cages;
inline unsigned writes = 0;
}

extern "C" int mc_worldgen_biome_wire_id(const char* key) {
    return key && std::string_view(key) == "minecraft:warped_forest" ? 37 : -1;
}
extern "C" int mc_worldgen_biome_at_store(const mc_chunk_store*, int, int, int) {
    return mob_fixture::warped ? 37 : 0;
}
namespace mc::chunkdata {
bool has_spawners(const mc_chunk_store* s) noexcept {
    return s && mob_fixture::cages;
}
std::shared_ptr<const Spawners> spawners_in(const mc_chunk_store* s, int x, int z) {
    if (x || z || !has_spawners(s) || !mc_store_chunk_is_loaded(s,x,z)) return {};
    return mob_fixture::cages;
}
bool set_spawner_delay(mc_chunk_store* store, const Spawner& expected, int delay) {
    const auto before = spawners_in(store,0,0);
    if (!before || before->front().data != expected.data || before->front().delay != expected.delay)
        return false;
    auto next = std::make_shared<Spawners>(*before);
    next->front().delay = delay;
    mob_fixture::cages = std::move(next);
    ++mob_fixture::writes;
    return true;
}
} // namespace mc::chunkdata
