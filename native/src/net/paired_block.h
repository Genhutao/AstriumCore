#pragma once

#include <cstdint>
#include <mutex>

#include "play_state.h"
#include "store.h"
#include "../world/worldsave.h"

namespace mc::net {

// Only plain blocks with no block-entity payloads. The caller publishes committed changes
// to tracking clients and schedules any light updates after releasing the write lock.
struct PairedBlock {
    int x, y, z, other_x, other_y, other_z;
    std::uint32_t before, after, other_before, other_after;
    int dimension;

    bool loaded(const mc_chunk_store* store) const {
        const int low = dimension == 0 ? -64 : 0;
        const int high = dimension == 0 ? 320 : 256;
        return store && dimension >= 0 && dimension <= 2 && mc_store_dimension(store) == dimension &&
               y >= low && y < high && other_y >= low && other_y < high &&
               (x != other_x || y != other_y || z != other_z) &&
               mc_store_chunk_is_loaded(store, x >> 4, z >> 4) &&
               mc_store_chunk_is_loaded(store, other_x >> 4, other_z >> 4);
    }

    bool matches(const mc_chunk_store* store) const {
        return loaded(store) && mc_store_get(store, x, y, z) == before &&
               mc_store_get(store, other_x, other_y, other_z) == other_before;
    }

    // Both clients and saves use the same write mutex. The item is still in
    // the player's inventory while this runs. No delayed refund or rollback
    // can touch a later placement in either of the two cells.
    bool commit(mc_chunk_store* store) const {
        std::lock_guard<std::mutex> guard(play_store_write_mutex());
        return commit_locked(store);
    }

    // Used when other halves of displaced plants belong to this same write.
    bool commit_locked(mc_chunk_store* store) const {
        if (!matches(store)) return false;
        if (before == after && other_before == other_after) return true;
        if (before != after &&
            !mc::store_detail::compare_exchange(store, x, y, z, before, after)) return false;
        if (other_before != other_after &&
            !mc::store_detail::compare_exchange(store, other_x, other_y, other_z, other_before, other_after)) {
            // If an external writer touched the first block, preserve that writer's edit.
            if (before != after) (void)mc::store_detail::compare_exchange(store, x, y, z, after, before);
            return false;
        }
        if (before != after) (void)mc_world_dirty_mark_block_dim(dimension, x, y, z);
        if (other_before != other_after) {
            (void)mc_world_dirty_mark_block_dim(dimension, other_x, other_y, other_z);
        }
        return true;
    }
};

}  // namespace mc::net
