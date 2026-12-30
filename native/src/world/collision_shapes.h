#pragma once

#include <algorithm>
#include <cstdint>
#include <limits>
#include "mcchajian/registry/api.h"
#include "../../gen/collision_shapes.gen.h"

namespace mc::collision {

// Mirrors the COLLIDER slice of BlockShapes. The registry includes dynamically
// added states as well. Keep the old solid/air fallback only for those states.
inline index::Shape shape_of(std::uint32_t state) noexcept {
    if (state >= index::states) {
        return index::shapes[(mc_reg_flags(mc_reg_block_of_state(state)) & MC_REG_FLAG_SOLID) ? 1 : 0];
    }
    constexpr unsigned mask = (1U << index::shift) - 1;
    const unsigned base = index::pages[state >> index::shift] << index::shift;
    return index::shapes[index::lookup[base + (state & mask)]];
}

struct Box {
    double x0, y0, z0, x1, y1, z1;
    bool overlaps(double left, double bottom, double front,
                  double right, double top, double back) const noexcept {
        return x1 > left && x0 < right && y1 > bottom && y0 < top && z1 > front && z0 < back;
    }
};

class Bounds {
    index::Shape shape_;
    int x_, y_, z_;
    double dx_ = 0, dz_ = 0;

    static double offset(std::uint64_t bits, double limit) noexcept {
        const double fraction = static_cast<float>(bits & 15) / 15.0f;
        return std::clamp((fraction - 0.5) * 0.5, -limit, limit);
    }

public:
    Bounds(std::uint32_t state, int x, int y, int z) noexcept
        : shape_(shape_of(state)), x_(x), y_(y), z_(z) {
        if (!shape_.offset) return;
        // Java overflows the X product in 32 bits before widening to long.
        // All further arithmetic is modulo 2^64. Only the low 12 bits survive.
        const auto product = static_cast<std::int32_t>(static_cast<std::uint32_t>(x) * 3129871U);
        std::uint64_t seed = static_cast<std::uint64_t>(product) ^ (static_cast<std::uint64_t>(z) * 116129781ULL);
        seed = (seed * seed * 42317861ULL + seed * 11ULL) >> 16;
        dx_ = offset(seed, shape_.offset / 32.0);
        dz_ = offset(seed >> 8, shape_.offset / 32.0);
    }

    bool empty() const noexcept { return !shape_.count; }
    unsigned size() const noexcept { return shape_.count; }

    Box local(unsigned i) const noexcept {
        const auto& b = index::boxes[shape_.first + i];
        return {dx_ + b.x0 / 32.0, b.y0 / 32.0, dz_ + b.z0 / 32.0,
                dx_ + b.x1 / 32.0, b.y1 / 32.0, dz_ + b.z1 / 32.0};
    }

    // Visit world-space boxes. The callback can stop iteration by returning true.
    template<class Visitor>
    bool each(Visitor&& visit) const {
        for (unsigned i = 0; i < size(); ++i) {
            const Box b = local(i);
            if (visit(Box{x_ + b.x0, y_ + b.y0, z_ + b.z0, x_ + b.x1, y_ + b.y1, z_ + b.z1})) return true;
        }
        return false;
    }

    bool overlaps(double x0, double y0, double z0, double x1, double y1, double z1) const noexcept {
        return each([&](const Box& b) { return b.overlaps(x0, y0, z0, x1, y1, z1); });
    }

    double surface(double x0, double z0, double x1, double z1, double ceiling) const noexcept {
        double top = -std::numeric_limits<double>::infinity();
        each([&](const Box& b) {
            if (b.y1 <= ceiling + 1e-7 && b.y1 > top &&
                b.x1 > x0 && b.x0 < x1 && b.z1 > z0 && b.z0 < z1) top = b.y1;
            return false;
        });
        return top;
    }
};

inline Bounds bounds(std::uint32_t state, int x, int y, int z) noexcept {
    return Bounds(state, x, y, z);
}

} // namespace mc::collision
