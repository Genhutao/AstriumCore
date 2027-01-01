// Furnace block-entity rules (see furnace_rules.h).
#include "furnace_rules.h"

#include "furnace_data.h"
#include "../datapack/cooking_index.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"

#include <cstring>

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
    const auto* recipe = mc::recipes::cooking_index().find(kind, input_item);
    if (!recipe) return 0;
    const auto size = std::strlen(recipe->info->result) + 1;
    if (size > cap) return 0;
    std::memcpy(result, recipe->info->result, size);
    *out_count = recipe->count();
    return 1;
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
    return furnace_item_burn_ticks(item_id) > 0 ? 1 : 0;
}

extern "C" int furnace_item_is_smeltable_id(int item_id, int kind) {
    return mc::recipes::cooking_index().find(kind, item_id) != nullptr;
}

extern "C" const char* furnace_fuel_remainder(const char* item) {
    if (item != nullptr && std::strcmp(item, "minecraft:lava_bucket") == 0) {
        return "minecraft:bucket";
    }
    return nullptr;
}
