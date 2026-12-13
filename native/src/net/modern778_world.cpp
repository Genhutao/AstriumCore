#include "modern778_world.h"

#include <algorithm>
#include <array>
#include <bit>
#include <cmath>
#include <fstream>
#include <memory>
#include <span>
#include <string_view>
#include <utility>

#include "anvil.h"
#include "modern778_terrain.h"
#include "nbt.h"

namespace mc::net::modern778 {
namespace {

constexpr std::size_t kSectorBytes = 4096;
constexpr std::size_t kMetadataLimit = 1024 * 1024;
constexpr int kFirstSection = -4;
constexpr int kSectionCount = 24;
constexpr int kFirstBlockY = kFirstSection * 16;
constexpr int kLastBlockY = kFirstBlockY + kSectionCount * 16 - 1;
constexpr std::size_t kLightBytes = 2048;
constexpr int kLightSectionCount = kSectionCount + 2;
constexpr std::size_t kHeightmapLongCount = 37;
constexpr std::int32_t kMaxBlockCoordinate = 30000000;

constexpr std::array<std::string_view, 4> kBlocks{
    "minecraft:air", "minecraft:bedrock", "minecraft:dirt", "minecraft:grass_block"};
constexpr std::array<int, 3> kFlatThickness{1, 3, 1};
constexpr std::string_view kPlains = "minecraft:plains";
constexpr std::string_view kOverworld = "minecraft:overworld";

using NbtTree = std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)>;

bool string_is(const mc_nbt_tag* tag, std::string_view value) {
    const char* text = mc_nbt_get_string(tag);
    return text != nullptr && text == value;
}

bool integer_is(const mc_nbt_tag* tag, int type, std::int64_t value) {
    return mc_nbt_type(tag) == type && mc_nbt_get_int(tag, 0) == value;
}

bool empty_list(const mc_nbt_tag* tag) {
    return mc_nbt_type(tag) == MC_NBT_LIST && mc_nbt_count(tag) == 0;
}

bool absent_or_empty_list(const mc_nbt_tag* tag) {
    return tag == nullptr || empty_list(tag);
}

bool path_is_absent(const std::error_code& ec) {
    return ec == std::errc::no_such_file_or_directory || ec == std::errc::not_a_directory;
}

bool read_metadata(const std::filesystem::path& path, NbtTree& tree, std::string& why) {
    std::ifstream file(path, std::ios::binary | std::ios::ate);
    const auto length = file.tellg();
    if (length <= 0 || length > static_cast<std::streamoff>(kMetadataLimit)) {
        why = "unreadable or oversized 26.4 metadata: " + path.string();
        return false;
    }
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(length));
    file.seekg(0);
    if (!file.read(reinterpret_cast<char*>(bytes.data()), static_cast<std::streamsize>(bytes.size()))) {
        why = "cannot read 26.4 metadata: " + path.string();
        return false;
    }
    std::vector<std::uint8_t> raw;
    if (!mc_nbt::gzip_decompress(bytes.data(), bytes.size(), raw, why)) {
        why = "cannot decompress 26.4 metadata: " + path.string() + ": " + why;
        return false;
    }
    tree.reset(mc_nbt_parse(raw.data(), raw.size()));
    if (mc_nbt_type(tree.get()) != MC_NBT_COMPOUND) {
        why = "invalid 26.4 metadata NBT: " + path.string();
        return false;
    }
    return true;
}

bool read_spawn(mc_nbt_tag* level, SavedWorld& world) {
    auto* spawn = mc_nbt_find(level, "spawn");
    auto* position = mc_nbt_find(spawn, "pos");
    auto* yaw = mc_nbt_find(spawn, "yaw");
    auto* pitch = mc_nbt_find(spawn, "pitch");
    if (!string_is(mc_nbt_find(spawn, "dimension"), kOverworld) ||
        mc_nbt_type(position) != MC_NBT_INT_ARRAY || mc_nbt_array_len(position) != 3 ||
        mc_nbt_type(yaw) != MC_NBT_FLOAT || mc_nbt_type(pitch) != MC_NBT_FLOAT) {
        return false;
    }
    world.spawn_x = static_cast<std::int32_t>(mc_nbt_array_at(position, 0, 0));
    world.spawn_y = static_cast<std::int32_t>(mc_nbt_array_at(position, 1, 0));
    world.spawn_z = static_cast<std::int32_t>(mc_nbt_array_at(position, 2, 0));
    world.yaw = static_cast<float>(mc_nbt_get_double(yaw, 0));
    world.pitch = static_cast<float>(mc_nbt_get_double(pitch, 0));
    return world.spawn_x >= -kMaxBlockCoordinate && world.spawn_x < kMaxBlockCoordinate &&
           world.spawn_z >= -kMaxBlockCoordinate && world.spawn_z < kMaxBlockCoordinate &&
           world.spawn_y >= kFirstBlockY && world.spawn_y <= kLastBlockY &&
           std::isfinite(world.yaw) && std::isfinite(world.pitch);
}

bool supported_generator(mc_nbt_tag* data) {
    auto* dim = mc_nbt_find(mc_nbt_find(data, "dimensions"), kOverworld.data());
    auto* generator = mc_nbt_find(dim, "generator");
    auto* settings = mc_nbt_find(generator, "settings");
    auto* layers = mc_nbt_find(settings, "layers");
    auto* structure_overrides = mc_nbt_find(settings, "structure_overrides");
    if (!string_is(mc_nbt_find(dim, "type"), kOverworld) ||
        !string_is(mc_nbt_find(generator, "type"), "minecraft:flat") ||
        !string_is(mc_nbt_find(settings, "biome"), kPlains) ||
        !integer_is(mc_nbt_find(data, "generate_structures"), MC_NBT_BYTE, 0) ||
        !integer_is(mc_nbt_find(settings, "features"), MC_NBT_BYTE, 0) ||
        !integer_is(mc_nbt_find(settings, "lakes"), MC_NBT_BYTE, 0) ||
        !absent_or_empty_list(structure_overrides) ||
        mc_nbt_type(layers) != MC_NBT_LIST || mc_nbt_count(layers) != kFlatThickness.size()) {
        return false;
    }
    for (std::size_t i = 0; i < kFlatThickness.size(); ++i) {
        auto* layer = mc_nbt_at(layers, i);
        if (!integer_is(mc_nbt_find(layer, "height"), MC_NBT_INT, kFlatThickness[i]) ||
            !string_is(mc_nbt_find(layer, "block"), kBlocks[i + 1])) {
            return false;
        }
    }
    return true;
}

bool supported_noise_generator(mc_nbt_tag* data) {
    auto* dim = mc_nbt_find(mc_nbt_find(data, "dimensions"), kOverworld.data());
    auto* generator = mc_nbt_find(dim, "generator");
    auto* biome_source = mc_nbt_find(generator, "biome_source");
    return string_is(mc_nbt_find(dim, "type"), kOverworld) &&
           string_is(mc_nbt_find(generator, "type"), "minecraft:noise") &&
           string_is(mc_nbt_find(generator, "settings"), kOverworld) &&
           string_is(mc_nbt_find(biome_source, "type"), "minecraft:multi_noise") &&
           string_is(mc_nbt_find(biome_source, "preset"), kOverworld);
}

// C++ integer division truncates toward zero. Region coordinates need floor division.
std::int32_t region_coordinate(std::int32_t chunk) {
    return chunk / 32 - (chunk % 32 < 0);
}

SavedChunkStatus read_chunk(const SavedWorld& world, std::int32_t cx, std::int32_t cz,
                           NbtTree& tree, std::string& why) {
    const auto rx = region_coordinate(cx);
    const auto rz = region_coordinate(cz);
    const auto region_path = world.region_directory /
        ("r." + std::to_string(rx) + "." + std::to_string(rz) + ".mca");
    const auto source = mc::anvil::read_chunk_record_source(region_path.string().c_str(), cx, cz);
    if (source.error != nullptr || (!source.oversized && !source.region)) {
        std::error_code ec;
        const auto status = std::filesystem::status(region_path, ec);
        if (path_is_absent(ec) || (!ec && !std::filesystem::exists(status))) {
            why = "region file is absent";
            return SavedChunkStatus::missing;
        }
        why = "cannot read 26.4 region: " + region_path.string();
        if (source.error != nullptr) why += std::string(": ") + source.error;
        return SavedChunkStatus::error;
    }
    std::span<const std::uint8_t> record;
    if (source.oversized) {
        if (source.version.size % kSectorBytes != 0) {
            why = "invalid 26.4 region size";
            return SavedChunkStatus::error;
        }
        record = source.record;
    } else {
        const auto& region = *source.region;
        if (region.size() < 2 * kSectorBytes || region.size() % kSectorBytes != 0) {
            why = "invalid 26.4 region size";
            return SavedChunkStatus::error;
        }
        const auto index = static_cast<std::size_t>((cx - rx * 32) + (cz - rz * 32) * 32);
        Reader header(region.data() + 4 * index, 4);
        std::int32_t raw_location = 0;
        if (header.read_i32(raw_location) != CodecError::none) {
            why = "cannot read 26.4 region location";
            return SavedChunkStatus::error;
        }
        const auto location = static_cast<std::uint32_t>(raw_location);
        if (location != 0) {
            const auto offset = static_cast<std::uint64_t>(location >> 8) * kSectorBytes;
            const auto allocation = static_cast<std::size_t>(location & 255U) * kSectorBytes;
            if (offset < 2 * kSectorBytes || offset > region.size() ||
                allocation == 0 || allocation > region.size() - offset) {
                why = "26.4 region location points outside the allocated file sectors";
                return SavedChunkStatus::error;
            }
            Reader chunk(region.data() + static_cast<std::size_t>(offset), allocation);
            std::int32_t length = 0;
            if (chunk.read_i32(length) != CodecError::none || length <= 1 ||
                static_cast<std::size_t>(length) > chunk.remaining()) {
                why = "invalid 26.4 region chunk record length";
                return SavedChunkStatus::error;
            }
            record = {chunk.current(), static_cast<std::size_t>(length)};
        }
    }
    if (record.empty()) {
        why = "region location is empty";
        return SavedChunkStatus::missing;
    }
    if (record.size() <= 1) {
        why = "invalid 26.4 region chunk record length";
        return SavedChunkStatus::error;
    }
    const auto compression = record.front();
    if (compression < 1 || compression > 3) {
        why = "unsupported 26.4 region compression or external chunk record";
        return SavedChunkStatus::unsupported;
    }
    std::vector<std::uint8_t> raw;
    if (!mc_nbt::decompress_payload(record.data() + 1, record.size() - 1, compression, raw, why)) {
        return SavedChunkStatus::error;
    }
    tree.reset(mc_nbt_parse(raw.data(), raw.size()));
    if (mc_nbt_type(tree.get()) != MC_NBT_COMPOUND) {
        why = "invalid 26.4 chunk NBT";
        return SavedChunkStatus::error;
    }
    if (!integer_is(mc_nbt_find(tree.get(), "xPos"), MC_NBT_INT, cx) ||
        !integer_is(mc_nbt_find(tree.get(), "zPos"), MC_NBT_INT, cz)) {
        why = "26.4 chunk NBT coordinates disagree with its region location";
        return SavedChunkStatus::error;
    }
    if (!integer_is(mc_nbt_find(tree.get(), "DataVersion"), MC_NBT_INT, kSavedWorldDataVersion) ||
        !integer_is(mc_nbt_find(tree.get(), "yPos"), MC_NBT_INT, kFirstSection)) {
        why = "unsupported saved chunk world version or height";
        return SavedChunkStatus::unsupported;
    }
    auto* status = mc_nbt_find(tree.get(), "status");
    if (mc_nbt_type(status) != MC_NBT_STRING) {
        why = "26.4 chunk status is absent or malformed";
        return SavedChunkStatus::error;
    }
    if (!string_is(status, "minecraft:full")) {
        why = "26.4 chunk is present but not fully generated";
        return SavedChunkStatus::missing;
    }
    return SavedChunkStatus::ok;
}

struct ChunkSection {
    mc_nbt_tag* packed_blocks = nullptr;
    const std::uint8_t* sky = nullptr;
    std::array<std::int32_t, kBlocks.size()> palette{};
    std::int32_t palette_size = 0;
};

constexpr unsigned flat_block_at(std::size_t block) {
    const auto y = block / (16 * 16);
    if (y == 0) return 1;
    if (y < 4) return 2;
    return y == 4 ? 3U : 0U;
}

bool read_section(mc_nbt_tag* tag, int section, const std::array<std::int32_t, kBlocks.size()>& wire_blocks,
                  ChunkSection& out) {
    auto* blocks = mc_nbt_find(tag, "block_states");
    auto* palette = mc_nbt_find(blocks, "palette");
    auto* packed = mc_nbt_find(blocks, "data");
    auto* biomes = mc_nbt_find(tag, "biomes");
    auto* biome_palette = mc_nbt_find(biomes, "palette");
    const std::size_t size = section == 0 ? kBlocks.size() : 1;
    if (mc_nbt_type(palette) != MC_NBT_LIST || mc_nbt_count(palette) != size ||
        mc_nbt_type(biome_palette) != MC_NBT_LIST || mc_nbt_count(biome_palette) != 1 ||
        !string_is(mc_nbt_at(biome_palette, 0), kPlains) || mc_nbt_find(biomes, "data") != nullptr ||
        mc_nbt_find(tag, "noise_biomes") != nullptr) {
        return false;
    }
    std::array<unsigned, kBlocks.size()> material{};
    unsigned seen = 0;
    for (std::size_t i = 0; i < size; ++i) {
        const char* name = mc_nbt_get_string(mc_nbt_at(palette, i));
        const auto found = name != nullptr ? std::ranges::find(kBlocks, std::string_view(name)) : kBlocks.end();
        if (found == kBlocks.end()) return false;
        const auto id = static_cast<unsigned>(found - kBlocks.begin());
        if ((seen & (1U << id)) != 0) return false;
        seen |= 1U << id;
        material[i] = id;
        out.palette[i] = wire_blocks[id];
    }
    if (section == 0) {
        constexpr std::size_t kBlocksPerLong = 16;
        constexpr std::size_t kBlockLongCount = 4096 / kBlocksPerLong;
        if (mc_nbt_type(packed) != MC_NBT_LONG_ARRAY || mc_nbt_array_len(packed) != kBlockLongCount) {
            return false;
        }
        for (std::size_t i = 0; i < kBlockLongCount; ++i) {
            auto bits = static_cast<std::uint64_t>(mc_nbt_array_at(packed, i, 0));
            for (std::size_t cell = 0; cell < kBlocksPerLong; ++cell, bits >>= 4U) {
                const auto id = bits & 15U;
                if (id >= size || material[id] != flat_block_at(i * kBlocksPerLong + cell)) {
                    return false;
                }
            }
        }
    } else if (packed != nullptr || material[0] != 0) {
        return false;
    }
    out.packed_blocks = packed;
    out.palette_size = static_cast<std::int32_t>(size);
    return true;
}

bool read_light(mc_nbt_tag* tag, int section, ChunkSection& out) {
    auto* sky = mc_nbt_find(tag, "SkyLight");
    auto* block = mc_nbt_find(tag, "BlockLight");
    if (block != nullptr) {
        std::size_t count = 0;
        const auto* data = mc_nbt_byte_array_data(block, &count);
        if (count != kLightBytes || !std::ranges::all_of(std::span(data, count), [](auto byte) { return byte == 0; })) {
            return false;
        }
    }
    if (sky == nullptr) return section > 1;
    std::size_t count = 0;
    out.sky = mc_nbt_byte_array_data(sky, &count);
    if (count != kLightBytes) return false;
    const auto* lit = out.sky + (section == 0 ? 5 * 128 : 0);
    return std::all_of(out.sky, lit, [](auto byte) { return byte == 0; }) &&
           std::all_of(lit, out.sky + count, [](auto byte) { return byte == 255; });
}

bool read_sections(mc_nbt_tag* chunk, const std::array<std::int32_t, kBlocks.size()>& wire_blocks,
                   std::array<ChunkSection, kSectionCount>& sections) {
    auto* tags = mc_nbt_find(chunk, "sections");
    if (mc_nbt_type(tags) != MC_NBT_LIST || mc_nbt_count(tags) != kSectionCount ||
        !integer_is(mc_nbt_find(chunk, "isLightOn"), MC_NBT_BYTE, 1)) {
        return false;
    }
    std::uint32_t seen_sections = 0;
    for (std::size_t i = 0; i < sections.size(); ++i) {
        auto* tag = mc_nbt_at(tags, i);
        auto* y = mc_nbt_find(tag, "Y");
        if (mc_nbt_type(y) != MC_NBT_BYTE) return false;
        const auto section = static_cast<int>(mc_nbt_get_int(y, 0)) - kFirstSection;
        if (section < 0 || section >= kSectionCount || (seen_sections & (1U << section)) != 0) return false;
        seen_sections |= 1U << section;
        auto& out = sections[section];
        if (!read_section(tag, section, wire_blocks, out) || !read_light(tag, section, out)) {
            return false;
        }
    }
    return true;
}

void append_longs(WriteBuffer& output, mc_nbt_tag* packed) {
    for (std::size_t i = 0; i < mc_nbt_array_len(packed); ++i) {
        output.append_i64(mc_nbt_array_at(packed, i, 0));
    }
}

bool append_heightmaps(WriteBuffer& output, mc_nbt_tag* chunk) {
    constexpr std::array names{
        "WORLD_SURFACE", "MOTION_BLOCKING", "MOTION_BLOCKING_NO_LEAVES"};
    constexpr std::array ids{1, 4, 5};
    auto* heightmaps = mc_nbt_find(chunk, "Heightmaps");
    output.append_varint(static_cast<std::int32_t>(names.size()));
    for (std::size_t i = 0; i < names.size(); ++i) {
        auto* packed = mc_nbt_find(heightmaps, names[i]);
        if (mc_nbt_type(packed) != MC_NBT_LONG_ARRAY || mc_nbt_array_len(packed) != kHeightmapLongCount) {
            return false;
        }
        for (std::size_t column = 0; column < 256; ++column) {
            const auto bits = static_cast<std::uint64_t>(mc_nbt_array_at(packed, column / 7, 0));
            if (((bits >> ((column % 7) * 9)) & 511U) != 5) return false;
        }
        output.append_varint(ids[i]);
        output.append_varint(static_cast<std::int32_t>(kHeightmapLongCount));
        append_longs(output, packed);
    }
    return true;
}

void append_sections(WriteBuffer& output, const std::array<ChunkSection, kSectionCount>& sections,
                     std::int32_t biome) {
    WriteBuffer data;
    for (const auto& section : sections) {
        const bool single = section.palette_size == 1;
        data.append_u16(single ? 0 : 5 * 16 * 16);
        data.append_u16(0); // Validated flat terrain contains no fluid states.
        data.append_u8(single ? 0 : 4);
        if (!single) data.append_varint(section.palette_size);
        for (std::int32_t i = 0; i < section.palette_size; ++i) data.append_varint(section.palette[i]);
        append_longs(data, section.packed_blocks);
        data.append_u8(0); // One biome covers all 4096 entries.
        data.append_varint(biome);
    }
    output.append_varint(static_cast<std::int32_t>(data.size()));
    output.append(data.data(), data.size());
}

void append_light_mask(WriteBuffer& output, std::uint32_t mask) {
    // The 778 BitSet codec uses Java BitSet.toByteArray() in little-endian order.
    const auto length = (std::bit_width(mask) + 7U) / 8U;
    output.append_varint(static_cast<std::int32_t>(length));
    for (unsigned i = 0; i < length; ++i) {
        output.append_u8(static_cast<std::uint8_t>(mask >> (i * 8U)));
    }
}

void append_light(WriteBuffer& output, const std::array<ChunkSection, kSectionCount>& sections) {
    constexpr std::uint32_t sky_mask = (1U << kLightSectionCount) - 2;
    append_light_mask(output, sky_mask);
    append_light_mask(output, 0); // No nonzero block light.
    append_light_mask(output, 1); // The light-only section below solid bedrock has no skylight.
    append_light_mask(output, sky_mask | 1); // No emitters in the validated flat fixture.
    output.append_varint(kLightSectionCount - 1);
    // The saved -3 section is full sky. All sections above it were validated
    // as air with no emitters, so omitted layers extend this exact sky value.
    for (const auto& section : sections) {
        output.append_varint(static_cast<std::int32_t>(kLightBytes));
        output.append(section.sky != nullptr ? section.sky : sections[1].sky, kLightBytes);
    }
    output.append_varint(static_cast<std::int32_t>(kLightBytes));
    output.append(sections[1].sky, kLightBytes);
    output.append_varint(0); // Block light array list.
}

}  // namespace

bool read_saved_world(const std::filesystem::path& world_directory, SavedWorld& out, std::string& why) {
    why.clear();
    if (world_directory.empty()) {
        why = "26.4 world directory is empty";
        return false;
    }
    NbtTree level(nullptr, mc_nbt_free);
    NbtTree generation(nullptr, mc_nbt_free);
    if (!read_metadata(world_directory / "level.dat", level, why) ||
        !read_metadata(world_directory / "data/minecraft/world_gen_settings.dat", generation, why)) {
        return false;
    }
    auto* level_data = mc_nbt_find(level.get(), "Data");
    auto* packs = mc_nbt_find(mc_nbt_find(level_data, "DataPacks"), "Enabled");
    auto* gen_data = mc_nbt_find(generation.get(), "data");
    auto* seed = mc_nbt_find(gen_data, "seed");
    SavedWorld world;
    const bool flat = supported_generator(gen_data);
    if (!integer_is(mc_nbt_find(level_data, "DataVersion"), MC_NBT_INT, kSavedWorldDataVersion) ||
        !integer_is(mc_nbt_find(generation.get(), "DataVersion"), MC_NBT_INT, kSavedWorldDataVersion) ||
        mc_nbt_type(packs) != MC_NBT_LIST || mc_nbt_count(packs) != 1 ||
        !string_is(mc_nbt_at(packs, 0), "vanilla") || mc_nbt_type(seed) != MC_NBT_LONG ||
        (!flat && !supported_noise_generator(gen_data)) || !read_spawn(level_data, world)) {
        why = "unsupported 26.4 world metadata: expected a vanilla Overworld flat or default noise preset";
        return false;
    }
    world.generator = flat ? SavedGenerator::flat : SavedGenerator::noise;
    world.seed = mc_nbt_get_int(seed, 0);
    world.region_directory = world_directory / "dimensions/minecraft/overworld/region";
    std::error_code ec;
    if (!std::filesystem::is_directory(world.region_directory, ec)) {
        why = "saved Overworld region directory is unreadable: " + world.region_directory.string();
        return false;
    }
    out = std::move(world);
    return true;
}

SavedChunkStatus append_saved_chunk(WriteBuffer& out, const SavedWorld& world, std::int32_t cx,
                                   std::int32_t cz, const SavedChunkWireIds& ids, std::string& why,
                                   const TerrainRegistry* terrain) {
    why.clear();
    if (world.region_directory.empty() || (world.generator == SavedGenerator::noise && terrain == nullptr)) {
        why = "missing 26.4 world path or pinned terrain table";
        return SavedChunkStatus::error;
    }
    const auto wire_blocks = std::array{ids.air, ids.bedrock, ids.dirt, ids.grass_block};
    if (world.generator == SavedGenerator::flat) {
        auto sorted = wire_blocks;
        std::ranges::sort(sorted);
        if (sorted.front() < 0 || std::ranges::adjacent_find(sorted) != sorted.end() || ids.plains < 0) {
            why = "invalid 26.4 flat preview wire IDs";
            return SavedChunkStatus::error;
        }
    }
    NbtTree chunk(nullptr, mc_nbt_free);
    const auto status = read_chunk(world, cx, cz, chunk, why);
    if (status != SavedChunkStatus::ok) return status;
    if (world.generator == SavedGenerator::noise) {
        WriteBuffer payload;
        payload.append_i32(cx);
        payload.append_i32(cz);
        if (!append_noise_chunk_data(payload, chunk.get(), *terrain, cx, cz, why)) return SavedChunkStatus::unsupported;
        if (payload.size() >= kMaxPacketLength) {
            why = "26.4 noise chunk exceeds the packet size limit";
            return SavedChunkStatus::unsupported;
        }
        packet_append(out, kPlayClientboundLevelChunkWithLight, payload.raw());
        return SavedChunkStatus::ok;
    }
    if (!empty_list(mc_nbt_find(chunk.get(), "block_entities")) ||
        !absent_or_empty_list(mc_nbt_find(chunk.get(), "entities"))) {
        why = "saved entities are outside the supported flat preview";
        return SavedChunkStatus::unsupported;
    }
    std::array<ChunkSection, kSectionCount> sections;
    if (!read_sections(chunk.get(), wire_blocks, sections)) {
        why = "saved sections or light are outside the supported flat preview";
        return SavedChunkStatus::unsupported;
    }
    WriteBuffer payload;
    payload.append_i32(cx);
    payload.append_i32(cz);
    if (!append_heightmaps(payload, chunk.get())) {
        why = "saved heightmaps are outside the supported flat preview";
        return SavedChunkStatus::unsupported;
    }
    append_sections(payload, sections, ids.plains);
    payload.append_varint(0); // No block entities in the supported flat preview.
    append_light(payload, sections);
    packet_append(out, kPlayClientboundLevelChunkWithLight, payload.raw());
    return SavedChunkStatus::ok;
}

}  // namespace mc::net::modern778
