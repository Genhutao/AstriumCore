#include "modern778_terrain.h"

#include <algorithm>
#include <array>
#include <bit>
#include <fstream>
#include <map>
#include <span>
#include <string_view>
#include <unordered_map>
#include <vector>

#include "nbt.h"
#include "sha256_bytes.h"

namespace mc::net::modern778 {

class TerrainRegistry {
public:
    struct State {
        std::string_view key;
        std::uint8_t flags;
        std::uint8_t block_entity_type;
    };
    // Lookup keys refer to this immutable, digest-checked buffer.
    std::string table;
    std::vector<State> states;
    std::unordered_map<std::string_view, std::uint32_t> blocks;
    std::unordered_map<std::string_view, std::uint32_t> defaults;
    std::unordered_map<std::string_view, std::uint32_t> biomes;
};

namespace {
constexpr std::size_t kTableSize = 3267739;
constexpr std::string_view kTableHash = "613ff53e6e6e9478e30e3b9c3c26b7e67840acb1cd85179891b06fb9ae7b694f";
constexpr std::size_t kBlockCount = 37840;
constexpr std::size_t kBiomeCount = 68;
constexpr std::size_t kCells = 4096;
constexpr int kMinSection = -4;
constexpr int kSectionCount = 24;
constexpr int kLightSectionCount = kSectionCount + 2;
constexpr std::size_t kLightLayerBytes = 2048;
constexpr std::size_t kLightSliceBytes = 128;
constexpr std::uint8_t kChest = 1;
constexpr std::uint8_t kSpawner = 9;

std::string_view next_line(std::string_view& text) {
    const auto end = text.find('\n');
    if (end == std::string_view::npos) return {};
    const auto line = text.substr(0, end);
    text.remove_prefix(end + 1);
    return line;
}

bool verify_hash(std::string_view text) {
    constexpr std::string_view hex = "0123456789abcdef";
    const auto hash = sha256_bytes({reinterpret_cast<const std::uint8_t*>(text.data()), text.size()});
    for (std::size_t i = 0; i < hash.size(); ++i) {
        if (kTableHash[2 * i] != hex[hash[i] >> 4U] || kTableHash[2 * i + 1] != hex[hash[i] & 15U]) return false;
    }
    return true;
}

bool parse_table(TerrainRegistry& registry) {
    std::string_view text(registry.table);
    if (next_line(text) != "ASTRIUM-778-TERRAIN-1" || next_line(text) != "blocks\t37840") return false;
    registry.states.reserve(kBlockCount);
    registry.blocks.reserve(kBlockCount);
    registry.defaults.reserve(1400);
    registry.biomes.reserve(kBiomeCount);
    for (std::uint32_t id = 0; id < kBlockCount; ++id) {
        const auto row = next_line(text);
        const auto tab = row.rfind('\t');
        if (tab == 0 || tab == std::string_view::npos || row.size() - tab != 2 ||
            row.back() < '0' || row.back() > '7') return false;
        const auto key = row.substr(0, tab);
        const auto base = key.substr(0, key.find('['));
        const auto flags = static_cast<std::uint8_t>(row.back() - '0');
        const std::uint8_t type = base == "minecraft:chest" ? kChest : base == "minecraft:spawner" ? kSpawner : 0;
        if (!registry.blocks.emplace(key, id).second ||
            ((flags & 4U) != 0 && !registry.defaults.emplace(base, id).second)) return false;
        registry.states.push_back({key, flags, type});
    }
    if (next_line(text) != "biomes\t68") return false;
    for (std::uint32_t id = 0; id < kBiomeCount; ++id) {
        const auto key = next_line(text);
        if (key.empty() || !registry.biomes.emplace(key, id).second) return false;
    }
    return text.empty();
}

constexpr std::uint32_t kUnknownId = UINT32_MAX;

std::uint32_t block_id(mc_nbt_tag* entry, const TerrainRegistry& registry) {
    // Mixed ListTag codecs put compact string entries in one-key, empty-name compounds.
    if (mc_nbt_type(entry) == MC_NBT_COMPOUND && mc_nbt_count(entry) == 1) {
        if (auto* wrapped = mc_nbt_find(entry, ""); wrapped != nullptr) entry = wrapped;
    }
    const bool compact = mc_nbt_type(entry) == MC_NBT_STRING;
    const char* name = mc_nbt_get_string(compact ? entry : mc_nbt_find(entry, "id"));
    if (name == nullptr) return kUnknownId;
    const auto def = registry.defaults.find(name);
    if (def == registry.defaults.end()) return kUnknownId;
    if (compact) return def->second;
    auto* props = mc_nbt_find(entry, "properties");
    if (mc_nbt_count(entry) != (props != nullptr ? 2U : 1U) ||
        (props != nullptr && mc_nbt_type(props) != MC_NBT_COMPOUND)) return kUnknownId;
    if (props == nullptr || mc_nbt_count(props) == 0) return def->second;

    // A stored override applies to the stock default, including when the codec
    // omitted some properties. Unknown names, duplicate keys and values not in
    // the pinned state table are not converted to air or silently defaulted.
    auto state = registry.states[def->second].key;
    const auto open = state.find('[');
    if (open == std::string_view::npos || state.back() != ']') return kUnknownId;
    state = state.substr(open + 1, state.size() - open - 2);
    std::map<std::string_view, std::string_view> values;
    while (!state.empty()) {
        const auto end = state.find(',');
        const auto pair = state.substr(0, end);
        const auto eq = pair.find('=');
        if (eq == std::string_view::npos) return kUnknownId;
        values.emplace(pair.substr(0, eq), pair.substr(eq + 1));
        if (end == std::string_view::npos) break;
        state.remove_prefix(end + 1);
    }
    const auto count = mc_nbt_count(props);
    if (count > values.size() || values.size() > 32) return kUnknownId;
    std::array<std::string_view, 32> seen{};
    for (std::size_t i = 0; i < count; ++i) {
        auto* prop = mc_nbt_at(props, i);
        const char* value = mc_nbt_get_string(prop);
        const auto found = values.find(mc_nbt_name(prop));
        const auto end = seen.begin() + static_cast<std::ptrdiff_t>(i);
        if (value == nullptr || found == values.end() || std::find(seen.begin(), end, found->first) != end) return kUnknownId;
        seen[i] = found->first;
        found->second = value;
    }
    std::string key(name);
    key += '[';
    for (const auto& [prop, value] : values) {
        key.append(prop);
        key += '=';
        key.append(value);
        key += ',';
    }
    key.back() = ']';
    const auto found = registry.blocks.find(key);
    return found == registry.blocks.end() ? kUnknownId : found->second;
}

struct Palette {
    std::vector<std::uint32_t> ids;
    mc_nbt_tag* packed = nullptr;
    unsigned bits = 0;
};

bool read_palette(mc_nbt_tag* container, const TerrainRegistry& registry, bool blocks, Palette& out) {
    auto* palette = mc_nbt_find(container, "palette");
    const auto count = mc_nbt_count(palette);
    if (mc_nbt_type(palette) != MC_NBT_LIST || count == 0 || count > kCells) return false;
    out.ids.reserve(count);
    for (std::size_t i = 0; i < count; ++i) {
        auto* entry = mc_nbt_at(palette, i);
        std::uint32_t id = kUnknownId;
        if (blocks) {
            id = block_id(entry, registry);
        } else if (const auto* key = mc_nbt_get_string(entry); key != nullptr) {
            if (const auto found = registry.biomes.find(key); found != registry.biomes.end()) id = found->second;
        }
        if (id == kUnknownId) return false;
        out.ids.push_back(id);
    }
    out.packed = mc_nbt_find(container, "data");
    if (count == 1) return out.packed == nullptr;
    out.bits = std::max(blocks ? 4U : 1U, static_cast<unsigned>(std::bit_width(count - 1)));
    const auto per_word = 64U / out.bits;
    return mc_nbt_type(out.packed) == MC_NBT_LONG_ARRAY &&
           mc_nbt_array_len(out.packed) == (kCells + per_word - 1) / per_word;
}

struct BlockEntity {
    mc_nbt_tag* tag;
    std::size_t cell;
    std::int32_t x, y, z;
    std::uint8_t type;
};

bool read_block_entities(mc_nbt_tag* chunk, std::int32_t cx, std::int32_t cz, std::vector<BlockEntity>& out) {
    auto* list = mc_nbt_find(chunk, "block_entities");
    if (mc_nbt_type(list) != MC_NBT_LIST || mc_nbt_count(list) > 128) return false;
    for (std::size_t i = 0; i < mc_nbt_count(list); ++i) {
        auto* tag = mc_nbt_at(list, i);
        const auto* name = mc_nbt_get_string(mc_nbt_find(tag, "id"));
        const std::string_view id = name != nullptr ? name : "";
        const std::uint8_t type = id == "minecraft:chest" ? kChest : id == "minecraft:mob_spawner" ? kSpawner : 0;
        if (type == 0) return false;
        auto* tx = mc_nbt_find(tag, "x");
        auto* ty = mc_nbt_find(tag, "y");
        auto* tz = mc_nbt_find(tag, "z");
        if (mc_nbt_type(tx) != MC_NBT_INT || mc_nbt_type(ty) != MC_NBT_INT || mc_nbt_type(tz) != MC_NBT_INT) return false;
        const auto x = mc_nbt_get_int(tx, 0) - static_cast<std::int64_t>(cx) * 16;
        const auto y = mc_nbt_get_int(ty, 0);
        const auto z = mc_nbt_get_int(tz, 0) - static_cast<std::int64_t>(cz) * 16;
        if (x < 0 || x >= 16 || y < -64 || y >= 320 || z < 0 || z >= 16) return false;
        const auto cell = static_cast<std::size_t>(x + z * 16 + (y + 64) * 256);
        if (std::ranges::any_of(out, [cell](const auto& entity) { return entity.cell == cell; })) return false;
        out.push_back({tag, cell, static_cast<std::int32_t>(x), static_cast<std::int32_t>(y), static_cast<std::int32_t>(z), type});
    }
    return true;
}

bool append_block_entities(WriteBuffer& out, const std::vector<BlockEntity>& entities) {
    out.append_varint(static_cast<std::int32_t>(entities.size()));
    for (const auto& entity : entities) {
        out.append_u8(static_cast<std::uint8_t>((entity.x << 4) | entity.z));
        out.append_u16(static_cast<std::uint16_t>(entity.y));
        out.append_varint(entity.type);
        if (entity.type == kChest) {
            // Stock ChestBlockEntity has no getUpdateTag override: no items,
            // loot seeds, components or persistence data in the chunk packet.
            out.append_u8(0);
            continue;
        }
        const auto size = mc_nbt_serialized_size(entity.tag);
        if (size == 0 || size > 64U * 1024U) return false;
        std::vector<std::uint8_t> nbt(size);
        if (mc_nbt_serialize(entity.tag, nbt.data(), size) != size) return false;
        std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)> tag(mc_nbt_parse(nbt.data(), nbt.size()), mc_nbt_free);
        if (!tag) return false;
        for (const auto* name : {"id", "x", "y", "z", "keepPacked", "components", "SpawnPotentials"}) {
            (void)mc_nbt_remove(tag.get(), name);
        }
        constexpr std::array fields{"Delay", "MinSpawnDelay", "MaxSpawnDelay", "SpawnCount",
                                    "MaxNearbyEntities", "RequiredPlayerRange", "SpawnRange"};
        if (mc_nbt_count(tag.get()) != fields.size() + 1 ||
            mc_nbt_type(mc_nbt_find(tag.get(), "SpawnData")) != MC_NBT_COMPOUND ||
            !std::ranges::all_of(fields, [&tag](const char* field) {
                return mc_nbt_type(mc_nbt_find(tag.get(), field)) == MC_NBT_SHORT;
            }) || !mc_nbt::serialize_unnamed_to(tag.get(), nbt)) return false;
        out.append(nbt.data(), nbt.size());
    }
    return true;
}

bool append_palette(WriteBuffer& body, const Palette& palette, const TerrainRegistry& registry, bool blocks,
                    const std::vector<BlockEntity>& entities, std::size_t section) {
    const bool global = palette.bits > 8;
    const auto distinct = blocks ? registry.states.size() : registry.biomes.size();
    const auto width = global ? static_cast<unsigned>(std::bit_width(distinct - 1)) : palette.bits;
    std::array<std::uint32_t, kCells> values;
    if (palette.bits == 0) {
        values.fill(palette.ids.front());
    } else {
        const unsigned per_word = 64U / palette.bits;
        const auto mask = (std::uint64_t{1} << palette.bits) - 1U;
        std::size_t cell = 0;
        for (std::size_t i = 0; i < mc_nbt_array_len(palette.packed); ++i) {
            auto word = static_cast<std::uint64_t>(mc_nbt_array_at(palette.packed, i, 0));
            for (unsigned j = 0; j < per_word && cell < kCells; ++j, word >>= palette.bits) {
                const auto index = static_cast<std::size_t>(word & mask);
                if (index >= palette.ids.size()) return false;
                values[cell++] = palette.ids[index];
            }
        }
    }
    if (blocks) {
        unsigned nonempty = 0;
        unsigned fluid = 0;
        for (const auto id : values) {
            const auto flags = registry.states[id].flags;
            if ((flags & 1U) != 0) continue;  // LevelChunkSection.BlockCounter skips air.
            ++nonempty;
            if ((flags & 2U) != 0) ++fluid;
        }
        for (const auto& entity : entities) {
            if (entity.cell / kCells == section && registry.states[values[entity.cell % kCells]].block_entity_type != entity.type) {
                return false;
            }
        }
        body.append_u16(static_cast<std::uint16_t>(nonempty));
        body.append_u16(static_cast<std::uint16_t>(fluid));
    }
    body.append_u8(static_cast<std::uint8_t>(width));
    if (!global) {
        if (width != 0) body.append_varint(static_cast<std::int32_t>(palette.ids.size()));
        for (const auto id : palette.ids) body.append_varint(static_cast<std::int32_t>(id));
        for (std::size_t i = 0; i < mc_nbt_array_len(palette.packed); ++i) body.append_i64(mc_nbt_array_at(palette.packed, i, 0));
    } else {
        const auto per_word = 64U / width;
        for (std::size_t cell = 0; cell < kCells;) {
            std::uint64_t word = 0;
            for (unsigned j = 0; j < per_word && cell < kCells; ++j) {
                word |= static_cast<std::uint64_t>(values[cell++]) << (j * width);
            }
            body.append_i64(std::bit_cast<std::int64_t>(word));
        }
    }
    return true;
}

bool append_heightmaps(WriteBuffer& out, mc_nbt_tag* chunk) {
    constexpr std::array names{"WORLD_SURFACE", "MOTION_BLOCKING", "MOTION_BLOCKING_NO_LEAVES"};
    constexpr std::array ids{1, 4, 5};
    auto* heightmaps = mc_nbt_find(chunk, "Heightmaps");
    out.append_varint(static_cast<std::int32_t>(names.size()));
    for (std::size_t i = 0; i < names.size(); ++i) {
        auto* packed = mc_nbt_find(heightmaps, names[i]);
        if (mc_nbt_type(packed) != MC_NBT_LONG_ARRAY || mc_nbt_array_len(packed) != 37) return false;
        out.append_varint(ids[i]);
        out.append_varint(37);
        for (std::size_t column = 0; column < 256; ++column) {
            const auto word = static_cast<std::uint64_t>(mc_nbt_array_at(packed, column / 7, 0));
            if (((word >> ((column % 7) * 9)) & 511U) > 384) return false;
        }
        for (std::size_t j = 0; j < 37; ++j) out.append_i64(mc_nbt_array_at(packed, j, 0));
    }
    return true;
}

using SectionTags = std::array<mc_nbt_tag*, kLightSectionCount>;
struct LightLayer {
    const std::uint8_t* bytes = nullptr;
    bool repeat_slice = false;
};
using LightLayers = std::array<LightLayer, kLightSectionCount>;

bool read_lights(const SectionTags& tags, LightLayers& skies, LightLayers& blocks) {
    bool has_sky = false;
    for (std::size_t i = 0; i < tags.size(); ++i) {
        const auto read = [tag = tags[i]](const char* name, LightLayer& layer) {
            auto* nbt = mc_nbt_find(tag, name);
            if (nbt == nullptr) return true;
            std::size_t size = 0;
            layer.bytes = mc_nbt_byte_array_data(nbt, &size);
            return layer.bytes != nullptr && size == kLightLayerBytes;
        };
        if (!read("SkyLight", skies[i]) || !read("BlockLight", blocks[i])) return false;
        has_sky = has_sky || skies[i].bytes != nullptr;
    }
    if (!has_sky) return false;
    // SkyLightSectionStorage repeats local y=0 from the nearest stored layer
    // above an omitted section. Above the saved data, every sky nibble is 15.
    static constexpr auto kFullSky = [] {
        std::array<std::uint8_t, kLightSliceBytes> slice{};
        slice.fill(255);
        return slice;
    }();
    const auto* above = kFullSky.data();
    for (std::size_t i = skies.size(); i-- > 0;) {
        if (skies[i].bytes != nullptr) above = skies[i].bytes;
        else skies[i] = {above, true};
    }
    return true;
}

std::uint32_t populated_mask(const LightLayers& layers) {
    std::uint32_t mask = 0;
    for (std::size_t i = 0; i < layers.size(); ++i) {
        const auto [bytes, repeat] = layers[i];
        if (bytes != nullptr && std::ranges::any_of(std::span(bytes, repeat ? kLightSliceBytes : kLightLayerBytes),
                                                     [](auto value) { return value != 0; })) mask |= 1U << i;
    }
    return mask;
}

void append_mask(WriteBuffer& out, std::uint32_t mask) {
    const auto bytes = (std::bit_width(mask) + 7U) / 8U;
    out.append_varint(static_cast<std::int32_t>(bytes));
    for (unsigned i = 0; i < bytes; ++i) out.append_u8(static_cast<std::uint8_t>(mask >> (8U * i)));
}

void append_lights(WriteBuffer& out, const LightLayers& sky, const LightLayers& block) {
    constexpr std::uint32_t kAll = (1U << kLightSectionCount) - 1U;
    const auto sm = populated_mask(sky);
    const auto bm = populated_mask(block);
    append_mask(out, sm);
    append_mask(out, bm);
    append_mask(out, kAll ^ sm);
    append_mask(out, kAll ^ bm);
    const auto append = [&out](const LightLayers& layers, std::uint32_t mask) {
        out.append_varint(std::popcount(mask));
        for (std::size_t i = 0; i < layers.size(); ++i) {
            if ((mask & (1U << i)) == 0) continue;
            out.append_varint(static_cast<std::int32_t>(kLightLayerBytes));
            const auto [bytes, repeat] = layers[i];
            if (!repeat) out.append(bytes, kLightLayerBytes);
            else for (int slice = 0; slice < 16; ++slice) out.append(bytes, kLightSliceBytes);
        }
    };
    append(sky, sm);
    append(block, bm);
}

}  // namespace

std::shared_ptr<const TerrainRegistry> load_terrain_registry(const std::filesystem::path& file,
                                                             std::string& why) {
    std::ifstream source(file, std::ios::binary | std::ios::ate);
    if (!source || source.tellg() != static_cast<std::streamoff>(kTableSize)) {
        why = "26.4 terrain table is unreadable or has the wrong size: " + file.string();
        return {};
    }
    auto registry = std::make_shared<TerrainRegistry>();
    registry->table.resize(kTableSize);
    source.seekg(0);
    if (!source.read(registry->table.data(), static_cast<std::streamsize>(registry->table.size())) ||
        !verify_hash(registry->table) || !parse_table(*registry)) {
        why = "26.4 terrain table SHA-256 or format mismatch: " + file.string();
        return {};
    }
    return registry;
}

bool append_noise_chunk_data(WriteBuffer& out, mc_nbt_tag* chunk, const TerrainRegistry& registry,
                             std::int32_t cx, std::int32_t cz, std::string& why) {
    auto* sections = mc_nbt_find(chunk, "sections");
    auto* light = mc_nbt_find(chunk, "isLightOn");
    if (mc_nbt_type(sections) != MC_NBT_LIST || mc_nbt_count(sections) < kSectionCount ||
        mc_nbt_count(sections) > kLightSectionCount || mc_nbt_type(light) != MC_NBT_BYTE || mc_nbt_get_int(light, 0) != 1) {
        why = "expected full lit 26.4 Overworld sections";
        return false;
    }
    SectionTags tags{};
    for (std::size_t i = 0; i < mc_nbt_count(sections); ++i) {
        auto* tag = mc_nbt_at(sections, i);
        auto* height = mc_nbt_find(tag, "Y");
        const auto index = mc_nbt_get_int(height, 0) - kMinSection + 1;
        if (mc_nbt_type(height) != MC_NBT_BYTE || index < 0 || index >= kLightSectionCount || tags[index] != nullptr) {
            why = "duplicate, malformed or out-of-range 26.4 section Y";
            return false;
        }
        tags[index] = tag;
    }
    LightLayers sky{}, block_light{};
    if (!read_lights(tags, sky, block_light)) {
        why = "invalid 26.4 saved light arrays";
        return false;
    }
    std::vector<BlockEntity> entities;
    if (!read_block_entities(chunk, cx, cz, entities)) {
        why = "unsupported or malformed 26.4 block entity";
        return false;
    }
    if (!append_heightmaps(out, chunk)) {
        why = "invalid 26.4 saved heightmaps";
        return false;
    }
    WriteBuffer data;
    for (std::size_t i = 0; i < kSectionCount; ++i) {
        auto* tag = tags[i + 1];
        Palette blocks, biomes;
        if (!read_palette(mc_nbt_find(tag, "block_states"), registry, true, blocks) ||
            !read_palette(mc_nbt_find(tag, "biomes"), registry, false, biomes) ||
            !append_palette(data, blocks, registry, true, entities, i) ||
            !append_palette(data, biomes, registry, false, entities, i)) {
            why = "invalid or unsupported 26.4 palette, cell or block entity at section Y=" +
                  std::to_string(static_cast<int>(i) + kMinSection);
            return false;
        }
    }
    out.append_varint(static_cast<std::int32_t>(data.size()));
    out.append(data.data(), data.size());
    if (!append_block_entities(out, entities)) {
        why = "unsupported 26.4 block entity update tag";
        return false;
    }
    append_lights(out, sky, block_light);
    return true;
}

}  // namespace mc::net::modern778
