#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>

#include "collision_ray.h"
#include "store.h"
#include "mob_types.h"
#include "../../gen/mob_eye_heights.gen.h"

namespace mc::combat {

// Physical line of sight for mob attacks. The vertical distance test uses the
// feet while ray endpoints use the actual eyes. The default arguments retain
// the old centreline query used by the isolated geometry harness.
inline double mob_eye_height(const mc_mob_type_def& type) noexcept {
    constexpr auto count = sizeof(mobs::eye_heights) / sizeof(float);
    if (static_cast<unsigned>(type.id) < count) return mobs::eye_heights[type.id];
    // Runtime entity registrations carry only a bounding box.
    return (type.height > 0 && std::isfinite(type.height)) ? type.height * .85 : 1.62;
}

inline bool melee_in_reach(const mc_chunk_store* store, double ax, double ay, double az,
                           double bx, double by, double bz, double max_distance_sq,
                           double source_eye = 1.25, double target_eye = 1.25) noexcept {
    const double dx = bx - ax, dy = by - ay, dz = bz - az;
    if (!(dx * dx + dy * dy + dz * dz <= max_distance_sq)) return false;
    if (!(source_eye >= 0 && source_eye <= 20000000 &&
          target_eye >= 0 && target_eye <= 20000000)) return false;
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

    const collision::Ray ray(ax, ay + source_eye, az, bx, by + target_eye, bz);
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

// Interact packets identify the entity, not a point of impact. Check the
// player's eye against the closest point of the target's current bounding
// box. A short mob below cover must not be treated as a player-sized target.
inline bool player_melee_in_reach(const mc_chunk_store* store,
        double ax, double ay, double az, double eye,
        double bx, double by, double bz, double width, double height,
        double max_distance_sq) noexcept {
    if (!(width > 0 && height > 0 && std::isfinite(width) && std::isfinite(height) &&
          std::abs(ax) <= 30000000 && std::abs(az) <= 30000000 && std::abs(ay) <= 20000000 &&
          eye >= 0 && eye <= 20000000 && std::abs(bx) <= 30000000 &&
          std::abs(bz) <= 30000000 && std::abs(by) <= 20000000)) return false;
    const double r = width * 0.5, y = ay + eye;
    const double x1 = std::clamp(ax, bx - r, bx + r);
    const double y1 = std::clamp(y, by, by + height);
    const double z1 = std::clamp(az, bz - r, bz + r);
    // A wide box can overlap a loaded chunk while its owner is in a sleeping
    // chunk. Validate the owner as well as the contact point and the ray.
    if (store && ((static_cast<int>(std::floor(bx)) >> 4) != (static_cast<int>(std::floor(x1)) >> 4) ||
                  (static_cast<int>(std::floor(bz)) >> 4) != (static_cast<int>(std::floor(z1)) >> 4)) &&
        !mc_store_chunk_is_loaded(store, static_cast<int>(std::floor(bx)) >> 4,
                                  static_cast<int>(std::floor(bz)) >> 4)) return false;
    return melee_in_reach(store, ax, y, az, x1, y1, z1, max_distance_sq, 0, 0);
}

} // namespace mc::combat
