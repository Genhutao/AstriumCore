// Brewing stand rules (task-193). See brewing_rules.h.
#include "brewing_rules.h"

#include "../bridge/nbt.h"

#include <cstring>
#include <memory>
#include <string>
#include <vector>

namespace {

constexpr const char* kPotion = "minecraft:potion";
constexpr const char* kSplash = "minecraft:splash_potion";
constexpr const char* kLingering = "minecraft:lingering_potion";
constexpr const char* kWater = "minecraft:water";

const char* short_name(const char* id) {
    if (id == nullptr) return "";
    return std::strncmp(id, "minecraft:", 10) == 0 ? id + 10 : id;
}

std::string full_potion(const char* state) {
    if (state == nullptr || state[0] == '\0') return kWater;
    if (std::strncmp(state, "minecraft:", 10) == 0) return state;
    return std::string("minecraft:") + state;
}

std::string short_potion(const char* state) {
    return short_name(full_potion(state).c_str());
}

bool copy_out(const std::string& value, char* out, std::size_t cap) {
    if (out == nullptr || cap == 0 || value.size() + 1 > cap) return false;
    std::memcpy(out, value.c_str(), value.size() + 1);
    return true;
}

std::string long_or_empty(const std::string& base) {
    // Potion states that have a redstone "long_" variant.
    static const char* const kLongable[] = {
        "night_vision",   "invisibility", "leaping",       "fire_resistance",
        "swiftness",      "slowness",     "turtle_master", "water_breathing",
        "poison",         "regeneration", "strength",      "weakness",
        "slow_falling",
    };
    for (const char* name : kLongable) {
        if (base == name) return std::string("long_") + name;
    }
    return {};
}

std::string strong_or_empty(const std::string& base) {
    // Potion states that have a glowstone "strong_" variant.
    static const char* const kStrongable[] = {
        "healing", "harming", "poison", "regeneration", "strength",
        "swiftness", "leaping", "slowness", "turtle_master",
    };
    for (const char* name : kStrongable) {
        if (base == name) return std::string("strong_") + name;
    }
    return {};
}

// Fermented spider eye corruption ("corrupt"): returns empty when unsupported.
std::string corrupt_or_empty(const std::string& base) {
    if (base == "night_vision") return "invisibility";
    if (base == "invisibility") return "night_vision";
    if (base == "leaping") return "slowness";
    if (base == "swiftness") return "slowness";
    if (base == "healing") return "harming";
    if (base == "harming") return "healing";
    if (base == "poison") return "harming";
    if (base == "long_night_vision") return "long_invisibility";
    if (base == "long_invisibility") return "long_night_vision";
    if (base == "long_swiftness") return "long_slowness";
    if (base == "long_leaping") return "long_slowness";
    if (base == "long_poison") return "harming";
    if (base == "strong_healing") return "strong_harming";
    if (base == "strong_poison") return "strong_harming";
    if (base == "strong_harming") return "strong_healing";
    return {};
}

// Awkward + ingredient -> effect (vanilla BrewingRecipeRegistry).
std::string awkward_or_empty(const std::string& ingredient) {
    if (ingredient == "sugar") return "swiftness";
    if (ingredient == "rabbit_foot") return "leaping";
    if (ingredient == "glistering_melon_slice") return "healing";
    if (ingredient == "spider_eye") return "poison";
    if (ingredient == "pufferfish") return "water_breathing";
    if (ingredient == "magma_cream") return "fire_resistance";
    if (ingredient == "golden_carrot") return "night_vision";
    if (ingredient == "blaze_powder") return "strength";
    if (ingredient == "ghast_tear") return "regeneration";
    if (ingredient == "turtle_helmet") return "turtle_master";
    if (ingredient == "phantom_membrane") return "slow_falling";
    if (ingredient == "fermented_spider_eye") return "weakness";
    return {};
}

using Tag = std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)>;
Tag own(mc_nbt_tag* node) { return Tag(node, mc_nbt_free); }

}  // namespace

extern "C" int brewing_is_fuel(const char* item) {
    return std::strcmp(short_name(item), "blaze_powder") == 0 ? 1 : 0;
}

extern "C" int brewing_find_recipe(const char* bottle_item, const char* bottle_potion,
                                   const char* ingredient_item, char* out_item,
                                   size_t item_cap, char* out_potion, size_t potion_cap) {
    if (bottle_item == nullptr || ingredient_item == nullptr || out_item == nullptr ||
        out_potion == nullptr || item_cap == 0 || potion_cap == 0) {
        return 0;
    }
    const std::string bottle(short_name(bottle_item));
    const bool is_potion = bottle == "potion";
    const bool is_splash = bottle == "splash_potion";
    const bool is_lingering = bottle == "lingering_potion";
    if (!is_potion && !is_splash && !is_lingering) return 0;

    const std::string ingredient(short_name(ingredient_item));
    const std::string state(short_potion(bottle_potion));
    std::string out_p = state;
    std::string out_bottle = bottle;

    if (ingredient == "gunpowder") {
        // Only a regular potion becomes a splash potion; splash/lingering are unchanged.
        if (!is_potion) return 0;
        out_bottle = "splash_potion";
    } else if (ingredient == "dragon_breath") {
        // Only a splash potion becomes a lingering potion.
        if (!is_splash) return 0;
        out_bottle = "lingering_potion";
    } else if (ingredient == "redstone") {
        if (state == "water") {
            out_p = "mundane";
        } else {
            auto next = long_or_empty(state);
            if (next.empty()) return 0;
            out_p = next;
        }
    } else if (ingredient == "glowstone_dust") {
        if (state == "water") {
            out_p = "thick";
        } else {
            auto next = strong_or_empty(state);
            if (next.empty()) return 0;
            out_p = next;
        }
    } else if (ingredient == "fermented_spider_eye") {
        if (state == "water") {
            out_p = "weakness";
        } else {
            auto next = corrupt_or_empty(state);
            if (next.empty()) return 0;
            out_p = next;
        }
    } else if (state == "water") {
        if (ingredient == "nether_wart") {
            out_p = "awkward";
        } else {
            return 0;
        }
    } else if (state == "awkward") {
        auto next = awkward_or_empty(ingredient);
        if (next.empty()) return 0;
        out_p = next;
    } else {
        // Effect potions accept only redstone / glowstone / fermented spider eye
        // (handled above); no other ingredient mixes exist in vanilla.
        return 0;
    }

    const std::string out_item_id = "minecraft:" + out_bottle;
    const std::string out_potion_id = "minecraft:" + out_p;
    if (!copy_out(out_item_id, out_item, item_cap) ||
        !copy_out(out_potion_id, out_potion, potion_cap)) {
        return 0;
    }
    return 1;
}

extern "C" int brewing_potion_from_payload(const char* item, const unsigned char* payload,
                                           size_t len, char* out, size_t cap) {
    if (item == nullptr || out == nullptr || cap == 0) return 0;
    const std::string bottle(short_name(item));
    if (bottle != "potion" && bottle != "splash_potion" && bottle != "lingering_potion") {
        return 0;
    }
    std::string state = kWater;
    if (payload != nullptr && len > 0) {
        Tag root = own(mc_nbt_parse(payload, len));
        if (!root || mc_nbt_type(root.get()) != MC_NBT_COMPOUND) return 0;
        auto* components = mc_nbt_find(root.get(), "components");
        if (components != nullptr && mc_nbt_type(components) == MC_NBT_COMPOUND) {
            auto* contents = mc_nbt_find(components, "minecraft:potion_contents");
            if (contents != nullptr && mc_nbt_type(contents) == MC_NBT_COMPOUND) {
                const char* value = mc_nbt_get_string(mc_nbt_find(contents, "potion"));
                if (value != nullptr && value[0] != '\0') {
                    state = full_potion(value);
                }
            }
        }
    }
    if (!copy_out(state, out, cap)) return 0;
    return 1;
}

extern "C" size_t brewing_build_payload(const char* item, const char* potion,
                                        unsigned char* out, size_t cap) {
    if (item == nullptr || out == nullptr || cap == 0) return 0;
    const std::string bottle(short_name(item));
    if (bottle != "potion" && bottle != "splash_potion" && bottle != "lingering_potion") {
        return 0;
    }
    const std::string state = full_potion(potion);
    Tag root = own(mc_nbt_new_compound(nullptr));
    Tag components = own(mc_nbt_new_compound("components"));
    Tag contents = own(mc_nbt_new_compound("minecraft:potion_contents"));
    Tag state_tag = own(mc_nbt_new_string("potion", state.c_str()));
    if (!root || !components || !contents || !state_tag) return 0;
    if (!mc_nbt_append(contents.get(), state_tag.get())) return 0;
    (void)state_tag.release();
    if (!mc_nbt_append(components.get(), contents.get())) return 0;
    (void)contents.release();
    if (!mc_nbt_append(root.get(), components.get())) return 0;
    (void)components.release();
    std::vector<std::uint8_t> bytes;
    if (!mc_nbt::serialize_to(root.get(), bytes) || bytes.empty()) return 0;
    if (bytes.size() > cap) return 0;
    std::memcpy(out, bytes.data(), bytes.size());
    return bytes.size();
}
