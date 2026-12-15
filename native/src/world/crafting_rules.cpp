// Crafting-table recipe matching (see crafting_rules.h).
#include "crafting_rules.h"

#include "furnace_data.h"
#include "../datapack/datapack.h"

#include <cstring>
#include <mutex>
#include <string>
#include <vector>

namespace {

struct Ingredient {
    std::string value;
    bool tag = false;
    bool empty() const { return value.empty(); }
};

struct Shaped {
    int h = 0;
    int w = 0;
    Ingredient cell[9];
    std::string result;
    int count = 1;
};

struct Shapeless {
    std::vector<Ingredient> ings;
    std::string result;
    int count = 1;
};

struct Cache {
    std::vector<Shaped> shaped;
    std::vector<Shapeless> shapeless;
    bool built = false;
};

Cache g_cache;
std::mutex g_mutex;

bool endswith(const char* text, const char* suffix) {
    if (text == nullptr || suffix == nullptr) return false;
    const std::size_t n = std::strlen(text);
    const std::size_t m = std::strlen(suffix);
    return n >= m && std::memcmp(text + n - m, suffix, m) == 0;
}

Ingredient make_ing(const char* value) {
    Ingredient ing;
    if (value == nullptr || value[0] == '\0') return ing;
    ing.tag = value[0] == '#';
    ing.value = value;
    return ing;
}

bool match_ing(const Ingredient& ing, const char* item) {
    if (ing.empty() || item == nullptr || item[0] == '\0') return false;
    if (ing.tag) return furnace_item_in_tag(ing.value.c_str(), item) != 0;
    return ing.value == item;
}

void build_locked() {
    if (g_cache.built) return;
    g_cache.built = true;
    const int count = mc_datapack_recipe_count();
    const mc_recipe_record* records = mc_datapack_recipe_records();
    if (count <= 0 || records == nullptr) return;
    for (int i = 0; i < count; ++i) {
        const auto& rec = records[i];
        const int result_count = rec.info.result_count > 0
                                     ? static_cast<int>(rec.info.result_count) : 1;
        if (endswith(rec.info.type, "crafting_shaped")) {
            Ingredient cells[9];
            int min_row = 3, max_row = -1, min_col = 3, max_col = -1;
            for (int r = 0; r < 3; ++r) {
                for (int c = 0; c < 3; ++c) {
                    const int idx = r * 3 + c;
                    cells[idx] = make_ing(rec.ingredients[idx]);
                    if (!cells[idx].empty()) {
                        if (r < min_row) min_row = r;
                        if (r > max_row) max_row = r;
                        if (c < min_col) min_col = c;
                        if (c > max_col) max_col = c;
                    }
                }
            }
            if (max_row < 0) continue;
            Shaped shaped;
            shaped.h = max_row - min_row + 1;
            shaped.w = max_col - min_col + 1;
            shaped.result = rec.info.result;
            shaped.count = result_count;
            for (int r = 0; r < shaped.h; ++r) {
                for (int c = 0; c < shaped.w; ++c) {
                    shaped.cell[r * 3 + c] =
                        cells[(min_row + r) * 3 + (min_col + c)];
                }
            }
            g_cache.shaped.push_back(std::move(shaped));
        } else if (endswith(rec.info.type, "crafting_shapeless")) {
            Shapeless shapeless;
            shapeless.result = rec.info.result;
            shapeless.count = result_count;
            const int n = rec.info.ingredient_count > 9 ? 9 : static_cast<int>(rec.info.ingredient_count);
            for (int j = 0; j < n; ++j) {
                Ingredient ing = make_ing(rec.ingredients[j]);
                if (!ing.empty()) shapeless.ings.push_back(std::move(ing));
            }
            if (!shapeless.ings.empty()) g_cache.shapeless.push_back(std::move(shapeless));
        }
    }
}

bool shaped_match(const Shaped& recipe, const char* const grid[9], int mirror) {
    for (int row0 = 0; row0 + recipe.h <= 3; ++row0) {
        for (int col0 = 0; col0 + recipe.w <= 3; ++col0) {
            bool ok = true;
            for (int r = 0; r < 3 && ok; ++r) {
                for (int c = 0; c < 3 && ok; ++c) {
                    const char* item = grid[r * 3 + c];
                    const bool in = r >= row0 && r < row0 + recipe.h &&
                                    c >= col0 && c < col0 + recipe.w;
                    if (!in) {
                        if (item != nullptr && item[0] != '\0') ok = false;
                        continue;
                    }
                    int pr = r - row0;
                    int pc = c - col0;
                    if (mirror != 0) pc = recipe.w - 1 - pc;
                    const Ingredient& ing = recipe.cell[pr * 3 + pc];
                    if (ing.empty()) {
                        // Pattern space: the grid cell must also be empty.
                        if (item != nullptr && item[0] != '\0') ok = false;
                    } else if (!match_ing(ing, item)) {
                        ok = false;
                    }
                }
            }
            if (ok) return true;
        }
    }
    return false;
}

bool shapeless_match_rec(const Shapeless& recipe, const char* const* items, int n,
                         bool* used, int at) {
    if (at == n) return true;
    for (int i = 0; i < static_cast<int>(recipe.ings.size()); ++i) {
        if (used[i]) continue;
        if (!match_ing(recipe.ings[i], items[at])) continue;
        used[i] = true;
        if (shapeless_match_rec(recipe, items, n, used, at + 1)) return true;
        used[i] = false;
    }
    return false;
}

bool shapeless_match(const Shapeless& recipe, const char* const grid[9]) {
    const char* items[9] = {};
    int n = 0;
    for (int i = 0; i < 9; ++i) {
        if (grid[i] != nullptr && grid[i][0] != '\0') items[n++] = grid[i];
    }
    if (n != static_cast<int>(recipe.ings.size()) || n == 0) return false;
    bool used[9] = {};
    return shapeless_match_rec(recipe, items, n, used, 0);
}

}  // namespace

extern "C" int crafting_find_recipe(const char* const grid[9], char* result, size_t cap,
                                    int* out_count) {
    if (grid == nullptr || result == nullptr || cap == 0 || out_count == nullptr) return 0;
    {
        const std::lock_guard<std::mutex> guard(g_mutex);
        build_locked();
        for (const auto& recipe : g_cache.shaped) {
            if (shaped_match(recipe, grid, 0) || shaped_match(recipe, grid, 1)) {
                if (recipe.result.size() + 1 > cap) return 0;
                std::memcpy(result, recipe.result.c_str(), recipe.result.size() + 1);
                *out_count = recipe.count;
                return 1;
            }
        }
        for (const auto& recipe : g_cache.shapeless) {
            if (shapeless_match(recipe, grid)) {
                if (recipe.result.size() + 1 > cap) return 0;
                std::memcpy(result, recipe.result.c_str(), recipe.result.size() + 1);
                *out_count = recipe.count;
                return 1;
            }
        }
    }
    return 0;
}
