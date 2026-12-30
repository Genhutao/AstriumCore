// Standalone comparison of the same native lookup functions used in PLAY.
#include "../../native/src/net/vertical_profiles.h"

#include <fstream>
#include <iostream>
#include <limits>
#include <sstream>
#include <string>
#include <unordered_map>

int main(int argc, char** argv) {
    using namespace mc::net::vertical;
    if (argc != 2) return 2;
    std::ifstream file(argv[1]);
    if (!file) return 2;
    if (!full_collision(1) || full_collision(0) || full_collision(86) ||
        full_collision(65536) || index_of(65536) || opposite(0) || is_lower(0)) return 1;
    const auto inf = std::numeric_limits<float>::infinity();
    if (sample(inf, 0, 0) || sample(0, inf, 0) || sample(0, 0, inf)) return 1;
    std::unordered_map<std::string, std::uint32_t> defaults;
    std::size_t states = 0, cases = 0;
    std::string line;
    constexpr float hit[] = {0.25f, 0.5f, 0.75f};
    while (std::getline(file, line)) {
        std::istringstream row(line);
        std::string kind, name;
        if (!(row >> kind >> name)) return 1;
        if (kind == "solid") continue;
        if (kind == "door" || kind == "flower") {
            std::uint32_t base = 0, bottom = 0, top = 0;
            if (!(row >> base) || !defaults.emplace(name, base).second) return 1;
            char comma = 0;
            for (int i = 0; i < (kind == "door" ? 32 : 1); ++i) {
                if (!(row >> bottom >> comma >> top) || comma != ',' || !is_lower(bottom) ||
                    is_lower(top) || opposite(top) != bottom || opposite(bottom) != top ||
                    !index_of(base) || index_of(base) != index_of(bottom) || index_of(base) != index_of(top)) {
                    std::cerr << "Pair mismatch " << name << ' ' << bottom << ' ' << top << '\n';
                    return 1;
                }
                states += 2;
            }
        } else if (kind == "values") {
            int turn = 0;
            bool power = false;
            if (!(row >> turn >> power)) return 1;
            const auto base = defaults.at(name);
            const auto side = [base](int choice) {
                return obstruction(base, choice >= 4 ? base : choice >= 2 ? 1U : 0U, choice & 1);
            };
            const int options = name.ends_with("_door") ? 6 : 1;
            for (int left = 0; left < options; ++left) for (int right = 0; right < options; ++right) {
                for (float x : hit) for (float z : hit) {
                    std::uint32_t expected = 0;
                    const auto yaw = static_cast<float>(turn * 90);
                    const auto input = sample(yaw, x, z);
                    if (!(row >> expected) || !expected || input != sample(yaw - 720, x, z) ||
                        lower(base, input, power, side(left), side(right)) != expected) {
                        std::cerr << "Placement mismatch " << name << ' ' << turn << ' ' << left
                                  << ' ' << right << ' ' << x << ' ' << z << '\n';
                        return 1;
                    }
                    ++cases;
                }
            }
        } else return 1;
        if (row >> name) return 1;
    }
    const auto oak = defaults.at("oak_door");
    if (lower(oak, 0, false, 0, 0) || lower(oak, 37, false, 0, 0) ||
        lower(oak, 1, true, -1, 0) || lower(oak, 1, false, 0, 6) ||
        obstruction(oak, defaults.at("birch_door"), 0) || obstruction(oak, opposite(oak), 0)) return 1;
    std::cout << "materials=" << defaults.size() << " states=" << states << " samples=" << cases << '\n';
    return defaults.size() == 26 && states == 1354 && cases == 54792 ? 0 : 1;
}
