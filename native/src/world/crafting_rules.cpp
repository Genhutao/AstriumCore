// Crafting-table recipe matching over the immutable, published recipe index.
#include "crafting_rules.h"
#include "furnace_data.h"
#include "../datapack/crafting_index.h"

#include <cstring>

mc::crafting::Preview mc::crafting::preview(const char* const grid[9]) {
    if (!grid) return {};
    const auto& index = mc::recipes::crafting_index();
    int source;
    const auto* match = index.find(grid, furnace_item_in_tag, &source);
    if (!match) return {};
    return {match->result, match->result_count ? static_cast<int>(match->result_count) : 1,
            source, index.result_components(*match), match->id};
}

extern "C" int crafting_find_recipe(const char* const grid[9], char* result, size_t cap,
                                    int* out_count) {
    if (!grid || !result || cap == 0 || !out_count) return 0;
    const auto* match = mc::recipes::crafting_index().find(grid, furnace_item_in_tag);
    if (!match) return 0;
    const auto size = std::strlen(match->result) + 1;
    if (size > cap) return 0;
    std::memcpy(result, match->result, size);
    *out_count = match->result_count ? static_cast<int>(match->result_count) : 1;
    return 1;
}
