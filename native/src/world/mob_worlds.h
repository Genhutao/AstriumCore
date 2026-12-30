#pragma once

#include <cstdint>
#include <vector>
#include "mobs.h"

namespace mc::mobs {

// Internal host interfaces. The existing C functions retain overworld defaults.
int summon(int dimension, const char* type, double x, double y, double z);
bool needs_tick(int dimension);
// A negative impulse preserves mc_mobs_player_attack's legacy velocity handling.
int player_hit(mc_bridge* bridge, std::uint32_t wire, int attacker, double damage,
               double ax, double ay, double az, double impulse, int looting, int smelts,
               double* out_health, int* out_killed, int* out_slot,
               bool handled_loot = false, double revive_health = 0.0);
// Raw (id, min, max) triples. Only used when the Java loot table is unavailable.
std::vector<std::int32_t> fallback_drops(const char* name);
bool lookup(std::uint32_t wire, int& dimension, mc_mob_view& out);
void tick(int dimension, std::uint64_t tick_index, mc_chunk_store* store,
          const mc_mob_player* players, int player_count, std::int64_t day_time);
int snapshot(int dimension, mc_mob_view* out, int max);
int take_attacks(int dimension, mc_mob_attack_event* out, int max);

} // namespace mc::mobs
