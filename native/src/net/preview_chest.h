#pragma once

#include <algorithm>
#include <array>
#include <bitset>
#include <cstdint>
#include <span>

#include "preview_item.h"

namespace mc::net::preview::chest {

using Contents = std::array<Stack, 27>;
using PlayerSlots = std::span<Stack, 36>;
constexpr unsigned size = 63;

struct Wire {
    int open = -1, click = -1, close = -1;
    int ack = -1, reply = -1, slot = -1;
};

// Generic 9x3. Only protocols with a state ID (since 1.17.1)
// can hold concurrent windows. Older clients take turns in the same
// room. Their transaction numbers are client counters, not revisions.
constexpr Wire wire(std::int32_t protocol) noexcept {
    switch (protocol) {
    case 340: return {0x13, 0x07, 0x08, 0x11, 0x05, 0x16};
    case 393: case 401: case 404: return {0x14, 0x08, 0x09, 0x12, 0x06, 0x17};
    case 477: case 480: case 485: case 490: case 498:
    case 735: case 736: return {0x2e, 0x09, 0x0a, 0x12, 0x07, 0x16};
    case 573: case 575: case 578: return {0x2f, 0x09, 0x0a, 0x13, 0x07, 0x17};
    case 751: case 753: case 754: return {0x2d, 0x09, 0x0a, 0x11, 0x07, 0x15};
    case 755: return {0x2e, 0x08, 0x09, -1, -1, 0x16};
    case 756: case 757: case 758: return {0x2e, 0x08, 0x09};
    case 759: return {0x2b, 0x0a, 0x0b};
    case 760: return {0x2d, 0x0b, 0x0c};
    case 761: return {0x2c, 0x0a, 0x0b};
    case 762: case 763: return {0x30, 0x0b, 0x0c};
    case 764: case 765: return {0x31, 0x0d, 0x0e};
    case 766: case 767: return {0x33, 0x0e, 0x0f};
    case 768: case 769: return {0x35, 0x10, 0x11};
    case 770: return {0x34, 0x10, 0x11};
    case 771: case 772: return {0x34, 0x11, 0x12};
    case 773: case 774: return {0x39, 0x11, 0x12};
    case 775: case 776: return {0x3b, 0x12, 0x13};
    case 777: return {0x3c, 0x12, 0x13};
    case 778: return {0x3d, 0x12, 0x13};
    default: return {};
    }
}

constexpr unsigned player_slot(unsigned cell) {
    // Menu 27..53 = main 9..35, menu 54..62 = hotbar 0..8.
    return cell < 54 ? cell - 18 : cell - 54;
}

struct Selection {
    unsigned source = 0;
    Stack carried{};
    Stack display(unsigned slot, Stack original) const {
        if (slot != source || !carried.count || original.item != carried.item) return original;
        if (original.count <= carried.count) return {};
        return {original.item, static_cast<std::uint8_t>(original.count - carried.count)};
    }
};

// Only ordinary stacks can occur in a room. The server uses predicted
// changes as consistency checks, never as a source of items.
inline bool prediction(Reader& data, std::int32_t protocol, Stack& result) {
    constexpr auto ok = CodecError::none;
    std::int32_t item = 0, count = 0;
    if (protocol <= 401) {
        std::uint16_t kind{}, variant{};
        std::uint8_t amount{}, tag{};
        if (data.read_u16(kind) != ok) return false;
        if (kind == 0xffffU) return true;
        if (data.read_u8(amount) != ok) return false;
        if (protocol == 340 && (kind != 1 || data.read_u16(variant) != ok || variant > 6)) return false;
        if (data.read_u8(tag) != ok || tag != 0) return false;
        item = kind + variant;
        count = amount;
    } else if (protocol >= 766 && protocol < 770) {
        if (data.read_varint(count) != ok) return false;
        if (!count) return true;
        if (data.read_varint(item) != ok) return false;
    } else {
        std::uint8_t present = 0;
        if (data.read_u8(present) != ok || present > 1) return false;
        if (!present) return true;
        if (data.read_varint(item) != ok) return false;
        if (protocol < 766) {
            std::uint8_t amount = 0, tag = 0;
            if (data.read_u8(amount) != ok || data.read_u8(tag) != ok || tag) return false;
            count = amount;
        } else if (data.read_varint(count) != ok) return false;
    }
    if (protocol >= 766) {
        std::int32_t added{}, removed{};
        if (data.read_varint(added) != ok || data.read_varint(removed) != ok || added || removed) return false;
    }
    if (item < 1 || item > 7 || count < 1 || count > 64) return false;
    result = {static_cast<std::uint8_t>(item), static_cast<std::uint8_t>(count)};
    return true;
}

struct Click {
    std::int32_t window{}, state{}, type{};
    std::uint16_t slot{};
    std::uint8_t button{};
    std::bitset<size> changed;
    std::array<Stack, size> predicted{};
    Stack cursor{};
    // 1.12.2..1.16.5 sends an action number and the item's return
    // value from the predicted click. 1.17 sends only the changed cells.
    std::uint16_t transaction{};
    bool numbered = false, exact_changes = false;
    Stack returned{};

    bool read(Reader& data, std::int32_t protocol) {
        constexpr auto ok = CodecError::none;
        if (protocol >= 768) {
            if (data.read_varint(window) != ok) return false;
        } else {
            std::uint8_t id = 0;
            if (data.read_u8(id) != ok) return false;
            window = id;
        }
        std::int32_t count = 0;
        if (protocol >= 756 && (data.read_varint(state) != ok || state < 0 || state > 32767)) return false;
        if (data.read_u16(slot) != ok || data.read_u8(button) != ok) return false;
        if (protocol < 755) {
            if (data.read_u16(transaction) != ok) return false;
            numbered = true;
        }
        if (slot >= size || data.read_varint(type) != ok || type < 0 || type > 2) return false;
        if (numbered) return prediction(data, protocol, returned) && data.empty();
        exact_changes = protocol == 755;
        if (data.read_varint(count) != ok || count < 0 || count > static_cast<int>(size)) return false;
        for (int i = 0; i < count; ++i) {
            std::uint16_t index = 0;
            if (data.read_u16(index) != ok || index >= size || changed[index] ||
                !prediction(data, protocol, predicted[index])) return false;
            changed.set(index);
        }
        return prediction(data, protocol, cursor) && data.empty();
    }
};

inline void transfer(Stack& from, Stack& to, unsigned amount) {
    if (!from.count || (to.item && to.item != from.item)) return;
    const auto moved = std::min({amount, unsigned(from.count), 64U - to.count});
    if (!moved) return;
    to = {from.item, static_cast<std::uint8_t>(to.count + moved)};
    from.count = static_cast<std::uint8_t>(from.count - moved);
    if (!from.count) from = {};
}

// Operate on private copies under the room writer lock. A first pickup
// shows a cursor to its owner only. Both source and destination commit
// together on placement. Closing, disconnecting or losing a race before
// placement discards only that local selection, never the source stack.
inline bool apply(Contents& box, PlayerSlots items, Selection& held, const Click& click) {
    const auto cell = [&](unsigned i) -> Stack& {
        return i < box.size() ? box[i] : items[player_slot(i)];
    };
    if (click.slot >= size) return false;
    auto& clicked = cell(click.slot);
    const auto original = held.display(click.slot, clicked);
    std::array<Stack, size> prior;
    if (click.exact_changes) {
        for (unsigned i = 0; i < size; ++i) prior[i] = held.display(i, cell(i));
    }
    if (click.type == 0 && click.button < 2) {
        if (!held.carried.count) {
            if (!clicked.count) return false;
            held = {click.slot, clicked};
            if (click.button == 1) held.carried.count = static_cast<std::uint8_t>((clicked.count + 1U) / 2);
        } else if (click.slot == held.source) {
            if (click.button == 1 && held.carried.count > 1) --held.carried.count;
            else held = {};
        } else {
            auto& source = cell(held.source);
            if (source.item != held.carried.item || source.count < held.carried.count ||
                (clicked.item && clicked.item != source.item)) return false;
            const auto saved = source.count;
            transfer(source, clicked, click.button == 1 ? 1U : held.carried.count);
            held.carried.count = static_cast<std::uint8_t>(held.carried.count - (saved - source.count));
            if (!held.carried.count) held = {};
        }
    } else if (click.type == 1 && click.button < 2 && !held.carried.count) {
        // Vanilla deposits forward into the box and withdraws backwards
        // into the inventory, merging compatible stacks before empty slots.
        const bool withdraw = click.slot < box.size();
        for (bool combine : {true, false}) {
            const auto length = withdraw ? items.size() : box.size();
            for (unsigned i = 0; i < length && clicked.count; ++i) {
                auto& destination = cell(withdraw ? size - 1U - i : i);
                if ((destination.count != 0) == combine) transfer(clicked, destination, clicked.count);
            }
        }
    } else if (click.type == 2 && click.button < 9 && !held.carried.count) {
        std::swap(clicked, items[click.button]);
    } else return false;
    if (click.numbered) {
        // PICKUP returns the original clicked stack, QUICK_MOVE the
        // transferred stack (or empty if it did not move), SWAP empty.
        const bool returned = click.type == 0 || (click.type == 1 && clicked != original);
        return click.returned == (returned ? original : Stack{});
    }
    if (held.carried != click.cursor) return false;
    for (unsigned i = 0; i < size; ++i) {
        if (!click.changed[i] && !click.exact_changes) continue;
        const auto displayed = held.display(i, cell(i));
        if (click.exact_changes && click.changed[i] != (prior[i] != displayed)) return false;
        if (click.changed[i] && click.predicted[i] != displayed) return false;
    }
    return true;
}

}  // namespace mc::net::preview::chest
