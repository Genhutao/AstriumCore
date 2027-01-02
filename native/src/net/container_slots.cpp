#include "container_slots.h"
#include "../world/brewing_rules.h"
#include "../world/furnace_data.h"
#include "../world/item_stack_limits.h"
#include "../world/stonecutting.h"
#include "../world/smithing.h"

#include <algorithm>

namespace mc::net::container_slots {
namespace {

constexpr SlotAddress player(int index) noexcept { return {Owner::player, index}; }
constexpr SlotAddress top(int index) noexcept { return {Owner::top, index}; }
constexpr SlotAddress kCursor{Owner::cursor, 0};
constexpr SlotAddress kDrop{Owner::drop, 0};
constexpr Equipment kArmor[] = {Equipment::feet, Equipment::legs, Equipment::chest,
                                Equipment::head};

bool valid_top_count(const Snapshot& snapshot) noexcept {
    switch (snapshot.menu) {
        case MenuKind::beacon: return snapshot.top_count == 1;
        case MenuKind::inventory: return snapshot.top_count == 5;
        case MenuKind::chest:
            return snapshot.top_count >= 9 && snapshot.top_count <= kMaxTopSlots &&
                   snapshot.top_count % 9 == 0;
        case MenuKind::crafting: return snapshot.top_count == 10;
        case MenuKind::stonecutter: return snapshot.top_count == 2;
        case MenuKind::smithing: return snapshot.top_count == mc::smithing::kResult + 1;
        // B1b：附魔台 = 2 容器槽（物品 + 青金石）+ 36 玩家槽。
        case MenuKind::enchanting: return snapshot.top_count == 2;
        // B1b：铁砧 = 3 容器槽（左/右输入 + 派生结果）+ 36 玩家槽。
        case MenuKind::grindstone:
        case MenuKind::merchant:
        case MenuKind::anvil: return snapshot.top_count == 3;
        case MenuKind::furnace: return snapshot.top_count == 3;
        case MenuKind::brewing: return snapshot.top_count == BREWING_SLOT_COUNT;
        case MenuKind::hopper: return snapshot.top_count == 5;
        case MenuKind::dispenser: return snapshot.top_count == 9;
    }
    return false;
}

bool valid_stack(const Stack& stack) noexcept {
    if (stack.empty()) return stack == Stack{};
    if (stack.count < 0 || stack.item_id <= 0 || stack.max_count <= 0 ||
        stack.equipment < Equipment::none || stack.equipment > Equipment::offhand) {
        return false;
    }
    switch (stack.components) {
        case Components::prototype: return stack.component_identity == 0;
        case Components::known: return stack.component_identity != 0;
        case Components::unknown: return stack.component_identity == 0;
    }
    return false;
}

bool valid_snapshot(const Snapshot& snapshot, const Rules& rules) noexcept {
    return valid_top_count(snapshot) && snapshot.selected_hotbar >= 0 &&
           snapshot.selected_hotbar < 9 && rules.player_limit > 0 && rules.top_limit > 0 &&
           valid_stack(snapshot.cursor) &&
           std::all_of(snapshot.player.begin(), snapshot.player.end(), valid_stack) &&
           std::all_of(snapshot.top.begin(), snapshot.top.begin() + snapshot.top_count,
                       valid_stack);
}

int menu_size(const Snapshot& snapshot) noexcept {
    return snapshot.menu == MenuKind::inventory ? 46 : snapshot.top_count + 36;
}

SlotAddress menu_address(const Snapshot& snapshot, int slot) noexcept {
    if (slot < snapshot.top_count) return top(slot);
    if (snapshot.menu == MenuKind::inventory) {
        if (slot < 9) return player(44 - slot);  // Menu heads-to-feet, storage feet-to-head.
        if (slot < 36) return player(slot);
        return player(slot == 45 ? 40 : slot - 36);
    }
    const int column_slot = slot - snapshot.top_count;
    return player(column_slot < 27 ? column_slot + 9 : column_slot - 27);
}

struct Value {
    Stack stack{};
    SlotAddress source{};
};

Value original(SlotAddress address, const Stack& stack) noexcept {
    return {stack, stack.empty() ? SlotAddress{} : address};
}

// The destination owns the payload of an existing stack. The caller reconstructs split
// stacks from their original authoritative source with the amount from this plan.
void transfer(Value& from, Value& to, int count) noexcept {
    if (count <= 0) return;
    if (to.stack.empty()) {
        to = from;
        to.stack.count = count;
    } else {
        to.stack.count += count;
    }
    from.stack.count -= count;
    if (from.stack.empty()) from = {};
}

class Planner {
public:
    Planner(const Snapshot& snapshot, const Rules& rules) noexcept
        : snapshot_(snapshot), rules_(rules), cursor_(original(kCursor, snapshot.cursor)) {
        for (int i = 0; i < kPlayerSlots; ++i) player_[i] = original(player(i), snapshot.player[i]);
        for (int i = 0; i < snapshot.top_count; ++i) top_[i] = original(top(i), snapshot.top[i]);
    }

    void click(Click click) noexcept;
    Transaction result() const noexcept;

private:
    Value& at(SlotAddress address) noexcept {
        return address.owner == Owner::player ? player_[address.index] : top_[address.index];
    }
    bool may_take(SlotAddress address, const Stack& stack) const noexcept;
    bool may_place(SlotAddress address, const Stack& stack) const noexcept;
    int limit(SlotAddress address, const Stack& stack) const noexcept;
    bool can_write(const Change& change) const noexcept;
    bool known(const Stack& stack) noexcept;
    bool same_stack(const Stack& a, const Stack& b) noexcept;
    void move_range(Value& from, int first, int last, bool reverse) noexcept;
    void pickup(SlotAddress address, int button) noexcept;
    void gather(SlotAddress clicked, bool reverse) noexcept;
    void distribute(Click gesture) noexcept;
    bool is_result(SlotAddress address) const noexcept;
    void quick_move(int slot, SlotAddress address) noexcept;
    void take_crafting_result(Click click) noexcept;
    void take_stonecutter_result(Click click) noexcept;
    void take_smithing_result(Click click) noexcept;
    void take_repair_result(Click click) noexcept;
    void swap(SlotAddress address, int hotbar) noexcept;
    void return_to_inventory(Value& displaced, bool allow_drop = true) noexcept;
    bool crafting_result(SlotAddress address) const noexcept;

    const Snapshot& snapshot_;
    const Rules& rules_;
    std::array<Value, kPlayerSlots> player_{};
    std::array<Value, kMaxTopSlots> top_{};
    Value cursor_{};
    Value drop_{};
    int crafted_batches_ = 0;
    Rejection rejection_ = Rejection::none;
};

bool Planner::crafting_result(SlotAddress address) const noexcept {
    return address == top(0) &&
           (snapshot_.menu == MenuKind::inventory || snapshot_.menu == MenuKind::crafting);
}

bool Planner::may_take(SlotAddress address, const Stack& stack) const noexcept {
    if (snapshot_.menu == MenuKind::merchant && address == top(2)) return false;
    return rules_.may_take == nullptr || rules_.may_take(rules_.context, address, stack);
}

bool Planner::may_place(SlotAddress address, const Stack& stack) const noexcept {
    if (crafting_result(address)) return false;
    if (snapshot_.menu == MenuKind::merchant && address == top(2)) return false;
    if (snapshot_.menu == MenuKind::stonecutter && address == top(1)) return false;
    if (snapshot_.menu == MenuKind::beacon && address.owner == Owner::top) {
        const char* item=furnace_item_name_by_id(stack.item_id);
        return address.index==0 && item && furnace_item_in_tag("beacon_payment_items",item);
    }
    if (snapshot_.menu == MenuKind::grindstone && address.owner == Owner::top) {
        return address.index < 2 && stack.grindable;
    }
    // B1b 铁砧：左/右输入任意物品；槽 2 是派生结果，不可放置。
    if (snapshot_.menu == MenuKind::anvil && address.owner == Owner::top) {
        return address.index != 2;
    }
    // B1b 附魔台：槽 0 任何物品（单件，见 limit），槽 1 只接受青金石。
    if (snapshot_.menu == MenuKind::enchanting && address.owner == Owner::top) {
        if (address.index == 0) return true;
        if (address.index == 1) {
            static const int lapis = furnace_item_id_by_name("minecraft:lapis_lazuli");
            return lapis > 0 && stack.item_id == lapis;
        }
        return false;
    }
    if (snapshot_.menu == MenuKind::smithing && address.owner == Owner::top &&
        !mc::smithing::trim_may_place(address.index, stack.item_id)) return false;
    if (address.owner == Owner::top && snapshot_.menu == MenuKind::brewing && !rules_.may_place)
        return false;  // Only the server adapter has the registered bottle/ingredient table.
    if (address.owner == Owner::top && snapshot_.menu == MenuKind::furnace) {
        if (address.index == 2) return false;
        if (address.index == 1 && !stack.fuel && !stack.empty_bucket) return false;
    }
    if (address.owner == Owner::player && address.index >= 36 && address.index < 40 &&
        stack.equipment != kArmor[address.index - 36]) {
        return false;
    }
    return rules_.may_place == nullptr || rules_.may_place(rules_.context, address, stack);
}

int Planner::limit(SlotAddress address, const Stack& stack) const noexcept {
    int cap = address.owner == Owner::player ? rules_.player_limit : rules_.top_limit;
    if ((address.owner == Owner::player && address.index >= 36 && address.index < 40) ||
        (address.owner == Owner::top && snapshot_.menu == MenuKind::brewing && address.index < BREWING_BOTTLES) ||
        (address == top(1) && snapshot_.menu == MenuKind::furnace && stack.empty_bucket) ||
        (snapshot_.menu == MenuKind::beacon && address == top(0)) ||
        (snapshot_.menu == MenuKind::enchanting && address == top(0)) ||
        (snapshot_.menu == MenuKind::anvil && address == top(0))) {
        cap = 1;
    }
    if (rules_.slot_limit != nullptr) {
        cap = std::min(cap, rules_.slot_limit(rules_.context, address, stack));
    }
    return std::max(0, std::min(cap, static_cast<int>(stack.max_count)));
}

bool Planner::can_write(const Change& change) const noexcept {
    if (rules_.can_write != nullptr) {
        return rules_.can_write(rules_.context, change.address, change.before, change.after,
                                change.after_source);
    }
    return change.before.components == Components::prototype &&
           change.after.components == Components::prototype;
}

bool Planner::known(const Stack& stack) noexcept {
    if (stack.components != Components::unknown) return true;
    rejection_ = Rejection::unknown_components;
    return false;
}

bool Planner::same_stack(const Stack& a, const Stack& b) noexcept {
    return a.item_id == b.item_id && known(a) && known(b) &&
           a.components == b.components && a.component_identity == b.component_identity;
}

void Planner::pickup(SlotAddress address, int button) noexcept {
    Value& slot = at(address);
    const bool right = button == 1;
    // Empty-side left transfers do not invoke bundle content operations.
    if ((slot.stack.custom_pickup || cursor_.stack.custom_pickup) &&
        (right || (!slot.stack.empty() && !cursor_.stack.empty()))) {
        rejection_ = Rejection::custom_pickup;
        return;
    }
    if (slot.stack.empty()) {
        if (!cursor_.stack.empty() && known(cursor_.stack) && may_place(address, cursor_.stack)) {
            transfer(cursor_, slot, std::min(right ? 1 : cursor_.stack.count,
                                             limit(address, cursor_.stack)));
        }
        return;
    }
    if (!may_take(address, slot.stack) || !known(slot.stack)) return;
    if (cursor_.stack.empty()) {
        const int count = slot.stack.count;
        transfer(slot, cursor_, right ? count / 2 + count % 2 : count);
        return;
    }
    if (!known(cursor_.stack)) return;

    const bool same = same_stack(slot.stack, cursor_.stack);
    if (may_place(address, cursor_.stack)) {
        const int capacity = limit(address, cursor_.stack);
        if (same) {
            transfer(cursor_, slot, std::min(right ? 1 : cursor_.stack.count,
                                             capacity - slot.stack.count));
        } else if (cursor_.stack.count <= capacity) {
            std::swap(slot, cursor_);
        }
    } else if (same) {
        const int room = cursor_.stack.max_count - cursor_.stack.count;
        // Slot.tryRemove only accepts a capped removal from an unmodifiable slot if
        // the whole stack fits (notably FurnaceResultSlot).
        if (room >= slot.stack.count || may_place(address, slot.stack)) {
            transfer(slot, cursor_, std::min(slot.stack.count, room));
        }
    }
}

// AbstractContainerMenu scans existing matching stacks before trying the first empty
// permitted slot. Its QUICK_MOVE loop repeats while there is progress on the same source.
// With a fixed source and stable policies this is one merge pass followed by the empty pass.
void Planner::move_range(Value& from, int first, int last, bool reverse) noexcept {
    const int step = reverse ? -1 : 1;
    const int begin = reverse ? last - 1 : first;
    const int end = reverse ? first - 1 : last;
    if (from.stack.stackable && from.stack.max_count > 1) {
        for (int i = begin; i != end && !from.stack.empty(); i += step) {
            const SlotAddress address = menu_address(snapshot_, i);
            Value& to = at(address);
            if (&to == &from || to.stack.empty() || to.stack.item_id != from.stack.item_id) continue;
            const int room = limit(address, to.stack) - to.stack.count;
            if (room <= 0 || (rules_.may_place != nullptr &&
                              !rules_.may_place(rules_.context, address, from.stack))) {
                continue;
            }
            if (same_stack(from.stack, to.stack)) {
                transfer(from, to, std::min(room, from.stack.count));
            }
            if (rejection_ != Rejection::none) return;
        }
    }
    for (int i = begin; i != end && !from.stack.empty(); i += step) {
        const SlotAddress address = menu_address(snapshot_, i);
        Value& to = at(address);
        if (to.stack.empty() && may_place(address, from.stack)) {
            transfer(from, to, std::min(from.stack.count, limit(address, from.stack)));
        }
    }
}

void Planner::quick_move(int slot, SlotAddress address) noexcept {
    Value& from = at(address);
    if (from.stack.empty() || !may_take(address, from.stack) || !known(from.stack)) return;

    const int main_begin = snapshot_.menu == MenuKind::inventory ? 9 : snapshot_.top_count;
    const int hotbar_begin = main_begin + 27;
    const int end = hotbar_begin + 9;
    const auto between_player_rows = [&] {
        if (slot < hotbar_begin) move_range(from, hotbar_begin, end, false);
        else move_range(from, main_begin, hotbar_begin, false);
    };

    switch (snapshot_.menu) {
        case MenuKind::inventory:
            if (slot < main_begin) {
                move_range(from, main_begin, end, false);
                return;
            }
            for (int armor_slot = 5; armor_slot < 9; ++armor_slot) {
                const SlotAddress target = menu_address(snapshot_, armor_slot);
                if (from.stack.equipment == kArmor[target.index - 36] && at(target).stack.empty()) {
                    move_range(from, armor_slot, armor_slot + 1, false);
                    // Vanilla also retries the routing after placing the first piece of armor.
                    if (from.stack.empty() || at(target).stack.empty()) return;
                    break;
                }
            }
            if (from.stack.equipment == Equipment::offhand && player_[40].stack.empty()) {
                move_range(from, 45, 46, false);
                if (from.stack.empty() || player_[40].stack.empty()) return;
            }
            if (slot == 45) move_range(from, main_begin, end, false);
            else between_player_rows();
            return;
        case MenuKind::beacon:
            if (slot == 0) move_range(from,main_begin,end,true);
            else if (from.stack.count == 1 && at(top(0)).stack.empty() && may_place(top(0),from.stack))
                move_range(from,0,1,false);
            else between_player_rows();
            return;
        case MenuKind::merchant:
            if (slot < main_begin) move_range(from, main_begin, end, false);
            else between_player_rows();
            return;
        case MenuKind::chest:
            if (slot < main_begin) move_range(from, main_begin, end, true);
            else move_range(from, 0, main_begin, false);
            return;
        case MenuKind::crafting:
            if (slot < main_begin) {
                move_range(from, main_begin, end, false);
            } else {
                move_range(from, 1, main_begin, false);
                // Any remainder falls back between the main inventory and hotbar on retry.
                if (!from.stack.empty() && rejection_ == Rejection::none) between_player_rows();
            }
            return;
        case MenuKind::smithing:
            if (slot < main_begin) {
                move_range(from, main_begin, end, false);
                return;
            }
            // SmithingMenu.canMoveIntoInputSlots 要求对应输入为空，已占用时在玩家两行间移动。
            for (int i = 0; i < mc::smithing::kResult; ++i) {
                if (top_[i].stack.empty() && may_place(top(i), from.stack)) {
                    move_range(from, i, i + 1, false);
                    return;
                }
            }
            between_player_rows();
            return;
        case MenuKind::stonecutter:
            // 成品由 click() 单独处理；手放允许任意输入，快捷移动只送入可切物品。
            if (slot == 0) move_range(from, main_begin, end, false);
            else if (!mc::stonecutting::for_input(from.stack.item_id).empty()) move_range(from, 0, 1, false);
            else between_player_rows();
            return;
        case MenuKind::grindstone:
        case MenuKind::anvil:
            // 铁砧：输入槽 → 玩家；玩家物品 → 第一个可放输入槽（结果槽由 click() 单独处理）。
            if (slot < main_begin) {
                move_range(from, main_begin, end, true);
                return;
            }
            for (int i = 0; i < 2; ++i) {
                if (top_[i].stack.empty() && may_place(top(i), from.stack)) {
                    move_range(from, i, i + 1, false);
                    if (from.stack.empty()) return;
                }
            }
            between_player_rows();
            return;
        case MenuKind::enchanting:
            // 附魔台：容器槽 → 玩家；玩家青金石 → 槽 1，其余物品 → 槽 0（各限 1 件）。
            if (slot < main_begin) {
                move_range(from, main_begin, end, true);
                return;
            }
            {
                static const int lapis = furnace_item_id_by_name("minecraft:lapis_lazuli");
                if (lapis > 0 && from.stack.item_id == lapis) move_range(from, 1, 2, false);
                else move_range(from, 0, 1, false);
                if (!from.stack.empty() && rejection_ == Rejection::none) between_player_rows();
            }
            return;
        case MenuKind::furnace:
            if (slot < main_begin) move_range(from, main_begin, end, slot == 2);
            else if (from.stack.smeltable) move_range(from, 0, 1, false);
            else if (from.stack.fuel) move_range(from, 1, 2, false);
            else between_player_rows();
            return;
        case MenuKind::brewing:
            if (slot < main_begin) {
                move_range(from, main_begin, end, true);
            } else if (may_place(top(BREWING_SLOT_FUEL), from.stack)) {
                const int count = from.stack.count;
                move_range(from, BREWING_SLOT_FUEL, BREWING_SLOT_COUNT, false);
                if (count == from.stack.count) move_range(from, BREWING_SLOT_INGREDIENT, BREWING_SLOT_FUEL, false);
            } else if (may_place(top(BREWING_SLOT_INGREDIENT), from.stack)) {
                move_range(from, BREWING_SLOT_INGREDIENT, BREWING_SLOT_FUEL, false);
            } else if (may_place(top(0), from.stack) && from.stack.count == 1) {
                move_range(from, 0, BREWING_BOTTLES, false);
            } else {
                between_player_rows();
            }
            return;
        case MenuKind::hopper:
        case MenuKind::dispenser:
            // HopperMenu / DispenserMenu：容器槽与玩家背包互移（与 chest 同规则）。
            if (slot < main_begin) move_range(from, main_begin, end, true);
            else move_range(from, 0, main_begin, false);
            return;
    }
}

void Planner::return_to_inventory(Value& displaced, bool allow_drop) noexcept {
    const auto merge = [&](int index) {
        Value& to = player_[index];
        if (displaced.stack.empty() || to.stack.empty() ||
            to.stack.item_id != displaced.stack.item_id ||
            !may_place(player(index), displaced.stack)) {
            return;
        }
        const int room = limit(player(index), displaced.stack) - to.stack.count;
        if (room > 0 && same_stack(to.stack, displaced.stack)) {
            transfer(displaced, to, std::min(displaced.stack.count, room));
        }
    };
    if (displaced.stack.stackable && displaced.stack.max_count > 1) {
        merge(snapshot_.selected_hotbar);
        if (rejection_ != Rejection::none) return;
        merge(40);
        for (int i = 0; i < 36 && rejection_ == Rejection::none && !displaced.stack.empty(); ++i) {
            if (i != snapshot_.selected_hotbar) merge(i);
        }
        if (rejection_ != Rejection::none) return;
    }
    for (int i = 0; i < 36 && !displaced.stack.empty(); ++i) {
        if (player_[i].stack.empty() && may_place(player(i), displaced.stack)) {
            transfer(displaced, player_[i],
                     std::min(displaced.stack.count, limit(player(i), displaced.stack)));
        }
    }
    if (allow_drop) transfer(displaced, drop_, displaced.stack.count);
}

void Planner::swap(SlotAddress address, int hotbar) noexcept {
    const SlotAddress button = player(hotbar);
    if (address == button) return;
    Value& slot = at(address);
    Value& hand = at(button);
    if ((!slot.stack.empty() && (!may_take(address, slot.stack) || !known(slot.stack))) ||
        (!hand.stack.empty() && (!may_take(button, hand.stack) || !known(hand.stack) ||
                                 !may_place(address, hand.stack)))) {
        return;
    }
    if (hand.stack.empty() && slot.stack.empty()) return;
    const int capacity = hand.stack.empty() ? 0 : limit(address, hand.stack);
    if (hand.stack.count <= capacity) {
        if (slot.stack.empty() || (may_place(button, slot.stack) &&
                                   slot.stack.count <= limit(button, slot.stack))) {
            std::swap(slot, hand);
        }
        return;
    }
    if (capacity <= 0) return;
    Value displaced = slot;
    slot = {};
    transfer(hand, slot, capacity);
    if (!displaced.stack.empty()) return_to_inventory(displaced);
}

// The displayed result is a server preview. A partial merge must not spend
// a whole recipe or leave an unpaid stack that the adapter will regenerate.
// Keep earlier successful batches if the next batch or its containers do not fit.
void Planner::take_crafting_result(Click click) noexcept {
    auto& output = top_[0];
    if (output.stack.empty()) return;
    const auto preview = output;
    if (!known(preview.stack) || !may_take(top(0), preview.stack) ||
        preview.stack.count > std::min(99, preview.stack.max_count)) {
        rejection_ = Rejection::invalid_snapshot;
        return;
    }
    int batches = 100;
    std::array<Value, 10> remainder{};
    for (int i = 1; i < snapshot_.top_count; ++i) {
        const auto& input = top_[i].stack;
        if (input.empty()) continue;
        if (!known(input) || !may_take(top(i), input) ||
            input.count > std::min(99, input.max_count)) {
            rejection_ = Rejection::invalid_snapshot;
            return;
        }
        batches = std::min(batches, input.count);
        if (const int id = crafting_remainder_id(input.item_id); id > 0) {
            Stack stack{id, 1, mc::item_limits::by_id(id)};
            stack.empty_bucket = id == furnace_item_id_by_name("minecraft:bucket");
            remainder[i] = {stack, top(i)};
        }
    }
    if (batches == 100) {
        rejection_ = Rejection::crafting_result;
        return;
    }
    const int first = snapshot_.menu == MenuKind::inventory ? 9 : snapshot_.top_count;
    if (click.type != ClickType::quick_move) batches = 1;
    for (; batches > 0; --batches) {
        const auto player_before = player_;
        const auto cursor_before = cursor_;
        std::array<Value, 10> grid_before;
        std::copy_n(top_.begin(), snapshot_.top_count, grid_before.begin());
        output = preview;
        if (click.type == ClickType::quick_move) move_range(output, first, first + 36, true);
        else if (click.type == ClickType::pickup) pickup(top(0), 0);
        else swap(top(0), click.button);
        if (rejection_ != Rejection::none) return;
        bool complete = output.stack.empty();
        for (int i = 1; complete && i < snapshot_.top_count; ++i) {
            auto& input = top_[i];
            if (input.stack.empty()) continue;
            if (--input.stack.count == 0) {
                input = remainder[i];
            } else if (!remainder[i].stack.empty()) {
                auto excess = remainder[i];
                return_to_inventory(excess, false);
                if (rejection_ != Rejection::none) return;
                complete = excess.stack.empty();
            }
        }
        if (!complete) {
            player_ = player_before;
            cursor_ = cursor_before;
            std::copy_n(grid_before.begin(), snapshot_.top_count, top_.begin());
            return;
        }
        ++crafted_batches_;
    }
}

// 切石机槽 1 是配方预览，不是独立库存。扣料、给成品及装不下的尾数必须同批提交。
void Planner::take_stonecutter_result(Click click) noexcept {
    auto& input = top_[0];
    auto& output = top_[1];
    if (output.stack.empty()) return;
    if (input.stack.empty() || input.stack.count > 99 || !known(input.stack) ||
        !known(output.stack) || !may_take(top(0), input.stack) || !may_take(top(1), output.stack)) {
        rejection_ = Rejection::invalid_snapshot;
        return;
    }
    const auto preview = output;
    for (;;) {
        if (click.type == ClickType::quick_move) {
            move_range(output, snapshot_.top_count, menu_size(snapshot_), true);
            if (rejection_ != Rejection::none || output.stack.count == preview.stack.count) return;
            // StonecutterMenu.quickMoveStack 只在部分入包时掉落这一批的余件。
            if (!output.stack.empty()) transfer(output, drop_, output.stack.count);
        } else if (click.type == ClickType::pickup) {
            pickup(top(1), 0);  // ResultContainer.removeItem 总是整批取出，包括右键。
        } else {
            swap(top(1), click.button);
        }
        if (rejection_ != Rejection::none || !output.stack.empty()) return;
        if (--input.stack.count == 0) {
            input = {};
            return;
        }
        output = preview;
        if (click.type != ClickType::quick_move || !drop_.stack.empty()) return;
    }
}

// A preview is not inventory. In particular, a two-item result must never
// partially merge into a nearly-full inventory and regenerate on the next click.
void Planner::take_repair_result(Click click) noexcept {
    auto& output = top_[2];
    if (output.stack.empty()) return;
    const auto& left = top_[0].stack;
    const auto& right = top_[1].stack;
    const bool grind = snapshot_.menu == MenuKind::grindstone;
    const int consume = right.empty() ? 0 : snapshot_.repair_consume_right;
    if (consume < 0 || consume > right.count || (grind && consume != right.count) ||
        (left.empty() && (!grind || right.empty())) ||
        (!left.empty() && (left.count != 1 || !known(left) || !may_take(top(0), left))) ||
        (!right.empty() && (!known(right) || !may_take(top(1), right))) ||
        (grind && (right.count > 1 || (!left.empty() && !left.grindable) ||
                   (!right.empty() && !right.grindable))) ||
        !known(output.stack) || !may_take(top(2), output.stack)) {
        rejection_ = Rejection::invalid_snapshot;
        return;
    }
    const int original = output.stack.count;
    if (click.type == ClickType::quick_move) {
        move_range(output, snapshot_.top_count, menu_size(snapshot_), true);
    } else if (click.type == ClickType::pickup) {
        pickup(top(2), 0);
    } else {
        swap(top(2), click.button);
    }
    if (rejection_ != Rejection::none) return;
    if (!output.stack.empty()) {
        if (output.stack.count != original) rejection_ = Rejection::invalid_click;
        return;
    }
    top_[0] = {};
    if (consume) {
        top_[1].stack.count -= consume;
        if (top_[1].stack.empty()) top_[1] = {};
    }
}

// 预览非库存。只在整件成功送达后扣除三份材料；空位不足、热键冲突均保留原状。
void Planner::take_smithing_result(Click click) noexcept {
    using namespace mc::smithing;
    auto& output = top_[kResult];
    if (output.stack.empty()) return;
    const auto* recipe = match(top_[kTemplate].stack.item_id, top_[kBase].stack.item_id,
                               top_[kAddition].stack.item_id);
    bool valid = false;
    if (recipe && recipe->operation == Operation::transform) {
        // 合金升级：产物是另一个物品 id，且继承底材的显式组件补丁。
        valid = recipe->output == output.stack.item_id &&
                output.stack.components == top_[kBase].stack.components;
    } else {
        // 盔甲纹饰：产物与底材同 id，但必须带上了新的组件补丁（否则就是同纹饰的
        // 无操作，Java 侧会返回空补丁且不产生预览）。pattern/material 的合法性由
        // 预览时 match_trim 与 Java 组件写入共同保证；这里只校验产物形状。
        const auto trim = match_trim(top_[kTemplate].stack.item_id,
                                     top_[kBase].stack.item_id,
                                     top_[kAddition].stack.item_id);
        // Components 是粗分类（prototype/known/unknown），底材和加过 trim 的产物都是
        // known；真正的差别在组件集合本身，用 component_identity 判断。
        const bool changed = output.stack.components != top_[kBase].stack.components ||
                             output.stack.component_identity != top_[kBase].stack.component_identity;
        valid = trim.matched() && output.stack.item_id == top_[kBase].stack.item_id && changed;
    }
    if (!valid || output.stack.count != 1 || top_[kBase].stack.count != 1) {
        rejection_ = Rejection::invalid_snapshot;
        return;
    }
    for (int i = 0; i <= kResult; ++i) {
        const auto& stack = top_[i].stack;
        if (stack.empty() || stack.count > stack.max_count || stack.count > 99 ||
            !known(stack) || !may_take(top(i), stack)) {
            return;
        }
    }
    if (click.type == ClickType::quick_move) move_range(output, snapshot_.top_count, menu_size(snapshot_), true);
    else if (click.type == ClickType::pickup) pickup(top(kResult), click.button);
    else swap(top(kResult), click.button);
    if (rejection_ != Rejection::none || !output.stack.empty()) return;
    for (int i = 0; i < kResult; ++i) {
        if (--top_[i].stack.count == 0) top_[i] = {};
    }
}

bool Planner::is_result(SlotAddress address) const noexcept {
    if (address.owner != Owner::top) return false;
    switch (snapshot_.menu) {
        case MenuKind::inventory:
        case MenuKind::crafting: return address.index == 0;
        case MenuKind::smithing: return address.index == mc::smithing::kResult;
        case MenuKind::anvil:
        case MenuKind::grindstone:
        case MenuKind::merchant:
        case MenuKind::furnace: return address.index == 2;
        case MenuKind::stonecutter: return address.index == 1;
        default: return false;
    }
}

void Planner::gather(SlotAddress clicked, bool reverse) noexcept {
    const auto& held = cursor_.stack;
    if (held.empty() || held.count >= held.max_count || !held.stackable ||
        held.custom_pickup || !known(held)) return;
    const auto& start = at(clicked).stack;
    if (!start.empty() && may_take(clicked, start)) return;
    const int size = menu_size(snapshot_);
    // PICKUP_ALL consumes partial stacks before it breaks a full stack.
    for (int pass = 0; pass < 2 && held.count < held.max_count; ++pass) {
        for (int i = 0; i < size && held.count < held.max_count; ++i) {
            const auto address = menu_address(snapshot_, reverse ? size - i - 1 : i);
            if (is_result(address)) continue;
            auto& from = at(address);
            const auto& item = from.stack;
            if (item.empty() || item.custom_pickup || !item.stackable ||
                (pass == 0 && item.count == item.max_count) ||
                !may_take(address, item) || !same_stack(item, held)) continue;
            transfer(from, cursor_, std::min(item.count, held.max_count - held.count));
        }
    }
}

void Planner::distribute(Click gesture) noexcept {
    const int kind = gesture.button;
    if (kind < 0 || kind > 2 || (kind == 2 && !rules_.creative) ||
        gesture.drag.empty() || gesture.drag.size() > static_cast<std::size_t>(menu_size(snapshot_))) {
        rejection_ = Rejection::invalid_click;
        return;
    }
    auto& hand = cursor_.stack;
    if (hand.empty() || !known(hand) || hand.custom_pickup) return;
    std::array<bool, kMaxTopSlots + 36> included{};
    int total = 0;
    for (int raw : gesture.drag) {
        if (raw < 0 || raw >= menu_size(snapshot_) || included[raw]) {
            rejection_ = Rejection::invalid_click;
            return;
        }
        const auto address = menu_address(snapshot_, raw);
        const auto& item = at(address).stack;
        if (is_result(address) || !may_place(address, hand) ||
            (!item.empty() && !same_stack(item, hand)) || item.count >= limit(address, hand)) continue;
        if (kind != 2 && total == hand.count) break;
        included[raw] = true;
        ++total;
    }
    if (!total) return;
    const int share = kind == 0 ? hand.count / total : kind == 1 ? 1 : hand.max_count;
    for (int raw : gesture.drag) {
        if (raw < 0 || raw >= menu_size(snapshot_) || !included[raw]) continue;
        included[raw] = false;
        const auto address = menu_address(snapshot_, raw);
        auto& target = at(address);
        const int add = std::min(share, limit(address, hand) - target.stack.count);
        if (kind == 2) {
            // Creative fill duplicates the original without consuming the carried stack.
            Value copy = cursor_;
            copy.stack.count = hand.max_count;
            transfer(copy, target, add);
        } else transfer(cursor_, target, add);
    }
}

void Planner::click(Click click) noexcept {
    if (click.type == ClickType::quick_craft) {
        distribute(click);
        return;
    }
    switch (click.type) {
        case ClickType::pickup:
        case ClickType::quick_move:
        case ClickType::pickup_all:
            if (click.button != 0 && click.button != 1) rejection_ = Rejection::invalid_click;
            break;
        case ClickType::swap:
            if (click.button < 0 || (click.button >= 9 && click.button != 40))
                rejection_ = Rejection::invalid_click;
            break;
        case ClickType::clone:
            if (click.button != 2 || !rules_.creative) rejection_ = Rejection::invalid_click;
            break;
        default: rejection_ = Rejection::invalid_click;
    }
    if (rejection_ != Rejection::none) return;
    if (click.slot == kOutsideSlot && click.type == ClickType::pickup) {
        if (known(cursor_.stack)) {
            transfer(cursor_, drop_, click.button == 0 ? cursor_.stack.count
                                                       : std::min(1, cursor_.stack.count));
        }
        return;
    }
    if (click.slot == -1) return;
    if (click.slot < 0 || click.slot >= menu_size(snapshot_)) {
        rejection_ = Rejection::invalid_click;
        return;
    }
    const SlotAddress address = menu_address(snapshot_, click.slot);
    if (click.type == ClickType::pickup_all) {
        gather(address, click.button == 1);
        return;
    }
    // Result clicks are authorized by the separate purchase transaction.
    if (snapshot_.menu == MenuKind::merchant && address == top(2)) return;
    if (click.type == ClickType::clone) {
        const auto& source = at(address);
        if (cursor_.stack.empty() && !source.stack.empty() && known(source.stack)) {
            cursor_ = source;
            cursor_.stack.count = source.stack.max_count;
        }
        return;
    }
    if (snapshot_.menu == MenuKind::smithing && address == top(mc::smithing::kResult)) {
        take_smithing_result(click);
        return;
    }
    if ((snapshot_.menu == MenuKind::anvil || snapshot_.menu == MenuKind::grindstone) &&
        address == top(2)) {
        take_repair_result(click);
        return;
    }
    if (snapshot_.menu == MenuKind::stonecutter && address == top(1)) {
        take_stonecutter_result(click);
        return;
    }
    if (crafting_result(address)) {
        take_crafting_result(click);
        return;
    }
    switch (click.type) {
        case ClickType::pickup: pickup(address, click.button); return;
        case ClickType::quick_move: quick_move(click.slot, address); return;
        case ClickType::swap: swap(address, click.button); return;
        default: rejection_ = Rejection::invalid_click; return;
    }
}

Transaction rejected(const Snapshot& snapshot, Rejection reason) noexcept {
    Transaction result{};
    result.outcome = Outcome::rejected;
    result.rejection = reason;
    result.cursor = {kCursor, snapshot.cursor, snapshot.cursor,
                     snapshot.cursor.empty() ? SlotAddress{} : kCursor};
    return result;
}

Transaction Planner::result() const noexcept {
    if (rejection_ != Rejection::none) return rejected(snapshot_, rejection_);
    Transaction result{};
    const auto report = [&](SlotAddress address, const Stack& before, const Value& after) {
        if (before == after.stack) return true;
        const Change change{address, before, after.stack, after.source};
        if (!can_write(change)) return false;
        result.changes[result.change_count++] = change;
        return true;
    };
    for (int i = 0; i < kPlayerSlots; ++i) {
        if (!report(player(i), snapshot_.player[i], player_[i])) {
            return rejected(snapshot_, Rejection::unavailable_write);
        }
    }
    for (int i = 0; i < snapshot_.top_count; ++i) {
        if (!report(top(i), snapshot_.top[i], top_[i])) {
            return rejected(snapshot_, Rejection::unavailable_write);
        }
    }
    result.crafted_batches = crafted_batches_;
    result.cursor = {kCursor, snapshot_.cursor, cursor_.stack, cursor_.source};
    result.drop = {kDrop, {}, drop_.stack, drop_.source};
    const bool cursor_changed = result.cursor.before != result.cursor.after;
    const bool dropped = !drop_.stack.empty();
    if ((cursor_changed && !can_write(result.cursor)) || (dropped && !can_write(result.drop))) {
        return rejected(snapshot_, Rejection::unavailable_write);
    }
    if (snapshot_.menu == MenuKind::furnace) {
        result.furnace_output_taken = snapshot_.top[2].count - top_[2].stack.count;
    }
    if (result.change_count != 0 || cursor_changed || dropped) result.outcome = Outcome::applied;
    return result;
}

}  // namespace

Transaction plan_click(const Snapshot& snapshot, const Rules& rules, Click click) noexcept {
    if (!valid_snapshot(snapshot, rules)) return rejected(snapshot, Rejection::invalid_snapshot);
    Planner planner(snapshot, rules);
    planner.click(click);
    return planner.result();
}

}  // namespace mc::net::container_slots
