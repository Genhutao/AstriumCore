#pragma once

#include "../bridge/chunk_extras.h"
#include "../bridge/nbt.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"

#include <algorithm>
#include <array>
#include <cstring>
#include <string>
#include <string_view>
#include <unordered_set>

// Only ordinary, literal signs are writable. A sign's existing NBT is the
// source of truth, including custom keys and the unedited face. The two
// outputs below are deliberately separate. PublicBukkitValues and other
// private fields belong on disk, never in a player's sign acknowledgement.
namespace mc::signs {
using chunkdata::Sign;
using chunkdata::Signs;
using chunkdata::Bytes;
using Tag = std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)>;
struct Pos {
    int x, y, z;
    bool operator==(const Pos&) const = default;
};
using Lines = std::array<std::string, 4>; // Java modified UTF-8
inline constexpr char kId[] = "minecraft:sign";
inline constexpr int kType = 7; // 774 block_entity_type
inline constexpr char kList[] = "block_entities";
inline constexpr std::size_t kLimit = chunkdata::kMaxBytes;
inline constexpr std::array colors{"white", "orange", "magenta", "light_blue", "yellow", "lime", "pink",
    "gray", "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"};
inline constexpr std::size_t kMaxRows = 4096;

bool read(mc_chunk_store* store, Pos p, std::uint32_t state, Sign& result);
bool write(mc_chunk_store* store, std::uint32_t state, const Sign& expected, Sign proposal);

// Keep the store's block-change path independent of block name parsing.
inline bool ordinary(std::uint32_t state) noexcept {
    if (!state) return false;
    static const auto supported = [] {
        std::array<bool, 65536> entries{};
        const auto count = std::min<std::size_t>(entries.size(), mc_reg_state_table_len());
        const auto* index = mc_reg_state_table();
        if (!index) return entries;
        std::uint32_t last = UINT32_MAX;
        bool flag = false;
        for (std::size_t s = 0; s < count; ++s) {
            if (last != index[s]) {
                last = index[s];
                const auto* name = mc_reg_block_name(last);
                const std::string_view block(name ? name : "");
                flag = block.ends_with("_sign") && !block.ends_with("_hanging_sign");
            }
            entries[s] = flag;
        }
        return entries;
    }();
    return state < supported.size() && supported[state];
}

inline Pos position(mc_nbt_tag* tag) {
    const auto coord = [tag](const char* key) {
        auto* value = mc_nbt_find(tag, key);
        return mc_nbt_type(value) == MC_NBT_INT ? static_cast<int>(mc_nbt_get_int(value, 0)) : INT32_MIN;
    };
    return {coord("x"), coord("y"), coord("z")};
}
inline bool valid(Pos p) noexcept {
    return p.x >= -30000000 && p.x < 30000000 && p.z >= -30000000 && p.z < 30000000 &&
           p.y >= -64 && p.y < 320;
}
inline bool id(mc_nbt_tag* tag) {
    const auto* name = mc_nbt_get_string(mc_nbt_find(tag, "id"));
    return name && (!std::strcmp(name, kId) || !std::strcmp(name, "sign"));
}
template<class Rows>
auto locate(Rows& rows, Pos p) {
    return std::find_if(rows.begin(), rows.end(), [p](const auto& item) {
        return item.x == p.x && item.y == p.y && item.z == p.z;
    });
}
inline bool attach(mc_nbt_tag* parent, mc_nbt_tag* child, bool replace = false) {
    if (child && (replace ? mc_nbt_set(parent, child) : mc_nbt_append(parent, child))) return true;
    mc_nbt_free(child);
    return false;
}
inline bool unique_keys(mc_nbt_tag* tag) {
    if (mc_nbt_type(tag) != MC_NBT_COMPOUND || mc_nbt_count(tag) > 256) return false;
    std::unordered_set<std::string_view> keys;
    for (std::size_t i = 0; i < mc_nbt_count(tag); ++i) {
        const auto* key = mc_nbt_name(mc_nbt_at(tag, i));
        if (!key || !keys.emplace(key).second) return false;
    }
    return true;
}
inline bool flag(mc_nbt_tag* tag, const char* key, int& value) {
    const auto* child = mc_nbt_find(tag, key);
    if (!child) { value = 0; return true; }
    if (mc_nbt_type(child) != MC_NBT_BYTE) return false;
    value = static_cast<int>(mc_nbt_get_int(child, -1));
    return value == 0 || value == 1;
}
inline bool set_lines(mc_nbt_tag* face, const Lines& lines) {
    Tag messages(mc_nbt_new_list("messages", MC_NBT_STRING), mc_nbt_free);
    if (!messages) return false;
    for (const auto& line : lines) {
        if (line.size() > 1152 || line.find('\0') != std::string::npos ||
            !attach(messages.get(), mc_nbt_new_string(nullptr, line.c_str()))) return false;
    }
    return attach(face, messages.release(), true);
}
inline bool face(mc_nbt_tag* tag, const char* name, mc_nbt_tag* source) {
    Tag result(mc_nbt_new_compound(name), mc_nbt_free);
    int glowing = 0;
    const char* color = "black";
    if (source) {
        if (!unique_keys(source) || mc_nbt_find(source, "filtered_messages") ||
            !flag(source, "has_glowing_text", glowing)) return false;
        if (const auto* value = mc_nbt_find(source, "color")) {
            color = mc_nbt_get_string(value);
            if (!color || std::find(colors.begin(), colors.end(), std::string_view(color)) == colors.end())
                return false;
        }
    }
    if (!result || !attach(result.get(), mc_nbt_new_byte("has_glowing_text", static_cast<std::int8_t>(glowing))) ||
        !attach(result.get(), mc_nbt_new_string("color", color))) return false;
    if (source) {
        auto* messages = mc_nbt_find(source, "messages");
        if (mc_nbt_type(messages) != MC_NBT_LIST || mc_nbt_count(messages) != 4) return false;
        for (std::size_t i = 0; i < 4; ++i)
            if (mc_nbt_type(mc_nbt_at(messages, i)) != MC_NBT_STRING) return false;
        if (!attach(result.get(), mc_nbt::clone(messages))) return false;
    } else if (!set_lines(result.get(), {})) return false;
    return attach(tag, result.release());
}
inline bool project(mc_nbt_tag* row, Sign& sign) {
    Tag view(mc_nbt_new_compound(nullptr), mc_nbt_free);
    int wax = 0;
    auto* front = mc_nbt_find(row, "front_text");
    auto* back = mc_nbt_find(row, "back_text");
    if (!view || !unique_keys(row) || !front || !back || !flag(row, "is_waxed", wax) ||
        !face(view.get(), "front_text", front) ||
        !attach(view.get(), mc_nbt_new_byte("is_waxed", static_cast<std::int8_t>(wax))) ||
        !face(view.get(), "back_text", back)) return false;
    auto wire = std::make_shared<Bytes>();
    if (!mc_nbt::serialize_unnamed_to(view.get(), *wire) || wire->size() > 65535) return false;
    sign.display = std::move(wire);
    sign.editable = wax == 0;
    return true;
}
inline bool encode(mc_nbt_tag* row, Sign& result, bool changed) {
    const auto p = position(row);
    if (!valid(p) || !id(row)) return false;
    auto bytes = std::make_shared<Bytes>();
    if (!mc_nbt::serialize_to(row, *bytes) || bytes->size() > kLimit) return false;
    Sign next{p.x, p.y, p.z, std::move(bytes), {}, false, changed};
    // An unsupported source is read-only. Leave its existing chunk NBT
    // untouched, including filtered or styled text that cannot be edited.
    if (!project(row, next) && changed) return false;
    result = std::move(next);
    return true;
}
inline bool initial(Pos p, Sign& out) {
    Tag row(mc_nbt_new_compound(nullptr), mc_nbt_free);
    return row && attach(row.get(), mc_nbt_new_string("id", kId)) &&
        attach(row.get(), mc_nbt_new_int("x", p.x)) && attach(row.get(), mc_nbt_new_int("y", p.y)) &&
        attach(row.get(), mc_nbt_new_int("z", p.z)) && face(row.get(), "front_text", nullptr) &&
        attach(row.get(), mc_nbt_new_byte("is_waxed", 0)) && face(row.get(), "back_text", nullptr) &&
        encode(row.get(), out, true);
}
inline bool edit(const Sign& before, bool front, const Lines& lines, Sign& after) {
    if (!before.data || !before.editable) return false;
    Tag row(mc_nbt_parse(before.data->data(), before.data->size()), mc_nbt_free);
    return row && position(row.get()) == Pos{before.x, before.y, before.z} &&
        set_lines(mc_nbt_find(row.get(), front ? "front_text" : "back_text"), lines) &&
        encode(row.get(), after, true);
}

inline bool capture(std::span<const std::uint8_t> field, chunkdata::Snapshot& out) {
    const std::string_view text(reinterpret_cast<const char*>(field.data()), field.size());
    if (text.find("sign") == std::string_view::npos) return true;
    if (field.size() > kLimit || out.signs) return false;
    Bytes bytes{MC_NBT_COMPOUND, 0, 0};
    bytes.insert(bytes.end(), field.begin(), field.end());
    bytes.push_back(0);
    Tag root(mc_nbt_parse(bytes.data(), bytes.size()), mc_nbt_free);
    auto* list = mc_nbt_find(root.get(), kList);
    if (mc_nbt_type(list) != MC_NBT_LIST) return false;
    auto rows = std::make_shared<Signs>();
    for (std::size_t i = 0; i < mc_nbt_count(list); ++i) {
        auto* tag = mc_nbt_at(list, i);
        if (!id(tag)) continue;
        if (rows->size() >= kMaxRows || locate(*rows, position(tag)) != rows->end()) return false;
        if (!encode(tag, rows->emplace_back(), false)) return false;
    }
    if (!rows->empty()) out.signs = std::move(rows);
    return true;
}

// Keep unrelated block entities and all untouched fields. A block replacement
// may have removed the previous row before this overlay is applied.
inline bool apply(mc_nbt_tag* chunk, const Signs& rows) {
    auto* list = mc_nbt_find(chunk, kList);
    if (!list) {
        if (!attach(chunk, mc_nbt_new_list(kList, MC_NBT_COMPOUND))) return false;
        list = mc_nbt_find(chunk, kList);
    }
    if (mc_nbt_type(list) != MC_NBT_LIST) return false;
    for (const auto& row : rows) {
        if (!row.changed) continue;
        const Pos p{row.x, row.y, row.z};
        std::size_t i = 0;
        for (; i < mc_nbt_count(list); ++i) {
            auto* old = mc_nbt_at(list, i);
            if (position(old) != p) continue;
            if (!id(old)) {
                if (row.data) return false;
                continue;
            }
            break;
        }
        if (!row.data) {
            if (i < mc_nbt_count(list) && !mc_nbt::edit_list(list, i, nullptr)) return false;
            continue;
        }
        Tag tag(mc_nbt_parse(row.data->data(), row.data->size()), mc_nbt_free);
        if (!tag || !id(tag.get()) || position(tag.get()) != p) return false;
        if (i < mc_nbt_count(list)) {
            if (!mc_nbt::edit_list(list, i, tag.get())) return false;
            (void)tag.release();
        } else if (!attach(list, tag.release())) return false;
    }
    return true;
}
} // namespace mc::signs
