#pragma once

// Lightweight store hooks for the three standalone mob executables. No real
// regions are opened; the worldgen and NBT probes exercise the storage path.
#include "chunk_extras.h"
#include "classic_754.h"
#include "mcchajian/registry/state.h"
#include "store.h"
#include "worldgen.h"
#include <string_view>

namespace mob_fixture {
inline bool warped = false;
inline std::shared_ptr<const mc::chunkdata::Spawners> cages;
inline unsigned writes = 0;
inline std::shared_ptr<const mc::chunkdata::Bytes> end_city;
}

extern "C" int mc_worldgen_biome_wire_id(const char* key) {
    return key && std::string_view(key) == "minecraft:warped_forest" ? 37 : -1;
}
extern "C" int mc_worldgen_biome_at_store(const mc_chunk_store*, int, int, int) {
    return mob_fixture::warped ? 37 : 0;
}
extern "C" std::uint32_t mc_reg_block_count() { return 0; }
extern "C" std::uint32_t mc_reg_block_of_state_exact(std::uint32_t value) { return value; }
extern "C" std::uint32_t mc_reg_state_props(std::uint32_t, const char**, const char**, std::uint32_t) {
    return 0;
}
bool mc::classic754::enabled(const mc_chunk_store*) noexcept { return false; }

namespace mc::chunkdata {
bool read(const mc_chunk_store* store, int x, int z, Snapshot& out) {
    if (!store || !mob_fixture::end_city || x != 6 || z != 6 || !mc_store_chunk_is_loaded(store,x,z))
        return false;
    out.structures = mob_fixture::end_city;
    return true;
}
bool has_spawners(const mc_chunk_store* s) noexcept {
    return s && mob_fixture::cages;
}
std::shared_ptr<const Spawners> spawners_in(const mc_chunk_store* s, int x, int z, bool) {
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
