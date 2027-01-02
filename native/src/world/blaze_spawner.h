#pragma once

#include "../bridge/chunk_extras.h"
#include "spawner_types.h"
#include "../bridge/nbt.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include <algorithm>
#include <string>
#include <string_view>

// A genuine Minecraft mob_spawner row. An explicit empty template is inert.
// Unsupported entity templates and weighted pools remain opaque.
namespace mc::spawners {
using chunkdata::Bytes;
using chunkdata::Spawner;
using chunkdata::Spawners;
using Tag = std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)>;
struct Pos {
    int x, y, z;
    bool operator==(const Pos&) const = default;
};
inline constexpr int kType = 9; // 774 block_entity_type minecraft:mob_spawner
inline constexpr char kId[] = "minecraft:mob_spawner";
inline constexpr std::size_t kMaxRows = chunkdata::kMaxSpawnerRows;
inline constexpr char kList[] = "block_entities";

bool read(const mc_chunk_store*, Pos, Bytes&);
bool write(mc_chunk_store*, Pos, const Bytes& expected, const Bytes& proposal);
bool write(mc_chunk_store*, Pos, std::uint64_t instance, const Bytes& expected, const Bytes& proposal);

inline std::uint32_t state() noexcept {
    static const auto block = mc_reg_find_block("spawner");
    static const auto value = block < 0 ? 0u : mc_reg_block_default_state(static_cast<unsigned>(block));
    return value;
}
inline bool valid(Pos p) noexcept {
    return p.x >= -30000000 && p.x < 30000000 && p.z >= -30000000 && p.z < 30000000 &&
           p.y >= -64 && p.y < 320;
}
inline Pos position(mc_nbt_tag* tag) {
    const auto coord = [tag](const char* key) {
        auto* v = mc_nbt_find(tag, key);
        return mc_nbt_type(v) == MC_NBT_INT ? static_cast<int>(mc_nbt_get_int(v, 0)) : INT32_MIN;
    };
    return {coord("x"), coord("y"), coord("z")};
}
template<class List>
auto locate(List& rows, Pos p) {
    return std::find_if(rows.begin(), rows.end(), [&](const Spawner& row) {
        return row.x == p.x && row.y == p.y && row.z == p.z;
    });
}
inline bool id(mc_nbt_tag* tag) {
    const auto* text = mc_nbt_get_string(mc_nbt_find(tag, "id"));
    return text && (std::string_view(text) == kId || std::string_view(text) == "mob_spawner");
}
inline bool append(mc_nbt_tag* parent, mc_nbt_tag* tag) {
    if (tag && mc_nbt_append(parent, tag)) return true;
    mc_nbt_free(tag);
    return false;
}
inline int template_type(mc_nbt_tag* data) {
    if (!data) return kEmptyType;
    if (mc_nbt_type(data) != MC_NBT_COMPOUND) return kUnsupported;
    if (!mc_nbt_count(data)) return kEmptyType;
    auto* entity = mc_nbt_find(data, "entity");
    if (mc_nbt_count(data) != 1 || mc_nbt_type(entity) != MC_NBT_COMPOUND) return kUnsupported;
    if (!mc_nbt_count(entity)) return kEmptyType;
    const auto* key = mc_nbt_get_string(mc_nbt_find(entity, "id"));
    // Never execute Position, passengers, equipment, custom lighting rules or
    // any other non-default template unless explicitly supported.
    return mc_nbt_count(entity) == 1 && key ? plain_type(key) : kUnsupported;
}
inline bool decode(mc_nbt_tag* tag, Spawner& row) {
    const int type = template_type(mc_nbt_find(tag, "SpawnData"));
    if (type == kUnsupported) return false;
    if (auto* pool = mc_nbt_find(tag, "SpawnPotentials")) {
        if (mc_nbt_type(pool) != MC_NBT_LIST || mc_nbt_count(pool) > 1) return false;
        if (mc_nbt_count(pool)) {
            auto* entry = mc_nbt_at(pool, 0);
            auto* weight = mc_nbt_find(entry,"weight");
            if (type == kEmptyType || mc_nbt_count(entry) != 2 ||
                template_type(mc_nbt_find(entry,"data")) != type ||
                mc_nbt_type(weight) != MC_NBT_INT || mc_nbt_get_int(weight,0) <= 0) return false;
        }
    }
    const auto field = [&](const char* key, int& value, int lo, int hi) {
        auto* child = mc_nbt_find(tag,key);
        if (!child) return value >= lo && value <= hi;
        if (mc_nbt_type(child) != MC_NBT_SHORT && mc_nbt_type(child) != MC_NBT_INT) return false;
        const auto n = mc_nbt_get_int(child,-2);
        if (n < lo || n > hi) return false;
        value = static_cast<int>(n);
        return true;
    };
    int delay = 20;
    if (!field("Delay", delay, -1, 32767) ||
        !field("MinSpawnDelay", row.min_delay, 1, 32767) ||
        !field("MaxSpawnDelay", row.max_delay, row.min_delay, 32767) ||
        !field("SpawnCount", row.count, 1, 16) ||
        !field("MaxNearbyEntities", row.limit, 1, 32) ||
        !field("RequiredPlayerRange", row.activation, 1, 16) ||
        !field("SpawnRange", row.range, 1, 8)) return false;
    row.entity_type = type;
    row.delay = delay;
    return true;
}
inline bool put(Spawners& rows, Pos p, const Bytes& proposal) {
    if (!valid(p) || proposal.empty() || proposal.size() > chunkdata::kMaxBytes) return false;
    Tag tag(mc_nbt_parse(proposal.data(),proposal.size()),mc_nbt_free);
    const char* name = tag ? mc_nbt_name(tag.get()) : nullptr;
    if (!tag || (name && *name) || !id(tag.get()) || position(tag.get()) != p ||
        mc_nbt_serialized_size(tag.get()) != proposal.size()) return false;
    Spawner entry;
    entry.x=p.x; entry.y=p.y; entry.z=p.z;
    if (!decode(tag.get(),entry)) return false;
    entry.data = std::make_shared<const Bytes>(proposal);
    entry.changed = true;
    const auto found = locate(rows,p);
    if (found != rows.end()) {
        if (found->data) entry.instance = found->instance;
        *found = std::move(entry);
    } else rows.push_back(std::move(entry));
    return true;
}
inline bool spawn_data(mc_nbt_tag* root, int type) {
    Tag data(mc_nbt_new_compound("SpawnData"),mc_nbt_free);
    Tag entity(mc_nbt_new_compound("entity"),mc_nbt_free);
    if (!data || !entity) return false;
    if (type != kEmptyType) {
        const auto* def = mc_mob_type_by_id(type);
        if (!def || rule(type)==Rule::unsupported) return false;
        const std::string id = std::string("minecraft:") + def->name;
        if (!append(entity.get(),mc_nbt_new_string("id",id.c_str()))) return false;
    }
    return append(data.get(),entity.release()) && append(root,data.release());
}
inline bool initial(Pos p, Spawners& rows, int type) {
    if (rows.size() >= kMaxRows && locate(rows,p) == rows.end()) return false;
    Tag tag(mc_nbt_new_compound(nullptr),mc_nbt_free);
    if (!tag || !append(tag.get(),mc_nbt_new_string("id",kId)) ||
        !append(tag.get(),mc_nbt_new_int("x",p.x)) || !append(tag.get(),mc_nbt_new_int("y",p.y)) ||
        !append(tag.get(),mc_nbt_new_int("z",p.z)) || !spawn_data(tag.get(),type)) return false;
    const auto number = [&](const char* key, int n) {
        return append(tag.get(),mc_nbt_new_short(key,static_cast<std::int16_t>(n)));
    };
    Bytes bytes;
    if (!number("Delay",20) || !number("MinSpawnDelay",200) || !number("MaxSpawnDelay",800) ||
        !number("SpawnCount",4) || !number("MaxNearbyEntities",6) || !number("RequiredPlayerRange",16) ||
        !number("SpawnRange",4) || !mc_nbt::serialize_to(tag.get(),bytes)) return false;
    return put(rows, p, bytes);
}
inline bool initial(Pos p, chunkdata::Snapshot& out) {
    auto next = std::make_shared<Spawners>();
    if (out.spawners) *next = *out.spawners;
    if (!initial(p,*next,kBlazeType)) return false;
    out.spawners = std::move(next);
    out.replace_spawners = true;
    return true;
}

inline Tag materialize(const Spawner& row) {
    Tag out(row.data ? mc_nbt_parse(row.data->data(),row.data->size()) : nullptr,mc_nbt_free);
    if (!out || row.delay < -1) return out;
    auto* old = mc_nbt_find(out.get(),"Delay");
    if (old ? !mc_nbt_set_int(old,row.delay) :
            !append(out.get(),mc_nbt_new_short("Delay",static_cast<std::int16_t>(row.delay)))) out.reset();
    return out;
}
inline bool bytes(const Spawner& row, Bytes& out) {
    auto t = materialize(row);
    return t && mc_nbt::serialize_to(t.get(),out);
}
inline Bytes wire(const Spawner& row) {
    Tag root(mc_nbt_new_compound(nullptr),mc_nbt_free);
    Bytes out;
    if (row.delay < -1 || !root || !append(root.get(),mc_nbt_new_short("Delay",
        static_cast<std::int16_t>(row.delay))) || !spawn_data(root.get(),row.entity_type) ||
        !mc_nbt::serialize_unnamed_to(root.get(),out)) return {};
    return out;
}
inline bool capture(std::span<const std::uint8_t> field, chunkdata::Snapshot& out) {
    const std::string_view raw(reinterpret_cast<const char*>(field.data()),field.size());
    if (raw.find("mob_spawner") == std::string_view::npos) return true;
    if (field.size() > chunkdata::kMaxBytes || out.spawners) return false;
    Bytes payload{MC_NBT_COMPOUND,0,0};
    payload.insert(payload.end(),field.begin(),field.end());
    payload.push_back(0);
    Tag tag(mc_nbt_parse(payload.data(),payload.size()),mc_nbt_free);
    auto* list = mc_nbt_find(tag.get(),kList);
    if (mc_nbt_type(list) != MC_NBT_LIST) return false;
    auto rows = std::make_shared<Spawners>();
    for (std::size_t i=0;i<mc_nbt_count(list);++i) {
        auto* child = mc_nbt_at(list,i);
        if (!id(child)) continue;
        const Pos p = position(child);
        if (!valid(p) || rows->size() >= kMaxRows || locate(*rows,p) != rows->end()) return false;
        Spawner entry;
        entry.x=p.x; entry.y=p.y; entry.z=p.z;
        auto original = std::make_shared<Bytes>();
        if (!mc_nbt::serialize_to(child,*original)) return false;
        entry.data = std::move(original);
        (void)decode(child,entry);
        rows->push_back(std::move(entry));
    }
    if (!rows->empty()) out.spawners = std::move(rows);
    return true;
}

inline bool apply(mc_nbt_tag* chunk, const Spawners& rows) {
    auto* list = mc_nbt_find(chunk,kList);
    if (!list) {
        if (!append(chunk,mc_nbt_new_list(kList, MC_NBT_COMPOUND))) return false;
        list = mc_nbt_find(chunk,kList);
    }
    if (mc_nbt_type(list) != MC_NBT_LIST) return false;
    for (const auto& row : rows) {
        if (!row.changed) continue;
        const Pos p{row.x,row.y,row.z};
        std::size_t i = 0;
        for (;i<mc_nbt_count(list);++i) {
            auto* old = mc_nbt_at(list,i);
            if (position(old) != p) continue;
            if (id(old)) break;
            if (row.data) return false;
        }
        if (!row.data) {
            if (i < mc_nbt_count(list) && !mc_nbt::edit_list(list,i,nullptr)) return false;
            continue;
        }
        auto tag = materialize(row);
        if (!tag || !id(tag.get()) || position(tag.get()) != p) return false;
        if (i < mc_nbt_count(list)) {
            if (!mc_nbt::edit_list(list,i,tag.get())) return false;
            (void)tag.release();
        } else if (!append(list,tag.release())) return false;
    }
    return true;
}
} // namespace mc::spawners
