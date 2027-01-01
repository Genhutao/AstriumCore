#pragma once

#include <cstdint>
#include <filesystem>
#include <string>
#include <vector>

namespace mc::mobs {

inline constexpr int kCapacity = 512;

struct State {
    double x = 0, y = 0, z = 0;
    double vx = 0, vy = 0, vz = 0;
    float yaw = 0, pitch = 0;
    double health = 0;
    int age_ticks = 0, attack_cooldown = 0, out_of_range_ticks = 0;
    bool on_ground = false;
    int glow_ticks = 0;
};

// Persist the type key, never an entity-pool slot, ephemeral network ID or
// runtime pointer. net_type is diagnostic and cannot resolve an absent mod.
struct Record {
    std::string name;
    std::int32_t net_type = 0;
    State state;
};

std::filesystem::path save_path(const char* world_directory, int dimension);
bool load_records(const std::filesystem::path& path, int dimension, std::vector<Record>& records);
bool save_records(const std::filesystem::path& path, int dimension, const std::vector<Record>& records);

} // namespace mc::mobs
