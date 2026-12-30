#include "legacy_anvil.h"
#include "nbt.h"

#include <algorithm>
#include <array>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <string_view>

namespace la = mc::legacy_anvil;
using Tree = std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)>;
using Bytes = std::vector<std::uint8_t>;
using la::Dimension;
using la::ReadStatus;
constexpr std::int32_t X = -33, Z = 32;
constexpr std::size_t Sector = 4096;

void require(bool result, std::string_view message) {
    if (!result) { std::cerr << "FAILED: " << message << '\n'; std::exit(1); }
}
void expect(const la::ReadResult& result, ReadStatus status, std::string_view message) {
    if (result.status != status || bool(result.chunk) != (status == ReadStatus::ok)) {
        std::cerr << "FAILED: " << message << " (status " << int(result.status)
                  << ", detail: " << result.detail << ")\n";
        std::exit(1);
    }
}
mc_nbt_tag* add(mc_nbt_tag* parent, mc_nbt_tag* child) {
    require(mc_nbt_append(parent, child) == 1, "append fixture NBT");
    return mc_nbt_at(parent, mc_nbt_count(parent) - 1);
}
Bytes serialize(const mc_nbt_tag* tag) {
    Bytes out;
    require(mc_nbt::serialize_to(tag, out), "serialize fixture NBT");
    return out;
}

Tree fixture(Dimension dim, bool empty_sections = false) {
    Tree root(mc_nbt_new_compound(""), &mc_nbt_free);
    add(root.get(), mc_nbt_new_int("DataVersion", 1343));
    auto* level = add(root.get(), mc_nbt_new_compound("Level"));
    add(level, mc_nbt_new_int("xPos", X));
    add(level, mc_nbt_new_int("zPos", Z));
    add(level, mc_nbt_new_byte("TerrainPopulated", 1));
    add(level, mc_nbt_new_byte("LightPopulated", 0));
    std::array<std::uint8_t, 256> biomes{};
    biomes[0x23] = 255;
    add(level, mc_nbt_new_byte_array("Biomes", biomes.data(), biomes.size()));
    add(level, mc_nbt_new_list("Sections", MC_NBT_END));
    auto* tiles = add(level, mc_nbt_new_list("TileEntities", MC_NBT_END));
    auto* sections = mc_nbt_find(level, "Sections");
    if (empty_sections) return root;
    for (auto y : {15, 0}) {
        auto* section = add(sections, mc_nbt_new_compound(""));
        add(section, mc_nbt_new_byte("Y", static_cast<std::int8_t>(y)));
        std::array<std::uint8_t, 4096> blocks{};
        std::array<std::uint8_t, 2048> data{}, ext{}, block_light{}, sky{};
        blocks[0x123] = 0x76; blocks[0x122] = 0x54; blocks.back() = 0xff;
        data[0x91] = 0xbe; data.back() = 0xf0;
        ext[0x91] = 0xa9; ext.back() = 0xf0;
        block_light[0x91] = 0x34;
        if (la::has_sky_light(dim)) sky[0x91] = 0xd1;
        add(section, mc_nbt_new_byte_array("Blocks", blocks.data(), blocks.size()));
        add(section, mc_nbt_new_byte_array("Data", data.data(), data.size()));
        if (y == 15) add(section, mc_nbt_new_byte_array("Add", ext.data(), ext.size()));
        add(section, mc_nbt_new_byte_array("BlockLight", block_light.data(), block_light.size()));
        add(section, mc_nbt_new_byte_array("SkyLight", sky.data(), sky.size()));
    }
    auto* tile = add(tiles, mc_nbt_new_compound(""));
    add(tile, mc_nbt_new_int("x", X * 16 + 2));
    add(tile, mc_nbt_new_int("y", 0));
    add(tile, mc_nbt_new_int("z", Z * 16 + 2));
    add(tile, mc_nbt_new_string("id", "minecraft:chest"));
    auto* data = add(tile, mc_nbt_new_compound("Nested"));
    add(data, mc_nbt_new_string("CustomName", "preserve me"));
    return root;
}

void check_chunk(const la::Chunk& chunk, Dimension dim) {
    require(chunk.x == X && chunk.z == Z && chunk.dimension == dim, "chunk identity");
    require(chunk.terrain_populated && !chunk.light_populated, "population flags");
    require(chunk.sections[0] && !chunk.sections[1] && chunk.sections[15], "sparse section Y");
    const auto& low = *chunk.sections[0];
    const auto& high = *chunk.sections[15];
    require(low.states[0x122] == 0x054e && low.states[0x123] == 0x076b, "no Add nibble order");
    require(high.states[0x122] == 0x954e && high.states[0x123] == 0xa76b &&
            high.states.back() == 0xffff, "unsigned raw legacy IDs and Add nibble order");
    require(high.block_light[0x91] == 0x34, "raw block light");
    require(high.sky_light[0x91] == (la::has_sky_light(dim) ? 0xd1 : 0), "dimension sky light");
    require(chunk.biomes[0x23] == 0xff && chunk.biomes[0x32] == 0, "raw biome order");
    require(chunk.tile_entities.size() == 1, "tile entities retained");
    const auto& tile = chunk.tile_entities[0];
    Tree root(mc_nbt_parse(tile.nbt.data(), tile.nbt.size()), &mc_nbt_free);
    require(root && mc_nbt_name(root.get())[0] == '\0' &&
            std::string_view(mc_nbt_get_string(mc_nbt_find(root.get(), "id"))) == "minecraft:chest" &&
            mc_nbt_find(root.get(), "Nested"), "standalone tile NBT bytes");
    require(tile.nbt == serialize(mc_nbt_at(mc_nbt_find(mc_nbt_find(fixture(dim).get(), "Level"), "TileEntities"), 0)),
            "lossless named-root tile NBT serialization");
}

void be32(Bytes& out, std::size_t pos, std::uint32_t v) {
    for (std::size_t i = 0; i < 4; ++i) out[pos + i] = static_cast<std::uint8_t>(v >> (24 - i * 8));
}

Bytes region(Bytes payload, std::uint8_t compression) {
    auto count = static_cast<std::uint32_t>((payload.size() + 5 + Sector - 1) / Sector);
    Bytes out((2 + count) * Sector);
    be32(out, 31 * 4, (2U << 8) | count);
    be32(out, 2 * Sector, static_cast<std::uint32_t>(payload.size() + 1));
    out[2 * Sector + 4] = compression;
    std::copy(payload.begin(), payload.end(), out.begin() + 2 * Sector + 5);
    return out;
}

void write_file(const std::filesystem::path& path, const Bytes& data) {
    std::filesystem::create_directories(path.parent_path());
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    out.write(reinterpret_cast<const char*>(data.data()), static_cast<std::streamsize>(data.size()));
    require(bool(out), "write scratch region");
}

void synthetic_tests(const std::filesystem::path& scratch) {
    const auto dim = Dimension::overworld;
    auto decode = [&](const Tree& root, ReadStatus status, const char* message) {
        expect(la::decode_chunk(serialize(root.get()), X, Z, dim), status, message);
    };
    auto root = fixture(dim);
    auto nbt = serialize(root.get());
    auto good = la::decode_chunk(nbt, X, Z, dim);
    expect(good, ReadStatus::ok, "decode NBT");
    check_chunk(*good.chunk, dim);
    decode(fixture(dim, true), ReadStatus::ok, "legit empty compounds and sections");
    expect(la::decode_chunk(nbt, X + 1, Z, dim), ReadStatus::corrupt, "wrong slot coordinates");
    expect(la::decode_chunk(nbt, X, Z, Dimension::nether), ReadStatus::corrupt, "wrong dimension skylight");
    expect(la::decode_chunk(nbt, X, Z, static_cast<Dimension>(2)), ReadStatus::invalid_argument, "invalid dimension");
    auto truncated = nbt;
    truncated.pop_back();
    expect(la::decode_chunk(truncated, X, Z, dim), ReadStatus::corrupt, "truncated root");
    auto trailing = nbt;
    trailing.push_back(0);
    expect(la::decode_chunk(trailing, X, Z, dim), ReadStatus::corrupt, "trailing root bytes");
    require(mc_nbt_set_int(mc_nbt_find(root.get(), "DataVersion"), 3700) == 1, "set version");
    decode(root, ReadStatus::unsupported_version, "modern DataVersion rejected");
    require(mc_nbt_remove(root.get(), "DataVersion") == 1, "remove version");
    decode(root, ReadStatus::unsupported_version, "untagged data rejected");
    add(root.get(), mc_nbt_new_short("DataVersion", 1343));
    decode(root, ReadStatus::corrupt, "incorrect DataVersion type rejected");
    root = fixture(dim);
    add(root.get(), mc_nbt_new_list("sections", MC_NBT_END));
    decode(root, ReadStatus::corrupt, "modern root sections cannot masquerade as 1343");
    root = fixture(dim);
    auto* modern = mc_nbt_at(mc_nbt_find(mc_nbt_find(root.get(), "Level"), "Sections"), 0);
    add(modern, mc_nbt_new_compound("block_states"));
    decode(root, ReadStatus::corrupt, "modern section palette cannot masquerade as 1343");
    root = fixture(dim);
    auto* level = mc_nbt_find(root.get(), "Level");
    require(mc_nbt_set_int(mc_nbt_find(level, "TerrainPopulated"), 2) == 1, "set malformed status");
    decode(root, ReadStatus::corrupt, "nonboolean status rejected");
    require(mc_nbt_set_int(mc_nbt_find(level, "TerrainPopulated"), 1) == 1, "restore status");
    require(mc_nbt_set(level, mc_nbt_new_list("Sections", MC_NBT_BYTE)), "wrong list element type");
    decode(root, ReadStatus::corrupt, "wrong empty list element type rejected");
    for (const char* field : {"Blocks", "Data", "Add", "BlockLight", "SkyLight"}) {
        root = fixture(dim);
        level = mc_nbt_find(root.get(), "Level");
        auto* first = mc_nbt_at(mc_nbt_find(level, "Sections"), 0);
        require(mc_nbt_set(first, mc_nbt_new_byte_array(field, nullptr, 0)), "create short array");
        decode(root, ReadStatus::corrupt, "array payload length rejected");
    }
    root = fixture(dim);
    level = mc_nbt_find(root.get(), "Level");
    auto* sections = mc_nbt_find(level, "Sections");
    require(mc_nbt_set_int(mc_nbt_find(mc_nbt_at(sections, 0), "Y"), -1), "set bad Y");
    decode(root, ReadStatus::corrupt, "negative Y rejected");
    require(mc_nbt_set_int(mc_nbt_find(mc_nbt_at(sections, 0), "Y"), 0), "set duplicate Y");
    decode(root, ReadStatus::corrupt, "duplicate Y rejected");
    require(mc_nbt_set_int(mc_nbt_find(mc_nbt_at(sections, 0), "Y"), 15), "restore Y");
    auto* tile = mc_nbt_at(mc_nbt_find(level, "TileEntities"), 0);
    require(mc_nbt_set_int(mc_nbt_find(tile, "x"), -512), "set bad tile X");
    decode(root, ReadStatus::corrupt, "out-of-chunk tile rejected");

    Bytes zlib, gzip;
    require(mc_nbt::zlib_compress(nbt, zlib, good.detail), "compress zlib fixture");
    require(mc_nbt::gzip_compress(nbt, gzip, good.detail), "compress gzip fixture");
    auto try_region = [&](const char* fixture_name, const Bytes& bytes, ReadStatus status) {
        const auto directory = scratch / fixture_name / "region";
        write_file(directory / "r.-2.1.mca", bytes);
        auto result = la::read_region_chunk(directory, X, Z, dim);
        expect(result, status, fixture_name);
        if (result.chunk) check_chunk(*result.chunk, dim);
    };
    expect(la::read_region_chunk(scratch / "does-not-exist", X, Z, dim), ReadStatus::missing, "region absent");
    try_region("empty_slot", Bytes(2 * Sector), ReadStatus::missing);
    try_region("zero_file", {}, ReadStatus::corrupt);
    try_region("short_file", Bytes(2 * Sector - 1), ReadStatus::corrupt);
    try_region("zlib", region(zlib, 2), ReadStatus::ok);
    const auto directory = scratch / "zlib" / "region";
    const auto first = la::open_region(directory, X, Z);
    require(first.status == ReadStatus::ok && first.bytes, "open a validated region lease");
    expect(la::decode_region_chunk(*first.bytes, X, Z, dim), ReadStatus::ok, "decode leased region");
    expect(la::decode_region_chunk(std::span(*first.bytes).first(Sector), X, Z, dim),
           ReadStatus::corrupt, "short leased region header");
    const auto path = directory / "r.-2.1.mca";
    const auto stamp = std::filesystem::last_write_time(path);
    write_file(path, Bytes(first.bytes->size()));
    std::filesystem::last_write_time(path, stamp);
    const auto replaced = la::open_region(directory, X, Z);
    require(replaced.bytes && replaced.bytes != first.bytes, "same-size region changed with preserved mtime");
    expect(la::decode_region_chunk(*replaced.bytes, X, Z, dim), ReadStatus::missing, "new lease has a hole");
    expect(la::decode_region_chunk(*first.bytes, X, Z, dim), ReadStatus::ok, "active old lease stays intact");
    try_region("gzip", region(gzip, 1), ReadStatus::ok);
    gzip.back() ^= 1;
    try_region("bad_gzip", region(gzip, 1), ReadStatus::corrupt);
    try_region("modern_compression", region(nbt, 3), ReadStatus::corrupt);
    zlib.push_back(0);
    try_region("trailing_zlib", region(zlib, 2), ReadStatus::corrupt);
    zlib.pop_back();
    auto damage = region(zlib, 2);
    be32(damage, 0, 0x201);
    try_region("overlap", damage, ReadStatus::corrupt);
    damage = region(zlib, 2);
    be32(damage, 31 * 4, 0x200);
    try_region("half_zero_slot", damage, ReadStatus::corrupt);
    damage = region(zlib, 2);
    be32(damage, 2 * Sector, 0x80000000U);
    try_region("oversize_length", damage, ReadStatus::corrupt);
    Bytes bomb(17 * 1024 * 1024);
    require(mc_nbt::zlib_compress(bomb, zlib, good.detail), "compress bounded-inflate fixture");
    try_region("oversize_inflate", region(zlib, 2), ReadStatus::corrupt);
    for (auto classic_dimension : {Dimension::nether, Dimension::end}) {
        auto world = scratch / "dimension_dirs";
        require(mc_nbt::zlib_compress(serialize(fixture(classic_dimension).get()), zlib, good.detail), "dimension fixture compression");
        write_file(world / (classic_dimension == Dimension::nether ? "DIM-1" : "DIM1") / "region" / "r.-2.1.mca", region(zlib, 2));
        auto result = la::read_world_chunk(world, X, Z, classic_dimension);
        expect(result, ReadStatus::ok, "dimension-specific world paths");
        check_chunk(*result.chunk, classic_dimension);
    }
}

void vanilla_world(const std::filesystem::path& world) {
    unsigned chunks = 0, populated = 0, sections = 0, tiles = 0;
    for (int z = -16; z <= 16; ++z) for (int x = -16; x <= 16; ++x) {
        auto result = la::read_world_chunk(world, x, z, Dimension::overworld);
        if (result.status == ReadStatus::missing) continue;
        if (result.status != ReadStatus::ok) std::cerr << "Vanilla slot (" << x << ',' << z << ")\n";
        expect(result, ReadStatus::ok, "original 1.12.2 overworld chunk");
        ++chunks;
        const auto& chunk = *result.chunk;
        if (chunk.terrain_populated) ++populated;
        for (const auto& section : chunk.sections) if (section) ++sections;
        tiles += static_cast<unsigned>(chunk.tile_entities.size());
    }
    require(chunks > 0 && populated > 0 && sections > 0, "nonempty generated vanilla fixture");
    auto origin = la::read_world_chunk(world, 0, 0, Dimension::overworld);
    expect(origin, ReadStatus::ok, "original flat spawn chunk");
    const auto& section = origin.chunk->sections[0];
    constexpr std::size_t spawn_column = 8 * 16 + 8;
    require(section && section->states[spawn_column] == (7 << 4) &&
            section->states[0x100 + spawn_column] == (3 << 4) &&
            section->states[0x200 + spawn_column] == (3 << 4) &&
            section->states[0x300 + spawn_column] == (2 << 4) &&
            section->states[0x400 + spawn_column] == 0,
            "original flat spawn (8,4,8): bedrock, dirt, dirt, grass, air");
    std::cout << "Vanilla evidence: " << chunks << " chunks, " << populated << " populated, "
              << sections << " sections, " << tiles << " block entities\n";
}

int main(int argc, char** argv) {
    require(argc >= 2, "usage: legacy_anvil_selftest scratch-directory [flat-vanilla-world]");
    synthetic_tests(std::filesystem::path(argv[1]) / "cases");
    if (argc >= 3) vanilla_world(argv[2]);
    std::cout << "legacy_anvil_selftest passed\n";
}
