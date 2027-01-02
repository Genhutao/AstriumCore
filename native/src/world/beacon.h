#pragma once

#include "../bridge/chunk_extras.h"
#include "../bridge/nbt.h"
#include "mcchajian/registry/api.h"
#include <algorithm>
#include <atomic>
#include <cmath>
#include <string_view>

// Only public powers and the current pyramid height go to the client. The
// complete source row (including lock, name and plugin data) stays server side.
namespace mc::beacons {
using chunkdata::Beacon;
using chunkdata::Beacons;
using chunkdata::Bytes;
using Tag = std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)>;
inline constexpr int kType = 15; // protocol 774, minecraft:beacon
inline constexpr char kId[] = "minecraft:beacon";
inline constexpr char kList[] = "block_entities";
inline constexpr std::size_t kLimit = chunkdata::kMaxBytes;
inline constexpr std::size_t kMaxRows = 4096;
struct Pos {
    int x, y, z;
    bool operator==(const Pos&) const = default;
};
inline Pos at(const Beacon& row) noexcept { return {row.x,row.y,row.z}; }
inline bool valid(Pos p) noexcept {
    return p.y >= -64 && p.y < 320 && p.x >= -30000000 && p.x < 30000000 &&
           p.z >= -30000000 && p.z < 30000000;
}
inline std::uint32_t state() noexcept {
    static const auto value = []() {
        const int id = mc_reg_find_block("beacon");
        return id >= 0 ? mc_reg_block_default_state(static_cast<unsigned>(id)) : UINT32_MAX;
    }();
    return value;
}
template<class Rows>
auto locate(Rows& rows, Pos p) {
    return std::find_if(rows.begin(),rows.end(),[&](const Beacon& row) { return at(row)==p; });
}
inline bool id(mc_nbt_tag* tag) {
    const char* name = mc_nbt_get_string(mc_nbt_find(tag,"id"));
    return name && (std::string_view(name)==kId || std::string_view(name)=="beacon");
}
inline Pos position(mc_nbt_tag* tag) {
    const auto coord = [&](const char* name) {
        auto* v = mc_nbt_find(tag,name);
        return mc_nbt_type(v)==MC_NBT_INT ? static_cast<int>(mc_nbt_get_int(v,0)) : INT32_MIN;
    };
    return {coord("x"),coord("y"),coord("z")};
}
inline bool append(mc_nbt_tag* parent, mc_nbt_tag* owned) {
    if (owned && mc_nbt_append(parent,owned)) return true;
    mc_nbt_free(owned);
    return false;
}
// Menu property IDs are the six selectable 774 registry IDs plus one.
// Other plugin effects are kept on the tile without lighting an unrelated
// button in a vanilla menu.
inline int property(std::string_view key) {
    if (key.starts_with("minecraft:")) key.remove_prefix(10);
    if (key=="speed") return 1;
    if (key=="haste") return 3;
    if (key=="resistance") return 11;
    if (key=="jump_boost") return 8;
    if (key=="strength") return 5;
    if (key=="regeneration") return 10;
    return 0;
}
inline bool encode(mc_nbt_tag* tag, Beacon& row, bool changed) {
    const auto pos = position(tag);
    if (!id(tag) || !valid(pos)) return false;
    auto* height = mc_nbt_find(tag,"Levels");
    if (height && mc_nbt_type(height)!=MC_NBT_INT) return false;
    const auto n = mc_nbt_get_int(height,0);
    if (n < 0 || n > 4) return false;
    auto* radius = mc_nbt_find(tag,"Paper.Range");
    if (radius && (mc_nbt_type(radius)!=MC_NBT_DOUBLE ||
                   !std::isfinite(mc_nbt_get_double(radius,-1.0)))) return false;
    Tag display(mc_nbt_new_compound(nullptr),mc_nbt_free);
    if (!display || !append(display.get(),mc_nbt_new_int("Levels",static_cast<int>(n)))) return false;
    row.primary=row.secondary=0;
    for (const auto* field : {"primary_effect","secondary_effect"}) {
        if (auto* value = mc_nbt_find(tag,field)) {
            const auto* text = mc_nbt_get_string(value);
            if (!text || std::string_view(text).size()>256 ||
                !append(display.get(),mc_nbt_new_string(field,text))) return false;
            (field[0]=='p' ? row.primary : row.secondary)=property(text);
        }
    }
    // Presented only to the in-process menu API. Do not put the full plugin
    // document in each open/click snapshot or expose access rules on PLAY.
    if (mc_nbt_find(tag,"CustomName") || mc_nbt_find(tag,"lock") || mc_nbt_find(tag,"Lock")) {
        Tag access(mc_nbt_new_compound(nullptr),mc_nbt_free);
        if (!access) return false;
        for (const auto* field : {"CustomName","lock","Lock"})
            if (auto* value=mc_nbt_find(tag,field))
                if (!append(access.get(),mc_nbt::clone(value))) return false;
        auto bytes=std::make_shared<Bytes>();
        if (!mc_nbt::serialize_to(access.get(),*bytes)) return false;
        row.presentation=std::move(bytes);
    }
    auto data = std::make_shared<Bytes>();
    auto wire = std::make_shared<Bytes>();
    if (!mc_nbt::serialize_to(tag,*data) || data->size()>kLimit ||
        !mc_nbt::serialize_unnamed_to(display.get(),*wire)) return false;
    static std::atomic<std::uint64_t> next{1};
    if (!row.instance) row.instance = next.fetch_add(1,std::memory_order_relaxed);
    row.x=pos.x; row.y=pos.y; row.z=pos.z; row.levels=static_cast<int>(n);
    row.data=std::move(data); row.display=std::move(wire); row.changed=changed;
    return true;
}
inline bool initial(Pos p, Beacon& row) {
    Tag tag(mc_nbt_new_compound(nullptr),mc_nbt_free);
    return tag && append(tag.get(),mc_nbt_new_string("id",kId)) &&
           append(tag.get(),mc_nbt_new_int("x",p.x)) && append(tag.get(),mc_nbt_new_int("y",p.y)) &&
           append(tag.get(),mc_nbt_new_int("z",p.z)) && append(tag.get(),mc_nbt_new_int("Levels",0)) &&
           encode(tag.get(),row,true);
}
inline bool capture(std::span<const std::uint8_t> field, chunkdata::Snapshot& extra) {
    const std::string_view raw(reinterpret_cast<const char*>(field.data()),field.size());
    if (raw.find("beacon")==std::string_view::npos) return true;
    if (extra.beacons || field.size()>kLimit) return false;
    Bytes bytes{MC_NBT_COMPOUND,0,0};
    bytes.insert(bytes.end(),field.begin(),field.end());
    bytes.push_back(0);
    Tag root(mc_nbt_parse(bytes.data(),bytes.size()),mc_nbt_free);
    auto* list = mc_nbt_find(root.get(),kList);
    if (mc_nbt_type(list)!=MC_NBT_LIST) return false;
    auto rows = std::make_shared<Beacons>();
    for (std::size_t i=0; i<mc_nbt_count(list); ++i) {
        auto* entry = mc_nbt_at(list,i);
        if (!id(entry)) continue;
        if (rows->size() >= kMaxRows || locate(*rows,position(entry))!=rows->end() ||
            !encode(entry,rows->emplace_back(),false)) return false;
    }
    if (!rows->empty()) extra.beacons=std::move(rows);
    return true;
}

// Remove obsolete beacon rows before another tile class can claim a cell.
// Add new ones only after the other overlays have removed their old rows.
inline bool apply(mc_nbt_tag* chunk, const Beacons& rows, bool remove) {
    auto* list = mc_nbt_find(chunk,kList);
    if (!list) {
        if (remove) return true;
        if (!append(chunk,mc_nbt_new_list(kList,MC_NBT_COMPOUND))) return false;
        list = mc_nbt_find(chunk,kList);
    }
    if (mc_nbt_type(list)!=MC_NBT_LIST) return false;
    for (const auto& row : rows) {
        if (!row.changed || remove != !row.data) continue;
        std::size_t i = 0;
        for (; i<mc_nbt_count(list); ++i) {
            auto* old = mc_nbt_at(list,i);
            if (position(old)!=at(row)) continue;
            if (id(old)) break;
            if (!remove) return false;
        }
        if (remove) {
            if (i<mc_nbt_count(list) && !mc_nbt::edit_list(list,i,nullptr)) return false;
            continue;
        }
        Tag entry(mc_nbt_parse(row.data->data(),row.data->size()),mc_nbt_free);
        if (!entry || !id(entry.get()) || position(entry.get())!=at(row)) return false;
        if (i==mc_nbt_count(list)) {
            if (!append(list,entry.release())) return false;
        } else {
            if (!mc_nbt::edit_list(list,i,entry.get())) return false;
            (void)entry.release();
        }
    }
    return true;
}

bool read(const mc_chunk_store*, Pos, Beacon&);
bool write(mc_chunk_store*, Pos, std::uint64_t instance, const Bytes& expected, const Bytes& proposal);
int measure(const mc_chunk_store*, Pos);
bool refresh(mc_chunk_store*, const Beacon& expected, int levels);
} // namespace mc::beacons
