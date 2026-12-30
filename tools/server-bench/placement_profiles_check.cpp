// Compare the exact native lookup path with every row from PlacementProfileProbe.
#include "../../native/src/net/placement_profiles.h"

#include <fstream>
#include <iostream>
#include <limits>
#include <sstream>
#include <string>
#include <unordered_map>

int main(int argc, char** argv) {
    using namespace mc::net::placement;
    if (argc != 2) return 2;
    std::ifstream file(argv[1]);
    if (!file) return 2;
    std::unordered_map<std::string, std::uint32_t> defaults;
    std::size_t placed = 0, combined = 0;
    std::string line;
    constexpr std::uint32_t backgrounds[] = {0, 86, 90}; // Air, source water, level 4.
    constexpr float heights[] = {0.25f, 0.5f, 0.75f};
    if (source_water(0) || !source_water(86) || source_water(90)) return 1;
    while (std::getline(file, line)) {
        std::istringstream row(line);
        std::string type, name, text;
        if (!(row >> type >> name)) return 1;
        if (type == "sources") continue;
        std::uint32_t base = 0;
        int expected = 0;
        if (type == "place") {
            if (!(row >> text >> base) || !defaults.emplace(name, base).second) return 1;
            for (std::uint32_t water : backgrounds) for (float height : heights) {
                for (int face = 0; face < 6; ++face) for (int turn = 0; turn < 4; ++turn) {
                    const auto angle = static_cast<float>(turn * 90);
                    if (!(row >> expected) || oriented(base, water, face, angle, height) != expected ||
                            oriented(base, water, face, angle - 360, height) != expected ||
                            oriented(base, water, face, angle + 720, height) != expected) {
                        std::cerr << "Placement mismatch " << name << ' ' << face << ' ' << turn << '\n';
                        return 1;
                    }
                    ++placed;
                }
            }
        } else if (type == "stack") {
            if (!(row >> base) || !defaults.contains(name)) return 1;
            for (bool direct : {true, false}) for (bool sneak : {false, true}) {
                for (float height : heights) for (int face = 0; face < 6; ++face) {
                    if (!(row >> expected) ||
                            combine(defaults.at(name), base, face, height, direct, sneak) != expected) {
                        std::cerr << "Combination mismatch " << name << ' ' << base << ' ' << face << '\n';
                        return 1;
                    }
                    ++combined;
                }
            }
        } else return 1;
        if (row >> text) return 1;
    }
    const auto slab = defaults.at("oak_slab");
    const auto stairs = defaults.at("oak_stairs");
    const auto inf = std::numeric_limits<float>::infinity();
    if (oriented(slab, 0, -1, 0, 0) != rejected || oriented(slab, 0, 6, 0, 0) != rejected ||
        oriented(slab, 0, 5, 0, inf) != rejected || oriented(slab, 0, 5, inf, 0) != rejected ||
        oriented(0, 0, 5, 0, 0) != 0 || oriented(90000, 0, 1, 0, 0) != 0 ||
        combine(slab, defaults.at("stone_slab"), 1, 0, true, false) != 0 ||
        combine(slab, slab, -1, 0, true, false) != rejected ||
        combine(slab, slab, 5, inf, true, false) != rejected ||
        oriented(stairs, 0, 1, -45, 0) != oriented(stairs, 0, 1, 0, 0) ||
        oriented(stairs, 0, 1, 45, 0) != oriented(stairs, 0, 1, 90, 0)) return 1;
    std::cout << "materials=" << defaults.size() << " placements=" << placed << " combinations=" << combined << '\n';
    return defaults.size() == 320 && placed == 69120 && combined == 51840 ? 0 : 1;
}
