#pragma once

#include "end_layout.h"
#include "../bridge/chunk_extras.h"
#include "../bridge/nbt.h"

#include <algorithm>
#include <cstring>
#include <optional>
#include <string_view>

// The live gateway, Anvil row and client block entity originate in the same
// immutable snapshot. No save worker or login thread reads the fight controller.
namespace mc::gateways {
using end_layout::Pos;
using chunkdata::Bytes;
using chunkdata::Gateway;
using chunkdata::Gateways;
using Tag = std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)>;
inline constexpr auto kId = "minecraft:end_gateway";
inline constexpr auto kList = "block_entities";
inline constexpr int kType = 22; // 774 block_entity_type
inline constexpr std::size_t kLimit = chunkdata::kMaxBytes;

std::uint32_t state() noexcept;
bool read(const mc_chunk_store* store, Pos at, Bytes& result);

struct Link {
    Pos from;
    Pos to;
    int index;
    bool outbound;
};
constexpr Link link(int index, bool outbound) noexcept {
    const Pos inner = end_layout::gateway(index);
    return outbound ? Link{inner, end_layout::outer_landing(index), index, true} :
        Link{end_layout::outer_gateway(index),
            {inner.x + (inner.x > 0 ? -3 : 3), inner.y - 1, inner.z}, index, false};
}
constexpr std::optional<Link> generated(Pos p) noexcept {
    for (int i = 0; i < 20; ++i) {
        if (p == end_layout::gateway(i)) return link(i, true);
        if (p == end_layout::outer_gateway(i)) return link(i, false);
    }
    return {};
}
inline bool valid(Pos p) noexcept {
    return p.y >= -64 && p.y < 320 && p.x >= -30000000 && p.x < 30000000 &&
        p.z >= -30000000 && p.z < 30000000;
}
inline bool id(mc_nbt_tag* row) {
    const auto name = mc_nbt_get_string(mc_nbt_find(row, "id"));
    return name && (std::strcmp(name, kId) == 0 || std::strcmp(name, "end_gateway") == 0);
}
inline Pos position(mc_nbt_tag* row) {
    auto value = [&](const char* key) {
        auto* tag = mc_nbt_find(row, key);
        return mc_nbt_type(tag) == MC_NBT_INT ? static_cast<int>(mc_nbt_get_int(tag, 0)) : INT32_MIN;
    };
    return {value("x"), value("y"), value("z")};
}
inline bool append(mc_nbt_tag* parent, mc_nbt_tag* item) {
    if (item && mc_nbt_append(parent, item)) return true;
    mc_nbt_free(item);
    return false;
}
inline bool initial(int dimension, Pos p, Bytes& bytes) {
    const auto route = dimension == 2 ? generated(p) : std::nullopt;
    Tag row(mc_nbt_new_compound(nullptr), mc_nbt_free);
    if (!row || !append(row.get(), mc_nbt_new_string("id", kId)) ||
        !append(row.get(), mc_nbt_new_int("x", p.x)) ||
        !append(row.get(), mc_nbt_new_int("y", p.y)) ||
        !append(row.get(), mc_nbt_new_int("z", p.z)) ||
        !append(row.get(), mc_nbt_new_long("Age", route ? 200 : 0))) return false;
    if (route) {
        const std::int32_t target[]{route->to.x, route->to.y, route->to.z};
        if (!append(row.get(), mc_nbt_new_int_array("exit_portal", target, 3)) ||
            !append(row.get(), mc_nbt_new_byte("ExactTeleport", 1))) return false;
    }
    return mc_nbt::serialize_to(row.get(), bytes);
}
struct Target {
    std::optional<Pos> exit;
    bool exact = false;
};
inline bool decode(const Bytes& bytes, Pos pos, Target& out) {
    if (bytes.size() < 4 || bytes.size() > kLimit || bytes[1] || bytes[2]) return false;
    Tag row(mc_nbt_parse(bytes.data(), bytes.size()), mc_nbt_free);
    if (!row || !id(row.get()) || position(row.get()) != pos ||
        mc_nbt_serialized_size(row.get()) != bytes.size()) return false;
    auto* age = mc_nbt_find(row.get(), "Age");
    if (age && mc_nbt_type(age) != MC_NBT_LONG) return false;
    auto* exact = mc_nbt_find(row.get(), "ExactTeleport");
    if (exact && mc_nbt_type(exact) != MC_NBT_BYTE) return false;
    out = {};
    out.exact = mc_nbt_get_int(exact, 0) != 0;
    if (auto* exit = mc_nbt_find(row.get(), "exit_portal")) {
        if (mc_nbt_type(exit) != MC_NBT_INT_ARRAY || mc_nbt_array_len(exit) != 3) return false;
        auto coord = [&](int i) { return static_cast<int>(mc_nbt_array_at(exit, i, 0)); };
        out.exit = Pos{coord(0), coord(1), coord(2)};
        if (!valid(*out.exit)) return false;
    }
    return true;
}
inline Bytes wire(const Bytes& disk) {
    Tag row(mc_nbt_parse(disk.data(),disk.size()),mc_nbt_free);
    if (!row) return {};
    // Same projection as region-backed chunk packets. Never send a plugin's
    // PersistentDataContainer to observing clients, including after an edit.
    while (mc_nbt_remove(row.get(),"PublicBukkitValues")) {}
    Bytes bytes;
    if (!mc_nbt::serialize_unnamed_to(row.get(),bytes)) return {};
    return bytes;
}
template<class List>
auto locate(List& list, Pos p) {
    return std::find_if(list.begin(), list.end(), [&](const auto& row) {
        return row.x == p.x && row.y == p.y && row.z == p.z;
    });
}

// Skip almost all lists without constructing a second NBT tree. Only retain
// full gateway rows, including opaque plugin values. An invalid source stays
// untouched and unavailable for updates rather than silently being replaced.
inline bool capture(std::span<const std::uint8_t> field, chunkdata::Snapshot& out) {
    std::string_view text(reinterpret_cast<const char*>(field.data()), field.size());
    if (text.find("end_gateway") == std::string_view::npos) return true;
    if (field.size() > kLimit || out.gateways) return false;
    Bytes bytes{MC_NBT_COMPOUND, 0, 0};
    bytes.insert(bytes.end(), field.begin(), field.end());
    bytes.push_back(0);
    Tag root(mc_nbt_parse(bytes.data(), bytes.size()), mc_nbt_free);
    auto* list = mc_nbt_find(root.get(), kList);
    if (mc_nbt_type(list) != MC_NBT_LIST) return false;
    auto rows = std::make_shared<Gateways>();
    for (std::size_t i = 0; i < mc_nbt_count(list); ++i) {
        auto* tag = mc_nbt_at(list, i);
        if (!id(tag)) continue;
        const auto p = position(tag);
        if (!valid(p) || locate(*rows, p) != rows->end()) return false;
        Gateway row{p.x, p.y, p.z, {}};
        if (!mc_nbt::serialize_to(tag, row.nbt)) return false;
        rows->push_back(std::move(row));
    }
    if (!rows->empty()) out.gateways = std::move(rows);
    return true;
}
inline bool apply(mc_nbt_tag* chunk, const Gateways& rows) {
    auto* list = mc_nbt_find(chunk, kList);
    if (!list) {
        if (!append(chunk, mc_nbt_new_list(kList, MC_NBT_COMPOUND))) return false;
        list = mc_nbt_find(chunk, kList);
    }
    if (mc_nbt_type(list) != MC_NBT_LIST) return false;
    for (const auto& row : rows) {
        if (!row.changed) continue;
        const Pos pos{row.x, row.y, row.z};
        std::size_t i = 0;
        for (; i < mc_nbt_count(list); ++i) {
            auto* old = mc_nbt_at(list, i);
            if (position(old) != pos) continue;
            if (!id(old)) {
                if (row.nbt.empty()) continue;
                return false; // Never overwrite another type's data.
            }
            break;
        }
        if (row.nbt.empty()) {
            if (i < mc_nbt_count(list) && !mc_nbt::edit_list(list, i, nullptr)) return false;
            continue;
        }
        Tag tag(mc_nbt_parse(row.nbt.data(), row.nbt.size()), mc_nbt_free);
        if (!tag || !id(tag.get()) || position(tag.get()) != pos) return false;
        if (i < mc_nbt_count(list)) {
            if (!mc_nbt::edit_list(list, i, tag.get())) return false;
            (void)tag.release();
        } else if (!append(list, tag.release())) return false;
    }
    return true;
}
} // namespace mc::gateways
