#pragma once

#include <cstdint>
#include <filesystem>
#include <string>

#include "packet.h"

namespace mc::net::modern778 {

inline constexpr std::int32_t kSavedWorldDataVersion = 5136;
inline constexpr std::int32_t kPlayClientboundLevelChunkWithLight = 0x2F;

class TerrainRegistry;
enum class SavedGenerator { flat, noise };

struct SavedWorld {
    std::filesystem::path region_directory;
    std::int64_t seed = 0;
    std::int32_t spawn_x = 0;
    std::int32_t spawn_y = 0;
    std::int32_t spawn_z = 0;
    float yaw = 0;
    float pitch = 0;
    SavedGenerator generator = SavedGenerator::flat;
};

struct SavedChunkWireIds {
    std::int32_t air = -1;
    std::int32_t bedrock = -1;
    std::int32_t dirt = -1;
    std::int32_t grass_block = -1;
    std::int32_t plains = -1;
};

enum class SavedChunkStatus { ok, missing, unsupported, error };

// Recognize the vanilla 26.4 Overworld flat or default noise preset.
// The world directory and its contents are only opened for reading.
bool read_saved_world(const std::filesystem::path& world_directory, SavedWorld& out, std::string& why);

// Append one fully saved chunk. Missing and non-full chunks are unavailable.
// Failure leaves out unchanged. Noise terrain requires the pinned state/biome table;
// the original flat path uses only its existing wire IDs.
SavedChunkStatus append_saved_chunk(WriteBuffer& out, const SavedWorld& world, std::int32_t cx,
                                   std::int32_t cz, const SavedChunkWireIds& ids, std::string& why,
                                   const TerrainRegistry* terrain = nullptr);

}  // namespace mc::net::modern778
