#pragma once

#include <cmath>
#include <cstdint>

#include "collision_ray.h"
#include "store.h"

namespace mc::combat {

// Trace the finite body-to-body segment through loaded voxels. Working from
// authoritative foot coordinates keeps the reach test stable while jumping.
inline bool melee_in_reach(const mc_chunk_store* store, double ax, double ay, double az,
                           double bx, double by, double bz, double max_distance_sq) noexcept {
    const double dx = bx - ax, dy = by - ay, dz = bz - az;
    if (!(dx * dx + dy * dy + dz * dz <= max_distance_sq)) return false;
    if (!store) return true; // No block model in the standalone entity-pool harness.
    if (!(std::abs(ax) <= 30000000.0 && std::abs(az) <= 30000000.0 &&
          std::abs(bx) <= 30000000.0 && std::abs(bz) <= 30000000.0 &&
          std::abs(ay) <= 20000000.0 && std::abs(by) <= 20000000.0)) return false;
    const int from_x = static_cast<int>(std::floor(ax)) >> 4;
    const int from_z = static_cast<int>(std::floor(az)) >> 4;
    const int to_x = static_cast<int>(std::floor(bx)) >> 4;
    const int to_z = static_cast<int>(std::floor(bz)) >> 4;
    if (!mc_store_chunk_is_loaded(store, from_x, from_z)) return false;
    if ((from_x != to_x || from_z != to_z) && !mc_store_chunk_is_loaded(store, to_x, to_z)) return false;

    const collision::Ray ray(ax, ay + 1.25, az, bx, by + 1.25, bz);
    return ray.clear(24, [&](int x, int y, int z) {
        const int cx = x >> 4, cz = z >> 4;
        if ((cx != from_x || cz != from_z) && (cx != to_x || cz != to_z)) {
            // The epsilon extension can touch the next chunk at t == 0 or 1.
            if ((cx < from_x && cx < to_x) || (cx > from_x && cx > to_x) ||
                (cz < from_z && cz < to_z) || (cz > from_z && cz > to_z)) return true;
            if (!mc_store_chunk_is_loaded(store, cx, cz)) return false;
        }
        return ray.clip(mc_store_get(store, x, y, z), x, y, z) == 1;
    });
}

} // namespace mc::combat
