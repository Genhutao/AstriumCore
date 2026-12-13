#pragma once

#include <cstdint>
#include <filesystem>
#include <memory>
#include <string>

#include "packet.h"

struct mc_nbt_tag;

namespace mc::net::modern778 {

class TerrainRegistry;

// Only the fixed vanilla 26.4 state and biome ID spaces may enter protocol 778.
std::shared_ptr<const TerrainRegistry> load_terrain_registry(const std::filesystem::path& file,
                                                             std::string& why);

// Write the body of ChunkWithLight from an already version/coordinate-checked
// vanilla Overworld NBT chunk. On failure, the caller must discard the body.
bool append_noise_chunk_data(WriteBuffer& out, mc_nbt_tag* chunk, const TerrainRegistry& registry,
                             std::int32_t cx, std::int32_t cz, std::string& why);

}  // namespace mc::net::modern778
