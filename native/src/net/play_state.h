// ============================================================================
//  native/src/net/play_state.h —— PLAY 状态初始包序列（协议 774 = MC 1.21.11）
//
//  连接进入 PLAY 后，服务端必须按顺序发出"进服首屏"这组 clientbound 包：
//    1) Join Game                0x30  —— mc_net_encode_join_game（21 字段）
//    2) Synchronize Player Position 0x46 —— mc_net_encode_sync_position
//    3) Chunk Data (Level Chunk With Light) 0x2C × N —— mc_net_encode_chunk_data
//         未装载区块也要发（全 air 区块），否则客户端不渲染邻居区块。
//    4) Set Center Chunk         0x5C  —— VarInt chunkX + VarInt chunkZ
//    5) Game Event               0x26  —— u8 event=13(LEVEL_CHUNKS_LOAD_START) + f32 0
//
//  ---------------------------------------------------------------------------
//  包 ID 来源（**不是猜的**，也不采用旧协议版本的记忆值）
//  ---------------------------------------------------------------------------
//  `_testserver/versions/1.21.11/paper-1.21.11.jar` 是 Mojang 映射的 1.21.11
//  服务端（javap 可直接读）。GameProtocols 的静态初始化把真实注册顺序建成
//  ProtocolInfo，因此**直接把它列出来**比读字节码偏移更可靠。实测命令：
//
//    # 1) 生成一个只用 JDK + 该 jar + _testserver/libraries 的小程序：
//    #    SharedConstants.tryDetectVersion(); Bootstrap.bootStrap();
//    #    GameProtocols.CLIENTBOUND_TEMPLATE.details()
//    #        .listPackets((type, id) -> printf("0x%02X %s", id, type));
//    # 2) 另可用反汇编交叉核对注册顺序：
//    javap -p -c -cp _testserver/versions/1.21.11/paper-1.21.11.jar \
//          net.minecraft.network.protocol.game.GameProtocols
//
//  实测输出（protocol=774，原样摘录，完整表见 build/tmp/play_keepalive/ids_result.txt，
//  139 clientbound / 66 serverbound）：
//    ...
//    0x2C clientbound/minecraft:level_chunk_with_light
//    ...
//    0x30 clientbound/minecraft:login
//    ...
//    0x26 clientbound/minecraft:game_event
//    ...
//    0x46 clientbound/minecraft:player_position
//    ...
//    0x5C clientbound/minecraft:set_chunk_cache_center
//  （同一次 dump 里 serverbound 侧：0x00 accept_teleportation /
//    0x0A chunk_batch_received / 0x0D client_information /
//    0x0B configuration_acknowledged(PLAY 侧并不使用，CONFIG 的阶段已在
//    config_state.* 处理) 等。）
//
//  ⚠ 注意：任务描述里作为"已知参考"的 Join Game=0x2B / Sync Position=0x40 /
//    Game Event=0x22 / Set Center Chunk=0x54 是**旧协议版本**的值。774 因为把
//    CookieRequest/CustomPayload/Disconnect/KeepAlive/Ping/PongResponse/
//    ResourcePack/StoreCookie/Transfer/ServerData 等 common 包内联进 PLAY，并在
//    0x28 插入 mount_screen_open，ID 发生偏移。以本文件实测值为准。
//
//  ---------------------------------------------------------------------------
//  PLAY 基础交互包（本轮新增；ID 全部来自同一次 dump + javap -c 写入方法）
//  ---------------------------------------------------------------------------
//  真实客户端 PLAY 阶段不发包会被踢（约 15-20 s 无 Clientbound KeepAlive →
//  "Timed out"）。这些包在本文件只做「编码/解析」，定时与 socket 收发生在
//  acceptor.cpp 的连接线程里（不占用宿主 tick 线程）。
//
//    clientbound                         payload（javap -c 实测）
//    0x0B chunk_batch_finished           VarInt batch_size
//    0x0C chunk_batch_start              （空 payload）
//    0x2B keep_alive                     i64 id
//    0x3C pong_response                  i64 time
//    0x6F set_time                       i64 game_time + i64 day_time + bool tick_day_time
//
//    serverbound                         payload（javap -c 实测）
//    0x0A chunk_batch_received           f32 desired_chunks_per_tick
//    0x0D client_information             String locale(max 16 chars) + i8 view_distance
//                                        + VarInt chat_visibility + bool chat_colors
//                                        + u8 skin_parts + VarInt main_hand
//                                        + bool text_filtering + bool allows_listing
//                                        + VarInt particle_status
//    0x1B keep_alive                     i64 id
//    0x25 ping_request                   i64 time
//
//  KeepAlive 策略（与真实服务端同构，但按本任务判据固定为 10 s / 2 次）：
//    · 进入 PLAY 立即发第 1 个，之后每 10 s 发一个单调递增 id（i64）；
//    · 客户端必须原样回 Serverbound KeepAlive(0x1B)；id 必须匹配某个待应答项；
//    · 待应答项达到 2 个（= 连续 2 次未响应）→ 断言超时，连接线程断开并记日志。
//    这样客户端侧每 10 s 都能收到 keepalive，不会触发 15-20 s 的 "Timed out"。
//
//  ---------------------------------------------------------------------------
//  N4：玩家移动同步 / 动态区块 / 玩家可见性（同一轮 paper-1.21.11.jar 实测）
//  ---------------------------------------------------------------------------
//  包 ID 来自 GameProtocols.details().listPackets 实测 dump（139 clientbound /
//  66 serverbound），payload 布局来自 javap -p -c 反汇编各类 write()/STREAM_CODEC：
//
//    serverbound                     payload（javap -c 实测）
//    0x1D move_player_pos            f64 x + f64 y + f64 z + u8 flags
//    0x1E move_player_pos_rot        f64 x + f64 y + f64 z + f32 yRot + f32 xRot + u8 flags
//    0x1F move_player_rot            f32 yRot + f32 xRot + u8 flags
//    0x20 move_player_status_only    u8 flags
//       flags：bit0 = onGround、bit1 = horizontalCollision（774 把第二个布尔压进
//       flag 字节；ServerboundMovePlayerPacket.packFlags/unpackOnGround 实测）。
//
//    clientbound                     payload（javap -c 实测）
//    0x25 forget_level_chunk         i64 ChunkPos.toLong()（**不是**两个 VarInt！
//                                     x 放低 32 位、z 放高 32 位；FriendlyByteBuf
//                                     .writeChunkPos -> writeLong 实测）
//    0x43 player_info_remove         VarInt 个数 + UUID(16B) × N
//    0x44 player_info_update         u8 动作位图（EnumSet 定长 BitSet = ceil(8/8)=1B）
//                                    + VarInt 条目数 + 每条：UUID + 按动作 ordinal
//                                    顺序依次写各动作字段
//    0x4B remove_entities            VarInt 个数 + VarInt entity_id × N
//    0x7B teleport_entity            VarInt id + Vec3 position(3×f64)
//                                    + Vec3 deltaMovement(3×f64) + f32 yRot + f32 xRot
//                                    + i32 Relative 位图（0 = 绝对坐标） + bool onGround
//    0x5C set_chunk_cache_center     VarInt chunkX + VarInt chunkZ（已有）
//    0x5D set_chunk_cache_radius     VarInt radius（视距变化时同步给客户端）
//    0x2C level_chunk_with_light     （已有，即 Chunk Data）
//
//  Player Info Update 动作 ordinal：ADD_PLAYER=0 / INITIALIZE_CHAT=1 /
//  UPDATE_GAME_MODE=2 / UPDATE_LISTED=3 / UPDATE_LATENCY=4 /
//  UPDATE_DISPLAY_NAME=5 / UPDATE_LIST_ORDER=6 / UPDATE_HAT=7。
//  本实现只发 ADD_PLAYER|UPDATE_GAME_MODE|UPDATE_LISTED|UPDATE_LATENCY（位图 0x1D），
//  条目字段顺序 = ordinal 顺序：
//    姓名(String≤16) + 属性数(VarInt=0) → 游戏模式(VarInt) → listed(bool) → 延迟(VarInt)
//
//  安全/防作弊：移动坐标一律校验有限值 + 单包位移上限（100 格）+ 世界坐标绝对值
//  上限；动态区块只发差集，视距 clamp 2..8 后候选范围最多 19×19。
//
//  Chunk Batch（0x0C/0x0B）：vanilla 服务端在每批 Chunk Data 前发
//    Chunk Batch Start、发完发 Chunk Batch Finished(batch_size)。客户端收到
//    Finished 后会回 Serverbound Chunk Batch Received(desired chunks/tick)；
//    不回 Finished 时部分客户端不再调高区块请求速率（甚至停止请求新区块）。
//  **与 Paper 1.21.11 实测的差异（已确认，不修改发送行为）**：
//    · 两包在 774 里**仍然存在**（protocol.json: toClient 0x0B/0x0C；服务端 jar
//      里 paper `PlayerChunkSender.sendNextChunks` 也确实会发这对包）；
//    · Paper 真实抓包 round1/round2 里 **0 个** chunk_batch_start/finished：
//      Paper 的 Moonrise 区块系统（RegionizedPlayerChunkLoader）绕过了
//      PlayerChunkSender，直接发 Chunk Data，所以不发批次包；
//    · 我们按 vanilla 语义发送（协议合法、不造成解码错误；真实客户端照常回
//      Chunk Batch Received，并进入 /play 状态），只是与 Paper 的线缆不同。
//    · 结论：属于 **Paper 优化差异**，不是协议缺陷；不为了"像 Paper"而删掉
//      这对包（删除需要改 acceptor.cpp 的发送点，且会失去客户端的批次速率反馈）。
//
//  Set Time（0x6F）：774 的字段是 3 个（旧版本只有 2 个 i64）——多了
//    tick_day_time 布尔。默认 day_time=6000（正午）让客户端有昼夜；可用环境变量
//    MC_WORLD_TIME 覆盖（主程序的 --world-time 需要改 main.cpp，不在本模块写域）。
//
//  ---------------------------------------------------------------------------
//  Chunk Data 的"全 air"形态
//  ---------------------------------------------------------------------------
//  `mc_net_encode_chunk_data` 对未装载区块**故意**返回 -2（不凭空造数据）。
//  但协议上"该坐标没有区块"的正确线缆形态就是全 air 区块，PLAY 层必须把它发出去：
//  `mc_net_encode_empty_chunk_data` 生成与 chunk_packet.cpp 的 all-air 分支
//  逐字节一致的最小合法 Chunk Data payload（24 段全 air + plains biome + 全亮天光）。
//  自测里对一个"已装载但全 air"的 store 区块与 mc_net_encode_chunk_data 逐字节
//  对比过（diffs=0），见 build/tmp/n3_play 的 selftest 输出。
//
//  性能：本模块每个函数只追加**一个**完整帧到
//  WriteBuffer，由 acceptor 的 PLAY 分支"编码一个 → send 一个"流式发出，不会把
//  整组区块攒在内存里；区块 payload 复用调用方提供的 scratch 缓冲。
// ============================================================================
#pragma once

#include <chrono>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <set>
#include <span>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include "buffer.h"
#include "chunk_packet.h"
#include "packet.h"

// store 是 C ABI 的不透明结构（bridge/store.h 里的 typedef struct mc_chunk_store）
struct mc_chunk_store;
struct mc_ws_leveldat_patch;
struct mc_ws_leveldat_stats;

namespace mc::net {

// ---------------------------------------------------------------------------
//  PLAY clientbound 包 ID（774，来源见文件头实测 dump）
// ---------------------------------------------------------------------------
inline constexpr std::int32_t kPlayClientboundGameEvent = 0x26;
inline constexpr std::int32_t kPlayClientboundChunkData = 0x2C;
inline constexpr std::int32_t kPlayClientboundJoinGame = 0x30;
inline constexpr std::int32_t kPlayClientboundSyncPosition = 0x46;
inline constexpr std::int32_t kPlayClientboundSetCenterChunk = 0x5C;

// PLAY 基础交互包（774；payload 布局见文件头 javap -c 实测）
inline constexpr std::int32_t kPlayClientboundChunkBatchFinished = 0x0B;
inline constexpr std::int32_t kPlayClientboundChunkBatchStart = 0x0C;
inline constexpr std::int32_t kPlayClientboundKeepAlive = 0x2B;
// 0x3F player_chat：774 clientbound "player_chat"（Paper 反汇编
// ServerGamePacketListenerImpl.broadcastChatMessage → chat() →
// new ClientboundPlayerChatPacket；真实抓包 run7/paper seq1783 的包 ID = 0x3F）。
// 玩家/插件聊天必须走它，0x77 system_chat 只保留给系统消息（命令回执/公告）。
inline constexpr std::int32_t kPlayClientboundPlayerChat = 0x3F;
inline constexpr std::int32_t kPlayClientboundPongResponse = 0x3C;
inline constexpr std::int32_t kPlayClientboundSetTime = 0x6F;
// fix-ignored-recv：两个此前从未编码过的 clientbound 包。
//   0x02 animation     = VarInt(entityId) + u8(action)；action 0=swing main hand、
//                        3=swing off hand（ClientboundAnimatePacket.SWING_MAIN_HAND/OFF_HAND）。
//   0x50 respawn       = CommonPlayerSpawnInfo + u8(dataToKeep)；ClientboundRespawnPacket
//                        的线缆（CommonPlayerSpawnInfo.STREAM_CODEC 见文中注释）。
inline constexpr std::int32_t kPlayClientboundAnimation = 0x02;
inline constexpr std::int32_t kPlayClientboundRespawn = 0x50;

// PLAY 动态区块 / 玩家可见性 / 位置同步（774；payload 见文件头 N4 表）
// 0x2C level_chunk_with_light 复用已有 kPlayClientboundChunkData。
inline constexpr std::int32_t kPlayClientboundAddEntity = 0x01;
inline constexpr std::int32_t kPlayClientboundForgetLevelChunk = 0x25;
// 0x61 set_entity_data：774 的注册 ID（同一次 listPackets dump）。
// 玩家互相可见不需要它：Add Entity 已带位置/朝向/头部朝向。但**本地玩家自己**的
// 元数据（血量/hat，Paper 每次 join 都发）必须由 append_play_set_entity_data_player()
// 发送 —— 见该函数注释（Paper 实测 6101090341a0000010007fff）。
inline constexpr std::int32_t kPlayClientboundSetEntityData = 0x61;
// 0x81 entity_update_attributes：774 clientbound（Paper 每 join 1 条自身属性）。
inline constexpr std::int32_t kPlayClientboundUpdateAttributes = 0x81;
inline constexpr std::int32_t kPlayClientboundPlayerInfoRemove = 0x43;
inline constexpr std::int32_t kPlayClientboundPlayerInfoUpdate = 0x44;
inline constexpr std::int32_t kPlayClientboundRemoveEntities = 0x4B;
inline constexpr std::int32_t kPlayClientboundSetChunkCacheRadius = 0x5D;
inline constexpr std::int32_t kPlayClientboundTakeItemEntity = 0x7A;
inline constexpr std::int32_t kPlayClientboundTeleportEntity = 0x7B;

// ---------------------------------------------------------------------------
//  客户端状态包（774）——"Paper 发了、我们没发"的 0 发送项（本轮补齐）
//
//  ID 来源：同一次 `GameProtocols.CLIENTBOUND_TEMPLATE.details().listPackets`
//  实测 dump（build/tmp/play_keepalive/ids_result.txt，协议 774）：
//   0x0A clientbound/minecraft:change_difficulty
//   0x10 clientbound/minecraft:commands（= declare_commands / 命令树）
//   0x3E clientbound/minecraft:player_abilities
//   0x54 clientbound/minecraft:server_data
//   0x5F clientbound/minecraft:set_default_spawn_position
//   0x65 clientbound/minecraft:set_experience
//   0x66 clientbound/minecraft:set_health
//   0x6D clientbound/minecraft:set_simulation_distance
//   0x7D clientbound/minecraft:ticking_state
//   0x7E clientbound/minecraft:ticking_step
//
//  payload 布局来源（**反汇编实测**，不是记忆值）：
//   · paper-1.21.11.jar `javap -p -c` 各 packet 的 `write()` / STREAM_CODEC：
//     - 0x0A : VarInt(difficulty 0..3) + bool(locked)
//              （ClientboundChangeDifficultyPacket.write → writeVarInt + writeBoolean）
//     - 0x3E : i8(flags) + f32(flyingSpeed) + f32(walkingSpeed)
//              （ClientboundPlayerAbilitiesPacket.write：writeByte + writeFloat×2；
//               flags bit0=invulnerable 1、bit1=flying 2、bit2=canFly 4、bit3=instabuild 8）
//     - 0x54 : Component NBT（纯文本 = TAG_String 0x08 + u16 长度 + Java modified UTF-8）
//              + option<ByteArray>（VarInt 0 = 无图标）
//              （ClientboundServerDataPacket.STREAM_CODEC = TRUSTED_CONTEXT_FREE_STREAM_CODEC
//               + BYTE_ARRAY option；实测 Paper 抓包 payload = `08 00 10 <motd> 00`）
//     - 0x5F : RespawnData = string(dimension) + i64(packed BlockPos) + f32(yaw) + f32(pitch)
//              （ClientboundSetDefaultSpawnPositionPacket；position 是
//               BlockPos.pack 的 i64：x 低 26 位 / z 中 26 位 / y 高 12 位，
//               与 play_state.cpp 的 pack_block_pos 同一公式）
//     - 0x65 : f32(experienceBar) + VarInt(level) + VarInt(totalExperience)
//              （ClientboundSetExperiencePacket.write）
//     - 0x66 : f32(health) + VarInt(food) + f32(foodSaturation)
//              （ClientboundSetHealthPacket.write）
//     - 0x6D : VarInt(distance)（ClientboundSetSimulationDistancePacket）
//     - 0x7D : f32(tick_rate) + bool(is_frozen)（ClientboundTickingStatePacket）
//     - 0x7E : VarInt(tick_steps)（ClientboundTickingStepPacket = ClientboundStepTick）
//   · `reference/mcdata-remote/1.21.11/protocol.json` 的 packet_* 定义逐字段一致
//     （difficulty / abilities / server_data / update_health / experience /
//      spawn_position / simulation_distance / set_ticking_state / step_tick）。
// ---------------------------------------------------------------------------
inline constexpr std::int32_t kPlayClientboundChangeDifficulty = 0x0A;
inline constexpr std::int32_t kPlayClientboundDeclareCommands = 0x10;
inline constexpr std::int32_t kPlayClientboundPlayerAbilities = 0x3E;
inline constexpr std::int32_t kPlayClientboundServerData = 0x54;
// 774 common（内联进 PLAY）ClientboundTransfer：payload = hostname Utf + port VarInt。
// ID 由 1.21.11 GameProtocols clientbound PLAY 注册序推导（index 126 + BundleDelimiter 偏移 1）：
// 同表交叉核对 Disconnect=0x20 / CustomPayload=0x18 / KeepAlive=0x2B / ServerData=0x54 /
// ResourcePackPush=0x4F 均与既有实测一致。
inline constexpr std::int32_t kPlayClientboundTransfer = 0x7F;
// 774 clientbound PLAY Set Camera：payload = VarInt(camera entity id)（javap
// ClientboundSetCameraPacket#write 实测）。ID 取自 1.21.11 GameProtocols clientbound 注册序
// （index 90 + BundleDelimiter 偏移 1）；同表交叉核对 RecipeBookAdd=0x48 / Remove=0x49 /
// Settings=0x4A / SetPassengers=0x69 / Transfer=0x7F 均吻合。
inline constexpr std::int32_t kPlayClientboundSetCamera = 0x5B;
// ClientboundDisconnect（PLAY/common）：payload = Component NBT（纯文本 = 根 TAG_String + mUTF）。
inline constexpr std::int32_t kPlayClientboundDisconnect = 0x20;
inline constexpr std::int32_t kPlayClientboundSetDefaultSpawnPosition = 0x5F;
inline constexpr std::int32_t kPlayClientboundSetExperience = 0x65;
inline constexpr std::int32_t kPlayClientboundSetHealth = 0x66;
inline constexpr std::int32_t kPlayClientboundSetSimulationDistance = 0x6D;
inline constexpr std::int32_t kPlayClientboundTickingState = 0x7D;
inline constexpr std::int32_t kPlayClientboundTickingStep = 0x7E;

// Player Abilities flags（= net.minecraft.world.entity.player.Abilities 的 4 个布尔，
// 反汇编 ClientboundPlayerAbilitiesPacket.write 的 1/2/4/8 位掩码）。
inline constexpr std::uint8_t kPlayAbilitiesInvulnerable = 1U;  // bit0
inline constexpr std::uint8_t kPlayAbilitiesFlying = 2U;        // bit1
inline constexpr std::uint8_t kPlayAbilitiesCanFly = 4U;        // bit2
inline constexpr std::uint8_t kPlayAbilitiesInstabuild = 8U;    // bit3
// 反汇编 `Abilities` 默认值：flyingSpeed=0.05、walkingSpeed=0.1（实测 Paper 抓包同值）。
inline constexpr float kPlayAbilitiesDefaultFlyingSpeed = 0.05F;
inline constexpr float kPlayAbilitiesDefaultWalkingSpeed = 0.1F;

// 难度（VarInt）：0=peaceful 1=easy 2=normal 3=hard。
inline constexpr std::int32_t kPlayDifficultyPeaceful = 0;
inline constexpr std::int32_t kPlayDifficultyEasy = 1;
inline constexpr std::int32_t kPlayDifficultyNormal = 2;
inline constexpr std::int32_t kPlayDifficultyHard = 3;

// Live overworld difficulty. The starting ID comes from the host's published
// server.properties setting (default: easy), and the lock starts off.
struct PlayDifficultyState {
    std::int32_t difficulty = kPlayDifficultyEasy;
    bool locked = false;
};

PlayDifficultyState play_difficulty_state() noexcept;

// Apply once, before armour, enchantments and mutable damage callbacks.
// The caller selects damage types with "always" scaling and attacks caused
// by a non-player living entity. Environmental and PvP damage stay unchanged.
constexpr double scale_hostile_damage(double amount, int difficulty) noexcept {
    if (!(amount > 0.) || difficulty == kPlayDifficultyPeaceful) return 0.;
    if (difficulty == kPlayDifficultyEasy) return amount > 2. ? amount * .5 + 1. : amount;
    return difficulty == kPlayDifficultyHard ? amount * 1.5 : amount;
}
inline double scale_hostile_damage(double amount) noexcept {
    return scale_hostile_damage(amount, play_difficulty_state().difficulty);
}

// Acceptor internals: publish a complete snapshot under the difficulty
// broadcast mutex so readers never see a mixed difficulty/lock pair.
void play_store_difficulty_state(PlayDifficultyState state) noexcept;

// Bukkit/command write path. Preserves the lock and broadcasts any change.
// Returns false if the ID is outside 0..3 or already set.
bool play_change_world_difficulty(std::int32_t difficulty);

// 命令树节点上界（防御性上限：本运行时命令数 ~90 + 参数节点，远小于此）。
// 用 MakeVarInt 编码 count 时不需要额外空间计算；上限只用于拒绝恶意/损坏输入。
inline constexpr std::size_t kPlayCommandTreeMaxNodes = 1024;
inline constexpr std::size_t kPlayCommandTreeMaxNameBytes = 128;
inline constexpr std::size_t kPlayCommandTreeMaxTextBytes = 512U * 1024U;
inline constexpr std::size_t kPlayServerDataMaxMotdBytes = 512;

// ---------------------------------------------------------------------------
//  N5（破块/放块/聊天）新增包 ID（774）
//
//  来源：_testserver/versions/1.21.11/paper-1.21.11.jar 的
//  GameProtocols.details().listPackets 实测 dump（见文件头 §实测）：
//    0x08 clientbound/minecraft:block_update
//    0x04 clientbound/minecraft:block_changed_ack
//    0x77 clientbound/minecraft:system_chat
//    0x21 clientbound/minecraft:disguised_chat（本轮用于对照，广播用 system_chat）
//    0x28 serverbound/minecraft:player_action      ← 破块
//    0x3F serverbound/minecraft:use_item_on        ← 放块
//    0x08 serverbound/minecraft:chat               ← 聊天
//    0x06 serverbound/minecraft:chat_command       ← /命令
//  payload 用 Dump774.java 以**真实 codec** 编码/解码实测（build/tmp/net_interact/wire774.txt），
//  不是按记忆猜的：
//    player_action  = VarInt(action) + i64(packed BlockPos) + u8(direction) + VarInt(sequence)
//    use_item_on    = VarInt(hand) + BlockHitResult + VarInt(sequence)
//                     BlockHitResult = i64(packed pos) + VarInt(direction) + f32 cursorX/Y/Z
//                                      + bool(inside) + bool(worldBorderHit)
//                     （任务描述里漏了 hand 与第二个 bool，实测以本文件为准）
//    chat           = String(256) + i64(timestamp) + i64(salt) + bool(hasSignature[,256B])
//                     + VarInt(lastSeen offset) + 3B(fixed bitset 20) + u8(checksum)
//    chat_command   = String(256)（不带前导 '/'）
//    block_update   = i64(packed pos) + VarInt(block state id)
//    block_changed_ack = VarInt(sequence)
//    system_chat    = NBT Component（纯文本 = TAG_String: 0x08 + u16 长度 + modified-UTF8）
//                     + bool(overlay)
// ---------------------------------------------------------------------------
// tile_entity_data（0x06，mcdata 名 block_entity_data）—— 方块实体 NBT 下发。
//   payload = i64(packed BlockPos) + VarInt(BLOCK_ENTITY_TYPE 注册 id) + 网络 NBT。
//
// 证据（铁律第四条，非记忆值）：
//   · protocol.json play.toClient.types.packet_tile_entity_data =
//       container[position location, varint action, anonOptionalNbt nbtData]；
//   · Paper 1.21.11 真实抓包（build/tmp/fullbot/run7/paper conn01，写告示牌后）：
//       06 | 0000027fffffdfc5(pos) | 07(action=sign) | 0a 0a 000a "front_text" …
//       action=7 = BLOCK_ENTITY_TYPE 注册顺序里的 sign；NBT 是**无名 any-tag**
//       （0x0A 根 + compound 直接跟条目，无 presence bool、无根名）。
//   · fullbot `_fields.json` / protocol.json `tile_entity_data` 的 0x06 映射。
inline constexpr std::int32_t kPlayClientboundTileEntityData = 0x06;
inline constexpr std::int32_t kPlayClientboundBlockChangedAck = 0x04;
// block_destruction（0x05）—— 破坏进度动画。铁律第四条双证据：
//   protocol.json play.toClient.types.packet_block_break_animation =
//     container[VarInt entityId, position location, i8 destroyStage]；
//   javap ClientboundBlockDestructionPacket = VarInt(id) + BlockPos + writeByte(progress)。
//   border774.txt clientbound play 0x05 = minecraft:block_destruction。
inline constexpr std::int32_t kPlayClientboundBlockDestruction = 0x05;
inline constexpr std::int32_t kPlayClientboundBlockUpdate = 0x08;
// section_blocks_update（0x52，mcdata 名 multi_block_change）—— 同 tick / 同 section
// 的**批量**方块变更。铁律第四条双证据（不是猜的）：
//   · javap（paper-1.21.11.jar，发送侧权威）ClientboundSectionBlocksUpdatePacket.write()：
//       SectionPos.STREAM_CODEC            -> **固定 i64**（ByteBufCodecs.LONG，非 VarLong）
//       VarInt(positions.length)
//       每条 writeVarLong(Block.getId(state) << 12 | positions[i])
//     读取侧（同包构造器）：SectionPos.of(readLong) / readVarInt(count) / readVarLong；
//       localPos = v & 0xFFF；state = BLOCK_STATE_REGISTRY.byId((int)(v >>> 12))。
//   · protocol.json play.toClient.types.packet_multi_block_change：
//       chunkCoordinates = bitfield{x:22, z:22, y:20}（= 固定 i64 SectionPos）
//       records = array{countType: varint, type: varint}
//     **差异说明**：protocol.json 把 record 建模成 varint，javap 实测是 VarLong。
//     对 stateId < 2^19、localPos < 4096（即 v < 2^31）两类编码的线缆字节**完全相同**，
//     R4 抓包 records=4469/4485/4501 两种解释都还原成同一 (state,localPos)，故不矛盾；
//     编码端按发送侧权威写 VarLong（只有 v >= 2^31 才会分叉，本包取不到）。
//   · SectionPos.asLong（javap）：
//       ((x & 0x3FFFFF) << 42) | (y & 0xFFFFF) | ((z & 0x3FFFFF) << 20)
//   · SectionPos.sectionRelativePos（javap）：
//       ((x & 15) << 8) | ((z & 15) << 4) | (y & 15)      = localPos（12 位）
//   · 发送判据（javap ChunkHolder.broadcastChanges）：同 tick 同 section 的变更集
//     ShortSet.size() == 1 -> Block Update(0x08)；否则 -> Section Blocks Update(0x52)。
inline constexpr std::int32_t kPlayClientboundSectionBlocksUpdate = 0x52;
inline constexpr std::int32_t kPlayClientboundDisguisedChat = 0x21;
inline constexpr std::int32_t kPlayClientboundSystemChat = 0x77;

// ---------------------------------------------------------------------------
//  sound_effect（0x73）——客户端播放一段声音（本轮补齐：此前 0 次发送 = 游戏无声音）
//
//  **接线范围（按 Paper 抓包实测修正）**：Paper 的 sound_effect 里**没有**方块破坏/
//  放置音——vanilla 的方块音是客户端本地预测播放，服务端不发；我们若接线会让真实
//  客户端听到两遍。因此本轮只接线 Paper 服务端真实会发的 4 类：
//    开箱 block.chest.open / 关箱 block.chest.close / 攻击 entity.player.attack.strong
//    / 受伤 entity.player.hurt。方块破坏/放置音只保留编码器，不设发送点。
//
//  包 ID / payload 全部实测，不是猜的：
//    · ID：GameProtocols.details().listPackets dump → `0x73 clientbound/minecraft:sound`
//      （build/tmp/play_keepalive/ids_result.txt 第 118 行；旧版本记忆值 0x6A 已过时）；
//    · payload（`net.minecraft.network.protocol.game.ClientboundSoundPacket`，javap -p -c）：
//        Holder<SoundEvent>  —— SoundEvent.STREAM_CODEC = ByteBufCodecs.holder(SoundEvent)：
//                               `VarInt(registryId + 1)`；0 = Holder.direct（内联 ID），
//                               见 ByteBufCodecs$34.encode：`getIdOrThrow + 1`。
//        VarInt(soundCategory) —— SoundSource ordinal：MASTER=0 MUSIC=1 RECORDS=2
//                               WEATHER=3 **BLOCKS=4** HOSTILE=5 NEUTRAL=6 PLAYERS=7
//                               AMBIENT=8 VOICE=9 UI=10（javap SoundSource 枚举顺序）。
//        i32 x / i32 y / i32 z —— **不是 f64**：构造器把 double 坐标乘 8.0 再 d2i
//                                （javap ClientboundSoundPacket.<init> 偏移 15-43），
//                                即 1/8 格的定点坐标；方块中心 (x+0.5) ⇒ 线缆 8x+4。
//        f32 volume + f32 pitch + i64 seed（1.21.x 新增的随机种子，读 Long 必填）。
//      真实抓包字节（run7/paper conn02 seq 273，block_place → open_window 之间的开箱音）：
//        73 ca02 04 00000054 fffffe2c ffffffdc 3f000000 3f7a99f4 3156be4fb664dbad
//        = id 0x73 | holder 330(=329+1) | BLOCKS(4) | 84,-468,-36 | 0.5 | 0.9789 | seed
//        位置 84,-468,-36 = 方块 (10,-59,-5) 的中心（10.5*8=84 …）。
//      → 本实现与 Paper 的线缆形态逐字段一致（sound id / category / 定点位置 / 音量 /
//        音调）；seed 每次随机，只要求字段存在（判据比较 id/位置，不比 seed）。
// ---------------------------------------------------------------------------
inline constexpr std::int32_t kPlayClientboundSoundEffect = 0x73;

// SoundSource ordinal（javap SoundSource 枚举顺序实测）。
inline constexpr std::int32_t kPlaySoundSourceMaster = 0;
inline constexpr std::int32_t kPlaySoundSourceMusic = 1;
inline constexpr std::int32_t kPlaySoundSourceRecords = 2;
inline constexpr std::int32_t kPlaySoundSourceWeather = 3;
inline constexpr std::int32_t kPlaySoundSourceBlocks = 4;
inline constexpr std::int32_t kPlaySoundSourceHostile = 5;
inline constexpr std::int32_t kPlaySoundSourceNeutral = 6;
inline constexpr std::int32_t kPlaySoundSourcePlayers = 7;
inline constexpr std::int32_t kPlaySoundSourceAmbient = 8;
inline constexpr std::int32_t kPlaySoundSourceVoice = 9;
inline constexpr std::int32_t kPlaySoundSourceUi = 10;

// SoundEvent 注册表 id（**从 jar 导出，不是猜的**）：`Registry.SOUND_EVENT` 经
// `SharedConstants.tryDetectVersion() + Bootstrap.bootStrap()` 实跑导出，
// 1838 条全表见 reference/mcdata/sound_events.json（本轮新建）。
// 注意：线缆上写的是 **id + 1**（见上方 Holder 说明）。
inline constexpr std::int32_t kPlaySoundRegistryBlockGrassBreak = 722;   // block.grass.break
inline constexpr std::int32_t kPlaySoundRegistryBlockEnderChestOpen = 553;
inline constexpr std::int32_t kPlaySoundRegistryBlockEnderChestClose = 552;
inline constexpr std::int32_t kPlaySoundRegistryBlockChestOpen = 329;    // block.chest.open
inline constexpr std::int32_t kPlaySoundRegistryBlockChestClose = 327;   // block.chest.close
// B1a：木桶/潜影盒开合音（SoundRegistryIds.java 注册表 id：140/141、1403/1404）。
inline constexpr std::int32_t kPlaySoundRegistryBlockBarrelClose = 140;  // block.barrel.close
inline constexpr std::int32_t kPlaySoundRegistryBlockBarrelOpen = 141;   // block.barrel.open
inline constexpr std::int32_t kPlaySoundRegistryBlockShulkerBoxClose = 1403; // block.shulker_box.close
inline constexpr std::int32_t kPlaySoundRegistryBlockShulkerBoxOpen = 1404;  // block.shulker_box.open
inline constexpr std::int32_t kPlaySoundRegistryBlockStoneBreak = 1535;  // block.stone.break
inline constexpr std::int32_t kPlaySoundRegistryBlockStonePlace = 1540;  // block.stone.place
inline constexpr std::int32_t kPlaySoundRegistryPlayerAttackCrit = 1241;    // entity.player.attack.crit
inline constexpr std::int32_t kPlaySoundRegistryPlayerAttackWeak = 1246;    // entity.player.attack.weak
inline constexpr std::int32_t kPlaySoundRegistryPlayerAttackStrong = 1244;  // entity.player.attack.strong
inline constexpr std::int32_t kPlaySoundRegistryPlayerHurt = 1251;          // entity.player.hurt
// 生物受伤/死亡音效（source = HOSTILE(5)；数据源 reference/mcdata/sound_events.json）。
inline constexpr std::int32_t kPlaySoundRegistryZombieHurt = 1807;          // entity.zombie.hurt
inline constexpr std::int32_t kPlaySoundRegistryZombieDeath = 1800;         // entity.zombie.death
inline constexpr std::int32_t kPlaySoundRegistrySkeletonHurt = 1429;        // entity.skeleton.hurt
inline constexpr std::int32_t kPlaySoundRegistrySkeletonDeath = 1420;       // entity.skeleton.death
inline constexpr std::int32_t kPlaySoundRegistryGenericHurt = 670;          // entity.generic.hurt
inline constexpr std::int32_t kPlaySoundRegistryGenericDeath = 665;         // entity.generic.death

inline constexpr std::int32_t kPlayServerboundChatCommand = 0x06;
inline constexpr std::int32_t kPlayServerboundChat = 0x08;
inline constexpr std::int32_t kPlayServerboundPlayerAction = 0x28;
inline constexpr std::int32_t kPlayServerboundUseItemOn = 0x3F;
inline constexpr std::int32_t kPlayServerboundEditBook = 0x17;
inline constexpr std::int32_t kPlayClientboundOpenBook = 0x38;
// update_sign（0x3B，serverbound）—— 玩家完成告示牌编辑。
//   payload（protocol.json play.toServer.types.packet_update_sign，字节级实测）：
//     position location + bool isFrontText + String text1..text4
//   来源：protocol.json 第 11561 行 `"0x3b": "update_sign"`；fullbot run7 实发过该包
//   （28 字节 = 8 位置 + 1 bool + 4 字符串）。
inline constexpr std::int32_t kPlayServerboundUpdateSign = 0x3B;
// Serverbound Container Close(0x12)：VarInt(windowId)。关箱时服务端要发
// block.chest.close 音效（Paper 抓包实测 close_window 后 sound_effect wire 328）。
inline constexpr std::int32_t kPlayServerboundContainerClose = 0x12;
// 事件生产者修复（2026-12-11）：真实客户端的两条"服务端要产生事件"的输入：
//   0x19 Use Entity：真实交互/攻击实体（mouse=1 attack 是本运行时伤害事件的真生产者）；
//   0x2A Player Input：输入位图（bit0 forward / bit1 backward / bit2 left / bit3 right /
//        bit4 jump / bit5 shift(sneak) / bit6 sprint）——潜行眼高的真实数据源。
inline constexpr std::int32_t kPlayServerboundUseEntity = 0x19;
inline constexpr std::int32_t kPlayServerboundPlayerInput = 0x2A;
// fix-ignored-recv：5 个"客户端会发、Paper 有处理、我们此前静默 ignore"的收包。
// 触发点全部来自 decompiled-client 源码（见 recv-matrix.md C1/C2/C3/C5/C6）：
//   0x0B client_command  = VarInt(action 0=PERFORM_RESPAWN / 1=REQUEST_STATS)
//   0x11 window_click    = VarInt(windowId) + VarInt(stateId) + i16 slot + i8 button
//                          + VarInt(mode) + changedSlots(map) + HashedStack(cursor)
//   0x27 abilities       = i8 flags（bit1 = flying；客户端的 ServerboundPlayerAbilities）
//   0x3C arm_animation   = VarInt(hand 0=main / 1=off)
//   0x40 use_item        = VarInt(hand) + VarInt(sequence) + f32(yRot) + f32(xRot)
inline constexpr std::int32_t kPlayServerboundClientCommand = 0x0B;
inline constexpr std::int32_t kPlayServerboundContainerButtonClick = 0x10;
inline constexpr std::int32_t kPlayServerboundWindowClick = 0x11;
inline constexpr std::int32_t kPlayServerboundAbilities = 0x27;
inline constexpr std::int32_t kPlayServerboundArmAnimation = 0x3C;
inline constexpr std::int32_t kPlayServerboundUseItem = 0x40;

// ---------------------------------------------------------------------------
//  命令 Tab 补全（774 实测线缆）：serverbound 0x0E → clientbound 0x0F
//
//  ID 来源：paper-1.21.11.jar（protocol=774）GameProtocols.details().listPackets
//  实测 dump（build/tmp/tab-complete/ids_result.txt）：
//    0x0E serverbound/minecraft:command_suggestion    ← 客户端按 Tab 发请求
//    0x0F clientbound/minecraft:command_suggestions   ← 服务端回建议
//  payload 布局（真实 STREAM_CODEC 编解码实测，不是按记忆猜的）：
//    serverbound 0x0E = VarInt(id) + String(2048)
//                       （ServerboundCommandSuggestionPacket: readVarInt + readUtf(2048)）
//    clientbound 0x0F = VarInt(id) + VarInt(start) + VarInt(length) + VarInt(count)
//                       + count × Entry
//                       Entry = String(text) + bool(hasTooltip) [+ NBT Component]
//    clientbound payload 由 Java CommandBridge.suggestionsPayload(int,String) 编码
//    （与真实 codec 的 774 golden bytes 逐字节一致），native 只补包 ID + 帧头。
// ---------------------------------------------------------------------------
inline constexpr std::int32_t kPlayClientboundCommandSuggestions = 0x0F;
inline constexpr std::int32_t kPlayServerboundCommandSuggestion = 0x0E;
// 请求文本上限（与 vanilla readUtf(2048) 同口径）：字符数（UTF-16 code unit）
// ≤ 2048、字节数 ≤ 2048*3（read_string 的字节上限）。
inline constexpr std::size_t kPlayMaxSuggestionChars = 2048;
inline constexpr std::size_t kPlayMaxSuggestionBytes = kPlayMaxSuggestionChars * 3U;

// ---------------------------------------------------------------------------
//  玩家背包 / 物品系统（774 实测线缆；Java 侧真实背包经 JNI 读取）
//
//  ID 来源：paper-1.21.11.jar 的 GameProtocols.details().listPackets 实测 dump
//  （protocol=774，139 clientbound / 66 serverbound；本轮重新生成核对：
//   0x67 clientbound/minecraft:set_held_slot
//   0x12 clientbound/minecraft:container_set_content
//   0x6A clientbound/minecraft:set_player_inventory
//   0x34 serverbound/minecraft:set_carried_item
//   0x37 serverbound/minecraft:set_creative_mode_slot ← 创造模式选物（本轮新增））
//  payload 用真实 STREAM_CODEC 解码回读实测（javap -c + 手工字节喂给真实
//  codec，见 build/tmp/inventory-system/wire_held2.txt 与 J:/tmp/creative_codec）：
//   ItemStack        = VarInt(count)（<=0 即空栈，后无字段）
//                      + VarInt(itemRegistryId)
//                      + VarInt(addedDataComponents=0)
//                      + VarInt(removedDataComponents=0)
//                      （无 DataComponent 的简单物品：stone x64 = 40 01 00 00）
//   set_held_slot    = VarInt(slot)
//   container_set_content = VarInt(containerId) + VarInt(stateId)
//                      + VarInt(listSize) + ItemStack×listSize + ItemStack(carried)
//   set_player_inventory  = VarInt(slot) + ItemStack
//   set_carried_item = short(slot)（2 字节大端）
//   set_creative_mode_slot = short(slot)（2 字节大端，**菜单槽序** 0..45）
//                      + ItemStack（真实 codec 实测：slot=36 REDSTONE_BLOCK x64
//                      = 00 24 40 CF 05 00 00；OPAQUE 物品无组件时 3 个 VarInt 0）
//  itemRegistryId 与 reference/mcdata/items.json 的 id 一致（1505/1505 与真实
//  BuiltInRegistries.ITEM 核对，0 mismatch）——Java 侧 ItemRegistryIds 提供映射。
// ---------------------------------------------------------------------------
inline constexpr std::int32_t kPlayClientboundSetHeldSlot = 0x67;
inline constexpr std::int32_t kPlayClientboundContainerSetContent = 0x12;
inline constexpr std::int32_t kPlayClientboundSetPlayerInventory = 0x6A;
// fix-ui-packets：容器单击回滚三包（774 权威 = Clientbound*Packet 反编译 write 顺序，
// 见 build/tmp/decompiled/net/minecraft/network/protocol/game/）：
//   0x14 set_slot        VarInt(containerId) + VarInt(stateId) + i16(slot) + ItemStack
//                        （AbstractContainerMenu#doClick → Synchronizer#sendSlotChange）
//   0x5E set_cursor_item ItemStack（客户端光标物品；点击后权威光标 = 空）
//   0x22 entity_status   i32(entityId) + i8(eventId)（ServerPlayer#completeUsingItem → 9）
inline constexpr std::int32_t kPlayClientboundContainerSetSlot = 0x14;
inline constexpr std::int32_t kPlayClientboundSetCursorItem = 0x5E;
inline constexpr std::int32_t kPlayClientboundEntityEvent = 0x22;
// ServerPlayer#completeUsingItem 的 entity event id（食物吃完 → 9）。
inline constexpr std::uint8_t kPlayEntityEventCompleteUsingItem = 9;
// A3（R4）：容器 GUI 三个包 ID（权威 = reference/mcdata-remote/1.21.11/protocol.json
// 的 clientbound 映射表 + Paper 抓包实测）：
//   0x07 block_action  0x11 close_window  0x39 open_window
inline constexpr std::int32_t kPlayClientboundBlockAction = 0x07;
inline constexpr std::int32_t kPlayClientboundCloseWindow = 0x11;
inline constexpr std::int32_t kPlayClientboundOpenWindow = 0x39;
// 箱子窗口（MenuType.GENERIC_9X3 = registry ordinal 2，Paper 抓包 inventoryType=2）：
// 27 个容器槽 + 27 主背包 + 9 快捷栏 = 63 槽（与 Paper 抓包 count=0x3f 一致）。
inline constexpr std::int32_t kPlayMenuTypeGeneric9x3 = 2;
inline constexpr std::int32_t kPlayMenuTypeMerchant = 19;
inline constexpr std::int32_t kPlayServerboundSelectTrade = 0x32;
inline constexpr std::int32_t kPlayServerboundSetBeacon = 0x33;
inline constexpr std::int32_t kPlayClientboundMerchantOffers = 0x32;
inline constexpr std::int32_t kPlayChestContainerSlots = 27;
inline constexpr std::int32_t kPlayChestWindowSlots = 63;
// 箱子方块 raw registry id（protocol 0x07 的 blockId 字段口径；双证据：
// reference/mcdata-remote/1.21.11/blocks.json chest.id=200 + Paper 抓包 blockId=200）。
inline constexpr std::int32_t kPlayEnderChestBlockRegistryId = 399;
inline constexpr std::int32_t kPlayChestBlockRegistryId = 200;

// ---------------------------------------------------------------------------
//  P1（5.4/5.5）：熔炉 / 工作台 GUI（774 权威线缆）
//
//  · 0x13 包：protocol.json `packet_craft_progress_bar` =
//      VarInt(windowId) + i16(property) + i16(value)；协议 id 双证据 =
//      build/tmp/play_keepalive/ids_result.txt + build/tmp/tab-complete/ids_result.txt
//      （`0x13 clientbound/minecraft:container_set_data`）；反编译 codec =
//      build/tmp/decompiled/net/minecraft/network/protocol/game/
//      ClientboundContainerSetDataPacket.java（writeContainerId + writeShort ×2）。
//  · MenuType 网络 id = **BuiltInRegistries.MENU 的注册 id**（ClientboundOpenScreenPacket
//      用 ByteBufCodecs.registry(Registries.MENU)）。注册顺序唯一来源 =
//      build/tmp/decompiled/net/minecraft/world/inventory/MenuType.java 的
//      register(...) 顺序（该文件是 1.21.11 服务端反编译产物）：
//        generic_9x1..6 = 0..5、generic_3x3=6、crafter_3x3=7、anvil=8、beacon=9、
//        blast_furnace=10、brewing_stand=11、crafting=12、enchantment=13、
//        furnace=14、grindstone=15、hopper=16、lectern=17、loom=18、merchant=19、
//        shulker_box=20、smithing=21、smoker=22、cartography_table=23、stonecutter=24。
//      交叉校验：箱子 GENERIC_9x3 = 2 与 Paper 抓包 inventoryType=2 一致。
//  · 槽序 / 数据槽：build/tmp/decompiled/.../CraftingMenu.java（0 输出 + 1..9 合成格
//      = 10 容器槽，10..36 主背包，37..45 快捷栏 → 共 46 槽）与
//      AbstractFurnaceMenu.java（0 输入 / 1 燃料 / 2 输出 = 3 容器槽，3..29 主背包，
//      30..38 快捷栏 → 共 39 槽；DATA_COUNT=4，索引见 AbstractFurnaceBlockEntity
//      DATA_LIT_TIME/DATA_LIT_DURATION/DATA_COOKING_PROGRESS/DATA_COOKING_TOTAL_TIME）。
//  · 标题 = 客户端语言文件键（build/tmp/decompiled/assets/minecraft/lang/en_us.json
//      的 container.crafting / container.furnace / container.blast_furnace /
//      container.smoker）；线缆仍是 anonymousNbt 文本组件 {"translate": key}。
//  · 烧炼时长：AbstractFurnaceBlockEntity.BURN_TIME_STANDARD=200；高炉/烟熏器
//      （AbstractFurnaceBlockEntity 子类）标准时长为 100（cookingTotalTime 数据槽值）。
// ---------------------------------------------------------------------------
inline constexpr std::int32_t kPlayClientboundContainerSetData = 0x13;
inline constexpr std::int32_t kPlayClientboundUpdateRecipes = 0x83;
inline constexpr std::int32_t kPlayMenuTypeStonecutter = 24;
inline constexpr std::int32_t kPlayStonecutterContainerSlots = 2;
inline constexpr std::int32_t kPlayStonecutterWindowSlots = kPlayStonecutterContainerSlots + 36;
inline constexpr std::int32_t kPlayMenuTypeSmithing = 21;
inline constexpr std::int32_t kPlaySmithingContainerSlots = 4;
inline constexpr std::int32_t kPlaySmithingWindowSlots = kPlaySmithingContainerSlots + 36;
inline constexpr std::int32_t kPlayMenuTypeCrafting = 12;
inline constexpr std::int32_t kPlayMenuTypeFurnace = 14;
inline constexpr std::int32_t kPlayMenuTypeBlastFurnace = 10;
inline constexpr std::int32_t kPlayMenuTypeSmoker = 22;
inline constexpr std::int32_t kPlayCraftingContainerSlots = 10;
inline constexpr std::int32_t kPlayCraftingWindowSlots = 46;
inline constexpr std::int32_t kPlayFurnaceContainerSlots = 3;
inline constexpr std::int32_t kPlayFurnaceWindowSlots = 39;
inline constexpr std::int32_t kPlayFurnaceDataLitTime = 0;
inline constexpr std::int32_t kPlayFurnaceDataLitDuration = 1;
inline constexpr std::int32_t kPlayFurnaceDataCookingProgress = 2;
inline constexpr std::int32_t kPlayFurnaceDataCookingTotalTime = 3;
inline constexpr std::int32_t kPlayFurnaceCookTicksFurnace = 200;
inline constexpr std::int32_t kPlayFurnaceCookTicksBlastFurnace = 100;
inline constexpr std::int32_t kPlayFurnaceCookTicksSmoker = 100;
inline constexpr std::int32_t kPlayServerboundSetCarriedItem = 0x34;
inline constexpr std::int32_t kPlayServerboundSetCreativeModeSlot = 0x37;

// 玩家背包窗口（InventoryMenu，containerId=0）的 **菜单槽序** 与同步槽数。
//
// **重要（审计 #1 高危修复）**：containerId=0 的 46 槽不是本地背包序，而是
// InventoryMenu 菜单序（反汇编真实 1.21.11 InventoryMenu 常量/构造器）：
//     menu 0      = 合成输出 (RESULT_SLOT)
//     menu 1..4   = 合成输入 (CRAFT_SLOT_START..END，本运行时无合成 -> 恒空)
//     menu 5..8   = 护甲：头盔 / 胸甲 / 护腿 / 靴子 (ARMOR_SLOT_START..END)
//     menu 9..35  = 主背包 (INV_SLOT_START..END)
//     menu 36..44 = 热键栏 hotbar（对应本地 0..8；USE_ROW_SLOT_START..END）
//     menu 45     = 副手 (SHIELD_SLOT)
// 本地背包 41 槽 -> 菜单槽的映射见 play_inventory_menu_slot()：
//     0..8 -> 36..44、9..35 -> 9..35、36->8(靴)、37->7(腿)、38->6(胸)、39->5(头)、40->45。
// 旧实现按本地序平铺（本地 0 落到 menu 0 合成输出槽）= 客户端 hotbar/护甲整体错位，
// 且 stateId 不校验槽内容 -> 静默错，已修。
//
// 注意：Set Player Inventory(0x6A) 的 slot 仍是**本地背包槽序**（0..40），不要映射。
inline constexpr std::int32_t kPlayInventoryContainerId = 0;
inline constexpr std::size_t kPlayInventoryLocalSlots = 41;
inline constexpr std::size_t kPlayInventorySyncSlots = 46;
inline constexpr std::int32_t kPlayInventorySyncStateId = 1;
inline constexpr std::int32_t kPlayInventoryMenuResultSlot = 0;
inline constexpr std::int32_t kPlayInventoryMenuCraftSlotStart = 1;
inline constexpr std::int32_t kPlayInventoryMenuCraftSlotEnd = 5;
inline constexpr std::int32_t kPlayInventoryMenuArmorSlotStart = 5;
inline constexpr std::int32_t kPlayInventoryMenuArmorSlotEnd = 9;
inline constexpr std::int32_t kPlayInventoryMenuInvSlotStart = 9;
inline constexpr std::int32_t kPlayInventoryMenuInvSlotEnd = 36;
inline constexpr std::int32_t kPlayInventoryMenuHotbarSlotStart = 36;
inline constexpr std::int32_t kPlayInventoryMenuHotbarSlotEnd = 45;
inline constexpr std::int32_t kPlayInventoryMenuShieldSlot = 45;

// 本地背包槽（0..40）-> 774 Container Set Content(0x12) 的 InventoryMenu 菜单槽（0..45）；
// 越界返回 -1。映射表见上一个注释块（与 java InventoryLayout.menuSlotOf 完全一致）。
inline constexpr int play_inventory_menu_slot(int local_slot) {
    // 774 InventoryMenu 菜单槽序（反汇编实证，见 play_state.h 注释）。
    if (local_slot < 0 || local_slot >= static_cast<int>(kPlayInventoryLocalSlots)) {
        return -1;
    }
    if (local_slot < 9) {
        return kPlayInventoryMenuHotbarSlotStart + local_slot;  // 0..8 -> 36..44
    }
    if (local_slot < 36) {
        return kPlayInventoryMenuInvSlotStart + (local_slot - 9);  // 9..35 -> 9..35
    }
    switch (local_slot) {
        case 36:
            return 8;  // 靴  -> menu 8 (ARMOR_SLOT_START + 3)
        case 37:
            return 7;  // 腿  -> menu 7
        case 38:
            return 6;  // 胸  -> menu 6
        case 39:
            return 5;  // 头  -> menu 5 (ARMOR_SLOT_START + 0)
        case 40:
            return kPlayInventoryMenuShieldSlot;  // 副手 -> menu 45
        default:
            return -1;  // 不可达：本地槽只有 0..40
    }
}

// Serverbound Player Action 的 action 枚举（774 实测 ordinal；0..7 全部合法）。
//   客户端 `hio.java`（MultiPlayerGameMode）发送点：
//     START(0)=按下/换目标/创造每 5 tick；ABORT(1)=中止；STOP(2)=生存进度满；
//     DROP_ALL(3)/DROP_ITEM(4)=Q/Ctrl+Q；RELEASE(5)=松开使用；SWAP_OFFHAND(6)=F；
//     STAB(7)=穿刺武器攻击（`hio.java:428`，Paper `handlePlayerAction` 有 `case STAB:`）。
enum class PlayPlayerActionType : std::int32_t {
    start_destroy_block = 0,
    abort_destroy_block = 1,
    stop_destroy_block = 2,   // 破块完成（生存）
    drop_item_stack = 3,
    drop_item = 4,
    release_use_item = 5,
    swap_item_with_offhand = 6,
    stab = 7,                 // 穿刺武器攻击（1.21.11，Paper case STAB）
};

// PLAY serverbound 包 ID（774，同一次 dump）：PLAY 分支只做最小处理/忽略。
inline constexpr std::int32_t kPlayServerboundAcceptTeleportation = 0x00;
inline constexpr std::int32_t kPlayServerboundChunkBatchReceived = 0x0A;
inline constexpr std::int32_t kPlayServerboundClientTickEnd = 0x0C;
inline constexpr std::int32_t kPlayServerboundClientInformation = 0x0D;
// Protocol 774 common custom payload: Identifier (VarInt UTF-8 length), then raw bytes.
inline constexpr std::int32_t kPlayServerboundCustomPayload = 0x15;
inline constexpr std::int32_t kPlayClientboundCustomPayload = 0x18;
inline constexpr std::size_t kPlayServerboundCustomPayloadMax = 32767;
inline constexpr std::size_t kPlayClientboundCustomPayloadMax = 1U << 20;
inline constexpr std::int32_t kPlayServerboundKeepAlive = 0x1B;
// Serverbound Lock Difficulty(0x1C)：payload = 1 字节 bool locked
// （protocol.json：toServer 0x1c → lock_difficulty → packet_lock_difficulty{bool}）。
inline constexpr std::int32_t kPlayServerboundLockDifficulty = 0x1C;
inline constexpr std::int32_t kPlayServerboundMovePlayerPos = 0x1D;
inline constexpr std::int32_t kPlayServerboundMovePlayerPosRot = 0x1E;
inline constexpr std::int32_t kPlayServerboundMovePlayerRot = 0x1F;
inline constexpr std::int32_t kPlayServerboundMovePlayerStatusOnly = 0x20;
inline constexpr std::int32_t kPlayServerboundPingRequest = 0x25;
inline constexpr std::int32_t kPlayServerboundPlayerLoaded = 0x2B;
inline constexpr std::int32_t kPlayServerboundPong = 0x2C;

// ---------------------------------------------------------------------------
//  fix-recv-more：本轮补齐的 serverbound 包（recv-matrix C4/C7/C8/C9/C10 + B9）
//
//  ID 来源：reference/mcdata-remote/1.21.11/protocol.json 的 toServer 映射表
//  （"0x04": "change_gamemode" / "0x07": "chat_command_signed" /
//    "0x23": "pick_item_from_block" / "0x24": "pick_item_from_entity" /
//    "0x29": "entity_action"）。
//    · 0x04 change_gamemode      = VarInt(GameType id 0..3)：F3+N / GameModeSwitcher 发
//    · 0x07 chat_command_signed  = String(256) + i64(ts) + i64(salt)
//                                  + argumentSignatures 数组 + VarInt(messageCount)
//                                  + 3B(acknowledged) + i8(checksum)
//                                  客户端 Brigadier 解析异常（如 /tp 缺参）时**离线也发**
//    · 0x29 entity_action        = VarInt(entityId) + VarInt(actionId 0..6)
//                                  + VarInt(jumpBoost)
//    · 0x23 pick_item_from_block = BlockPos + bool(includeData)
//    · 0x24 pick_item_from_entity= VarInt(entityId) + bool(includeData)
// ---------------------------------------------------------------------------
inline constexpr std::int32_t kPlayServerboundChangeGameMode = 0x04;
inline constexpr std::int32_t kPlayServerboundChatCommandSigned = 0x07;
inline constexpr std::int32_t kPlayServerboundPickItemFromBlock = 0x23;
inline constexpr std::int32_t kPlayServerboundPickItemFromEntity = 0x24;
inline constexpr std::int32_t kPlayServerboundEntityAction = 0x29;

// Serverbound Entity Action(0x29) 的 action 枚举 —— **1.21.11 的真实编号**
// （protocol.json play.toServer.types.packet_entity_action 的 mapper，不是旧版
// PRESS_SHIFT_KEY 编号；1.21.11 起潜行/疾跑改由 player_input(0x2A) 的 shift/sprint
// 位驱动，本包只剩下面 7 种）：
//   0=stop_sleeping 1=start_sprinting 2=stop_sprinting 3=start_riding_jump
//   4=stop_riding_jump 5=open_inventory 6=start_fall_flying
enum class PlayEntityActionType : std::int32_t {
    stop_sleeping = 0,
    start_sprinting = 1,
    stop_sprinting = 2,
    start_riding_jump = 3,
    stop_riding_jump = 4,
    open_inventory = 5,
    start_fall_flying = 6,
};

// 一条 Serverbound Entity Action（0x29）解析结果。
// 结构非法（截断/多余字节/action 越界 0..6/负 entityId）才返回 false；
// 语义由调用方处理（疾跑/起床/滑翔/骑乘跳/开物品栏）。
struct PlayEntityAction {
    std::int32_t entity_id = 0;   // 客户端自己的网络实体 id（Paper 校验后忽略该字段）
    std::int32_t action = 0;      // PlayEntityActionType 的 ordinal
    std::int32_t jump_boost = 0;  // start_riding_jump 的马力（0..100；其余动作 0）
};
bool parse_play_entity_action(const PacketView& packet, PlayEntityAction& out,
                              std::string& why);

// KeepAlive 定时：每 10 s 一个（判据如此；真实客户端 15-20 s 收不到会踢人）。
inline constexpr std::chrono::milliseconds kPlayKeepAliveInterval{10000};
// 连续未响应上限：待应答项达到该数量即断开（2 = "连续 2 次未响应"）。
inline constexpr std::size_t kPlayKeepAliveMaxOutstanding = 2;
// fix-recv-more（B9，判据 4）：**宽容策略**。Paper 1.21.11 的
// ServerCommonPacketListenerImpl.handleKeepAlive 对"找到但非队首（乱序）"与
// "无匹配 id"都是立即 disconnect(TIMEOUT)；本运行时按本项目要求放宽：
//   · 命中任何一个待应答项（含乱序）→ 只移除该条，**绝不断连**；
//   · 完全无匹配 → 只记账 + 日志，累计达到本上限才判协议错误（长期乱发才断）；
//   · 真正的"客户端死了"仍由 kPlayKeepAliveMaxOutstanding（连续未应答）兜底。
inline constexpr std::size_t kPlayKeepAliveMaxUnmatched = 8;

// Set Time / 世界时间：默认 6000 = 正午（0 = 日出，12000 = 日落，18000 = 午夜）。
inline constexpr std::int64_t kPlayDefaultWorldTime = 6000;
inline constexpr std::int64_t kPlayDefaultWorldAge = 0;

// 默认游戏模式：1 = creative（本运行时进服即创造，便于创造物品栏验证）。
// 0=生存 1=创造 2=冒险 3=旁观（与 Join Game gamemode 字段同口径）。
inline constexpr std::int32_t kPlayDefaultGamemode = 1;

// ---------------------------------------------------------------------------
//  Game Event(0x26) 的 event id（774，全部来自 paper-1.21.11.jar 反汇编
//  ClientboundGameEventPacket.<clinit> 的 Type 常量序列 = id，以及客户端
//  client.jar + client_mappings 的 ClientPacketListener.handleGameEvent 行为）
//
//  Type 常量表（1.21.11，id 严格按 <clinit> 里 iconst/bipush 顺序）：
//     0 NO_RESPAWN_BLOCK_AVAILABLE   1 START_RAINING      2 STOP_RAINING
//     3 CHANGE_GAME_MODE             4 WIN_GAME           5 DEMO_EVENT
//     6 PLAY_ARROW_HIT_SOUND         7 RAIN_LEVEL_CHANGE  8 THUNDER_LEVEL_CHANGE
//     9 PUFFER_FISH_STING           10 GUARDIAN_ELDER_EFFECT
//    11 IMMEDIATE_RESPAWN           12 LIMITED_CRAFTING  13 LEVEL_CHUNKS_LOAD_START
//
//  客户端实测行为（handleGameEvent 字节码）：
//    START_RAINING(1)       -> ClientLevelData.setRaining(true) + setRainLevel(0.0)
//    STOP_RAINING(2)        -> ClientLevelData.setRaining(false) + setRainLevel(1.0)
//    RAIN_LEVEL_CHANGE(7)   -> Level.setRainLevel(f32)
//    THUNDER_LEVEL_CHANGE(8)-> Level.setThunderLevel(f32)
//  因此"开始下雨"必须用 event=1、"放晴"必须用 event=2 —— **不是** 旧版的
//  "event 1 + value 0/1"（774 已把两句语义拆成两个常量；value 对 1/2 被忽略）。
// ---------------------------------------------------------------------------
inline constexpr std::uint8_t kPlayGameEventStartRaining = 1;
inline constexpr std::uint8_t kPlayGameEventStopRaining = 2;
inline constexpr std::uint8_t kPlayGameEventRainLevelChange = 7;
inline constexpr std::uint8_t kPlayGameEventThunderLevelChange = 8;
// Game Event 13 = LEVEL_CHUNKS_LOAD_START（反汇编
// ClientboundGameEventPacket$Type.<clinit>：第 14 个常量 id=13，已核对）。
inline constexpr std::uint8_t kPlayGameEventLevelChunksLoadStart = 13;

// 调试视距：2 → 49 个发给客户端的区块。
inline constexpr std::int32_t kPlayDebugViewDistance = 2;

// 单个区块 payload 上界（复用 chunk_packet.h 的最坏情况上界）。
inline constexpr std::size_t kPlayChunkPayloadMaxBytes = MC_NET_CHUNK_DATA_MAX_BYTES;

// 超平坦世界的 Sea Level = -63：vanilla `FlatLevelSource.getSeaLevel()` 直接返回
// -63（Paper 1.21.11 jar 反汇编 `bipush -63; ireturn` 确认）；普通世界才是 63。
inline constexpr std::int32_t kPlayFlatSeaLevel = -63;
// 普通（噪声）世界 Sea Level（`Level.getSeaLevel()` 默认 63）。
inline constexpr std::int32_t kPlayNormalSeaLevel = 63;
// 1.21.11 data/minecraft/worldgen/noise_settings/{nether,end}.json.
inline constexpr std::int32_t kPlayNetherSeaLevel = 32;
inline constexpr std::int32_t kPlayEndSeaLevel = 0;

// 由宿主配置（server.properties / CLI）决定的 Join Game 全局字段。
// **在 Acceptor 启动前**由宿主调用 play_set_join_game_config 设置一次；之后
// 只读（实现里用 atomic 保存，连接线程读取无数据竞争）。未调用时使用 vanilla
// 默认值（max_players=20、view/sim=调试视距 2、level_seed=0，保证确定性）。
struct PlayJoinGameConfig {
    std::int32_t max_players = 20;              // 5.  Max Players（vanilla 默认 20）
    std::int32_t view_distance = kPlayDebugViewDistance;       // 6.
    std::int32_t simulation_distance = kPlayDebugViewDistance; // 7.
    std::int64_t level_seed = 0;                // 13. Hashed Seed 的种子来源
};

// Block coordinates, never a player's saved position or the centered landing point.
// The host currently serves a single dimension (minecraft:overworld).
struct PlayWorldSpawn {
    std::int32_t x = 8, y = -59, z = 8;
    float yaw = 0.0F, pitch = 0.0F;
    bool operator==(const PlayWorldSpawn&) const = default;
};

// Initialize before binding Java; only a successfully loaded server world has a save path.
void play_init_world_spawn(PlayWorldSpawn spawn, const std::string& level_path);
PlayWorldSpawn play_world_spawn();
void play_store_world_spawn(PlayWorldSpawn spawn);  // acceptor: under the broadcast mutex
bool play_change_world_spawn(PlayWorldSpawn spawn); // Bukkit/command; broadcasts changes only
void play_store_natural_regeneration(bool enabled);
void play_store_fire_spread_radius(int radius);
// World.save() with no other fields, or shutdown with a time/weather patch.
bool play_read_world_values(int dim, std::vector<std::uint8_t>& result);
bool play_set_world_values(int dim, std::vector<std::uint8_t> bytes);
// dim = -1 at shutdown, otherwise flush only the requested world's data.
int play_save_world_metadata(mc_ws_leveldat_stats& stats,
                             const mc_ws_leveldat_patch* other_fields = nullptr, int dim = -1);

// 设置 Join Game 全局字段（宿主在 net start 之前调用；参数越界时内部 clamp）。
void play_set_join_game_config(const PlayJoinGameConfig& config) noexcept;

// /setidletimeout：玩家空闲踢出阈值（分钟；0 = 关闭）。连接线程每 ≤200ms 检查；
// 空闲 = 超过阈值没有任何"玩家动作"入站包（keepalive/pong/ping/chunk-batch/client-info 等
// 后台包不重置）；触发时发 Disconnect(0x20) "You have been idle for too long!" 并关闭连接。
void set_idle_timeout_minutes(int minutes) noexcept;
int idle_timeout_minutes() noexcept;

// Notify viewers in this dimension. Each connection intersects the changed
// chunk keys with its own sent view before encoding anything.
void play_request_biome_resync(int dimension, const std::vector<std::uint64_t>& chunks);
// 读取当前配置（主要供自测/日志使用；连接线程也可安全调用）。
PlayJoinGameConfig play_join_game_config() noexcept;

// Negative dimension denotes an absent last-death GlobalPos.
struct PlayDeathLocation {
    int dimension = -1;
    int x = 0;
    int y = 0;
    int z = 0;
};

// 一个连接的 PLAY 会话参数（连接线程局部；不跨连接共享）。
struct PlaySession {
    std::int32_t entity_id = 1;             // 必须 > 0
    // 游戏模式（Join Game 的 gamemode 字段）：0=生存 1=创造 2=冒险 3=旁观。
    // 默认 1（本运行时进服即创造）；`MCCHAJIAN_GAMEMODE` 可覆盖（验收"生存模式
    // 不接受 Set Creative Mode Slot"用）。只有 1 允许写创造槽（见 acceptor）。
    std::int32_t gamemode = 1;
    std::int32_t view_distance = kPlayDebugViewDistance;
    std::int32_t simulation_distance = kPlayDebugViewDistance;
    std::int32_t max_players = 20;          // 5.  Max Players（来自宿主配置）
    std::int64_t hashed_seed = 0;           // 13. Hashed Seed（level_seed 的混淆值）
    // The primary generator remains stable as the player travels. Only the
    // overworld can inherit this flag in Join Game and Respawn.
    std::int8_t overworld_is_flat = 1;
    std::int32_t teleport_id = 1;           // 客户端 Teleport Confirm 时原样带回
    double spawn_x = 8.5;                   // 默认出生点（区块 (0,0) 内）
    // fixture 超平坦世界：y=-60 是草方块，可站立面 y=-59（Paper 实测 y=-59.0）。
    double spawn_y = -59.0;
    double spawn_z = 8.5;
    float spawn_yaw = 0.0F;
    float spawn_pitch = 0.0F;
    // fix-reconnect-state（A2）：进服首帧位置/朝向（playerdata 的 Pos/Rotation）。
    // 与 spawn_*（世界出生点）**分离**：Paper 的 Synchronize Player Position(0x46)
    // 发玩家自己的存档位置；而 Set Default Spawn Position(0x5F) 仍是世界出生点
    // （重生/床语义）。默认等于 spawn_*（无存档/新玩家 → 行为逐字不变）。
    double start_x = 8.5;
    double start_y = -59.0;
    double start_z = 8.5;
    float start_yaw = 0.0F;
    float start_pitch = 0.0F;
    int center_cx = 0;                      // Set Center Chunk / 区块网格中心
    int center_cz = 0;
    // B2：当前维度（0=overworld / 1=the_nether / 2=the_end）；Join Game 的
    // Dimension Type / Dimension Name 与初始区块来源都由它决定。
    int dimension = 0;
    std::int64_t world_age = kPlayDefaultWorldAge;    // Set Time.game_time
    std::int64_t world_time = kPlayDefaultWorldTime;  // 未接线时首帧 Set Time.day_time 的回退值
    std::int32_t portal_cooldown = 0;
    PlayDeathLocation last_death{};
};

struct PlaySpawnTerrain {
    std::int8_t is_flat;
    std::int32_t sea_level;
};

// Shared by initial login, saved-dimension reconnect, respawn and portal travel.
inline constexpr PlaySpawnTerrain play_spawn_terrain(const PlaySession& session, int dimension) noexcept {
    if (dimension == 1) return {0, kPlayNetherSeaLevel};
    if (dimension == 2) return {0, kPlayEndSeaLevel};
    return session.overworld_is_flat ? PlaySpawnTerrain{1, kPlayFlatSeaLevel}
                                     : PlaySpawnTerrain{0, kPlayNormalSeaLevel};
}

inline std::int32_t play_join_game_sea_level(const PlaySession& session) noexcept {
    return play_spawn_terrain(session, session.dimension).sea_level;
}

// B2：维度名（0=overworld / 1=the_nether / 2=the_end）与 minecraft:dimension_type
// 注册表线缆 id（core/full 顺序：overworld=0, overworld_caves=1, the_end=2,
// the_nether=3；1.21.11 真实注册表）。
inline constexpr const char* kPlayDimensionNames[3] = {
    "minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"};
inline constexpr std::int32_t kPlayDimensionTypeIds[3] = {0, 3, 2};
inline const char* play_dimension_name(int dimension) noexcept {
    return (dimension >= 0 && dimension <= 2) ? kPlayDimensionNames[dimension]
                                              : kPlayDimensionNames[0];
}
inline std::int32_t play_dimension_type_id(int dimension) noexcept {
    return (dimension >= 0 && dimension <= 2) ? kPlayDimensionTypeIds[dimension] : 0;
}

// 连接序号（Acceptor::connections_total）→ 会话参数。
// **entity_id 不再等于连接序号**：连接序号还包含 STATUS ping 等非玩家连接，
// 直接拿来当实体 ID 会得到 2、3…（Paper 首个玩家 = 1，抓包实测）。这里用
// 首名玩家保留 ID 1，其余玩家与生物、物品和经验球共用同一个原子计数器。
PlaySession make_play_session(std::uint64_t connection_index) noexcept;

// ===========================================================================
//  世界时间 / 天气快照（网络层与 worldtime 状态机之间的**值拷贝**边界）
//
//  数据源是 native/src/world/worldtime.*（root 宿主 tick 线程单写者）。Acceptor
//  只在 tick_world()/set_world_state() 里把 mc_worldtime 读成下面这个 POD，并把
//  一份受 mutex 保护的拷贝留给连接线程（进服首屏）。连接线程绝不直接触碰
//  mc_worldtime —— 满足"世界时间推进在宿主 tick 线程、连接线程只读快照"。
// ===========================================================================
inline constexpr std::int64_t kPlayWorldDayTicks = 24000;  // 一个游戏日的 tick 数

struct PlayWorldSnapshot {
    std::int64_t game_time = kPlayDefaultWorldAge;      // Set Time.i64#1 = 原版 gameTime
    // Set Time.i64#2 = **总 dayTime**（Bukkit World#getFullTime() / ServerLevel.getDayTime()）。
    // vanilla **不归一化**（Paper: ClientboundSetTimePacket(level.getGameTime(),
    // level.getDayTime(), ...)）—— 客户端用 dayTime / 24000 算日计数与月相。
    std::int64_t day_time = kPlayDefaultWorldTime;
    bool daylight_cycle = true;                         // Set Time.tick_day_time
    bool weather_known = false;                         // level.dat 是否带天气数据
    bool raining = false;
    bool thundering = false;
    float rain_level = 0.0F;
    float thunder_level = 0.0F;
};

// 快照 → Clientbound Set Time(0x6F) 完整帧：i64 game_time + i64 day_time +
// bool tick_day_time。两个 i64 都按快照原值发送（都**不归一化**）：field2 必须是
// 总 dayTime（day=30000 就发 30000，不能发 30000 % 24000 = 6000）。
void append_play_set_time_snapshot(WriteBuffer& out, const PlayWorldSnapshot& snapshot);

// Weather levels are initialized from the loaded flags, then updated once per host tick.
void initialize_play_weather_levels(PlayWorldSnapshot& snapshot) noexcept;
void advance_play_weather_levels(const PlayWorldSnapshot& before, PlayWorldSnapshot& after) noexcept;

inline bool play_weather_matches(const PlayWorldSnapshot& a, const PlayWorldSnapshot& b) noexcept {
    return a.weather_known == b.weather_known && a.rain_level == b.rain_level &&
           a.thunder_level == b.thunder_level;
}

// 天气 Game Event 计划（先 plan 后 encode：调用方可逐条打日志再写 socket）。
// 一次天气变化最多 3 个事件（开始/放晴 + 雨等级 + 雷等级）。
inline constexpr std::size_t kPlayMaxWeatherEvents = 3;
struct PlayWeatherEvent {
    std::uint8_t event = 0;   // kPlayGameEventStartRaining / ...RainLevelChange / ...
    float value = 0.0F;       // game event 的 f32 value
};

// Join baseline follows PlayerList::sendLevelInfo: during effective rain,
// send DOWNFALL (wire ID 2), the current rain level and any nonzero thunder level.
// 返回计划事件数（可能 > cap；cap 不足时只写入前 cap 个）。
std::size_t plan_play_weather_baseline(const PlayWorldSnapshot& snapshot,
                                       PlayWeatherEvent* out, std::size_t cap) noexcept;

// On a crossing of the effective rain threshold, send the weather event before
// the rain level because the client resets the level on that event. Otherwise
// send only changed levels. A transition from unknown uses the join baseline.
// 返回计划事件数（可能 > cap）。
std::size_t plan_play_weather_change(const PlayWorldSnapshot& before,
                                     const PlayWorldSnapshot& after,
                                     PlayWeatherEvent* out, std::size_t cap) noexcept;

// 事件列表 → 每个事件一帧 Clientbound Game Event(0x26)（u8 event + f32 value）。
void append_play_weather_events(WriteBuffer& out, const PlayWeatherEvent* events,
                                std::size_t count);

// 日志用：Game Event event id 的稳定名字（未知返回 "UNKNOWN"）。
const char* play_game_event_name(std::uint8_t event) noexcept;

// 以下 append_* 都追加**一个完整帧**（VarInt 长 + VarInt 包 ID + payload）。
// 成功返回 true；编码失败（参数/缓冲/字段越界）返回 false 并填 err，不产生半包。
bool append_play_join_game(WriteBuffer& out, const PlaySession& session, std::string& err);
bool append_play_sync_position(WriteBuffer& out, const PlaySession& session, std::string& err);
bool append_play_sync_position(WriteBuffer& out, const PlaySession& session, std::string& err,
                               std::uint32_t velocity_relatives);
void append_play_set_center_chunk(WriteBuffer& out, const PlaySession& session);
void append_play_game_event(WriteBuffer& out, std::uint8_t event, float value);

// ---------------------------------------------------------------------------
//  KeepAlive（0x2B / 0x1B）
// ---------------------------------------------------------------------------
struct PlayKeepAlivePending {
    std::int64_t id = 0;                                // 已发出、待应答的 id
    std::chrono::steady_clock::time_point sent_at{};     // 发出时刻（算 RTT 用）
};

struct PlayKeepAlive {
    std::int64_t next_id = 1;                 // 单调递增（i64）
    std::vector<PlayKeepAlivePending> outstanding;  // 已发未答（旧 → 新）
    std::chrono::steady_clock::time_point next_send_at{};  // time_point{} = 未启动
    std::uint64_t sent_total = 0;
    std::uint64_t answered_total = 0;
    // fix-recv-more（B9，判据 4）：宽容策略的诊断计数（只记账，不产生断线）。
    std::uint64_t out_of_order_total = 0;  // 命中但非队首（乱序应答）的次数
    std::uint64_t unmatched_total = 0;     // 完全无匹配 id 的次数
};

enum class PlayKeepAliveAction : std::uint8_t {
    idle = 0,   // 还没到发送时刻
    send,       // 到点：out_id 是要发送的新 id（调用方负责 append + send）
    timed_out,  // 连续未响应达到上限：调用方断开连接，why 是断线原因
};

// 非阻塞 tick（每次连接线程循环调用，最多 200 ms 一次）：
//   到点 → send；若已有 kPlayKeepAliveMaxOutstanding 个待应答 → timed_out。
PlayKeepAliveAction play_keep_alive_tick(PlayKeepAlive& state,
                                         std::chrono::steady_clock::time_point now,
                                         std::int64_t& out_id, std::string& why);
// 进入 PLAY 时调用：立即安排第一个 KeepAlive（真实客户端 ~15-20 s 收不到就踢）。
void play_keep_alive_start(PlayKeepAlive& state,
                           std::chrono::steady_clock::time_point now);
// 处理客户端的 Serverbound KeepAlive（fix-recv-more B9：**宽容**，见
// kPlayKeepAliveMaxUnmatched 注释）：
//   · id 命中任意待应答项（含乱序）→ 移除该条（乱序只移该条，不移更旧项），返回 true；
//   · 无匹配 → 记账 + 递增 unmatched_total，只有累计达到 kPlayKeepAliveMaxUnmatched
//     才返回 false（协议错误）；单次/少量乱发**不断连**。
// out_latency_ms 可为 null；out_keep 可回填本次应答的分类（诊断/日志用）。
bool play_keep_alive_on_response(PlayKeepAlive& state, std::int64_t id,
                                 std::chrono::steady_clock::time_point now,
                                 std::int64_t* out_latency_ms, std::string& why);

// 追加 Clientbound KeepAlive 完整帧（payload = i64 id）。
void append_play_keep_alive(WriteBuffer& out, std::int64_t id);
// 解析 Serverbound KeepAlive（payload 必须恰好 8 字节 i64）。
bool parse_play_keep_alive(const PacketView& packet, std::int64_t& out_id,
                           std::string& why);

// ---------------------------------------------------------------------------
//  Chunk Batch（0x0C start / 0x0B finished）
// ---------------------------------------------------------------------------
// Clientbound Chunk Batch Start（空 payload；vanilla 在一批 Chunk Data 之前发）。
void append_play_chunk_batch_start(WriteBuffer& out);
// Clientbound Chunk Batch Finished（payload = VarInt batch_size，>= 0）。
void append_play_chunk_batch_finished(WriteBuffer& out, std::int32_t batch_size);

// ---------------------------------------------------------------------------
//  Set Time（0x6F）：774 = i64 game_time + i64 day_time + bool tick_day_time
// ---------------------------------------------------------------------------
void append_play_set_time(WriteBuffer& out, std::int64_t game_time,
                         std::int64_t day_time, bool tick_day_time);
// 世界时间来源：环境变量 MC_WORLD_TIME（0..24000，非法值忽略）> 默认 6000。
// 注：主程序的 --world-time 需要改 main.cpp（不在本模块写域），故用环境变量。
std::int64_t resolve_play_world_time() noexcept;

// 游戏模式来源：环境变量 MCCHAJIAN_GAMEMODE（vanilla GameType 名字
// survival|creative|adventure|spectator，大小写不敏感；数字 0..3 兼容旧写法；
// 非法值明确报错到 stderr 后回退）> 默认 1(creative)。名字→数字映射取自 jar
// 反汇编（GameType <clinit>：SURVIVAL=0/CREATIVE=1/ADVENTURE=2/SPECTATOR=3）。
// 用于两条验收：① 默认创造进服；② 生存（=0）时 Serverbound Set Creative Mode
// Slot(0x37) 必须被明确拒绝（且不改服务端背包）。
std::int32_t resolve_play_gamemode() noexcept;

// ---------------------------------------------------------------------------
//  Ping（serverbound 0x25 -> clientbound 0x3C）
// ---------------------------------------------------------------------------
bool parse_play_ping_request(const PacketView& packet, std::int64_t& out_time,
                             std::string& why);
void append_play_pong_response(WriteBuffer& out, std::int64_t time);

// ---------------------------------------------------------------------------
//  Client Information（serverbound 0x0D）
// ---------------------------------------------------------------------------
struct PlayClientInformation {
    std::string locale = "en_us";   // 协议 String（客户端构造时限制 16 字符）
    std::int32_t view_distance = 0; // 协议 byte（writeByte）
    std::int32_t chat_visibility = 0;   // VarInt enum：0 FULL / 1 SYSTEM / 2 HIDDEN
    bool chat_colors = false;
    std::int32_t skin_parts = 0;        // u8 位图
    std::int32_t main_hand = 0;         // VarInt enum：0 LEFT / 1 RIGHT
    bool text_filtering_enabled = false;
    bool allows_listing = false;
    std::int32_t particle_status = 0;   // VarInt enum：0 ALL / 1 DECREASED / 2 MINIMAL
};
// 解析并校验（字段顺序/类型见文件头 javap -c 实测）。解析失败填 why。
bool parse_play_client_information(const PacketView& packet, PlayClientInformation& out,
                                   std::string& why);

// ===========================================================================
//  N4：玩家移动（serverbound 0x1D / 0x1E / 0x1F / 0x20）
//
//  "不信任客户端"在此层落地：格式解析只负责线缆布局，语义校验（有限值/位移上限/
//  世界边界）在 play_apply_move_player() 里；拒绝时**不修改**当前位置。
// ===========================================================================

// 单包允许的最大位移（格）。超过即判定为瞬移作弊包，拒绝并记录日志。
inline constexpr double kPlayMaxMoveDistancePerPacket = 100.0;
// 世界水平坐标绝对值上限（与 MC 世界边界 ±30,000,000 一致）。
inline constexpr double kPlayMaxAbsHorizontal = 30000000.0;
// 垂直坐标绝对值上限（超平坦世界实际只有 -64..320，给足余量但拒绝极端值）。
inline constexpr double kPlayMaxAbsVertical = 4096.0;

// 连接局部权威位置（服务端视角；客户端预测值不参与任何判定）。
// Standing, crouching, gliding, swimming and sleeping use the same precedence
// as the serialized pose and the server's authoritative eye position.
inline constexpr double kPlayEyeHeightStanding = 1.62;
/** 潜行眼睛高度（vanilla Player.getEyeHeight(Pose.SNEAKING) = 1.27）。 */
inline constexpr double kPlayEyeHeightSneaking = 1.27;
inline constexpr double kPlayEyeHeightGliding = 0.4;
inline constexpr double player_eye_height(unsigned pose_bits) noexcept {
    return (pose_bits & 8u) ? 0.2 : (pose_bits & (4u | 16u)) ? kPlayEyeHeightGliding
            : (pose_bits & 1u) ? kPlayEyeHeightSneaking : kPlayEyeHeightStanding;
}

struct PlayPosition {
    double x = 8.5;
    double y = -60.0;              // 脚部（vanilla position.y 同为脚）
    double z = 8.5;
    float yaw = 0.0F;
    float pitch = 0.0F;
    bool on_ground = false;
    // 眼睛高度（相对脚部）。vanilla Player.getEyePosition() = position + getEyeHeight()。
    // 由 Serverbound Player Input(0x2A) 的 shift 位维护：站立 1.62 / 潜行 1.27
    // （parse_play_player_input + handle_play_player_input）。爬行 0.27 未建模。
    double eye_height = kPlayEyeHeightStanding;
};

// 从会话的出生点参数生成连接局部初始位置（PLAY 首屏 Synchronize Player Position
// 发的就是这组坐标；之后由 Move Player 包更新）。
PlayPosition make_play_position(const PlaySession& session) noexcept;

// Called lazily by world simulation at most once per active tick. Excludes spectators.
void play_simulation_positions(int dimension, std::vector<PlayPosition>& out);

// 一条 serverbound 移动包的解析结果（has_position/has_rotation 区分四种包）。
struct PlayMovePacket {
    bool has_position = false;    // Pos / PosRot
    bool has_rotation = false;    // PosRot / Rot
    double x = 0.0;
    double y = 0.0;
    double z = 0.0;
    float yaw = 0.0F;
    float pitch = 0.0F;
    bool on_ground = false;
    bool horizontal_collision = false;
};

// 解析移动包（packet.id 必须是 kPlayServerboundMovePlayer* 之一）。
// 长度/字段严格匹配（Pos=25B / PosRot=33B / Rot=9B / StatusOnly=1B），失败填 why。
bool parse_play_move_player(const PacketView& packet, PlayMovePacket& out, std::string& why);

enum class PlayMoveStatus : std::uint8_t {
    accepted = 0,
    rejected,   // 作弊/非法输入：位置不变，reason 说明原因（调用方记日志）
};

struct PlayMoveResult {
    PlayMoveStatus status = PlayMoveStatus::rejected;
    double step = 0.0;          // 本次位移（格）；has_position=false 时 0
    std::string reason;         // status==rejected 时的原因
};

// 校验并把一包移动应用到 position。
//   · 坐标/朝向全部必须是有限值（拒绝 NaN / Infinity）；
//   · |x|,|z| ≤ 3e7、|y| ≤ 4096；
//   · 单包位移 ≤ 100 格。
// 任一失败 → rejected，position 保持原值。
PlayMoveResult play_apply_move_player(PlayPosition& position, const PlayMovePacket& move);

// ===========================================================================
//  N4：动态区块视图（增量集合）
//
//  sent 记录"已经发给该客户端的区块坐标集合"，移动时只发差集：
//    进入视距 → Level Chunk With Light(0x2C)；离开视距 → Forget Level Chunk(0x25)。
//  ChunkTrackingView.Positioned 枚举中心 ± (view_distance + 1)，再按发送范围过滤。
// ===========================================================================
inline constexpr std::int32_t kPlayMinViewDistance = 2;
inline constexpr std::int32_t kPlayMaxViewDistance = 8;
inline constexpr std::size_t kPlayMaxTrackedChunks = 512;
static_assert((2 * kPlayMaxViewDistance + 3) * (2 * kPlayMaxViewDistance + 3)
              <= kPlayMaxTrackedChunks);

// 区块坐标 → 64 位键（本模块内部使用，只需双射；与 ChunkPos.toLong 无关）。
std::uint64_t play_chunk_key(int cx, int cz) noexcept;
// 视距 clamp：<2 → 2，>8 → 8，其它原样。非法负值同样落到下限。
std::int32_t play_clamp_view_distance(std::int32_t requested) noexcept;
// 客户端请求视距的**服务端权威上界**（Paper/moonrise
// RegionizedPlayerChunkLoader$PlayerChunkLoaderData.getSendViewDistance 实测公式：
// 客户端请求只能逼近、不能越过服务端 view-distance 派生的上界）：
//   effective = min(server_view_distance, clamp(requested, 2, 8))
// 两个入参各自先按上面的规则 clamp 到 [2,8]；server_view_distance 取宿主配置
// （play_join_game_config().view_distance，已在 play_set_join_game_config 里 clamp）。
// 返回可直接用于 Set Chunk Cache Radius(0x5D) 与区块差集补发的 effective 视距。
std::int32_t play_clamp_view_distance(std::int32_t requested,
                                      std::int32_t server_view_distance) noexcept;

struct PlayChunkView {
    int center_cx = 0;
    int center_cz = 0;
    std::int32_t view_distance = kPlayDebugViewDistance;
    std::set<std::uint64_t> sent;   // 已发送（客户端当前应持有）的区块键
};

// 一次中心/视距变化带来的区块增量（坐标对，供调用方编码 Forget/Chunk Data）。
struct PlayChunkDelta {
    bool center_changed = false;
    std::vector<std::pair<int, int>> added;     // 进入视距：要发 Level Chunk
    std::vector<std::pair<int, int>> removed;   // 离开视距：要发 Forget Level Chunk
};

// Enumerate the 1.21.11 chunk send footprint for a clamped view distance.
std::vector<std::pair<int, int>> play_chunk_view_coordinates(
    int cx, int cz, std::int32_t view_distance);

// Record the initial footprint as sent after the join packets succeed.
void play_chunk_view_reset(PlayChunkView& view, int cx, int cz, std::int32_t view_distance);

// On a center or distance change, update sent and return the two set differences.
void play_chunk_view_update(PlayChunkView& view, int cx, int cz,
                            std::int32_t view_distance, PlayChunkDelta& delta);

// ===========================================================================
//  N4：动态区块 / 位置同步 / 玩家可见性 包编码
// ===========================================================================

// Set Center Chunk（0x5C）：VarInt chunkX + VarInt chunkZ。
void append_play_set_center_chunk_coords(WriteBuffer& out, int cx, int cz);
// Set Chunk Cache Radius（0x5D，774 实测）：VarInt radius。
// 客户端 Client Information 的视距被采纳/clamp 后必须同步它，否则"服务端发区块的
// 半径"与"客户端认为的渲染半径"不一致（vanilla 也会在视距变化时发这个包）。
void append_play_set_chunk_cache_radius(WriteBuffer& out, std::int32_t radius);
// Forget Level Chunk（0x25）：i64 ChunkPos.toLong()（x 低 32 / z 高 32）。
void append_play_forget_level_chunk(WriteBuffer& out, int cx, int cz);
// Teleport Entity（0x7B）：绝对坐标，Relative 位图 = 0，deltaMovement = 0。
// 只发给**其他**玩家（自己客户端本地预测，不回发）。
void append_play_teleport_entity(WriteBuffer& out, std::int32_t entity_id,
                                 const PlayPosition& position);
// Remove Entities（0x4B）：VarInt 个数 + entity_id × N。
void append_play_remove_entities(WriteBuffer& out, const std::int32_t* entity_ids,
                                 std::size_t count);
// Take Item Entity (0x7A): collected entity ID, collector entity ID, count.
void append_play_take_item_entity(WriteBuffer& out, std::int32_t item_entity_id,
                                  std::int32_t collector_entity_id, std::int32_t count);

// ===========================================================================
//  实体追踪（ServerEntity#sendChanges 等价实现）—— 774 五个包
//
//  权威源码：build/tmp/decompiled/net/minecraft/server/level/ServerEntity.java:150-260
//  （sendChanges），以及各包的 write()：
//    · rel_entity_move      (0x33) ClientboundMoveEntityPacket.Pos
//    · entity_move_look     (0x34) ClientboundMoveEntityPacket.PosRot
//    · entity_look          (0x36) ClientboundMoveEntityPacket.Rot
//    · entity_head_rotation (0x51) ClientboundRotateHeadPacket
//    · sync_entity_position (0x23) ClientboundEntityPositionSyncPacket
//    · entity_velocity      (0x63) ClientboundSetEntityMotionPacket
//
//  **定点（铁律第四条）**：
//    VecDeltaCodec.encode(v) = Math.round(v * 4096.0)（TRUNCATION_STEPS = 4096）
//    相对位移 = encode(cur) - encode(base)，写 i16 → 单轴可表示 ±32767/4096
//    = ±7.999755859375 格；**超出即必须改发 0x23（绝对坐标）**（ServerEntity
//    :215 的 flag5 判据与本实现逐字一致）。
//    朝向定点 Mth.packDegrees(d) = (byte)floor(d * 256 / 360)（ServerEntity:199）。
//
//  线缆（byte 级）：
//    0x33 Pos     : VarInt id + i16 dx + i16 dy + i16 dz + bool onGround
//    0x34 PosRot  : VarInt id + i16 dx + i16 dy + i16 dz + i8 yRot + i8 xRot + bool
//    0x36 Rot     : VarInt id + i8 yRot + i8 xRot + bool onGround
//    0x51 RotateHead : VarInt id + i8 headYaw（**没有** onGround 尾字段）
//    0x23 EntityPositionSync : VarInt id + f64 x/y/z + f64 dx/dy/dz +
//                   f32 yRot + f32 xRot + bool onGround（= PositionMoveRotation.STREAM_CODEC）
//    0x63 SetEntityMotion : VarInt id + **LpVec3**（FriendlyByteBuf.writeLpVec3）
//  （0x33/0x34/0x36 的 onGround 是单字节 bool；Java 侧 writeBoolean = 0/1。）
// ===========================================================================
inline constexpr std::int32_t kPlayClientboundRelEntityMove = 0x33;
inline constexpr std::int32_t kPlayClientboundEntityMoveLook = 0x34;
inline constexpr std::int32_t kPlayClientboundEntityLook = 0x36;
inline constexpr std::int32_t kPlayClientboundEntityHeadRotation = 0x51;
inline constexpr std::int32_t kPlayClientboundSyncEntityPosition = 0x23;
inline constexpr std::int32_t kPlayClientboundEntityVelocity = 0x63;

/** VecDeltaCodec.TRUNCATION_STEPS：相对位移定点步长（1/4096 格）。 */
inline constexpr double kPlayVecDeltaSteps = 4096.0;
/** 单轴相对位移可表示的格数上限：32767 / 4096（与 ServerEntity:215 的 i16 溢出判据同源）。 */
inline constexpr double kPlayRelMoveMaxBlocks = 32767.0 / kPlayVecDeltaSteps;
/** ServerEntity.TOLERANCE_LEVEL_POSITION = 7.6293945E-6F（位移平方判"有变化"）。 */
inline constexpr double kPlayTrackPosToleranceSq = 7.6293945E-6;

/** Math.round(value * 4096.0) —— Java Math.round 语义（floor(v + 0.5)）。 */
std::int64_t play_vec_delta_encode(double value) noexcept;
// 朝向定点 Mth.packDegrees 已在下方声明（play_pack_degrees，Add Entity 编码复用）。

/** LpVec3 编码（零速度 = 单字节 0x00；否则 2B 头 + 4B 中段 + 可选 VarInt 尾）。 */
void append_play_lp_vec3(WriteBuffer& out, double x, double y, double z);

/** 0x33：相对移动（i16 定点位移 + onGround）。 */
void append_play_rel_entity_move(WriteBuffer& out, std::int32_t entity_id,
                                 std::int16_t dx, std::int16_t dy, std::int16_t dz,
                                 bool on_ground);
/** 0x34：相对移动 + 视角（i16 定点位移 + i8 yaw/pitch + onGround）。 */
void append_play_entity_move_look(WriteBuffer& out, std::int32_t entity_id,
                                  std::int16_t dx, std::int16_t dy, std::int16_t dz,
                                  std::int8_t yaw, std::int8_t pitch, bool on_ground);
/** 0x36：仅视角（i8 yaw/pitch + onGround）。 */
void append_play_entity_look(WriteBuffer& out, std::int32_t entity_id, std::int8_t yaw,
                             std::int8_t pitch, bool on_ground);
/** 0x51：头部朝向（i8 headYaw；无 onGround 字段）。 */
void append_play_entity_head_rotation(WriteBuffer& out, std::int32_t entity_id,
                                      std::int8_t head_yaw);
/** 0x23：绝对同步（位置 + 速度 + 朝向 + onGround）。 */
void append_play_sync_entity_position(WriteBuffer& out, std::int32_t entity_id, double x,
                                      double y, double z, double dx, double dy, double dz,
                                      float yaw, float pitch, bool on_ground);
/** 0x63：实体速度（LpVec3）。 */
void append_play_entity_velocity(WriteBuffer& out, std::int32_t entity_id, double dx,
                                 double dy, double dz);

// ---------------------------------------------------------------------------
//  P1-10：掉落物实体（minecraft:item，ENTITY_TYPE id=71）—— Add Entity 用同一套
//  PlayAddEntityTemplate（entity_type_id=71），事件数据用 Set Entity Data(0x61)。
//
//  Set Entity Data 774 线缆（ItemEntity.DATA_ITEM；已由 build/tmp/drop_items 的
//  真实 codec 实测：index=8、serializerId=7）：
//    VarInt entity_id
//    VarInt index          = 8   （ItemEntity.DATA_ITEM）
//    VarInt serializer_id  = 7   （EntityDataSerializers.ITEM_STACK）
//    ItemStack             = count(>0) VarInt + itemRegistryId VarInt + DataComponentPatch
//                            （P2-05：从 itemdrop 侧车 nbt 列取；无 NBT → 0,0）
//    0xFF                  = 终止符（**单字节 255**，不是 VarInt）
// ---------------------------------------------------------------------------
inline constexpr std::int32_t kPlayEntityTypeItem = 71;  // 774 ENTITY_TYPE id
/** fix-recv-more（C8）：zombie 的拾取结果物品 = zombie_spawn_egg。
 *  774 item registry id = 1182（reference/mcdata/items.json 实测
 *  {"id":1182,"name":"zombie_spawn_egg"}，与 Java ItemRegistryIds 同源）。 */
inline constexpr std::int32_t kPlayItemZombieSpawnEggId = 1182;
/** ItemEntity.DATA_ITEM 的 synched-data index（774 实测）。 */
inline constexpr std::int32_t kPlayItemEntityDataIndex = 8;
/** EntityDataSerializers.ITEM_STACK 的序列化器 id（774 实测）。 */
inline constexpr std::int32_t kPlayItemEntityDataSerializer = 7;

// 追加一帧 Set Entity Data(0x61)：把 item 实体当前持有的 ItemStack 同步给客户端。
void append_play_set_entity_data_item(WriteBuffer& out, std::int32_t entity_id,
                                      std::int32_t count,
                                      std::int32_t item_registry_id);
// The observer pass already owns a validated patch. Avoid an ID-to-slot scan per viewer.
void append_play_set_entity_data_item(WriteBuffer& out, std::int32_t entity_id,
                                      std::int32_t count, std::int32_t item_registry_id,
                                      const std::uint8_t* patch, std::size_t patch_size);

// 追加一帧 Set Entity Data(0x61)：**本地玩家自己**的血量/hat 层（Paper 每次 join 都发）。
//
// 线缆（Paper 1.21.11 实测抓包 run7/paper seq69，逐字节）：
//   61 01 09 03 41a00000 10 00 7f ff
//   = VarInt(entityId=1) + entry(key=9, serializerId=3 float, 20.0)
//                        + entry(key=16, serializerId=0 byte, 127)
//                        + 0xFF（SynchedEntityData 终止符，单字节）
// entityId <= 0 时不发包（不编造实体）。health 取真实玩家血量（new join = 20.0）。
void append_play_set_entity_data_player(WriteBuffer& out, std::int32_t entity_id,
                                        float health);

// ---------------------------------------------------------------------------
//  fix-recv-more（C4，判据 3）：玩家姿态的 Set Entity Data(0x61) 广播
//
//  真实客户端从**别人**视角看到"潜行/疾跑/鞘翅"靠的是实体元数据，不是玩家自己的
//  输入包。vanilla 线缆（1.21.11 实测推导，见源码头注释）：
//    VarInt(entityId)
//    entry index 0 = DATA_SHARED_FLAGS_ID，serializer 0 = BYTE，值 = shared flags
//                    bit1 = shiftKeyDown(潜行) / bit3 = sprinting（Entity 的
//                    setShiftKeyDown/setSprinting 就是 setSharedFlag(1/3)）
//    entry index 6 = DATA_POSE，serializer 20 = POSE（EntityDataSerializers 注册序
//                    第 20 个），值 = Pose.id（0=standing / 1=fall_flying /
//                    2=sleeping / 3=swimming / 5=crouching）
//    0xFF 终止符
//  索引依据（decompile 实测）：Entity 的 8 个 accessor 依次 0..7（shared flags=0）、
//  LivingEntity 从 8 起（flags=8、health=9 —— 与既有 0x61 玩家血量 key=9 抓包一致）、
//  Avatar 从 15 起（main_hand=15、mode_customisation=16 —— 与既有 hat key=16 一致），
//  故 flags=0、pose=6 成立。
void append_play_set_entity_data_player_state(WriteBuffer& out, std::int32_t entity_id,
                                             bool sneaking, bool sprinting,
                                             bool fall_flying, int sleep_update = -1,
                                             std::int64_t bed_position = 0, bool swimming = false,
                                             bool burning = false, bool glowing = false);

void append_play_dragon(WriteBuffer& out, std::int32_t entity, float health, int phase);
void append_play_mob_age(WriteBuffer& out, std::int32_t entity_id, bool baby, int chicken_variant = -1);
void append_play_entity_flags(WriteBuffer& out, std::int32_t entity_id, std::uint8_t flags);

void append_play_player_air(WriteBuffer& out, std::int32_t entity_id, std::int32_t air);

/** Entity.sharedFlags 的位（setSharedFlag 的 flag 序号）。 */
inline constexpr std::uint8_t kPlayEntityFlagOnFire = 1U << 0;     // flag 0
inline constexpr std::uint8_t kPlayEntityFlagSneaking = 1U << 1;   // flag 1
inline constexpr std::uint8_t kPlayEntityFlagSprinting = 1U << 3;  // flag 3
inline constexpr std::uint8_t kPlayEntityFlagSwimming = 1U << 4;
inline constexpr std::uint8_t kPlayEntityFlagInvisible = 1U << 5;
inline constexpr std::uint8_t kPlayEntityFlagGlowing = 1U << 6;
inline constexpr std::uint8_t kPlayEntityFlagGliding = 1U << 7;     // flag 7
/** Pose.id（BY_ID / STREAM_CODEC 的 VarInt 值）。 */
inline constexpr std::int32_t kPlayPoseStanding = 0;
inline constexpr std::int32_t kPlayPoseFallFlying = 1;
inline constexpr std::int32_t kPlayPoseSleeping = 2;
inline constexpr std::int32_t kPlayPoseSwimming = 3;
inline constexpr std::int32_t kPlayPoseCrouching = 5;

// 追加一帧 Entity Update Attributes(0x81)：**本地玩家自己**的 3 条基础属性。
//
// 线缆（protocol.json packet_entity_update_attributes + Paper 实测 run7/paper seq77）：
//   VarInt(entityId) + VarInt(count=3)
//   + count × { VarInt(attributeId) + f64(base) + VarInt(modifierCount)
//               + modifiers × { String(uuid) + f64(amount) + i8(operation) } }
// attribute id 取自 protocol.json play.toClient.types.packet_entity_update_attributes
// key mapper（网络注册表序，**不是** Bukkit Attribute.ordinal）：
//   6 = player.block_interaction_range，10 = player.entity_interaction_range，
//   22 = generic.movement_speed。
// creative=true 时补 Paper 同样的两个 creative modifier
// （entity_interaction_range +2.0 / block_interaction_range +0.5，operation=0），
// 与 run7/paper 抓包逐字节一致；非 creative 只发 base 值（不加不存在的加成）。
void append_play_player_update_attributes(WriteBuffer& out, std::int32_t entity_id,
                                         bool creative);
// 追加一帧 ClientboundDisconnect(0x20)：payload = 纯文本 Component NBT（根 TAG_String + mUTF，
// 与 Java MessageWire.componentNbt(plain) 逐字节同构；用于 native 侧空闲踢出等无 Java 路径）。
void append_play_disconnect_plain(WriteBuffer& out, const std::string& text);

// ===========================================================================
//  P0：Add Entity（0x01）—— 玩家实体生成（"多人可玩"的唯一阻塞项）
//
//  774 真实线缆（paper-1.21.11.jar 的 GameProtocols.details().listPackets +
//  javap -p -c ClientboundAddEntityPacket.write + 真实 STREAM_CODEC 编码，
//  见 build/tmp/add_entity/{ids_result.txt,golden.txt}）：
//
//    VarInt  entity_id
//    UUID    16B（大端 high/low 各 8B；离线 UUID 来自 login.cpp 的
//             UUID.nameUUIDFromBytes("OfflinePlayer:"+name)）
//    VarInt  entity_type  ← **注册表 id**（ByteBufCodecs.registry(Registries.ENTITY_TYPE)
//             = BuiltInRegistries.ENTITY_TYPE.getId(type)），不是枚举 ordinal。
//             774 实测 minecraft:player = 155（zombie=150），所以是 2 字节 VarInt
//             9B 01；**不是** 1 字节。
//    f64     x, y, z（三轴绝对坐标，网络序大端）
//    LpVec3  deltaMovement：Vec3.ZERO 的真实编码就是 1 字节 0x00
//             （LpVec3.write：absMax < 3.051944088384301E-5 → writeByte(0)）。
//             本实现速度恒为 0（不知道权威速度就不伪造）。
//    i8      xRot = Mth.packDegrees(pitch) = (byte)floor(pitch*256/360)
//    i8      yRot = Mth.packDegrees(yaw)
//    i8      yHeadRot = Mth.packDegrees(yaw)（服务端不做独立头部朝向）
//    VarInt  data = 0（玩家实体无额外数据）
//
//  实测 golden（id=2、AE_Alice 离线 UUID、pos=(8.5,-60,8.5)、朝向全 0）：
//    payload = 02 60FE6133...9423 9B01 4021000000000000 C04E000000000000
//              4021000000000000 00 000000 00
//    frame   = 31 01 <payload>（0x31 = body 49B = 1B 包 ID + 48B payload）
//  C++ 侧对同一输入逐字节一致（见 build/tmp/add_entity/selftest）。
//
//  ---------------------------------------------------------------------------
//  性能（第一版即热路径，不做事后补票）
//  ---------------------------------------------------------------------------
//  单次编码 = "不变前缀"（帧长 + 包 ID + entity_id + UUID + entity_type，进 PLAY
//  时**预计算一次**）+ 24B 坐标 + 5B 常量（LpVec3 0 / 3 个朝向字节 / data 0）。
//  `write_play_add_entity()` 只做一次定长 memcpy + 24 字节大端写入，**零分配、
//  零分支（除模板有效性）**；`PlayAddEntityTemplate` 不持有堆内存，可安全放进
//  PlaySlot（每槽一个）。
//
//  广播侧同样是 O(N) 最少编码：新玩家进服时
//    · 给"其他所有玩家"的 Player Info Update + Add Entity 字节**完全相同** →
//      只编码 1 次、复用同一份帧扇出 N 次；
//    · 给新玩家自己的 N 个已在线玩家的 Add Entity 各不相同 → N 次编码，
//      但拼进**一个** WriteBuffer 一次 send（N+1 次 send 而不是 2N 次）。
//  N=4 时实测 2N=8 个 Add Entity，编码次数 1+3 = 4（N-1 个已在线玩家）。
//
//  注意：Add Entity 本身不携带皮肤。皮肤来自 Player Info Update 的 ADD_PLAYER
//  属性列表（profile properties）；离线模式没有 textures 属性，客户端显示
//  **默认皮肤**——这是协议正确行为，不是 bug，也不是本层能补的（见交付说明）。
// ===========================================================================
inline constexpr std::int32_t kPlayEntityTypePlayer = 155;  // 774 ENTITY_TYPE id

// Add Entity 帧上限：entity_id 5B VarInt + UUID 16B + type 5B VarInt + 24B pos
// + 1B LpVec3 + 3B rot + 1B data + 帧头（最长 2B 长度 + 1B 包 ID）= 58B，取 64。
inline constexpr std::size_t kPlayAddEntityFrameMaxBytes = 64;

// Add Entity 的**预计算帧模板**：实体 id / UUID / 类型这些"进 PLAY 后不再变化"
// 的字段只编码一次，热路径只填充 pos/rot。bytes 内是完整帧的前缀
// （VarInt 帧长 + VarInt 包 ID + VarInt entity_id + UUID + VarInt entity_type）。
struct PlayAddEntityTemplate {
    std::uint8_t bytes[kPlayAddEntityFrameMaxBytes] = {};
    std::uint8_t header_size = 0;  // 前缀字节数（热路径 memcpy 长度）
    std::uint8_t frame_size = 0;   // 完整帧字节数（定长）
    bool valid = false;
};

// 初始化模板：entity_id 必须 > 0，uuid 非空，entity_type_id >= 0。
// 参数非法返回 false（模板保持 invalid，调用方不得发送——绝不发半包）。
bool play_add_entity_template_init(PlayAddEntityTemplate& tpl, std::int32_t entity_id,
                                   const std::uint8_t uuid[16],
                                   std::int32_t entity_type_id = kPlayEntityTypePlayer) noexcept;

// 热路径：把一帧 Add Entity 写入调用方缓冲（容量 >= kPlayAddEntityFrameMaxBytes），
// 返回写入字节数；模板无效/out 为空返回 0。**零分配、零 syscall**。
std::size_t write_play_add_entity(const PlayAddEntityTemplate& tpl, std::uint8_t* out,
                                  double x, double y, double z, float yaw,
                                  float pitch) noexcept;

// 便捷版本：追加一帧到 WriteBuffer（非热路径：进服/自测）。
void append_play_add_entity(WriteBuffer& out, const PlayAddEntityTemplate& tpl, double x,
                            double y, double z, float yaw, float pitch);

// Mth.packDegrees：网络协议的 i8 角度 = (int8)(byte)floor(deg * 256 / 360)。
std::int8_t play_pack_degrees(float degrees) noexcept;


// Player Info Update（0x44）用的最小玩家档案。
struct PlayPlayerInfo {
    std::uint8_t uuid[16] = {};
    std::string name;              // ≤16 字符（登录层已校验，这里再兜底截断）
    std::int32_t gamemode = 1;     // 0 survival / 1 creative / 2 adventure / 3 spectator
    std::int32_t latency_ms = 0;   // VarInt（>=0）
    bool listed = true;
};
// Player Info Update：动作位图 = ADD_PLAYER|UPDATE_GAME_MODE|UPDATE_LISTED|
// UPDATE_LATENCY（0x1D），一条目。用于"新玩家进服对其他玩家可见"。
void append_play_player_info_update(WriteBuffer& out, const PlayPlayerInfo& info);
// fix-recv-more（C10，判据 5）：**只改游戏模式**的 Player Info Update(0x44)。
// 动作位图 = 仅 UPDATE_GAME_MODE（bit2 = 0x04，PlayerInfoUpdatePacket.Action 的
// ordinal 2），一条目：UUID + VarInt(gamemode)。Paper 的
// ServerPlayer.setGameMode → ClientboundPlayerInfoUpdatePacket(EnumSet.of(
// UPDATE_GAME_MODE), this) 同一语义，广播给所有在线玩家（含自己）。
void append_play_player_info_game_mode(WriteBuffer& out, const std::uint8_t uuid[16],
                                       std::int32_t gamemode);
// Player Info Remove（0x43）：VarInt 个数(1) + UUID。用于离开时撤销列表项。
void append_play_player_info_remove(WriteBuffer& out, const std::uint8_t uuid[16]);

// 编码"全 air 区块"的 Chunk Data **payload**（不含包长/包 ID）。
// 与 chunk_packet.cpp 对"已装载但 24 段全 air"区块的编码结果逐字节一致。
// 返回 0 = 成功；-1 = out_len 为空；-3 = 缓冲不足（*out_len = 所需字节数）。
int mc_net_encode_empty_chunk_data(int cx, int cz, std::uint8_t* out, std::size_t cap,
                                   std::size_t* out_len);

// 追加一个 Chunk Data 完整帧：
//   store 中该区块已装载 → 编码**真实方块数据 + 真实逐区块光照**（*loaded=true）。
//     光照来源：优先 mc_light_load_region（26 段 sky+block 全有才算完整），
//     否则 mc_light_compute 用 store 真实方块重算；失败则发旧形态（sky 全 15 /
//     block 空），绝不伪造"全黑"。
//   未装载（或 store 为空）→ 全 air 区块（*loaded=false）。这是协议正确行为，
//   不是假数据：客户端需要"该坐标存在一个空区块"才会渲染周围地形。
// scratch 由调用方复用（会被 resize 到 kPlayChunkPayloadMaxBytes 一次）。
// 失败返回 false 并填 err（已装载区块的编码错误**不会**被静默降级成空区块）。
struct ChunkEncodeProfile {
    std::uint64_t load_ns = 0;
    std::uint64_t light_ns = 0;
    std::uint64_t payload_ns = 0;
    std::uint64_t computed = 0;
    std::uint64_t reused_light = 0;
};
bool append_play_chunk_data(WriteBuffer& out, mc_chunk_store* store, int cx, int cz,
                            std::vector<std::uint8_t>& scratch, bool* loaded,
                            std::string& err, ChunkEncodeProfile* timing = nullptr,
                            bool cache_light = true);

// Chunk Data 光照来源统计（进程级累计、线程安全；诊断/验收用，不参与协议）。
struct PlayChunkLightStats {
    std::uint64_t chunks_light_from_save = 0;    // 存档光照完整 -> 直接发送（真实存档光照）
    std::uint64_t chunks_light_computed = 0;     // 存档不完整/缺失 -> mc_light_compute 重算
    std::uint64_t chunks_light_absent = 0;       // 未装载区块 -> 旧形态（全 air + sky 全 15）
    std::uint64_t chunks_light_compute_failed = 0; // 读+算均失败 -> 旧形态（不伪造）
};
PlayChunkLightStats play_chunk_light_stats() noexcept;
// Low nibble is sky, high nibble is block light. A negative value means skip
// this spawn position. The host supplies a shared cold-build budget per tick.
int play_spawn_light_at(mc_chunk_store* store,int x,int y,int z,int& builds);

// ===========================================================================
//  N5：破块 / 放块 / 聊天（serverbound 交互 → store 写入 + clientbound 广播）
//
//  设计原则（与 N4 相同："不信任客户端"）：
//    · 线缆布局只负责解析；语义校验（已加载区块 / 交互距离 / 坐标域 / 消息长度与
//      UTF-8）全部在 play_validate_* 里，失败**只拒绝该包**（连接保留），
//      并把原因交给调用方写日志（不静默丢弃）。
//    · store 写入统一走 play_store_write_block()：内部串行化（进程内互斥），用
//      A-7 静默写原语 mc_store_apply_silent 直写权威段（写段 + 刷新该段指针槽，
//      docs/contracts/store-view-v2.md §7），随后**仅当 mc_bridge_current() 非空**
//      时由网络层亲自推一条 EV_BLOCK2（打包公式与 store.cpp 的 commit 逐字段一致）。
//      这样 Java 侧（Bootstrap.drainEvents）仍会派发 Bukkit BlockBreakEvent，插件
//      取消时由既有 A-7 路径回滚前值；同时**桥销毁后自动停止推事件**，绝不触碰
//      宿主 main.cpp "先 destroy 桥、后 hold 服务网络" 留下的悬垂 store->bridge。
//      为什么不走 mc_store_set+commit：commit 无条件经 store->bridge 推事件，在
//      上述 hold 窗口会写已释放内存（写域外的 main.cpp 顺序，见交付记录"遗留"）。
//    · 客户端可见性：Block Update(0x08) 广播给所有在线玩家（含操作者；vanilla 亦
//      含操作者）；额外向操作者回 Block Changed Ack(0x04)，位置预测不会卡住。
// ===========================================================================

// 交互距离（格）：与 vanilla 1.21.11 对齐（Paper 反汇编 ServerGamePacketListenerImpl
// → ServerPlayer.isWithinBlockInteractionRange(BlockPos, buffer=1.0) →
//   AABB(blockPos).distanceToSqr(eyePosition) < (blockInteractionRange + 1.0)^2）
//   · 距离是「眼睛位置 → 方块 AABB 最近点」的欧氏距离（**不是**到方块中心）；
//   · Attributes.BLOCK_INTERACTION_RANGE 默认 4.5（Attributes.<clinit> ldc2_w 4.5d）；
//   · 服务端 buffer = 1.0 ⇒ 判定上限 5.5（严格小于；等于 5.5 即拒绝）。
inline constexpr double kPlayBlockInteractionRange = 4.5;
inline constexpr double kPlayBlockInteractionBuffer = 1.0;
inline constexpr double kPlayBlockInteractionMax =
    kPlayBlockInteractionRange + kPlayBlockInteractionBuffer;
// 聊天/命令字符串上限（字符数；与 774 readUtf(256) 一致）。
inline constexpr std::size_t kPlayMaxChatLength = 256;
// 聊天消息允许的最大 UTF-8 字节数（256 字符最多 4 字节/字符 + 余量，但 774 的
// readUtf(256) 对字节为 256*3 上限；这里按 768 字节执行，与 vanilla 一致）。
inline constexpr std::size_t kPlayMaxChatBytes = 768;

// 一条 Serverbound Player Action（0x28）解析结果。
struct PlayPlayerAction {
    std::int32_t action = 0;      // PlayPlayerActionType 的 ordinal
    std::int32_t x = 0;           // BlockPos（packed i64 解出）
    std::int32_t y = 0;
    std::int32_t z = 0;
    std::int32_t direction = 0;   // Direction.get3DDataValue()：0..5
    std::int32_t sequence = 0;    // 客户端预测序号（回 Block Changed Ack 用）
};
// 解析 0x28。**只在结构非法（截断/多余字节/方向越界）或 action 越界（合法域 0..7）
// 时返回 false**；语义（START/ABORT/STOP/STAB/丢弃…）由调用方决定。
bool parse_play_player_action(const PacketView& packet, PlayPlayerAction& out,
                              std::string& why);

// 一条 Serverbound Use Entity（0x19）解析结果（真实客户端"交互/攻击实体"）。
// 774 线缆（ServerboundInteractPacket.STREAM_CODEC）：
//   VarInt target + VarInt mouse(0=INTERACT 1=ATTACK 2=INTERACT_AT)
//   + [mouse==2 时 3×f32 命中点] + [mouse==0/2 时 VarInt hand] + bool sneaking
// 本运行时只对 mouse=1（attack）产生 EntityDamageEvent（见 acceptor 的
// handle_play_use_entity）；右键操作保留主手或副手，由主线程核验动物和食物。
struct PlayUseEntity {
    std::int32_t hand = -1; // 0 main, 1 offhand, -1 attack
    std::int32_t target = 0;    // 目标网络实体 id
    std::int32_t mouse = 0;     // 0=INTERACT / 1=ATTACK / 2=INTERACT_AT
    bool sneaking = false;      // 客户端本次操作时的潜行状态（末端 bool）
};
bool parse_play_use_entity(const PacketView& packet, PlayUseEntity& out, std::string& why);

// 一条 Serverbound Player Input（0x2A）解析结果：单字节位图（0x01 forward … 0x40 sprint）。
// 775/774 实测 ServerboundPlayerInputPacket：唯一字段 inputs = bitflags u8。
struct PlayPlayerInput {
    std::uint8_t flags = 0;
    bool shift() const noexcept { return (flags & 0x20U) != 0U; }  // bit5 = sneak
};
bool parse_play_player_input(const PacketView& packet, PlayPlayerInput& out,
                             std::string& why);

// 一条 Serverbound Use Item On（0x3F）解析结果（字段顺序见文件头实测）。
struct PlayUseItemOn {
    std::int32_t hand = 0;        // InteractionHand：0=MAIN_HAND / 1=OFF_HAND
    std::int32_t x = 0;           // 命中方块（BlockHitResult.blockPos）
    std::int32_t y = 0;
    std::int32_t z = 0;
    std::int32_t face = 0;        // Direction.get3DDataValue()：0..5
    float cursor_x = 0.0F;        // 命中点相对方块原点的偏移（vanilla 用来算放置面）
    float cursor_y = 0.0F;
    float cursor_z = 0.0F;
    bool inside_block = false;
    bool world_border_hit = false;
    std::int32_t sequence = 0;
};
bool parse_play_use_item_on(const PacketView& packet, PlayUseItemOn& out, std::string& why);

// ---------------------------------------------------------------------------
//  fix-ignored-recv：5 个 serverbound 包解析结果（线缆全部来自 protocol.json
//  play.toServer.types + Paper 反编译类，字段顺序见各结构注释）。
// ---------------------------------------------------------------------------

// Serverbound Client Command（0x0B）：VarInt action（0=perform_respawn / 1=request_stats）。
struct PlayClientCommand {
    std::int32_t action = 0;   // 0 = PERFORM_RESPAWN；1 = REQUEST_STATS
};
bool parse_play_client_command(const PacketView& packet, PlayClientCommand& out,
                               std::string& why);

// Serverbound Use Item（0x40）：VarInt(hand) + VarInt(sequence) + f32(yRot) + f32(xRot)。
// 与 0x3F use_item_on 的分工：右键**空气/直接使用**走本包（吃/投掷/桶/弓/珍珠），
// 命中方块走 0x3F。rotation 是客户端本次使用的朝向（Paper 用它做射线吸附）。
struct PlayUseItem {
    std::int32_t hand = 0;      // 0 = MAIN_HAND / 1 = OFF_HAND
    std::int32_t sequence = 0;  // 客户端预测序号（回 Block Changed Ack(0x04)）
    float yaw = 0.0F;
    float pitch = 0.0F;
};
bool parse_play_use_item(const PacketView& packet, PlayUseItem& out, std::string& why);

// Serverbound Container Click（0x11）：
//   VarInt(windowId) + VarInt(stateId) + i16(slot) + i8(button) + VarInt(mode)
//   + changedSlots（VarInt count + count×(i16 slot + HashedStack)）
//   + cursorItem（HashedStack = bool + [VarInt itemId + VarInt count + HashedPatchMap]）
// HashedPatchMap = VarInt added + added×(VarInt compType + i32 hash)
//                + VarInt removed + removed×(VarInt compType)
// 本实现只解析"足够判断窗口/槽位"的头部 + 严格**跳过**哈希段（服务端不做
// 客户端预测校验，直接回容器权威内容让客户端回滚）。
struct PlayWindowClick {
    std::int32_t window_id = 0;
    std::int32_t state_id = 0;
    std::int32_t slot = 0;         // i16（可为 -999 = 点击外部丢弃）
    std::int32_t button = 0;       // i8：0=左键 / 1=右键
    std::int32_t mode = 0;         // ClickType ordinal（0=PICKUP 1=QUICK_MOVE 2=SWAP ...）
    std::int32_t changed_slots = 0;
    // fix-ui-packets：客户端预测改动的**槽号**（vanilla changedSlots 的 i16 列表）。
    // 服务端拒绝槽位移动后，逐槽回 0x14 set_slot（= Paper Synchronizer#sendSlotChange
    // 的拒绝回滚语义），不再整窗 0x12 重发。解析时按 changed_slots 截断，最多 128。
    std::int32_t changed_slot_indices[128] = {};
    bool cursor_empty = true;
    // Internal only. Never taken from the wire. A plugin observing a click on
    // the tick thread must not authorize moving a subsequently replaced item.
    std::int64_t expected_inventory_revision = 0;
    bool creative = false;
    std::span<const std::int32_t> drag_slots{};
    std::span<const std::uint8_t> drag_cursor{};
};
bool parse_play_window_click(const PacketView& packet, PlayWindowClick& out,
                             std::string& why);

// Serverbound Swing / arm_animation（0x3C）：VarInt(hand)。
struct PlayArmAnimation {
    std::int32_t hand = 0;   // 0 = MAIN_HAND → clientbound animation 0；1 → 3
};
bool parse_play_arm_animation(const PacketView& packet, PlayArmAnimation& out,
                              std::string& why);

// Serverbound Player Abilities（0x27）：i8 flags（Abilities 位图：bit1 = flying）。
struct PlayAbilities {
    std::uint8_t flags = 0;
    bool flying() const noexcept { return (flags & kPlayAbilitiesFlying) != 0U; }
    bool mayfly() const noexcept { return (flags & kPlayAbilitiesCanFly) != 0U; }
};
bool parse_play_abilities(const PacketView& packet, PlayAbilities& out, std::string& why);

// Serverbound Client Command / Respawn 响应（clientbound 编码）。
// Clientbound Animation(0x02)：VarInt(entityId) + u8(action=0/3)。
void append_play_animation(WriteBuffer& out, std::int32_t entity_id,
                           std::uint8_t animation);
// 一条 Clientbound Respawn(0x50) 的 CommonPlayerSpawnInfo 参数。
//   Dimension Type registry id 固定 0 = minecraft:overworld（与 Join Game 同一值）；
//   dimension = minecraft:overworld；is_flat/hashed_seed/gamemode 来自真实会话；
//   lastDeathLocation 可选，使用原死亡维度和 BlockPos；
//   dataToKeep = 3（KEEP_ALL_DATA：保留属性/实体数据，客户端不重置本地玩家）。
struct PlayRespawnInfo {
    std::int32_t gamemode = 1;                        // 0..3（u8）
    std::int64_t hashed_seed = 0;                     // i64（Join Game 同一 hashedSeed）
    std::int8_t is_flat = 1;                          // bool（fixture 超平坦=true）
    std::int32_t sea_level = kPlayFlatSeaLevel;       // VarInt（超平坦 -63）
    // B2：重生/跨维度后的当前维度（Dimension Type + Dimension Name）与传送门冷却。
    std::int32_t dimension = 0;                       // 0=overworld 1=the_nether 2=the_end
    std::int32_t portal_cooldown = 0;                 // VarInt（0 = 无冷却）
    // Paper PlayerList#respawn 逐字：(byte)(keepInventory ? 1 : 0)。服务端默认
    // keepInventory=false → 发 0（客户端重建本地玩家状态，随后由 0x46/0x66/0x65
    // 下发权威位置/血量/经验）。不要发 3（KEEP_ALL_DATA），否则与原版不同。
    std::uint8_t data_to_keep = 0;
    PlayDeathLocation last_death{};
};
bool append_play_respawn(WriteBuffer& out, const PlayRespawnInfo& info, std::string& err);

// 一条 Serverbound Update Sign（0x3B）解析结果。
// 文本是**普通字符串**（1.21.11 线缆就是 4 个 String，不是 Component NBT）；
// 服务端把其写进告示牌方块实体的 front_text/back_text.messages。
struct PlaySignUpdate {
    std::int32_t x = 0;
    std::int32_t y = 0;
    std::int32_t z = 0;
    bool front_text = true;      // isFrontText：true=正面 / false=背面
    std::string texts[4];        // text1..text4（可为空串，最多 4 行）
};
bool parse_play_update_sign(const PacketView& packet, PlaySignUpdate& out,
                            std::string& why);

// 一条 Serverbound Chat Message（0x08）解析结果（签名不校验：离线模式不验签，
// 但**必须**正确消费线缆上的签名字段/LastSeenMessages，否则后续字节全错）。
struct PlayChatMessage {
    std::string message;
    std::int64_t timestamp_ms = 0;
    std::int64_t salt = 0;
    bool has_signature = false;
    std::int32_t last_seen_offset = 0;
};
bool parse_play_chat_message(const PacketView& packet, PlayChatMessage& out,
                             std::string& why);

// 一条 Serverbound Chat Command（0x06）：payload 就是 String(256)（不带 '/'）。
bool parse_play_chat_command(const PacketView& packet, std::string& out_command,
                             std::string& why);

// fix-recv-more（C9，判据 2）：Serverbound Chat Command Signed（0x07）。
// 客户端 Brigadier 解析异常（/tp 缺参等）时发（离线也发，签名可为空）。
// 线缆见 play_state.cpp 实现注释；离线不验签，只消费签名字节保证字段对齐。
// 返回 command（**可能带前导 '/'**，与客户端实际键入一致；调用方剥离）。
bool parse_play_chat_command_signed(const PacketView& packet, std::string& out_command,
                                    std::string& why);

// 一条 Serverbound Command Suggestion（0x0E，客户端按 Tab）：
// payload = VarInt(id) + String(2048)（严格 UTF-8；空串合法 —— 空输入框按 Tab）。
// 结构非法（截断 / 超长 / 非法 UTF-8 / 控制字符 / 多余字节）→ false（调用方按
// 协议错误断开）。文本只作为补全前缀查表、不回显原文；控制字符拒绝与 0x06
// chat_command 同策略（正常客户端不发送，拒绝可杜绝日志注入）。
bool parse_play_command_suggestion(const PacketView& packet, std::int32_t& out_id,
                                   std::string& out_text, std::string& why);

// 聊天/命令文本校验：严格 UTF-8、无控制字符（0x00-0x1F / 0x7F）、非空、
// 字符数 <= kPlayMaxChatLength、字节数 <= kPlayMaxChatBytes。失败填 why。
bool play_validate_chat_text(const std::string& text, std::string& why);

// 交互目标校验（不信任客户端）：
//   · y ∈ [-64,319]（世界高度域）；
//   · 目标区块已装载（mc_store_has_chunk）且在**该客户端已发送的区块集合**内；
//   · 与 vanilla 一致的交互距离：眼睛位置 → 方块 AABB 最近点距离 <
//     (kPlayBlockInteractionRange + kPlayBlockInteractionBuffer) = 5.5（严格小于）。
//     （ServerPlayer.isWithinBlockInteractionRange(pos, 1.0)；不是脚→方块中心 6.0。）
// store 为空（未挂载）→ 拒绝并说明"store 未挂载"（不伪造写入）。
enum class PlayBlockTargetStatus : std::uint8_t { ok = 0, rejected };
struct PlayBlockTargetResult {
    PlayBlockTargetStatus status = PlayBlockTargetStatus::rejected;
    std::string reason;
    int chunk_x = 0;
    int chunk_z = 0;
    double distance = 0.0;
};
PlayBlockTargetResult play_validate_block_target(const PlayPosition& position,
                                                 const PlayChunkView& view,
                                                 mc_chunk_store* store, int x, int y,
                                                 int z);

// 一次 store 写入的结果（由 play_store_write_block 返回）。
struct PlayStoreWriteResult {
    bool ok = false;             // true = 已实际写入
    bool changed = false;        // false = 新旧 state 相同（无实际变化，未写入）
    bool event_queued = false;   // true = 已向在线 bridge 推事件（插件会收到）
    std::uint32_t old_state = 0; // 写入前 state（事件 prevState 语义）
    std::string reason;          // ok==false 时的原因
    std::uint64_t event_sequence = 0; // immutable 1-based ring position, never a wall-clock guess
};

// ---------------------------------------------------------------------------
//  P1-14：网络放块的 Bukkit BlockPlaceEvent 上下文（EV_BLOCK_PLACE，type=4）
//
//  为什么不能复用 EV_BLOCK2：EV_BLOCK2 只有「坐标 + 新/旧 state」，Java 侧无法知道
//  「谁放的（entity_id）」「用什么放的（item registry id）」「放在哪个面（BlockFace）」，
//  因此网络放块只能被派发成无主体的 BlockBreakEvent（插件拦不住）。
//
//  记录布局（**append-only 新事件类型**：记录仍 32 B，EV_BLOCK2/ABI v1 逐字节不变；
//  低 16 位字段与 EV_BLOCK2 完全同义，新消费者只读高位追加字段）：
//    a        : x | (z<<6) | ((y+64)<<12)                —— 与 EV_BLOCK2 逐位相同
//    b        : 新 state（0..15）
//               | item_id（16..31；主手物品网络 registry id，0xFFFF=未知）
//               | face（32..34；Direction.get3DDataValue() 0..5）
//               | item_remaining（35..46；扣 1 后剩余数量，0..4095；入包前数量 = +1）
//    reserved : 旧 state（0..15）
//               | entity_id（16..47；玩家网络实体 id i32，0xFFFFFFFF=未知）
//
//  只由连接线程在**放块成功后**填写；破块/Java 直写仍走 EV_BLOCK2（type=3）。
// ---------------------------------------------------------------------------
struct PlayPlaceEventContext {
    std::int32_t entity_id = -1;      // 玩家实体 id（-1 = 未知，诚实标记）
    std::int32_t item_id = -1;        // 主手物品 registry id（-1 = 无 item 形态/未知）
    std::int32_t face = -1;           // Direction.get3DDataValue() 0..5（-1 = 未知）
    std::int32_t item_remaining = 0;  // 扣 1 后主手剩余数量（事件 ItemStack 数量 = +1）
};

// 写一个方块：mc_store_get 读旧值 → mc_store_apply_silent 直写权威段 →
// （桥在线时）推事件。进程内互斥串行化（多个连接线程同时写不互踩）。
// 失败（store 为空 / 未装载区块 / 段分配失败 / state 越界）返回 ok=false 且
// **不改动** store。changed=false 表示新旧 state 相同（未写、未发事件）。
//
// @param place 非空 = 这次写入是**网络放块**：推 EV_BLOCK_PLACE(type=4) 并携带
//              entity/item/face/remaining；nullptr = 既有语义（推 EV_BLOCK2，破块/
//              Java 直写/覆盖层 commit 共用）。两条路径的 store 写入完全相同。
// @param actor_entity_id 事件生产者修复（append-only）：**网络破块**的玩家网络实体 id
//              （i32；-1/0 = 未知）。写入成功时被追加进 type 3/5 的 reserved 高
//              16..47 位（低 16 位仍是应用前旧 state，逐位不变），Java 侧据此构造真实
//              `BlockBreakEvent.getPlayer()`。无连接上下文的写入（Java 直写/覆盖层
//              commit）保持 -1 → 事件里 0 = 未知（Java 回退"唯一在线玩家"启发式）。
PlayStoreWriteResult play_store_write_block(mc_chunk_store* store, int x, int y, int z,
                                            std::uint32_t expected_state, std::uint32_t state,
                                            const PlayPlaceEventContext* place = nullptr,
                                            std::int32_t actor_entity_id = -1);
// 第 49 轮（B3-3）：静默形状更新写（门另一半 / 邻接栅栏连接 / 楼梯-门伴随块）：
// 只做 store CAS + 脏标记，不派发 EV_BLOCK2/EV_BLOCK_PLACE（形状变化不是破块/放块，
// 不能让插件误收 BlockBreakEvent/BlockPlaceEvent），也不碰托管容器。调用方负责
// broadcast_play_block_update。返回 true = 已写入（或已是目标态）。
bool play_store_write_state_silent(mc_chunk_store* store, int x, int y, int z,
                                   std::uint32_t expected_state, std::uint32_t state,
                                   bool require_change = false);
// 网络层唯一的 store 写锁（放块/破块/红石交互/回滚共用；store 的段指针缓存与
// find_chunk 缓存不是多生产者安全的，两个写者并发会破坏它们）。暴露给 host 侧
// 的 Java World.save() 落盘路径：写盘期间持同一把锁，避免与连接线程写者并发读写
// store 段（save 在 tick 线程调用时，tick 线程自身的写者天然不与它并发）。
std::mutex& play_store_write_mutex();
// Exact one-step charge/depletion. A stale expected state can never succeed,
// even if a second player has already transitioned it to the desired state.
int play_adjust_respawn_anchor(mc_chunk_store* store, int dim, int x, int y, int z,
                               std::uint32_t expected, int delta);
// Exact expected head and foot. Return resulting state ids, or zero if stale.
std::int64_t play_set_bed_occupied(mc_chunk_store* store, int x, int y, int z,
                                   std::uint32_t head, std::uint32_t foot, bool occupied);
// 当前 store 里方块 state；store 为空返回 0（air）。
std::uint32_t play_store_read_block(mc_chunk_store* store, int x, int y, int z);

// ---------------------------------------------------------------------------
//  N5：放置目标「可替换」校验（vanilla BlockPlaceContext.canPlace() 的权威子集）
//
//  权威语义（Paper 反汇编 + NMS 探针实测；数据见 reference/mcdata/block_replaceable.json
//  与 native/gen/block_replaceable.gen.cpp）：
//    目标 state 必须 `canBeReplaced(context)`（上下文 = 点击面 + 主手物品）。
//  本运行时的放置流水线**没有实现「同类方块合并」的 state 计算**（double slab /
//  candle count / snow layers 的合并结果），因此判定规则按「绝不写坏已有方块」保守化：
//    1) 无参 canBeReplaced() 为真（空气/草/水/火焰/雪层/藤蔓…）→ 允许；
//    2) 该 state 在「外来方块」上下文下为真（sculk_vein/glow_lichen 可被任意方块替换）→ 允许；
//    3) 仅当主手物品的方块与目标方块是**同一方块**，且该 state 在「本方物品」上下文下
//       该点击面为真（slab/snow/candle/… 的同类合并面）→ 允许。
//  其余一律拒绝 —— 尤其是石头/泥土/木板等固体方块（base=false 且无上下文），
//  这是审计实测「能覆盖固体方块」bug 的修复点：调用方必须在**扣物品/写 store 之前**
//  调用；拒绝时不写 store、不扣物品。
//
//  @param target_state     store 里的目标 state（0 = air）
//  @param held_block_state 主手物品的方块 default state；0 = 主手不是方块/背包未登记
//  @param face            Direction.get3DDataValue() 0..5（越界 → 拒绝）
//  @param why             拒绝原因（日志用；允许时清空）
//  @return true = 可写；false = 必须拒绝
// ---------------------------------------------------------------------------
bool play_place_target_replaceable(std::uint32_t target_state,
                                   std::uint32_t held_block_state,
                                   std::uint32_t face, std::string& why);

// Resolve a foreign block at the clicked cell using BlockPlaceContext. Air
// hits retain their neighboring-cell fallback, and same-type merges use their
// more specific face, cursor and secondary-use rules from placement profiles.
bool play_place_replaces_hit(std::uint32_t hit_state, std::uint32_t held_state, std::uint32_t face) noexcept;

// ---------------------------------------------------------------------------
//  P0：BlockBreakEvent#setDropItems(false) 下行抑制（Java tick 线程 -> C++）
//
//  权威语义（Paper ServerPlayerGameMode.handleBlockBreakAction）：插件把 dropItems
//  置 false 时方块照破坏、但**不产生任何掉落物**。网络层掉落确认在连接线程的
//  sweep（acceptor.cpp）里做，Java 侧派发点在 tick 线程 —— 两者之间没有同步调用，
//  因此 Java 在 ding 到 dropItems=false 后用 0-JNI 的"store 直写通知环"发一条
//  flags=DropGuard 通知记录（NativeBridge.cmdRingPublishDropGuard），由 store.cpp 的
//  cmd_ring_drain 识别并调用本组函数登记；sweep 在"确认掉落"前查询并消费登记项。
//  未登记 = 允许掉落（默认 true）；登记键为精确方块坐标，消费即失效，
//  过期（5 s）/上限（128 条）自动清理（绝不无限增长，也绝不误伤别的坐标）。
//  @return true = 该坐标的掉落已被插件抑制（本次调用消费登记项）；false = 未抑制。
// ---------------------------------------------------------------------------
inline constexpr std::uint32_t kCmdRingFlagKindMask = 0xFFFFFF00U;
inline constexpr std::uint32_t kCmdRingFlagDropGuard = 0x44524700U;  // "DRG\0"
void play_note_block_break_drop_suppressed(int x, int y, int z, int dimension = 0);
bool play_break_drop_suppressed(int x, int y, int z, int dimension = 0);

// ---------------------------------------------------------------------------
//  G2：右键交互（拉杆 / 按钮）—— Interact Block 语义（连接线程）
//
//  与"放块"的先后关系（vanilla UseItemOn）：先方块交互，交互消费了就不再走
//  物品使用/放块。acceptor 的 0x3F 处理器在放置校验之后、扣物品之前调用本函数。
//
//  行为（权威出处 paper-1.21.11.jar 反汇编）：
//    · 拉杆：powered 取反（LeverBlock.pull）；
//    · 按钮：未按下 -> powered=true 并登记"20 tick 后复位"（ButtonBlock.press +
//      Blocks 里 stone_button 的 ticksToStayPressed=20）；已按下 -> 消费但不动作。
//  写回走 play_store_apply_silent 同款原语（不派发 EV_BLOCK2/EV_BLOCK_PLACE，
//  因为不是破块/放块），随后 play_broadcast_block_update(0x08) + 光照 dirty
//  （tick 线程 play_light_flush 会把变更 notify 给方块刻引擎，下一 tick 结算
//  红石线/灯）。
//
//  @return true = 命中拉杆/按钮且本次右键已消费；*out_old/*out_new 为切换前后
//          state（无实际变化时两者相等）。false = 不是可交互红石元件。
// ---------------------------------------------------------------------------
bool play_redstone_toggle_block(mc_chunk_store* store, int x, int y, int z,
                                std::uint32_t* out_old, std::uint32_t* out_new);

// ---------------------------------------------------------------------------
//  A3（R4 真 bug 修复）：右键方块交互分类 —— 容器 / 门类 / 其它
//
//  vanilla `UseItemOn`：**先 `useInteractedBlock()`**；方块交互返回 SUCCESS 时
//  **不再放置物品**、也不扣物品。旧实现只接拉杆/按钮，其余方块（尤其箱子）一律
//  走"放块"路径 → 右键箱子在箱顶又放一个箱子，GUI 永远打不开。
//
//  分类来源（非猜测）：
//    · 容器名表 = reference/mcdata-remote/1.21.11/blocks.json 的真实方块名；
//    · 箱子 GUI 线缆 = protocol.json 0x39 packet_open_window / 0x12 / 0x07
//      + Paper 1.21.11 实测抓包（round_creative/paper/capture/conn01/capture.jsonl）。
//
//  kind 语义（只影响"是否消费本次右键、是否放块"，与扣物品无关）：
//    none            = 非交互方块 → 调用方继续原放块路径；
//    chest           = 箱子类（27 槽容器，open_window + window_items）；
//    container_other = 其它容器/GUI 未实现的方块（交互消费，不假装打开窗口）；
//    openable        = 木门/活板门/栅栏门（交互消费 + open 属性切换）；
//    crafting_table  = 工作台（P1 5.5：open_window(crafting) + window_items 46 槽）；
//    furnace         = 熔炉族 furnace/blast_furnace/smoker（P1 5.4：
//                      open_window(14/10/22) + window_items 39 槽；
//                      熔炉刻未实现 → 见 acceptor 明确 UOE）。
//  既有取值 0..3 保持不变（日志/门禁按 kind=%d 记录）。
// ---------------------------------------------------------------------------
enum class PlayBlockInteractionKind : std::int32_t {
    none = 0,
    chest = 1,
    container_other = 2,
    openable = 3,
    crafting_table = 4,
    furnace = 5,
};

PlayBlockInteractionKind play_classify_block_interaction(std::uint32_t state);

// P1（5.4）：熔炉族方块的 GUI 参数（只对 furnace/blast_furnace/smoker 返回 true）。
// 输出：MenuType 网络注册 id（14/10/22）、客户端标题语言键、标准烧炼时长（200/100）。
// 数据源见本头文件 kPlayMenuType* / kPlayFurnaceCookTicks* 常量的注释（反编译 jar）。
bool play_furnace_menu_info(std::uint32_t state, std::int32_t* out_menu_type,
                            const char** out_title_key, std::int32_t* out_cook_ticks);

// 玩家右键可开合方块（木门上下两半 / 活板门 / 栅栏门）：把 `open` 属性取反并
// 写回 store、广播 Block Update(0x08)、登记光照 dirty。不是破块/放块，不派发
// EV_BLOCK2/EV_BLOCK_PLACE（与 play_redstone_toggle_block 同一语义边界）。
//
// @return true = 命中且已消费本次右键（*out_old/*out_new = 点击位置切换前后 state）。
bool play_toggle_open_block(mc_chunk_store* store, int x, int y, int z,
                            std::uint32_t* out_old, std::uint32_t* out_new);
// The event may have edited either cell. Never toggle the replacement or overwrite its other half.
bool play_toggle_open_block_if(mc_chunk_store* store, int x, int y, int z,
                               std::uint32_t expected, std::uint32_t expected_neighbor,
                               std::uint32_t* out_old, std::uint32_t* out_new);

// 【遗留 / 仅供诊断】放块默认方块：返回 registry 里 stone 的 defaultState（id=1）。
//
// **放块路径已不再调用本函数**（历史版本在 held item 未实现时用它把一切放置都
// 写成 stone，属于伪造主手物品）。现在 acceptor 从 Java 真实背包读取主手物品，
// 空手/非方块时**明确拒绝**放置；本函数仅保留给自检/诊断脚本使用。
// 若 registry 不可用返回 0（air）——绝不凭空编造 state id。
//
// L-P3-04：产品构建**不编译/不链接**该符号，避免被误用；自检构建用
// `-DMCCHAJIAN_SELFTEST=ON`（CMake 选项，仅自检配置开）才编译。
#if defined(MCCHAJIAN_SELFTEST)
std::uint32_t play_default_place_state(std::string* name_out);
#endif

// ---- clientbound 编码 ----
// Block Update(0x08)：i64 packed BlockPos + VarInt(stateId)。
void append_play_block_update(WriteBuffer& out, int x, int y, int z,
                              std::uint32_t state_id);

// Ordinary signs. Encode only validated player text and a sanitised view
// constructed from the authoritative snapshot. Never send the disk row.
std::string play_sign_line_nbt(const std::string& text);
void append_play_sign_data(WriteBuffer& out, int x, int y, int z, const std::vector<std::uint8_t>& view);
void append_play_open_sign_editor(WriteBuffer& out, int x, int y, int z, bool front);
// Block Changed Ack(0x04)：VarInt(sequence)（回给操作者，防预测卡住）。
void append_play_block_changed_ack(WriteBuffer& out, std::int32_t sequence);
// Block Destruction(0x05)：VarInt(entity_id) + i64(packed BlockPos) + i8(destroyStage)。
// stage = 0..9 显示破坏进度；stage = -1 清除（客户端移除该方块的裂纹动画）。
// entity_id 是**破坏者**（客户端用它区分"谁在破坏"，服务端广播时按它排除破坏者本人）。
void append_play_block_destruction(WriteBuffer& out, std::int32_t entity_id, int x, int y,
                                   int z, std::int32_t stage);

// ---------------------------------------------------------------------------
//  实体战斗反馈（0x19 damage_event / 0x29 hurt_animation / 0x42 death_combat_event）
//
//  权威来源（Paper 1.21.11 反编译，逐字段核对 write()/STREAM_CODEC）：
//   · ServerLevel#broadcastDamageEvent → ClientboundDamageEventPacket(entity, source)
//     write: VarInt(entityId) + VarInt(DamageType 注册 id)
//            + VarInt(sourceCauseId+1) + VarInt(sourceDirectId+1)
//            + option<Vec3>(sourcePosition)（bool + 3×f64；实体源无源位置 = 0x00）
//   · ServerPlayer#indicateDamage → ClientboundHurtAnimationPacket(this)
//     write: VarInt(entityId) + f32(yaw)（yaw = getHurtDir()，客户端受伤倾斜角）
//   · ServerPlayer#sendClientboundPlayerCombatKillPacket → ClientboundPlayerCombatKillPacket
//     write: VarInt(playerId) + 匿名 NBT(Component)（死亡界面消息，含击杀者信息）
//
//  **发送范围与 Paper 一致**：
//   · 0x19 走 broadcastDamageEvent = sendToTrackingPlayersAndSelf → 本运行时无逐实体
//     追踪 = 全部在线 PLAY 连接（**含受害者自己**）；
//   · 0x29 / 0x42 在 Paper 里都是 `this.connection.send(...)`（**只发给受害者本人**，
//     不是广播）—— 本实现同样只写受击者/死亡者的槽，绝不群发。
// ---------------------------------------------------------------------------
inline constexpr std::int32_t kPlayClientboundDamageEvent = 0x19;
inline constexpr std::int32_t kPlayClientboundHurtAnimation = 0x29;
inline constexpr std::int32_t kPlayClientboundDeathCombatEvent = 0x42;

// DamageType 注册 id：minecraft:player_attack。
// 数据源 = reference/mcdata/damage_types.json（由 paper-1.21.11.jar 的 DamageTypes
// 注册顺序导出；文件里 `id` 即注册 id，player_attack id=34）。
// 本运行时只有"玩家 Use Entity ATTACK"这一条**真实**伤害结算路径 → 只用得到该 id；
// 摔落/岩浆/溺水等没有结算来源，绝不硬编码冒充。
inline constexpr std::int32_t kPlayDamageTypePlayerAttack = 34;
// DamageType 注册 id：minecraft:mob_attack（reference/mcdata/damage_types.json id=28）。
// 用于 mob 近战命中玩家时的 Damage Event(0x19) 来源。
inline constexpr std::int32_t kPlayDamageTypeMobAttack = 28;

// Damage Event(0x19)：entity_id = 受击实体；source_type_id = DamageType 注册 id；
// source_cause_id / source_direct_id = 攻击实体 id（-1 = 无；编码时 +1）。
// 本运行时玩家近战 DamageSource 是实体源（无 sourcePosition）→ option 恒为空。
void append_play_damage_event(WriteBuffer& out, std::int32_t entity_id,
                              std::int32_t source_type_id, std::int32_t source_cause_id,
                              std::int32_t source_direct_id);

// Hurt Animation(0x29)：entity_id = 受击实体；yaw = 受伤倾斜方向角（度）。
// Paper 语义：ServerPlayer#indicateDamage(xDistance, zDistance) 里
//   hurtDir = atan2(zDistance, xDistance)*180/π - yRot
// 玩家近战（player_attack）的 DamageSource 没有 sourcePosition → LivingEntity#hurtServer
// 里 d=d1=0（只有弹射物/explicit 源位置才非 0）→ yaw = 0 - 受击者 yRot。
// 调用方传受击者最近一次已知 yRot（PlaySlot 位置），与 Paper 逐值同式。
void append_play_hurt_animation(WriteBuffer& out, std::int32_t entity_id, float yaw);

// Death Combat Event(0x42)：player_id = 死亡玩家；message = 死亡界面消息。
// 组件编码 = 匿名 NBT 根 TAG_String（0x08 + u16 长度 + Java modified UTF-8），
// 与 0x54 Server Data 的 MOTD 组件同一份编码器（不是第二份 NBT 实现）。
// 消息文本由调用方用**真实**名字拼出来（含击杀者名）；纯文本是唯一不会伪造
// translatable 翻译键的合法组件形态。
void append_play_death_combat_event(WriteBuffer& out, std::int32_t player_id,
                                    const std::string& message);

// ---------------------------------------------------------------------------
//  fix-potion-equip：状态效果 / 装备 / 乘客线缆（0x82 / 0x4C / 0x64 / 0x69）
//
//  数据源（铁律第四条：逐字段来自反编译 write()/STREAM_CODEC，不猜）：
//   · 0x82 ClientboundUpdateMobEffectPacket.java write()：
//       VarInt(entityId) + MobEffect.STREAM_CODEC + VarInt(amplifier)
//       + VarInt(durationTicks) + byte(flags)
//     MobEffect.STREAM_CODEC = ByteBufCodecs.holderRegistry(MOB_EFFECT)：
//       VarInt 写的是**注册表 id 本身**（不是 +1；holder(id+1) 是另一套 codec）。
//     effect 注册表 id 顺序 == MobEffects.java 静态注册顺序 == 40 项
//     reference/mcdata/mob_effects.json 的数组顺序（Java 侧 PotionEffectType VALUES[]
//     同序，ordinal 即网络 id；见 McPlayer#networkEffectId）。
//     flags（packet 常量 FLAG_*）：1=ambient 2=visible 4=showIcon 8=blend。
//     Paper 发送语义：onEffectAdded → blend=true；onEffectUpdated → blend=false。
//   · 0x4C ClientboundRemoveMobEffectPacket（record composite）：
//       VarInt(entityId) + MobEffect.STREAM_CODEC（同样=注册表 id）。
//   · 0x64 ClientboundSetEquipmentPacket.java write()：
//       VarInt(entity) + 逐槽 { byte(ordinal | 0x80 if 非最后一项)
//                              + ItemStack.OPTIONAL_STREAM_CODEC }。
//     EquipmentSlot ordinal（EquipmentSlot.java enum 声明顺序；客户端 reader 用
//     VALUES.get(byte & 127)）：MAINHAND=0 OFFHAND=1 FEET=2 LEGS=3 CHEST=4 HEAD=5
//     BODY=6 SADDLE=7。本运行时玩家只有 0..5（玩家背包没有 BODY/SADDLE 槽）。
//   · 0x69 ClientboundSetPassengersPacket.java write()：
//       VarInt(vehicle) + VarIntArray(passengers)（= VarInt(count)+VarInt×count）。
//
//  数据源/写者纪律见 combat.h 的 mc_ext_state 注释：效果与乘客状态由 Java 写进
//  ext 侧车（唯一写者），C++ tick 线程只读并决定发什么（0x82/0x4C 只发受影响玩家
//  自己的连接；0x64/0x69 广播给全部在线 PLAY 连接）。
// ---------------------------------------------------------------------------
inline constexpr std::int32_t kPlayClientboundUpdateMobEffect = 0x82;
inline constexpr std::int32_t kPlayClientboundRemoveMobEffect = 0x4C;
inline constexpr std::int32_t kPlayClientboundSetEquipment = 0x64;
inline constexpr std::int32_t kPlayClientboundSetPassengers = 0x69;

inline constexpr std::uint8_t kPlayMobEffectFlagAmbient = 1;
inline constexpr std::uint8_t kPlayMobEffectFlagVisible = 2;
inline constexpr std::uint8_t kPlayMobEffectFlagShowIcon = 4;
inline constexpr std::uint8_t kPlayMobEffectFlagBlend = 8;

// 0x82：effect_registry_id 必须 >0（registry id 从 0 起，speed=0；无效/未知效果由
// 调用方拒绝，绝不编码 0 号占位）。duration_ticks 允许 -1（无限，vanilla wire 原值）。
void append_play_update_mob_effect(WriteBuffer& out, std::int32_t entity_id,
                                   std::int32_t effect_registry_id, std::int32_t amplifier,
                                   std::int32_t duration_ticks, std::uint8_t flags);

// 0x4C：只写 entityId + effect 注册表 id（没有 amplifier/duration/flags）。
void append_play_remove_mob_effect(WriteBuffer& out, std::int32_t entity_id,
                                   std::int32_t effect_registry_id);

// 0x64 的一件装备。slot_ordinal = EquipmentSlot ordinal（0..7）；
// local_slot = 该物品在 Java 背包的本地槽（0..40，DataComponentPatch 路由用）；
// count/item_registry_id = 该槽真实背包值（count<=0 表示空栈，编码为单字节 0）。
struct PlayEquipmentItem {
    std::int32_t slot_ordinal = 0;
    std::int32_t local_slot = -1;
    std::int32_t count = 0;
    std::int32_t item_registry_id = 0;
};
// 按 entity_id 路由 DataComponentPatch 的 0x64 编码（连接线程/宿主 tick 线程均可用，
// 传入的 entity_id 是**装备持有者**的网络 id；equipment_entity_id 是包内首字段）。
// items 为空时**不产生任何帧**（vanilla 只在 list 非空时发）。
void append_play_set_equipment_for(std::int32_t entity_id, WriteBuffer& out,
                                   std::int32_t equipment_entity_id,
                                   const PlayEquipmentItem* items, std::size_t count);

// 0x69：passenger_ids 允许为空（count=0 → VarIntArray 只写一个 0 = 解除骑乘，
// 与 vanilla「乘客列表清空」同一线缆形态）。
void append_play_set_passengers(WriteBuffer& out, std::int32_t vehicle_id,
                                const std::int32_t* passenger_ids, std::size_t count);

// Sound Effect(0x73)：Holder<SoundEvent>(VarInt registryId+1) + VarInt(source) +
// i32(8*坐标)×3 + f32(volume) + f32(pitch) + i64(seed)。x/y/z 传**世界坐标**（方块中心
// 传 x+0.5），函数内部按 vanilla 构造器语义乘 8 再截断为 i32。
// sound_registry_id 用 kPlaySoundRegistry*（线缆自动 +1）；source 用 kPlaySoundSource*。
// seed 用于客户端变体抽样，0 亦合法（缺失会解码失败，故必须写）。
void append_play_sound_effect(WriteBuffer& out, std::int32_t sound_registry_id,
                              double x, double y, double z, float volume, float pitch,
                              std::int32_t source, std::int64_t seed = 0);
// System Chat(0x77)：payload = NBT(Component) + bool(overlay)，Component **顶层强制
// Compound**（0x0A + 字段 + 0x00；裸文本也写 {text:"…"}）—— 与 Paper 1.21.11 实测
// system_chat 结构一致（run7：paper 28/28 = 770a；旧 ours 7/7 = 7708 属字段结构差异）。
// 文本里的 legacy '§' 颜色/格式码由 Java MessageWire 解析成样式字段（不丢插件格式）：
// 编码权威在 Java（MessageWire.systemChatCompoundUtf8），native 只加帧；JVM 不可用时的
// inline 降级同样写 Compound（但不解析 '§'）。
void append_play_system_chat(WriteBuffer& out, const std::string& text, bool overlay);

// Player Chat(0x3F)：玩家/插件聊天（Paper=ClientboundPlayerChatPacket）。
// payload 逐字段（protocol.json play.toClient.types.packet_player_chat +
// Paper 1.21.11 抓包 run7/paper seq1783 的反向验证）：
//   VarInt(globalIndex) + UUID(sender) + VarInt(index) + bool(signature present=0)
//   + body{ String(content) + i64(timestampMillis) + i64(salt)
//           + VarInt(lastSeenCount=0) }
//   + bool(unsignedContent present) + [Component NBT(unsignedContent)]
//   + VarInt(filterType=0 PASS_THROUGH)                  ← FilterMask.write = writeEnum
//   + VarInt(chatTypeHolderId=1)                          ← Holder 引用编码 = registryId+1
//                                                           （0 = minecraft:chat，装饰 chat.type.text）
//   + Component NBT(networkName = 发送者显示名)
//   + bool(targetName present=0)
// unsigned_line != nullptr 时把它（插件改写后的整行，legacy '§' 由 Java MessageWire
// 解析）写进 unsignedContent（= Paper 的 ChatProcessor.sendMessageChanged 语义）；
// == nullptr 时发"未改动的原始消息"（= Paper sendOriginal 语义，客户端按 chat type
// 装饰成 "<名字> 消息"）。globalIndex 必须**每连接从 0 连续递增**（客户端
// ChatListener 乱序即断开），由调用方（acceptor.cpp 的 PlaySlot）保证。
void append_play_player_chat(WriteBuffer& out, std::int32_t global_index,
                             const std::uint8_t sender_uuid[16],
                             const std::string& sender_name, const std::string& message,
                             std::int64_t timestamp_ms, std::int64_t salt,
                             const std::string* unsigned_line);

// ---- 客户端状态包（774）：payload 布局见文件头的字节级实测说明 ----

// Clientbound Change Difficulty(0x0A)：VarInt(difficulty) + bool(locked)。
// difficulty 非法（<0 或 >3）→ 夹到 0..3（不产生非法包；调用方负责数据源合法性）。
void append_play_change_difficulty(WriteBuffer& out, std::int32_t difficulty, bool locked);
// 解析 Serverbound Lock Difficulty(0x1C)：payload 必须恰好 1 字节 bool
// （protocol.json packet_lock_difficulty{bool}；Paper 1.21.11 反汇编
// ServerboundLockDifficultyPacket.write = writeBoolean）。
bool parse_play_lock_difficulty(const PacketView& packet, bool& out_locked,
                                std::string& why);

// Clientbound Player Abilities(0x3E)：i8(flags) + f32(flyingSpeed) + f32(walkingSpeed)。
// flags 见 kPlayAbilities* 位掩码；调用方按真实游戏模式计算（见 acceptor.cpp）。
void append_play_player_abilities(WriteBuffer& out, std::uint8_t flags, float flying_speed,
                                  float walking_speed);

// Clientbound Set Simulation Distance(0x6D)：VarInt(distance)（>=0，负数夹 0）。
void append_play_set_simulation_distance(WriteBuffer& out, std::int32_t distance);

// Clientbound Ticking State(0x7D)：f32(tick_rate) + bool(is_frozen)。
// Clientbound Ticking Step / step_tick(0x7E)：VarInt(tick_steps)。
void append_play_ticking_state(WriteBuffer& out, float tick_rate, bool frozen);
void append_play_ticking_step(WriteBuffer& out, std::int32_t tick_steps);

// Clientbound Set Health(0x66)：f32(health) + VarInt(food) + f32(saturation)。
// Clientbound Set Experience(0x65)：f32(progress) + VarInt(level) + VarInt(total)。
// 值来自 Java 侧真实玩家状态（Bootstrap.networkPlayerStats，见 acceptor.cpp）；
// 这里只编码，不做范围伪造（只把 NaN/Inf 与越界 VarInt 夹到协议可表达区间）。
void append_play_set_health(WriteBuffer& out, float health, std::int32_t food,
                            float saturation);
void append_play_set_experience(WriteBuffer& out, float progress, std::int32_t level,
                                std::int32_t total_experience);

// Clientbound Server Data(0x54)：Component NBT（纯文本 TAG_String，Java modified UTF-8）
// + option<ByteArray>（icon_bytes==nullptr 或 icon_len==0 → VarInt 0 = 无图标）。
// MOTD 来自宿主 StatusConfig/description（server.properties 的 motd），不是编造。
void append_play_server_data(WriteBuffer& out, const std::string& motd_text,
                             const std::uint8_t* icon_bytes, std::size_t icon_len);

// Clientbound Set Default Spawn Position(0x5F)：
//   RespawnData = string(dimension) + i64(packed BlockPos) + f32(yaw) + f32(pitch)。
// dimension_name 例 "minecraft:overworld"；BlockPos 用与 pack_block_pos 同一公式。
void append_play_set_default_spawn_position(WriteBuffer& out,
                                            const std::string& dimension_name, int x, int y,
                                            int z, float yaw, float pitch);

// Clientbound Commands（declare_commands / 命令树，0x10）：
//   VarInt(nodeCount) + node* + VarInt(rootIndex)
//   每个 node = u8(flags) + VarInt(childrenCount)+VarInt(children)*
//               + [flags&8: VarInt(redirect)]
//               + type0(根: 无) / type1(字面量: String name)
//                 / type2(参数: String name + VarInt(parserId) + parser 专属属性
//                          + [flags&16: Identifier suggestions])
//   flags 位（反汇编 ClientboundCommandsPacket：MASK_TYPE=3、FLAG_EXECUTABLE=4、
//   FLAG_REDIRECT=8、FLAG_CUSTOM_SUGGESTIONS=16、FLAG_RESTRICTED=32；
//   TYPE_ROOT=0 / TYPE_LITERAL=1 / TYPE_ARGUMENT=2）。
//
// tree_text 是 **Java 侧真实命令表快照**的紧凑文本（数据源 =
// com.mcchajian.rt.command.NetworkCommandTree，见该文件头注释的格式说明）：
//   第一行必须 "MCCT1"；随后每行一个节点（TAB 分隔 7 列）：
//      index  kind(R|L|A)  flags  children(逗号分隔或 "-")
//      parserId(整数或 "-")  props(见下或 "-")  name(根节点为 "-")
//   props（参数节点专用，与 protocol.json 的 parser properties 逐字段一致）：
//     i:<min>:<max>   brigadier:integer（min/max 可空 = 缺省；ArgumentUtils.createNumberFlags
//                     bit0=min_present、bit1=max_present）
//     f:/d:/l:        brigadier:float/double/long 同形
//     s:<0|1|2>       brigadier:string（SINGLE_WORD/QUOTABLE_PHRASE/GREEDY_PHRASE）
//     e:<bits>        minecraft:entity（bit0=single、bit1=playersOnly）
//     t:<min>         minecraft:time（i32 min）
//     "-"             无属性（void parser：gamemode/block_pos/vec3/item_stack/...）
// 解析/编码任一步失败 → false + err，**不写出半包**（out 不被修改）。
bool append_play_declare_commands(WriteBuffer& out, const std::string& tree_text,
                                  std::string& err);

// ---- 玩家背包 / 物品系统：774 clientbound 编码 ----

// 一件物品的 774 线缆形态（**无槽位信息**时的兼容入口）：
//   count<=0 -> 单字节 0x00（空栈）；否则 count + itemRegistryId + 0 + 0。
// 注意：0x12 / 0x6A / 0x61 的真实编码走带槽位/实体的路径（P2-05：Java 侧
// ItemComponentCodec 按真实 1.21.11 codec 编码 DataComponentPatch，C++ 原样追加）。
// item_registry_id 来自 Java InventoryBridge.networkItemId()（ItemRegistryIds 表，
// 与真实内置 item registry 1505/1505 一致）；本函数不猜 id、不做映射。
void append_play_inventory_item(WriteBuffer& out, std::int32_t count,
                                std::int32_t item_registry_id);

// 一个网络槽的内容（count<=0 = 空槽）。
struct PlayInventoryItem {
    std::int32_t count = 0;              // <=0 表示空槽
    std::int32_t item_registry_id = 0;   // count>0 时有效
    // nullopt: legacy caller, look up components by local slot. An engaged
    // value belongs to this exact count and ID. Empty vector means patch 0,0.
    std::optional<std::vector<std::uint8_t>> components{};
    bool operator==(const PlayInventoryItem&) const = default;
};

// Clientbound Set Held Slot(0x67)：VarInt(slot)。
void append_play_set_held_slot(WriteBuffer& out, std::int32_t slot);

// Clientbound Container Set Content(0x12)：
//   VarInt(containerId) + VarInt(stateId) + VarInt(count) + ItemStack×count
//   + ItemStack(carried)。
// 玩家背包窗口用 container_id=0、state_id=1、count=46（41 本地槽 + 5 合成空槽）。
void append_play_container_set_content(WriteBuffer& out, std::int32_t container_id,
                                       std::int32_t state_id,
                                       const PlayInventoryItem* items, std::size_t count,
                                       const PlayInventoryItem& carried);

// Clientbound Set Player Inventory(0x6A)：VarInt(slot) + ItemStack。
// 单槽同步（放块消耗后只补发被消耗的那一格）。
void append_play_set_player_inventory(WriteBuffer& out, std::int32_t slot,
                                      const PlayInventoryItem& item);

// ---- A3：容器 GUI（774 权威线缆，见 play_state.cpp 注释） ----
// Clientbound Open Window(0x39)：VarInt(windowId) + VarInt(inventoryType)
//   + anonymousNbt(windowTitle)。
// 箱子 = inventoryType 2（MenuType.GENERIC_9X3），标题 = {"translate":
// "container.chest"} 的 NBT 文本组件（与 Paper 抓包逐字节一致）。
void append_play_open_window_chest(WriteBuffer& out, std::int32_t window_id,
                                   std::int32_t inventory_type);

// P1（5.4/5.5）：泛化 Open Window(0x39) —— inventoryType 任意 MenuType 注册 id、
// 标题 = {"translate": translate_key} 的 anonymousNbt 文本组件（NBT 布局与箱子标题
// 完全同构，只是键名不同）。工作台 = type 12 / "container.crafting"；
// 熔炉族 = type 14/10/22 / "container.furnace"/"container.blast_furnace"/"container.smoker"。
void append_play_open_window(WriteBuffer& out, std::int32_t window_id,
                             std::int32_t inventory_type, const char* translate_key);

// Update Recipes 的 SingleInputSet 与服务端选择按钮使用同一有序配方索引。
void append_play_update_recipes(WriteBuffer& out);

// Clientbound Container Set Data(0x13)：VarInt(windowId) + i16(property) + i16(value)。
// 熔炉数据槽 = 0 litTime / 1 litDuration / 2 cookingProgress / 3 cookingTotalTime
// （FurnaceMenu DATA_COUNT=4；vanilla 只在数值变化时发，因此无 tick 时不会发出）。
void append_play_container_set_data(WriteBuffer& out, std::int32_t window_id,
                                    std::int32_t property, std::int32_t value);

// Clientbound Container Set Content(0x12) 的"容器窗口"版本：items 按窗口槽序给出，
// local_slots[i] = 该窗口槽对应的**玩家本地背包槽**（组件补丁按它路由；
// -1 = 该槽不属于玩家背包 / 空槽）。箱子窗口 = 27 容器槽 + 36 玩家槽。
void append_play_window_items_local_slots(WriteBuffer& out, std::int32_t entity_id,
                                          std::int32_t window_id, std::int32_t state_id,
                                          const PlayInventoryItem* items,
                                          const std::int32_t* local_slots,
                                          std::size_t count,
                                          const PlayInventoryItem& carried);

// Stored top slots have explicit protocol patches. Player slots are routed as above.
void append_play_stored_window_contents(WriteBuffer& out, std::int32_t entity_id,
                                       std::int32_t window_id, std::int32_t state_id,
                                       const PlayInventoryItem* items,
                                       const std::int32_t* local_slots, std::size_t count,
                                       std::span<const std::vector<std::uint8_t>> top_patches,
                                       std::span<const std::uint8_t> cursor = {});

// Clientbound Block Action(0x07)：position(i64 packed) + u8(byte1) + u8(byte2)
//   + VarInt(blockId)。
// 注意 blockId 是 **raw block registry id**（不是 state id、也不是本运行时
// 字母序 blockIndex）—— 箱子 = 200（blocks.json / Paper 抓包双证据）。
void append_play_block_action(WriteBuffer& out, int x, int y, int z,
                              std::int32_t byte1, std::int32_t byte2,
                              std::int32_t block_id);

// P2-04（multi-conn-isolation）：按**实体 id** 路由 ItemStack DataComponentPatch 的编码重载。
// 连接线程调用它们时，Java 侧按 entityId 取该玩家自己的背包（JNI 优先 `(II)[B`，
// 不存在则不传 entityId 回退 `(I)[B`，两边重建顺序无关）。
void append_play_container_set_content_for(std::int32_t entity_id, WriteBuffer& out,
                                           std::int32_t container_id, std::int32_t state_id,
                                           const PlayInventoryItem* items, std::size_t count,
                                           const PlayInventoryItem& carried);
void append_play_set_player_inventory_for(std::int32_t entity_id, WriteBuffer& out,
                                          std::int32_t slot, const PlayInventoryItem& item);

// fix-ui-packets：Clientbound Container Set Slot(0x14)（774）：
//   VarInt(containerId) + VarInt(stateId) + i16(slot) + ItemStack(含 DataComponentPatch)
// Paper 发送点：AbstractContainerMenu#doClick → Synchronizer#sendSlotChange（点击后的
// 槽同步）；本运行时无槽位移动模型 → 点击被拒绝时用它**逐槽回滚客户端预测**。
// 参数：slot 是**窗口槽序**（背包窗口 = InventoryMenu 菜单槽 0..45；箱子窗口 =
// 0..26 容器 + 27..62 玩家槽）；local_slot/menu_slot 决定 DataComponentPatch 路由
// （与 0x12 同一约定：menu_slot=true 时 local_slot 是 InventoryMenu 菜单槽）。
// 菜单槽号 -> 本地背包槽号（menu 0..4 = 合成输出/输入槽，无本地槽 -> -1）。
// 定义在 play_state.cpp；acceptor 的 0x14 逐槽同步需要它。
int itemstack_local_slot_of_menu(int menu_slot);

void append_play_window_set_slot_for(std::int32_t entity_id, WriteBuffer& out,
                                     std::int32_t container_id, std::int32_t state_id,
                                     std::int32_t slot, const PlayInventoryItem& item,
                                     std::int32_t local_slot, bool menu_slot);

// fix-ui-packets：Clientbound Set Cursor Item(0x5E)（774）：payload 仅一个 ItemStack。
// 点击被拒绝后权威光标恒为空（服务端从未接受任何槽位移动）→ 回滚客户端预测光标。
void append_play_window_cursor_item_for(std::int32_t entity_id, WriteBuffer& out,
                                        const PlayInventoryItem& item);

// fix-ui-packets：Clientbound Entity Event(0x22)（774）：i32(entityId) + i8(eventId)。
// Paper 发送点之一：ServerPlayer#completeUsingItem → entity event 9（食物吃完）。
void append_play_entity_status(WriteBuffer& out, std::int32_t entity_id,
                               std::uint8_t event_id);

// Serverbound Set Carried Item(0x34)：short slot（2 字节大端）。非法长度 -> false。
bool parse_play_set_carried_item(const PacketView& packet, std::int32_t& slot,
                                 std::string& why);

// ---------------------------------------------------------------------------
//  fix-recv-more（C10）：Serverbound Change Game Mode(0x04) —— F3+N / 模式切换器
//
//  线缆（protocol.json play.toServer.types.packet_change_game_mode）：
//    VarInt(GameType id) —— 0=survival 1=creative 2=adventure 3=spectator
//  客户端触发点：KeyboardHandler#handleDebugKeys（F3+N，C:gfi.java:178/181）与
//  GameModeSwitcherScreen#switchToHoveredGameMode（C:gso.java:87）。
//  Paper：GameModeCommand.PERMISSION_CHECK 通过后 GameModeCommand.setGameMode（
//  真实改模式 + 广播 Player Info Update / 回 Player Abilities）。
//  非法 mode（<0 / >3 / 负值）→ false（协议错误）。
// ---------------------------------------------------------------------------
bool parse_play_change_game_mode(const PacketView& packet, std::int32_t& out_mode,
                                 std::string& why);

// ---------------------------------------------------------------------------
//  fix-recv-more（C7/C8）：中键拾取物品（0x23 方块 / 0x24 实体）
//
//  线缆（protocol.json）：
//    packet_pick_item_from_block  = BlockPos(position) + bool includeData
//    packet_pick_item_from_entity = VarInt(entityId) + bool includeData
//  客户端：MultiPlayerGameMode#handlePickItemFromBlock / FromEntity（创造中键 pick）。
//  Paper：`getCloneItemStack` / `getPickResult` → `tryPickItem`（写入快捷栏并
//  同步 Set Held Slot(0x67) + 容器内容）。本运行时用「state→item id / 实体 pick
//  结果」映射后写快捷栏，再回 0x67（Set Held Slot）+ 0x6A（Set Player Inventory）。
// ---------------------------------------------------------------------------
struct PlayPickItemFromBlock {
    std::int32_t x = 0;
    std::int32_t y = 0;
    std::int32_t z = 0;
    bool include_data = false;   // 客户端是否要求复制方块 NBT（创造 + 有权限）
};
bool parse_play_pick_item_from_block(const PacketView& packet,
                                     PlayPickItemFromBlock& out, std::string& why);

struct PlayPickItemFromEntity {
    std::int32_t entity_id = 0;  // 目标网络实体 id
    bool include_data = false;
};
bool parse_play_pick_item_from_entity(const PacketView& packet,
                                      PlayPickItemFromEntity& out, std::string& why);

// ---------------------------------------------------------------------------
//  Serverbound Set Creative Mode Slot(0x37)：创造模式物品栏选物
//
//  真实客户端（client.jar 混淆字节码）`MultiPlayerGameMode.handleCreativeModeItemAdd`
//  → `new ServerboundSetCreativeModeSlotPacket(slot, stack); connection.send(...)`；
//  调用方是 `CreativeModeInventoryScreen`（创造物品栏 GUI，传菜单槽 36+i 等）。
//
//  线缆（paper-1.21.11.jar 真实 STREAM_CODEC 解码验证，J:/tmp/creative_codec）：
//    short slotNum（**大端 2 字节**；ByteBufCodecs.SHORT）
//    + ItemStack.OPTIONAL_UNTRUSTED_STREAM_CODEC：
//        VarInt(count), zero for an empty stack
//        [itemId, addedCount, removedCount, (id, length, value)*, removedIds*]
//  The top-level 774 creative patch is length-delimited. Nested stacks use
//  ordinary item codecs. The returned view borrows the packet's storage.
// ---------------------------------------------------------------------------
struct PlayCreativeModeSlot {
    std::int32_t slot = -1;
    std::int32_t count = 0;
    std::int32_t item_id = 0;
    bool has_components = false;
    const std::uint8_t* patch = nullptr;
    std::size_t patch_size = 0;
};

bool parse_play_set_creative_mode_slot(const PacketView& packet,
                                       PlayCreativeModeSlot& out, std::string& why);

// ===========================================================================
//  N5 / P0：命令子系统可用性（**真实探测**，不是硬编码 false）
//
//  历史（改造前的过时理由）：旧实现硬编码 return false，理由是
//  "JavaPlugin.getCommand() 明确返回 null / PluginLoader 不注册 PluginCommand /
//   SimplePluginManager 没有命令注册表 / C++ 网络层没有可调用的命令查找/执行接口"。
//  该理由**已过时**：command-exec 已交付真实命令子系统
//    · SimpleCommandMap 有真实命令表（内置 86 个 + 插件 plugin.yml 命令，同一张表）；
//    · BuiltinCommandRegistry 注册了真实执行器（12 个命令有实现，其余明确报错）；
//    · CommandRegistry.dispatch(sender, "/cmd args") 走真实分发（权限/别名/参数）。
//  现在 C++ 侧经 JNI 调 com.mcchajian.rt.command.CommandBridge.executeFromNetwork
//  （连接线程入队 → tick 线程真实分发 → 回执回填），因此本函数做**真实探测**：
//  解析 JVM + FindClass("com/mcchajian/rt/command/CommandBridge") + 取
//  GetStaticMethodID("executeFromNetwork","(JLjava/lang/String;)Ljava/lang/String;")，
//  命中 → true；否则 false 并在 why 里给出**当前**的真实原因（JVM 未创建 / 类缺失 /
//  方法缺失 / Attach 失败），不再是过时文案。
//
//  实测依据（不是手写猜的）：
//    $ javap -s -p -classpath java/rt/build/classes com.mcchajian.rt.command.CommandBridge
//      public static java.lang.String executeFromNetwork(long, java.lang.String);
//        descriptor: (JLjava/lang/String;)Ljava/lang/String;
// ===========================================================================
bool play_command_dispatch_available(std::string* why);

// 命令执行通道的真实探测（实现在 acceptor.cpp：JVM 解析 + FindClass +
// GetStaticMethodID，结果缓存）。返回 true = JVM 已起且 CommandBridge.executeFromNetwork
// 可解析；false 时 why 给出具体失败原因。可在每条命令上调用（命中后只剩一次原子读）。
bool play_command_bridge_probe(std::string* why);

// ===========================================================================
//  P1-13：光照随方块变更传播（方块变更 -> 光照失效 -> tick 线程重算 -> 0x2F 更新）
//
//  现状（改造前）：Chunk Data(0x2C) 只在区块**进入视距**时编码一次；玩家破/放方块后
//  服务端只广播 Block Update(0x08)，光照段不会重发 -> 客户端光照由客户端自算，
//  与服务端（刷怪/视觉）不一致。
//
//  本组 API 的链路（全部 native，无 Java 侧参与）：
//    1) 方块提交后 play_light_mark_change() 登记变更，立即让受影响的已存光照失效。
//    2) 宿主 tick 在引擎/网络 tick 之后调用 play_light_flush()：
//       · 通知方块刻引擎，登记六个相邻方块的更新；
//       · 首次重建区块光照域，有可用基线的单点变更走增量；
//       · 通过 mc_net_encode_light_update 发布变化的光照区段。
//    3) 光照传播范围内的相邻区块同时重算，距离按水平曼哈顿距离计算。
//
//  性能护栏：无 dirty 记录时 flush 只做一次互斥锁 + 长度判断（默认 0 成本）；
//  无在线 PLAY 连接时只做引擎 notify（不做光照重算/发包）；超过 kMax 的变更记录
//  显式丢弃并让缓存失效（下次全量重建，绝不把增量算到陈旧缓存上）。
// ===========================================================================
// 登记一次方块变更（old_state != new_state；连接线程/任意线程可调用，线程安全）。
// store 类型用文件头已有的全局前置声明（bridge/store.h 的 C ABI 不透明结构）。
// update_light=false 仍保留方块邻居通知，但不重新计算或发送光照。
// Route block-light changes in the two skyless worlds without notifying the
// primary world's physics engine. Dimensions use separate resident stores.
void play_light_mark_change_dim(int dimension, int x, int y, int z, std::uint32_t old_state,
                                std::uint32_t new_state, bool update_light = true) noexcept;
void play_light_mark_change(int x, int y, int z, std::uint32_t old_state,
                            std::uint32_t new_state, bool update_light = true) noexcept;

// 光照传播统计（tick 线程写、tick 线程读；诊断/验收用，不参与协议）。
struct PlayLightPropStats {
    std::uint64_t dirty_records = 0;    // 累计登记的方块变更（含引擎内部写的）
    std::uint64_t dropped_records = 0;  // 队列满被丢弃的变更（丢弃时缓存会失效）
    std::uint64_t chunks_flushed = 0;   // 累计编码光照更新的区块（0x2F）
    std::uint64_t full_rebuilds = 0;    // 全量 BFS 重建次数（首次 / 邻区块 / 不一致）
    std::uint64_t incremental = 0;      // 增量重算次数
    std::uint64_t neighbor_rebuilds = 0; // 跨区块边界变更导致的相邻区块重建
    std::uint64_t failed = 0;           // 编码/打包失败次数（不静默发半包）
    std::uint64_t sent_conns = 0;       // 累计成功写出的连接数（一次广播内）
    std::uint64_t last_apply_ns = 0;    // 最近一次增量重算耗时（ns）
    std::uint64_t last_encode_ns = 0;   // 最近一次 payload 编码耗时（ns）
    std::uint64_t last_total_ns = 0;    // 最近一次 flush 总耗时（ns）
    std::uint64_t pending = 0;          // 当前 queue 中待处理记录数
};

// tick 线程每 tick 调用一次（顺序：方块刻引擎 tick 之后、tick_world 之前/之后均可，
// 宿主 main.cpp 选择"引擎之后"以便同一 tick 内把引擎写出的变更也重发）。
//   store 为空（未 --store-attach）或没有 PLAY 连接时仍会消费记录并 notify 引擎。
//   diag=true 时打印一行 `[lightprop] ...`（默认 false -> 输出逐字不变）。
void play_light_flush(struct mc_chunk_store* store, std::uint64_t tick_index,
                      bool diag) noexcept;

PlayLightPropStats play_light_prop_stats() noexcept;

// 缓存失效（外部绕过 play_store_write_block 直写了 store —— 例如插件 Java 直写 /
// 覆盖层 commit）：之后首次变更会走全量重建。tick 线程调用。
void play_light_cache_invalidate() noexcept;

// 进程收尾释放光照缓存（幂等；之后 flush 会重新分配）。tick 线程调用。
void play_light_prop_release() noexcept;

// 方块刻引擎写世界后需要对客户端同步 Block Update(0x08)（广播所有 PLAY 连接）。
// tick 线程调用（引擎 observer 里）；无连接时 play_send_encoded_packet 自己短路。
//
// R4：本函数现在**只入队**（不直接发包）。真正发包在 tick 边界的
// play_block_updates_flush()：同 tick 同 section 的变更集 size==1 -> 0x08，
// >=2 -> Section Blocks Update(0x52)（与 javap ChunkHolder.broadcastChanges 判据一致）。
// B2：dimension >= 0 时显式指定所属维度；-1 = 按当前 store（mc_store_current）维度。
// flush 按维度分组、读取各自维度权威 state，并只发给同维度玩家。
void play_broadcast_block_update(int x, int y, int z, std::uint32_t state_id,
                                 int dimension = -1) noexcept;

// ---- R4：同 tick 批量方块变更聚合 ----
// tick 边界 flush：把待发队列按 section 分组、按 localPos 去重（后写覆盖），
// 然后逐 section 发 0x08（1 条）或 0x52（>=2 条）。宿主 tick 循环里由
// play_light_flush 每 tick 调一次；无 dirty 时只是一次互斥锁 + 长度判断（0 输出）。
// 线程：任意线程可调用；socket 写经每槽 write_mutex，帧边界安全。
void play_block_updates_flush() noexcept;
// 连接循环 200 ms 钩子兜底：仅当"距上次 flush >= 150 ms"（宿主 tick 未被驱动）时
// 才真正 flush。正常 20 TPS 宿主下 tick 线程每 50 ms 已 flush，这里永远只是两次
// 原子读 + 比较，从不抢在 tick 边界之前把同 tick 的批量变更拆散。
void play_block_updates_flush_if_stale() noexcept;

}  // namespace mc::net
