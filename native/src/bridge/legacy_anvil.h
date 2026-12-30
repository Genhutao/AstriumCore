#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <filesystem>
#include <memory>
#include <span>
#include <string>
#include <vector>

namespace mc::legacy_anvil {

inline constexpr std::int32_t kDataVersion = 1343;
inline constexpr std::size_t kSectionCount = 16;
inline constexpr std::size_t kSectionBlocks = 4096;
inline constexpr std::size_t kLightBytes = 2048;
inline constexpr std::size_t kBiomeBytes = 256;

enum class Dimension : std::int32_t { nether = -1, overworld = 0, end = 1 };
constexpr bool has_sky_light(Dimension dimension) noexcept {
    return dimension == Dimension::overworld;
}

enum class ReadStatus {
    ok,
    missing,             // No region file or exactly zero location-table entry.
    corrupt,             // A malformed region record or 1.12.2 chunk.
    unsupported_version, // No exact root DataVersion 1343; no DataFixer or modern fallback.
    io_error,
    invalid_argument,
};

struct Section {
    // YZX order: index = (local_y * 16 + local_z) * 16 + local_x.
    // Each raw state is (12-bit block ID << 4) | metadata, including unknown IDs.
    std::array<std::uint16_t, kSectionBlocks> states{};
    // Low nibble first. Vanilla also stores a zero SkyLight array in the Nether
    // and End; a wire projection must omit it there, not infer dimension from it.
    std::array<std::uint8_t, kLightBytes> block_light{};
    std::array<std::uint8_t, kLightBytes> sky_light{};
};

struct TileEntity {
    std::int32_t x{}, y{}, z{};
    // Original 1.12.2 compound payload as a standard NBT root (type 10 and
    // empty root name included), suitable for the protocol-340 NBT field.
    std::vector<std::uint8_t> nbt;
};

struct Chunk {
    std::int32_t x{}, z{};
    Dimension dimension = Dimension::overworld;
    // False is valid in original worlds, notably the generated perimeter.
    bool terrain_populated = false;
    bool light_populated = false;
    // Sparse by section Y; null denotes an absent section, not a corrupt one.
    std::array<std::unique_ptr<Section>, kSectionCount> sections{};
    // Z-major (z * 16 + x), byte values are preserved, including 255.
    std::array<std::uint8_t, kBiomeBytes> biomes{};
    std::vector<TileEntity> tile_entities;
};

struct ReadResult {
    ReadStatus status;
    std::unique_ptr<Chunk> chunk; // Non-null only for ok.
    std::string detail;
};

// Decode a single uncompressed, complete 1.12.2 root compound. No synthesis,
// remapping, or treating failed/incomplete terrain as air. Caller supplies the
// expected chunk slot and dimension (the chunk root does not carry dimension).
ReadResult decode_chunk(std::span<const std::uint8_t> nbt, std::int32_t x,
                        std::int32_t z, Dimension dimension);

// A stable snapshot of one region, also suitable for validating the lifetime
// of derived frames. A snapshot may outlive an atomic replacement on disk.
struct RegionRead {
    ReadStatus status;
    std::shared_ptr<const std::vector<std::uint8_t>> bytes;
    std::string detail;
};
RegionRead open_region(const std::filesystem::path& region_dir, std::int32_t x, std::int32_t z);
ReadResult decode_region_chunk(std::span<const std::uint8_t> file, std::int32_t x, std::int32_t z,
                               Dimension dimension);

// Read the exact chunk from a region directory (already dimension-specific).
ReadResult read_region_chunk(const std::filesystem::path& region_dir, std::int32_t x,
                             std::int32_t z, Dimension dimension);

// Vanilla layout: <world>/region, <world>/DIM-1/region, <world>/DIM1/region.
ReadResult read_world_chunk(const std::filesystem::path& world_dir, std::int32_t x,
                            std::int32_t z, Dimension dimension);

} // namespace mc::legacy_anvil
