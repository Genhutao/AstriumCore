// Crafting-table recipe matching over the live C++ recipe table (vanilla + datapacks).
#pragma once

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

// Match a 3x3 crafting grid (row-major, slots 0..8; empty = "" or nullptr).
// Supports crafting_shaped (including horizontal mirror) and crafting_shapeless,
// item ids and #tag ingredients.  Writes result id + count; returns 1 on match.
int crafting_find_recipe(const char* const grid[9], char* result, size_t cap,
                         int* out_count);

#ifdef __cplusplus
}
#endif
