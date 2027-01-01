#pragma once
#include "recipe.h"

#include <array>
#include <string>
#include <unordered_map>
#include <vector>

namespace mc::recipes {
// Variable-size data kept beside the fixed C/JNI table. An empty choices
// vector means use the one ingredient in the ABI record. The record keeps the
// first option for compatibility with older readers.
using Choices = std::vector<std::string>;
struct Details {
    std::array<Choices, MC_DP_RECIPE_SLOTS> choices;
    std::string components;
    std::string group, category;
    int cooking_time = 0;
    float experience = 0;
    bool empty() const noexcept {
        for (const auto& list : choices) if (!list.empty()) return false;
        return components.empty() && group.empty() && category.empty() && !cooking_time && !experience;
    }
};
using DetailsById = std::unordered_map<std::string, Details>;
int parse(const unsigned char* data, std::size_t size, mc_recipe* recipe, char* unsupported_type,
          std::size_t unsupported_cap, Details& details);
} // namespace mc::recipes
