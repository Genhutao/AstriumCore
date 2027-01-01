#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include "mcchajian/registry/api.h"
#include "collision_ray.h"
#include "mob_collision.h"

namespace mc::mobs::ghast {

// Only ghasts need a floating goal and a half-completed shot. Velocity and
// the post-shot delay live on State and survive a save. A pending target is
// a session-local player entity ID, so a reload must reacquire it.
struct Flight {
    double x = 0, y = 0, z = 0;
    int steer_in = -1;
    int charge = 0;
    bool charging() const noexcept { return charge > 10; }

    // Server GhastShootFireballGoal: charge for 20 visible ticks, then
    // advance from -40. Cover unwinds positive charge, never primes a shot.
    bool shoot(State& mob, bool acquired, bool seen) noexcept {
        if (!acquired) charge = 0;
        if (!seen) {
            if (charge > 0) --charge;
            return false;
        }
        if (mob.attack_cooldown) {
            --mob.attack_cooldown;
            return false;
        }
        if (++charge < 20) return false;
        charge = 0;
        mob.attack_cooldown = 40;
        return true;
    }
};

// A 4x4 hitbox centred on the half block cuts through five columns. Require
// two rows below it for the initial hover and reject fluids in every cell,
// including adjacent chunks. Never wake a chunk while sampling a spawn.
inline bool clearance(const mc_chunk_store* store, int x, int y, int z) {
    if (y < 1 || y + 5 > 126) return false;
    for (int cz = (z - 2) >> 4; cz <= (z + 2) >> 4; ++cz) {
        for (int cx = (x - 2) >> 4; cx <= (x + 2) >> 4; ++cx) {
            if (!mc_store_chunk_is_loaded(store, cx, cz)) return false;
            const int lo_x = (std::max)(x - 2, cx * 16);
            const int hi_x = (std::min)(x + 2, cx * 16 + 15);
            const int lo_z = (std::max)(z - 2, cz * 16);
            const int hi_z = (std::min)(z + 2, cz * 16 + 15);
            for (int bx = lo_x; bx <= hi_x; ++bx) {
                for (int bz = lo_z; bz <= hi_z; ++bz) {
                    for (int by = y; by < y + 6; ++by) {
                        const auto state = mc_store_get(store, bx, by, bz);
                        if (!state) continue;
                        if (state >= mc_reg_state_count()) return false;
                        const auto* name = mc_reg_block_name(mc_reg_block_of_state(state));
                        if (!name || (std::strcmp(name, "cave_air") && std::strcmp(name, "void_air") &&
                                      std::strcmp(name, "air"))) return false;
                    }
                }
            }
        }
    }
    return true;
}

inline constexpr double range_sq = 64. * 64.;
inline constexpr double eye = 2.6;

// 64 blocks diagonally can traverse over a hundred voxel boundaries. A
// melee ray's 24-cell budget would silently blind the ghast at long range.
inline bool sight(const mc_chunk_store* store, const State& mob, double x, double y, double z,
                  double target_eye, double source_eye = eye) noexcept {
    if (!(target_eye > 0 && target_eye <= 4)) return false;
    const collision::Ray ray(mob.x, mob.y + source_eye, mob.z, x, y + target_eye, z);
    int cx = static_cast<int>(std::floor(mob.x)) >> 4;
    int cz = static_cast<int>(std::floor(mob.z)) >> 4;
    if (!mc_store_chunk_is_loaded(store, cx, cz)) return false;
    return ray.clear(128, [&](int bx, int by, int bz) {
        if (cx != (bx >> 4) || cz != (bz >> 4)) {
            cx = bx >> 4;
            cz = bz >> 4;
            if (!mc_store_chunk_is_loaded(store, cx, cz)) return false;
        }
        return ray.clip(mc_store_get(store, bx, by, bz), bx, by, bz) == 1.;
    });
}

// Gravity-free motion with a 0.1-block impulse every 2..6 ticks. Sweep the
// actual 4x4 box against the same generated voxel shapes as ground mobs.
// Unloaded chunks behave like walls. Knockback feeds into the same sweep.
template<class Random>
inline void move(const mc_chunk_store* store, int dimension, State& mob, Flight& f, Random&& random) {
    const double lower = dimension == 0 ? -64. : 0.;
    const double upper = dimension == 1 ? 124. : dimension == 2 ? 252. : 316.;
    double dx = f.x - mob.x, dy = f.y - mob.y, dz = f.z - mob.z;
    double d2 = dx * dx + dy * dy + dz * dz;
    if (d2 < 1 || d2 > 3600 || f.steer_in < 0) {
        f.x = mob.x + random() * 32. - 16.;
        f.y = std::clamp(mob.y + random() * 16. - 8., lower, upper);
        f.z = mob.z + random() * 32. - 16.;
        dx = f.x - mob.x;
        dy = f.y - mob.y;
        dz = f.z - mob.z;
        d2 = dx * dx + dy * dy + dz * dz;
        f.steer_in = 0;
    }
    if (f.steer_in-- <= 0) {
        f.steer_in = 1 + static_cast<int>(random() * 5.);
        if (d2 > 1e-8) {
            const double acceleration = .1 / std::sqrt(d2);
            mob.vx += dx * acceleration;
            mob.vy += dy * acceleration;
            mob.vz += dz * acceleration;
        }
    }
    // Never accept an unbounded sweep from a velocity supplied by a plugin.
    double vx = std::clamp(mob.vx, -4., 4.);
    double vy = std::clamp(mob.vy, -4., 4.);
    double vz = std::clamp(mob.vz, -4., 4.);
    if (mob.y >= lower && mob.y <= upper) vy = std::clamp(vy, lower - mob.y, upper - mob.y);
    const double old_x = vx, old_y = vy, old_z = vz;
    collision::Box body{mob.x - 2., mob.y, mob.z - 2., mob.x + 2., mob.y + 4., mob.z + 2.};
    const collision::Box area{body.x0 + (std::min)(0., vx), body.y0 + (std::min)(0., vy),
                              body.z0 + (std::min)(0., vz), body.x1 + (std::max)(0., vx),
                              body.y1 + (std::max)(0., vy), body.z1 + (std::max)(0., vz)};
    const motion::Obstacles blocked(store, area);
    vy = blocked.advance<motion::Axis::y>(body, vy);
    blocked.slide(body, vx, vz);
    mob.x += vx;
    mob.y += vy;
    mob.z += vz;
    const bool hit_x = motion::changed(vx, old_x);
    const bool hit_y = motion::changed(vy, old_y);
    const bool hit_z = motion::changed(vz, old_z);
    if (hit_x || hit_y || hit_z) f.steer_in = -1;
    mob.vx = hit_x ? 0. : vx * .91;
    mob.vy = hit_y ? 0. : vy * .91;
    mob.vz = hit_z ? 0. : vz * .91;
    mob.on_ground = false;
}

} // namespace mc::mobs::ghast
