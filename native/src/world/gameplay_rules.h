#pragma once

#include <stdint.h>

// Optional level.dat fields. Keep the layouts of mc_leveldat and
// mc_ws_leveldat_patch fixed for existing C clients.
typedef struct mc_gameplay_values {
    uint32_t present;
    int32_t value[32];
} mc_gameplay_values;

#ifdef __cplusplus
#include <array>
#include <string_view>

namespace mc::rules {

enum class Id : unsigned {
    DrowningDamage, FallDamage, FireDamage, FreezeDamage,
    EnterNether, PortalCreativeDelay, PortalDefaultDelay,
    WaterSourceConversion, LavaSourceConversion, SpawnMonsters, PlayersSleepingPercentage,
    EnderPearlsVanishOnDeath, EntityDrops, MobGriefing, BlockExplosionDropDecay, MobExplosionDropDecay,
    ForgiveDeadPlayers, UniversalAnger, MaxEntityCramming,
    Count
};

struct Spec {
    const char* path;
    const char* legacy;
    int32_t initial;
    bool integer = false;

    constexpr bool valid(int value) const {
        return value >= 0 && (integer || value <= 1);
    }
};

inline constexpr std::array<Spec, static_cast<unsigned>(Id::Count)> specs{{
    {"drowning_damage", "drowningDamage", 1},
    {"fall_damage", "fallDamage", 1},
    {"fire_damage", "fireDamage", 1},
    {"freeze_damage", "freezeDamage", 1},
    {"allow_entering_nether_using_portals", nullptr, 1},
    {"players_nether_portal_creative_delay", "playersNetherPortalCreativeDelay", 0, true},
    {"players_nether_portal_default_delay", "playersNetherPortalDefaultDelay", 80, true},
    {"water_source_conversion", "waterSourceConversion", 1},
    {"lava_source_conversion", "lavaSourceConversion", 0},
    {"spawn_monsters", "spawnMonsters", 1},
    {"players_sleeping_percentage", "playersSleepingPercentage", 100, true},
    {"ender_pearls_vanish_on_death", "enderPearlsVanishOnDeath", 1},
    {"entity_drops", "doEntityDrops", 1},
    {"mob_griefing", "mobGriefing", 1},
    {"block_explosion_drop_decay", "blockExplosionDropDecay", 1},
    {"mob_explosion_drop_decay", "mobExplosionDropDecay", 1},
    {"forgive_dead_players", "forgiveDeadPlayers", 1},
    {"universal_anger", "universalAnger", 0},
    {"max_entity_cramming", "maxEntityCramming", 24, true},
}};
static_assert(specs.size() < 32);
inline constexpr uint32_t valid_mask = (uint32_t{1} << specs.size()) - 1;

inline constexpr Id find(std::string_view path) {
    for (unsigned i = 0; i < specs.size(); ++i) {
        if (path == specs[i].path) return static_cast<Id>(i);
    }
    return Id::Count;
}

inline constexpr bool contains(const mc_gameplay_values& values, unsigned i) {
    return (values.present & (uint32_t{1} << i)) != 0;
}

inline void put(mc_gameplay_values& values, unsigned i, int value) {
    values.value[i] = value;
    values.present |= uint32_t{1} << i;
}

// Set once during host startup. Reads in the hot path are atomic, and
// concurrent writes are coordinated with the level.dat dirty snapshot.
void initialize(const mc_gameplay_values& initial);
int get(Id key) noexcept;
bool set(Id key, int value);
mc_gameplay_values pending();
void acknowledge(const mc_gameplay_values& saved);
inline bool enabled(Id key) noexcept { return get(key) == 1; }

} // namespace mc::rules
#endif
