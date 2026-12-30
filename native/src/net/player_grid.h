#pragma once
#include "play_state.h"

#include <algorithm>
#include <array>
#include <cstdint>
#include <vector>

namespace mc::net {

// A render-only copy lets damage, plugin refresh and inventory sync threads
// include the carried stack and 2x2 grid without acquiring a live menu lock.
// Ownership and settlement stay in the connection's crafting transaction.
struct PlayerGridView {
    static constexpr int kSlots = 5;
    std::array<PlayInventoryItem, kSlots> top{};
    std::array<std::vector<std::uint8_t>, kSlots> patches;
    std::vector<std::uint8_t> cursor;

    void append(int entity, WriteBuffer& frame, int state, const PlayInventoryItem* inventory) const {
        static const auto local = [] {
            std::array<std::int32_t, kPlayInventorySyncSlots> result{};
            for (std::size_t menu = 0; menu < result.size(); ++menu)
                result[menu] = itemstack_local_slot_of_menu(static_cast<int>(menu));
            return result;
        }();
        std::array<PlayInventoryItem, kPlayInventorySyncSlots> items;
        std::copy(top.begin(), top.end(), items.begin());
        std::copy(inventory + kSlots, inventory + items.size(), items.begin() + kSlots);
        append_play_stored_window_contents(frame, entity, kPlayInventoryContainerId, state,
                                           items.data(), local.data(), items.size(), patches, cursor);
    }
};

} // namespace mc::net
