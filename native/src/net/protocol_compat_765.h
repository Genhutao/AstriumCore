#pragma once

#include <algorithm>
#include <bit>
#include <bitset>
#include <cstring>
#include <string_view>

#include "protocol_compat_item_nbt.h"

// 1.20.3/4 sends a presence boolean, item ID, signed byte count and an
// unnamed, nullable NBT compound. Keep the conversion at the wire boundary.
// No NBT bytes received from a client are copied into backend storage.
namespace mc::net::protocol_compat::nbt765 {
// A creative write is rebuilt from typed values. Never copy an opaque
// client tag into a player save. Keep component order canonical even when
// a legacy client serialized tag fields in a different order.
struct LegacyPatch {
    struct Entry { int type; WriteBuffer payload; };
    std::vector<Entry> entries;

    WriteBuffer& add(int id) {
        entries.push_back({id, {}});
        return entries.back().payload;
    }

    bool append(WriteBuffer& out, bool delimited) {
        std::sort(entries.begin(), entries.end(), [](const Entry& a, const Entry& b) {
            return a.type < b.type;
        });
        out.append_varint(static_cast<int>(entries.size()));
        out.append_varint(0);
        int last = -1;
        for (const auto& [type, value] : entries) {
            if (type <= last || value.size() > 32768) return false;
            last = type;
            out.append_varint(type);
            if (delimited) out.append_varint(static_cast<int>(value.size()));
            if (!value.empty()) out.append(value.data(), value.size());
        }
        return true;
    }
};

inline bool read_enchantments(const Tables& tables, Reader& in, WriteBuffer* result) {
    std::uint8_t kind{};
    std::int32_t count{};
    if (in.read_u8(kind) != ok || kind != 10 ||
        in.read_i32(count) != ok || count <= 0 || count > 43) return false;
    std::bitset<43> seen;
    if (result) result->append_varint(count);
    for (int i = 0; i < count; ++i) {
        bool has_id = false, has_level = false;
        unsigned id = 0;
        std::uint16_t level{};
        for (int j = 0; j < 2; ++j) {
            std::string_view key;
            if (in.read_u8(kind) != ok || !prediction_name(in, key)) return false;
            if (kind == 2 && key == "lvl" && !has_level) {
                if (in.read_u16(level) != ok || !level || level > 255) return false;
                has_level = true;
            } else if (kind == 8 && key == "id" && !has_id) {
                std::string_view name;
                if (!prediction_name(in, name)) return false;
                while (id < seen.size() && tables.legacy_key(Registry::enchantment, id) != name) ++id;
                if (id == seen.size() || seen[id]) return false;
                seen.set(id);
                has_id = true;
            } else return false;
        }
        if (in.read_u8(kind) != ok || kind) return false;
        if (result) {
            result->append_varint(static_cast<int>(id));
            result->append_varint(level);
        }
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

inline bool read_charges(Reader& in, int& count, WriteBuffer* result) {
    std::uint8_t type{};
    if (in.read_u8(type) != ok || in.read_i32(count) != ok ||
        (count != 0 && count != 1 && count != 3) || type != (count ? 10 : 0)) return false;
    // Legacy Multishot omits which shots are intangible. It may be
    // predicted for display, but cannot be re-imported without a guess.
    if (result && count != 1) return false;
    if (result) result->append_varint(count);
    for (int i = 0; i < count; ++i) {
        bool id = false, amount = false;
        for (int j = 0; j < 2; ++j) {
            std::string_view key;
            if (in.read_u8(type) != ok || !prediction_name(in, key)) return false;
            if (!id && type == 8 && key == "id") {
                std::string_view arrow;
                if (!prediction_name(in, arrow) || (arrow != "minecraft:arrow" && arrow != "minecraft:spectral_arrow"))
                    return false;
                if (result) {
                    result->append_varint(1);
                    result->append_varint(arrow == "minecraft:arrow" ? 895 : 1292);
                    result->append_varint(0);
                    result->append_varint(0);
                }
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

inline bool read_container(const Tables& tables, Reader& in, LegacyPatch* target);

// A vanilla rocket without visual effects carries Flight and optionally an
// empty Explosions list. Do not erase unsupported explosion data on import.
inline bool read_rocket(Reader& in, WriteBuffer* result) {
    std::uint8_t flight{}, kind{};
    bool empty_list = false;
    for (;;) {
        if (in.read_u8(kind) != ok) return false;
        if (!kind) break;
        std::string_view key;
        if (!prediction_name(in, key)) return false;
        if (kind == 1 && key == "Flight" && !flight) {
            if (in.read_u8(flight) != ok || flight < 1 || flight > 3) return false;
        } else if (kind == 9 && key == "Explosions" && !empty_list) {
            std::int32_t length{};
            if (in.read_u8(kind) != ok || (kind != 0 && kind != 10) ||
                in.read_i32(length) != ok || length) return false;
            empty_list = true;
        } else return false;
    }
    if (!flight) return false;
    if (result) {
        result->append_varint(flight);
        result->append_varint(0);
    }
    return true;
}

inline bool read_item_tag(const Tables& tables, Reader& in, int item, int backend, bool& patched,
                          LegacyPatch* target) {
    bool enchanted = false, damaged = false, has_potion = false, repair = false, unbreakable = false;
    int charges = -1, charged = -1;
    bool display = false, box = false, rocket = false;
    std::string_view values;
    for (;;) {
        std::uint8_t kind{};
        std::string_view key;
        if (in.read_u8(kind) != ok) return false;
        if (!kind) return (enchanted || damaged || has_potion || repair || unbreakable || charges >= 0 ||
                            display || box || rocket || !values.empty()) &&
            (charges < 0 ? charged < 0 : charged == (charges > 0 ? 1 : 0));
        if (!prediction_name(in, key)) return false;
        if (kind == 10 && key == "display" && !display) {
            if (!read_display(in, target ? &target->add(6) : nullptr)) return false;
            display = patched = true;
        } else if (kind == 10 && key == values_key) {
            if (!read_values(in, values)) return false;
            if (target) write_box_data(target->add(0), false, values);
            patched = true;
        } else if (kind == 10 && key == "Fireworks" && backend == 1242 && !rocket) {
            if (!read_rocket(in, target ? &target->add(67) : nullptr)) return false;
            rocket = patched = true;
        } else if (kind == 10 && key == "BlockEntityTag" && shulker(backend) && !box) {
            if (!read_container(tables, in, target)) return false;
            box = patched = true;
        } else if (kind == 3 && key == "Damage" && !damaged && tables.damageable(item)) {
            std::int32_t amount{};
            if (in.read_i32(amount) != ok || amount < 0) return false;
            damaged = true;
            patched |= amount != 0;
            if (amount && target) target->add(3).append_varint(amount);
        } else if (kind == 9 && !enchanted &&
                   ((key == "StoredEnchantments" && backend == 1244) ||
                    (key == "Enchantments" && tables.damageable(item)))) {
            auto* enchantments = target ? &target->add(backend == 1244 ? 41 : 13) : nullptr;
            if (!read_enchantments(tables, in, enchantments)) return false;
            enchanted = patched = true;
        } else if (kind == 8 && key == "Potion" && !has_potion && potion(backend)) {
            std::string_view value;
            if (!prediction_name(in, value) || (value != "minecraft:empty" &&
                std::find(potion_names.begin(), potion_names.end(), value) == potion_names.end())) return false;
            if (target) {
                const auto entry = std::find(potion_names.begin(), potion_names.end(), value);
                if (entry == potion_names.end()) return false;
                auto& data = target->add(49);
                data.append_u8(1);
                data.append_varint(static_cast<int>(entry - potion_names.begin()));
                data.append_u8(0);
                data.append_varint(0);
                data.append_u8(0);
            }
            has_potion = patched = true;
        } else if (kind == 9 && key == "ChargedProjectiles" && backend == 1339 && charges < 0) {
            if (!read_charges(in, charges, target ? &target->add(47) : nullptr)) return false;
            patched = true;
        } else if (kind == 1 && key == "Charged" && backend == 1339 && charged < 0) {
            if (in.read_u8(kind) != ok || kind > 1) return false;
            charged = kind;
        } else if (kind == 3 && key == "RepairCost" && !repair && tables.damageable(item)) {
            std::int32_t amount{};
            if (in.read_i32(amount) != ok || amount < 0) return false;
            if (target) target->add(19).append_varint(amount);
            repair = patched = true;
        } else if (kind == 1 && key == "Unbreakable" && !unbreakable && tables.damageable(item)) {
            if (in.read_u8(kind) != ok || kind != 1) return false;
            if (target) target->add(4);
            unbreakable = patched = true;
        } else return false;
    }
}

// The item compound order is independent of slot order. Accept only the
// flat vanilla schema and never recurse into another container or opaque tag.
using BoxItems = std::array<WriteBuffer, box_slots>;
inline bool read_slot(const Tables& tables, Reader& in, std::bitset<box_slots>& seen, BoxItems* slots) {
    int item = -1, backend = -1;
    bool has_slot = false, tag = false;
    std::uint8_t count{}, slot{};
    LegacyPatch patch;
    for (int field_number = 0; field_number <= 4; ++field_number) {
        std::uint8_t type{};
        if (in.read_u8(type) != ok) return false;
        if (!type) {
            if (!has_slot || !count || backend <= 0 || (tables.damageable(item) && count != 1)) return false;
            if (!slots) return true;
            auto& value = (*slots)[slot];
            value.append_varint(count);
            value.append_varint(backend);
            return patch.append(value, false);
        }
        std::string_view key;
        if (!prediction_name(in, key)) return false;
        if (type == 1 && key == "Slot" && !has_slot) {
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
            if (!read_item_tag(tables, in, item, backend, ignored, slots ? &patch : nullptr)) return false;
            tag = true;
        } else return false;
    }
    return false;
}

inline bool read_container(const Tables& tables, Reader& in, LegacyPatch* target) {
    std::string_view key;
    std::uint8_t type{};
    std::string_view values, lock;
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
            BoxItems slots;
            for (int i = 0; i < count; ++i) if (!read_slot(tables, in, seen, target ? &slots : nullptr)) return false;
            if (target) {
                auto& contents = target->add(73);
                int end = box_slots;
                while (end && !seen[end - 1]) --end;
                contents.append_varint(end);
                for (int i = 0; i < end; ++i) {
                    if (!seen[i]) contents.append_u8(0);
                    else contents.append(slots[i].data(), slots[i].size());
                }
            }
            items = true;
        } else if (type == 10 && key == values_key) {
            if (!read_values(in, values)) return false;
            if (target) {
                auto& block = target->add(58);
                block.append_varint(box_type);
                write_box_data(block, false, values);
            }
        } else if (type == 8 && key == "Lock" && lock.empty()) {
            if (!read_string(in, lock)) return false;
            if (target) write_key_lock(target->add(76), lock);
        } else if (type == 8 && key == "id" && !id) {
            if (!prediction_name(in, key) || key != "minecraft:shulker_box") return false;
            id = true;
        } else return false;
    }
    return (items || !values.empty() || !lock.empty()) && id == (tables.protocol() >= 757);
}

inline bool read_item(const Tables& tables, Reader& in, WriteBuffer& out, bool prediction) {
    std::uint8_t present{}, count{}, tag{};
    if (in.read_u8(present) != ok || present > 1) return false;
    if (!present) {
        out.append_u8(0);
        return true;
    }
    std::int32_t item{};
    if (in.read_varint(item) != ok || item <= 0 || in.read_u8(count) != ok ||
        count == 0 || count > 99 || in.read_u8(tag) != ok) return false;
    const int backend = tables.backend(Registry::item, item);
    if (backend <= 0) return false;
    LegacyPatch patch;
    if (tag != 0) {
        std::uint16_t root{};
        if (tag != 10 || (tables.format().named_nbt() && (in.read_u16(root) != ok || root))) return false;
        bool patched = false;
        auto* target = prediction ? nullptr : &patch;
        if ((count != 1 && backend != 1293) ||
            !read_item_tag(tables, in, item, backend, patched, target)) return false;
        if (prediction && patched) {
            // No compatible component hashes. Let the authoritative menu
            // supply the stack instead of fabricating a hash.
            out.append_u8(0);
            return true;
        }
    }
    out.append_varint(prediction ? 1 : count);
    out.append_varint(backend);
    if (prediction) out.append_varint(count);
    return patch.append(out, !prediction);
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
    list(out, "Items", used);
    if (used) out.append(entries.data(), entries.size());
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
    WriteBuffer bow_enchantments, display, contents;
    std::string_view block_values, lock;
    for (int i = 0; i < added; ++i) {
        std::int32_t key{}, value{};
        if (in.read_varint(key) != ok || key < 0 || key >= 104 || seen[static_cast<unsigned>(key)]) return false;
        seen.set(static_cast<unsigned>(key));
        switch (key) {
        case 0: {
            std::string_view values;
            if (!read_box_data(in, false, values)) return false;
            write_values(out, values);
            break;
        }
        case 6:
            if (!write_display(in, display)) return false;
            break;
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
        case 58:
            if (contained || !shulker(id) || count != 1 || in.read_varint(value) != ok ||
                value != box_type || !read_box_data(in, false, block_values)) return false;
            break;
        case 67: {
            std::int32_t explosions{};
            if (id != 1242 || in.read_varint(value) != ok || value < 1 || value > 3 ||
                in.read_varint(explosions) != ok || explosions) return false;
            field(out, 10, "Fireworks");
            field(out, 1, "Flight");
            out.append_u8(static_cast<std::uint8_t>(value));
            out.append_u8(0);
            break;
        }
        case 73:
            if (contained || !shulker(id) || count != 1 || !write_container(tables, in, contents)) return false;
            break;
        case 76:
            if (contained || !shulker(id) || count != 1 || !read_key_lock(in, lock)) return false;
            break;
        default:
            return false;
        }
    }
    if (!block_values.empty() || !contents.empty() || !lock.empty()) {
        field(out, 10, "BlockEntityTag");
        if (!block_values.empty()) write_values(out, block_values);
        if (!contents.empty()) out.append(contents.data(), contents.size());
        if (tables.protocol() >= 757) string(out, "id", box_name);
        if (!lock.empty()) string(out, "Lock", lock);
        out.append_u8(0);
    }
    if (!display.empty()) out.append(display.data(), display.size());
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
