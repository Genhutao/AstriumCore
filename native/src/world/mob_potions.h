#pragma once

#include <array>
#include <bit>
#include <cstdint>

namespace mc::mobs {

// Protocol 774 effect IDs, shared by tipped arrows and registered potions.
// A zero mask is the common case and costs no per-effect scan each tick.
struct PotionTimers {
    static constexpr int count = 40;
    static constexpr int speed = 0, slowness = 1, strength = 4, jump_boost = 7,
        regeneration = 9, resistance = 10, fire_resistance = 11, water_breathing = 12,
        invisibility = 13, night_vision = 15, weakness = 17, poison = 18,
        luck = 25, slow_falling = 27, wind_charged = 35, weaving = 36, oozing = 37, infested = 38;
    static constexpr std::uint64_t arrows = (1ull << slowness) | (1ull << poison) | (1ull << weakness);
    static constexpr std::uint64_t allowed = arrows | (1ull << speed) | (1ull << strength) |
        (1ull << jump_boost) | (1ull << regeneration) | (1ull << resistance) |
        (1ull << fire_resistance) | (1ull << water_breathing) | (1ull << invisibility) |
        (1ull << night_vision) | (1ull << luck) | (1ull << slow_falling) | (1ull << wind_charged) |
        (1ull << weaving) | (1ull << oozing) | (1ull << infested);

    std::uint64_t active{};
    std::array<std::uint16_t, count> ticks{};
    std::array<std::uint8_t, count> amplifier{};

    int level(int id) const noexcept { return ticks[id] ? amplifier[id] + 1 : 0; }
    bool put(int id, int remaining, int power) noexcept {
        if (id < 0 || id >= count || !(allowed & (1ull << id)) || remaining < 1 || remaining > 9600 ||
            power < 0 || power > 5) return false;
        ticks[id] = static_cast<std::uint16_t>(remaining);
        amplifier[id] = static_cast<std::uint8_t>(power);
        active |= 1ull << id;
        return true;
    }
    bool due(int id, int interval) const noexcept {
        if (!ticks[id]) return false;
        const int period = interval >> amplifier[id];
        return !period || ticks[id] % period == 0;
    }
    void advance() noexcept {
        for (auto bits = active; bits; bits &= bits - 1) {
            const int id = std::countr_zero(bits);
            if (--ticks[id] == 0) {
                amplifier[id] = 0;
                active &= ~(1ull << id);
            }
        }
    }
    bool valid() const noexcept {
        if (active & ~allowed) return false;
        for (int i = 0; i < count; ++i) {
            if (ticks[i] > 9600 || amplifier[i] > 5 || (!ticks[i] && amplifier[i]) ||
                static_cast<bool>(active & (1ull << i)) != (ticks[i] != 0)) return false;
        }
        return true;
    }
    bool extended() const noexcept {
        return (active & ~arrows) || amplifier[slowness] || amplifier[poison] || amplifier[weakness] ||
               ticks[slowness] > 600 || ticks[poison] > 100 || ticks[weakness] > 600;
    }
    std::uint64_t packed() const noexcept {
        return ticks[slowness] | (std::uint64_t{ticks[poison]} << 16) | (std::uint64_t{ticks[weakness]} << 32);
    }
};

} // namespace mc::mobs
