#pragma once

#include <algorithm>
#include <bit>
#include <bitset>
#include <cstring>
#include <string_view>

#include "protocol_compat.h"

// 1.20.3/4 sends a presence boolean, item ID, signed byte count and an
// unnamed, nullable NBT compound. Keep the conversion at the wire boundary.
// No NBT bytes received from a client are copied into backend storage.
namespace mc::net::protocol_compat::nbt765 {
inline constexpr auto ok = CodecError::none;

// Names originate in the pinned vanilla registries and contain ASCII only.
inline void name(WriteBuffer& out, std::string_view value) {
    out.append_u16(static_cast<std::uint16_t>(value.size()));
    out.append(value.data(), value.size());
}

inline void field(WriteBuffer& out, std::uint8_t type, std::string_view key) {
    out.append_u8(type);
    name(out, key);
}

inline void integer(WriteBuffer& out, std::string_view key, int value) {
    field(out, 3, key);
    out.append_i32(value);
}

inline void string(WriteBuffer& out, std::string_view key, std::string_view value) {
    field(out, 8, key);
    name(out, value);
}

inline void list(WriteBuffer& out, std::string_view key, int count) {
    field(out, 9, key);
    out.append_u8(count ? 10 : 0);
    out.append_i32(count);
}

// A click prediction never grants an item. Validate only the bounded vanilla
// fields displayed by the server, without accepting a generic NBT tree.
inline bool prediction_name(Reader& in, std::string_view& value) {
    std::uint16_t length{};
    const std::uint8_t* data{};
    if (in.read_u16(length) != ok || !length || length > 64 || in.read_bytes(length, data) != ok)
        return false;
    value = std::string_view(reinterpret_cast<const char*>(data), length);
    return true;
}

inline bool predicted_enchantments(const Tables& tables, Reader& in) {
    std::uint8_t kind{};
    std::int32_t count{};
    if (in.read_u8(kind) != ok || kind != 10 ||
        in.read_i32(count) != ok || count <= 0 || count > 43) return false;
    std::bitset<43> seen;
    for (int i = 0; i < count; ++i) {
        bool has_id = false, has_level = false;
        for (int j = 0; j < 2; ++j) {
            std::string_view key;
            if (in.read_u8(kind) != ok || !prediction_name(in, key)) return false;
            if (kind == 2 && key == "lvl" && !has_level) {
                std::uint16_t level{};
                if (in.read_u16(level) != ok || !level || level > 255) return false;
                has_level = true;
            } else if (kind == 8 && key == "id" && !has_id) {
                std::string_view name;
                if (!prediction_name(in, name)) return false;
                unsigned id = 0;
                while (id < seen.size() && tables.legacy_key(Registry::enchantment, id) != name) ++id;
                if (id == seen.size() || seen[id]) return false;
                seen.set(id);
                has_id = true;
            } else return false;
        }
        if (in.read_u8(kind) != ok || kind) return false;
    }
    return true;
}

// 1.16.2–1.20.4 store the 42 base potions under their resource keys,
// including an explicit empty potion. Newer wind/weaving/oozing/infested
// potions have no such key on these clients.
inline constexpr std::array<std::string_view, 42> potion_names{
    "minecraft:water", "minecraft:mundane", "minecraft:thick", "minecraft:awkward",
    "minecraft:night_vision", "minecraft:long_night_vision", "minecraft:invisibility", "minecraft:long_invisibility",
    "minecraft:leaping", "minecraft:long_leaping", "minecraft:strong_leaping", "minecraft:fire_resistance",
    "minecraft:long_fire_resistance", "minecraft:swiftness", "minecraft:long_swiftness", "minecraft:strong_swiftness",
    "minecraft:slowness", "minecraft:long_slowness", "minecraft:strong_slowness", "minecraft:turtle_master",
    "minecraft:long_turtle_master", "minecraft:strong_turtle_master", "minecraft:water_breathing",
    "minecraft:long_water_breathing", "minecraft:healing", "minecraft:strong_healing", "minecraft:harming",
    "minecraft:strong_harming", "minecraft:poison", "minecraft:long_poison", "minecraft:strong_poison",
    "minecraft:regeneration", "minecraft:long_regeneration", "minecraft:strong_regeneration", "minecraft:strength",
    "minecraft:long_strength", "minecraft:strong_strength", "minecraft:weakness", "minecraft:long_weakness",
    "minecraft:luck", "minecraft:slow_falling", "minecraft:long_slow_falling"};

inline constexpr bool shulker(int id) noexcept { return id >= 581 && id <= 597; }
inline constexpr bool potion(int id) noexcept { return id == 1121 || id == 1291 || id == 1293 || id == 1294; }
inline constexpr int box_slots = 27;

inline bool predicted_charges(Reader& in, int& count) {
    std::uint8_t type{};
    if (in.read_u8(type) != ok || in.read_i32(count) != ok ||
        (count != 0 && count != 1 && count != 3) || type != (count ? 10 : 0)) return false;
    for (int i = 0; i < count; ++i) {
        bool id = false, amount = false;
        for (int j = 0; j < 2; ++j) {
            std::string_view key;
            if (in.read_u8(type) != ok || !prediction_name(in, key)) return false;
            if (!id && type == 8 && key == "id") {
                std::string_view arrow;
                if (!prediction_name(in, arrow) || (arrow != "minecraft:arrow" && arrow != "minecraft:spectral_arrow"))
                    return false;
                id = true;
            } else if (!amount && type == 1 && key == "Count") {
                if (in.read_u8(type) != ok || type != 1) return false;
                amount = true;
            } else return false;
        }
        if (in.read_u8(type) != ok || type) return false;
    }
    return true;
}

inline bool prediction_tag(const Tables& tables, Reader& in, int item, int backend, bool& patched) {
    bool enchanted = false, damaged = false, has_potion = false, repair = false, unbreakable = false;
    int charges = -1, charged = -1;
    for (;;) {
        std::uint8_t kind{};
        std::string_view key;
        if (in.read_u8(kind) != ok) return false;
        if (!kind) return (enchanted || damaged || has_potion || repair || unbreakable || charges >= 0) &&
            (charges < 0 ? charged < 0 : charged == (charges > 0 ? 1 : 0));
        if (!prediction_name(in, key)) return false;
        if (kind == 3 && key == "Damage" && !damaged && tables.damageable(item)) {
            std::int32_t amount{};
            if (in.read_i32(amount) != ok || amount < 0) return false;
            damaged = true;
            patched |= amount != 0;
        } else if (kind == 9 && !enchanted &&
                   ((key == "StoredEnchantments" && backend == 1244) ||
                    (key == "Enchantments" && tables.damageable(item)))) {
            if (!predicted_enchantments(tables, in)) return false;
            enchanted = patched = true;
        } else if (kind == 8 && key == "Potion" && !has_potion && potion(backend)) {
            std::string_view value;
            if (!prediction_name(in, value) || (value != "minecraft:empty" &&
                std::find(potion_names.begin(), potion_names.end(), value) == potion_names.end())) return false;
            has_potion = patched = true;
        } else if (kind == 9 && key == "ChargedProjectiles" && backend == 1339 && charges < 0) {
            if (!predicted_charges(in, charges)) return false;
            patched = true;
        } else if (kind == 1 && key == "Charged" && backend == 1339 && charged < 0) {
            if (in.read_u8(kind) != ok || kind > 1) return false;
            charged = kind;
        } else if (kind == 3 && key == "RepairCost" && !repair && tables.damageable(item)) {
            std::int32_t amount{};
            if (in.read_i32(amount) != ok || amount < 0) return false;
            repair = patched = true;
        } else if (kind == 1 && key == "Unbreakable" && !unbreakable && tables.damageable(item)) {
            if (in.read_u8(kind) != ok || kind != 1) return false;
            unbreakable = patched = true;
        } else return false;
    }
}

// The item compound order is independent of slot order. Accept only the
// flat vanilla schema and never recurse into another container or opaque tag.
inline bool predicted_slot(const Tables& tables, Reader& in, std::bitset<box_slots>& seen) {
    int item = -1, backend = -1;
    bool has_slot = false, tag = false;
    std::uint8_t count{};
    for (int field_number = 0; field_number <= 4; ++field_number) {
        std::uint8_t type{};
        if (in.read_u8(type) != ok) return false;
        if (!type) return has_slot && count && backend > 0 && (!tables.damageable(item) || count == 1);
        std::string_view key;
        if (!prediction_name(in, key)) return false;
        if (type == 1 && key == "Slot" && !has_slot) {
            std::uint8_t slot{};
            if (in.read_u8(slot) != ok || slot >= box_slots || seen[slot]) return false;
            seen.set(slot);
            has_slot = true;
        } else if (type == 1 && key == "Count" && !count) {
            if (in.read_u8(count) != ok || !count || count > 99) return false;
        } else if (type == 8 && key == "id" && item < 0) {
            std::string_view value;
            if (!prediction_name(in, value)) return false;
            item = tables.legacy_item(value);
            backend = tables.backend(Registry::item, item);
            if (backend <= 0 || shulker(backend)) return false;
        } else if (type == 10 && key == "tag" && !tag && backend > 0) {
            bool ignored{};
            if (!prediction_tag(tables, in, item, backend, ignored)) return false;
            tag = true;
        } else return false;
    }
    return false;
}

inline bool predicted_container(const Tables& tables, Reader& in) {
    std::string_view key;
    std::uint8_t type{};
    if (in.read_u8(type) != ok || type != 10 || !prediction_name(in, key) || key != "BlockEntityTag") return false;
    bool items = false, id = false;
    for (;;) {
        if (in.read_u8(type) != ok) return false;
        if (!type) break;
        if (!prediction_name(in, key)) return false;
        if (type == 9 && key == "Items" && !items) {
            std::int32_t count{};
            if (in.read_u8(type) != ok || in.read_i32(count) != ok || count < 0 || count > box_slots ||
                type != (count ? 10 : 0)) return false;
            std::bitset<box_slots> seen;
            for (int i = 0; i < count; ++i) if (!predicted_slot(tables, in, seen)) return false;
            items = true;
        } else if (type == 8 && key == "id" && !id) {
            if (!prediction_name(in, key) || key != "minecraft:shulker_box") return false;
            id = true;
        } else return false;
    }
    return items && id == (tables.protocol() >= 757) && in.read_u8(type) == ok && !type;
}

inline bool read_item(const Tables& tables, Reader& in, WriteBuffer& out, bool prediction) {
    std::uint8_t present{}, count{}, tag{};
    if (in.read_u8(present) != ok || present > 1) return false;
    if (!present) {
        out.append_u8(0);
        return true;
    }
    std::int32_t item{}, damage = 0;
    if (in.read_varint(item) != ok || item <= 0 || in.read_u8(count) != ok ||
        count == 0 || count > 127 || in.read_u8(tag) != ok) return false;
    const int backend = tables.backend(Registry::item, item);
    if (backend <= 0) return false;
    if (tag != 0) {
        std::uint16_t root{};
        if (tag != 10 || (tables.format().named_nbt() && (in.read_u16(root) != ok || root))) return false;
        if (prediction) {
            bool patched = false;
            if (shulker(backend)) {
                if (count != 1 || !predicted_container(tables, in)) return false;
                patched = true;
            } else if ((count != 1 && backend != 1293) ||
                       !prediction_tag(tables, in, item, backend, patched)) return false;
            if (patched) {
                // No compatible component hashes. Let the authoritative
                // menu supply the stack instead of fabricating a hash.
                out.append_u8(0);
                return true;
            }
        } else {
            // Creative writes still require exactly one canonical Damage field.
            constexpr std::uint8_t key[] = {3, 0, 6, 'D', 'a', 'm', 'a', 'g', 'e'};
            const std::uint8_t* bytes{};
            if (!tables.damageable(item) || in.read_bytes(sizeof(key), bytes) != ok ||
                std::memcmp(bytes, key, sizeof(key)) != 0 || in.read_i32(damage) != ok || damage < 0 ||
                in.read_u8(tag) != ok || tag != 0) return false;
        }
    }
    out.append_varint(prediction ? 1 : count);
    out.append_varint(backend);
    if (prediction) out.append_varint(count);
    out.append_varint(damage ? 1 : 0);
    out.append_varint(0);
    if (damage) {
        out.append_varint(3);
        out.append_varint(damage);
    }
    return true;
}

inline bool effects(const Tables& tables, Reader& in, WriteBuffer& out) {
    std::int32_t size{}, id{}, duration{};
    if (in.read_varint(size) != ok || size < 0 || size > 256) return false;
    const bool old = tables.protocol() < 764;
    list(out, old ? "Effects" : "effects", size);
    for (int i = 0; i < size; ++i) {
        if (in.read_varint(id) != ok || in.read_varint(duration) != ok || duration < 0) return false;
        if (old) {
            const int effect = tables.client(Registry::effect, id);
            if (effect < 0 || effect >= 127) return false;
            field(out, 1, "EffectId");
            out.append_u8(static_cast<std::uint8_t>(effect + 1));
            integer(out, "EffectDuration", duration);
        } else {
            const auto key = tables.legacy_key(Registry::effect, id);
            if (key.empty()) return false;
            if (duration != 160) integer(out, "duration", duration);
            string(out, "id", key);
        }
        out.append_u8(0);
    }
    return true;
}

inline bool enchantments(const Tables& tables, Reader& in, WriteBuffer& out, bool stored) {
    std::int32_t size{}, id{}, level{};
    if (in.read_varint(size) != ok || size < 0 || size > 43) return false;
    list(out, stored ? "StoredEnchantments" : "Enchantments", size);
    std::bitset<43> seen;
    for (int i = 0; i < size; ++i) {
        if (in.read_varint(id) != ok || id < 0 || id >= 43 || seen[static_cast<unsigned>(id)] ||
            in.read_varint(level) != ok || level < 1 || level > 255) return false;
        seen.set(static_cast<unsigned>(id));
        const auto key = tables.legacy_key(Registry::enchantment, id);
        if (key.empty()) return false;
        field(out, 2, "lvl");
        out.append_u16(static_cast<std::uint16_t>(level));
        string(out, "id", key);
        out.append_u8(0);
    }
    return true;
}

// Vanilla 1.20.3/4 stores the charged arrow stacks in a compound list.
// Multishot's side arrows have no intangible marker in that list. This is
// a display projection only: the backend retains its marker and is the
// sole authority for firing and pickup. Never accept a tag as a new bow.
inline bool charges(const Tables& tables, Reader& in, WriteBuffer& out) {
    std::int32_t size{};
    if (in.read_varint(size) != ok || (size != 0 && size != 1 && size != 3)) return false;
    list(out, "ChargedProjectiles", size);
    for (int i = 0; i < size; ++i) {
        std::int32_t count{}, item{}, added{}, removed{}, marker{};
        if (in.read_varint(count) != ok || count != 1 ||
            in.read_varint(item) != ok || (item != 895 && item != 1292) ||
            tables.client(Registry::item, item) <= 0 ||
            in.read_varint(added) != ok || added < 0 || added > 1 ||
            in.read_varint(removed) != ok || removed ||
            (added && (in.read_varint(marker) != ok || marker != 22 || in.remaining() < 2 ||
                       in.current()[0] != 10 || in.current()[1] != 0 || !in.advance(2)))) return false;
        string(out, "id", item == 895 ? "minecraft:arrow" : "minecraft:spectral_arrow");
        field(out, 1, "Count");
        out.append_u8(1);
        out.append_u8(0);
    }
    field(out, 1, "Charged");
    out.append_u8(size != 0 ? 1 : 0);
    return true;
}

inline bool write_potion(Reader& in, WriteBuffer& out) {
    std::uint8_t present{};
    std::int32_t id{}, effects_count{};
    std::string_view key = "minecraft:empty";
    if (in.read_u8(present) != ok || present > 1) return false;
    if (present) {
        if (in.read_varint(id) != ok || static_cast<std::size_t>(id) >= potion_names.size()) return false;
        key = potion_names[static_cast<std::size_t>(id)];
    }
    // Never discard a color override, a custom effect or a translated suffix.
    if (in.read_u8(present) != ok || present || in.read_varint(effects_count) != ok || effects_count ||
        in.read_u8(present) != ok || present) return false;
    string(out, "Potion", key);
    return true;
}

enum class ItemForm { stack, trade_result, trade_cost, contained };

inline bool write_item(const Tables& tables, Reader& in, WriteBuffer& out,
                       ItemForm form = ItemForm::stack, int slot = -1);

inline bool write_container(const Tables& tables, Reader& in, WriteBuffer& out) {
    std::int32_t slots{};
    if (in.read_varint(slots) != ok || slots < 0 || slots > box_slots) return false;
    WriteBuffer entries;
    int used{};
    for (int i = 0; i < slots; ++i) {
        if (in.empty()) return false;
        if (in.current()[0] == 0) {
            if (!in.advance(1)) return false;
            continue;
        }
        if (!write_item(tables, in, entries, ItemForm::contained, i)) return false;
        ++used;
    }
    field(out, 10, "BlockEntityTag");
    list(out, "Items", used);
    if (used) out.append(entries.data(), entries.size());
    // From 1.18, BlockEntity.saveToItem also writes the block entity type.
    if (tables.protocol() >= 757) string(out, "id", "minecraft:shulker_box");
    out.append_u8(0);
    return true;
}

inline bool write_item(const Tables& tables, Reader& in, WriteBuffer& out, ItemForm form, int slot) {
    std::int32_t count{}, id{}, added{}, removed{};
    // Merchant costs have an item before the count and an exact component
    // predicate (additions only). Results use a non-empty ordinary stack.
    const bool cost = form == ItemForm::trade_cost;
    const bool contained = form == ItemForm::contained;
    if (cost && in.read_varint(id) != ok) return false;
    if (in.read_varint(count) != ok || count < 0 || count > 127) return false;
    if (!contained) out.append_u8(count != 0 ? 1 : 0);
    if (!count) return form == ItemForm::stack;
    if ((!cost && in.read_varint(id) != ok) || id <= 0 || in.read_varint(added) != ok || added < 0 ||
        added > 104 || (!cost && (in.read_varint(removed) != ok || removed != 0))) return false;
    const int item = tables.client(Registry::item, id);
    if (item <= 0) return false;
    if (contained) {
        const auto key = tables.legacy_key(Registry::item, id);
        if (key.empty() || shulker(id) || slot < 0 || slot >= box_slots ||
            count > 99 || (count > 1 && tables.damageable(item))) return false;
        field(out, 1, "Slot");
        out.append_u8(static_cast<std::uint8_t>(slot));
        string(out, "id", key);
        field(out, 1, "Count");
    } else out.append_varint(item);
    out.append_u8(static_cast<std::uint8_t>(count));
    if (!added && !tables.damageable(item)) {
        out.append_u8(0); // End of a nested item or absent root tag on a network stack.
        return true;
    }
    if (contained) field(out, 10, "tag");
    else {
        out.append_u8(10);
        if (tables.format().named_nbt()) out.append_u16(0);
    }
    std::bitset<104> seen;
    std::int32_t damage{};
    // Delay bow enchantments to reproduce the stock compound entry order
    // independently of the order of 774's DataComponentPatch entries.
    WriteBuffer bow_enchantments;
    for (int i = 0; i < added; ++i) {
        std::int32_t key{}, value{};
        if (in.read_varint(key) != ok || key < 0 || key >= 104 || seen[static_cast<unsigned>(key)]) return false;
        seen.set(static_cast<unsigned>(key));
        switch (key) {
        case 3:
            if (!tables.damageable(item) || in.read_varint(damage) != ok || damage < 0) return false;
            break;
        case 4:
            field(out, 1, "Unbreakable");
            out.append_u8(1);
            break;
        case 13: case 41:
            if (!enchantments(tables, in, id == 1339 ? bow_enchantments : out, key == 41)) return false;
            break;
        case 19:
            if (in.read_varint(value) != ok || value < 0) return false;
            integer(out, "RepairCost", value);
            break;
        case 47:
            if (id != 1339 || !charges(tables, in, out)) return false;
            break;
        case 49:
            if (!potion(id) || !write_potion(in, out)) return false;
            break;
        case 51:
            if (id != 1340 || !effects(tables, in, out)) return false;
            break;
        case 73:
            if (contained || !shulker(id) || count != 1 || !write_container(tables, in, out)) return false;
            break;
        default:
            return false;
        }
    }
    if (!bow_enchantments.empty()) out.append(bow_enchantments.data(), bow_enchantments.size());
    if (tables.damageable(item)) integer(out, "Damage", damage);
    if (contained) out.append_u8(0);
    out.append_u8(0);
    return true;
}

// In 1.20.3/4 interaction reach is implicit in game mode. Accept only the
// exact vanilla reach entries that 774 emits for this player. Every other
// attribute must have a matching registry key; its modifiers need UUIDs.
inline bool attributes(const Tables& tables, Reader& in, WriteBuffer& out) {
    std::int32_t entity{}, count{}, written{};
    if (in.read_varint(entity) != ok || entity <= 0 || in.read_varint(count) != ok ||
        count < 0 || count > 1024) return false;
    WriteBuffer entries;
    for (int i = 0; i < count; ++i) {
        std::int32_t id{}, modifiers{};
        std::int64_t base{};
        if (in.read_varint(id) != ok || in.read_i64(base) != ok ||
            in.read_varint(modifiers) != ok || modifiers < 0) return false;
        if (id == 6 || id == 10) {
            if (std::bit_cast<double>(base) != (id == 6 ? 4.5 : 3.0) || modifiers > 1) return false;
            if (modifiers) {
                std::string key;
                std::int64_t amount{};
                std::uint8_t operation{};
                if (in.read_string(key, 64) != ok || in.read_i64(amount) != ok ||
                    in.read_u8(operation) != ok || operation != 0 ||
                    std::bit_cast<double>(amount) != (id == 6 ? 0.5 : 2.0) ||
                    key != (id == 6 ? "minecraft:creative_mode_block_range"
                                    : "minecraft:creative_mode_entity_range")) return false;
            }
            continue;
        }
        const auto key = tables.legacy_key(Registry::attribute, id);
        if (modifiers || key.empty()) return false;
        entries.append_varint(static_cast<int>(key.size()));
        entries.append(key.data(), key.size());
        entries.append_i64(base);
        entries.append_varint(0);
        ++written;
    }
    if (!in.empty()) return false;
    out.append_varint(entity);
    if (tables.format().classic_world()) out.append_i32(written);
    else out.append_varint(written);
    if (!entries.empty()) out.append(entries.data(), entries.size());
    return true;
}
}  // namespace mc::net::protocol_compat::nbt765
