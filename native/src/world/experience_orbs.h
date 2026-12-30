#pragma once

#include <array>
#include <cstdint>
#include <span>

// The host owns this table. Load before the first network tick, save after the
// last one. No connection thread or Java object retains a pointer to its rows.
extern "C" int mc_experience_load(const char* world_dir);
extern "C" int mc_experience_save(const char* world_dir);

namespace mc::experience {

// Stable on-disk tags and JNI values, independent of Paper enum ordinals.
enum class SpawnReason : std::uint8_t { player_death = 0, entity_death = 1, grindstone = 2 };

struct Orb {
    std::int32_t id = 0;
    std::int32_t dimension = 0;
    std::int32_t value = 0;
    std::int32_t count = 1;
    std::int32_t age = 0;
    std::array<std::uint8_t, 16> source{};
    std::array<std::uint8_t, 16> trigger{}; // Zero UUID if no responsible player was recorded.
    double x = 0, y = 0, z = 0;
    double vx = 0, vy = 0, vz = 0;
    bool grounded = false;
    bool changed = false;
    SpawnReason reason = SpawnReason::player_death;
};

constexpr std::size_t kCapacity = 4096;
constexpr int kLifetime = 6000;
// A connection can reserve one row without touching the tick-owned orb data.
// Commit publishes a value only after the corresponding inventory edit succeeds.
// Until then destruction releases the reservation (including failed/stale clicks).
class RewardTicket {
    bool held_ = false;
    int dimension_ = 0;
    double x_ = 0, y_ = 0, z_ = 0;
    std::array<std::uint8_t, 16> actor_{};
public:
    RewardTicket() = default;
    RewardTicket(const RewardTicket&) = delete;
    RewardTicket& operator=(const RewardTicket&) = delete;
    ~RewardTicket();
    bool reserve(int dimension, const std::uint8_t actor[16], double x, double y, double z);
    void commit(int amount);
    // Host tick only. The reservation protects a pending event while listeners run.
    bool commit_mob(int amount, const std::uint8_t source[16]);
};

bool can_award();
void drain_rewards();
std::span<Orb> active() noexcept;
bool award(int amount, int dimension, const std::uint8_t source[16], double x, double y, double z,
           const std::uint8_t* trigger = nullptr);
// The attraction vector points at the closest eligible player, or is zero.
// Returns false for paused (unloaded) or expired rows.
bool advance(Orb& orb, double dx, double dy, double dz);
void compact();

}  // namespace mc::experience
