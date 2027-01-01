// Standalone test for deterministic terrain/live battle geometry. The expected
// rows were sampled from the 1.21.11 server's SpikeCacheLoader and shuffled
// EndDragonFight candidate list. No Minecraft classes are needed at test time.
#include "../../native/src/world/end_layout.h"

#include <array>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <map>
#include <set>
#include <string>
#include <string_view>

namespace {
using namespace mc::end_layout;
unsigned checks = 0;
void check(bool ok, const char* expr, int line) {
    ++checks;
    if (!ok) {
        std::fprintf(stderr, "FAIL line %d: %s\n", line, expr);
        std::exit(1);
    }
}
#define CHECK(...) check((__VA_ARGS__), #__VA_ARGS__, __LINE__)

using Key = std::array<int, 3>;
struct Grid {
    std::map<Key, std::string> cells;
    unsigned writes = 0;
    bool operator()(int x, int y, int z, const char* name, const char* const* keys,
                    const char* const* vals, int n) {
        CHECK(name && y >= 0 && y <= 255);
        std::string value = name;
        for (int i = 0; i < n; ++i) {
            CHECK(keys[i] && vals[i]);
            value += std::string(" ") + keys[i] + "=" + vals[i];
        }
        cells[{x, y, z}] = value;
        ++writes;
        return true;
    }
    std::string_view at(int x, int y, int z) const {
        const auto it = cells.find({x, y, z});
        return it == cells.end() ? std::string_view{} : std::string_view(it->second);
    }
    int count(std::string_view prefix) const {
        int n = 0;
        for (const auto& p : cells) if (p.second.starts_with(prefix)) ++n;
        return n;
    }
};

void vanilla() {
    // Compact oracle: FNV-1a on one byte per (height-76)/3, over every
    // possible nextLong() & 65535 key, ascending, then angular index 0..9.
    std::uint64_t digest = 0xcbf29ce484222325ULL;
    for (unsigned key = 0; key < 65536; ++key) {
        unsigned seen = 0;
        for (int n : detail::shuffled<10>(key)) {
            seen |= 1u << n;
            digest = (digest ^ static_cast<unsigned>(n)) * 0x100000001b3ULL;
        }
        CHECK(seen == 1023);
    }
    CHECK(digest == 0xc62dcc8e25b1b99bULL);
    struct Sample { std::int64_t seed; const char* ranks; std::array<int, 20> gateways; };
    constexpr Sample samples[]{
        {0, "6517390248", {0,5,13,2,10,8,9,16,3,19,7,14,11,12,18,4,17,15,1,6}},
        {1, "3602859471", {5,18,1,16,3,4,0,9,10,14,12,7,8,19,13,11,15,6,17,2}},
        {-1, "9162385704", {13,1,9,8,10,3,19,12,18,0,16,2,15,7,4,6,17,14,11,5}},
        {12345, "7950681432", {11,1,15,0,13,4,9,17,18,10,7,6,3,2,8,14,16,19,5,12}},
        {987654321, "1026475839", {16,14,8,1,0,11,7,13,2,6,15,12,9,17,10,19,3,5,18,4}},
        {2357701890557313181LL, "6087219435", {19,18,12,5,11,13,2,8,7,10,0,3,6,17,15,14,16,9,4,1}},
        {0x123456789abcdefLL, "4503268197", {2,5,11,13,7,16,12,15,17,0,18,19,8,10,4,14,6,9,3,1}},
    };
    constexpr int x[]{42,33,12,-13,-34,-42,-34,-13,12,33};
    constexpr int z[]{0,24,39,39,24,-1,-25,-40,-40,-25};
    for (const auto& sample : samples) {
        const auto row = spikes(sample.seed);
        CHECK(gateway_order(sample.seed) == sample.gateways);
        for (int i = 0; i < 10; ++i) {
            const int n = sample.ranks[i] - '0';
            CHECK(row[i] == Spike{x[i], z[i], 2 + n / 3, 76 + 3 * n, n == 1 || n == 2});
        }
    }
    CHECK(spikes(INT64_MIN) == spikes(0));
    CHECK(spikes(INT64_MAX) == spikes(-1));
    CHECK(gateway_order(INT64_MIN + 1) == gateway_order(1));
}

void tower(const Spike& s) {
    Grid full;
    CHECK(for_spike(s, full));
    CHECK(full.writes == full.cells.size());
    CHECK(full.count("iron_bars") == (s.guarded ? 73 : 0));
    CHECK(full.count("bedrock") == 1 && full.count("fire") == 1);
    CHECK(full.at(s.x, s.height, s.z) == "bedrock");
    CHECK(full.at(s.x, s.height + 1, s.z) == "fire");
    CHECK(full.at(s.x, s.height + 10, s.z) == "air");
    for (int dz = -s.radius; dz <= s.radius; ++dz) {
        for (int dx = -s.radius; dx <= s.radius; ++dx) {
            const int x = s.x + dx, z = s.z + dz;
            const bool solid = dx*dx + dz*dz <= s.radius*s.radius + 1;
            for (int y = 0; y < s.height; ++y) {
                CHECK(full.at(x,y,z) == (solid ? "obsidian" : y > 65 ? "air" : ""));
            }
            for (int dy = 0; dy <= 3; ++dy) {
                const auto here = full.at(x, s.height + dy, z);
                const bool bar = s.guarded && (std::abs(dx) == 2 || std::abs(dz) == 2 || dy == 3);
                CHECK(here.starts_with("iron_bars") == bar);
                if (!bar) continue;
                CHECK(here.find("waterlogged=false") != std::string_view::npos);
                // Validate each connection against the actual neighboring cell.
                constexpr int vx[]{0,0,-1,1}, vz[]{-1,1,0,0};
                constexpr const char* dirs[]{"north=", "south=", "west=", "east="};
                for (int k = 0; k < 4; ++k) {
                    const bool joined = full.at(x+vx[k], s.height+dy, z+vz[k]).starts_with("iron_bars");
                    CHECK(here.find(std::string(dirs[k]) + (joined ? "true" : "false")) != std::string_view::npos);
                }
            }
        }
    }
    // The independent chunk/terrain traversal must cover the same coordinates
    // once, including across a negative seam and when generated in reverse.
    std::set<Key> seen;
    for (int cx = 2; cx >= -3; --cx) for (int cz = 2; cz >= -3; --cz) {
        CHECK(spike_cells(s, cx*16, cz*16, cx*16 + 15, cz*16 + 15,
            [&](int x, int y, int z, Cell cell, unsigned bits) {
                CHECK(x >= cx*16 && x <= cx*16+15 && z >= cz*16 && z <= cz*16+15);
                CHECK(seen.insert({x,y,z}).second);
                CHECK(full.cells.contains({x,y,z}));
                CHECK((cell == Cell::Bars) == (bits != 0));
                return true;
            }));
    }
    CHECK(seen.size() == full.cells.size());
}

void podium_and_platform() {
    Grid p;
    CHECK(for_podium(false, false, p));
    CHECK(p.writes == p.cells.size());
    CHECK(p.count("bedrock") == 41 && p.count("wall_torch") == 4);
    CHECK(p.count("end_portal") == 0 && p.at(1,64,0) == "air");
    CHECK(p.at(0,68,0).empty());
    CHECK(p.at(0,66,-1) == "wall_torch facing=north" && p.at(0,66,1) == "wall_torch facing=south");
    CHECK(p.at(-1,66,0) == "wall_torch facing=west" && p.at(1,66,0) == "wall_torch facing=east");
    for (int h = 63; h <= 67; ++h) CHECK(p.at(0,h,0) == "bedrock");
    for (int d : {-3,3}) {
        CHECK(p.at(d,64,0) == "bedrock" && p.at(0,64,d) == "bedrock");
        for (int h = 65; h <= 67; ++h) CHECK(p.at(d,h,0) == "air" && p.at(0,h,d) == "air");
    }
    CHECK(for_podium(true, true, p));
    CHECK(p.count("end_portal") == 20 && p.count("dragon_egg") == 1);
    const auto active = p.cells;
    CHECK(for_podium(false, false, p));
    CHECK(p.at(0,68,0) == "dragon_egg" && p.count("end_portal") == 0);
    CHECK(for_podium(true, false, p));
    CHECK(active == p.cells);
    Grid platform;
    CHECK(for_platform(platform));
    CHECK(platform.writes == 100 && platform.count("air") == 75 && platform.count("obsidian") == 25);
    for (int x = 98; x <= 102; ++x) for (int z = -2; z <= 2; ++z) {
        CHECK(platform.at(x,49,z) == "obsidian");
        for (int y = 50; y <= 52; ++y) CHECK(platform.at(x,y,z) == "air");
    }
    const auto saved = platform.cells;
    platform.cells[{100,51,0}] = "dirt";
    CHECK(for_platform(platform) && platform.cells == saved);
}

void gateways() {
    constexpr int x[]{96,91,77,56,29,-1,-30,-57,-78,-92,-96,-92,-78,-57,-30,0,29,56,77,91};
    constexpr int z[]{0,29,56,77,91,96,91,77,56,29,-1,-30,-57,-78,-92,-96,-92,-78,-57,-30};
    for (int i = 0; i < 20; ++i) {
        const Pos a = gateway(i), b = outer_gateway(i), land = outer_landing(i);
        CHECK(a == Pos{x[i],75,z[i]});
        CHECK(b.y == 65 && land == Pos{b.x+3,63,b.z});
        CHECK(std::abs(std::hypot(b.x, b.z) - 1024.0) < 1.5);
        CHECK(std::abs(a.x*b.z - a.z*b.x) < 1700);
        Grid frame;
        CHECK(for_gateway(b, frame));
        CHECK(frame.writes == 45 && frame.count("end_gateway") == 1 && frame.count("bedrock") == 12);
        CHECK(frame.at(b.x,b.y,b.z) == "end_gateway" && frame.at(b.x,b.y-2,b.z) == "bedrock");
        const auto saved = frame.cells;
        CHECK(for_outer_island(i, frame));
        CHECK(frame.writes == frame.cells.size());
        for (const auto& [k, v] : saved) CHECK(frame.cells.at(k) == v);
        for (int dx = -1; dx <= 1; ++dx) for (int dz = -1; dz <= 1; ++dz) {
            CHECK(frame.at(land.x+dx,land.y-1,land.z+dz) == "end_stone");
            for (int dy = 0; dy < 3; ++dy)
                CHECK(frame.at(land.x+dx,land.y+dy,land.z+dz) == "air");
        }
    }
    Grid none;
    CHECK(!for_gateway(gateway(-1), none) && !for_gateway(outer_gateway(20), none));
    CHECK(!for_outer_island(-1, none) && !for_outer_island(20, none));
    CHECK(!for_spike(Spike{0,0,INT32_MAX,0,false}, none));
    CHECK(none.writes == 0);
    int calls = 0;
    auto stop = [&](auto...) { ++calls; return false; };
    CHECK(!for_gateway(gateway(0), stop));
    CHECK(!for_spike(spikes(-1)[0], stop));
    CHECK(!for_podium(true, true, stop));
    CHECK(!for_outer_island(0, stop));
    CHECK(!for_platform(stop));
    CHECK(calls == 5);
}
} // namespace

int main() {
    vanilla();
    for (const auto& s : spikes(2357701890557313181LL)) tower(s);
    podium_and_platform();
    gateways();
    std::printf("PASS End layout: %u checks; 65536 vanilla spike permutations, 10 clipped towers, 20 gateway pairs\n", checks);
}
