#pragma once

#include <algorithm>
#include <cstdint>
#include <vector>

namespace mc::mobs {

// One protocol 774 status effect. Timers -1 and 1..INT_MAX are representable;
// an absent effect uses zero in the Java compare-and-set interface.
struct PotionState {
    std::uint8_t id{}, amplifier{}, flags{};
    std::int32_t ticks{};

    static constexpr std::uint8_t defaults = 6; // not ambient, particles and icon
    // Expiration cancelled by a listener. Retain the effect for the next
    // expiration attempt, but never replay its final damage/healing tick.
    static constexpr std::uint8_t deferred = 8;
    std::uint64_t pack() const noexcept {
        return (std::uint64_t{id} << 48) | (std::uint64_t{flags} << 40) |
               (std::uint64_t{amplifier} << 32) | static_cast<std::uint32_t>(ticks);
    }
    static PotionState unpack(std::uint64_t data) noexcept {
        return {static_cast<std::uint8_t>(data >> 48), static_cast<std::uint8_t>(data >> 32),
                static_cast<std::uint8_t>(data >> 40), static_cast<std::int32_t>(data)};
    }
    bool due(int interval, int age) const noexcept {
        if (ticks == 0) return false;
        if (amplifier >= 6) return true;
        const int period = interval >> amplifier;
        return !period || (ticks < 0 ? age : ticks) % period == 0;
    }
    std::uint64_t after_tick() const noexcept {
        if (ticks == 0 || ticks == 1) return 0;
        return pack() - (ticks > 0 ? 1 : 0);
    }
};

// Only queue rows that need a synchronous callback after mob simulation. Never
// call a plugin while traversing the dense pool: it can despawn or replace a mob.
struct PotionPulse {
    std::uint32_t wire;
    int slot;
    PotionState effect;
    bool apply;
};

struct PotionTimers {
    static constexpr int count = 40;
    static constexpr int speed = 0, slowness = 1, strength = 4, instant_health = 5,
        instant_damage = 6, jump_boost = 7, regeneration = 9, resistance = 10,
        fire_resistance = 11, water_breathing = 12, invisibility = 13, night_vision = 15,
        weakness = 17, poison = 18, wither = 19, glowing = 23, levitation = 24,
        luck = 25, slow_falling = 27, wind_charged = 35, weaving = 36, oozing = 37, infested = 38;
    static constexpr std::uint64_t arrows = (1ull << slowness) | (1ull << poison) | (1ull << weakness);
    static constexpr std::uint64_t potions = arrows | (1ull << speed) | (1ull << strength) |
        (1ull << jump_boost) | (1ull << regeneration) | (1ull << resistance) |
        (1ull << fire_resistance) | (1ull << water_breathing) | (1ull << invisibility) |
        (1ull << night_vision) | (1ull << luck) | (1ull << slow_falling) | (1ull << wind_charged) |
        (1ull << weaving) | (1ull << oozing) | (1ull << infested);
    static constexpr std::uint64_t allowed = potions | (1ull << instant_health) | (1ull << instant_damage) |
        (1ull << wither) | (1ull << glowing) | (1ull << levitation);

    // No entry allocation and no scans for unaffected mobs. Keep the short
    // list sorted to make sparse saves and API snapshots deterministic.
    std::uint64_t active{};
    std::vector<PotionState> entries;

    static bool supported(int id) noexcept {
        return id >= 0 && id < count && (allowed & (1ull << id));
    }
    static bool valid(PotionState row) noexcept {
        if (!supported(row.id) || row.flags >= 16) return false;
        if (row.flags & PotionState::deferred) return row.ticks == 0;
        return row.ticks >= 1 || row.ticks == -1;
    }
    static bool standard(PotionState row) noexcept {
        return row.id < count && (potions & (1ull << row.id)) && row.ticks > 0 && row.ticks <= 9600 &&
               row.amplifier <= 5 && row.flags == PotionState::defaults;
    }
    bool has(int id) const noexcept {
        return id >= 0 && id < count && (active & (1ull << id));
    }
    const PotionState* get(int id) const noexcept {
        if (has(id)) for (const auto& row : entries) if (row.id == id) return &row;
        return nullptr;
    }
    std::uint64_t query(int id) const noexcept {
        const auto* row = get(id);
        return row ? row->pack() : 0;
    }
    int level(int id) const noexcept {
        const auto* row = get(id);
        return row ? row->amplifier + 1 : 0;
    }
    bool erase(int id) noexcept {
        if (!has(id)) return false;
        const auto it = std::find_if(entries.begin(),entries.end(),[=](auto row){ return row.id == id; });
        if (it == entries.end()) return false;
        entries.erase(it);
        active &= ~(1ull << id);
        return true;
    }
    bool set(PotionState row) {
        if (!valid(row)) return false;
        auto it = entries.begin();
        while (it != entries.end() && it->id < row.id) ++it;
        if (it != entries.end() && it->id == row.id) *it = row;
        else entries.insert(it, row);
        active |= 1ull << row.id;
        return true;
    }
    // The existing projectile and MCMOB12 readers must retain their strict
    // input limits even when a newer host accepts extended command effects.
    bool put(int id, int remaining, int power) {
        if (!supported(id) || power < 0 || power > 5) return false;
        const PotionState row{static_cast<std::uint8_t>(id),static_cast<std::uint8_t>(power),
                              PotionState::defaults,remaining};
        return standard(row) && set(row);
    }
    bool due(int id, int interval, int age) const noexcept {
        const auto* row = get(id);
        return row && row->due(interval, age);
    }
    void advance(std::uint32_t wire, int slot, int age, bool poison_hit, bool regen_hit,
                 std::vector<PotionPulse>& pending) {
        std::size_t kept = 0;
        for (auto& row : entries) {
            const bool apply = row.ticks && ((row.id == poison && poison_hit) ||
                (row.id == regeneration && regen_hit) || row.id == instant_health ||
                row.id == instant_damage || (row.id == wither && row.due(40,age)));
            if (apply || row.ticks == 0 || row.ticks == 1) pending.push_back({wire,slot,row,apply});
            if (row.ticks == 0 || (row.ticks > 0 && !--row.ticks)) {
                active &= ~(1ull << row.id);
                continue;
            }
            if (&entries[kept] != &row) entries[kept] = row;
            ++kept;
        }
        if (kept != entries.size()) entries.resize(kept);
    }
    bool valid() const noexcept {
        std::uint64_t bits = 0;
        int previous = -1;
        for (const auto& row : entries) {
            if (!valid(row) || row.id <= previous) return false;
            previous = row.id;
            bits |= 1ull << row.id;
        }
        return bits == active;
    }
    bool wide() const noexcept {
        for (const auto& row : entries) if (!standard(row)) return true;
        return false;
    }
    bool extended() const noexcept {
        if (active & ~arrows) return true;
        for (const auto& row : entries) {
            if (row.amplifier || row.flags != PotionState::defaults || row.ticks < 1 ||
                row.ticks > (row.id == poison ? 100 : 600)) return true;
        }
        return false;
    }
    // Legacy observers read just three 16-bit durations.
    std::uint16_t duration16(int id) const noexcept {
        const auto* row = get(id);
        if (!row) return 0;
        return row->ticks < 0 || row->ticks > 65535 ? 65535 : static_cast<std::uint16_t>(row->ticks);
    }
    std::uint64_t packed() const noexcept {
        return duration16(slowness) | (std::uint64_t{duration16(poison)} << 16) |
               (std::uint64_t{duration16(weakness)} << 32);
    }
};

} // namespace mc::mobs
