// Cross-check the active land spawn palette against every pinned direct protocol.
// Keep this offline so existing worlds, loaded mobs and server configuration remain untouched.
#include "../src/net/protocol_compat.h"
#include "../src/world/mob_types.h"
#include "../src/world/spawn_rules.h"
#include "../src/world/worldgen.h"

#include <array>
#include <cstdint>
#include <filesystem>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
namespace spawn = mc::spawning;
namespace wire = mc::net::protocol_compat;

void check(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

std::size_t verify(int protocol, const std::filesystem::path& root) {
    constexpr auto species = std::size(spawn::index::names);
    std::array<bool, species> available{};
    std::shared_ptr<const wire::Tables> tables;
    if (protocol != 774) {
        std::string why;
        tables = wire::Tables::open(protocol, root / ("native" + std::to_string(protocol) + "-tables"), why);
        if (!tables) throw std::runtime_error(why);
    }
    std::cout << protocol << " unavailable:";
    for (std::size_t i = 0; i < species; ++i) {
        const auto* def = mc_mob_type_find(spawn::index::names[i]);
        check(def != nullptr, "spawn references unknown mob");
        available[i] = !tables || tables->client(wire::Registry::entity, def->id) >= 0;
        if (!available[i]) std::cout << ' ' << def->name;
        check(available[i] == (spawn::first_protocol[i] <= protocol), "entity registry and palette disagree");
    }
    std::size_t outcomes = 0;
    for (const auto& biome : spawn::index::biomes) {
        for (const auto pool : {biome.monsters, biome.creatures}) {
            std::vector<const spawn::index::Entry*> expected;
            for (unsigned roll = 0; roll < pool.total; ++roll) {
                const auto* entry = spawn::choose(pool, roll);
                check(entry && entry->species < species, "malformed source pool");
                if (available[entry->species]) expected.push_back(entry);
            }
            for (std::uint64_t roll = 0; roll <= 2ULL * pool.total; ++roll) {
                const auto* wanted = expected.empty() ? nullptr : expected[roll % expected.size()];
                check(spawn::choose_natural(pool, roll, protocol) == wanted, "chance or species changed");
                ++outcomes;
            }
        }
    }
    std::cout << " outcomes=" << outcomes << '\n';
    return outcomes;
}
} // namespace

int main(int argc, char** argv) {
    try {
        if (argc != 2 && argc != 3) return 2;
        if (argc == 3) {
            check(mc::worldgen::env_structure_protocol() == std::stoi(argv[2]), "bad palette option");
            return 0;
        }
        std::size_t outcomes = 0;
        for (int p = 755; p <= 778; ++p) outcomes += verify(p, argv[1]);
        std::cout << "PASS 24 protocols, " << std::size(spawn::index::names) << " species, "
                  << std::size(spawn::index::biomes) << " biomes, " << outcomes << " weighted choices\n";
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
