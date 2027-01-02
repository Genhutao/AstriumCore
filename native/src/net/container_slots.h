#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <span>

namespace mc::net::container_slots {

inline constexpr int kPlayerSlots = 41;  // Local player inventory order, independent of menu.
inline constexpr int kMaxTopSlots = 54;
inline constexpr int kOutsideSlot = -999;

// task-193: hopper（5 槽菜单）与 dispenser/dropper（3×3=9 槽菜单）复用通用容器槽序。
enum class MenuKind { inventory, chest, crafting, furnace, hopper, dispenser, brewing, stonecutter, smithing, enchanting, anvil, grindstone, merchant, beacon };
enum class ClickType {
    pickup = 0, quick_move = 1, swap = 2, clone = 3, quick_craft = 5, pickup_all = 6
};
enum class Owner { none, player, top, cursor, drop };
enum class Equipment { none, head, chest, legs, feet, offhand };
enum class Components { prototype, known, unknown };

struct SlotAddress {
    Owner owner = Owner::none;
    int index = 0;
    bool operator==(const SlotAddress&) const = default;
};

struct Click {
    int slot = -1;  // Protocol menu slot, or a recognized outside/no-slot sentinel.
    int button = 0;
    ClickType type = ClickType::pickup;
    // Assembled from the start/add/end gesture. Never use predicted item or count fields.
    std::span<const std::int32_t> drag{};
};

// An authoritative stack descriptor. The caller retains the actual Java/native stack value.
// `known` requires a nonzero identity, equal for equal effective components of the same item
// in this snapshot. `prototype` is the confirmed default (identity 0). Normalize equivalent
// effective components to the same identity, including equivalent-to-prototype patches.
// `unknown` is for opaque/unread snapshots. It is never interpreted as a prototype stack.
struct Stack {
    std::int32_t item_id = 0;
    std::int32_t count = 0;
    std::int32_t max_count = 0;
    Components components = Components::prototype;
    std::uint64_t component_identity = 0;
    Equipment equipment = Equipment::none;
    bool stackable = true;
    bool smeltable = false;
    bool fuel = false;
    bool empty_bucket = false;
    // E.g. a bundle. Such items need their own transaction for PICKUP on a real slot.
    bool custom_pickup = false;
    bool grindable = false;  // damageable (not unbreakable), or enchanted

    [[nodiscard]] bool empty() const noexcept { return count == 0; }
    bool operator==(const Stack&) const = default;
};

struct Snapshot {
    MenuKind menu = MenuKind::inventory;
    // Inventory: 5 (derived result and 2x2 grid). Chest: 9*n. Crafting: 10. Furnace: 3.
    int top_count = 5;
    int selected_hotbar = 0;
    std::array<Stack, kPlayerSlots> player{};
    std::array<Stack, kMaxTopSlots> top{};
    Stack cursor{};
    int repair_consume_right = 1;  // Cost of the validated preview (not client-supplied).
};

struct Rules {
    // Vanilla 1.21.11 default container cap. Adapters can supply their own storage limits.
    int player_limit = 99;
    int top_limit = 99;
    const void* context = nullptr;

    // All callbacks read stable server state and have no side effects. They may further
    // restrict the built-in menu rules, e.g. creative/binding restrictions on armor pickup.
    bool (*may_take)(const void*, SlotAddress, const Stack&) noexcept = nullptr;
    bool (*may_place)(const void*, SlotAddress, const Stack&) noexcept = nullptr;
    int (*slot_limit)(const void*, SlotAddress, const Stack&) noexcept = nullptr;

    // Called for each changed address, including the cursor or drop target. The last
    // address identifies the original authoritative stack for `after` (none when empty).
    // Without this callback, both sides must be empty or confirmed prototype stacks.
    // Install a lossless writer before opting in to writes involving components.
    bool (*can_write)(const void*, SlotAddress, const Stack& before, const Stack& after,
                      SlotAddress after_source) noexcept = nullptr;
    bool creative = false;
};

enum class Outcome { no_op, applied, rejected };
enum class Rejection {
    none, invalid_click, invalid_snapshot, crafting_result, custom_pickup, unknown_components,
    unavailable_write
};

struct Change {
    SlotAddress address{};
    Stack before{};
    Stack after{};
    // Resolve against the original snapshot, even if `after_source` is also being changed.
    // Splits retain their source. Merging into an existing stack retains its source.
    // A new crafting remainder references the consumed input, but has the
    // remainder's item id and default components, never the input's payload.
    SlotAddress after_source{};
};

struct Transaction {
    Outcome outcome = Outcome::no_op;
    Rejection rejection = Rejection::none;
    std::array<Change, kPlayerSlots + kMaxTopSlots> changes{};
    std::size_t change_count = 0;
    Change cursor{{Owner::cursor, 0}};
    Change drop{{Owner::drop, 0}};
    int furnace_output_taken = 0;
    int crafted_batches = 0;
};

// Plan a click over one server-owned snapshot. On rejection the result has no changes,
// drop or extraction, and the cursor remains equal to the input. Callers own concurrency,
// menu/state-id validation, atomic commit, item side effects, recipe accounting, and resync.
// A writer that rebuilds a whole inventory must separately check that untouched stacks
// survive that save too. There is no client ItemStack or prediction input.
[[nodiscard]] Transaction plan_click(const Snapshot& snapshot, const Rules& rules,
                                     Click click) noexcept;

}  // namespace mc::net::container_slots
