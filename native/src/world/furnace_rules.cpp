// Furnace block-entity rules (see furnace_rules.h).
#include "furnace_rules.h"

#include "furnace_data.h"
#include "../datapack/datapack.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"

#include <cstring>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace {

struct RecipeEntry {
    std::string result;
    int count = 1;
};

struct TagRecipeEntry {
    std::string tag;
    RecipeEntry recipe;
};

struct RecipeCache {
    std::unordered_map<std::string, RecipeEntry> direct[3];
    std::vector<TagRecipeEntry> tags[3];
    bool built = false;
};

RecipeCache g_cache;
std::mutex g_cache_mutex;

bool endswith(const char* text, const char* suffix) {
    if (text == nullptr || suffix == nullptr) return false;
    const std::size_t n = std::strlen(text);
    const std::size_t m = std::strlen(suffix);
    return n >= m && std::memcmp(text + n - m, suffix, m) == 0;
}

int recipe_kind(const char* type) {
    if (type == nullptr) return -1;
    if (endswith(type, "smelting")) return 0;
    if (endswith(type, "blasting")) return 1;
    if (endswith(type, "smoking")) return 2;
    return -1;
}

void build_cache_locked() {
    if (g_cache.built) return;
    g_cache.built = true;
    const int count = mc_datapack_recipe_count();
    const mc_recipe_record* records = mc_datapack_recipe_records();
    if (count <= 0 || records == nullptr) return;
    for (int i = 0; i < count; ++i) {
        const auto& rec = records[i];
        const int kind = recipe_kind(rec.info.type);
        if (kind < 0 || rec.info.ingredient_count < 1) continue;
        const char* ingredient = rec.ingredients[0];
        if (ingredient == nullptr || ingredient[0] == '\0') continue;
        RecipeEntry entry;
        entry.result = rec.info.result;
        entry.count = rec.info.result_count > 0 ? static_cast<int>(rec.info.result_count) : 1;
        if (ingredient[0] == '#') {
            g_cache.tags[kind].push_back(TagRecipeEntry{ingredient, std::move(entry)});
        } else {
            g_cache.direct[kind][ingredient] = std::move(entry);
        }
    }
}

std::mutex g_lookup_mutex;

}  // namespace

extern "C" int furnace_kind_of_state(uint32_t state) {
    const uint32_t block = mc_reg_block_of_state_exact(state);
    const int furnace = mc_reg_find_block("furnace");
    if (furnace >= 0 && block == static_cast<uint32_t>(furnace)) return 0;
    const int blast = mc_reg_find_block("blast_furnace");
    if (blast >= 0 && block == static_cast<uint32_t>(blast)) return 1;
    const int smoker = mc_reg_find_block("smoker");
    if (smoker >= 0 && block == static_cast<uint32_t>(smoker)) return 2;
    return -1;
}

extern "C" int furnace_cook_time(int kind) {
    switch (kind) {
        case 0: return 200;  // smelting
        case 1: return 100;  // blasting
        case 2: return 100;  // smoking
        default: return 0;
    }
}

extern "C" int furnace_find_recipe(int kind, const char* input_item, char* result,
                                   size_t cap, int* out_count) {
    if (kind < 0 || kind > 2 || input_item == nullptr || result == nullptr || cap == 0 ||
        out_count == nullptr) {
        return 0;
    }
    const std::lock_guard<std::mutex> guard(g_lookup_mutex);
    build_cache_locked();
    const auto it = g_cache.direct[kind].find(input_item);
    if (it != g_cache.direct[kind].end()) {
        const auto& entry = it->second;
        if (entry.result.size() + 1 > cap) return 0;
        std::memcpy(result, entry.result.c_str(), entry.result.size() + 1);
        *out_count = entry.count;
        return 1;
    }
    for (const auto& tag_entry : g_cache.tags[kind]) {
        if (furnace_item_in_smelt_tag(tag_entry.tag.c_str(), input_item) != 0) {
            const auto& entry = tag_entry.recipe;
            if (entry.result.size() + 1 > cap) return 0;
            std::memcpy(result, entry.result.c_str(), entry.result.size() + 1);
            *out_count = entry.count;
            return 1;
        }
    }
    return 0;
}

extern "C" uint32_t furnace_lit_state(uint32_t state, int lit) {
    const uint32_t block = mc_reg_block_of_state_exact(state);
    if (furnace_kind_of_state(state) < 0) return 0;
    const char* keys[64] = {};
    const char* vals[64] = {};
    const uint32_t n = mc_reg_state_props(state, keys, vals, 64);
    if (n == 0 || n >= 64) return 0;
    bool found = false;
    for (uint32_t i = 0; i < n; ++i) {
        if (keys[i] != nullptr && std::strcmp(keys[i], "lit") == 0) {
            vals[i] = lit != 0 ? "true" : "false";
            found = true;
            break;
        }
    }
    if (!found) return 0;
    return mc_reg_state_of(block, keys, vals, n);
}

extern "C" int furnace_item_is_fuel_id(int item_id) {
    const char* name = furnace_item_name_by_id(item_id);
    if (name == nullptr) return 0;
    int ticks = 0;
    return furnace_fuel_ticks(name, &ticks) != 0 && ticks > 0 ? 1 : 0;
}

extern "C" int furnace_item_is_smeltable_id(int item_id, int kind) {
    const char* name = furnace_item_name_by_id(item_id);
    if (name == nullptr) return 0;
    char result[64] = {};
    int count = 0;
    if (furnace_find_recipe(kind, name, result, sizeof(result), &count) != 0) return 1;
    // Any cooking family can accept e.g. raw iron; classification is per menu kind in
    // vanilla, so also accept when the item smelts in this kind only.
    return 0;
}

extern "C" const char* furnace_fuel_remainder(const char* item) {
    if (item != nullptr && std::strcmp(item, "minecraft:lava_bucket") == 0) {
        return "minecraft:bucket";
    }
    return nullptr;
}
