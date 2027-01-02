#pragma once

#include <algorithm>
#include <atomic>
#include <cmath>
#include <vector>
#include "collision_shapes.h"
#include "mob_types.h"
#include "mob_storage.h"
#include "store.h"

namespace mc::mobs::motion {

using collision::Box;
constexpr double tolerance = 1e-7;

struct Size {
    double radius, height;
    explicit Size(const mc_mob_type_def& def, double scale = 1.) noexcept :
        radius((def.width > 0 ? 0.5 * def.width : 0.3) * scale),
        height((def.height > 0 ? def.height : 1.8) * scale) {}

    Box body(double x, double y, double z) const noexcept {
        return {x - radius, y, z - radius, x + radius, y + height, z + radius};
    }
};

inline bool intersects(const Box& a, const Box& b) noexcept {
    return b.overlaps(a.x0 + tolerance, a.y0 + tolerance, a.z0 + tolerance,
                      a.x1 - tolerance, a.y1 - tolerance, a.z1 - tolerance);
}

enum class Axis { x, y, z };

template<Axis axis>
inline void shift(Box& b, double d) noexcept {
    if constexpr (axis == Axis::x) { b.x0 += d; b.x1 += d; }
    if constexpr (axis == Axis::y) { b.y0 += d; b.y1 += d; }
    if constexpr (axis == Axis::z) { b.z0 += d; b.z1 += d; }
}

inline bool overlap(double a0, double a1, double b0, double b1) noexcept {
    return a0 < b1 - tolerance && a1 > b0 + tolerance;
}

// All travel, stair and jump candidates in a tick share a single block scan.
// Keep the common case allocation-free. Complex voxel shapes never get
// truncated, even for the largest entities in the registry.
class Obstacles {
    static constexpr unsigned inline_count = 24;
    Box local_[inline_count];
    std::vector<Box> many_;
    unsigned size_ = 0;

    void add(const Box& b) {
        if (size_ < inline_count) local_[size_] = b;
        else {
            if (size_ == inline_count) {
                many_.reserve(inline_count * 2);
                many_.insert(many_.end(), local_, local_ + inline_count);
            }
            many_.push_back(b);
        }
        ++size_;
    }

    const Box* data() const noexcept { return size_ <= inline_count ? local_ : many_.data(); }
    static int floor(double v) noexcept { return static_cast<int>(std::floor(v)); }

public:
    Obstacles(const mc_chunk_store* store, const Box& area) {
        // Includes piston heads protruding 1/4 across a face, and 1.5-high
        // fences/walls. The generator verifies these bounds over every state.
        const int x0 = floor(area.x0 - .25), x1 = floor(area.x1 + .25);
        const int z0 = floor(area.z0 - .25), z1 = floor(area.z1 + .25);
        const int y0 = (std::max)(-64, floor(area.y0 - .5));
        const int y1 = (std::min)(319, floor(area.y1 + .25));
        for (int cz = z0 >> 4; cz <= (z1 >> 4); ++cz) {
            for (int cx = x0 >> 4; cx <= (x1 >> 4); ++cx) {
                const int ax = cx * 16, az = cz * 16;
                if (!mc_store_chunk_is_loaded(store, cx, cz)) {
                    const Box edge{double(ax), area.y0 - 1, double(az),
                                   double(ax + 16), area.y1 + 1, double(az + 16)};
                    if (intersects(area, edge)) add(edge);
                    continue;
                }
                const int first_x = (std::max)(x0, ax), last_x = (std::min)(x1, ax + 15);
                const int first_z = (std::max)(z0, az), last_z = (std::min)(z1, az + 15);
                for (int section = (y0 + 64) >> 4; section <= (y1 + 64) >> 4; ++section) {
                    const auto* cells = mc_store_section_ptr(store, cx, cz, section);
                    if (!cells) continue;
                    const int bottom = section * 16 - 64;
                    const int first = (std::max)(y0, bottom), last = (std::min)(y1, bottom + 15);
                    for (int y = first; y <= last; ++y) {
                        for (int z = first_z; z <= last_z; ++z) {
                            const auto* row = cells + ((y - bottom) * 16 + z - az) * 16;
                            for (int x = first_x; x <= last_x; ++x) {
                                const auto state = std::atomic_ref<const std::uint16_t>(row[x - ax])
                                                       .load(std::memory_order_relaxed);
                                if (!state) continue;
                                collision::bounds(state, x, y, z).each([&](const Box& box) {
                                    if (intersects(area, box)) add(box);
                                    return false;
                                });
                            }
                        }
                    }
                }
            }
        }
    }

    // Is there a reachable floor along this one-cell horizontal transition?
    // Test the entire body at the higher elevation, then its vertical travel.
    bool landing(const Box& start, double dx, double dz, double& result) const noexcept {
        Box target = start;
        shift<Axis::x>(target, dx);
        shift<Axis::z>(target, dz);
        double floor_y = -std::numeric_limits<double>::infinity();
        const Box* boxes = data();
        for (unsigned i = 0; i < size_; ++i) {
            const auto& b = boxes[i];
            if (b.y1 > start.y0 + 1 + tolerance || b.y1 <= floor_y) continue;
            if (overlap(target.x0, target.x1, b.x0, b.x1) &&
                overlap(target.z0, target.z1, b.z0, b.z1)) floor_y = b.y1;
        }
        if (floor_y < start.y0 - 3 - tolerance) return false;
        const double rise = floor_y - start.y0;
        const double high = (std::max)(rise, 0.);
        const Box passage{(std::min)(start.x0, target.x0), start.y0 + high, (std::min)(start.z0, target.z0),
                          (std::max)(start.x1, target.x1), start.y1 + high, (std::max)(start.z1, target.z1)};
        Box shaft = rise < 0 ? target : start;
        shaft.y0 = (std::min)(floor_y, start.y0);
        shaft.y1 = passage.y1;
        for (unsigned i = 0; i < size_; ++i) {
            if (intersects(passage, boxes[i]) || (std::abs(rise) > tolerance &&
                intersects(shaft, boxes[i]))) return false;
        }
        result = floor_y;
        return true;
    }

    bool empty() const noexcept { return size_ == 0; }

    template<Axis axis>
    double clip(const Box& body, double d) const noexcept {
        if (std::abs(d) < tolerance) return 0;
        const Box* boxes = data();
        for (unsigned i = 0; i < size_; ++i) {
            const auto& b = boxes[i];
            if constexpr (axis != Axis::x)
                if (!overlap(body.x0, body.x1, b.x0, b.x1)) continue;
            if constexpr (axis != Axis::z)
                if (!overlap(body.z0, body.z1, b.z0, b.z1)) continue;
            if constexpr (axis != Axis::y)
                if (!overlap(body.y0, body.y1, b.y0, b.y1)) continue;
            double gap;
            if constexpr (axis == Axis::x) gap = d > 0 ? b.x0 - body.x1 : body.x0 - b.x1;
            if constexpr (axis == Axis::y) gap = d > 0 ? b.y0 - body.y1 : body.y0 - b.y1;
            if constexpr (axis == Axis::z) gap = d > 0 ? b.z0 - body.z1 : body.z0 - b.z1;
            if (gap < -tolerance || gap >= std::abs(d)) continue;
            if (gap < tolerance) return 0;
            d = std::copysign(gap, d);
        }
        return d;
    }

    template<Axis axis>
    double advance(Box& body, double d) const noexcept {
        const double step = clip<axis>(body, d);
        shift<axis>(body, step);
        return step;
    }

    void slide(Box& b, double& dx, double& dz) const noexcept {
        const bool z_first = std::abs(dz) > std::abs(dx);
        if (z_first) dz = advance<Axis::z>(b, dz);
        dx = advance<Axis::x>(b, dx);
        if (!z_first) dz = advance<Axis::z>(b, dz);
    }
};

inline double length_sq(double x, double z) noexcept { return x * x + z * z; }
inline bool changed(double a, double b) noexcept { return std::abs(a - b) > tolerance; }

// Returns false when a wandering mob should choose a new heading.
template <bool Effects = false>
inline bool move(const mc_chunk_store* store, Size size, State& mob, double dx, double dz,
                 int jump_level = 0, bool slow_fall = false, int levitation = 0) {
    // Avoid an unbounded broad phase for malformed mod registrations.
    if (!(size.radius <= 16 && size.height <= 32)) return false;
    const double vx = std::clamp(mob.vx, -3.2, 3.2);
    const double vz = std::clamp(mob.vz, -3.2, 3.2);
    // A large plugin amplifier must not produce an unbounded collision sweep.
    const double jump = Effects ? (std::min)(3.2, .42 + .1 * jump_level) : .42;
    double dy = mob.vy == 0 ? (Effects && slow_fall ? -.0098 : -.0784) : std::clamp(mob.vy, -1.2, jump);
    if constexpr (Effects) {
        if (levitation) dy = std::clamp(mob.vy + (.05 * levitation - mob.vy) * .2, -1.2, 3.2);
    }
    const bool walking = length_sq(dx, dz) > tolerance * tolerance;
    const bool climb = walking && mob.on_ground && dy <= 0;
    Box body = size.body(mob.x, mob.y, mob.z);
    const Box area{body.x0 + (std::min)(vx, 0.0) + (std::min)(dx, 0.0),
                   body.y0 + (std::min)(dy, 0.0),
                   body.z0 + (std::min)(vz, 0.0) + (std::min)(dz, 0.0),
                   body.x1 + (std::max)(vx, 0.0) + (std::max)(dx, 0.0),
                   body.y1 + (climb ? (std::max)(1.0,jump) : (std::max)(dy, 0.0)),
                   body.z1 + (std::max)(vz, 0.0) + (std::max)(dz, 0.0)};
    const Obstacles obstacles(store, area);
    double ix = vx, iz = vz;
    obstacles.slide(body, ix, iz);
    const double drag = mob.on_ground ? .546 : .91;
    mob.vx = changed(ix, vx) || std::abs(vx) < .003 ? 0 : vx * drag;
    mob.vz = changed(iz, vz) || std::abs(vz) < .003 ? 0 : vz * drag;

    bool jumped = false;
    double walk_x = dx, walk_z = dz;
    if (walking) {
        const Box start = body;
        obstacles.slide(body, walk_x, walk_z);
        if (climb && (changed(dx, walk_x) || changed(dz, walk_z)) &&
            !changed(obstacles.clip<Axis::y>(start, -.001), 0.0)) {
            // Walk up a low step only if this increases actual horizontal
            // progress. A full block requires a jump, never a vertical warp.
            for (const double height : {.6, 1.0}) {
                Box raised = start;
                const double up = obstacles.advance<Axis::y>(raised, height);
                if (up <= tolerance) break;
                double sx = dx, sz = dz;
                obstacles.slide(raised, sx, sz);
                if (length_sq(sx, sz) <= length_sq(walk_x, walk_z) + tolerance * tolerance) continue;
                const double down = obstacles.advance<Axis::y>(raised, -up);
                if (up + down <= tolerance) continue;
                if (up + down <= .6 + tolerance) {
                    body = raised;
                    walk_x = sx;
                    walk_z = sz;
                } else {
                    jumped = true;
                    dy = jump;
                }
                break;
            }
        }
    }
    const double vertical = obstacles.advance<Axis::y>(body, dy);
    const bool collision = changed(vertical, dy);
    mob.on_ground = dy < 0 && collision;
    const double gravity = !Effects ? .08 : levitation ? 0. : slow_fall && dy <= 0 ? .01 : .08;
    mob.vy = collision ? 0 : (std::max)(-1.2, (dy - gravity) * .98);
    mob.x += ix + walk_x;
    mob.y = body.y0;
    mob.z += iz + walk_z;
    return !walking || jumped || length_sq(walk_x, walk_z) > tolerance * tolerance;
}

} // namespace mc::mobs::motion
