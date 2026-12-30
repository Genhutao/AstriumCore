// Run tools/server-bench/experience_viewers_bench.ps1 from an x64 MSVC shell.
// Selection benchmark only. Does not simulate network writes, the JVM or TPS.
#include "../../native/src/world/experience_viewers.h"
#include <algorithm>
#include <array>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <limits>
#include <random>
#include <vector>

namespace {
using mc::experience::ViewerIndex;
struct Position { double x, y, z; };
struct Viewer { Position position; int dim; bool eligible; };
struct Orb { double x, y, z; int dim; };

[[noreturn]] void fail(const char* message) {
    std::fprintf(stderr, "FAIL %s\n", message);
    std::exit(1);
}

bool visible(const Viewer& v, const Orb& o) {
    return v.dim == o.dim && std::abs(o.x - v.position.x) <= 64 &&
           std::abs(o.z - v.position.z) <= 64;
}

void verify() {
    ViewerIndex index;
    std::mt19937 rng(73194);
    std::uniform_real_distribution<double> coordinate(-50000, 50000);
    std::vector<Viewer> viewers;
    std::size_t checked = 0;
    for (int pass = 0; pass < 128; ++pass) {
        viewers.resize(4 + rng() % 256);
        for (auto& viewer : viewers) {
            viewer = {{coordinate(rng), coordinate(rng), coordinate(rng)}, static_cast<int>(rng() % 3), true};
        }
        const auto edge = pass % 2 ? -30000000.0 : 30000000.0;
        viewers[0] = {{edge, 0, edge}, 2, true};
        viewers[1] = {{64, 0, -64}, 1, true};
        viewers[2] = {{std::nextafter(64.0, 0.0), 0, -64}, 1, false};
        for (const auto amount : {4096U, 1U, 4096U}) {
            index.update(viewers, amount);
            if (index.enabled() != (amount > 1)) fail("linear/index selection");
            for (int i = 0; i < 512; ++i) {
                const auto& v = viewers[i % viewers.size()];
                const int dx = static_cast<int>(rng() % 3) - 1;
                const int dz = static_cast<int>(rng() % 3) - 1;
                const Orb orb{v.position.x + 64 * dx, 0, v.position.z + 64 * dz,
                              i % 3 ? v.dim : static_cast<int>(rng() % 3)};
                const auto candidates = index.query(orb.dim, orb.x, orb.z);
                std::size_t cursor = 0;
                for (std::size_t n = 0; n < candidates.count; ++n) {
                    const auto id = candidates[n];
                    if (id >= viewers.size() || (n && candidates[n - 1] >= id)) fail("candidate order");
                    if (!visible(viewers[id], orb)) continue;
                    while (cursor < viewers.size() && !visible(viewers[cursor], orb)) ++cursor;
                    if (id != cursor++) fail("missed or reordered viewer");
                }
                while (cursor < viewers.size()) {
                    if (visible(viewers[cursor++], orb)) fail("missed tail");
                }
                ++checked;
            }
        }
        std::reverse(viewers.begin(), viewers.end());
        viewers[0].position.x = std::numeric_limits<double>::infinity();
        index.update(viewers, 4096);
        if (index.enabled()) fail("invalid position fallback");
    }
    std::printf("PASS %zu exact selection comparisons including world edges and order\n", checked);
}

using Clock = std::chrono::steady_clock;
template <bool indexed>
std::uint64_t scan(ViewerIndex& index, const std::vector<Viewer>& viewers, const std::vector<Orb>& orbs) {
    std::uint64_t checksum = 0;
    if constexpr (indexed) {
        index.update(viewers, orbs.size());
        if (!index.enabled()) return scan<false>(index, viewers, orbs);
    }
    for (const auto& o : orbs) {
        auto candidates = ViewerIndex::Candidates{nullptr, viewers.size()};
        if constexpr (indexed) candidates = index.query(o.dim, o.x, o.z);
        double best = 64.0;
        std::size_t closest = viewers.size();
        for (std::size_t n = 0; n < candidates.count; ++n) {
            const auto i = candidates[n];
            const auto& v = viewers[i];
            if (v.dim != o.dim || !v.eligible) continue;
            const double dx = o.x - v.position.x, dy = o.y - v.position.y, dz = o.z - v.position.z;
            const double distance = dx * dx + dy * dy + dz * dz;
            if (distance < best) {
                closest = i;
                best = distance;
            }
        }
        checksum = checksum * 17 + closest;
        for (std::size_t n = 0; n < candidates.count; ++n) {
            const auto i = candidates[n];
            if (visible(viewers[i], o)) checksum = checksum * 131 + i;
        }
    }
    return checksum;
}

void measure(const char* label, std::size_t players, std::size_t amount, double extent, bool dimensions) {
    std::mt19937 rng(774);
    std::uniform_real_distribution<double> coordinate(-extent, extent);
    std::vector<Viewer> viewers(players);
    std::vector<Orb> orbs(amount);
    for (std::size_t i = 0; i < players; ++i) {
        viewers[i] = {{coordinate(rng), 68, coordinate(rng)}, dimensions ? static_cast<int>(i % 3) : 0,
                      i % 7 != 0};
    }
    for (std::size_t i = 0; i < amount; ++i) {
        const auto& v = viewers[i % players];
        orbs[i] = {v.position.x + i % 23, 68, v.position.z + i % 7, v.dim};
    }
    ViewerIndex index;
    if (scan<true>(index, viewers, orbs) != scan<false>(index, viewers, orbs)) fail("initial checksum");
    const auto rounds = std::max<std::size_t>(4, 1500000 / (players * amount));
    std::array<double, 7> plain{}, fast{};
    for (int sample = 0; sample < 7; ++sample) {
        std::uint64_t sums[2] = {};
        for (int iteration = 0; iteration < 2; ++iteration) {
            const int which = (sample + iteration) % 2;
            auto current = viewers;
            const auto begin = Clock::now();
            for (std::size_t n = 0; n < rounds; ++n) {
                current[n % players].position.x += 0.25;
                sums[which] += which ? scan<true>(index, current, orbs) : scan<false>(index, current, orbs);
            }
            const double us = std::chrono::duration<double, std::micro>(Clock::now() - begin).count();
            (which ? fast : plain)[sample] = us / static_cast<double>(rounds);
        }
        if (sums[0] != sums[1]) fail("moving viewer checksum");
    }
    std::sort(plain.begin(), plain.end());
    std::sort(fast.begin(), fast.end());
    std::printf("%-13s players=%3zu orbs=%4zu median_us plain=%10.3f indexed=%10.3f ratio=%6.2fx\n",
                label, players, amount, plain[3], fast[3], plain[3] / fast[3]);
}
} // namespace

int main() {
    verify();
    measure("small", 4, 16, 16, false);
    measure("threshold", 16, 128, 2000, true);
    measure("medium", 64, 512, 2000, true);
    measure("large", 256, 4096, 4000, true);
    measure("single-world", 256, 4096, 4000, false);
    measure("dense", 256, 4096, 10, false);
}
