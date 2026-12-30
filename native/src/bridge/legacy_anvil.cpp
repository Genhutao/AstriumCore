#include "legacy_anvil.h"

#include "anvil.h"
#include "nbt.h"
#include "miniz.h"

#include <algorithm>
#include <set>
#include <string_view>
#include <tuple>
#include <utility>

namespace mc::legacy_anvil {
namespace {

constexpr std::size_t kSectorSize = 4096;
constexpr std::size_t kHeaderSize = kSectorSize * 2;
constexpr std::uint64_t kMaxRegionBytes = (0xffffffULL + 255ULL) * kSectorSize;
// Terrain alone has at most 196 KiB of section arrays. Bound pathological
// compressed NBT while leaving room for the other saved chunk data.
constexpr std::size_t kMaxChunkNbt = 16 * 1024 * 1024;

ReadResult fail(ReadStatus status, std::string detail) {
    return {status, nullptr, std::move(detail)};
}

ReadResult corrupt(std::string detail) {
    return fail(ReadStatus::corrupt, std::move(detail));
}

bool valid_dimension(Dimension d) {
    return d == Dimension::overworld || d == Dimension::nether || d == Dimension::end;
}

// C++ signed division truncates toward zero; region addressing uses floor.
std::int32_t floor_div(std::int32_t x, std::int32_t divisor) {
    return x / divisor - (x % divisor < 0 ? 1 : 0);
}

std::uint32_t be32(const std::uint8_t* p) {
    return (static_cast<std::uint32_t>(p[0]) << 24) |
           (static_cast<std::uint32_t>(p[1]) << 16) |
           (static_cast<std::uint32_t>(p[2]) << 8) | p[3];
}

std::uint32_t le32(const std::uint8_t* p) {
    return static_cast<std::uint32_t>(p[0]) |
           (static_cast<std::uint32_t>(p[1]) << 8) |
           (static_cast<std::uint32_t>(p[2]) << 16) |
           (static_cast<std::uint32_t>(p[3]) << 24);
}

int append_nbt(const void* buf, int len, void* ctx) {
    auto& out = *static_cast<std::vector<std::uint8_t>*>(ctx);
    const auto n = static_cast<std::size_t>(len);
    if (n > kMaxChunkNbt - out.size()) return 0;
    const auto* first = static_cast<const std::uint8_t*>(buf);
    try {
        out.insert(out.end(), first, first + n);
    } catch (...) {
        return 0;
    }
    return 1;
}

bool inflate_chunk(std::span<const std::uint8_t> payload, std::uint8_t compression,
                   std::vector<std::uint8_t>& nbt, std::string& error) {
    // Classic RegionFile supports only gzip and zlib, not modern compression
    // IDs, external .mcc streams, or LZ4.
    std::span<const std::uint8_t> compressed = payload;
    int flags = TINFL_FLAG_PARSE_ZLIB_HEADER;
    if (compression == 1) {
        std::size_t body = 0;
        if (!mc_nbt::gzip_body_offset(payload.data(), payload.size(), body, error)) return false;
        if (body >= payload.size() - 8 || le32(payload.data() + payload.size() - 4) > kMaxChunkNbt) {
            error = "invalid gzip payload size";
            return false;
        }
        compressed = payload.subspan(body, payload.size() - body - 8);
        flags = 0;
    } else if (compression != 2) {
        error = "unsupported classic region compression type";
        return false;
    }
    // The general NBT inflater does not limit output or report input consumed.
    // Use its underlying miniz implementation with a bounded output callback.
    std::size_t consumed = compressed.size();
    if (!tinfl_decompress_mem_to_callback(compressed.data(), &consumed, append_nbt, &nbt, flags) ||
        consumed != compressed.size()) {
        error = "invalid, oversized, or trailing compressed chunk data";
        return false;
    }
    if (compression == 1 &&
        (nbt.size() != le32(payload.data() + payload.size() - 4) ||
         mz_crc32(MZ_CRC32_INIT, nbt.data(), nbt.size()) !=
             le32(payload.data() + payload.size() - 8))) {
        error = "invalid gzip chunk checksum or size";
        return false;
    }
    return true;
}

// Critical fields must be unique. Do not let the general NBT tree's
// first-match lookup silently mask conflicting fields in damaged records.
mc_nbt_tag* field(mc_nbt_tag* parent, std::string_view name, bool& valid) {
    mc_nbt_tag* result = nullptr;
    for (std::size_t i = 0; i < mc_nbt_count(parent); ++i) {
        auto* child = mc_nbt_at(parent, i);
        if (name != mc_nbt_name(child)) continue;
        if (result != nullptr) valid = false;
        result = child;
    }
    return result;
}

bool get_int(mc_nbt_tag* tag, std::int32_t& out) {
    if (mc_nbt_type(tag) != MC_NBT_INT) return false;
    out = static_cast<std::int32_t>(mc_nbt_get_int(tag, 0));
    return true;
}

bool get_bool(mc_nbt_tag* tag, bool& out) {
    if (mc_nbt_type(tag) != MC_NBT_BYTE) return false;
    const auto value = mc_nbt_get_int(tag, -1);
    if (value != 0 && value != 1) return false;
    out = value == 1;
    return true;
}

const std::uint8_t* bytes(mc_nbt_tag* tag, std::size_t expected) {
    std::size_t len = 0;
    const auto* p = mc_nbt_byte_array_data(tag, &len);
    return len == expected ? p : nullptr;
}

bool compound_list(mc_nbt_tag* tag) {
    if (mc_nbt_type(tag) != MC_NBT_LIST) return false;
    if (mc_nbt_count(tag) != 0) return mc_nbt_type(mc_nbt_at(tag, 0)) == MC_NBT_COMPOUND;
    // The tree API has no list element-type accessor. Read the five-byte list
    // payload from the serialized empty named tag (element type + count).
    std::array<std::uint8_t, 32> encoded{};
    const auto length = mc_nbt_serialize(tag, encoded.data(), encoded.size());
    return length >= 5 && (encoded[length - 5] == MC_NBT_END ||
                           encoded[length - 5] == MC_NBT_COMPOUND);
}

std::uint16_t nibble(const std::uint8_t* data, std::size_t i) {
    return static_cast<std::uint16_t>((data[i / 2] >> ((i & 1) * 4)) & 0x0f);
}

ReadResult decode(std::span<const std::uint8_t> nbt, std::int32_t x, std::int32_t z,
                  Dimension dimension) {
    if (nbt.size() > kMaxChunkNbt) return corrupt("oversized chunk NBT");
    std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)> root(
        mc_nbt_parse(nbt.data(), nbt.size()), &mc_nbt_free);
    // mc_nbt_parse accepts a complete root followed by trailing bytes; the
    // exact chunk boundary does not. This tree retains the original wire size.
    if (!root || mc_nbt_serialized_size(root.get()) != nbt.size()) {
        return corrupt("invalid or trailing chunk NBT");
    }
    bool unique = true;
    const auto* version = field(root.get(), "DataVersion", unique);
    if (!unique || (version && mc_nbt_type(version) != MC_NBT_INT)) {
        return corrupt("invalid root DataVersion tag");
    }
    if (!version || mc_nbt_get_int(version, 0) != kDataVersion) {
        return fail(ReadStatus::unsupported_version, "expected exact root DataVersion 1343");
    }
    auto* level = field(root.get(), "Level", unique);
    if (!unique || mc_nbt_type(level) != MC_NBT_COMPOUND ||
        field(root.get(), "sections", unique) || field(root.get(), "Status", unique)) {
        return corrupt("expected classic Level compound");
    }
    auto chunk = std::make_unique<Chunk>();
    chunk->dimension = dimension;
    if (!get_int(field(level, "xPos", unique), chunk->x) ||
        !get_int(field(level, "zPos", unique), chunk->z) || chunk->x != x || chunk->z != z) {
        return corrupt("Level chunk coordinates do not match requested slot");
    }
    if (!get_bool(field(level, "TerrainPopulated", unique), chunk->terrain_populated) ||
        !get_bool(field(level, "LightPopulated", unique), chunk->light_populated) ||
        field(level, "Status", unique) || field(level, "sections", unique)) {
        return corrupt("invalid classic chunk population flags or modern Level tags");
    }
    const auto* biomes = bytes(field(level, "Biomes", unique), kBiomeBytes);
    auto* sections = field(level, "Sections", unique);
    auto* tiles = field(level, "TileEntities", unique);
    if (!unique || !biomes || !compound_list(sections) ||
        mc_nbt_count(sections) > kSectionCount || !compound_list(tiles)) {
        return corrupt("invalid Level.Biomes, Sections, or TileEntities");
    }
    std::copy_n(biomes, kBiomeBytes, chunk->biomes.begin());
    for (std::size_t i = 0; i < mc_nbt_count(sections); ++i) {
        auto* tag = mc_nbt_at(sections, i);
        if (mc_nbt_type(tag) != MC_NBT_COMPOUND) return corrupt("invalid section compound");
        const auto* y_tag = field(tag, "Y", unique);
        const auto y = mc_nbt_get_int(y_tag, -1);
        if (mc_nbt_type(y_tag) != MC_NBT_BYTE || y < 0 || y >= std::int64_t{kSectionCount} ||
            chunk->sections[static_cast<std::size_t>(y)]) {
            return corrupt("invalid or duplicate section Y");
        }
        const auto* blocks = bytes(field(tag, "Blocks", unique), kSectionBlocks);
        const auto* data = bytes(field(tag, "Data", unique), kLightBytes);
        auto* add_tag = field(tag, "Add", unique);
        const auto* add = bytes(add_tag, kLightBytes);
        const auto* block_light = bytes(field(tag, "BlockLight", unique), kLightBytes);
        const auto* sky_light = bytes(field(tag, "SkyLight", unique), kLightBytes);
        if (!unique || !blocks || !data || (add_tag && !add) || !block_light || !sky_light ||
            field(tag, "Palette", unique) || field(tag, "BlockStates", unique) ||
            field(tag, "block_states", unique)) {
            return corrupt("invalid classic section arrays or modern palette tags");
        }
        if (!has_sky_light(dimension) &&
            std::any_of(sky_light, sky_light + kLightBytes, [](auto b) { return b != 0; })) {
            return corrupt("nonzero SkyLight in a dimension without skylight");
        }
        auto section = std::make_unique<Section>();
        for (std::size_t block = 0; block < kSectionBlocks; ++block) {
            section->states[block] = static_cast<std::uint16_t>(
                (add ? nibble(add, block) << 12 : 0) | (blocks[block] << 4) | nibble(data, block));
        }
        std::copy_n(block_light, kLightBytes, section->block_light.begin());
        std::copy_n(sky_light, kLightBytes, section->sky_light.begin());
        chunk->sections[static_cast<std::size_t>(y)] = std::move(section);
    }
    std::set<std::tuple<std::int32_t, std::int32_t, std::int32_t>> tile_positions;
    for (std::size_t i = 0; i < mc_nbt_count(tiles); ++i) {
        auto* tag = mc_nbt_at(tiles, i);
        TileEntity tile;
        if (mc_nbt_type(tag) != MC_NBT_COMPOUND ||
            !get_int(field(tag, "x", unique), tile.x) ||
            !get_int(field(tag, "y", unique), tile.y) ||
            !get_int(field(tag, "z", unique), tile.z) ||
            tile.y < 0 || tile.y >= 256 || floor_div(tile.x, 16) != x || floor_div(tile.z, 16) != z) {
            return corrupt("invalid TileEntities coordinates");
        }
        const auto* id = mc_nbt_get_string(field(tag, "id", unique));
        if (!unique || !id || !*id || !tile_positions.emplace(tile.x, tile.y, tile.z).second) {
            return corrupt("invalid TileEntities id or duplicate tags/position");
        }
        if (!mc_nbt::serialize_to(tag, tile.nbt)) return corrupt("cannot serialize TileEntities NBT");
        chunk->tile_entities.emplace_back(std::move(tile));
    }
    return {ReadStatus::ok, std::move(chunk), {}};
}

} // namespace

ReadResult decode_chunk(std::span<const std::uint8_t> nbt, std::int32_t x,
                        std::int32_t z, Dimension dimension) {
    if (!valid_dimension(dimension)) return fail(ReadStatus::invalid_argument, "invalid dimension");
    return decode(nbt, x, z, dimension);
}

RegionRead open_region(const std::filesystem::path& region_dir, std::int32_t x, std::int32_t z) {
    if (region_dir.empty()) return {ReadStatus::invalid_argument, {}, "empty region directory"};
    const auto rx = floor_div(x, 32);
    const auto rz = floor_div(z, 32);
    const auto path = region_dir / ("r." + std::to_string(rx) + "." + std::to_string(rz) + ".mca");
    // The shared lease returns empty for missing, unreadable, and zero-byte
    // files. The metadata check keeps those statuses distinct without copying.
    std::error_code ec;
    const auto size = std::filesystem::file_size(path, ec);
    if (ec == std::errc::no_such_file_or_directory) {
        return {ReadStatus::missing, {}, "region file not found"};
    }
    if (ec) return {ReadStatus::io_error, {}, "cannot stat region file: " + ec.message()};
    if (size < kHeaderSize || size > kMaxRegionBytes || size % kSectorSize != 0) {
        return {ReadStatus::corrupt, {}, "invalid classic region file size"};
    }
    auto file = anvil::lease_region_file(path.string().c_str());
    if (!file || file->size() != size) {
        return {ReadStatus::io_error, {}, "region file unreadable or changed during read"};
    }
    return {ReadStatus::ok, std::move(file), {}};
}

ReadResult decode_region_chunk(std::span<const std::uint8_t> file, std::int32_t x, std::int32_t z,
                               Dimension dimension) {
    if (!valid_dimension(dimension)) return fail(ReadStatus::invalid_argument, "invalid dimension");
    if (file.size() < kHeaderSize || file.size() > kMaxRegionBytes || file.size() % kSectorSize != 0)
        return corrupt("invalid classic region file size");
    const auto rx = floor_div(x, 32);
    const auto rz = floor_div(z, 32);
    const auto lx = static_cast<std::size_t>(x - rx * 32);
    const auto lz = static_cast<std::size_t>(z - rz * 32);
    const std::size_t index = lz * 32 + lx;
    const auto entry = be32(file.data() + index * 4);
    if (entry == 0) return fail(ReadStatus::missing, "region slot not allocated");
    const auto offset = entry >> 8;
    const auto count = entry & 255U;
    if (offset < 2 || count == 0 || (std::uint64_t{offset} + count) * kSectorSize > file.size()) {
        return corrupt("invalid classic region sector allocation");
    }
    for (std::size_t i = 0; i < 1024; ++i) {
        if (i == index) continue;
        const auto neighbor = be32(file.data() + i * 4);
        const auto start = neighbor >> 8;
        const auto sectors = neighbor & 255U;
        if (sectors != 0 && start >= 2 && start < offset + count && offset < start + sectors) {
            return corrupt("overlapping classic region sector allocations");
        }
    }
    const auto* record = file.data() + static_cast<std::size_t>(offset) * kSectorSize;
    const auto length = be32(record); // Includes compression byte, excludes length field.
    if (length <= 1 || length > static_cast<std::size_t>(count) * kSectorSize - 4) {
        return corrupt("invalid classic region payload length");
    }
    std::vector<std::uint8_t> nbt;
    std::string error;
    if (!inflate_chunk(std::span(record + 5, length - 1), record[4], nbt, error)) {
        return corrupt(std::move(error));
    }
    return decode(nbt, x, z, dimension);
}

ReadResult read_region_chunk(const std::filesystem::path& region_dir, std::int32_t x,
                             std::int32_t z, Dimension dimension) {
    if (region_dir.empty() || !valid_dimension(dimension)) {
        return fail(ReadStatus::invalid_argument, "empty region directory or invalid dimension");
    }
    auto region = open_region(region_dir, x, z);
    if (!region.bytes) return fail(region.status, std::move(region.detail));
    return decode_region_chunk(*region.bytes, x, z, dimension);
}

ReadResult read_world_chunk(const std::filesystem::path& world_dir, std::int32_t x,
                            std::int32_t z, Dimension dimension) {
    if (world_dir.empty()) return fail(ReadStatus::invalid_argument, "empty world directory");
    switch (dimension) {
    case Dimension::overworld: return read_region_chunk(world_dir / "region", x, z, dimension);
    case Dimension::nether: return read_region_chunk(world_dir / "DIM-1" / "region", x, z, dimension);
    case Dimension::end: return read_region_chunk(world_dir / "DIM1" / "region", x, z, dimension);
    }
    return fail(ReadStatus::invalid_argument, "invalid dimension");
}

} // namespace mc::legacy_anvil
