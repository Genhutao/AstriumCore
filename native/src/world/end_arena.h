#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <vector>
#include "ship_frame.h"

// Dimension-local state. The host thread owns all mutations. The disk
// representation is explicit in mob_storage.cpp, never a dump of this layout.
namespace mc::mobs::end {
inline constexpr std::size_t kMaxCrystals = 512;
inline constexpr int kMaxGateways = 20;
inline constexpr int kDeathTime = 200;
enum Flags : unsigned char {
    Base = 1, Beam = 2, Invulnerable = 4, Ritual = 8, Tower = 16
};
enum Phase : unsigned char {
    Start, Preparing, Pillars, Summoning, Finished, None
};
inline constexpr int duration(Phase phase) noexcept {
    switch (phase) {
        case Start: return 1;
        case Preparing: return 100;
        case Pillars: return 400;
        case Summoning: return 100;
        case Finished: return 1;
        default: return 0;
    }
}

struct Crystal {
    int x{}, y{}, z{}; // supporting block
    unsigned char flags = 0;
    unsigned char origin = 0;
    int bx{}, by{}, bz{};
    int wire{}; // session only
    void aim(int tx, int ty, int tz) noexcept {
        flags |= Beam;
        bx = tx; by = ty; bz = tz;
    }
    void clear_beam() noexcept {
        flags &= ~Beam;
        bx = by = bz = 0;
    }
    bool valid(int dimension) const noexcept {
        if (x < -30000000 || x >= 30000000 || z < -30000000 || z >= 30000000 ||
            y < (dimension ? 0 : -64) || y >= (dimension ? 255 : 319) ||
            flags > 31 || origin > 2 || (dimension != 2 && ((flags & (Tower|Ritual)) || origin != 1)) ||
            ((flags & Tower) && (flags & Ritual))) return false;
        return flags & Beam ? (bx >= -30000000 && bx <= 30000000 && bz >= -30000000 && bz <= 30000000 &&
                by >= -2048 && by <= 2047) : (!bx && !by && !bz);
    }
    bool overlaps(int px, int py, int pz) const noexcept {
        return std::abs(x - px) < 2 && std::abs(z - pz) < 2 && std::abs(y - py) < 2;
    }
};

struct Death {
    std::uint16_t remaining = 0;
    double x{}, y{}, z{};
    float yaw{};
    int xp = 0;
    std::array<std::uint8_t,16> attacker{}, source{};
    int wire{}; // visual only. A restored sequence never reuses the old ID.
    double visual_y() const noexcept { return y + .1 * (kDeathTime - remaining); }
};

// Active effects belong to the same generation as their dragon. Spawn
// IDs are per connection lifetime and are never written to the world.
enum BreathKind : std::uint8_t { BreathPool, Fireball, FireballPool };
struct Breath {
    BreathKind kind{};
    double x{}, y{}, z{}, vx{}, vy{}, vz{};
    float radius{};
    std::uint16_t age{};
    int wire{};
    bool removed{};
    bool dirty = true;
    int lifetime() const noexcept {
        return kind == BreathPool ? 220 : kind == FireballPool ? 620 : 200;
    }
    bool valid() const noexcept {
        if (kind > FireballPool || age >= lifetime() || removed ||
            !(std::abs(x) <= 1024 && std::abs(z) <= 1024 && y >= 0 && y <= 255)) return false;
        if (kind == Fireball) {
            const auto speed2 = vx*vx+vy*vy+vz*vz;
            return radius==0 && speed2>0 && speed2<=4.01;
        }
        return !vx && !vy && !vz && radius>=.5f && radius<=7.01f;
    }
};
inline constexpr std::size_t kMaxBreaths = 32;

struct Arena {
    std::vector<Crystal> crystals;
    std::vector<Breath> breaths;
    int last_phase = -1;
    bool previous = false; // historical first kill, including during subsequent fights
    bool podium = false, open = false, seeded = false;
    bool check_ritual = false;
    std::uint8_t gateways = 0;
    // City generation is independent of the dragon ritual. mob_storage
    // writes this ledger even before the central arena is initialized.
    std::uint16_t city_sites = 0;
    ShipFrame ship_frame;
    Phase phase = None;
    std::uint16_t elapsed = 0;
    Death death;
    // Never saved: ready is set only after the central chunks are resident.
    bool ready = false;
    bool legacy = false;

    bool persistent() const noexcept {
        // An untouched v6 defeat has not had its old high exit migrated yet.
        // Keep the legacy marker across saves without End visitors.
        return (previous && !legacy) || podium || seeded || gateways || phase != None || death.remaining ||
               check_ritual || !crystals.empty() || !breaths.empty();
    }
    Crystal* find(int wire) noexcept {
        if (wire <= 0) return nullptr;
        for (auto& c : crystals) if (c.wire == wire) return &c;
        return nullptr;
    }
    void reset_towers() noexcept {
        for (auto& c : crystals) if (c.flags & Tower) {
            c.flags &= ~Invulnerable;
            c.clear_beam();
        }
    }
    void abort() noexcept {
        phase = None;
        elapsed = 0;
        check_ritual = false;
        for (auto& c : crystals) if (c.flags & Ritual) {
            c.flags &= ~Ritual;
            c.clear_beam();
        }
        reset_towers();
    }
    bool valid(int dimension, bool defeated, bool bound) const noexcept {
        if (breaths.size() > kMaxBreaths || (!breaths.empty() && (!bound || dimension != 2))) return false;
        for (const auto& b : breaths) if (!b.valid()) return false;
        if (crystals.size() > kMaxCrystals || gateways > kMaxGateways || phase > None ||
            (phase == None ? elapsed != 0 : (elapsed >= duration(phase) || !defeated || !podium)) ||
            (open && !podium) || (defeated && bound)) return false;
        if (dimension != 2 && (previous || podium || seeded || gateways || phase != None ||
             death.remaining || check_ritual || defeated || bound)) return false;
        if (death.remaining && (!defeated || phase != None || death.remaining > kDeathTime ||
            !(std::abs(death.x) < 128.) || !(std::abs(death.z) < 128.) ||
            !(death.y > 0. && death.y < 256.) || !std::isfinite(death.yaw) || death.xp < 0)) return false;
        std::size_t ritual = 0, towers = 0;
        for (std::size_t i=0; i<crystals.size(); ++i) {
            const auto& c = crystals[i];
            if (!c.valid(dimension)) return false;
            if (c.flags & Ritual) ++ritual;
            if (c.flags & Tower) ++towers;
            for (std::size_t j=0; j<i; ++j)
                if (crystals[j].overlaps(c.x,c.y,c.z)) return false;
        }
        return towers <= 10 && (phase == None ? !ritual : ritual >= 4);
    }
};
} // namespace mc::mobs::end
