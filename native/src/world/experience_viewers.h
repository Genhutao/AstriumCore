#pragma once

#include <cmath>
#include <cstddef>
#include <cstdint>
#include <unordered_map>
#include <vector>

namespace mc::experience {

// Host-tick broad phase for XP orbs. Each viewer is inserted in the cells
// intersecting its entire tracking square, in network-slot order. One lookup
// gives candidates for both the smaller attraction radius and visibility.
// Buckets contain indices only, never pointers into a previous tick's players.
class ViewerIndex final {
public:
    struct Candidates {
        const std::size_t* indices;
        std::size_t count;
        std::size_t operator[](std::size_t i) const noexcept { return indices ? indices[i] : i; }
    };

    template <class Viewers>
    void update(const Viewers& viewers, std::size_t orb_count) {
        size_ = viewers.size();
        enabled_ = size_ >= 4 && orb_count >= 16 && size_ * orb_count >= 2048;
        if (!enabled_) return;

        bool changed = size_ != bounds_.size();
        // Dense single-world crowds have almost no pruning opportunity. Keep
        // the straight contiguous scan for them and for small workloads.
        const auto& origin = viewers[0];
        bool dense = true;
        bounds_.resize(size_);
        for (std::size_t i = 0; i < size_; ++i) {
            const auto& viewer = viewers[i];
            const double x = viewer.position.x, z = viewer.position.z;
            if (!valid(viewer.dim, x, z)) {
                enabled_ = false;
                bounds_.clear();
                return;
            }
            dense = dense && viewer.dim == origin.dim && std::abs(x - origin.position.x) <= 32 &&
                    std::abs(z - origin.position.z) <= 32;
            // One block of slack also covers roundoff at cell boundaries.
            const Bounds current{viewer.dim, cell(x - 65), cell(x + 65),
                                  cell(z - 65), cell(z + 65)};
            if (bounds_[i] != current) {
                bounds_[i] = current;
                changed = true;
            }
        }
        if (dense) {
            enabled_ = false;
            if (changed) bounds_.clear();
            return;
        }
        if (!changed) return;
        buckets_.clear();
        buckets_.reserve(size_ * 4);
        for (std::size_t i = 0; i < size_; ++i) {
            const auto& b = bounds_[i];
            for (int x = b.min_x; x <= b.max_x; ++x) {
                for (int z = b.min_z; z <= b.max_z; ++z) {
                    buckets_[key(b.dim, x, z)].push_back(i);
                }
            }
        }
    }

    bool enabled() const noexcept { return enabled_; }

    Candidates query(int dim, double x, double z) const noexcept {
        if (!enabled_ || !valid(dim, x, z)) return {nullptr, size_};
        const auto hit = buckets_.find(key(dim, cell(x), cell(z)));
        if (hit == buckets_.end()) return {nullptr, 0};
        const auto& indices = hit->second;
        return {indices.size() == size_ ? nullptr : indices.data(), indices.size()};
    }

private:
    struct Bounds {
        int dim, min_x, max_x, min_z, max_z;
        bool operator==(const Bounds&) const = default;
    };
    std::vector<Bounds> bounds_;
    std::unordered_map<std::uint64_t, std::vector<std::size_t>> buckets_;
    std::size_t size_ = 0;
    bool enabled_ = false;

    static bool valid(int dim, double x, double z) noexcept {
        return dim >= 0 && dim <= 2 && std::abs(x) <= 32000000 && std::abs(z) <= 32000000;
    }
    static int cell(double coordinate) noexcept {
        return static_cast<int>(std::floor(coordinate / 128.0));
    }
    static std::uint64_t key(int dim, int x, int z) noexcept {
        // +/- 250001 cells fit in two signed 19-bit coordinates.
        return (static_cast<std::uint64_t>(dim) << 38) |
               ((static_cast<std::uint64_t>(x) & 0x7ffffULL) << 19) |
               (static_cast<std::uint64_t>(z) & 0x7ffffULL);
    }
};

} // namespace mc::experience
