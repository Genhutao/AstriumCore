// Inclusive horizontal block radius, deterministic ties by (x,z).
#pragma once
#include <algorithm>
#include <cstdint>

namespace mc::worldgen {

class NearestSite {
    const int ox_, oz_, radius_;
    std::int64_t limit_;
    bool found_ = false;
    int x_ = 0, z_ = 0;

    std::int64_t distance(int x, int z) const {
        // Fixed sites may be millions of blocks from the player.
        const auto dx = static_cast<std::int64_t>(x) - ox_;
        const auto dz = static_cast<std::int64_t>(z) - oz_;
        return dx * dx + dz * dz;
    }

public:
    NearestSite(int ox, int oz, int radius)
        : ox_(ox), oz_(oz), radius_(radius),
          limit_(static_cast<std::int64_t>(radius) * radius) {}

    bool in_range(int x, int z) const { return distance(x, z) <= limit_; }

    void consider(int x, int z) {
        const auto d = distance(x, z);
        if (d > limit_ || (found_ && d == limit_ && (x > x_ || (x == x_ && z >= z_)))) return;
        found_ = true;
        limit_ = d;
        x_ = x;
        z_ = z;
    }

    bool result(int* x, int* z) const {
        if (!found_) return false;
        *x = x_;
        *z = z_;
        return true;
    }

    // A point on ring r is at least 16*r-15 blocks from the origin.
    template<class Visit>
    void chunks(Visit visit) {
        const int cx = ox_ >> 4, cz = oz_ >> 4;
        auto check = [&](int x, int z) {
            const int rx = std::clamp(ox_, x * 16, x * 16 + 15);
            const int rz = std::clamp(oz_, z * 16, z * 16 + 15);
            if (in_range(rx, rz)) visit(x, z);
        };
        visit(cx, cz);
        for (int r = 1; r <= (radius_ + 15) / 16; ++r) {
            const std::int64_t min = r * 16 - 15;
            if (min * min > limit_) break;
            for (int k = -r; k <= r; ++k) {
                check(cx + k, cz - r);
                check(cx + k, cz + r);
            }
            for (int k = 1 - r; k < r; ++k) {
                check(cx - r, cz + k);
                check(cx + r, cz + k);
            }
        }
    }

    // One representative point per 4x4 biome cell. Sample at the cell centre,
    // return the closest block in the cell. Prune before sampling any noise.
    template<class Matches>
    void biome_cells(int cx, int cz, Matches matches) {
        for (int dz = 0; dz < 16; dz += 4) {
            const int z = cz * 16 + dz;
            const int rz = std::clamp(oz_, z, z + 3);
            for (int dx = 0; dx < 16; dx += 4) {
                const int x = cx * 16 + dx;
                const int rx = std::clamp(ox_, x, x + 3);
                if (in_range(rx, rz) && matches(x + 2, z + 2)) consider(rx, rz);
            }
        }
    }
};

}  // namespace mc::worldgen
