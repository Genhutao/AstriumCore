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
    if (!match) {
        const auto* special = index.flight_rocket();
        if (!special) return {};
        int powder = 0;
        bool paper = false;
        for (int i = 0; i < 9; ++i) {
            if (!grid[i] || !grid[i][0]) continue;
            std::string_view name(grid[i]);
            if (name.starts_with("minecraft:")) name.remove_prefix(10);
            if (name == "paper" && !paper) paper = true;
            else if (name == "gunpowder" && powder < 3) ++powder;
            else return {}; // Never discard a firework star or other ingredient.
        }
        if (!paper || !powder) return {};
        constexpr std::string_view power[] = {
            {}, {}, R"({"minecraft:fireworks":{"flight_duration":2}})",
            R"({"minecraft:fireworks":{"flight_duration":3}})"
        };
        return {"minecraft:firework_rocket", 3, -1, power[powder], special->id};
    }
    return {match->result, match->result_count ? static_cast<int>(match->result_count) : 1,
            source, index.result_components(*match), match->id};
}

extern "C" int crafting_find_recipe(const char* const grid[9], char* result, size_t cap,
                                    int* out_count) {
    if (!grid || !result || cap == 0 || !out_count) return 0;
    const auto match = mc::crafting::preview(grid);
    if (!match.item) return 0;
    const auto size = std::strlen(match.item) + 1;
    if (size > cap) return 0;
    std::memcpy(result, match.item, size);
    *out_count = match.count;
    return 1;
}
