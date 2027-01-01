#pragma once

#include <algorithm>
#include <cmath>
#include "mob_lifecycle.h"

namespace mc::mobs::end {

struct Battle {
    int wire = 0;
    bool defeated = false;
    int phase = 10;
    bool exit_checked = false;
};

// Runs only on the host thread. The binding is a spawn source on the
// persistent record, never the numeric entity ID assigned in this session.
Battle state();
void exit_opened();
bool enter(SpawnGate gate);

struct Flight {
    double x, y, z;
    float yaw;
    int phase;
};

inline Flight path(int age) {
    // Start stationary, take off, circle over the four central chunks,
    // then descend to melee height. Smooth the orbit radius at both joins.
    const int t = age % 300;
    if (t < 140) return {.5, 101., .5, 0.f, 6};
    const double blend = std::min({1., (t - 140) / 32., (300 - t) / 32.});
    const double scale = blend * blend * (3. - 2. * blend);
    const double theta = (t - 140) * (6.283185307179586 / 160.);
    const double radius = 11. * scale;
    return {.5 + radius * std::cos(theta), 101. + 12. * scale,
            .5 + radius * std::sin(theta), static_cast<float>((t - 140) * 2.25 - 180.),
            t < 172 ? 4 : t >= 268 ? 3 : 0};
}

} // namespace mc::mobs::end
