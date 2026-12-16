#include "brewing_rules.h"

#include "../bridge/nbt.h"

#include <cstring>
#include <memory>
#include <string>
#include <string_view>
#include <vector>

namespace {
using Tag = std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)>;
Tag own(mc_nbt_tag* node) { return Tag(node, mc_nbt_free); }

std::string_view path(const char* id) noexcept {
    std::string_view name = id ? id : "";
    if (name.starts_with("minecraft:")) name.remove_prefix(10);
    return name.find(':') == name.npos ? name : std::string_view{};
}

bool bottle(std::string_view name) noexcept {
    return name == "potion" || name == "splash_potion" || name == "lingering_potion";
}

// PotionBrewing.addVanillaMixes. addStartMix adds *both* water -> mundane
// and awkward -> effect. The slot predicate uses this same table, not a second list.
struct Mix { std::string_view from, ingredient, to; };
constexpr Mix mixes[] = {
    {"water", "glowstone_dust", "thick"}, {"water", "redstone", "mundane"},
    {"water", "nether_wart", "awkward"}, {"water", "fermented_spider_eye", "weakness"},
    {"water", "breeze_rod", "mundane"}, {"awkward", "breeze_rod", "wind_charged"},
    {"water", "slime_block", "mundane"}, {"awkward", "slime_block", "oozing"},
    {"water", "stone", "mundane"}, {"awkward", "stone", "infested"},
    {"water", "cobweb", "mundane"}, {"awkward", "cobweb", "weaving"},
    {"awkward", "golden_carrot", "night_vision"}, {"night_vision", "redstone", "long_night_vision"},
    {"night_vision", "fermented_spider_eye", "invisibility"},
    {"long_night_vision", "fermented_spider_eye", "long_invisibility"},
    {"invisibility", "redstone", "long_invisibility"},
    {"water", "magma_cream", "mundane"}, {"awkward", "magma_cream", "fire_resistance"},
    {"fire_resistance", "redstone", "long_fire_resistance"},
    {"water", "rabbit_foot", "mundane"}, {"awkward", "rabbit_foot", "leaping"},
    {"leaping", "redstone", "long_leaping"}, {"leaping", "glowstone_dust", "strong_leaping"},
    {"leaping", "fermented_spider_eye", "slowness"},
    {"long_leaping", "fermented_spider_eye", "long_slowness"},
    {"slowness", "redstone", "long_slowness"}, {"slowness", "glowstone_dust", "strong_slowness"},
    {"awkward", "turtle_helmet", "turtle_master"}, {"turtle_master", "redstone", "long_turtle_master"},
    {"turtle_master", "glowstone_dust", "strong_turtle_master"},
    {"swiftness", "fermented_spider_eye", "slowness"},
    {"long_swiftness", "fermented_spider_eye", "long_slowness"},
    {"water", "sugar", "mundane"}, {"awkward", "sugar", "swiftness"},
    {"swiftness", "redstone", "long_swiftness"}, {"swiftness", "glowstone_dust", "strong_swiftness"},
    {"awkward", "pufferfish", "water_breathing"}, {"water_breathing", "redstone", "long_water_breathing"},
    {"water", "glistering_melon_slice", "mundane"}, {"awkward", "glistering_melon_slice", "healing"},
    {"healing", "glowstone_dust", "strong_healing"}, {"healing", "fermented_spider_eye", "harming"},
    {"strong_healing", "fermented_spider_eye", "strong_harming"},
    {"harming", "glowstone_dust", "strong_harming"}, {"poison", "fermented_spider_eye", "harming"},
    {"long_poison", "fermented_spider_eye", "harming"},
    {"strong_poison", "fermented_spider_eye", "strong_harming"},
    {"water", "spider_eye", "mundane"}, {"awkward", "spider_eye", "poison"},
    {"poison", "redstone", "long_poison"}, {"poison", "glowstone_dust", "strong_poison"},
    {"water", "ghast_tear", "mundane"}, {"awkward", "ghast_tear", "regeneration"},
    {"regeneration", "redstone", "long_regeneration"},
    {"regeneration", "glowstone_dust", "strong_regeneration"},
    {"water", "blaze_powder", "mundane"}, {"awkward", "blaze_powder", "strength"},
    {"strength", "redstone", "long_strength"}, {"strength", "glowstone_dust", "strong_strength"},
    {"weakness", "redstone", "long_weakness"}, {"awkward", "phantom_membrane", "slow_falling"},
    {"slow_falling", "redstone", "long_slow_falling"},
};

bool registered(std::string_view name) noexcept {
    if (name == "luck") return true;  // registered but unbrewable
    for (const auto& mix : mixes) if (name == mix.from || name == mix.to) return true;
    return false;
}

bool copy_id(std::string_view name, char* out, size_t cap) {
    if (!out || cap < name.size() + 11) return false;
    std::memcpy(out, "minecraft:", 10);
    std::memcpy(out + 10, name.data(), name.size());
    out[name.size() + 10] = '\0';
    return true;
}
}  // namespace

bool mc::brewing::may_place(int slot, const char* item) noexcept {
    const auto name = path(item);
    if (slot >= 0 && slot < BREWING_BOTTLES) return bottle(name) || name == "glass_bottle";
    if (slot == BREWING_SLOT_FUEL) return name == "blaze_powder";
    if (slot != BREWING_SLOT_INGREDIENT) return false;
    if (name == "gunpowder" || name == "dragon_breath") return true;
    for (const auto& mix : mixes) if (name == mix.ingredient) return true;
    return false;
}

extern "C" int brewing_is_fuel(const char* item) {
    return mc::brewing::may_place(BREWING_SLOT_FUEL, item);
}

extern "C" int brewing_find_recipe(const char* bottle_item, const char* bottle_potion,
                                   const char* ingredient_item, char* out_item,
                                   size_t item_cap, char* out_potion, size_t potion_cap) {
    auto item = path(bottle_item);
    auto potion = path(bottle_potion);
    const auto ingredient = path(ingredient_item);
    if (!bottle(item) || !registered(potion)) return 0;
    if (ingredient == "gunpowder" && item == "potion") {
        item = "splash_potion";
    } else if (ingredient == "dragon_breath" && item == "splash_potion") {
        item = "lingering_potion";
    } else {
        std::string_view result;
        for (const auto& mix : mixes) {
            if (mix.from == potion && mix.ingredient == ingredient) {
                result = mix.to;
                break;
            }
        }
        if (result.empty()) return 0;
        potion = result;
    }
    return copy_id(item, out_item, item_cap) && copy_id(potion, out_potion, potion_cap);
}

extern "C" int brewing_potion_from_payload(const char* item, const unsigned char* payload,
                                           size_t len, char* out, size_t cap) {
    if (!bottle(path(item)) || !payload || !len) return 0;
    Tag root = own(mc_nbt_parse(payload, len));
    if (!root || mc_nbt_type(root.get()) != MC_NBT_COMPOUND) return 0;
    auto* components = mc_nbt_find(root.get(), "components");
    // This codec creates a fresh vanilla base potion. Do not replace an unsupported
    // custom stack with a plain result or strip data from a foreign save.
    if (mc_nbt_count(root.get()) != 1 || mc_nbt_type(components) != MC_NBT_COMPOUND ||
        mc_nbt_count(components) != 1) return 0;
    auto* contents = mc_nbt_find(components, "minecraft:potion_contents");
    if (!contents) contents = mc_nbt_find(components, "potion_contents");
    // PotionContents.CODEC accepts a direct potion id as an alternative to FULL_CODEC.
    if (mc_nbt_type(contents) == MC_NBT_COMPOUND) {
        if (mc_nbt_count(contents) != 1) return 0;
        contents = mc_nbt_find(contents, "potion");
    }
    const auto state = path(mc_nbt_get_string(contents));
    return registered(state) && copy_id(state, out, cap);
}

extern "C" size_t brewing_build_payload(const char* item, const char* potion,
                                        unsigned char* out, size_t cap) {
    if (!bottle(path(item)) || !registered(path(potion)) || !out || !cap) return 0;
    const std::string state = "minecraft:" + std::string(path(potion));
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
    if (!mc_nbt::serialize_to(root.get(), bytes) || bytes.empty() || bytes.size() > cap) return 0;
    std::memcpy(out, bytes.data(), bytes.size());
    return bytes.size();
}
