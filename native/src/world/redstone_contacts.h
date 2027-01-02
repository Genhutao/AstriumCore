#pragma once

#include "../bridge/layout.gen.h"

#include <array>
#include <cmath>
#include <cstdint>
#include <span>

namespace mc::redstone {

// One snapshot per tick. A player's footprint intersects at most two blocks
// on each horizontal axis and one admissible level of sensor blocks.
class Contacts {
public:
    static constexpr int max_players = MC_LAYOUT_ENTITY_POOL_CAPACITY;
    static constexpr unsigned capacity = 4u * max_players;

    struct Cell {
        int x, y, z;
        std::uint16_t next;
        std::uint16_t plates;
        bool low;  // feet intersect an attached wire (the taller box always overlaps)
    };

    void clear() noexcept {
        for (const Cell& c : cells()) heads_[bucket(c.x, c.y, c.z)] = 0;
        used_ = 0;
    }

    void reset(const double* xs, const double* ys, const double* zs, int count) noexcept {
        clear();
        if (!xs || !ys || !zs) return;
        for (int i = 0; i < count && i < max_players; ++i) add(xs[i], ys[i], zs[i]);
    }

    std::span<const Cell> cells() const noexcept { return {cells_.data(), used_}; }

    const Cell* find(int x, int y, int z) const noexcept {
        const auto slot = lookup(heads_[bucket(x, y, z)], x, y, z);
        return slot ? &cells_[slot - 1] : nullptr;
    }

private:
    static constexpr unsigned buckets = 2u * capacity;
    static_assert(capacity <= UINT16_MAX && (buckets & (buckets - 1u)) == 0);
    std::array<std::uint16_t, buckets> heads_{};
    std::array<Cell, capacity> cells_;
    unsigned used_ = 0;

    static unsigned bucket(int x, int y, int z) noexcept {
        const auto h = static_cast<std::uint32_t>(x) * 0x8da6b343u ^
                       static_cast<std::uint32_t>(y) * 0xd8163841u ^
                       static_cast<std::uint32_t>(z) * 0xcb1ab31fu;
        return (h ^ (h >> 16)) & (buckets - 1u);
    }

    std::uint16_t lookup(std::uint16_t slot, int x, int y, int z) const noexcept {
        while (slot) {
            const auto& c = cells_[slot - 1];
            if (c.x == x && c.y == y && c.z == z) return slot;
            slot = c.next;
        }
        return 0;
    }

    Cell& touch(int x, int y, int z) noexcept {
        auto& head = heads_[bucket(x, y, z)];
        if (const auto hit = lookup(head, x, y, z)) return cells_[hit - 1];
        auto& c = cells_[used_++];
        c = {x, y, z, head, 0, false};
        head = static_cast<std::uint16_t>(used_);
        return c;
    }

    void add(double x, double y, double z) noexcept {
        // Reject NaN, infinity and coordinates outside the world before casting.
        constexpr double bound = 30000001.0;
        if (!(std::abs(x) <= bound && std::abs(y) <= bound && std::abs(z) <= bound)) return;
        const auto by = static_cast<int>(std::floor(y + 0.01));
        if (y < by - 0.01 || y >= by + 0.5) return;
        const auto xmax = static_cast<int>(std::floor(x + 0.3));
        const auto zmax = static_cast<int>(std::floor(z + 0.3));
        for (int bx = static_cast<int>(std::floor(x - 0.3)); bx <= xmax; ++bx) {
            if (x <= bx - 0.3 || x >= bx + 1.3) continue;
            for (int bz = static_cast<int>(std::floor(z - 0.3)); bz <= zmax; ++bz) {
                if (z <= bz - 0.3 || z >= bz + 1.3) continue;
                auto& c = touch(bx, by, bz);
                if (y < by + 0.16) c.low = true;
                if (x > bx + 0.5 - 0.7 && x < bx + 0.5 + 0.7 &&
                    z > bz + 0.5 - 0.7 && z < bz + 0.5 + 0.7) ++c.plates;
            }
        }
    }
};

}  // namespace mc::redstone
