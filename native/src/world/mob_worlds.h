#pragma once

#include <cstdint>
#include <vector>
#include "mobs.h"
#include "mob_lifecycle.h"

namespace mc::projectiles { struct Arrow; }

namespace mc::mobs {

// Internal host interfaces. The existing C functions retain overworld defaults.
int summon(int dimension, const char* type, double x, double y, double z, SpawnGate gate = nullptr);
bool needs_tick(int dimension);
inline double size_scale(const mc_mob_view& mob) noexcept {
    return (mob.flags & MC_MOB_FLAG_BABY) ? .5 : 1.;
}
// A pending spawn reserves a real pool slot. It remains invisible to public
// snapshots until CreatureSpawnEvent succeeds on the host thread.
int begin_hatch(int dimension, const char* type, double x, double y, double z, float yaw,
                int face, bool ageable, std::uint8_t variant);
bool finish_spawn(std::uint32_t wire, bool published);
// A negative impulse preserves mc_mobs_player_attack's legacy velocity handling.
int player_hit(mc_bridge* bridge, std::uint32_t wire, int attacker, double damage,
               double ax, double ay, double az, double impulse, int looting, int smelts,
               double* out_health, int* out_killed, int* out_slot,
               bool handled_loot = false, double revive_health = 0.0, double eye_height = 1.62,
               const projectiles::Arrow* arrow = nullptr);
// Raw (id, min, max) triples. Only used when the Java loot table is unavailable.
std::vector<std::int32_t> fallback_drops(const char* name);
bool lookup(std::uint32_t wire, int& dimension, mc_mob_view& out);
// Tick-thread Bukkit query. Zero selects all loaded rows in the dimension.
void plugin_snapshot(int dimension, std::uint32_t wanted, std::vector<std::int64_t>& rows,
                     bool traits = false);
// A listener may have removed the actor or changed its velocity in the meantime.
bool replace_motion(const mc_mob_view& expected, double x, double y, double z);
bool mark_glowing(const mc_mob_view& expected, int duration);
// C++-only parallel data keeps mc_mob_player and the exported mc_mobs_tick ABI intact.
struct TargetState {
    double eye_height;
    bool attackable;
};
inline constexpr double kAttackReachSq = 2.2 * 2.2;
void tick(int dimension, std::uint64_t tick_index, mc_chunk_store* store,
          const mc_mob_player* players, int player_count, std::int64_t day_time,
          const TargetState* targets = nullptr, SpawnGate gate = nullptr);
int snapshot(int dimension, mc_mob_view* out, int max);
int take_attacks(int dimension, mc_mob_attack_event* out, int max);

} // namespace mc::mobs
