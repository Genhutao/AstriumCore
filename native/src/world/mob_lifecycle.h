#pragma once

#include <cstdint>

namespace mc::mobs {

// Persistent numeric values. The Java mapping is explicit and independent of
// the ordinal values in CreatureSpawnEvent.SpawnReason.
enum class Origin : std::uint8_t {
    legacy = 0, natural = 1, command = 2, egg = 3, breeding = 4, end_battle = 5, spawner = 6, potion = 7, village = 8, build_wither = 9, end_city = 10
};
using SpawnGate = bool (*)(int dimension, int wire, int origin);

} // namespace mc::mobs
