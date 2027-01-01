// ============================================================================
//  native/src/net/join_game.h —— Join Game / Synchronize Player Position 编码器
//
//  生成 PLAY 状态（**协议 774 = Minecraft 1.21.11**，离线模式）客户端进服所需的
//  两个 clientbound 包的 **payload**（不含包长前缀与包 ID，由 packet_append 补）：
//
//    1) Join Game（Login (play)）：进入 PLAY 状态后服务端发的第一包；
//    2) Synchronize Player Position：出生点/传送，客户端回 Teleport Confirm。
//
//  前置条件（重要）：协议 1.20.2+ 引入 CONFIGURATION 状态，客户端必须先完成
//    Login Success →（C→S Login Acknowledged 0x03）→ CONFIGURATION
//    →（S→C Finish Configuration 0x03 / C→S Finish Configuration 0x03）
//    才进入 PLAY。本编码器只生成 PLAY payload；状态切换与配置阶段由调用方负责。
//
//  Join Game 字段（wire 顺序，协议 774 的 Clientbound Login(play) +
//  CommonPlayerSpawnInfo）。**774 字段表已用本地 Paper 1.21.11 服务端 jar 的
//  字节码核对**（ClientboundLoginPacket.write / CommonPlayerSpawnInfo.write）：
//     1.  Entity ID                 i32 BE          （FriendlyByteBuf.writeInt）
//     2.  Is Hardcore               bool
//     3.  Dimension Count           VarInt          （writeCollection：先写元素数）
//     4.  Dimension Names           Identifier[]    （每项 = VarInt 长度 + UTF-8）
//     5.  Max Players               VarInt
//     6.  View Distance             VarInt          （chunkRadius）
//     7.  Simulation Distance       VarInt
//     8.  Reduced Debug Info        bool
//     9.  Enable Respawn Screen     bool            （showDeathScreen）
//    10.  Do Limited Crafting       bool
//    --- CommonPlayerSpawnInfo ---
//    11.  Dimension Type            VarInt          （registry id；overworld = 0）
//    12.  Dimension Name            Identifier      （"minecraft:overworld"）
//    13.  Hashed Seed               i64 BE
//    14.  Game Mode                 u8              （writeByte(getId())：0..3）
//    15.  Previous Game Mode        i8              （writeByte(getNullableId())：-1 = 0xFF）
//    16.  Is Debug                  bool
//    17.  Is Flat                   bool
//    18.  Has Death Location        bool            （固定 false，因此不跟可选 Global Pos）
//    19.  Portal Cooldown           VarInt          （C ABI 默认 0，PLAY 读取存档）
//    20.  Sea Level                 VarInt          （**1.21.11/774 新增**）
//    --- 回到 Clientbound Login ---
//    21.  Enforces Secure Chat      bool
//
//  774 相对 767 的差异只有第 20 项 Sea Level（CommonPlayerSpawnInfo 末尾新增），
//  其余字段与顺序不变。768（1.21.2）引入的 seaLevel 在 767 里不存在，本实现不
//  按 767 编码。
//
//  Sea Level 的取值来源（**不是常量 63**，Paper 1.21.11 抓包 + 反汇编确认）：
//    · `ServerPlayer.createCommonSpawnInfo` -> `ServerLevel.getSeaLevel()`
//      -> `ChunkGenerator.getSeaLevel()`；
//    · 普通噪声世界 = 63；**超平坦世界 = -63**（`FlatLevelSource.getSeaLevel()`
//      直接 `bipush -63; ireturn`，与 FlatWorldGenerator 的层高无关）；
//    · 因此平坦世界必须发 **-63**（VarInt 5 字节 `c1 ff ff ff 0f`，
//      因为负值按补码编码）；发 +63（1 字节 `3f`）与 Paper 实测不一致。
//    · `CommonPlayerSpawnInfo.seaLevel` 是 `int` + `writeVarInt`（javap 确认），
//      负值是合法线缆值，不是"编码错误"。
//
//  Dimension Names 由实现的固定表提供（不接收外部字符串，避免把未校验的
//  Identifier 写进线缆）：
//    dimension_count == 1 → ["minecraft:overworld"]
//    dimension_count == 2 → ["minecraft:overworld", "minecraft:the_nether"]
//    dimension_count == 3 → ["minecraft:overworld", "minecraft:the_nether",
//                            "minecraft:the_end"]
//  其它数量（<1 或 >MC_NET_JOIN_GAME_MAX_DIMENSIONS）明确返回
//  MC_JOIN_GAME_ERR_UNSUPPORTED，不静默截断/补名。
//
//  Synchronize Player Position 字段（wire 顺序，**协议 774 已变更**；反汇编
//  ClientboundPlayerPositionPacket + PositionMoveRotation + Relative.SET_STREAM_CODEC 确认）：
//    1. Teleport ID                          VarInt（客户端回 Teleport Confirm 原样带回）
//    2. PositionMoveRotation.position        Vec3: f64 x, f64 y, f64 z
//    3. PositionMoveRotation.deltaMovement   Vec3: f64 dx, f64 dy, f64 dz（本实现 0）
//    4. PositionMoveRotation.yRot/xRot       f32 yaw, f32 pitch
//    5. relatives                            i32 BE 位掩码（Relative 的 bit 集；
//                                            0 = 全部绝对坐标）
//  payload 定长 = varint_size(teleport_id) + 60。
//
//  **与旧协议（≤767）的区别**：旧格式是 x,y,z(f64) + yaw,pitch(f32) + flags(u8)
//  + teleport_id(VarInt) + dismount(bool)；774 把 flags 换成 relatives 位掩码、
//  增加 deltaMovement、并去掉 dismount。按旧格式发会让真实客户端
//  `DecoderException: Failed to decode packet 'clientbound/minecraft:player_position'`。
//
//  返回值（两个编码器共用，0/负值）：
//     0  MC_JOIN_GAME_OK              成功；*out_len = 实际写出字节数
//    -1  MC_JOIN_GAME_ERR_ARG         参数非法（参数指针或 out_len 为 NULL）
//    -2  MC_JOIN_GAME_ERR_BUFFER      输出缓冲不足或 out == NULL；
//                                     *out_len = **所需字节数**（可据此重试）
//    -3  MC_JOIN_GAME_ERR_UNSUPPORTED 请求的能力未实现（dimension_count 不在
//                                     1..MC_NET_JOIN_GAME_MAX_DIMENSIONS）
//    -4  MC_JOIN_GAME_ERR_INVALID     字段越界（entity_id <= 0、gamemode 非法、
//                                     非有限浮点、teleport_id < 0 等）
//    -5  MC_JOIN_GAME_ERR_INTERNAL    内部不一致（预检长度与实际写出不符）
//
//  安全约定：所有写入都经 Writer 的 cap 边界检查；先精确预检总长、再整体写入，
//  cap 不足时**一个字节都不写**（不产生半包），不抛异常、不越界。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// 错误码（含义见文件头）
#define MC_JOIN_GAME_OK 0
#define MC_JOIN_GAME_ERR_ARG (-1)
#define MC_JOIN_GAME_ERR_BUFFER (-2)
#define MC_JOIN_GAME_ERR_UNSUPPORTED (-3)
#define MC_JOIN_GAME_ERR_INVALID (-4)
#define MC_JOIN_GAME_ERR_INTERNAL (-5)

// 支持的维度名个数上限（固定表：overworld / the_nether / the_end）。
#define MC_NET_JOIN_GAME_MAX_DIMENSIONS 3

// Join Game payload 字节上界：默认参数（3 维度 + 平坦 sea_level=-63）= 113 字节
// （与 Paper 1.21.11 抓包实测 payload 长度一致）；最坏情况（3 个维度 +
// max_players/view_distance/simulation_distance/sea_level 全取 INT32_MAX）＝
// 124 字节，留余量到 128。join_game.cpp 有 static_assert 锁死该上界关系。
#define MC_NET_JOIN_GAME_MAX_BYTES ((size_t)128)

// Synchronize Player Position payload 字节上界（协议 774）：
//   VarInt teleport_id(≤5) + Position Vec3(24) + DeltaMovement Vec3(24) +
//   yRot/xRot(8) + relatives 位掩码 i32(4) = 65，留余量到 72。
#define MC_NET_SYNC_POSITION_MAX_BYTES ((size_t)72)

// Join Game 参数。
// 布尔字段（int8_t）按 C 语义解释：0 = false，非 0 = true，编码时归一化为 0/1。
typedef struct mc_join_game_params {
    int32_t entity_id;            // 玩家实体 ID（协议上应 > 0；<= 0 视为非法）
    int8_t hardcore;              // 2.  Is Hardcore
    uint8_t gamemode;             // 14. Game Mode（u8）：0..3
    int8_t previous_gamemode;     // 15. Previous Game Mode（i8）：-1..3（-1 = 无）
    int32_t dimension_count;      // 3.  Dimension Count：1..MC_NET_JOIN_GAME_MAX_DIMENSIONS
    int32_t max_players;          // 5.  VarInt，必须 >= 0
    int32_t view_distance;        // 6.  VarInt，必须 >= 0
    int32_t simulation_distance;  // 7.  VarInt，必须 >= 0
    int8_t reduced_debug;         // 8.  Reduced Debug Info
    int8_t enable_respawn_screen; // 9.  Enable Respawn Screen
    int8_t do_limited_crafting;   // 10. Do Limited Crafting
    int64_t hashed_seed;          // 13. Hashed Seed（i64 BE）
    int8_t is_debug;              // 16. Is Debug
    int8_t is_flat;               // 17. Is Flat
    int32_t sea_level;            // 20. Sea Level（VarInt）：普通世界 63，平坦世界 -63
    int8_t enforces_secure_chat;  // 21. Enforces Secure Chat
    // B2：当前维度（11/12）。dimension_type_id 是 minecraft:dimension_type 注册表
    // 线缆下标（overworld=0 / the_end=2 / the_nether=3）；dimension_index 选固定
    // 维度名表 {overworld, the_nether, the_end}（0/1/2）。全 0 = 旧 overworld 行为。
    int32_t dimension_type_id;
    int32_t dimension_index;      // 0=overworld 1=the_nether 2=the_end
} mc_join_game_params;

// 编码 Join Game payload。成功返回 0，*out_len = 写出字节数。
// out 可为 NULL（只查询所需大小）：返回 MC_JOIN_GAME_ERR_BUFFER 且 *out_len =
// 所需字节数；cap 不足时同样返回 -2 且一个字节都不写。
int mc_net_encode_join_game(const mc_join_game_params* p, uint8_t* out, size_t cap,
                            size_t* out_len);

// 由世界种子计算 774 SpawnInfo.hashedSeed（vanilla `BiomeManager.obfuscateSeed`）：
//   Hashing.sha256().hashLong(level_seed).asLong()
//     = SHA-256(level_seed 的 8 字节小端形式) 的**前 8 字节按小端**读成 int64。
// 已用真实 Paper 1.21.11 抓包核对：level_seed = 1234567890 ->
//   7304622306158335831（Join Game 里以 i64 BE 写成 65 5f 3b 49 30 f6 57 57）。
int64_t mc_net_join_game_hashed_seed(int64_t level_seed);

// 编码 Synchronize Player Position payload。成功返回 0，*out_len = 写出字节数。
// x/y/z/yaw/pitch 必须为有限值；teleport_id 必须 >= 0。
// out 可为 NULL / cap 不足：返回 -2 且 *out_len = 所需字节数，不写任何字节。
int mc_net_encode_sync_position(double x, double y, double z, float yaw, float pitch,
                                int32_t teleport_id, uint8_t* out, size_t cap,
                                size_t* out_len);

#ifdef __cplusplus
}  // extern "C"

namespace mc::net {
// Extended PLAY encoder. The standalone C ABI and its 128-byte buffer remain
// unchanged. PLAY may append one dimension key and an 8-byte packed BlockPos.
inline constexpr size_t kJoinGameWithDeathMaxBytes = 164;
// Only DELTA_X/Y/Z and ROTATE_DELTA can be retained by an absolute teleport.
inline constexpr uint32_t kVelocityRelatives = 0x1e0U;
int encode_sync_position_velocity(double x, double y, double z, float yaw, float pitch,
                                  int32_t teleport_id, uint32_t relatives,
                                  uint8_t* out, size_t cap, size_t* out_len);
int encode_join_game_with_death(const mc_join_game_params* params, int dimension,
                                int64_t packed, uint8_t* out, size_t cap, size_t* out_len,
                                int32_t portal_cooldown = 0);
}
#endif
