#pragma once

#include <cstdint>

namespace mc::mobs::blaze {
inline constexpr int type = 14;
inline constexpr double range_sq = 48. * 48.;
inline constexpr double melee_sq = 2. * 2.;
inline constexpr double eye = 1.53;
inline constexpr int charge_ticks = 60;
inline constexpr int interval = 6;
inline constexpr int recovery = 100;

// A charge belongs to one visible player. Use the same remaining time
// as melee, so closing the distance cannot grant an extra attack.
struct Volley {
    std::uint8_t stage = 0;
    bool charging() const noexcept { return stage != 0; }
    bool advance(int& cooldown, bool visible, bool changed) noexcept {
        if ((!visible || changed) && charging()) {
            if (stage == 1) cooldown = 0;
            stage = 0;
        }
        if (!visible || cooldown > 0) return false;
        if (++stage == 1) {
            cooldown = charge_ticks;
            return false;
        }
        if (stage <= 4) {
            cooldown = interval;
            return true;
        }
        stage = 0;
        cooldown = recovery;
        return false;
    }
};
} // namespace mc::mobs::blaze
