#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>

// Entity and item ids refer to the internal 1.21.11 registry. The connection
// adapter translates the published entities, never the saved encounter mask.
namespace mc::mobs::shulker {

inline constexpr int type = 112;
inline constexpr int bullet_type = 113;
inline constexpr int shell = 1304;
inline constexpr double range_sq = 20. * 20.;
inline constexpr double max_health = 30.;

struct Site { int x, y, z; };
inline constexpr std::array<Site, 10> sites{{
    {103, 64, 105}, {105, 64, 105}, {103, 69, 105}, {105, 69, 105},
    {103, 75, 103}, {105, 75, 103}, {103, 81, 105}, {105, 81, 105},
    {117, 65, 101}, {123, 65, 106}
}};
inline constexpr std::uint16_t all_sites = (1u << sites.size()) - 1;
inline constexpr std::uint16_t tower = 0xff;
inline constexpr std::uint16_t ship = all_sites ^ tower;

inline bool ledger_ok(std::uint16_t visited, int dimension, unsigned live) noexcept {
    if ((visited & ~all_sites) || (visited && dimension != 2)) return false;
    unsigned n = 0;
    for (; visited; visited >>= 1) n += visited & 1u;
    return live <= n;
}

inline constexpr bool shell_roll(std::uint32_t value, int looting) noexcept {
    return (value & 15u) < 8u + static_cast<unsigned>(std::clamp(looting, 0, 8));
}

// A closed shell gives 20 points of armour and no toughness. Damage which
// bypasses armour and the immunity to arrows are selected by the caller.
inline double armored(double damage) noexcept {
    if (!(damage > 0.) || !std::isfinite(damage)) return 0.;
    return damage * (1. - std::max(4., 20. - damage / 2.) / 25.);
}

struct Scan {
    std::uint16_t eligible = 0;
    std::uint64_t retry = 0;
    bool identified = false;
};

struct Attack {
    int target = 0;
    bool opened() const noexcept { return target != 0; }

    // The attack delay is on the mob, not the player. It survives unloads.
    // Losing line of sight closes the shell and stops new projectiles.
    bool advance(int player, int& delay) noexcept {
        if (player <= 0) {
            target = 0;
            return false;
        }
        if (target != player) {
            target = player;
            delay = std::max(delay, 20);
            return false;
        }
        return delay == 0;
    }

    static constexpr int recovery(std::uint32_t random) noexcept {
        return 20 + static_cast<int>(random % 10u) * 10;
    }
};

} // namespace mc::mobs::shulker
