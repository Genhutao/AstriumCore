#include "container_transaction.h"

#include <bit>
#include <cstddef>

namespace mc::net::container_transaction {
namespace {

using namespace container_slots;

static_assert(static_cast<int>(Components::prototype) == 0 &&
              static_cast<int>(Components::known) == 1 &&
              static_cast<int>(Components::unknown) == 2);
static_assert(static_cast<int>(Equipment::none) == 0 && static_cast<int>(Equipment::head) == 1 &&
              static_cast<int>(Equipment::chest) == 2 && static_cast<int>(Equipment::legs) == 3 &&
              static_cast<int>(Equipment::feet) == 4 && static_cast<int>(Equipment::offhand) == 5);

constexpr SlotAddress kCursorAddress{Owner::cursor, 0};
constexpr std::int32_t kEquipmentMask = 0xff;
constexpr std::int32_t kKnownFlags = kEquipmentMask | kStackable | kEmptyBucket |
                                     kCustomPickup | kBindingCurse | kUnreliableSlot | kHasRawPatch | kGrindable;

// Native and Java equivalence IDs are snapshot-local and need not agree across owners.
// Keep the Java 32-bit patterns as-is, and temporarily map native IDs above that range.
constexpr std::uint64_t kNativeIdentityBase = std::uint64_t{1} << 32;
struct NativeIdentities {
    std::array<std::uint64_t, kMaxTopSlots + 1> identities{};
    std::size_t count = 0;

    void encode(Stack& stack) noexcept {
        if (stack.components != Components::known || stack.component_identity == 0) return;
        std::size_t index = 0;
        while (index < count && identities[index] != stack.component_identity) ++index;
        if (index == count) identities[count++] = stack.component_identity;
        stack.component_identity = kNativeIdentityBase + index;
    }

    void decode(Stack& stack) const noexcept {
        if (stack.components != Components::known || stack.component_identity < kNativeIdentityBase) {
            return;
        }
        const std::uint64_t index = stack.component_identity - kNativeIdentityBase;
        if (index < count) stack.component_identity = identities[static_cast<std::size_t>(index)];
    }

    void decode(Change& change) const noexcept {
        decode(change.before);
        decode(change.after);
    }
};

struct Policy {
    const Options& options;
    std::array<std::int32_t, kPlayerSlots> player_flags{};

    bool permits_address(SlotAddress address) const noexcept {
        return address.owner != Owner::player || !(player_flags[address.index] & kUnreliableSlot);
    }

    bool has_raw_patch(SlotAddress address) const noexcept {
        return address.owner == Owner::player && (player_flags[address.index] & kHasRawPatch);
    }
};

// Furnace acceptance depends on the item and menu type, not the source
// slot. Native cursor and top stacks lack the Java descriptor's derived bits.
void classify_furnace(const Options& options, Stack& stack) noexcept {
    if (stack.empty() || stack.components==Components::unknown) return;
    if (options.is_smeltable) stack.smeltable=options.is_smeltable(options.classification_context,stack);
    if (options.is_fuel) stack.fuel=options.is_fuel(options.classification_context,stack);
}

bool read_player(std::span<const std::int32_t> descriptors, Snapshot& snapshot,
                 Policy& policy) noexcept {
    for (int local = 0; local < kPlayerSlots; ++local) {
        const auto row = descriptors.subspan(static_cast<std::size_t>(local * kDescriptorStride),
                                             kDescriptorStride);
        const std::int32_t flags = row[5];
        policy.player_flags[local] = flags;
        if (flags & kUnreliableSlot) continue;  // Mask even a zero-count or stale descriptor.

        if (flags & ~kKnownFlags) return false;
        if (row[1] == 0) {
            for (const std::int32_t field : row) if (field != 0) return false;
            continue;
        }
        const auto equipment = flags & kEquipmentMask;
        if (row[0] <= 0 || row[1] < 0 || row[2] <= 0 ||
            row[3] < static_cast<int>(Components::prototype) ||
            row[3] > static_cast<int>(Components::unknown) ||
            (row[3] == static_cast<int>(Components::known)) != (row[4] != 0) ||
            equipment > static_cast<int>(Equipment::offhand)) {
            return false;
        }
        Stack& stack = snapshot.player[local];
        stack.item_id = row[0];
        stack.count = row[1];
        stack.max_count = row[2];
        stack.components = static_cast<Components>(row[3]);
        stack.component_identity = static_cast<std::uint32_t>(row[4]);
        stack.equipment = static_cast<Equipment>(equipment);
        stack.stackable = (flags & kStackable) != 0;
        stack.empty_bucket = (flags & kEmptyBucket) != 0;
        stack.custom_pickup = (flags & kCustomPickup) != 0;
        stack.grindable = (flags & kGrindable) != 0;
        // 只放行能够在锁内往返的显式组件。Java 与 native 的非零身份区间互斥，
        // 跨端不能靠合并绕过编码；规范化后看似原型的原始补丁仍由 crosses_raw_patch 拦截。
        if (policy.options.full_payloads && stack.components == Components::known) {
            policy.player_flags[local] &= ~kHasRawPatch;
        }
        if (snapshot.menu==MenuKind::furnace) classify_furnace(policy.options,stack);
    }
    return true;
}

bool may_take(const void* context, SlotAddress address, const Stack&) noexcept {
    const auto& policy = *static_cast<const Policy*>(context);
    if (!policy.permits_address(address)) return false;
    const bool armor = address.owner == Owner::player && address.index >= 36 && address.index < 40;
    return !armor || policy.options.bypass_binding ||
           !(policy.player_flags[address.index] & kBindingCurse);
}

bool may_place(const void* context, SlotAddress address, const Stack& stack) noexcept {
    const auto& policy = *static_cast<const Policy*>(context);
    if (address.owner == Owner::top && policy.options.brewing_slot) {
        return policy.options.brewing_slot(address.index, stack.item_id);
    }
    return policy.permits_address(address);
}

bool can_write(const void* context, SlotAddress address, const Stack& before, const Stack& after,
               SlotAddress source) noexcept {
    const auto& policy = *static_cast<const Policy*>(context);
    const auto& options = policy.options;
    if (!policy.permits_address(address) || !policy.permits_address(source) ||
        before.components == Components::unknown || after.components == Components::unknown) {
        return false;
    }
    switch (address.owner) {
        case Owner::none: return false;
        case Owner::player: break;
        case Owner::top: if (!options.allow_top) return false; break;
        case Owner::cursor:
            if (!options.allow_cursor || (before.components != Components::prototype &&
                                          !options.allow_potion_payloads && !options.full_payloads)) return false;
            break;
        case Owner::drop:
            return options.allow_drop && after.components == Components::prototype;
    }
    if (after.empty()) return true;
    if (source.owner != Owner::player && source.owner != Owner::top && source.owner != Owner::cursor) {
        return false;
    }
    if (after.components == Components::prototype || options.allow_potion_payloads ||
        options.full_payloads) return true;
    if (options.allow_top_to_player_patch && source.owner == Owner::top &&
        address.owner == Owner::player) return true;
    return source.owner == address.owner &&
           (address.owner == Owner::player || address.owner == Owner::top);
}

bool crosses_raw_patch(const Policy& policy, const Transaction& transaction) noexcept {
    bool writes_native = transaction.cursor.before != transaction.cursor.after ||
                         !transaction.drop.after.empty();
    bool touches_raw_patch = false;
    for (std::size_t i = 0; i < transaction.change_count; ++i) {
        const Change& change = transaction.changes[i];
        writes_native |= change.address.owner == Owner::top;
        touches_raw_patch |= policy.has_raw_patch(change.address) ||
                             policy.has_raw_patch(change.after_source);
    }
    // A merge keeps the destination's provenance, so inspecting only the native
    // changes' after_source can miss a patched Java stack consumed by the merge.
    return writes_native && (touches_raw_patch ||
                             policy.has_raw_patch(transaction.cursor.after_source) ||
                             policy.has_raw_patch(transaction.drop.after_source));
}

void write_edits(PreparedClick& output) noexcept {
    for (std::size_t i = 0; i < output.transaction.change_count; ++i) {
        const Change& change = output.transaction.changes[i];
        if (change.address.owner != Owner::player) continue;
        const auto offset = static_cast<std::size_t>(change.address.index * kEditStride);
        if (change.after.empty()) {
            output.edits[offset] = kClear;
            continue;
        }
        switch (change.after_source.owner) {
            case Owner::player: output.edits[offset] = kPlayer; break;
            case Owner::top: output.edits[offset] = kTop; break;
            case Owner::cursor: output.edits[offset] = kCursor; break;
            case Owner::none:
            case Owner::drop: break;  // Non-empty edits require a source in can_write.
        }
        output.edits[offset + 1] = change.after_source.index;
        output.edits[offset + 2] = change.after.item_id;
        output.edits[offset + 3] = change.after.count;
        output.edits[offset + 4] =
            std::bit_cast<std::int32_t>(static_cast<std::uint32_t>(change.after.component_identity));
    }
}

}  // namespace

bool prepare_click(const container_slots::Snapshot& native_snapshot, container_slots::Click click,
                   int selected_hotbar, int player_limit, std::span<const std::int32_t> descriptors,
                   const Options& options, PreparedClick& output) noexcept {
    output = {};
    for (int i = 0; i < kPlayerSlots; ++i) output.edits[i * kEditStride] = kKeep;
    output.transaction.outcome = Outcome::rejected;
    output.transaction.rejection = Rejection::invalid_snapshot;
    output.transaction.cursor = {kCursorAddress, native_snapshot.cursor, native_snapshot.cursor,
                                 native_snapshot.cursor.empty() ? SlotAddress{} : kCursorAddress};

    Snapshot snapshot{};
    snapshot.menu = native_snapshot.menu;
    snapshot.top_count = native_snapshot.top_count;
    snapshot.selected_hotbar = selected_hotbar;
    snapshot.repair_consume_right = native_snapshot.repair_consume_right;
    snapshot.cursor = native_snapshot.cursor;
    if ((options.full_payloads && snapshot.menu != MenuKind::smithing &&
         snapshot.menu != MenuKind::enchanting && snapshot.menu != MenuKind::anvil &&
         snapshot.menu != MenuKind::grindstone && snapshot.menu != MenuKind::chest &&
         snapshot.menu != MenuKind::hopper && snapshot.menu != MenuKind::dispenser &&
         snapshot.menu != MenuKind::merchant && snapshot.menu != MenuKind::beacon &&
         snapshot.menu != MenuKind::inventory && snapshot.menu != MenuKind::crafting) ||
        (snapshot.menu == MenuKind::brewing && !options.brewing_slot) ||
        descriptors.size() != kDescriptorInts || snapshot.top_count < 0 ||
        snapshot.top_count > kMaxTopSlots || selected_hotbar < 0 || selected_hotbar >= 9 ||
        player_limit <= 0 || options.top_limit <= 0) {
        return false;
    }
    Policy policy{options};
    if (!read_player(descriptors, snapshot, policy)) return false;

    NativeIdentities identities;
    if (snapshot.menu==MenuKind::furnace) classify_furnace(options,snapshot.cursor);
    identities.encode(snapshot.cursor);
    for (int i = 0; i < snapshot.top_count; ++i) {
        snapshot.top[i] = native_snapshot.top[i];
        if (snapshot.menu==MenuKind::furnace) classify_furnace(options,snapshot.top[i]);
        identities.encode(snapshot.top[i]);
    }
    const Rules rules{player_limit, options.top_limit, &policy, may_take, may_place, nullptr,
                      can_write, options.creative};
    const Transaction planned = plan_click(snapshot, rules, click);
    if (planned.outcome == Outcome::rejected) {
        output.transaction.rejection = planned.rejection;
        return false;
    }
    if (crosses_raw_patch(policy, planned)) {
        output.transaction.rejection = Rejection::unavailable_write;
        return false;
    }
    output.transaction = planned;
    for (std::size_t i = 0; i < output.transaction.change_count; ++i) {
        identities.decode(output.transaction.changes[i]);
    }
    identities.decode(output.transaction.cursor);
    identities.decode(output.transaction.drop);
    write_edits(output);
    return true;
}

}  // namespace mc::net::container_transaction
