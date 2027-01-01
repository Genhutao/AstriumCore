#pragma once

#include <algorithm>
#include <cstdint>
#include <string_view>

#include "furnace_data.h"
#include "mob_storage.h"

namespace mc::mobs::breeding {

inline constexpr int growth = 24000;
inline constexpr int cooldown = 6000;
inline constexpr int love = 600;
inline constexpr int approach = 60;
inline constexpr double search_sq = 8.0 * 8.0;
inline constexpr double contact_sq = 3.0 * 3.0;

// Only animals with ordinary, direct live births and a food interaction.
// Egg layers with a separate laying goal, taming prerequisites and special
// products (e.g. a sniffer egg) need their own lifecycle before admission.
inline const char* food_tag(std::string_view species) noexcept {
    if (species.starts_with("minecraft:")) species.remove_prefix(10);
    if (species == "cow" || species == "mooshroom") return "cow_food";
    if (species == "pig") return "pig_food";
    if (species == "sheep") return "sheep_food";
    if (species == "chicken") return "chicken_food";
    if (species == "rabbit") return "rabbit_food";
    if (species == "goat") return "goat_food";
    if (species == "armadillo") return "armadillo_food";
    if (species == "bee") return "bee_food";
    if (species == "camel") return "camel_food";
    if (species == "fox") return "fox_food";
    if (species == "ocelot") return "ocelot_food";
    if (species == "strider") return "strider_food";
    return nullptr;
}

inline bool food(std::string_view species, int id) noexcept {
    if (id <= 0 || id > UINT16_MAX) return false;
    const char* tag = food_tag(species);
    const char* name = furnace_item_name_by_id(id);
    return tag && name && furnace_item_in_tag(tag, name);
}

inline void reset(State& animal) noexcept {
    animal.love_ticks = 0;
    animal.love_item = 0;
    animal.breeder = {};
}

inline bool available(const State& animal) noexcept {
    return !animal.cooldown && !animal.love_ticks;
}

inline bool feed(State& animal, int item, const std::uint8_t* player, int duration) noexcept {
    if (!available(animal) || item <= 0 || item > UINT16_MAX) return false;
    if (animal.growth_ticks) {
        // getSpeedUpSecondsWhenFeeding first rounds the remaining duration
        // down to whole seconds, then takes 10% rounded down to seconds.
        animal.growth_ticks -= static_cast<std::uint16_t>((animal.growth_ticks / 200) * 20);
        return true;
    }
    if (duration <= 0 || duration > love || !player) return false;
    animal.love_ticks = static_cast<std::uint16_t>(duration);
    animal.love_item = static_cast<std::uint16_t>(item);
    std::copy_n(player, animal.breeder.size(), animal.breeder.begin());
    return true;
}

// A partner is an ephemeral wire ID, never written to disk. Only a mutual
// match advances and only its lower ID can enqueue a birth in a given tick.
struct Courtship {
    std::uint32_t partner = 0;
    std::uint8_t elapsed = 0;
    std::uint8_t retry = 0;

    bool advance(std::uint32_t me, double distance_sq) noexcept {
        if (!partner || me >= partner) return false;
        if (retry) {
            --retry;
            return false;
        }
        if (elapsed < approach) ++elapsed;
        return elapsed >= approach && distance_sq < contact_sq;
    }
};

inline void settle(State& animal, bool accepted) noexcept {
    reset(animal);
    if (accepted) animal.cooldown = cooldown;
}

inline void age(State& animal) noexcept {
    if (animal.growth_ticks) --animal.growth_ticks;
    else if (animal.cooldown) --animal.cooldown;
    else if (animal.love_ticks) {
        --animal.love_ticks;
        if (!animal.love_ticks) reset(animal);
    }
}

inline double distance_sq(const State& a, const State& b) noexcept {
    const auto dx = a.x - b.x, dy = a.y - b.y, dz = a.z - b.z;
    return dx * dx + dy * dy + dz * dz;
}

} // namespace mc::mobs::breeding
