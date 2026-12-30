#include "smithing.h"

#include "../datapack/datapack.h"
#include "furnace_data.h"

#include <algorithm>
#include <array>
#include <mutex>
#include <string_view>
#include <vector>

namespace mc::smithing {
namespace {

constexpr std::array<std::string_view, 12> kKinds{
    "axe", "boots", "chestplate", "helmet", "hoe", "horse_armor", "leggings",
    "nautilus_armor", "pickaxe", "shovel", "spear", "sword"};

struct Index {
    int pattern = furnace_item_id_by_name("minecraft:netherite_upgrade_smithing_template");
    int ingot = furnace_item_id_by_name("minecraft:netherite_ingot");
    std::array<int, kKinds.size()> bases{};
    std::array<Recipe, kKinds.size()> recipes{};
    std::size_t size = 0;
};

// 启动时加载的扁平表没有自定义结果组件。只接受已核对的原版配方和原版单成员标签，
// 不把未知标签、smithing_trim 或同名材料的任意变换当作合金升级。
Index build_index() noexcept {
    Index data;
    const auto* rows = mc_datapack_recipe_records();
    if (!rows || data.pattern <= 0 || data.ingot <= 0) return data;
    const int count = mc_datapack_recipe_count();
    for (int i = 0; i < count && data.size < kKinds.size(); ++i) {
        const auto& row = rows[i];
        if (std::string_view(row.info.type) != "minecraft:smithing_transform" ||
            row.info.ingredient_count != 3 || row.info.result_count != 1 ||
            std::string_view(row.ingredients[kTemplate]) != "minecraft:netherite_upgrade_smithing_template" ||
            std::string_view(row.ingredients[kAddition]) != "#minecraft:netherite_tool_materials") continue;
        std::string_view base(row.ingredients[kBase]), output(row.info.result), id(row.info.id);
        if (!base.starts_with("minecraft:diamond_") || !output.starts_with("minecraft:netherite_") ||
            !id.starts_with(output) || id.substr(output.size()) != "_smithing") continue;
        base.remove_prefix(std::string_view("minecraft:diamond_").size());
        output.remove_prefix(std::string_view("minecraft:netherite_").size());
        if (base != output || std::find(kKinds.begin(), kKinds.end(), base) == kKinds.end()) continue;
        const int input = furnace_item_id_by_name(row.ingredients[kBase]);
        const int result = furnace_item_id_by_name(row.info.result);
        if (input <= 0 || result <= 0 ||
            std::find(data.bases.begin(), data.bases.end(), input) != data.bases.end()) continue;
        data.bases[data.size] = input;
        data.recipes[data.size++] = {Operation::transform, result};
    }
    return data;
}

const Index& index() noexcept {
    static const Index data = build_index();
    return data;
}

// ---------------------------------------------------------------- 盔甲纹饰

// 线缆表：与 data/minecraft/trim_material 的注册表迭代顺序一致
// （native/src/net/tags_data.cpp 的 kCoreEntries3 是同一张表）。
// 注意这些是 trim_material 注册表 id，不是物品 id：原版标签 #minecraft:trim_materials
// 把它们映射到实际消耗的物品（gold -> gold_ingot 等），见 kTrimMaterialItems。
constexpr std::array<const char*, 11> kTrimMaterials{
    "minecraft:amethyst", "minecraft:copper", "minecraft:diamond", "minecraft:emerald",
    "minecraft:gold", "minecraft:iron", "minecraft:lapis", "minecraft:netherite",
    "minecraft:quartz", "minecraft:redstone", "minecraft:resin"};

// 每个 trim_material 实际消耗的物品，顺序与 kTrimMaterials 一一对应，取自原版
// data/minecraft/tags/item/trim_materials.json。
constexpr std::array<const char*, 11> kTrimMaterialItems{
    "minecraft:amethyst_shard", "minecraft:copper_ingot", "minecraft:diamond",
    "minecraft:emerald", "minecraft:gold_ingot", "minecraft:iron_ingot",
    "minecraft:lapis_lazuli", "minecraft:netherite_ingot", "minecraft:quartz",
    "minecraft:redstone", "minecraft:resin_brick"};

constexpr std::array<const char*, 18> kTrimPatterns{
    "minecraft:bolt", "minecraft:coast", "minecraft:dune", "minecraft:eye", "minecraft:flow",
    "minecraft:host", "minecraft:raiser", "minecraft:rib", "minecraft:sentry", "minecraft:shaper",
    "minecraft:silence", "minecraft:snout", "minecraft:spire", "minecraft:tide", "minecraft:vex",
    "minecraft:ward", "minecraft:wayfinder", "minecraft:wild"};

// 一条已核对的 smithing_trim 配方：模板物品 id + pattern 索引。
struct TrimRecipe {
    int template_item = 0;
    int pattern = -1;
};

struct TrimIndex {
    std::vector<TrimRecipe> recipes;
    // 可纹饰盔甲（原版标签 #minecraft:trimmable_armor）。
    std::vector<int> armor;
};

TrimIndex build_trim_index() noexcept {
    TrimIndex data;
    // 可纹饰盔甲：由数据包 #minecraft:trimmable_armor 标签决定；本运行时用原版清单，
    // 因为标签解析不在本模块（其它模块负责标签）。逐项要求真实物品 id 存在。
    constexpr std::array<const char*, 25> kArmor{
        "minecraft:leather_helmet", "minecraft:leather_chestplate",
        "minecraft:leather_leggings", "minecraft:leather_boots",
        "minecraft:chainmail_helmet", "minecraft:chainmail_chestplate",
        "minecraft:chainmail_leggings", "minecraft:chainmail_boots",
        "minecraft:iron_helmet", "minecraft:iron_chestplate",
        "minecraft:iron_leggings", "minecraft:iron_boots",
        "minecraft:golden_helmet", "minecraft:golden_chestplate",
        "minecraft:golden_leggings", "minecraft:golden_boots",
        "minecraft:diamond_helmet", "minecraft:diamond_chestplate",
        "minecraft:diamond_leggings", "minecraft:diamond_boots",
        "minecraft:netherite_helmet", "minecraft:netherite_chestplate",
        "minecraft:netherite_leggings", "minecraft:netherite_boots",
        "minecraft:turtle_helmet"};
    for (const char* name : kArmor) {
        const int id = furnace_item_id_by_name(name);
        if (id > 0) data.armor.push_back(id);
    }
    const auto* rows = mc_datapack_recipe_records();
    if (!rows) return data;
    const int count = mc_datapack_recipe_count();
    for (int i = 0; i < count; ++i) {
        const auto& row = rows[i];
        if (std::string_view(row.info.type) != "minecraft:smithing_trim" ||
            row.info.ingredient_count != 3) {
            continue;
        }
        // 槽 3 存 pattern id（见 recipe.cpp 的 smithing_trim 分支）。
        const std::string_view pattern(row.ingredients[3]);
        if (pattern.empty()) continue;
        int pattern_index = -1;
        for (std::size_t p = 0; p < kTrimPatterns.size(); ++p) {
            if (pattern == kTrimPatterns[p]) { pattern_index = static_cast<int>(p); break; }
        }
        if (pattern_index < 0) continue;
        const int template_item = furnace_item_id_by_name(row.ingredients[kTemplate]);
        if (template_item <= 0) continue;
        data.recipes.push_back({template_item, pattern_index});
    }
    return data;
}

const TrimIndex& trim_index() noexcept {
    static const TrimIndex data = build_trim_index();
    return data;
}

std::mutex watch_mutex;
std::vector<TableWatch*> watches;
std::atomic<bool> watching{false};

}  // namespace

TableWatch::TableWatch(int x, int y, int z, std::uint32_t state, int dimension)
    : x_(x), y_(y), z_(z), dimension_(dimension), state_(state) {
    std::lock_guard lock(watch_mutex);
    watches.push_back(this);
    watching.store(true, std::memory_order_release);
}

TableWatch::~TableWatch() {
    std::lock_guard lock(watch_mutex);
    std::erase(watches, this);
    if (watches.empty()) watching.store(false, std::memory_order_release);
}

void observe_block_update(int x, int y, int z, std::uint32_t state, int dimension) noexcept {
    if (!watching.load(std::memory_order_acquire)) return;
    std::lock_guard lock(watch_mutex);
    for (auto* watch : watches) {
        if (dimension == watch->dimension_ && x == watch->x_ && y == watch->y_ &&
            z == watch->z_ && state != watch->state_)
            watch->valid_.store(false, std::memory_order_release);
    }
}

std::span<const int> ingredients(int slot) noexcept {
    const auto& data = index();
    if (!data.size) return {};
    switch (slot) {
        case kTemplate: return {&data.pattern, 1};
        case kBase: return {data.bases.data(), data.size};
        case kAddition: return {&data.ingot, 1};
        default: return {};
    }
}

bool may_place(int slot, int item) noexcept {
    const auto allowed = ingredients(slot);
    return std::find(allowed.begin(), allowed.end(), item) != allowed.end();
}

std::span<const char* const> trim_materials() noexcept {
    return {kTrimMaterials.data(), kTrimMaterials.size()};
}

std::span<const char* const> trim_patterns() noexcept {
    return {kTrimPatterns.data(), kTrimPatterns.size()};
}

TrimMatch match_trim(int template_item, int base_item, int material_item) noexcept {
    const auto& data = trim_index();
    if (template_item <= 0 || base_item <= 0 || material_item <= 0) return {};
    if (std::find(data.armor.begin(), data.armor.end(), base_item) == data.armor.end()) return {};
    const char* material_name = furnace_item_name_by_id(material_item);
    if (!material_name) return {};
    int material_index = -1;
    for (std::size_t m = 0; m < kTrimMaterialItems.size(); ++m) {
        if (std::string_view(material_name) == kTrimMaterialItems[m]) {
            material_index = static_cast<int>(m);
            break;
        }
    }
    if (material_index < 0) return {};
    for (const auto& recipe : data.recipes) {
        if (recipe.template_item == template_item) {
            return TrimMatch{recipe.pattern, material_index};
        }
    }
    return {};
}

bool trim_may_place(int slot, int item) noexcept {
    if (item <= 0) return false;
    // 合金升级路径已经覆盖模板/基座/锭，先问它。
    if (may_place(slot, item)) return true;
    const auto& data = trim_index();
    switch (slot) {
        case kTemplate:
            for (const auto& recipe : data.recipes) {
                if (recipe.template_item == item) return true;
            }
            return false;
        case kBase:
            return std::find(data.armor.begin(), data.armor.end(), item) != data.armor.end();
        case kAddition: {
            const char* name = furnace_item_name_by_id(item);
            if (!name) return false;
            for (const char* material : kTrimMaterialItems) {
                if (std::string_view(name) == material) return true;
            }
            return false;
        }
        default:
            return false;
    }
}

const Recipe* match(int pattern, int base, int addition) noexcept {
    const auto& data = index();
    if (pattern != data.pattern || addition != data.ingot) return nullptr;
    for (std::size_t i = 0; i < data.size; ++i) {
        if (data.bases[i] == base) return &data.recipes[i];
    }
    return nullptr;
}

}  // namespace mc::smithing
