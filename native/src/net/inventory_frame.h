#pragma once

#include "play_state.h"
#include "buffer.h"
#include <bit>
#include <cstdint>
#include <vector>

namespace mc::net::inventory_frame {
inline constexpr int all = -1;
inline constexpr int selected = -2;
inline constexpr std::size_t max_bytes = 2097151 + 17 + kPlayInventoryLocalSlots * 12;

// InventoryFrame.java emits entries in ascending LOCAL order. Menu order is
// used only for a complete image; a single-slot read writes to output[0].
// Output is unpublished scratch space. Discard it on any validation failure.
inline bool decode(const std::vector<std::uint8_t>& bytes, int request,
                   PlayInventoryItem* output, int& held, std::int64_t& revision) {
    if (!output || bytes.size() > max_bytes || request < selected ||
        request >= static_cast<int>(kPlayInventoryLocalSlots)) return false;
    Reader in(bytes);
    std::int64_t ticket, occupied;
    std::uint8_t hotbar;
    constexpr auto ok = CodecError::none;
    if (in.read_i64(ticket) != ok || (request == all ? ticket <= 0 : ticket != 0) ||
        in.read_u8(hotbar) != ok || hotbar >= 9 || in.read_i64(occupied) != ok ||
        occupied < 0 || static_cast<std::uint64_t>(occupied) >> kPlayInventoryLocalSlots) return false;
    const int local = request == selected ? hotbar : request;
    if (local >= 0 && occupied && occupied != (std::int64_t{1} << local)) return false;
    for (auto mask = static_cast<std::uint64_t>(occupied); mask; mask &= mask - 1) {
        int index = request == all ? play_inventory_menu_slot(std::countr_zero(mask)) : 0;
        if (index < 0 || index >= static_cast<int>(kPlayInventorySyncSlots)) return false;
        auto& item = output[index];
        std::int32_t size;
        const std::uint8_t* patch = nullptr;
        if (in.read_i32(item.item_registry_id) != ok || item.item_registry_id <= 0 ||
            in.read_i32(item.count) != ok || item.count <= 0 ||
            in.read_i32(size) != ok || size < 2 || size > 2097151 ||
            in.read_bytes(static_cast<std::size_t>(size), patch) != ok) return false;
        auto& stored = item.components.emplace();
        if (size != 2 || patch[0] != 0 || patch[1] != 0) stored.assign(patch, patch + size);
    }
    if (!in.empty()) return false;
    held = hotbar;
    revision = ticket;
    return true;
}
} // namespace mc::net::inventory_frame
