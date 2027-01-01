#pragma once

#include <array>
#include <cstdint>
#include "mob_lifecycle.h"
#include "mob_head.h"
#include "creeper.h"
#include "end_arena.h"
#include <filesystem>
#include <string>
#include <vector>

namespace mc::mobs {

inline constexpr int kCapacity = 512;

struct ArrowEffects {
    std::uint16_t slowness{}, poison{}, weakness{};
    bool valid() const noexcept { return slowness<=600 && poison<=100 && weakness<=600; }
    std::uint64_t packed() const noexcept {
        return slowness | (std::uint64_t{poison}<<16) | (std::uint64_t{weakness}<<32);
    }
};

struct State {
    double x = 0, y = 0, z = 0;
    double vx = 0, vy = 0, vz = 0;
    float yaw = 0, pitch = 0;
    double health = 0;
    int age_ticks = 0, attack_cooldown = 0, out_of_range_ticks = 0;
    bool on_ground = false;
    int glow_ticks = 0;
    ArrowEffects tipped;
    // Neutral monsters remember an account, never a player wire or pool slot.
    std::array<std::uint8_t,16> anger_target{};
    int anger_ticks{};
    // Remaining time only while on disk or waiting for a chunk. The live
    // entity uses combat_state::fire_until_tick, shared with Bukkit.
    int fire_ticks = 0;
    HeadState head;
    creeper::Settings explosive;
    // Newborns (egg or breeding) keep their remaining loaded growth ticks.
    // Chickens additionally remember their cold/temperate/warm variant.
    std::uint16_t growth_ticks = 0;
    std::uint8_t hatched = 0; // 0 other, 1 standard, 2 cold, 3 warm
    Origin origin = Origin::legacy;
    // MCMOBS5 stores one active timer and the protocol 774 food ID. The
    // short-lived pair/route uses session-local entity IDs and is rebuilt.
    std::uint16_t cooldown = 0, love_ticks = 0, love_item = 0;
    std::array<std::uint8_t,16> breeder{};
    double size_scale() const noexcept { return growth_ticks ? .5 : 1.; }
};

// Persist the type key, never an entity-pool slot, ephemeral network ID or
// runtime pointer. net_type is diagnostic and cannot resolve an absent mod.
struct Record {
    std::string name;
    std::int32_t net_type = 0;
    State state;
};

std::filesystem::path save_path(const char* world_directory, int dimension);
bool load_records(const std::filesystem::path& path, int dimension, std::vector<Record>& records, bool* defeated = nullptr,
                  end::Arena* arena = nullptr);
bool save_records(const std::filesystem::path& path, int dimension, const std::vector<Record>& records, bool defeated = false,
                  const end::Arena* arena = nullptr);

} // namespace mc::mobs
