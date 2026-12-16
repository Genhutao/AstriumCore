#include "stonecutting.h"

#include "../datapack/datapack.h"
#include "furnace_data.h"

#include <algorithm>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

namespace mc::stonecutting {
namespace {

struct Index {
    std::vector<Recipe> all;
    std::unordered_map<int, std::vector<Recipe>> by_input;
};

// RecipeManager.prepare 的 TreeMap 按 Identifier 的 path、namespace 依次排序；
// 配方按钮号是过滤后的序号，不能用产物注册 ID 排序或依赖压缩包的文件顺序。
auto sort_key(const mc_recipe_record* record) {
    const std::string_view id(record->info.id);
    return std::pair{id.substr(id.find(':') + 1), std::string_view(record->info.namespace_id)};
}

Index build_index() {
    Index result;
    const auto* records = mc_datapack_recipe_records();
    const int count = mc_datapack_recipe_count();
    if (!records || count <= 0) return result;
    std::vector<const mc_recipe_record*> ordered;
    for (int i = 0; i < count; ++i) {
        const auto& row = records[i];
        const std::string_view type(row.info.type);
        if ((type == "minecraft:stonecutting" || type == "stonecutting") &&
            row.info.ingredient_count == 1 && row.info.result_count > 0 && row.info.result_count <= 64) {
            ordered.push_back(&row);
        }
    }
    std::sort(ordered.begin(), ordered.end(), [](const auto* a, const auto* b) {
        return sort_key(a) < sort_key(b);
    });
    // 1.21.11 原版均是单个直接物品；不把未知物品或未解析的标签当作通配符。
    for (const auto* row : ordered) {
        const int input = furnace_item_id_by_name(row->ingredients[0]);
        const int output = furnace_item_id_by_name(row->info.result);
        if (input <= 0 || output <= 0) continue;
        const Recipe recipe{input, output, static_cast<int>(row->info.result_count)};
        result.all.push_back(recipe);
        result.by_input[input].push_back(recipe);
    }
    return result;
}

const Index& index() {
    static const Index data = build_index();
    return data;
}

}  // namespace

std::span<const Recipe> recipes() { return index().all; }

std::span<const Recipe> for_input(int item_id) {
    const auto& by_input = index().by_input;
    const auto found = by_input.find(item_id);
    if (found == by_input.end()) return {};
    return found->second;
}

}  // namespace mc::stonecutting
