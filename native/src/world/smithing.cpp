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

std::mutex watch_mutex;
std::vector<TableWatch*> watches;
std::atomic<bool> watching{false};

}  // namespace

TableWatch::TableWatch(int x, int y, int z, std::uint32_t state)
    : x_(x), y_(y), z_(z), state_(state) {
    std::lock_guard lock(watch_mutex);
    watches.push_back(this);
    watching.store(true, std::memory_order_release);
}

TableWatch::~TableWatch() {
    std::lock_guard lock(watch_mutex);
    std::erase(watches, this);
    if (watches.empty()) watching.store(false, std::memory_order_release);
}

void observe_block_update(int x, int y, int z, std::uint32_t state) noexcept {
    if (!watching.load(std::memory_order_acquire)) return;
    std::lock_guard lock(watch_mutex);
    for (auto* watch : watches) {
        if (x == watch->x_ && y == watch->y_ && z == watch->z_ && state != watch->state_)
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

const Recipe* match(int pattern, int base, int addition) noexcept {
    const auto& data = index();
    if (pattern != data.pattern || addition != data.ingot) return nullptr;
    for (std::size_t i = 0; i < data.size; ++i) {
        if (data.bases[i] == base) return &data.recipes[i];
    }
    return nullptr;
}

}  // namespace mc::smithing
