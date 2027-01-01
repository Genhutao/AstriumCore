#pragma once

#include <algorithm>
#include <cmath>
#include "mob_lifecycle.h"
#include "end_arena.h"

namespace mc::mobs::end {

struct Battle {
    int wire = 0;
    bool defeated = false;
    int phase = 10;
    int age = 0;
    int override_until = -1;
};

// Runs only on the host thread. The binding is a spawn source on the
// persistent record, never the numeric entity ID assigned in this session.
Battle state();
Arena& arena(int dimension = 2);
bool writable(int dimension = 2);
bool enter(SpawnGate gate, bool respawn = false);
bool mend(int wire, double expected, double amount);
bool change_phase(int wire, int phase);
bool backlash(int wire, double expected, double damage);
inline constexpr int cycle = 440;

struct Flight {
    double x, y, z;
    float yaw;
    int phase;
};

inline Flight path(int age) {
    // Leave a melee window on the podium, then climb to the inside of
    // the spike ring. Ease the radius and altitude at both joins. A full
    // orbit takes 15 seconds including takeoff and landing.
    const int t = age % cycle;
    if (t < 140) return {.5, 67.5, .5, 0.f, t < 80 ? 6 : t < 100 ? 7 : 5};
    const double blend = std::min({1., (t - 140) / 70., (cycle - t) / 70.});
    const double scale = blend * blend * (3. - 2. * blend);
    const double theta = (t - 140) * (6.283185307179586 / 300.);
    const double radius = 33. * scale;
    return {.5 + radius * std::cos(theta), 67.5 + (29. + 4.*std::sin(theta*2.)) * scale,
            .5 + radius * std::sin(theta), static_cast<float>((t - 140) * 1.2 - 180.),
            t < 210 ? 4 : t >= 370 ? 3 : t >= 245 && t < 270 ? 1 : 0};
}

} // namespace mc::mobs::end
