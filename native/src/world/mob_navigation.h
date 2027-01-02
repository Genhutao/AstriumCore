#pragma once

#include <array>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include "mob_collision.h"

namespace mc::mobs::navigation {

// A chaser follows its target directly in open terrain. On repeated obstruction,
// plan a short detour over loaded columns only. Only the waypoints live on a mob.
// Neither search state nor paths are stored in mobs.dat.
struct Point { double x, z; };

struct Route {
    static constexpr int capacity = 32;
    int cursor = 0, count = 0, stall = 0, retry = 0;
    double goal_x = 0, goal_y = 0, goal_z = 0;
    Point points[capacity]{};

    void cancel() noexcept { cursor = count = stall = retry = 0; }
    bool active() const noexcept { return cursor < count; }

    void track(const State& mob, double x, double y, double z) noexcept {
        if (retry > 0) --retry;
        if (!active()) return;
        if (motion::length_sq(goal_x - x, goal_z - z) > 2.25 || std::abs(goal_y - y) > 1.25) {
            cancel();
            return;
        }
        while (active() && motion::length_sq(points[cursor].x - mob.x, points[cursor].z - mob.z) < .0025) {
            ++cursor;
            stall = 0;
        }
    }

    void feedback(const State& mob, double old_x, double old_z,
                  double dx, double dz, double speed) noexcept {
        if (!mob.on_ground || !speed) return;
        const double projected = dx * (mob.x - old_x) + dz * (mob.z - old_z);
        if (projected < speed * .65) {
            if (stall < 4) ++stall;
            if (stall >= 4) cursor = count;
        } else {
            stall = 0;
        }
    }
};

struct Search {
    static constexpr int radius = 18, side = 2 * radius + 1;
    static constexpr int expansion_limit = 128;
    // One initial entry and at most four successful relaxations per expansion.
    static constexpr int limit = 1 + 4 * expansion_limit;

    struct Node {
        int x, z;
        double y;
        int cost, remaining, parent;
        int score() const noexcept { return cost + remaining; }
    };

    // Heap entries are immutable, and an improved route invalidates the old
    // index in best. This also makes the tie break deterministic.
    Node nodes[limit];
    int heap[limit];
    std::array<int, side * side> best;
    int open = 0, total = 0, expanded = 0;

    bool plan(const mc_chunk_store* store, motion::Size size, const State& mob,
              double target_x, double target_y, double target_z, Route& path, bool adjacent = false) {
        open = total = expanded = 0;
        path.cursor = path.count = path.stall = 0;
        if (!(size.radius <= 1 && size.height <= 4)) return false;
        const double offset = size.radius > .5 ? 0 : .5;
        const auto cell = [offset](double value) { return static_cast<int>(std::floor(value + (.5 - offset))); };
        const int ax = cell(mob.x), az = cell(mob.z);
        const int gx = cell(target_x) - ax, gz = cell(target_z) - az;
        if (std::abs(gx) > radius || std::abs(gz) > radius) return false;
        const auto index = [](int x, int z) { return (x + radius) + (z + radius) * side; };
        const auto score = [=](int x, int z) { return 10 * (std::abs(gx - x) + std::abs(gz - z)); };
        const auto after = [this](int l, int r) {
            const Node& a = nodes[l];
            const Node& b = nodes[r];
            if (a.score() != b.score()) return a.score() > b.score();
            if (a.remaining != b.remaining) return a.remaining > b.remaining;
            return l > r;
        };
        const auto push = [&](int x, int z, double y, int cost, int parent) {
            nodes[total] = {x, z, y, cost, score(x, z), parent};
            best[index(x, z)] = total;
            heap[open++] = total++;
            std::push_heap(heap, heap + open, after);
        };
        best.fill(-1);
        push(0, 0, mob.y, 0, -1);
        while (open > 0 && expanded < expansion_limit) {
            std::pop_heap(heap, heap + open, after);
            const int current = heap[--open];
            const Node& n = nodes[current];
            if (best[index(n.x, n.z)] != current) continue;
            ++expanded;
            // A worker uses a block from the side. The centre of a job site
            // (e.g. the inside of a composter) may have no reachable footing.
            const bool at_goal=n.x==gx && n.z==gz;
            const bool beside=adjacent && std::abs(n.x-gx)+std::abs(n.z-gz)==1;
            if ((at_goal || beside) && std::abs(n.y - target_y) <= 1.25) {
                int count = 0;
                for (int i = current; i >= 0; i = nodes[i].parent) {
                    if (count == Route::capacity) return false;
                    path.points[count++] = {ax + offset + nodes[i].x, az + offset + nodes[i].z};
                }
                if (count < 2) return false;
                std::reverse(path.points, path.points + count);
                path.goal_x = target_x;
                path.goal_y = target_y;
                path.goal_z = target_z;
                path.count = count;
                path.track(mob, target_x, target_y, target_z);
                return path.active();
            }
            const auto body = size.body(ax + n.x + offset, n.y, az + n.z + offset);
            // All four transitions use the same immutable collision set.
            const motion::Box area{body.x0 - 1, body.y0 - 3.001, body.z0 - 1,
                                   body.x1 + 1, body.y1 + 1, body.z1 + 1};
            const motion::Obstacles obstacles(store, area);
            constexpr int dx[] = {1, 0, -1, 0};
            constexpr int dz[] = {0, 1, 0, -1};
            for (int d = 0; d < 4; ++d) {
                const int x = n.x + dx[d], z = n.z + dz[d];
                if (std::abs(x) > radius || std::abs(z) > radius) continue;
                const int previous = best[index(x, z)];
                if (previous >= 0 && nodes[previous].cost <= n.cost + 10) continue;
                double y = 0;
                if (!obstacles.landing(body, dx[d], dz[d], y)) continue;
                const int cost = n.cost + 10 + static_cast<int>(std::ceil(std::abs(y - n.y) * 4));
                if (previous < 0 || cost < nodes[previous].cost) push(x, z, y, cost, current);
            }
        }
        return false;
    }
};


// Replanning has a shared tick budget. Delayed retries prevent unreachable
// targets from monopolizing it. A moving target or a changed wall invalidates
// the path, and every step still passes through normal body collision.
struct Budget {
    int searches = 2;
    int expanded = 0;
    // Mob slots are visited in descending order. Resume below the last
    // serviced slot when the budget is exhausted so a crowd cannot starve.
    int first = (std::numeric_limits<int>::max)();
    int next = (std::numeric_limits<int>::max)();

    bool start(int slot) noexcept {
        if (searches <= 0 || slot > first) return false;
        if (--searches == 0 && slot > 0) next = slot - 1;
        return true;
    }
};

struct Heading {
    double x = 0, z = 0, speed = 0;
};

inline Heading steer(const mc_chunk_store* store, motion::Size size, const State& mob,
                     double x, double y, double z, Route& path, Budget& budget,
                     std::uint32_t id, int slot, bool adjacent = false) {
    path.track(mob, x, y, z);
    if (motion::length_sq(x - mob.x, z - mob.z) <= 1.000001 && std::abs(y - mob.y) <= 1.25) {
        path.cancel();
        return {};
    }
    if (mob.on_ground && path.stall >= 4 && !path.active() && !path.retry && budget.start(slot)) {
        static thread_local Search scratch;
        const bool found = scratch.plan(store, size, mob, x, y, z, path, adjacent);
        budget.expanded += scratch.expanded;
        path.retry = found ? 6 : 24 + static_cast<int>(id % 11);
    }
    const auto target = path.active() ? path.points[path.cursor] : Point{x, z};
    const double dx = target.x - mob.x, dz = target.z - mob.z;
    const double distance = std::sqrt(motion::length_sq(dx, dz));
    const double reach = path.active() ? 0 : 1;
    if (distance <= reach + 1e-7) return {};
    return {dx / distance, dz / distance, (std::min)(.14, distance - reach)};
}

} // namespace mc::mobs::navigation
