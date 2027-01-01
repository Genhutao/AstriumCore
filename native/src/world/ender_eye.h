#pragma once

#include <cmath>

namespace mc::ender_eye {

// Protocol 774 EyeOfEnder. The host owns the wire ID, visibility, the held
// stack and the terminal item/effect. No simulation state is shared by eyes.
inline constexpr int kLifetime = 81;
struct Flight {
    double x = 0, y = 0, z = 0;
    double vx = 0, vy = 0, vz = 0;
    double tx = 0, ty = 0, tz = 0;
    float yaw = 0, pitch = 0;
    int life = -1;
    bool survives = false;
};

enum class Result { flying, drop, shatter, invalid };

namespace detail {
inline bool location(double x, double y, double z) noexcept {
    return std::abs(x) <= 30000000. && std::abs(z) <= 30000000. && std::abs(y) <= 2048.;
}
inline bool bounded(const Flight& f) noexcept {
    const double dx = f.tx-f.x, dz = f.tz-f.z;
    return location(f.x,f.y,f.z) && location(f.tx,f.ty,f.tz) &&
           dx*dx+dz*dz <= 144.000001 && // account for rounding at the world border
           std::abs(f.vx) <= 16 && std::abs(f.vy) <= 16 && std::abs(f.vz) <= 16 &&
           std::isfinite(f.yaw) && std::isfinite(f.pitch);
}
} // namespace detail

// True only for live eyes. Calling step again after a terminal result cannot
// return a second item or replay a break effect.
inline bool valid(const Flight& f) noexcept {
    return f.life >= 0 && f.life < kLifetime && detail::bounded(f);
}

// x/y/z are the launch point at half player height. The nearest stronghold
// is a block's lower corner. Draw roll once, uniformly from [0,4].
inline bool launch(Flight& out, double x, double y, double z,
                   int target_x, int target_y, int target_z, int roll) noexcept {
    if (roll < 0 || roll > 4 || !detail::location(x,y,z) ||
        !detail::location(target_x,target_y,target_z)) return false;
    Flight next;
    next.x = x;
    next.y = y;
    next.z = z;
    next.life = 0;
    next.survives = roll > 0;
    const double dx = target_x-x, dz = target_z-z;
    const double distance = std::sqrt(dx*dx+dz*dz);
    if (distance > 12.) {
        next.tx = x + dx/distance*12.;
        next.ty = y+8.;
        next.tz = z + dz/distance*12.;
    } else {
        next.tx = target_x;
        next.ty = target_y;
        next.tz = target_z;
    }
    if (!valid(next)) return false;
    out = next;
    return true;
}

inline Result step(Flight& f) noexcept {
    if (!valid(f)) return Result::invalid;
    // tick() advances with the old velocity first. The new velocity is
    // computed relative to that next position, and used on the next tick.
    auto next = f;
    next.x += f.vx;
    next.y += f.vy;
    next.z += f.vz;
    const double dx = f.tx-next.x, dz = f.tz-next.z;
    const double distance = std::sqrt(dx*dx+dz*dz);
    double speed = std::sqrt(f.vx*f.vx+f.vz*f.vz);
    speed += .0025*(distance-speed);
    double vertical = f.vy;
    if (distance < 1.) {
        speed *= .8;
        vertical *= .8;
    }
    // A throw exactly over a structure can have no horizontal component.
    // Preserve vertical guidance without the original zero-length division.
    const double scale = distance > 0. ? speed/distance : 0.;
    next.vx = dx*scale;
    next.vz = dz*scale;
    const double direction = next.y - f.vy < f.ty ? 1. : -1.;
    next.vy = vertical + (direction-vertical)*.015;
    ++next.life;
    if (!detail::bounded(next)) return Result::invalid;
    f = next;
    if (f.life < kLifetime) return Result::flying;
    return f.survives ? Result::drop : Result::shatter;
}

} // namespace mc::ender_eye
