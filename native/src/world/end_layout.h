// Shared by End terrain generation and live dragon battles. All positions are
// absolute block coordinates. Emitters return false to abort the current pass.
// A cell is emitted at most once, with its final state (no erase-then-place).
#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <utility>

namespace mc::end_layout {

struct Pos {
    int x, y, z;
    constexpr bool operator==(const Pos&) const noexcept = default;
};
struct Spike {
    int x, z, radius, height; // height is the bedrock cap, not the crystal.
    bool guarded;
    constexpr bool operator==(const Spike&) const noexcept = default;
};

inline constexpr Pos kSpawn{100, 49, 0};
inline constexpr Pos kExit{0, 64, 0};
inline constexpr Pos kEgg{0, 68, 0};
inline constexpr int kOuterRadius = 9;

namespace detail {

// LegacyRandomSource: bounded draws must discard the incomplete last bucket.
// The low 16 bits of nextLong() come from the second draw even for signed ints.
class Legacy {
    static constexpr std::uint64_t multiplier = 0x5deece66dULL;
    static constexpr std::uint64_t mask = (1ULL << 48) - 1;
    std::uint64_t state;
public:
    constexpr explicit Legacy(std::uint64_t seed) : state((seed ^ multiplier) & mask) {}
    constexpr std::uint32_t next(unsigned bits) {
        state = (state * multiplier + 11u) & mask;
        return static_cast<std::uint32_t>(state >> (48 - bits));
    }
    constexpr unsigned bounded(unsigned n) {
        if ((n & (n - 1)) == 0)
            return static_cast<unsigned>((static_cast<std::uint64_t>(n) * next(31)) >> 31);
        const unsigned limit = 0x80000000u - 0x80000000u % n;
        unsigned v;
        do { v = next(31); } while (v >= limit);
        return v % n;
    }
};

template<std::size_t N>
constexpr std::array<int, N> shuffled(std::uint64_t seed) {
    Legacy rng(seed);
    std::array<int, N> a{};
    for (unsigned i = 0; i < N; ++i) a[i] = static_cast<int>(i);
    for (unsigned n = static_cast<unsigned>(N); n > 1; --n)
        std::swap(a[n - 1], a[rng.bounded(n)]);
    return a;
}

// floor(r * (cos(theta), sin(theta))) for theta = 2*(-pi + i*pi/n).
// Use the 1.21.11 Java results even at cardinals: floor(-epsilon) is -1.
struct XZ { int x, z; };
inline constexpr XZ spike_centres[10]{
    {42,0}, {33,24}, {12,39}, {-13,39}, {-34,24},
    {-42,-1}, {-34,-25}, {-13,-40}, {12,-40}, {33,-25}
};
inline constexpr XZ inner[20]{
    {96,0}, {91,29}, {77,56}, {56,77}, {29,91},
    {-1,96}, {-30,91}, {-57,77}, {-78,56}, {-92,29},
    {-96,-1}, {-92,-30}, {-78,-57}, {-57,-78}, {-30,-92},
    {0,-96}, {29,-92}, {56,-78}, {77,-57}, {91,-30}
};
// A deterministic counterpart on a generated island. This generator does
// not have vanilla's pre-existing ring of large outer islands to search.
inline constexpr XZ outer[20]{
    {1024,0}, {973,316}, {828,601}, {601,828}, {316,973},
    {-1,1024}, {-317,973}, {-602,828}, {-829,601}, {-974,316},
    {-1024,-1}, {-974,-317}, {-829,-602}, {-602,-829}, {-317,-974},
    {0,-1024}, {316,-974}, {601,-829}, {828,-602}, {973,-317}
};

template<class Emit>
bool block(Emit& emit, int x, int y, int z, const char* name) {
    return emit(x, y, z, name, nullptr, nullptr, 0);
}
} // namespace detail

constexpr std::array<Spike, 10> spikes(std::int64_t seed) noexcept {
    detail::Legacy source(static_cast<std::uint64_t>(seed));
    source.next(32);
    const auto order = detail::shuffled<10>(source.next(32) & 0xffffu);
    std::array<Spike, 10> result{};
    for (std::size_t i = 0; i < result.size(); ++i) {
        const auto p = detail::spike_centres[i];
        const int n = order[i];
        result[i] = {p.x, p.z, 2 + n / 3, 76 + 3 * n, n == 1 || n == 2};
    }
    return result;
}

// EndDragonFight consumes the shuffled list from the back. Index zero in
// this result is the gateway unlocked by the FIRST kill.
constexpr std::array<int, 20> gateway_order(std::int64_t seed) noexcept {
    auto a = detail::shuffled<20>(static_cast<std::uint64_t>(seed));
    for (std::size_t i = 0; i < a.size() / 2; ++i) std::swap(a[i], a[a.size() - 1 - i]);
    return a;
}
constexpr Pos gateway(int index) noexcept {
    if (static_cast<unsigned>(index) >= 20u) return {0, -1, 0};
    const auto p = detail::inner[index];
    return {p.x, 75, p.z};
}
constexpr Pos outer_gateway(int index) noexcept {
    if (static_cast<unsigned>(index) >= 20u) return {0, -1, 0};
    const auto p = detail::outer[index];
    return {p.x, 65, p.z};
}
constexpr Pos outer_landing(int index) noexcept {
    auto p = outer_gateway(index);
    if (p.y >= 0) { p.x += 3; p.y -= 2; }
    return p; // Feet, not the floor. Center the player at (x+.5, y, z+.5).
}

// Runtime emitters take (x,y,z,name,keys,values,count). Generation uses
// the clipped typed variant to avoid registry lookups per column or cell.
enum class Cell : unsigned char { Air, Obsidian, Bedrock, Fire, Bars };
inline constexpr const char* kBarKeys[]{"north", "south", "west", "east", "waterlogged"};
constexpr std::array<const char*, 5> bar_values(unsigned bits) noexcept {
    return {bits & 1 ? "true" : "false", bits & 2 ? "true" : "false",
            bits & 4 ? "true" : "false", bits & 8 ? "true" : "false", "false"};
}

template<class Emit>
bool spike_cells(const Spike& s, int x0, int z0, int x1, int z1, Emit&& emit) {
    const int r = s.radius, h = s.height;
    if (r < 2 || r > 5 || h < 76 || h > 103 ||
        s.x < -30000000 || s.x > 30000000 || s.z < -30000000 || s.z > 30000000)
        return false;
    if (x0 < s.x - r) x0 = s.x - r;
    if (z0 < s.z - r) z0 = s.z - r;
    if (x1 > s.x + r) x1 = s.x + r;
    if (z1 > s.z + r) z1 = s.z + r;
    for (int z = z0; z <= z1; ++z) for (int x = x0; x <= x1; ++x) {
        const int dx = x - s.x, dz = z - s.z;
        const bool solid = dx * dx + dz * dz <= r * r + 1;
        if (solid) {
            for (int y = 0; y < h; ++y)
                if (!emit(x, y, z, Cell::Obsidian, 0u)) return false;
        }
        // SpikeFeature replaces the upper corners with air above y=65.
        for (int y = solid ? h : 66; y <= h + 10; ++y) {
            const int dy = y - h;
            const bool edge_x = dx == -2 || dx == 2, edge_z = dz == -2 || dz == 2;
            Cell cell = Cell::Air;
            unsigned bits = 0;
            if (dx == 0 && dz == 0 && dy == 0) cell = Cell::Bedrock;
            else if (dx == 0 && dz == 0 && dy == 1) cell = Cell::Fire;
            else if (s.guarded && dy >= 0 && dy <= 3 && dx >= -2 && dx <= 2 &&
                     dz >= -2 && dz <= 2 && (edge_x || edge_z || dy == 3)) {
                cell = Cell::Bars;
                if (edge_x || dy == 3) bits |= (dz != -2 ? 1u : 0u) | (dz != 2 ? 2u : 0u);
                if (edge_z || dy == 3) bits |= (dx != -2 ? 4u : 0u) | (dx != 2 ? 8u : 0u);
            }
            if (!emit(x, y, z, cell, bits)) return false;
        }
    }
    return true;
}

template<class Emit>
bool for_spike(const Spike& s, Emit&& emit) {
    return spike_cells(s, -30000005, -30000005, 30000005, 30000005,
        [&](int x, int y, int z, Cell cell, unsigned bits) {
            if (cell == Cell::Bars) {
                const auto vals = bar_values(bits);
                return emit(x, y, z, "iron_bars", kBarKeys, vals.data(), 5);
            }
            const char* name = cell == Cell::Obsidian ? "obsidian" : cell == Cell::Bedrock ?
                               "bedrock" : cell == Cell::Fire ? "fire" : "air";
            return detail::block(emit, x, y, z, name);
        });
}

template<class Emit>
bool for_platform(Emit&& emit) {
    for (int z = kSpawn.z - 2; z <= kSpawn.z + 2; ++z)
        for (int x = kSpawn.x - 2; x <= kSpawn.x + 2; ++x)
            for (int dy = 0; dy <= 3; ++dy)
                if (!detail::block(emit, x, kSpawn.y + dy, z, dy == 0 ? "obsidian" : "air"))
                    return false;
    return true;
}

template<class Emit>
bool for_podium(bool active, bool egg, Emit&& emit) {
    for (int z = -3; z <= 3; ++z) for (int x = -3; x <= 3; ++x) {
        const int d2 = x * x + z * z;
        if (d2 > 12) continue;
        const bool inside = d2 <= 6;
        if (!detail::block(emit, x, kExit.y - 1, z, inside ? "bedrock" : "end_stone")) return false;
        if (!detail::block(emit, x, kExit.y, z, !inside || d2 == 0 ? "bedrock" :
                           active ? "end_portal" : "air")) return false;
        // Leave three blocks of headroom above all four ritual positions.
        for (int dy = 1; dy <= 3; ++dy) {
            if (d2 == 1 && dy == 2) {
                const char* const keys[]{"facing"};
                const char* const vals[]{x < 0 ? "west" : x > 0 ? "east" : z < 0 ? "north" : "south"};
                if (!emit(x, kExit.y + dy, z, "wall_torch", keys, vals, 1)) return false;
            } else if (!detail::block(emit, x, kExit.y + dy, z, d2 == 0 ? "bedrock" : "air"))
                return false;
        }
    }
    // False means no award. Never delete an egg left behind by the first kill.
    return !egg || detail::block(emit, kEgg.x, kEgg.y, kEgg.z, "dragon_egg");
}

template<class Emit>
bool for_gateway(Pos p, Emit&& emit) {
    if (p.y < 2 || p.y > 253 || p.x < -30000000 || p.x > 30000000 ||
        p.z < -30000000 || p.z > 30000000) return false;
    for (int z = -1; z <= 1; ++z) for (int x = -1; x <= 1; ++x)
        for (int y = -2; y <= 2; ++y) {
            const bool axis = x == 0 && z == 0;
            const bool frame = (y == -2 || y == 2) ? axis : y != 0 && (x == 0 || z == 0);
            if (!detail::block(emit, p.x + x, p.y + y, p.z + z,
                    axis && y == 0 ? "end_gateway" : frame ? "bedrock" : "air")) return false;
        }
    return true;
}

template<class Emit>
bool for_outer_island(int index, Emit&& emit) {
    const Pos p = outer_gateway(index);
    if (p.y < 0) return false;
    for (int z = -kOuterRadius; z <= kOuterRadius; ++z)
        for (int x = -kOuterRadius; x <= kOuterRadius; ++x) {
            const int d2 = x * x + z * z;
            if (d2 > kOuterRadius * kOuterRadius) continue;
            const int top = p.y - 3 - (d2 > 56 ? 2 : d2 > 36 ? 1 : 0);
            const int bottom = p.y - 12 + d2 / 12;
            for (int y = bottom; y <= top; ++y)
                if (!detail::block(emit, p.x + x, y, p.z + z, "end_stone")) return false;
            // Repair a safe 3x3 destination even on existing, obstructed islands.
            // Do not touch a gateway which may have already been built.
            if (x >= 2 && x <= 4 && z >= -1 && z <= 1)
                for (int y = top + 1; y <= top + 3; ++y)
                    if (!detail::block(emit, p.x + x, y, p.z + z, "air")) return false;
        }
    return true;
}

} // namespace mc::end_layout
