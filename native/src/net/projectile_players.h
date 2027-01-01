#pragma once

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <vector>
#include "../world/projectiles.h"

namespace mc::projectiles {

// Tick-local indexes only hold values and slot ordinals. The caller pins the
// slot array and rechecks the live session, position and visibility before use.
class PlayerIndex {
public:
    using Index = std::size_t;
    static constexpr Index none = static_cast<Index>(-1);
    struct Position { double x, z; int dimension; };

    template<class ReadUuid>
    void begin_tick(Index players, Index projectiles, ReadUuid&& read) {
        count_ = players;
        sample_ = projectiles >= 6 && players > 0;
        grid_ = players >= 24 && projectiles >= 48;
        sampled_ = false;
        owners_.clear();
        if (players < 12 || projectiles < 12) return;
        for (Index i = 0; i < players; ++i) {
            const auto* uuid = read(i);
            if (!uuid) continue;
            Owner entry{{}, i};
            std::memcpy(entry.uuid.data(), uuid, entry.uuid.size());
            owners_.push_back(entry);
        }
        std::sort(owners_.begin(), owners_.end(), [](const Owner& a, const Owner& b) {
            return a.uuid != b.uuid ? a.uuid < b.uuid : a.index < b.index;
        });
    }

    template<class Match>
    Index owner(const Uuid& uuid, Match&& match) const {
        if (owners_.empty()) {
            for (Index i = 0; i < count_; ++i) if (match(i)) return i;
            return none;
        }
        auto it = std::lower_bound(owners_.begin(), owners_.end(), uuid,
            [](const Owner& entry, const Uuid& id) { return entry.uuid < id; });
        for (; it != owners_.end() && it->uuid == uuid; ++it) {
            if (match(it->index)) return it->index;
        }
        return none;
    }

    // Small volleys keep the original direct scan. With many arrows, take one
    // position sample per player on the first eligible pickup of this tick.
    // The 2-block halo encloses the 1.45 pickup radius, including chunk seams.
    template<class ReadPosition, class Visit>
    void pickup(int dimension, double x, double z, ReadPosition&& read, Visit&& visit) {
        if (!sample_) {
            for (Index i = 0; i < count_; ++i) if (visit(i)) return;
            return;
        }
        if (!sampled_) build(read);
        const auto check = [&](Index index) {
            const auto& pos = positions_[index];
            return dimension == pos.dimension && std::abs(pos.x - x) <= halo &&
                   std::abs(pos.z - z) <= halo && visit(index);
        };
        if (!grid_) {
            for (Index i = 0; i < count_; ++i) if (check(i)) return;
            return;
        }
        const auto key = cell(dimension, chunk(x), chunk(z));
        auto it = std::lower_bound(cells_.begin(), cells_.end(), key,
            [](const Cell& entry, std::uint64_t wanted) { return entry.key < wanted; });
        for (; it != cells_.end() && it->key == key; ++it) if (check(it->index)) return;
    }

private:
    static constexpr double halo = 2.;
    struct Owner { Uuid uuid; Index index; };
    struct Cell { std::uint64_t key; Index index; };
    Index count_{};
    bool sample_{}, grid_{}, sampled_{};
    std::vector<Owner> owners_;
    std::vector<Position> positions_;
    std::vector<Cell> cells_;

    static int chunk(double coordinate) noexcept {
        return static_cast<int>(std::floor(coordinate)) >> 4;
    }
    static std::uint64_t cell(int dimension, int x, int z) noexcept {
        constexpr std::uint64_t mask = 0x0fff'ffff;
        return static_cast<std::uint64_t>(dimension) << 56 |
               (static_cast<std::uint64_t>(x) & mask) << 28 | (static_cast<std::uint64_t>(z) & mask);
    }

    template<class ReadPosition>
    void build(ReadPosition& read) {
        positions_.resize(count_);
        cells_.clear();
        for (Index i = 0; i < count_; ++i) {
            auto& pos = positions_[i];
            pos = read(i);
            if (!grid_ || pos.dimension < 0) continue;
            const int max_x = chunk(pos.x + halo), max_z = chunk(pos.z + halo);
            for (int cx = chunk(pos.x - halo); cx <= max_x; ++cx) {
                for (int cz = chunk(pos.z - halo); cz <= max_z; ++cz) {
                    cells_.push_back({cell(pos.dimension, cx, cz), i});
                }
            }
        }
        // Preserve connection order even when two players overlap the same
        // arrow and a plugin rejects the first candidate.
        std::sort(cells_.begin(), cells_.end(), [](const Cell& a, const Cell& b) {
            return a.key != b.key ? a.key < b.key : a.index < b.index;
        });
        sampled_ = true;
    }
};
} // namespace mc::projectiles
