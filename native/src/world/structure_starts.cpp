#include "structure_starts.h"

#include "nbt.h"
#include "worldgen_sites.h"

#include <cstring>
#include <stdexcept>

namespace mc::structures {
namespace {
constexpr const char* keys[] = {
    "minecraft:village_plains", "minecraft:desert_pyramid", "minecraft:swamp_hut",
    "minecraft:jungle_pyramid", "minecraft:pillager_outpost", "minecraft:shipwreck_beached",
    "minecraft:igloo", "minecraft:mansion", "minecraft:trail_ruins", "minecraft:ruined_portal",
    "minecraft:monument", "minecraft:ocean_ruin_cold", "minecraft:buried_treasure",
    "minecraft:mineshaft", "minecraft:stronghold", "minecraft:trial_chambers", "minecraft:ancient_city",
    "minecraft:fortress", "minecraft:bastion_remnant", "minecraft:nether_fossil", "minecraft:end_city",
    // The remaining vanilla variants are discoverable in imported saves.
    "minecraft:village_desert", "minecraft:village_savanna", "minecraft:village_snowy", "minecraft:village_taiga",
    "minecraft:ocean_ruin_warm", "minecraft:shipwreck", "minecraft:ruined_portal_desert",
    "minecraft:ruined_portal_jungle", "minecraft:ruined_portal_mountain", "minecraft:ruined_portal_nether",
    "minecraft:ruined_portal_ocean", "minecraft:ruined_portal_swamp", "minecraft:mineshaft_mesa"
};
static_assert(static_cast<int>(worldgen::sites::Kind::Count) == 21);
static_assert(std::size(keys) == 34);

struct Release {
    void operator()(mc_nbt_tag* value) const noexcept { mc_nbt_free(value); }
};
using Tag = std::unique_ptr<mc_nbt_tag, Release>;

void append(mc_nbt_tag* parent, mc_nbt_tag* child) {
    if (!child || !mc_nbt_append(parent, child)) {
        mc_nbt_free(child);
        throw std::bad_alloc();
    }
}

Document serialize(mc_nbt_tag* tag) {
    const auto size = mc_nbt_serialized_size(tag);
    if (!size || size > chunkdata::kMaxBytes) return {};
    auto bytes = std::make_shared<chunkdata::Bytes>(size);
    if (mc_nbt_serialize(tag, bytes->data(), size) != size) return {};
    return bytes;
}
} // namespace

int kind(const char* name) noexcept {
    if (!name) return -1;
    for (std::size_t i = 0; i < std::size(keys); ++i) {
        if (std::strcmp(keys[i], name) == 0 || std::strcmp(keys[i] + 10, name) == 0) {
            return static_cast<int>(i);
        }
    }
    return -1;
}

Document generate(int cx, int cz, std::span<const Piece> pieces) {
    if (pieces.empty()) return {};
    Tag root(mc_nbt_new_compound(kRoot));
    // The procedural structures have their own placement code. Keep their
    // geometry separate from vanilla template pieces and their deserializers.
    append(root.get(), mc_nbt_new_compound("starts"));
    append(root.get(), mc_nbt_new_compound("References"));
    Tag starts(mc_nbt_new_compound(kStarts)), refs(mc_nbt_new_compound(kReferences));
    for (const auto& piece : pieces) {
        if (static_cast<unsigned>(piece.kind) >= std::size(keys)) {
            throw std::logic_error("Unregistered structure kind");
        }
        const char* key = keys[piece.kind];
        if (piece.start_x != cx || piece.start_z != cz) {
            const std::int64_t owner = static_cast<std::int64_t>(piece.start_z) * 4294967296LL +
                                       static_cast<std::uint32_t>(piece.start_x);
            if (!mc_nbt_find(refs.get(), key)) append(refs.get(), mc_nbt_new_long_array(key, &owner, 1));
            continue;
        }
        auto* start = mc_nbt_find(starts.get(), key);
        if (!start) {
            Tag created(mc_nbt_new_compound(key));
            append(created.get(), mc_nbt_new_string("id", key));
            append(created.get(), mc_nbt_new_int("ChunkX", cx));
            append(created.get(), mc_nbt_new_int("ChunkZ", cz));
            append(created.get(), mc_nbt_new_int("references", 0));
            append(created.get(), mc_nbt_new_list("Children", MC_NBT_COMPOUND));
            append(starts.get(), created.release());
            start = mc_nbt_find(starts.get(), key);
        }
        Tag child(mc_nbt_new_compound(nullptr));
        append(child.get(), mc_nbt_new_int_array("BB", piece.bounds.data(), piece.bounds.size()));
        append(mc_nbt_find(start, "Children"), child.release());
    }
    append(root.get(), starts.release());
    append(root.get(), refs.release());
    auto result = serialize(root.get());
    if (!result) throw std::runtime_error("Failed to encode structure geometry");
    return result;
}

Document update(const Document& current, const char* key, bool generated,
                bool add_reference, std::span<const std::uint8_t> values) {
    if (!current || !key || !*key || values.size() > chunkdata::kMaxBytes) return {};
    Tag root(mc_nbt_parse(current->data(), current->size()));
    if (!root || mc_nbt_serialized_size(root.get()) != current->size()) return {};
    auto* starts = mc_nbt_find(root.get(), generated ? kStarts : "starts");
    auto* start = mc_nbt_find(starts, key);
    if (mc_nbt_type(start) != MC_NBT_COMPOUND) return {};
    const char* id = mc_nbt_get_string(mc_nbt_find(start, "id"));
    if (!id || std::strcmp(id, "INVALID") == 0) return {};
    if (add_reference) {
        auto* refs = mc_nbt_find(start, "references");
        if (refs) {
            if (mc_nbt_get_int(refs, -1) != 0 || !mc_nbt_set_int(refs, 1)) return {};
        } else {
            append(start, mc_nbt_new_int("references", 1));
        }
    } else {
        auto* old = mc_nbt_find(start, kValues);
        if (old && mc_nbt_type(old) != MC_NBT_COMPOUND) return {};
        if (values.empty()) {
            if (old && !mc_nbt_remove(start, kValues)) return {};
        } else {
            Tag replacement(mc_nbt_parse(values.data(), values.size()));
            if (!replacement || mc_nbt_serialized_size(replacement.get()) != values.size() ||
                !mc_nbt_name(replacement.get()) || std::strcmp(mc_nbt_name(replacement.get()), kValues) != 0 ||
                !mc_nbt_set(start, replacement.get())) return {};
            replacement.release();
        }
    }
    return serialize(root.get());
}
}
