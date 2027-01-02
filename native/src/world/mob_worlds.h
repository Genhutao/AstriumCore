#pragma once

#include <array>
#include <cstdint>
#include <vector>
#include "mobs.h"
#include "mob_lifecycle.h"
#include "mob_potions.h"

namespace mc::projectiles { struct Arrow; }

namespace mc::mobs {

// Internal host interfaces. The existing C functions retain overworld defaults.
int summon(int dimension, const char* type, double x, double y, double z, SpawnGate gate = nullptr);
// Valid only while the main thread is dispatching this specific pending mob.
bool spawner_source(int dimension, int wire, int& x, int& y, int& z) noexcept;
bool needs_tick(int dimension);
inline double size_scale(const mc_mob_view& mob) noexcept {
    if (mob.net_type == 117 && (mob.flags & MC_MOB_SLIME_MEDIUM)) return 2.;
    return (mob.flags & MC_MOB_FLAG_BABY) ? .5 : 1.;
}
// A negative limit requests the chance-based Infested reaction. Otherwise
// the limit is max_entity_cramming, with zero meaning no cap for Oozing.
int trial_offspring(int dimension, int limit, double x, double y, double z, double width, double height,
                    float yaw, float pitch, SpawnGate gate);
void trial_infest(int dimension, const mc_mob_view& victim, SpawnGate gate);
// A pending spawn reserves a real pool slot. It remains invisible to public
// snapshots until CreatureSpawnEvent succeeds on the host thread.
int begin_hatch(int dimension, const char* type, double x, double y, double z, float yaw,
                int face, bool ageable, std::uint8_t variant);
bool finish_spawn(std::uint32_t wire, bool published);
// Host thread only. The network layer checks the interaction ray, channel,
// held slot and any plugin decisions before committing the staged change.
struct FeedPlan {
    int dimension = -1, item = 0;
    std::uint32_t wire = 0;
    bool baby = false;
    std::uint64_t revision = 0;
    int age = 0;
    bool operator==(const FeedPlan&) const = default;
};
bool plan_feed(int dimension, std::uint32_t wire, int item, FeedPlan& plan);
bool commit_feed(const FeedPlan& plan, const std::uint8_t breeder[16], int love_ticks = 600);
bool breed_cause(int dimension, std::uint32_t wire, std::uint8_t out[16]);

// Drain immediately after tick, before constructing network snapshots. A
// pending child is queryable only by exact ID during synchronous callbacks.
// finish_breed(false) implements an event veto. defer_breed is for temporary
// resource pressure, when no event ran and the parents may retry later.
struct Breed {
    int dimension = -1, item = 0, experience = 0;
    std::uint32_t first = 0, second = 0, child = 0;
    std::array<std::uint8_t, 16> breeder{};
    double x = 0, y = 0, z = 0;
};
bool begin_breed(int dimension, Breed& row);
bool finish_breed(const Breed& row, bool accepted);
void defer_breed(const Breed& row);

// Damage targets exist only on the host thread. A vanilla dragon owns one
// pool entry and eight additional client-side wire IDs, in packet order.
inline constexpr int kDragonType = 43;
inline constexpr int kGhastType = 57;
inline constexpr int kDragonParts = 8;
struct HitBox {
    double x = 0, y = 0, z = 0, width = 0, height = 0; // bottom centre
    int part = 0; // wire offset; zero = ordinary target or direct body hit
};
// Only the interaction packet uses the viewer's local part ID scheme.
// Server-side callers always use the canonical protocol 774 offsets.
bool lookup_hit(std::uint32_t target, int& dimension, mc_mob_view& parent, HitBox& box,
                int viewer_protocol = 774);
bool hit_box(const mc_mob_view& parent, int part, HitBox& box);
void dragon_pose(std::uint32_t wire, bool sitting, float y_rot_a = 0.f);
bool dragon_sitting(std::uint32_t wire);
bool dragon_boxes(const mc_mob_view& parent, std::array<HitBox,kDragonParts>& boxes);
double dragon_contact(const projectiles::Arrow& arrow, const mc_mob_view& parent, int& part);
double dragon_damage(int part, double raw) noexcept;

// A negative impulse preserves mc_mobs_player_attack's legacy velocity handling.
// Damage is already resolved (including dragon part scaling) by the caller.
int player_hit(mc_bridge* bridge, std::uint32_t wire, int attacker, double damage,
               double ax, double ay, double az, double impulse, int looting, int smelts,
               double* out_health, int* out_killed, int* out_slot,
               bool handled_loot = false, double revive_health = 0.0, double eye_height = 1.62,
               const projectiles::Arrow* arrow = nullptr, int part = 0,
               int attacker_wire = 0, const std::uint8_t* attacker_uuid = nullptr,
               bool* infested = nullptr);
// A ranged contact has already been swept on the host tick. Validate its
// exact actor snapshot again after all synchronous damage/death listeners.
int impact_hit(mc_bridge* bridge, int dimension, const mc_mob_view& expected, int source_slot,
               double damage, double impulse, double dx, double dz, bool handled_loot,
               double revive_health, bool* infested = nullptr);
// Raw (id, min, max) triples. Only used when the Java loot table is unavailable.
std::vector<std::int32_t> fallback_drops(const char* name);
bool lookup(std::uint32_t wire, int& dimension, mc_mob_view& out);
// Tick-thread Bukkit query. Zero selects all loaded rows in the dimension.
void plugin_snapshot(int dimension, std::uint32_t wanted, std::vector<std::int64_t>& rows,
                     bool traits = false);
// A listener may have removed the actor or changed its velocity in the meantime.
bool replace_motion(const mc_mob_view& expected, double x, double y, double z);
bool mark_glowing(const mc_mob_view& expected, int duration);
bool apply_arrow_effect(const mc_mob_view& expected, int kind);
std::uint64_t arrow_effects(std::uint32_t wire);
bool potion_effect(const mc_mob_view& expected, int effect, int duration, int amplifier);
bool potion_heal(const mc_mob_view& expected, double amount);
int potion_snapshot(std::uint32_t wire, std::int32_t* result, int capacity);
int potion_states(int dimension, std::uint32_t wire, std::int64_t* result, int capacity);
std::int64_t potion_state(int dimension, std::uint32_t wire, int effect);
bool update_potion(int dimension, std::uint32_t wire, int effect, std::uint64_t expected, std::uint64_t next);
const std::vector<PotionPulse>& potion_pulses(int dimension);
// C++-only parallel data keeps mc_mob_player and the exported mc_mobs_tick ABI intact.
struct TargetState {
    double eye_height;
    bool attackable;
    std::array<double,3> look{};
    std::array<std::uint8_t,16> uuid{};
};
// Tick-local access to the loaded sky column. Independent tests and the
// legacy C entry point may omit these callbacks in worlds without weather.
struct SkyConditions {
    int darkening = 15;
    bool (*rain)(mc_chunk_store*, int, int, int) = nullptr;
    bool (*open)(mc_chunk_store*, int, int, int) = nullptr;
    int (*light)(mc_chunk_store*, int, int, int, int&) = nullptr;
    std::uint64_t biome_salt{};
    bool storm{};
    std::int64_t world_day{};
    std::array<int,3> spawn{};
};
inline constexpr double kAttackReachSq = 2.2 * 2.2;
void tick(int dimension, std::uint64_t tick_index, mc_chunk_store* store,
          const mc_mob_player* players, int player_count, std::int64_t day_time,
          const TargetState* targets = nullptr, SpawnGate gate = nullptr, bool peaceful = false,
          int difficulty = 2, SkyConditions sky = {});
int snapshot(int dimension, mc_mob_view* out, int max);
int take_attacks(int dimension, mc_mob_attack_event* out, int max);

} // namespace mc::mobs
