// Build with melee_self_test.ps1. No live server, network or Java runtime needed.
#include "../../native/src/net/player_equipment_views.h"

#include <cassert>
#include <chrono>
#include <cstdio>
#include <random>

using namespace mc::net;
using namespace mc::net::player_views;

static Wire frame(std::int64_t ticket, const Stacks& stacks) {
    WriteBuffer out;
    out.append_i64(ticket);
    for (const auto& item : stacks) {
        out.append_i32(static_cast<std::int32_t>(item.size()));
        if (!item.empty()) out.append(item.data(), item.size());
    }
    return out.raw();
}

static void equipment() {
    Equipment gear;
    Stacks stacks;
    stacks[0] = {1, 0x82, 1, 1, 0, 3, 7};
    stacks[1] = {1, 4, 0, 0};
    stacks[5] = {1, 5, 0, 0};
    assert(gear.accept(frame(7, stacks)));
    assert(gear.revision == 1 && gear.acknowledged == 7 && gear.mask(0) == 0x23);
    assert(!gear.accept(frame(8, stacks)));
    assert(gear.revision == 1 && gear.acknowledged == 8 && gear.mask(1) == 0);

    auto changed = stacks;
    changed[0].back() = 9;
    changed[1].clear();
    auto update = frame(9, changed);
    for (std::size_t length = 0; length < update.size(); ++length) {
        assert(!gear.accept(Wire(update.begin(), update.begin() + length)));
        assert(gear.acknowledged == 8 && gear.stacks == stacks);
    }
    auto trailing = update;
    trailing.push_back(0);
    assert(!gear.accept(trailing));
    assert(!gear.accept(frame(0, changed)));
    for (auto corrupt : {Wire{0, 3, 0, 0}, Wire{1, 0, 0, 0}, Wire{1, 3, 0}, Wire{0xff, 0xff}}) {
        auto invalid = changed;
        invalid[5] = corrupt;
        assert(!gear.accept(frame(10, invalid)));
        assert(gear.acknowledged == 8 && gear.revision == 1 && gear.stacks == stacks);
    }

    assert(gear.accept(update));
    assert(gear.acknowledged == 9 && gear.revision == 2);
    assert(gear.mask(0) == 0x21 && gear.mask(1) == 3 && gear.mask(2) == 0);
    WriteBuffer packet;
    gear.encode(packet, 130, 1);
    const Wire delta{13, 0x64, 0x82, 1, 0x80, 1, 0x82, 1, 1, 0, 3, 9, 1, 0};
    assert(packet.raw() == delta);
    packet.clear();
    gear.encode(packet, 130, 0);
    const Wire replay{16, 0x64, 0x82, 1, 0x80, 1, 0x82, 1, 1, 0, 3, 9, 5, 1, 5, 0, 0};
    assert(packet.raw() == replay);
    packet.clear();
    gear.encode(packet, 130, 2);
    assert(packet.size() == 0);
    append_hand(packet, 130, 3);
    const Wire offhand{7, 0x61, 0x82, 1, 8, 0, 3, 0xff};
    assert(packet.raw() == offhand);
    assert(gear.accept(frame(11, {})));
    assert(gear.mask(0) == 0 && gear.mask(2) == 0x21 && gear.mask(1) == 0x23);
    std::puts("PASS equipment ACK rollback on malformed/truncated frames, patch deltas, replay, clears and active offhand");
}

struct Move {
    int level;
    double old_x, old_z, x, z;
};

static int chunk(double value) noexcept { return static_cast<int>(std::floor(value)) >> 4; }

static void observe(MovementBounds& motion, const Move& move) noexcept {
    motion.observe(move.level, move.old_x, move.old_z, move.x, move.z, chunk(move.x), chunk(move.z));
}

static bool close_enough(double x, double z) noexcept {
    return x * x + z * z <= range_blocks * range_blocks;
}

static void movement() {
    MovementBounds bounds;
    observe(bounds, {0, 0, 0, .5, .5});
    observe(bounds, {1, 1234, 0, 1234.125, 0});
    observe(bounds, {2, -999, 0, -999, 0});
    observe(bounds, {2, 999, 0, 999, 0});
    assert(!bounds.needs_refresh()); // other level is sparse but stationary
    observe(bounds, {0, -.03125, 0, 0, 0});
    assert(bounds.needs_refresh()); // signed chunk crossing
    bounds = {};
    observe(bounds, {0, .5, .5, .5, .5});
    observe(bounds, {0, 48.5, 43.5, 48.5, 42.5});
    assert(bounds.needs_refresh()); // same chunk, just entered the 64-block circle
    bounds = {};
    observe(bounds, {0, .5, .5, .5, .5});
    observe(bounds, {0, 48.5, 42.5, 48.5, 43.5});
    assert(bounds.needs_refresh()); // same chunk, just exited
    bounds = {};
    observe(bounds, {0, .5, .5, .5, .5});
    observe(bounds, {0, 64.25, .5, 64.5, .5});
    assert(!bounds.needs_refresh()); // inclusive
    observe(bounds, {3, 0, 0, 0, 0});
    assert(bounds.needs_refresh()); // unknown dimensions fall back

    std::mt19937 rng(32685);
    std::array<Move, 24> moves;
    unsigned skipped = 0, pairs = 0;
    for (int tick = 0; tick < 60000; ++tick) {
        bounds = {};
        for (std::size_t i = 0; i < moves.size(); ++i) {
            const auto span = (tick % 3 == 0) ? 156u : 30u;
            const int level = static_cast<int>(i % 3);
            const double base = level * 512.0;
            const double x = base + static_cast<int>(rng() % span) - span * 0.5 + .5;
            const double z = base + static_cast<int>(rng() % span) - span * 0.5 + .5;
            const double shift = tick % 7 == 0 ? .125 : .03125;
            moves[i] = {level, x, z, x + (static_cast<int>(rng() % 31) - 15) * shift,
                         z + (static_cast<int>(rng() % 31) - 15) * shift};
            observe(bounds, moves[i]);
        }
        if (bounds.needs_refresh()) continue;
        ++skipped;
        for (const auto& a : moves) {
            assert(chunk(a.old_x) == chunk(a.x) && chunk(a.old_z) == chunk(a.z));
            for (const auto& b : moves) {
                if (&a == &b || a.level != b.level) continue;
                assert(close_enough(a.x - b.x, a.z - b.z) ==
                       close_enough(a.old_x - b.old_x, a.old_z - b.old_z));
                ++pairs;
            }
        }
    }
    assert(skipped > 30000 && skipped < 40000);
    std::printf("PASS 60000 movement frames, %u proved stable, %u unchanged ordered pairs\n", skipped, pairs);
}

// Geometry-only microbenchmark. Does not model JVM, locks or socket costs.
static void benchmark() {
    constexpr std::size_t count = 128;
    constexpr unsigned ticks = 2048;
    std::array<std::array<Move, count>, 64> steps;
    std::mt19937 rng(52);
    for (auto& step : steps) {
        for (auto& move : step) {
            const double x = static_cast<double>(rng() % 30) - 14.5;
            const double z = static_cast<double>(rng() % 30) - 14.5;
            move = {0, x, z, x + .125, z - .125};
        }
    }
    using Clock = std::chrono::steady_clock;
    auto run = [&](bool use_bounds) {
        const auto start = Clock::now();
        std::size_t checked = 0, visible = 0;
        for (unsigned tick = 0; tick < ticks; ++tick) {
            auto& step = steps[tick % steps.size()];
            if (use_bounds) {
                MovementBounds bounds;
                for (const auto& m : step) observe(bounds, m);
                if (!bounds.needs_refresh()) continue;
            }
            for (const auto& a : step) for (const auto& b : step) {
                if (&a == &b) continue;
                ++checked;
                visible += close_enough(a.x - b.x, a.z - b.z);
            }
        }
        assert(visible == checked);
        const double elapsed = std::chrono::duration<double, std::milli>(Clock::now() - start).count();
        std::printf("BENCH 128 players, 2048 dense movement frames, %s, %zu ordered pairs, %.3f ms\n",
                    use_bounds ? "bounds" : "full", checked, elapsed);
        return checked;
    };
    assert(run(false) == count * (count - 1) * ticks);
    assert(run(true) == 0);
}

template<std::size_t N>
static std::size_t save_anchors(const std::array<Move, N>& players, std::array<RangeAnchor, N>& anchors) {
    std::size_t visible = 0;
    for (std::size_t i = 0; i < players.size(); ++i) {
        const auto& a = players[i];
        RangeMargin margin;
        for (const auto& b : players) {
            if (&a == &b || a.level != b.level) continue;
            const double x = a.x - b.x, z = a.z - b.z;
            const double distance2 = x*x + z*z;
            margin.visit(distance2);
            visible += distance2 <= range_blocks * range_blocks;
        }
        anchors[i] = {a.x, a.z, margin.budget2()};
    }
    return visible;
}

template<std::size_t N>
static bool stable(const std::array<Move, N>& players, const std::array<RangeAnchor, N>& anchors) {
    MovementBounds motion;
    bool near = true;
    for (std::size_t i = 0; i < players.size(); ++i) {
        const auto& p = players[i];
        observe(motion, p);
        near = near && anchors[i].unchanged(p.x, p.z);
    }
    return !motion.needs_refresh(near);
}

static void sparse_movement() {
    // Repeated tiny steps must accumulate against the last full view.
    std::array<Move, 2> edge{{{0, 0, 0, .5, .5}, {0, 0, 0, 64.625, .5}}};
    std::array<RangeAnchor, 2> saved{};
    assert(save_anchors(edge, saved) == 0);
    for (unsigned step = 1; step <= 4; ++step) {
        for (auto& p : edge) { p.old_x = p.x; p.old_z = p.z; }
        edge[0].x += .015625;
        edge[1].x -= .015625;
        assert(stable(edge, saved) == (step < 4));
    }
    assert(close_enough(edge[0].x - edge[1].x, 0));
    assert(save_anchors(edge, saved) == 2);
    edge[1].x += .00001;
    assert(!stable(edge, saved));

    std::mt19937 rng(745);
    std::array<Move, 24> plan{};
    std::array<RangeAnchor, 24> anchors{};
    unsigned skipped = 0, pairs = 0;
    for (unsigned tick = 0; tick < 50000; ++tick) {
        const bool reset = tick % 200 == 0;
        for (std::size_t i = 0; i < plan.size(); ++i) {
            auto& p = plan[i];
            if (reset) {
                // Exercise large coordinates, crowded pairs near the tracking
                // edge and several disconnected groups in different levels.
                p.level = static_cast<int>(i % 3);
                const double base = tick % 400 == 0 ? -29998000.0 : 1000.0;
                p.x = base + (rng() % 131072) / 1024.0;
                p.z = base + (rng() % 131072) / 1024.0;
            }
            p.old_x = p.x;
            p.old_z = p.z;
            p.x += (static_cast<int>(rng() % 31) - 15) / 1024.0;
            p.z += (static_cast<int>(rng() % 31) - 15) / 1024.0;
        }
        if (reset || !stable(plan, anchors)) {
            save_anchors(plan, anchors);
            continue;
        }
        ++skipped;
        for (std::size_t i = 0; i < plan.size(); ++i) {
            const auto& a = plan[i];
            assert(chunk(a.x) == chunk(anchors[i].x) && chunk(a.z) == chunk(anchors[i].z));
            for (std::size_t j = 0; j < plan.size(); ++j) {
                const auto& b = plan[j];
                if (i == j || a.level != b.level) continue;
                assert(close_enough(a.x - b.x, a.z - b.z) ==
                       close_enough(anchors[i].x - anchors[j].x, anchors[i].z - anchors[j].z));
                ++pairs;
            }
        }
    }
    assert(skipped >= 10000 && skipped < 49750);
    std::printf("PASS 50000 sparse movement frames, %u skipped, %u exact pair comparisons\n", skipped, pairs);
}

static void sparse_benchmark() {
    constexpr std::size_t count = 128;
    constexpr unsigned ticks = 2048;
    std::array<std::array<Move, count>, 64> steps;
    std::mt19937 rng(73);
    for (auto& step : steps) {
        for (std::size_t i = 0; i < step.size(); ++i) {
            const auto x = static_cast<double>(i / 2) * 112.0 + 7.0 + (rng() % 30) / 32.0;
            const auto z = static_cast<double>(i % 2) * 4.0 + 6.0 + (rng() % 30) / 32.0;
            step[i] = {0, x - .125, z + .125, x, z};
        }
    }
    using Clock = std::chrono::steady_clock;
    auto run = [&](bool cached) {
        std::array<RangeAnchor, count> anchors{};
        const auto start = Clock::now();
        std::size_t checked = 0, visible = 0;
        for (unsigned tick = 0; tick < ticks; ++tick) {
            const auto& step = steps[tick % steps.size()];
            if (cached && tick > 0 && stable(step, anchors)) continue;
            checked += count * (count - 1);
            if (cached) {
                visible += save_anchors(step, anchors);
            } else {
                for (const auto& a : step) for (const auto& b : step) {
                    if (&a != &b) visible += close_enough(a.x - b.x, a.z - b.z);
                }
            }
        }
        assert(visible == count * (cached ? 1 : ticks));
        const double elapsed = std::chrono::duration<double, std::milli>(Clock::now() - start).count();
        std::printf("BENCH 128 players, 2048 sparse movement frames, %s, %zu ordered pairs, %.3f ms\n",
                    cached ? "cached" : "full", checked, elapsed);
        return checked;
    };
    assert(run(false) == count * (count - 1) * ticks);
    assert(run(true) == count * (count - 1));
}

static void pairing_order() {
    std::mt19937 random{4297};
    std::size_t comparisons = 0;
    for (int stride : {1, 2, 4, 9, 512}) {
        Observer view;
        std::size_t pos = 0;
        assert(view.pairing(1, 0, pos) == 0);
        for (int id = stride; id <= 512; id += stride)
            view.players.push_back({id, static_cast<std::uint32_t>(id % 5), 7,
                                    static_cast<std::uint64_t>(id * 11), 0});
        const auto compare = [&](int id) {
            for (const auto epoch : {0u, static_cast<std::uint32_t>(id % 5), 15u}) {
                assert(view.pairing(id, epoch) == view.pairing(id, epoch, pos));
                assert(pos <= view.players.size());
                ++comparisons;
            }
        };
        for (int id = 0; id <= 520; ++id) compare(id);
        for (int id = 520; id >= 0; --id) compare(id);
        for (int i = 0; i < 20000; ++i) compare(static_cast<int>(random() % 528u));
        view.players.clear();
        compare(1);
    }
    std::printf("PASS %zu ordered, shuffled, repeated and stale pairing lookups\n", comparisons);
}

int main() {
    pairing_order();
    equipment();
    movement();
    benchmark();
    sparse_movement();
    sparse_benchmark();
}
