// Crafting-table recipe matching over the live C++ recipe table (vanilla + datapacks).
#pragma once

#include <stddef.h>

#ifdef __cplusplus
#include <string_view>
namespace mc::crafting {
// Borrowed from the live recipe table. source_cell indexes the original
// row-major 3x3 grid, even for a translated, reversed pair of ingredients.
struct Preview {
    const char* item = nullptr;
    int count = 0;
    int source_cell = -1;
    std::string_view components;
    std::string_view recipe;
};
[[nodiscard]] Preview preview(const char* const grid[9]);
}

extern "C" {
#endif

// Match a 3x3 crafting grid (row-major, slots 0..8; empty = "" or nullptr).
// Supports crafting_shaped (including horizontal mirror), shapeless and transmute,
// item ids and #tag ingredients.  Writes result id + count; returns 1 on match.
int crafting_find_recipe(const char* const grid[9], char* result, size_t cap,
                         int* out_count);

#ifdef __cplusplus
}
#endif
