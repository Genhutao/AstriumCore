// ============================================================================
//  native/src/net/dimension_bridge.h —— Java → native 维度切换请求（B2）
//  Java `/execute in <dimension> run tp <target> <x> <y> <z>` 在 tick 线程调用；
//  acceptor 写入目标连接 PlaySlot 的 pending 字段，连接线程 ≤200ms 内完成
//  Respawn + 全量新区块 + Sync Position 切换。返回 1 = 已登记；0 = 拒绝。
// ============================================================================
#pragma once

#ifdef __cplusplus
extern "C" {
#endif

int mc_play_request_dimension_tp(int entity_id, int dimension, double x, double y,
                                 double z);
int mc_play_request_dimension_tp_facing(int entity_id, int dimension, double x, double y,
                                        double z, float yaw, float pitch);
int mc_play_request_dimension_tp_relative(int entity_id, int dimension, double x, double y,
                                           double z, float yaw, float pitch, int relatives);
// 查询在线玩家当前维度（0/1/2）；不在线/非法返回 -1。
int mc_play_player_dimension(int entity_id);
// Same lookup, optionally copying the authenticated/offline UUID as 16 network-order bytes.
int mc_play_player_identity(int entity_id, unsigned char* uuid);

#ifdef __cplusplus
}
#endif

#ifdef __cplusplus
#include <cstdint>
#include <vector>
struct mc_worldtime;
namespace mc::net {
// Host tick thread only. Uses the rain and thunder levels published to players.
int world_sky_darken(const ::mc_worldtime& clock) noexcept;
bool world_raining(const ::mc_worldtime& clock) noexcept;
std::uint64_t biome_zoom_salt() noexcept;
// Connection identities with a published item generation in the current client level.
void item_tracking_players(int dimension, std::int32_t id, std::vector<std::int32_t>& out);
void arrow_tracking_players(int dimension, std::int32_t id, std::vector<std::int32_t>& out);
void orb_tracking_players(int dimension, std::int32_t id, std::vector<std::int32_t>& out);
// Primary-thread End battle bridge. Crystal placement reserves an identity
// before Java events and only publishes it after rechecking the hand and site.
void crystal_tracking_players(int dimension, int wire, std::vector<std::int32_t>& out);
void crystal_snapshots(int dimension, int wire, std::vector<std::int32_t>& out);
void ship_frame_snapshot(int dimension, int wire, std::vector<std::int32_t>& out);
int dragon_breath(int actor, int expected);
void publish_end_gateway(int dim, int x, int y, int z);
void publish_beacon(int dim, int x, int y, int z);
void publish_spawner(int dim, int x, int y, int z);
void fireball_snapshots(int dimension, int wire, std::vector<double>& out);
bool shulker_flight(int wire, double (&out)[6]);
void fireball_trackers(int dimension, int wire, std::vector<std::int32_t>& out);
int player_portal_cooldown(int player,int value);
void enable_block_receipts();
void legacy_block_rollback(int dim,int x,int y,int z,int expected,int prior);
std::int64_t block_event_receipt(std::uint64_t sequence, int decision);
bool enderman_action(int wire,int op,int target);
bool creeper_action(int dimension, int wire, int op, int value, int revision);
bool fireball_action(int wire, int operation, const double* values, int count);
bool end_action(int action, const std::int32_t* args, int count);
int place_crystal(int op, int actor, int dim, int x, int y, int z, int expected,
                  int wire, int flags, int bx, int by, int bz);
bool load_ender_eyes(const char* root) noexcept;
bool save_ender_eyes(const char* root) noexcept;
// Positive id sends and publishes one same-level teleport. Zero is the
// unconfirmed compatibility path for a runtime that already sent the frame.
int send_server_teleport(int entity, int id, double x, double y, double z,
                         float yaw, float pitch, int relatives);
// Only the host thread stages line changes. Observer publication follows
// player tracking so a fishing float never appears before its owner.
bool potion_on_mob(int wire,int target,int effect,int duration,int amplifier,double amount);

int firework_boost(int owner,int wire,int dimension,int action,int item);
int fish_hook_publish(int owner,int wire,int dimension,double x,double y,double z,
                      double vx,double vy,double vz,int hooked,bool biting);
bool fish_hook_pull(int owner,int target,double ax,double ay,double az);
bool fish_hook_xp(int owner,int amount);
bool launch_ender_eye(int actor, int dimension, double x, double y, double z, int tx, int ty, int tz);
// Only populated during the synchronous dragon bar refresh.
const std::vector<std::int32_t>* current_dragon_viewers();
void mob_tracking_players(int dimension, std::int32_t id, std::vector<std::int32_t>& out);
void player_tracking_players(std::int32_t id, std::vector<std::int32_t>& out);
bool publish_player_hand(std::int32_t id, int flags);
bool publish_player_swing(std::int32_t id, bool off_hand);
bool publish_player_motion(std::int32_t id, int bits, bool echo);
bool publish_player_bed(std::int32_t id, std::int64_t position, bool sleeping);
bool update_player_visibility(std::int32_t viewer, std::uint64_t most, std::uint64_t least, bool visible);
}
#endif
