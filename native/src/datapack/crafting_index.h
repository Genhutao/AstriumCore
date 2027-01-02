// Prepared alongside the flat recipe table during bootstrap. Every view
// refers to that immutable table. Rebuilding the table rebuilds this index.
#pragma once

#include "recipe_details.h"
#include <algorithm>
#include <array>
#include <bit>
#include <cstdint>
#include <cstring>
#include <functional>
#include <span>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

namespace mc::recipes {
class CraftingIndex {
    using Slots = std::array<const char*, 9>;
    using Membership = int (*)(const char*, const char*);

    struct Key {
        unsigned shape; // 9-bit normalized mask, or 512 + shapeless ingredient count.
        std::string_view first;
        bool operator==(const Key&) const noexcept = default;
    };
    struct Hash {
        std::size_t operator()(const Key& key) const noexcept {
            return std::hash<std::string_view>{}(key.first) ^ (key.shape * 0x9e3779b9u);
        }
    };
    struct Term {
        const char* first = nullptr;
        const Choices* choices = nullptr;
        bool multiple() const noexcept { return choices != nullptr || first[0] == '#'; }
    };
    using Terms = std::array<Term, 9>;
    DetailsById details_;
    const mc_recipe_info* rocket_ = nullptr;
    struct Candidate {
        const mc_recipe_info* info;
        bool transmute;
        Terms terms;  // Occupied cells only, in row-major order.
    };
    using Entries = std::vector<Candidate>;
    std::unordered_map<Key, Entries, Hash> by_first_;
    // The first nonempty grid cell may match a tag, so exact candidates
    // and the generic list must be merged in original publication order.
    std::array<Entries, 522> generic_{};

    static bool accepts(const char* term, const char* item, Membership in_tag) noexcept {
        return *term == '#' ? in_tag(term, item) != 0 : std::strcmp(term, item) == 0;
    }

    static bool matches(const Term& term, const char* item, Membership in_tag) noexcept {
        if (!term.choices) return accepts(term.first, item, in_tag);
        for (const auto& value : *term.choices)
            if (accepts(value.c_str(), item, in_tag)) return true;
        return false;
    }

    // A recipe may contain both #planks and a particular plank. Solve the
    // small bipartite assignment exactly; do not try all 9! permutations.
    static bool augment(int i, const std::array<unsigned, 9>& links, unsigned& visited,
                        std::array<int, 9>& taken) noexcept {
        while (const unsigned choices = links[i] & ~visited) {
            const int j = std::countr_zero(choices);
            visited |= 1u << j;
            if (taken[j] < 0 || augment(taken[j], links, visited, taken)) {
                taken[j] = i;
                return true;
            }
        }
        return false;
    }

    static bool shapeless(const Terms& terms, const Slots& items, int n, Membership in_tag) noexcept {
        if (n == 1) return matches(terms[0], items[0], in_tag);
        std::array<unsigned, 9> links{};
        std::array<int, 9> taken;
        taken.fill(-1);
        for (int i = 0; i < n; ++i) {
            for (int j = 0; j < n; ++j)
                if (matches(terms[i], items[j], in_tag)) links[i] |= 1u << j;
            unsigned visited = 0;
            if (!augment(i, links, visited, taken)) return false;
        }
        return true;
    }

    const mc_recipe_info* find_group(unsigned group, const Slots& items, int n,
                                     Membership in_tag, int& inherit) const {
        const auto found = by_first_.find({group, items[0]});
        const auto* specific = found == by_first_.end() ? nullptr : &found->second;
        const auto& all = generic_[group];
        std::size_t a = 0, b = 0;
        while (a < all.size() || (specific && b < specific->size())) {
            const bool take_exact = specific && b < specific->size() &&
                (a == all.size() || std::less<>{}((*specific)[b].info, all[a].info));
            const auto& option = take_exact ? (*specific)[b++] : all[a++];
            if (option.transmute) {
                // The input is the first matching stack in row-major order.
                // The dye never supplies metadata. A one-item identity
                // transform would spend dye without changing the item.
                const auto& material = option.terms[1];
                if (!matches(material, items[1], in_tag) && !matches(material, items[0], in_tag)) continue;
                int source = 0;
                if (!matches(option.terms[0], items[0], in_tag)) {
                    if (!matches(option.terms[0], items[1], in_tag)) continue;
                    source = 1;
                }
                if (!matches(material, items[1 - source], in_tag)) continue;
                if (option.info->result_count <= 1 && std::strcmp(items[source], option.info->result) == 0 &&
                    result_components(*option.info).empty()) continue;
                inherit = source;
                return option.info;
            }
            if (group >= 512) {
                if (shapeless(option.terms, items, n, in_tag)) return option.info;
            } else {
                int k = 0;
                while (k < n && matches(option.terms[k], items[k], in_tag)) ++k;
                if (k == n) return option.info;
            }
        }
        return nullptr;
    }

    void append(const mc_recipe_record& row, bool shaped, bool mirror, bool transmute = false) {
        int min_x = 3, max_x = -1, min_y = 3;
        const int limit = shaped ? 9 : static_cast<int>((std::min)(9u, row.info.ingredient_count));
        for (int i = 0; i < limit; ++i) {
            if (!row.ingredients[i][0]) continue;
            min_x = (std::min)(min_x, i % 3);
            max_x = (std::max)(max_x, i % 3);
            min_y = (std::min)(min_y, i / 3);
        }
        if (max_x < 0 || (mirror && min_x == max_x)) return;
        const auto detail = details_.find(row.info.id);
        Candidate candidate{&row.info, transmute, {}};
        unsigned mask = 0;
        int n = 0;
        bool tags = false, different = false;
        for (int i = 0; i < limit; ++i) {
            const int x = i % 3, y = i / 3;
            if (x < min_x || x > max_x) continue;
            const int from = mirror ? y * 3 + max_x + min_x - x : i;
            const char* term = row.ingredients[from];
            auto* choices = detail == details_.end() ? nullptr : &detail->second.choices[from];
            if (choices && choices->empty()) choices = nullptr;
            if (mirror && choices) different = true;
            if (mirror && std::strcmp(term, row.ingredients[i]) != 0) different = true;
            if (!term[0]) continue;
            tags |= choices != nullptr || term[0] == '#';
            mask |= 1u << (3 * (y - min_y) + x - min_x);
            candidate.terms[n++] = {term, choices};
        }
        if (n == 0 || (mirror && !different)) return;
        if (shaped) {
            if (candidate.terms[0].multiple()) generic_[mask].push_back(candidate);
            else by_first_[{mask, candidate.terms[0].first}].push_back(candidate);
        } else {
            const unsigned group = 512u + n;
            if (tags) {
                generic_[group].push_back(candidate);
                return;
            }
            for (int i = 0; i < n; ++i) {
                auto& bucket = by_first_[{group, candidate.terms[i].first}];
                if (bucket.empty() || bucket.back().info != candidate.info) bucket.push_back(candidate);
            }
        }
    }

public:
    CraftingIndex() = default;
    CraftingIndex(const CraftingIndex&) = delete;
    CraftingIndex& operator=(const CraftingIndex&) = delete;
    CraftingIndex(CraftingIndex&&) = default;
    CraftingIndex& operator=(CraftingIndex&&) = default;
    explicit CraftingIndex(std::span<const mc_recipe_record> rows, DetailsById details = {})
        : details_(std::move(details)) {
        by_first_.reserve(rows.size());
        for (const auto& row : rows) {
            std::string_view type(row.info.type);
            if (type.starts_with("minecraft:")) type.remove_prefix(10);
            if (type == "crafting_special_firework_rocket" && !rocket_) rocket_ = &row.info;
            if (!row.info.result[0]) continue;
            if (type == "crafting_shaped") {
                append(row, true, false);
                append(row, true, true);
            } else if (type == "crafting_shapeless") {
                append(row, false, false);
            } else if (type == "crafting_transmute" && row.info.ingredient_count == 2) {
                append(row, false, false, true);
            }
        }
    }

    // The special recipe has no declared result. Only consider it while
    // present in the published pack, after explicit recipes have had priority.
    [[nodiscard]] const mc_recipe_info* flight_rocket() const noexcept { return rocket_; }

    [[nodiscard]] const Details* details(const mc_recipe_info& info) const {
        const auto it = details_.find(info.id);
        return it == details_.end() ? nullptr : &it->second;
    }

    [[nodiscard]] std::string_view result_components(const mc_recipe_info& info) const {
        const auto it = details_.find(info.id);
        return it != details_.end() ? std::string_view(it->second.components) : std::string_view{};
    }

    [[nodiscard]] const mc_recipe_info* find(const char* const grid[9], Membership in_tag,
                                             int* source_cell = nullptr) const {
        if (source_cell) *source_cell = -1;
        Slots items{};
        unsigned mask = 0;
        int n = 0, min_x = 3, min_y = 3;
        for (int i = 0; i < 9; ++i) {
            if (!grid[i] || !grid[i][0]) continue;
            mask |= 1u << i;
            min_x = (std::min)(min_x, i % 3);
            min_y = (std::min)(min_y, i / 3);
            items[n++] = grid[i];
        }
        if (n == 0) return nullptr;
        int inherit = -1;
        if (const auto* result = find_group(mask >> (min_y * 3 + min_x), items, n, in_tag, inherit))
            return result;
        const auto* result = find_group(512u + n, items, n, in_tag, inherit);
        if (source_cell && inherit >= 0) {
            if (inherit == 1) mask &= mask - 1;
            *source_cell = std::countr_zero(mask);
        }
        return result;
    }
};

// Same lifetime and single-threaded load contract as mc_datapack_recipe_records.
const CraftingIndex& crafting_index() noexcept;
} // namespace mc::recipes
