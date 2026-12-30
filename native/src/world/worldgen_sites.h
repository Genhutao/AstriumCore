// One site planner for chunk generation (precomputed columns) and /locate
// (sample only columns belonging to a possible site). No store reads or writes.
#pragma once
#include "worldgen.h"

#include <algorithm>
#include <array>

namespace mc::worldgen::sites {

// Public C ABI ids. Append only. Java command keys follow this order.
enum class Kind : int {
    None = -1, Village = 0, Pyramid, Hut, Temple, Outpost, Ship, Igloo, Mansion,
    Trail, Portal, Monument, Ruin, Treasure, Mineshaft, Stronghold, Trial, Ancient,
    Fortress, Bastion, Fossil, EndCity, Count
};

constexpr int dimension(Kind kind) {
    if (kind < Kind::Village || kind >= Kind::Count) return -1;
    if (kind == Kind::EndCity) return static_cast<int>(Dim::End);
    if (kind >= Kind::Fortress) return static_cast<int>(Dim::Nether);
    return static_cast<int>(Dim::Overworld);
}

struct Fixed {
    int cx, cz, lx, lz;
    constexpr bool at(int x, int z) const { return cx == x && cz == z; }
};
inline constexpr Fixed monument{-17, -27, 8, 8}, ruin{17, 3, 12, 3}, treasure{18, -1, 8, 8};
inline constexpr Fixed fortress{0, 0, 0, 8}, bastion{5, 5, 7, 7}, fossil{14, 8, 5, 5};
inline constexpr Fixed end_city{6, 6, 8, 8};

struct Site {
    Kind kind = Kind::None;
    int clx = 0, clz = 0, base_y = 0;
    bool along_x = false;  // mineshaft
    int offset = 0;
};

struct SurfaceRule {
    int layer, salt, modulus;
    int clx, clz, x0, x1, z0, z1;
    Biome biome;
    int min_base, max_base;
};

// Indexed by Kind. Village and portal have variable centres and special footprints.
inline constexpr std::array<SurfaceRule, 10> surface_rules{{
    { 920, 432,  4, 0,  0,  0,  0, 0,  0, Biome::Count,       66, 100},
    { 950, 438,  4, 8,  8,  4, 12, 4, 12, Biome::Desert,      66,  84},
    { 980, 449,  2, 4,  8,  1,  7, 5, 11, Biome::Swamp,       66, 100},
    {1000, 453,  2, 8,  8,  4, 12, 4, 12, Biome::Jungle,      66, 100},
    {1010, 457,  2, 5,  6,  1, 10, 1, 11, Biome::Savanna,     66, 100},
    {1020, 458,  2, 11, 11, 7, 15, 7, 15, Biome::Beach,       63, 100},
    {1030, 461,  2, 7,  7,  4, 10, 4, 10, Biome::SnowyPlains, 66, 100},
    {1040, 462,  2, 6,  6,  0, 12, 0, 12, Biome::Forest,      66,  74},
    {1050, 464,  2, 4,  4,  0,  8, 0,  8, Biome::Taiga,       68,  80},
    { 910, 431, 24, 0,  0,  0,  0, 0,  0, Biome::Count,       66,  92},
}};
static_assert(surface_rules.size() == static_cast<int>(Kind::Portal) + 1);

inline bool shore(Biome b) {
    return b == Biome::Ocean || b == Biome::DeepOcean || b == Biome::Beach;
}

template<class Terrain>
Site surface_candidate(const Terrain& t, Kind kind) {
    const auto& r = surface_rules[static_cast<int>(kind)];
    const auto roll = t.roll(r.layer, r.salt);
    if (roll % r.modulus != 0 || !t.supports(kind)) return {};
    // The first five sites exclude an attempted portal, even if its ground fails.
    // Pyramid also excludes an attempted village. Later sites exclude actual sites.
    const auto attempted = [&](Kind k) {
        const auto& rule = surface_rules[static_cast<int>(k)];
        return t.roll(rule.layer, rule.salt) % rule.modulus == 0;
    };
    if (kind <= Kind::Outpost && attempted(Kind::Portal)) return {};
    if (kind == Kind::Pyramid && attempted(Kind::Village)) return {};

    int cx = r.clx, cz = r.clz, x0 = r.x0, x1 = r.x1, z0 = r.z0, z1 = r.z1;
    if (kind == Kind::Village || kind == Kind::Portal) {
        const bool village = kind == Kind::Village;
        const int start = village ? 6 : 4, range = village ? 3 : 5, half = village ? 4 : 2;
        cx = start + static_cast<int>((roll >> 8) % range);
        cz = start + static_cast<int>((roll >> 12) % range);
        x0 = cx - half;
        x1 = cx + half;
        z0 = cz - half;
        z1 = cz + half;
    }
    int base = kMinY;
    for (int z = z0; z <= z1; ++z) {
        for (int x = x0; x <= x1; ++x) {
            const int h = t.height(x, z);
            if (h > r.max_base || (kind != Kind::Portal && h < kSeaLevel)) return {};
            const Biome b = t.biome(x, z, h);
            if (kind == Kind::Portal) {
                if ((x == cx && z == cz && shore(b)) || t.pond(x, z, h, b)) return {};
            } else if (kind == Kind::Village ? shore(b) : b != r.biome) {
                return {};
            }
            base = std::max(base, h);
        }
    }
    if (base < r.min_base) return {};
    return {kind, cx, cz, base};
}

template<class Terrain>
Site surface(const Terrain& t, Kind requested = Kind::None) {
    if (t.roll(900, 430) % 9 == 0) return {};  // reserved for a well
    // Locate rejects misses before checking higher-priority competitors. Generation
    // takes the first successful candidate, so only one surface site can win.
    Site target;
    if (requested != Kind::None) {
        target = surface_candidate(t, requested);
        if (target.kind == Kind::None) return {};
    }
    for (Kind k : {Kind::Portal, Kind::Village, Kind::Pyramid, Kind::Hut, Kind::Temple,
                   Kind::Outpost, Kind::Ship, Kind::Igloo, Kind::Mansion, Kind::Trail}) {
        if (k == requested) return target;
        const auto site = surface_candidate(t, k);
        if (site.kind != Kind::None) return site;
    }
    return {};
}

template<class Terrain>
Site underground(const Terrain& t, Kind kind) {
    struct Rule { int layer, salt, modulus, min_y, levels; };
    constexpr Rule rules[] = {{930, 434, 8, 33, 10}, {950, 438, 8, -40, 9},
                              {960, 439, 10, -24, 11}, {970, 447, 10, -52, 6}};
    const auto& r = rules[static_cast<int>(kind) - static_cast<int>(Kind::Mineshaft)];
    const auto roll = t.roll(r.layer, r.salt);
    if (roll % r.modulus != 0 || !t.supports(kind)) return {};
    const int y = r.min_y + static_cast<int>((roll >> 8) % r.levels);
    if (kind == Kind::Mineshaft) {
        const bool along_x = ((roll >> 3) & 1u) == 0;
        const int off = 4 + static_cast<int>((roll >> 16) % 6u);
        for (int a = 0; a < 16; ++a) {
            for (int d = off; d < off + 3; ++d) {
                if (t.height(along_x ? a : d, along_x ? d : a) < kSeaLevel) return {};
            }
        }
        // Anchor on the centre rail, even when the corridor misses the chunk centre.
        return {kind, along_x ? 8 : off + 1, along_x ? off + 1 : 8, y, along_x, off};
    }
    const bool stronghold = kind == Kind::Stronghold;
    const int end = stronghold ? 12 : 13;
    for (int z = stronghold ? 4 : 1; z <= end; ++z) {
        for (int x = stronghold ? 0 : 1; x <= end; ++x) {
            if (t.height(x, z) < 0) return {};
        }
    }
    const int centre = stronghold ? 8 : 7;
    return {kind, centre, centre, y};
}

template<class Terrain>
bool monument_ok(const Terrain& t) {
    for (int z = 1; z <= 15; ++z) {
        for (int x = 1; x <= 15; ++x) {
            const int h = t.height(x, z);
            if (h < 28 || h > 50) return false;
            const auto b = t.biome(x, z, h);
            if (b != Biome::Ocean && b != Biome::DeepOcean) return false;
        }
    }
    return true;
}

template<class Terrain>
int ruin_height(const Terrain& t) {
    int base = 0;
    for (int z = 0; z <= 6; ++z) {
        for (int x = 9; x <= 15; ++x) {
            const int h = t.height(x, z);
            if (h < 62 || h > 72 || t.biome(x, z, h) != Biome::Beach) return -1;
            base = std::max(base, h);
        }
    }
    return base;
}

template<class Terrain>
bool treasure_ok(const Terrain& t) {
    const int h = t.height(8, 8);
    return h >= 62 && h <= 70 && t.biome(8, 8, h) == Biome::Beach;
}

}  // namespace mc::worldgen::sites
