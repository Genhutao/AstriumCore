// Standalone checks of deterministic boundaries used by the live TCP probe.
#include "../../native/src/world/trial_potions.h"
#include <cassert>
#include <cstdio>
#include <limits>

int main() {
    using namespace mc::mobs::trials;
    assert(slime_count(0, 1000) == 2);
    assert(slime_count(1, 0) == 1);
    assert(slime_count(24, 23) == 1);
    assert(slime_count(24, 24) == 0);
    assert(slime_count(24, 25) == 0);
    assert(slime_count((std::numeric_limits<int>::max)(), 0) == 2);
    assert(infested_count(.1, 0) == 1);
    assert(infested_count(.1, 1) == 2);
    assert(infested_count(std::nextafter(.1, 1.), 1) == 0);
    int once = 0, twice = 0;
    for (unsigned i = 0; i < 10000; ++i) {
        const auto n = infested_count((i + .5) / 10000., i);
        once += n == 1;
        twice += n == 2;
    }
    assert(once == 500 && twice == 500);
    for (int pitch = -90; pitch <= 90; pitch += 5)
        for (int yaw = -180; yaw <= 180; yaw += 10)
            for (int i = 0; i <= 20; ++i) {
                auto p = silverfish_velocity(float(yaw), float(pitch), .05 * i);
                double v = (p.x*p.x + p.z*p.z)/.09 + p.y*p.y/.2025;
                assert(std::abs(v - 1.) < 1e-12);
                const double turn = yaw * 3.14159265358979323846 / 180.;
                assert(p.z*std::cos(turn) - p.x*std::sin(turn) >= -1e-12);
                assert(p.y * pitch <= 0);
            }
    std::puts("PASS trial potion limits, exact probability edges and 28749 launch vectors");
}
