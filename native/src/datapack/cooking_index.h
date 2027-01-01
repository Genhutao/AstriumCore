#pragma once

#include "recipe_details.h"
#include "../world/furnace_data.h"
#include "../world/item_stack_limits.h"

#include <array>
#include <cstdint>
#include <span>
#include <string_view>
#include <unordered_map>
#include <vector>

namespace mc::recipes {

struct CookingRecipe {
    const mc_recipe_info* info = nullptr;
    int ticks = 0;
    float experience = 0.0f;
    int stack_limit = 0;
    bool has_components = false;
    int count() const noexcept { return info->result_count ? static_cast<int>(info->result_count) : 1; }
};

// Published with the fixed recipe export. Network and tick threads only read.
// Direct ingredients override tags, later direct overrides win, and overlapping
// tags retain their existing table order. Unknown mod names stay in a sparse map.
class CookingIndex {
    static constexpr auto items = std::size(mc::item_limits::sizes);
    using Id = std::uint32_t;
    struct Hash {
        using is_transparent = void;
        std::size_t operator()(std::string_view id) const noexcept {
            return std::hash<std::string_view>{}(id);
        }
    };
    struct Family {
        std::array<Id, items> dense{};
        std::unordered_map<std::string, Id, Hash, std::equal_to<>> extra;
    };
    std::array<Family, 3> families_;
    std::vector<CookingRecipe> records_;
    std::unordered_map<std::string_view, Id> by_key_;

    static int kind(std::string_view type) noexcept {
        if (type.starts_with("minecraft:")) type.remove_prefix(10);
        if (type == "smelting") return 0;
        if (type == "blasting") return 1;
        if (type == "smoking") return 2;
        return -1;
    }

    const CookingRecipe* recipe(Id id) const noexcept {
        return id ? &records_[id - 1] : nullptr;
    }

    void add(int family, const char* ingredient, Id record) {
        auto& row = families_[family];
        if (*ingredient == '#') {
            for (std::size_t i = 1; i < items; ++i) {
                if (row.dense[i]) continue;
                const auto* name = furnace_item_name_by_id(static_cast<int>(i));
                if (name && furnace_item_in_smelt_tag(ingredient, name)) row.dense[i] = record;
            }
            return;
        }
        const auto id = static_cast<unsigned>(furnace_item_id_by_name(ingredient));
        if (id < items) row.dense[id] = record;
        else row.extra.insert_or_assign(ingredient, record);
    }

public:
    CookingIndex() = default;
    explicit CookingIndex(std::span<const mc_recipe_record> rows, const DetailsById& details) {
        for (const auto& row : rows) {
            const int family = kind(row.info.type);
            if (family < 0 || row.info.ingredient_count != 1 || !*row.ingredients[0] ||
                !*row.info.result || row.info.result_count > 99) continue;
            auto found = details.find(row.info.id);
            const auto* extra = found == details.end() ? nullptr : &found->second;
            auto duration = extra ? extra->cooking_time : 0;
            if (duration == 0) duration = family == 0 ? 200 : 100;
            records_.push_back({&row.info, duration, extra ? extra->experience : 0.0f,
                    mc::item_limits::by_name(row.info.result), extra && !extra->components.empty()});
            const auto index = static_cast<Id>(records_.size());
            by_key_.insert_or_assign(row.info.id, index);
            if (extra && !extra->choices[0].empty()) {
                for (const auto& option : extra->choices[0]) add(family, option.c_str(), index);
            } else add(family, row.ingredients[0], index);
        }
    }

    const CookingRecipe* find(int family, int id) const noexcept {
        if (static_cast<unsigned>(family) >= families_.size() || static_cast<unsigned>(id) >= items)
            return nullptr;
        return recipe(families_[family].dense[id]);
    }

    const CookingRecipe* find(int family, const char* item) const noexcept {
        if (static_cast<unsigned>(family) >= families_.size() || !item || !*item) return nullptr;
        const int id = furnace_item_id_by_name(item);
        if (id >= 0) return find(family, id);
        const auto& modded = families_[family].extra;
        const auto found = modded.find(std::string_view(item));
        return found == modded.end() ? nullptr : recipe(found->second);
    }

    std::span<const CookingRecipe> records() const noexcept { return records_; }

    const CookingRecipe* named(std::string_view name) const noexcept {
        auto found = by_key_.find(name);
        return found == by_key_.end() ? nullptr : recipe(found->second);
    }
};

const CookingIndex& cooking_index() noexcept;
} // namespace mc::recipes
