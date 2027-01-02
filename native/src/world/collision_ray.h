#pragma once

#include <cmath>
#include "collision_shapes.h"

namespace mc::collision {

struct ContactPlane {
    int face{-1};
    double coordinate{};
};

// Finite collider ray. Match VoxelRay's ordering at corners, its inside
// sample, and its open interval for hits at an endpoint.
class Ray {
    static constexpr double epsilon = 1e-7;
    static constexpr double inside = 0.001;
    double x_, y_, z_, end_x_, end_y_, end_z_, dx_, dy_, dz_;

    struct Axis {
        int cell, step;
        double next, stride;

        Axis(double start, double finish, double delta) noexcept {
            const double a = start - delta * epsilon;
            const double d = (finish + delta * epsilon) - a;
            cell = static_cast<int>(std::floor(a));
            step = (d > 0) - (d < 0);
            stride = step ? step / d : (std::numeric_limits<double>::max)();
            const double fraction = a - cell;
            next = (step > 0 ? 1 - fraction : fraction) * stride;
        }

        void advance() noexcept { cell += step; next += stride; }
    };

    static bool plane(double& best, double t, double u, double v,
                      double u0, double u1, double v0, double v1) noexcept {
        if (0 < t && t < best && u0 - epsilon < u && u < u1 + epsilon &&
            v0 - epsilon < v && v < v1 + epsilon) {
            best = t;
            return true;
        }
        return false;
    }

public:
    Ray(double x, double y, double z, double end_x, double end_y, double end_z) noexcept
        : x_(x), y_(y), z_(z), end_x_(end_x), end_y_(end_y), end_z_(end_z),
          dx_(end_x - x), dy_(end_y - y), dz_(end_z - z) {}

    // Callers check finite world bounds before construction. Fail closed if
    // the segment outgrows the caller's cell budget or a cell is not clear.
    template<class IsClear>
    bool clear(unsigned budget, IsClear&& unobstructed) const {
        if (dx_ == 0 && dy_ == 0 && dz_ == 0) return true;
        Axis x(x_, end_x_, dx_), y(y_, end_y_, dy_), z(z_, end_z_, dz_);
        for (unsigned i = 0; i < budget; ++i) {
            if (!unobstructed(x.cell, y.cell, z.cell)) return false;
            if (x.next > 1 && y.next > 1 && z.next > 1) return true;
            if (z.next <= x.next && z.next <= y.next) z.advance();
            else if (y.next <= x.next) y.advance();
            else x.advance();
        }
        return false;
    }

    // Returns the first contact as a fraction of the segment, or 1 for a miss.
    // A surface contact retains the exact coordinate of its collision
    // plane. Computing origin + velocity*t can round into the adjacent cell.
    double clip(std::uint32_t state, int x, int y, int z, ContactPlane* hit = nullptr) const noexcept {
        if (hit) *hit = {};
        if (!state || dx_ * dx_ + dy_ * dy_ + dz_ * dz_ < epsilon) return 1;
        const auto shape = bounds(state, x, y, z);
        const double nx = x_ + dx_ * inside - x;
        const double ny = y_ + dy_ * inside - y;
        const double nz = z_ + dz_ * inside - z;
        double best = 1;
        for (unsigned i = 0; i < shape.size(); ++i) {
            const Box b = shape.local(i);
            if (nx >= b.x0 && nx < b.x1 && ny >= b.y0 && ny < b.y1 &&
                nz >= b.z0 && nz < b.z1) {
                if (hit) *hit = {}; // Started inside the shape. Do not snap to a surface.
                return inside;
            }
            if (std::abs(dx_) > epsilon) {
                const double boundary = x + (dx_ > 0 ? b.x0 : b.x1);
                const double t = (boundary - x_) / dx_;
                if (plane(best, t, y_ + t * dy_, z_ + t * dz_, y + b.y0, y + b.y1, z + b.z0, z + b.z1) && hit)
                    *hit = {dx_ > 0 ? 4 : 5, boundary};
            }
            if (std::abs(dy_) > epsilon) {
                const double boundary = y + (dy_ > 0 ? b.y0 : b.y1);
                const double t = (boundary - y_) / dy_;
                if (plane(best, t, z_ + t * dz_, x_ + t * dx_, z + b.z0, z + b.z1, x + b.x0, x + b.x1) && hit)
                    *hit = {dy_ > 0 ? 0 : 1, boundary};
            }
            if (std::abs(dz_) > epsilon) {
                const double boundary = z + (dz_ > 0 ? b.z0 : b.z1);
                const double t = (boundary - z_) / dz_;
                if (plane(best, t, x_ + t * dx_, y_ + t * dy_, x + b.x0, x + b.x1, y + b.y0, y + b.y1) && hit)
                    *hit = {dz_ > 0 ? 2 : 3, boundary};
            }
        }
        return best;
    }
};

} // namespace mc::collision
