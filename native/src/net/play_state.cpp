// ============================================================================
//  native/src/net/play_state.cpp —— PLAY 状态初始包序列编码（协议 774）
//  契约/包 ID 依据见 play_state.h 文件头（GameProtocols 实测 dump）。
// ============================================================================
#include "play_state.h"
#include "play_chunk_scope.h"
#include "bed_pair.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <array>
#include <unordered_map>
#include <string_view>
#include <new>
#include <unordered_set>
#include <utility>
#include <vector>

#include "mcchajian/bridge/abi.h"
#include "mcchajian/registry/api.h"
// A3（R4）：门/活板门/栅栏门的 `open` 属性切换需要正向编码 state（state.h）。
#include "mcchajian/registry/state.h"
#include "join_game.h"
#include "light.h"
#include "packet_light_cache.h"
#include "chunk_metadata.h"
#include <jni.h>

#include "blockentity.h"
#include "store.h"
#include "itemdrop.h"
#include "wire_replay.h"
#include "blockupdates.h"  // P1-13：方块变更 -> tick 线程 notify 方块刻引擎
#include "redstone.h"      // G2：右键交互（拉杆/按钮）+ 交互写回广播
#include "acceptor.h"      // P1-13：play_send_encoded_packet / play_slots_count
#include "../bridge/threadpool.h" // 整域并行重建（仅在 tick 线程等待）
#include "../world/stonecutting.h"
#include "../world/smithing.h"
#include "../world/world_values.h"
#include "../world/worldsave.h"  // P0：方块变更 -> 脏区块登记（停服/World.save() 落盘）

// ---------------------------------------------------------------------------
//  P2-05：JNI_GetCreatedJavaVMs 的运行期动态解析（与 bridge/itemdrop.cpp 同款）。
//  绝不能写 `&JNI_GetCreatedJavaVMs` —— 那会在 bridge.dll 的导入表里生成
//  jvm.dll!JNI_GetCreatedJavaVMs 的**静态导入**，而 jvm.dll 只存在于
//  <JDK>\bin\server（不在 PATH）→ 宿主进程加载期直接 0xC0000135 崩。
// ---------------------------------------------------------------------------
#if defined(_WIN32)
extern "C" {
__declspec(dllimport) void* __stdcall GetModuleHandleA(const char* module_name);
__declspec(dllimport) void* __stdcall GetProcAddress(void* module, const char* proc_name);
}
#else
#include <dlfcn.h>
#endif

namespace mc::net {
namespace {

std::int64_t pack_block_pos(int x, int y, int z) noexcept;

// ---------------------------------------------------------------------------
//  全 air 区块：**不再有独立的硬编码 payload**。
//
//  774（1.21.11）的 Chunk Data 里 Heightmaps 是 map 格式（布局与段长 895 字节的
//  推导见 chunk_packet.cpp），旧版本这里是另一份手写的 NBT payload —— 两份实现
//  一旦不同步，同一连接内就会混两种格式（这正是真机被踢的阻塞 bug）。
//  现在空区块直接走 chunk_packet.cpp 的 mc_net_encode_chunk_data(NULL, ...)，
//  由那一个编码器同时负责"真实区块"和"全 air 区块"。
// ---------------------------------------------------------------------------

// 追加一个 float 大端（f32）
void append_f32_be(WriteBuffer& out, float value) {
    std::uint32_t bits = 0;
    static_assert(sizeof(bits) == sizeof(value), "float must be 32-bit");
    std::memcpy(&bits, &value, sizeof(bits));
    const std::uint8_t raw[4] = {static_cast<std::uint8_t>(bits >> 24),
                                 static_cast<std::uint8_t>(bits >> 16),
                                 static_cast<std::uint8_t>(bits >> 8),
                                 static_cast<std::uint8_t>(bits)};
    out.append(raw, sizeof(raw));
}

// 追加一个 double 大端（f64）：与 FriendlyByteBuf.writeDouble 逐字节一致。
void append_f64_be(WriteBuffer& out, double value) {
    std::uint64_t bits = 0;
    static_assert(sizeof(bits) == sizeof(value), "double must be 64-bit");
    std::memcpy(&bits, &value, sizeof(bits));
    const std::uint8_t raw[8] = {static_cast<std::uint8_t>(bits >> 56),
                                 static_cast<std::uint8_t>(bits >> 48),
                                 static_cast<std::uint8_t>(bits >> 40),
                                 static_cast<std::uint8_t>(bits >> 32),
                                 static_cast<std::uint8_t>(bits >> 24),
                                 static_cast<std::uint8_t>(bits >> 16),
                                 static_cast<std::uint8_t>(bits >> 8),
                                 static_cast<std::uint8_t>(bits)};
    out.append(raw, sizeof(raw));
}

// 从 Reader 读 f64/f32（线缆是 IEEE-754 位模式的大端字节；Reader 只有整数读取，
// 这里按位模式读回，主机字节序不影响结果）。
bool read_f64_be(Reader& reader, double& out) {
    std::int64_t bits = 0;
    if (reader.read_i64(bits) != CodecError::none) {
        return false;
    }
    std::memcpy(&out, &bits, sizeof(out));
    return true;
}

bool read_f32_be(Reader& reader, float& out) {
    std::int32_t bits = 0;
    if (reader.read_i32(bits) != CodecError::none) {
        return false;
    }
    std::memcpy(&out, &bits, sizeof(out));
    return true;
}

}  // namespace

// ---------------------------------------------------------------------------
//  会话参数
// ---------------------------------------------------------------------------
namespace {

// Join Game 全局配置（宿主在 Acceptor 启动前写一次，连接线程只读）。
// 用 atomic 保存，保证"启动前写 → 线程读"在 C++ 内存模型下无数据竞争；
// 未配置时保持 vanilla 默认值（max_players=20 / 视距 2 / level_seed=0）。
std::atomic<std::int32_t> g_join_max_players{20};
std::atomic<std::int32_t> g_join_view_distance{kPlayDebugViewDistance};
std::atomic<std::int32_t> g_join_simulation_distance{kPlayDebugViewDistance};
std::atomic<std::int64_t> g_join_level_seed{0};
// Position and rotation are published together. Save callbacks and shutdown serialize
// their read/patch/write transactions, without holding the snapshot lock during I/O.
std::mutex g_spawn_mutex;
PlayWorldSpawn g_spawn;
bool g_spawn_dirty = false;
mc_ws_extra_rules g_dirty_rules{}; // also guarded by g_spawn_mutex
std::mutex g_metadata_save_mutex;
std::string g_level_path;
mc::worlddata::Changes g_world_values; // under g_metadata_save_mutex

// Pack the difficulty ID and lock bit so readers take a coherent snapshot.
constexpr std::int32_t kDifficultyLockBit = 4;

std::int32_t startup_difficulty() noexcept {
    const char* env = std::getenv("MCCHAJIAN_DIFFICULTY");
    if (env != nullptr) {
        const std::string_view value(env);
        if (value == "peaceful") {
            return kPlayDifficultyPeaceful;
        }
        if (value == "normal") {
            return kPlayDifficultyNormal;
        }
        if (value == "hard") {
            return kPlayDifficultyHard;
        }
    }
    return kPlayDifficultyEasy;
}

std::atomic<std::int32_t>& difficulty_state_bits() noexcept {
    // First read occurs after the host has published its startup configuration.
    static std::atomic<std::int32_t> state{startup_difficulty()};
    return state;
}

// Reserve the first PLAY ID independently of status pings and startup entity loads.
// All subsequent players share the exact allocator used by mobs, drops and XP.
std::atomic<bool> g_first_player_id_available{true};

}  // namespace

void play_set_join_game_config(const PlayJoinGameConfig& config) noexcept {
    // 防御性 clamp：max_players 语义 0..1000000（负值非法 → 0）；
    // view_distance 走与动态区块视图相同的 clamp（2..8，超出会破坏区块集合上界）；
    // simulation_distance 只为 Join Game 字段，clamp 到 0..32。
    std::int32_t max_players = config.max_players;
    if (max_players < 0) {
        max_players = 0;
    } else if (max_players > 1000000) {
        max_players = 1000000;
    }
    std::int32_t simulation_distance = config.simulation_distance;
    if (simulation_distance < 0) {
        simulation_distance = 0;
    } else if (simulation_distance > 32) {
        simulation_distance = 32;
    }
    g_join_max_players.store(max_players, std::memory_order_relaxed);
    g_join_view_distance.store(play_clamp_view_distance(config.view_distance),
                               std::memory_order_relaxed);
    g_join_simulation_distance.store(simulation_distance, std::memory_order_relaxed);
    g_join_level_seed.store(config.level_seed, std::memory_order_relaxed);
}

void play_init_world_spawn(PlayWorldSpawn spawn, const std::string& level_path) {
    std::lock_guard save_lock(g_metadata_save_mutex);
    std::lock_guard state_lock(g_spawn_mutex);
    g_level_path = level_path;
    g_world_values = {};
    g_spawn = spawn;
    g_spawn_dirty = false;
    g_dirty_rules = {};
}

void play_store_natural_regeneration(bool enabled) {
    std::lock_guard lock(g_spawn_mutex);
    g_dirty_rules.set_natural_regeneration = 1;
    g_dirty_rules.natural_regeneration = enabled ? 1 : 0;
}

void play_store_fire_spread_radius(int radius) {
    std::lock_guard lock(g_spawn_mutex);
    g_dirty_rules.set_fire_spread_radius = 1;
    g_dirty_rules.fire_spread_radius = radius;
}

PlayWorldSpawn play_world_spawn() {
    std::lock_guard lock(g_spawn_mutex);
    return g_spawn;
}

void play_store_world_spawn(PlayWorldSpawn spawn) {
    std::lock_guard lock(g_spawn_mutex);
    g_spawn = spawn;
    g_spawn_dirty = true;
}

bool play_read_world_values(int dim, std::vector<std::uint8_t>& result) {
    std::lock_guard lock(g_metadata_save_mutex);
    if (dim < 0 || static_cast<std::size_t>(dim) >= g_world_values.size()) return false;
    auto& slot = g_world_values[dim];
    if (!slot.current) {
        slot.current = slot.disk = mc::worlddata::load(g_level_path, dim);
        if (!slot.current) return false;
    }
    result = *slot.current;
    return true;
}

bool play_set_world_values(int dim, std::vector<std::uint8_t> bytes) {
    if (!mc::worlddata::valid(bytes, dim)) return false;
    std::lock_guard lock(g_metadata_save_mutex);
    auto& slot = g_world_values[dim];
    if (!slot.disk) return false;
    if (*slot.disk == bytes) slot.current = slot.disk;
    else slot.current = std::make_shared<const mc::worlddata::Bytes>(std::move(bytes));
    return true;
}

int play_save_world_metadata(mc_ws_leveldat_stats& stats, const mc_ws_leveldat_patch* other_fields, int dim) {
    std::lock_guard save_lock(g_metadata_save_mutex);
    if (dim < -1 || dim >= static_cast<int>(g_world_values.size())) return MC_WS_ERR_ARG;
    mc::worlddata::Changes changes{};
    bool pending_data = false;
    for (std::size_t i = 0; i < changes.size(); ++i) {
        if ((dim < 0 || dim == static_cast<int>(i)) && g_world_values[i].dirty()) {
            changes[i] = g_world_values[i];
            pending_data = true;
        }
    }
    const mc_ws_leveldat_patch empty{};
    if (dim > 0) {
        if (!pending_data) return MC_WS_OK;
        int rc = mc::worlddata::save(g_level_path.c_str(), &empty, nullptr, nullptr, &stats, changes);
        if (rc == MC_WS_OK) g_world_values[dim].disk = changes[dim].current;
        return rc;
    }
    PlayWorldSpawn spawn;
    mc_ws_extra_rules rules;
    const auto changed = mc::rules::pending();
    bool dirty;
    {
        std::lock_guard lock(g_spawn_mutex);
        if (!g_spawn_dirty && !g_dirty_rules.set_natural_regeneration &&
            !g_dirty_rules.set_fire_spread_radius && !changed.present && !other_fields && !pending_data) return MC_WS_OK;
        rules = g_dirty_rules;
        rules.gameplay = changed;
        spawn = g_spawn;
        dirty = g_spawn_dirty;
    }
    const mc_ws_spawn_patch patch{{spawn.x, spawn.y, spawn.z}, spawn.yaw, spawn.pitch};
    const int rc = mc::worlddata::save(g_level_path.c_str(),
        other_fields ? other_fields : &empty, dirty ? &patch : nullptr, &rules, &stats, changes);
    if (rc == MC_WS_OK) {
        for (std::size_t i = 0; i < changes.size(); ++i) {
            if (changes[i].dirty()) g_world_values[i].disk = changes[i].current;
        }
        std::lock_guard lock(g_spawn_mutex);
        mc::rules::acknowledge(changed);
        if (dirty && spawn == g_spawn) g_spawn_dirty = false; // do not lose concurrent commands
        if (rules.set_natural_regeneration &&
            rules.natural_regeneration == g_dirty_rules.natural_regeneration) {
            g_dirty_rules.set_natural_regeneration = 0;
        }
        if (rules.set_fire_spread_radius &&
            rules.fire_spread_radius == g_dirty_rules.fire_spread_radius) {
            g_dirty_rules.set_fire_spread_radius = 0;
        }
    }
    return rc;
}

PlayJoinGameConfig play_join_game_config() noexcept {
    PlayJoinGameConfig config;
    config.max_players = g_join_max_players.load(std::memory_order_relaxed);
    config.view_distance = g_join_view_distance.load(std::memory_order_relaxed);
    config.simulation_distance =
        g_join_simulation_distance.load(std::memory_order_relaxed);
    config.level_seed = g_join_level_seed.load(std::memory_order_relaxed);
    return config;
}

PlayDifficultyState play_difficulty_state() noexcept {
    const std::int32_t state = difficulty_state_bits().load(std::memory_order_relaxed);
    return {state & (kDifficultyLockBit - 1), (state & kDifficultyLockBit) != 0};
}

void play_store_difficulty_state(PlayDifficultyState state) noexcept {
    difficulty_state_bits().store(state.difficulty | (state.locked ? kDifficultyLockBit : 0),
                                  std::memory_order_relaxed);
}

std::int32_t next_player_entity_id() noexcept {
    if (g_first_player_id_available.exchange(false, std::memory_order_relaxed)) return 1;
    return static_cast<std::int32_t>(mcchajian::bridge::hot::itemdrop_alloc_entity_id());
}

PlaySession make_play_session(std::uint64_t connection_index) noexcept {
    (void)connection_index;  // STATUS and LOGIN connections consume no PLAY entity IDs.
    const PlayJoinGameConfig config = play_join_game_config();
    PlaySession session;
    session.entity_id = next_player_entity_id();
    session.gamemode = resolve_play_gamemode();
    session.view_distance = config.view_distance;
    session.simulation_distance = config.simulation_distance;
    session.max_players = config.max_players;
    // vanilla SpawnInfo.hashedSeed = BiomeManager.obfuscateSeed(levelSeed)；
    // 由 join_game 模块的 SHA-256 实现（Guava hashLong/asLong 语义，已抓包核对）。
    session.hashed_seed = mc_net_join_game_hashed_seed(config.level_seed);
    session.is_flat = 1;  // fixture 是超平坦世界（isFlat=true，与 Paper 抓包一致）
    session.teleport_id = 1;
    // Only the player lands at the block center; 0x5F uses the integer block position.
    const auto spawn = play_world_spawn();
    session.spawn_x = spawn.x + 0.5;
    session.spawn_y = spawn.y;
    session.spawn_z = spawn.z + 0.5;
    session.spawn_yaw = spawn.yaw;
    session.spawn_pitch = spawn.pitch;
    // fix-reconnect-state（A2）：进服首帧位置默认 = 世界出生点；有 playerdata 存档时
    // 由 acceptor 覆盖成存档 Pos（与 spawn_* 分离，0x5F/重生仍用世界出生点）。
    session.start_x = session.spawn_x;
    session.start_y = session.spawn_y;
    session.start_z = session.spawn_z;
    session.start_yaw = session.spawn_yaw;
    session.start_pitch = session.spawn_pitch;
    session.center_cx = static_cast<int>(std::floor(session.start_x / 16.0));
    session.center_cz = static_cast<int>(std::floor(session.start_z / 16.0));
    session.world_age = kPlayDefaultWorldAge;
    session.world_time = resolve_play_world_time();
    return session;
}

// ---------------------------------------------------------------------------
//  Join Game（0x30）
// ---------------------------------------------------------------------------
bool append_play_join_game(WriteBuffer& out, const PlaySession& session, std::string& err) {
    mc_join_game_params params{};
    params.entity_id = session.entity_id;
    params.hardcore = 0;
    params.gamemode = static_cast<std::uint8_t>(session.gamemode);  // 默认 1 = creative（MCCHAJIAN_GAMEMODE 可覆盖）
    params.previous_gamemode = -1;
    // 3 个维度名：overworld / the_nether / the_end（Paper 抓包实测 3 个）。
    // vanilla 的 ClientboundLoginPacket 发 level 的全部维度（不是只发当前维度）。
    params.dimension_count = 3;
    params.max_players = session.max_players;       // 来自 server.properties/默认 20
    params.view_distance = session.view_distance;   // 来自 server.properties
    params.simulation_distance = session.simulation_distance;
    params.reduced_debug = 0;
    params.enable_respawn_screen = 1;
    params.do_limited_crafting = 0;
    params.hashed_seed = session.hashed_seed;       // obfuscateSeed(levelSeed)，非 0
    params.is_debug = 0;
    params.is_flat = session.is_flat;               // fixture 超平坦 → true
    // seaLevel：普通世界 63；**超平坦世界 -63**（FlatLevelSource.getSeaLevel()
    // 反汇编 = bipush -63）。Paper 抓包实测平坦世界即 -63（VarInt 5 字节）。
    params.sea_level = session.is_flat ? kPlayFlatSeaLevel : kPlayNormalSeaLevel;
    params.enforces_secure_chat = 0;
    // B2：当前维度（overworld=0 / the_nether=1 / the_end=2）→ 维度类型注册表 id 与名。
    const int join_dim = (session.dimension >= 0 && session.dimension <= 2)
                             ? session.dimension : 0;
    params.dimension_type_id = play_dimension_type_id(join_dim);
    params.dimension_index = join_dim;

    std::uint8_t payload[kJoinGameWithDeathMaxBytes] = {};
    std::size_t length = 0;
    const auto& death = session.last_death;
    const int rc = encode_join_game_with_death(&params, death.dimension,
        pack_block_pos(death.x, death.y, death.z), payload, sizeof(payload), &length);
    if (rc != MC_JOIN_GAME_OK) {
        err = "play: Join Game encode failed (rc=" + std::to_string(rc) + ")";
        return false;
    }
    packet_append(out, kPlayClientboundJoinGame, payload, length);
    return true;
}

// ---------------------------------------------------------------------------
//  Synchronize Player Position（0x46）
// ---------------------------------------------------------------------------
bool append_play_sync_position(WriteBuffer& out, const PlaySession& session,
                               std::string& err) {
    return append_play_sync_position(out, session, err, 0);
}

bool append_play_sync_position(WriteBuffer& out, const PlaySession& session,
                               std::string& err, std::uint32_t velocity_relatives) {
    std::uint8_t payload[MC_NET_SYNC_POSITION_MAX_BYTES] = {};
    std::size_t length = 0;
    const int rc = encode_sync_position_velocity(
        session.start_x, session.start_y, session.start_z, session.start_yaw,
        session.start_pitch, session.teleport_id, velocity_relatives, payload, sizeof(payload), &length);
    if (rc != MC_JOIN_GAME_OK) {
        err = "play: Synchronize Player Position encode failed (rc=" +
              std::to_string(rc) + ")";
        return false;
    }
    packet_append(out, kPlayClientboundSyncPosition, payload, length);
    return true;
}

// ---------------------------------------------------------------------------
//  Set Center Chunk（0x5C）：VarInt chunkX + VarInt chunkZ
// ---------------------------------------------------------------------------
void append_play_set_center_chunk(WriteBuffer& out, const PlaySession& session) {
    append_play_set_center_chunk_coords(out, session.center_cx, session.center_cz);
}

// ---------------------------------------------------------------------------
//  Game Event（0x26）：u8 event + f32 value
// ---------------------------------------------------------------------------
void append_play_game_event(WriteBuffer& out, std::uint8_t event, float value) {
    WriteBuffer payload;
    payload.append_u8(event);
    append_f32_be(payload, value);
    packet_append(out, kPlayClientboundGameEvent, payload.data(), payload.size());
}

// ---------------------------------------------------------------------------
//  天气 Game Event 计划/编码（774 event id 见头文件注释）
//
//  plan_* 只做"该发哪些事件"的决策，append_* 才碰 WriteBuffer；调用方因此可以
//  先把事件逐条打日志（event id/名字/value）再发送 —— 验收需要可读的包轨迹。
// ---------------------------------------------------------------------------
namespace {

// 写入一个计划事件（cap 不足时只计数不写；返回下一个索引）。
std::size_t put_weather_event(PlayWeatherEvent* out, std::size_t cap, std::size_t index,
                              std::uint8_t event, float value) noexcept {
    if (out != nullptr && index < cap) {
        out[index].event = event;
        out[index].value = value;
    }
    return index + 1;
}

}  // namespace

const char* play_game_event_name(std::uint8_t event) noexcept {
    switch (event) {
        case kPlayGameEventStartRaining:
            return "START_RAINING";
        case kPlayGameEventStopRaining:
            return "STOP_RAINING";
        case kPlayGameEventRainLevelChange:
            return "RAIN_LEVEL_CHANGE";
        case kPlayGameEventThunderLevelChange:
            return "THUNDER_LEVEL_CHANGE";
        case kPlayGameEventLevelChunksLoadStart:
            return "LEVEL_CHUNKS_LOAD_START";
        default:
            return "UNKNOWN";
    }
}

void initialize_play_weather_levels(PlayWorldSnapshot& snapshot) noexcept {
    // Level::prepareWeather starts a persisted storm at full strength.
    snapshot.rain_level = snapshot.weather_known && snapshot.raining ? 1.0F : 0.0F;
    snapshot.thunder_level = snapshot.rain_level == 1.0F && snapshot.thundering ? 1.0F : 0.0F;
}

void advance_play_weather_levels(const PlayWorldSnapshot& before, PlayWorldSnapshot& after) noexcept {
    if (!after.weather_known) {
        return;
    }
    const float rain_target = after.raining ? 1.0F : 0.0F;
    const float thunder_target = after.thundering ? 1.0F : 0.0F;
    if (before.rain_level == rain_target && before.thunder_level == thunder_target) {
        after.rain_level = rain_target;
        after.thunder_level = thunder_target;
        return;
    }
    // ServerLevel::advanceWeatherCycle (1.21.11) applies one float step to each
    // level independently. Reverse from the current levels when the flags change.
    after.rain_level = std::clamp(before.rain_level + (after.raining ? 0.01F : -0.01F), 0.0F, 1.0F);
    after.thunder_level = std::clamp(before.thunder_level + (after.thundering ? 0.01F : -0.01F),
                                     0.0F, 1.0F);
}

// Minecraft 1.21.11 Level::isRaining promotes the stored float to double.
static bool player_weather_is_rainy(float rain_level) noexcept {
    return static_cast<double>(rain_level) > 0.2;
}

std::size_t plan_play_weather_baseline(const PlayWorldSnapshot& snapshot,
                                       PlayWeatherEvent* out, std::size_t cap) noexcept {
    // PlayerList::sendLevelInfo sends the weather baseline only during rain.
    if (!snapshot.weather_known || !player_weather_is_rainy(snapshot.rain_level)) {
        return 0;
    }
    std::size_t index = 0;
    index = put_weather_event(out, cap, index, kPlayGameEventStopRaining, 0.0F);
    index = put_weather_event(out, cap, index, kPlayGameEventRainLevelChange,
                              snapshot.rain_level);
    if (snapshot.thunder_level != 0.0F) {
        index = put_weather_event(out, cap, index, kPlayGameEventThunderLevelChange,
                                  snapshot.thunder_level);
    }
    return index;
}

std::size_t plan_play_weather_change(const PlayWorldSnapshot& before,
                                     const PlayWorldSnapshot& after, PlayWeatherEvent* out,
                                     std::size_t cap) noexcept {
    if (!after.weather_known) {
        // 天气数据消失（异常路径）：保持晴天语义，不发包。
        return 0;
    }
    if (!before.weather_known) {
        return plan_play_weather_baseline(after, out, cap);
    }
    const bool rainy = player_weather_is_rainy(after.rain_level);
    const bool rain_changed = player_weather_is_rainy(before.rain_level) != rainy;
    std::size_t index = 0;
    if (rain_changed) {
        // CraftBukkit's ServerPlayer::setPlayerWeather maps DOWNFALL to 2 and CLEAR to 1.
        index = put_weather_event(out, cap, index,
                                  rainy ? kPlayGameEventStopRaining : kPlayGameEventStartRaining,
                                  0.0F);
    }
    if (before.rain_level != after.rain_level) {
        index = put_weather_event(out, cap, index, kPlayGameEventRainLevelChange,
                                  after.rain_level);
    }
    if (before.thunder_level != after.thunder_level) {
        index = put_weather_event(out, cap, index, kPlayGameEventThunderLevelChange,
                                  after.thunder_level);
    }
    return index;
}

void append_play_weather_events(WriteBuffer& out, const PlayWeatherEvent* events,
                                std::size_t count) {
    if (events == nullptr) {
        return;
    }
    for (std::size_t i = 0; i < count; ++i) {
        append_play_game_event(out, events[i].event, events[i].value);
    }
}

// ---------------------------------------------------------------------------
//  全 air 区块 payload（未装载区块的正确线缆形态）
//
//  **唯一实现**：直接复用 chunk_packet.cpp 的编码器（store == nullptr = 全 air）。
//  本文件不再保留任何手写的区块 payload 字节，杜绝"两份实现格式漂移"
//  （774 的 Heightmaps 已经从 NBT 改成 map 格式，旧的双实现正是真机阻塞原因）。
// ---------------------------------------------------------------------------
int mc_net_encode_empty_chunk_data(int cx, int cz, std::uint8_t* out, std::size_t cap,
                                   std::size_t* out_len) {
    return mc_net_encode_chunk_data(nullptr, cx, cz, out, cap, out_len);
}

// ---------------------------------------------------------------------------
//  光照接线：把 native/src/world/light.h 的逐区块真实光照接进 Chunk Data。
//
//  · 生命周期：发送循环在 acceptor.cpp 的连接线程里（本模块写域外，不能改它传参），
//    所以"复用同一个 mc_light_chunk*"只能是**线程局部**——同一连接线程的 25 个
//    区块共用一份 107 KB 的内部缓冲（26 段 × sky/block × 2048B），线程退出时
//    destroy。绝不每区块 create/destroy 107 KB。
//  · 数据来源：未受实时变更影响、标记为完整且光照有效的原版存档可直接供包。
//    原版光照可稀疏保存，未提供的区段由客户端依照协议处理。其他情况从 store 重算。
//  · 无数据（引擎 saying "没有光照数据" / 读+算都失败）-> 引擎保持"无数据"，
//    编码器自动走旧路径（sky 全 15 + block 空），字节与接线前一致。
// ---------------------------------------------------------------------------
namespace {

struct LightScratch {
    LightScratch() : lc(mc_light_create()) {}
    ~LightScratch() { mc_light_destroy(lc); }
    LightScratch(const LightScratch&) = delete;
    LightScratch& operator=(const LightScratch&) = delete;
    mc_light_chunk* lc;
};

mc_light_chunk* thread_light_chunk() {
    static thread_local LightScratch scratch;
    return scratch.lc;
}

// 光照来源统计（进程级累计、原子；只用于诊断/验收与"只记一次"的日志）。
std::atomic<std::uint64_t> g_light_from_save{0};
std::atomic<std::uint64_t> g_light_computed{0};
std::atomic<std::uint64_t> g_light_absent{0};
std::atomic<std::uint64_t> g_light_compute_failed{0};
std::atomic<bool> g_light_fallback_logged{false};

// Once live light has changed, the region's saved light is no longer a safe
// baseline for a new 0x2C. Track these coordinates independently of the LRU.
struct LiveLightChunks {
    std::mutex mutex;
    const mc_chunk_store* store = nullptr;
    std::unordered_set<std::uint64_t> chunks;
    bool all = false;
};

LiveLightChunks& live_light_chunks() {
    static LiveLightChunks live;
    return live;
}

std::uint64_t light_chunk_key(int cx, int cz) noexcept {
    return (static_cast<std::uint64_t>(static_cast<std::uint32_t>(cx)) << 32) |
           static_cast<std::uint32_t>(cz);
}

bool use_saved_chunk_light(const mc_chunk_store* store, int cx, int cz) {
    auto& live = live_light_chunks();
    std::lock_guard<std::mutex> guard(live.mutex);
    return live.store != store || (!live.all && live.chunks.count(light_chunk_key(cx, cz)) == 0);
}

// 给一个区块准备真实光照；返回后 lc 的状态直接决定编码器走新路径还是旧路径。
// 注意：mc_light_load_region / mc_light_compute 自身会把 lc 清成"无数据"再填，
// 失败时 lc 保持"无数据"（= 触发旧路径，绝不把失败说成全黑）。
void prepare_chunk_light(mc_light_chunk* lc, mc_chunk_store* store, int cx, int cz,
                         bool allow_saved) {
    if (lc == nullptr) {
        g_light_absent.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    int load_rc = MC_LIGHT_ERR_NO_CHUNK;
    if (store != nullptr && allow_saved && mc::metadata::has_saved_record(store, cx, cz)) {
        const char* dir = mc_store_source_dir(store); // 未装载返回 ""（绝不 NULL）
        if (dir != nullptr && dir[0] != '\0') {
            load_rc = mc_light_load_region(lc, dir, cx, cz);
        }
    }
    if (load_rc == MC_LIGHT_OK && mc_light_saved_authoritative(lc) != 0 &&
        use_saved_chunk_light(store, cx, cz)) {
        g_light_from_save.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    if (store != nullptr && mc_light_compute(lc, store, cx, cz) == MC_LIGHT_OK) {
        g_light_computed.fetch_add(1, std::memory_order_relaxed);
        // "记一次统计"：只在进程内第一次回退时打一行，绝不每区块刷屏。
        if (!g_light_fallback_logged.exchange(true, std::memory_order_relaxed)) {
            std::fprintf(stderr,
                         "[play] light: recomputing chunk (%d,%d) without authoritative saved light "
                         "(load_rc=%d); using mc_light_compute "
                         "(aggregate via play_chunk_light_stats)\n",
                         cx, cz, load_rc);
        }
        return;
    }
    g_light_compute_failed.fetch_add(1, std::memory_order_relaxed);
}

} // namespace

// ---------------------------------------------------------------------------
//  Chunk Data（0x2C）完整帧：先按需装载存档区块；缺失坐标才发全 air
// ---------------------------------------------------------------------------
bool append_play_chunk_data(WriteBuffer& out, mc_chunk_store* store, int cx, int cz,
                            std::vector<std::uint8_t>& scratch, bool* loaded,
                            std::string& err, ChunkEncodeProfile* timing, bool cache_light) {
    using Clock = std::chrono::steady_clock;
    auto start = timing ? Clock::now() : Clock::time_point{};
    const auto elapsed = [&] {
        const auto end = Clock::now();
        const auto ns = std::chrono::duration_cast<std::chrono::nanoseconds>(end - start);
        start = end;
        return static_cast<std::uint64_t>(ns.count());
    };
    if (loaded != nullptr) {
        *loaded = false;
    }
    if (scratch.size() < kPlayChunkPayloadMaxBytes) {
        scratch.resize(kPlayChunkPayloadMaxBytes);
    }

    char load_error[256];
    const int load_rc = mc_store_load_chunk(store, cx, cz, load_error, sizeof(load_error));
    if (load_rc == MC_STORE_CHUNK_ERROR) {
        err = "play: chunk (" + std::to_string(cx) + "," + std::to_string(cz) +
              ") load failed: " + load_error;
        return false;
    }
    if (timing) timing->load_ns += elapsed();
    const bool stored = load_rc == MC_STORE_CHUNK_LOADED;
    // B2：维度布局由 store 的 dimension 决定（nether/end = 16 段 / 无天空光）。
    int dimension = store != nullptr ? mc_store_dimension(store) : 0;
    if (dimension < 0 || dimension > 2) dimension = 0;
    mc_light_chunk* light = nullptr;
    bool reused_light = false;
    if (stored) {
        light = thread_light_chunk(); // 连接线程内复用，不每区块分配
        const bool allow_saved = dimension == 0 && use_saved_chunk_light(store, cx, cz);
        if (light && !cache_light) {
            prepare_chunk_light(light, store, cx, cz, allow_saved);
        } else if (light) {
            reused_light = mc::lighting::packet_cache(store).prepare(
                light, store, cx, cz, allow_saved, &prepare_chunk_light);
            if (reused_light && mc_light_saved_authoritative(light) &&
                !use_saved_chunk_light(store, cx, cz)) {
                // A live edit was published while waiting for the builder.
                reused_light = false;
                prepare_chunk_light(light, store, cx, cz, false);
            } else if (reused_light) {
                auto& count = mc_light_saved_authoritative(light)
                                  ? g_light_from_save : g_light_computed;
                count.fetch_add(1, std::memory_order_relaxed);
            }
        } else {
            g_light_absent.fetch_add(1, std::memory_order_relaxed);
        }
    } else if (!stored) {
        g_light_absent.fetch_add(1, std::memory_order_relaxed);
    }

    std::size_t payload_len = 0;
    if (timing) {
        timing->light_ns += elapsed();
        if (reused_light) ++timing->reused_light;
        else if (light && (mc_light_flags(light) & MC_LIGHT_COMPUTED)) ++timing->computed;
    }
    const int rc = stored || dimension == 0
        ? mc_net_encode_chunk_data_light(stored ? store : nullptr, light, cx, cz,
                                         scratch.data(), scratch.size(), &payload_len)
        : mc_net_encode_chunk_data_dim(stored ? store : nullptr, cx, cz, dimension,
                                       scratch.data(), scratch.size(), &payload_len);
    if (rc != MC_CHUNK_ENCODE_OK) {
        // 已装载区块编码失败（stateId 越界/缓冲不足/内部错误）绝不能静默降级成
        // 空区块——那会把真实数据"假造"成 air。直接报错让调用方断开。
        err = "play: chunk (" + std::to_string(cx) + "," + std::to_string(cz) +
              ") encode failed (rc=" + std::to_string(rc) + ")";
        return false;
    }
    packet_append(out, kPlayClientboundChunkData, scratch.data(), payload_len);
    if (timing) timing->payload_ns += elapsed();
    if (loaded != nullptr) {
        // A saved chunk can be all air and still counts as loaded.
        *loaded = stored;
    }
    return true;
}

PlayChunkLightStats play_chunk_light_stats() noexcept {
    PlayChunkLightStats out{};
    out.chunks_light_from_save =
        g_light_from_save.load(std::memory_order_relaxed);
    out.chunks_light_computed =
        g_light_computed.load(std::memory_order_relaxed);
    out.chunks_light_absent = g_light_absent.load(std::memory_order_relaxed);
    out.chunks_light_compute_failed =
        g_light_compute_failed.load(std::memory_order_relaxed);
    return out;
}

// ===========================================================================
//  PLAY 基础交互包：KeepAlive / Chunk Batch / Set Time / Ping / Client Info
//
//  全部 ID 与 payload 布局来自 paper-1.21.11.jar 的实测 dump + javap -c：
//    0x2B keep_alive(i64) / 0x0B chunk_batch_finished(VarInt) / 0x0C start(空)
//    0x6F set_time(i64,i64,bool) / 0x3C pong_response(i64)
//    0x1B serverbound keep_alive(i64) / 0x25 ping_request(i64)
//    0x0D client_information(9 字段，见文件头)
// ===========================================================================

// ---------------------------------------------------------------------------
//  KeepAlive：非阻塞定时状态机
// ---------------------------------------------------------------------------
namespace {

std::string keep_alive_ids_text(const std::vector<PlayKeepAlivePending>& pending) {
    std::string text;
    for (std::size_t i = 0; i < pending.size(); ++i) {
        if (i != 0) {
            text += ",";
        }
        text += std::to_string(pending[i].id);
    }
    return text;
}

}  // namespace

void play_keep_alive_start(PlayKeepAlive& state,
                           std::chrono::steady_clock::time_point now) {
    // 把下一次发送时刻设为"立刻"：连接线程下一次循环（≤200 ms）就会发出第一个。
    state.next_send_at = now;
}

PlayKeepAliveAction play_keep_alive_tick(PlayKeepAlive& state,
                                         std::chrono::steady_clock::time_point now,
                                         std::int64_t& out_id, std::string& why) {
    if (state.next_send_at == std::chrono::steady_clock::time_point{}) {
        return PlayKeepAliveAction::idle;  // 未启动（还没进入 PLAY）
    }
    if (now < state.next_send_at) {
        return PlayKeepAliveAction::idle;
    }
    // 到点：若此前的 KeepAlive 已经有 kPlayKeepAliveMaxOutstanding 个没回，
    // 说明"连续 N 次未响应"，断开（不再发新包，避免无限堆积）。
    if (state.outstanding.size() >= kPlayKeepAliveMaxOutstanding) {
        why = "keepalive timeout: " +
              std::to_string(state.outstanding.size()) +
              " consecutive unanswered keepalives (oldest id=" +
              std::to_string(state.outstanding.front().id) + ", newest id=" +
              std::to_string(state.outstanding.back().id) + ")";
        return PlayKeepAliveAction::timed_out;
    }
    out_id = state.next_id;
    ++state.next_id;
    state.outstanding.push_back(PlayKeepAlivePending{out_id, now});
    state.next_send_at = now + kPlayKeepAliveInterval;
    ++state.sent_total;
    return PlayKeepAliveAction::send;
}

bool play_keep_alive_on_response(PlayKeepAlive& state, std::int64_t id,
                                 std::chrono::steady_clock::time_point now,
                                 std::int64_t* out_latency_ms, std::string& why) {
    // fix-recv-more（B9，判据 4）：**宽容策略**。
    //   旧实现：找不到 id 立即 return false → 调用方断连（连"迟到/重复/乱序"都杀）。
    //   新实现：命中任意待应答项都接受；乱序只移除该条（不移更旧项，更旧的可能还在路上）；
    //           完全无匹配只记账，累计到 kPlayKeepAliveMaxUnmatched 才判协议错误。
    //   真正的 dead-client 仍由 play_keep_alive_tick 的连续未应答上限断开。
    std::size_t match = state.outstanding.size();
    for (std::size_t i = 0; i < state.outstanding.size(); ++i) {
        if (state.outstanding[i].id == id) {
            match = i;
            break;
        }
    }
    if (match < state.outstanding.size()) {
        if (out_latency_ms != nullptr) {
            *out_latency_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                                  now - state.outstanding[match].sent_at)
                                  .count();
        }
        const bool out_of_order = (match != 0U);
        if (out_of_order) {
            // 乱序：只删命中的这一条（队首及更旧项保持，等它们自己的应答）。
            state.outstanding.erase(
                state.outstanding.begin() + static_cast<std::ptrdiff_t>(match));
            ++state.out_of_order_total;
            why = "keepalive out-of-order id=" + std::to_string(id) +
                  " pending={ " + keep_alive_ids_text(state.outstanding) +
                  " } (tolerated: connection kept, only that entry removed)";
        } else {
            // 按序：把该项与更旧的待应答项一并清掉（更旧的不可能再来了）。
            state.outstanding.erase(
                state.outstanding.begin(),
                state.outstanding.begin() + static_cast<std::ptrdiff_t>(match + 1));
        }
        ++state.answered_total;
        return true;
    }
    // 完全无匹配：容忍（迟到/重复/伪造的 id 都不该杀连接），只累计。
    ++state.unmatched_total;
    why = "keepalive id unmatched: response id=" + std::to_string(id) +
          " pending={ " + keep_alive_ids_text(state.outstanding) + " } (tolerated " +
          std::to_string(state.unmatched_total) + "/" +
          std::to_string(kPlayKeepAliveMaxUnmatched) + "; disconnect only past the limit)";
    if (state.unmatched_total >= kPlayKeepAliveMaxUnmatched) {
        why = "keepalive unmatched responses exceeded tolerance: " +
              std::to_string(state.unmatched_total) + " >= " +
              std::to_string(kPlayKeepAliveMaxUnmatched) +
              " (no response id ever matched a pending keepalive; last id=" +
              std::to_string(id) + ")";
        return false;
    }
    return true;
}

void append_play_keep_alive(WriteBuffer& out, std::int64_t id) {
    WriteBuffer payload;
    payload.append_i64(id);
    packet_append(out, kPlayClientboundKeepAlive, payload.data(), payload.size());
}

bool parse_play_keep_alive(const PacketView& packet, std::int64_t& out_id,
                           std::string& why) {
    if (packet.length != 8) {
        why = "play: invalid Serverbound KeepAlive payload length " +
              std::to_string(packet.length) + " (want 8)";
        return false;
    }
    Reader reader(packet.payload, packet.length);
    if (reader.read_i64(out_id) != CodecError::none || !reader.empty()) {
        why = "play: invalid Serverbound KeepAlive payload";
        return false;
    }
    return true;
}

// ---------------------------------------------------------------------------
//  Chunk Batch（0x0C / 0x0B）
// ---------------------------------------------------------------------------
void append_play_chunk_batch_start(WriteBuffer& out) {
    packet_append(out, kPlayClientboundChunkBatchStart, nullptr, 0);
}

void append_play_chunk_batch_finished(WriteBuffer& out, std::int32_t batch_size) {
    WriteBuffer payload;
    // 协议要求 batch size 是非负 VarInt；负数（不应出现）按 0 发，保证线缆合法。
    payload.append_varint(batch_size >= 0 ? batch_size : 0);
    packet_append(out, kPlayClientboundChunkBatchFinished, payload.data(), payload.size());
}

// ---------------------------------------------------------------------------
//  Set Time（0x6F，774 = 3 字段）
// ---------------------------------------------------------------------------
void append_play_set_time(WriteBuffer& out, std::int64_t game_time,
                          std::int64_t day_time, bool tick_day_time) {
    WriteBuffer payload;
    payload.append_i64(game_time);
    payload.append_i64(day_time);
    payload.append_u8(tick_day_time ? 1U : 0U);
    packet_append(out, kPlayClientboundSetTime, payload.data(), payload.size());
}

// 世界时间快照 → Set Time 帧。两个 i64 都按快照原值发送（vanilla 不归一化）：
// field1 = 原版 gameTime；field2 = **总 dayTime**（Bukkit getFullTime / 日计数·月相）。
// tick_day_time 跟随 doDaylightCycle。
void append_play_set_time_snapshot(WriteBuffer& out, const PlayWorldSnapshot& snapshot) {
    append_play_set_time(out, snapshot.game_time, snapshot.day_time, snapshot.daylight_cycle);
}

std::int64_t resolve_play_world_time() noexcept {
    const char* text = std::getenv("MC_WORLD_TIME");
    if (text == nullptr || *text == '\0') {
        return kPlayDefaultWorldTime;
    }
    char* end = nullptr;
    const long long value = std::strtoll(text, &end, 10);
    if (end == text || end == nullptr || *end != '\0' || value < 0) {
        return kPlayDefaultWorldTime;
    }
    constexpr long long kDayLength = 24000;
    return static_cast<std::int64_t>(value % kDayLength);
}

// 游戏模式：MCCHAJIAN_GAMEMODE 覆盖，默认 1(creative)。
//
// **P0 修复（gamemode= 静默失效）**：server.properties 的 gamemode= 由 serverprops
// 规范化成名字（survival|creative|adventure|spectator，见 serverprops.cpp），
// main.cpp 把该名字原样写进 MCCHAJIAN_GAMEMODE；旧实现只 strtol 数字 ⇒ 名字永远
// 解析失败、静默回退默认 creative（配置写了 survival 进服仍是创造）。
//
// 值域（名字→数字映射**从 jar 反汇编取得**，不是猜）：
//   `javap -p -c net.minecraft.world.level.GameType` 的 <clinit>：
//     SURVIVAL("survival") id=0 / CREATIVE("creative") id=1 /
//     ADVENTURE("adventure") id=2 / SPECTATOR("spectator") id=3
//   · 名字：大小写不敏感（与 serverprops 的规范化口径一致，手工 env 大写也接受）；
//   · 数字：旧写法 0..3 继续支持（向后兼容）。
// 非法值：**明确写 stderr** 后回退默认（不静默、不猜）。server.properties 的非法值
// 在启动期已由 serverprops 拒绝启动，这里覆盖的是手工 env / 旧脚本越界的情况。
std::int32_t resolve_play_gamemode() noexcept {
    const char* text = std::getenv("MCCHAJIAN_GAMEMODE");
    if (text == nullptr || *text == '\0') {
        return kPlayDefaultGamemode;
    }
    // 去首尾 ASCII 空白（手工 env 可能带空格；server.properties 已由 serverprops 裁好）。
    while (*text == ' ' || *text == '\t' || *text == '\r' || *text == '\n') {
        ++text;
    }
    std::string_view token(text);
    while (!token.empty() && (token.back() == ' ' || token.back() == '\t' ||
                              token.back() == '\r' || token.back() == '\n')) {
        token.remove_suffix(1);
    }
    // 旧数字写法 0..3（只认单个十进制数字，与旧行为逐字一致）。
    if (token.size() == 1U && token[0] >= '0' && token[0] <= '3') {
        return static_cast<std::int32_t>(token[0] - '0');
    }
    // 名字写法（大小写不敏感）：映射结果与 GameType.getId() 一致。
    struct GamemodeName {
        const char* name;
        std::int32_t id;
    };
    static constexpr GamemodeName kNames[] = {
        {"survival", 0},   // GameType.SURVIVAL
        {"creative", 1},   // GameType.CREATIVE
        {"adventure", 2},  // GameType.ADVENTURE
        {"spectator", 3},  // GameType.SPECTATOR
    };
    for (const GamemodeName& entry : kNames) {
        const std::size_t entry_len = std::strlen(entry.name);
        if (token.size() != entry_len) {
            continue;
        }
        bool equal = true;
        for (std::size_t i = 0; i < entry_len; ++i) {
            char c = token[i];
            if (c >= 'A' && c <= 'Z') {
                c = static_cast<char>(c - 'A' + 'a');
            }
            if (c != entry.name[i]) {
                equal = false;
                break;
            }
        }
        if (equal) {
            return entry.id;
        }
    }
    std::fprintf(stderr,
                 "[net] MCCHAJIAN_GAMEMODE=\"%.48s\" is invalid (expected "
                 "survival|creative|adventure|spectator or 0..3); fallback to default "
                 "%d (creative) — value NOT silently ignored\n",
                 text, kPlayDefaultGamemode);
    return kPlayDefaultGamemode;
}

// ---------------------------------------------------------------------------
//  Ping（serverbound 0x25 -> clientbound 0x3C）
// ---------------------------------------------------------------------------
bool parse_play_ping_request(const PacketView& packet, std::int64_t& out_time,
                             std::string& why) {
    if (packet.length != 8) {
        why = "play: invalid Ping Request payload length " +
              std::to_string(packet.length) + " (want 8)";
        return false;
    }
    Reader reader(packet.payload, packet.length);
    if (reader.read_i64(out_time) != CodecError::none || !reader.empty()) {
        why = "play: invalid Ping Request payload";
        return false;
    }
    return true;
}

void append_play_pong_response(WriteBuffer& out, std::int64_t time) {
    WriteBuffer payload;
    payload.append_i64(time);
    packet_append(out, kPlayClientboundPongResponse, payload.data(), payload.size());
}

// ---------------------------------------------------------------------------
//  Client Information（0x0D）
//
//  javap -c net.minecraft.server.level.ClientInformation#write 实测顺序：
//    writeUtf(locale) / writeByte(viewDistance) / writeEnum(chatVisibility)
//    / writeBoolean(chatColors) / writeByte(skinParts) / writeEnum(mainHand)
//    / writeBoolean(textFiltering) / writeBoolean(allowsListing)
//    / writeEnum(particleStatus)
//  writeEnum = VarInt ordinal；readEnum 对越界 ordinal 会抛协议错误，这里同样拒绝。
// ---------------------------------------------------------------------------
bool parse_play_client_information(const PacketView& packet, PlayClientInformation& out,
                                   std::string& why) {
    Reader reader(packet.payload, packet.length);
    PlayClientInformation info;
    // 客户端构造时 readUtf(16)，UTF-8 最多 4 字节/字符 → 64 字节足够。
    if (reader.read_string(info.locale, 64) != CodecError::none) {
        why = "play: invalid Client Information locale string";
        return false;
    }
    std::uint8_t raw_u8 = 0;
    if (reader.read_u8(raw_u8) != CodecError::none) {
        why = "play: invalid Client Information view distance";
        return false;
    }
    info.view_distance = static_cast<std::int32_t>(raw_u8);

    if (reader.read_varint(info.chat_visibility) != CodecError::none ||
        info.chat_visibility < 0 || info.chat_visibility > 2) {
        why = "play: invalid Client Information chat visibility";
        return false;
    }
    if (reader.read_u8(raw_u8) != CodecError::none) {
        why = "play: invalid Client Information chat colors";
        return false;
    }
    info.chat_colors = raw_u8 != 0;
    if (reader.read_u8(raw_u8) != CodecError::none) {
        why = "play: invalid Client Information skin parts";
        return false;
    }
    info.skin_parts = static_cast<std::int32_t>(raw_u8);
    if (reader.read_varint(info.main_hand) != CodecError::none || info.main_hand < 0 ||
        info.main_hand > 1) {
        why = "play: invalid Client Information main hand";
        return false;
    }
    if (reader.read_u8(raw_u8) != CodecError::none) {
        why = "play: invalid Client Information text filtering flag";
        return false;
    }
    info.text_filtering_enabled = raw_u8 != 0;
    if (reader.read_u8(raw_u8) != CodecError::none) {
        why = "play: invalid Client Information allows listing flag";
        return false;
    }
    info.allows_listing = raw_u8 != 0;
    if (reader.read_varint(info.particle_status) != CodecError::none ||
        info.particle_status < 0 || info.particle_status > 2) {
        why = "play: invalid Client Information particle status";
        return false;
    }
    if (!reader.empty()) {
        why = "play: Client Information has " + std::to_string(reader.remaining()) +
              " trailing byte(s)";
        return false;
    }
    out = std::move(info);
    return true;
}

// Serverbound Lock Difficulty(0x1C)：payload 必须恰好 1 字节 bool。
// 与 PacketView 的其余解析同一口径：长度/结构非法 = 协议错误（调用方断开连接），
// 合法包才写入世界级 locked 状态并广播 Change Difficulty(0x0A)。
bool parse_play_lock_difficulty(const PacketView& packet, bool& out_locked,
                                std::string& why) {
    if (packet.length != 1) {
        why = "play: invalid Lock Difficulty payload length " +
              std::to_string(packet.length) + " (want 1)";
        return false;
    }
    Reader reader(packet.payload, packet.length);
    std::uint8_t raw = 0;
    if (reader.read_u8(raw) != CodecError::none || !reader.empty()) {
        why = "play: invalid Lock Difficulty payload";
        return false;
    }
    out_locked = raw != 0;
    return true;
}

// ===========================================================================
//  N4：玩家移动解析 / 校验
//
//  线缆布局（774，javap -c 实测）：
//    move_player_pos(0x1D)        f64 x + f64 y + f64 z + u8 flags          = 25B
//    move_player_pos_rot(0x1E)    f64 x + f64 y + f64 z + f32 yRot + f32 xRot
//                                 + u8 flags                                 = 33B
//    move_player_rot(0x1F)        f32 yRot + f32 xRot + u8 flags            =  9B
//    move_player_status_only(0x20) u8 flags                                 =  1B
//  flags bit0 = onGround、bit1 = horizontalCollision。
// ===========================================================================
namespace {

constexpr std::size_t kMovePlayerPosBytes = 3 * 8 + 1;         // 25
constexpr std::size_t kMovePlayerPosRotBytes = 3 * 8 + 2 * 4 + 1;  // 33
constexpr std::size_t kMovePlayerRotBytes = 2 * 4 + 1;         // 9
constexpr std::size_t kMovePlayerStatusOnlyBytes = 1;          // 1

std::string move_payload_length_error(const PacketView& packet, std::size_t want) {
    return "play: invalid Move Player packet id=" + std::to_string(packet.id) +
           " payload length " + std::to_string(packet.length) + " (want " +
           std::to_string(want) + ")";
}

}  // namespace

PlayPosition make_play_position(const PlaySession& session) noexcept {
    PlayPosition position;
    position.x = session.start_x;
    position.y = session.start_y;
    position.z = session.start_z;
    position.yaw = session.start_yaw;
    position.pitch = session.start_pitch;
    position.on_ground = false;
    return position;
}

bool parse_play_move_player(const PacketView& packet, PlayMovePacket& out, std::string& why) {
    out = PlayMovePacket{};
    std::size_t want = 0;
    switch (packet.id) {
        case kPlayServerboundMovePlayerPos:
            out.has_position = true;
            want = kMovePlayerPosBytes;
            break;
        case kPlayServerboundMovePlayerPosRot:
            out.has_position = true;
            out.has_rotation = true;
            want = kMovePlayerPosRotBytes;
            break;
        case kPlayServerboundMovePlayerRot:
            out.has_rotation = true;
            want = kMovePlayerRotBytes;
            break;
        case kPlayServerboundMovePlayerStatusOnly:
            want = kMovePlayerStatusOnlyBytes;
            break;
        default:
            why = "play: unexpected move packet id " + std::to_string(packet.id);
            return false;
    }
    if (packet.length != want) {
        why = move_payload_length_error(packet, want);
        return false;
    }

    Reader reader(packet.payload, packet.length);
    if (out.has_position &&
        (!read_f64_be(reader, out.x) || !read_f64_be(reader, out.y) ||
         !read_f64_be(reader, out.z))) {
        why = "play: truncated Move Player position fields";
        return false;
    }
    if (out.has_rotation &&
        (!read_f32_be(reader, out.yaw) || !read_f32_be(reader, out.pitch))) {
        why = "play: truncated Move Player rotation fields";
        return false;
    }
    std::uint8_t flags = 0;
    if (reader.read_u8(flags) != CodecError::none) {
        why = "play: truncated Move Player flags";
        return false;
    }
    out.on_ground = (flags & 0x01U) != 0;
    out.horizontal_collision = (flags & 0x02U) != 0;
    if (!reader.empty()) {
        // 精确长度已校验，理论不可达；仍然显式拒绝而不是静默吞字节。
        why = "play: Move Player payload has " + std::to_string(reader.remaining()) +
              " trailing byte(s)";
        return false;
    }
    return true;
}

PlayMoveResult play_apply_move_player(PlayPosition& position, const PlayMovePacket& move) {
    PlayMoveResult result;  // 默认 rejected
    PlayPosition next = position;

    if (move.has_position) {
        if (!std::isfinite(move.x) || !std::isfinite(move.y) || !std::isfinite(move.z)) {
            result.reason = "non-finite position (NaN/Inf)";
            return result;
        }
        if (std::fabs(move.x) > kPlayMaxAbsHorizontal ||
            std::fabs(move.z) > kPlayMaxAbsHorizontal ||
            std::fabs(move.y) > kPlayMaxAbsVertical) {
            result.reason = "position out of world bounds (|x|,|z|<=" +
                            std::to_string(static_cast<long long>(kPlayMaxAbsHorizontal)) +
                            ", |y|<=" +
                            std::to_string(static_cast<long long>(kPlayMaxAbsVertical)) + ")";
            return result;
        }
        next.x = move.x;
        next.y = move.y;
        next.z = move.z;
    }
    if (move.has_rotation) {
        if (!std::isfinite(move.yaw) || !std::isfinite(move.pitch)) {
            result.reason = "non-finite rotation (NaN/Inf)";
            return result;
        }
        next.yaw = move.yaw;
        next.pitch = move.pitch;
    }
    next.on_ground = move.on_ground;

    if (move.has_position) {
        const double dx = next.x - position.x;
        const double dy = next.y - position.y;
        const double dz = next.z - position.z;
        result.step = std::sqrt(dx * dx + dy * dy + dz * dz);
        if (!std::isfinite(result.step) ||
            result.step > kPlayMaxMoveDistancePerPacket) {
            result.reason = "displacement " + std::to_string(result.step) +
                            " exceeds per-packet limit " +
                            std::to_string(kPlayMaxMoveDistancePerPacket);
            return result;
        }
    }

    position = next;
    result.status = PlayMoveStatus::accepted;
    return result;
}

// ===========================================================================
//  N4：动态区块视图（增量）
// ===========================================================================

std::uint64_t play_chunk_key(int cx, int cz) noexcept {
    return (static_cast<std::uint64_t>(static_cast<std::uint32_t>(cx)) << 32U) |
           static_cast<std::uint64_t>(static_cast<std::uint32_t>(cz));
}

std::int32_t play_clamp_view_distance(std::int32_t requested) noexcept {
    if (requested < kPlayMinViewDistance) {
        return kPlayMinViewDistance;
    }
    if (requested > kPlayMaxViewDistance) {
        return kPlayMaxViewDistance;
    }
    return requested;
}

// 服务端权威上界：客户端的 `settings`(0x0D) 请求只能逼近、不能越过服务端
// server.properties 的 view-distance 派生值（Paper/moonrise getSendViewDistance
// 实测公式；run7 paper 在 view-distance=4 下收到 settings(viewDistance=10) 后
// **不发**第二个 0x5D、保持 5d 04、不补发任何区块）。
std::int32_t play_clamp_view_distance(std::int32_t requested,
                                      std::int32_t server_view_distance) noexcept {
    const std::int32_t server = play_clamp_view_distance(server_view_distance);
    const std::int32_t client = play_clamp_view_distance(requested);
    return client < server ? client : server;
}

std::vector<std::pair<int, int>> play_chunk_view_coordinates(
    int cx, int cz, std::int32_t view_distance) {
    const int radius = play_clamp_view_distance(view_distance);
    const int extent = radius + 1;
    std::vector<std::pair<int, int>> coordinates;
    coordinates.reserve((2 * extent + 1) * (2 * extent + 1));
    // ChunkTrackingView.Positioned uses contains(x, z) with the send margin of 2.
    const PlayChunkScope scope{0, 0, radius};
    for (int dz = -extent; dz <= extent; ++dz) {
        for (int dx = -extent; dx <= extent; ++dx) {
            if (scope.contains(dx, dz)) {
                coordinates.emplace_back(cx + dx, cz + dz);
            }
        }
    }
    return coordinates;
}

void play_chunk_view_reset(PlayChunkView& view, int cx, int cz,
                           std::int32_t view_distance) {
    view.center_cx = cx;
    view.center_cz = cz;
    view.view_distance = play_clamp_view_distance(view_distance);
    view.sent.clear();
    for (const auto& [x, z] : play_chunk_view_coordinates(cx, cz, view.view_distance)) {
        view.sent.insert(play_chunk_key(x, z));
    }
}

void play_chunk_view_update(PlayChunkView& view, int cx, int cz,
                            std::int32_t view_distance, PlayChunkDelta& delta) {
    delta = PlayChunkDelta{};
    const std::int32_t radius = play_clamp_view_distance(view_distance);
    delta.center_changed = (cx != view.center_cx || cz != view.center_cz);
    const bool distance_changed = (radius != view.view_distance);
    if (!delta.center_changed && !distance_changed) {
        return;  // 没有变化：一个包都不发（增量的核心）
    }

    std::set<std::uint64_t> next_sent;
    for (const auto& [x, z] : play_chunk_view_coordinates(cx, cz, radius)) {
        const std::uint64_t key = play_chunk_key(x, z);
        next_sent.insert(key);
        if (view.sent.find(key) == view.sent.end()) {
            delta.added.emplace_back(x, z);
        }
    }
    for (const std::uint64_t key : view.sent) {
        if (next_sent.find(key) == next_sent.end()) {
            const int old_cx = static_cast<int>(static_cast<std::int32_t>(key >> 32U));
            const int old_cz =
                static_cast<int>(static_cast<std::int32_t>(key & 0xFFFFFFFFULL));
            delta.removed.emplace_back(old_cx, old_cz);
        }
    }

    view.sent.swap(next_sent);
    view.center_cx = cx;
    view.center_cz = cz;
    view.view_distance = radius;
}

// ===========================================================================
//  N4：包编码（动态区块 / 位置同步 / 玩家可见性）
// ===========================================================================

void append_play_set_center_chunk_coords(WriteBuffer& out, int cx, int cz) {
    WriteBuffer payload;
    payload.append_varint(cx);
    payload.append_varint(cz);
    packet_append(out, kPlayClientboundSetCenterChunk, payload.data(), payload.size());
}

void append_play_set_chunk_cache_radius(WriteBuffer& out, std::int32_t radius) {
    // 774 实测：ClientboundSetChunkCacheRadiusPacket.write -> writeVarInt(radius)。
    WriteBuffer payload;
    payload.append_varint(radius >= 0 ? radius : 0);
    packet_append(out, kPlayClientboundSetChunkCacheRadius, payload.data(), payload.size());
}

void append_play_forget_level_chunk(WriteBuffer& out, int cx, int cz) {
    // 774 的 writeChunkPos = writeLong(ChunkPos.toLong())：
    //   longKey = (x & 0xFFFFFFFF) | ((z & 0xFFFFFFFF) << 32)
    // 与旧协议（两个 VarInt）不同，**不能**按直觉写两个 VarInt。
    const std::uint64_t key =
        static_cast<std::uint64_t>(static_cast<std::uint32_t>(cx)) |
        (static_cast<std::uint64_t>(static_cast<std::uint32_t>(cz)) << 32U);
    WriteBuffer payload;
    payload.append_i64(static_cast<std::int64_t>(key));
    packet_append(out, kPlayClientboundForgetLevelChunk, payload.data(), payload.size());
}

void append_play_teleport_entity(WriteBuffer& out, std::int32_t entity_id,
                                 const PlayPosition& position) {
    WriteBuffer payload;
    payload.append_varint(entity_id);
    append_f64_be(payload, position.x);       // Vec3 position
    append_f64_be(payload, position.y);
    append_f64_be(payload, position.z);
    append_f64_be(payload, 0.0);              // Vec3 deltaMovement（不伪造速度）
    append_f64_be(payload, 0.0);
    append_f64_be(payload, 0.0);
    append_f32_be(payload, position.yaw);
    append_f32_be(payload, position.pitch);
    payload.append_i32(0);                    // Relative 位图 = 0：绝对坐标
    payload.append_u8(position.on_ground ? 1U : 0U);
    packet_append(out, kPlayClientboundTeleportEntity, payload.data(), payload.size());
}

void append_play_remove_entities(WriteBuffer& out, const std::int32_t* entity_ids,
                                 std::size_t count) {
    if (entity_ids == nullptr || count == 0) {
        return;  // 没有实体就不发包（空 Remove Entities 无意义）
    }
    WriteBuffer payload;
    payload.append_varint(static_cast<std::int32_t>(count));
    for (std::size_t i = 0; i < count; ++i) {
        payload.append_varint(entity_ids[i]);
    }
    packet_append(out, kPlayClientboundRemoveEntities, payload.data(), payload.size());
}

void append_play_take_item_entity(WriteBuffer& out, std::int32_t item_entity_id,
                                  std::int32_t collector_entity_id, std::int32_t count) {
    WriteBuffer payload;
    payload.append_varint(item_entity_id);
    payload.append_varint(collector_entity_id);
    payload.append_varint(count);
    packet_append(out, kPlayClientboundTakeItemEntity, payload.data(), payload.size());
}

// ===========================================================================
//  实体追踪（0x33/0x34/0x36/0x51/0x23/0x63）—— 线缆依据见 play_state.h 注释。
//
//  play_vec_delta_encode 与 Paper 源码逐语义一致：
//    VecDeltaCodec.encode = Math.round(v * 4096.0)
//    （Java Math.round(double) = floor(x + 0.5)，C++ 用 floor 显式复刻，
//      **不是** std::llround —— 两者在 x.5 的负数上不同）。
//  朝向定点复用本文件既有的 play_pack_degrees（Mth.packDegrees，Java floor 语义）。
// ===========================================================================
std::int64_t play_vec_delta_encode(double value) noexcept {
    if (!std::isfinite(value)) {
        return 0;  // 非有限坐标绝不编码（调用方另有校验；这里兜底防 UB）
    }
    return static_cast<std::int64_t>(std::floor(value * kPlayVecDeltaSteps + 0.5));
}

void append_play_lp_vec3(WriteBuffer& out, double x, double y, double z) {
    // LpVec3.write（build/tmp/decompiled/net/minecraft/network/LpVec3.java）：
    //   sanitize: NaN -> 0.0，clamp 到 ±1.7179869183E10
    //   absMax < 3.051944088384301E-5 -> writeByte(0)
    //   否则 l = ceilLong(max)；flag = (l & 3) != l；
    //     l1 = flag ? (l & 3) | 4 : l
    //     l5 = l1 | pack(x/l)<<3 | pack(y/l)<<18 | pack(z/l)<<33
    //     writeByte(l5) writeByte(l5>>8) writeInt(l5>>16)；flag 时再 VarInt(l>>2)
    //   pack(u) = Math.round((u * 0.5 + 0.5) * 32766.0)
    constexpr double kLpMax = 1.7179869183E10;
    constexpr double kLpMin = 3.051944088384301E-5;
    constexpr double kLpQuantized = 32766.0;
    auto sanitize = [](double v) {
        if (!std::isfinite(v)) {
            return 0.0;
        }
        return std::clamp(v, -kLpMax, kLpMax);
    };
    const double sx = sanitize(x);
    const double sy = sanitize(y);
    const double sz = sanitize(z);
    const double max = std::max(std::fabs(sx), std::max(std::fabs(sy), std::fabs(sz)));
    if (max < kLpMin) {
        out.append_u8(0);  // Vec3.ZERO 的真实编码 = 单字节 0
        return;
    }
    // Mth.ceilLong：value > (long)value ? (long)value + 1 : (long)value
    const std::int64_t truncated = static_cast<std::int64_t>(max);
    const std::int64_t l = (max > static_cast<double>(truncated)) ? truncated + 1
                                                                   : truncated;
    const bool flag = (l & 3L) != l;
    const std::int64_t l1 = flag ? ((l & 3L) | 4L) : l;
    auto pack = [](double unpacked) {
        return static_cast<std::int64_t>(
            std::floor((unpacked * 0.5 + 0.5) * kLpQuantized + 0.5));  // Java Math.round
    };
    const std::int64_t l5 = l1 | (pack(sx / static_cast<double>(l)) << 3) |
                            (pack(sy / static_cast<double>(l)) << 18) |
                            (pack(sz / static_cast<double>(l)) << 33);
    out.append_u8(static_cast<std::uint8_t>(l5));
    out.append_u8(static_cast<std::uint8_t>(l5 >> 8));
    out.append_i32(static_cast<std::int32_t>(l5 >> 16));
    if (flag) {
        out.append_varint(static_cast<std::int32_t>(l >> 2));
    }
}

void append_play_rel_entity_move(WriteBuffer& out, std::int32_t entity_id,
                                 std::int16_t dx, std::int16_t dy, std::int16_t dz,
                                 bool on_ground) {
    if (entity_id <= 0) {
        return;  // 无有效实体：不发半包
    }
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_u16(static_cast<std::uint16_t>(dx));  // writeShort（大端补码）
    payload.append_u16(static_cast<std::uint16_t>(dy));
    payload.append_u16(static_cast<std::uint16_t>(dz));
    payload.append_u8(on_ground ? 1U : 0U);
    packet_append(out, kPlayClientboundRelEntityMove, payload.data(), payload.size());
}

void append_play_entity_move_look(WriteBuffer& out, std::int32_t entity_id,
                                  std::int16_t dx, std::int16_t dy, std::int16_t dz,
                                  std::int8_t yaw, std::int8_t pitch, bool on_ground) {
    if (entity_id <= 0) {
        return;
    }
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_u16(static_cast<std::uint16_t>(dx));
    payload.append_u16(static_cast<std::uint16_t>(dy));
    payload.append_u16(static_cast<std::uint16_t>(dz));
    payload.append_u8(static_cast<std::uint8_t>(yaw));
    payload.append_u8(static_cast<std::uint8_t>(pitch));
    payload.append_u8(on_ground ? 1U : 0U);
    packet_append(out, kPlayClientboundEntityMoveLook, payload.data(), payload.size());
}

void append_play_entity_look(WriteBuffer& out, std::int32_t entity_id, std::int8_t yaw,
                             std::int8_t pitch, bool on_ground) {
    if (entity_id <= 0) {
        return;
    }
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_u8(static_cast<std::uint8_t>(yaw));
    payload.append_u8(static_cast<std::uint8_t>(pitch));
    payload.append_u8(on_ground ? 1U : 0U);
    packet_append(out, kPlayClientboundEntityLook, payload.data(), payload.size());
}

void append_play_entity_head_rotation(WriteBuffer& out, std::int32_t entity_id,
                                      std::int8_t head_yaw) {
    if (entity_id <= 0) {
        return;
    }
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_u8(static_cast<std::uint8_t>(head_yaw));
    packet_append(out, kPlayClientboundEntityHeadRotation, payload.data(), payload.size());
}

void append_play_sync_entity_position(WriteBuffer& out, std::int32_t entity_id, double x,
                                      double y, double z, double dx, double dy, double dz,
                                      float yaw, float pitch, bool on_ground) {
    if (entity_id <= 0) {
        return;
    }
    WriteBuffer payload;
    payload.append_varint(entity_id);
    // PositionMoveRotation.STREAM_CODEC = Vec3(position) + Vec3(deltaMovement)
    //   + f32 yRot + f32 xRot（ServerEntity:193 / ClientboundEntityPositionSyncPacket）
    append_f64_be(payload, std::isfinite(x) ? x : 0.0);
    append_f64_be(payload, std::isfinite(y) ? y : 0.0);
    append_f64_be(payload, std::isfinite(z) ? z : 0.0);
    append_f64_be(payload, std::isfinite(dx) ? dx : 0.0);
    append_f64_be(payload, std::isfinite(dy) ? dy : 0.0);
    append_f64_be(payload, std::isfinite(dz) ? dz : 0.0);
    append_f32_be(payload, std::isfinite(yaw) ? yaw : 0.0F);
    append_f32_be(payload, std::isfinite(pitch) ? pitch : 0.0F);
    payload.append_u8(on_ground ? 1U : 0U);
    packet_append(out, kPlayClientboundSyncEntityPosition, payload.data(), payload.size());
}

void append_play_entity_velocity(WriteBuffer& out, std::int32_t entity_id, double dx,
                                 double dy, double dz) {
    if (entity_id <= 0) {
        return;
    }
    WriteBuffer payload;
    payload.append_varint(entity_id);
    append_play_lp_vec3(payload, dx, dy, dz);
    packet_append(out, kPlayClientboundEntityVelocity, payload.data(), payload.size());
}

// Set Entity Data（0x61）：ItemEntity.DATA_ITEM（线缆依据见 play_state.h 注释；
// index=8 / serializerId=7 / 单字节 0xFF 终止符 —— 均为 774 真实 codec 实测值）。
void append_play_set_entity_data_item(WriteBuffer& out, std::int32_t entity_id,
                                      std::int32_t count,
                                      std::int32_t item_registry_id) {
    if (entity_id <= 0 || count <= 0 || item_registry_id <= 0) {
        return;  // 参数无效：不发半包/不编造物品（调用方按日志处理）
    }
    // P2-05：掉落物 ItemStack 的 DataComponentPatch 存在 itemdrop 侧车 nbt 列
    // （mc_itemdrop_set_nbt 写的是**补丁字节本体**，不是完整 ItemStack）。
    // 没有 NBT（普通方块掉落）→ 0,0，与改动前逐字节一致。
    const int drop_slot = mc_itemdrop_slot_of_entity_id(static_cast<uint32_t>(entity_id));
    const std::uint8_t* drop_patch = nullptr;
    const int drop_patch_len = (drop_slot >= 0) ? mc_itemdrop_nbt(drop_slot, &drop_patch) : 0;
    append_play_set_entity_data_item(out, entity_id, count, item_registry_id, drop_patch,
                                     drop_patch_len > 0 ? static_cast<std::size_t>(drop_patch_len) : 0);
}

void append_play_set_entity_data_item(WriteBuffer& out, std::int32_t entity_id,
                                      std::int32_t count, std::int32_t item_registry_id,
                                      const std::uint8_t* patch, std::size_t patch_size) {
    if (entity_id <= 0 || count <= 0 || item_registry_id <= 0) return;
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_varint(kPlayItemEntityDataIndex);
    payload.append_varint(kPlayItemEntityDataSerializer);
    payload.append_varint(count);
    payload.append_varint(item_registry_id);
    if (patch && patch_size >= 2) {
        payload.append(patch, patch_size);
    } else {
        payload.append_u8(0);  // addedDataComponents = 0
        payload.append_u8(0);  // removedDataComponents = 0
    }
    const std::uint8_t terminator = 0xFF;  // SynchedEntityData 终止符（raw byte）
    payload.append(&terminator, 1);
    packet_append(out, kPlayClientboundSetEntityData, payload.data(), payload.size());
}

// Set Entity Data（0x61）：本地玩家自己（DATA_HEALTH=index 9 float + hat index 16 byte）。
// 线缆依据见 play_state.h 注释（Paper 抓包逐字节 6101090341a0000010007fff）。
void append_play_set_entity_data_player(WriteBuffer& out, std::int32_t entity_id,
                                        float health) {
    if (entity_id <= 0) {
        return;  // 无有效实体：不发半包（不编造 entity id）
    }
    WriteBuffer payload;
    payload.append_varint(entity_id);
    // entry0: key=9 DATA_HEALTH，serializer=3(float)，值 = 真实血量（new join = 20.0）。
    // 非有限值（Java 侧异常数据）→ 不写 NaN（客户端血量条会坏）：夹到 0，其余保留真实值。
    const float safe_health = std::isfinite(health) ? (health < 0.0F ? 0.0F : health) : 0.0F;
    payload.append_u8(9);
    payload.append_varint(3);
    append_f32_be(payload, safe_health);
    // entry1: key=16 hat 层标志，serializer=0(byte)，Paper 值 127
    payload.append_u8(16);
    payload.append_varint(0);
    payload.append_u8(127);
    payload.append_u8(0xFF);  // SynchedEntityData 终止符（单字节 255）
    packet_append(out, kPlayClientboundSetEntityData, payload.data(), payload.size());
}

// Set Entity Data（0x61）：玩家姿态（shared flags + Pose）广播给**其他**观察者。
// 线缆依据见 play_state.h 的 fix-recv-more C4 段注释（index 0/serializer 0 BYTE；
// index 6/serializer 20 POSE；0xFF 终止符）。sanitize：
//   · entity_id <= 0 → 不发（不编造实体）；
//   · shared flags include current motion, fire and glowing sources.
void append_play_player_air(WriteBuffer& out, std::int32_t entity_id, std::int32_t air) {
    if (entity_id <= 0) return;
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_u8(1);       // Entity.DATA_AIR_SUPPLY_ID
    payload.append_varint(1);   // INT, signed VarInt down to -20
    payload.append_varint(air);
    payload.append_u8(0xFF);
    packet_append(out, kPlayClientboundSetEntityData, payload.data(), payload.size());
}

void append_play_dragon(WriteBuffer& out, std::int32_t entity, float health, int phase) {
    WriteBuffer payload;
    payload.append_varint(entity);
    payload.append_u8(9);  // LivingEntity health
    payload.append_varint(3);
    append_f32_be(payload, health);
    payload.append_u8(16); // EnderDragon phase
    payload.append_varint(1);
    payload.append_varint(phase);
    payload.append_u8(0xff);
    packet_append(out, kPlayClientboundSetEntityData, payload.data(), payload.size());
}

void append_play_mob_age(WriteBuffer& out, std::int32_t entity_id, bool baby, int chicken_variant) {
    if (entity_id <= 0) return;
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_u8(16); // AgeableMob.DATA_BABY_ID
    payload.append_varint(8);
    payload.append_u8(baby ? 1 : 0);
    if (chicken_variant >= 0 && chicken_variant <= 2) {
        payload.append_u8(17); // Chicken.DATA_VARIANT_ID
        payload.append_varint(27);
        payload.append_varint(chicken_variant);
    }
    payload.append_u8(0xff);
    packet_append(out,kPlayClientboundSetEntityData,payload.data(),payload.size());
}

void append_play_entity_flags(WriteBuffer& out, std::int32_t entity_id, std::uint8_t flags) {
    if (entity_id <= 0) return;
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_u8(0); // Entity.DATA_SHARED_FLAGS_ID
    payload.append_varint(0);
    payload.append_u8(flags);
    payload.append_u8(0xff);
    packet_append(out,kPlayClientboundSetEntityData,payload.data(),payload.size());
}

void append_play_set_entity_data_player_state(WriteBuffer& out, std::int32_t entity_id,
                                             bool sneaking, bool sprinting,
                                             bool fall_flying, int sleep_update,
                                             std::int64_t bed_position, bool swimming, bool burning,
                                             bool glowing) {
    if (entity_id <= 0) {
        return;  // 无有效实体：不发半包
    }
    std::uint8_t flags = 0;
    if (sneaking) {
        flags |= kPlayEntityFlagSneaking;
    }
    if (sprinting) {
        flags |= kPlayEntityFlagSprinting;
    }
    if (fall_flying) {
        flags |= kPlayEntityFlagGliding;
    }
    if (swimming) flags |= kPlayEntityFlagSwimming;
    if (burning) flags |= kPlayEntityFlagOnFire;
    if (glowing) flags |= kPlayEntityFlagGlowing;
    // A crouch key can remain held while gliding. Keep its bit and the
    // active flying pose, which controls the lower eye and hitbox.
    const std::int32_t pose = sleep_update > 0 ? kPlayPoseSleeping : fall_flying ? kPlayPoseFallFlying
        : swimming ? kPlayPoseSwimming : sneaking ? kPlayPoseCrouching : kPlayPoseStanding;
    WriteBuffer payload;
    payload.append_varint(entity_id);
    // entry0: index 0 DATA_SHARED_FLAGS_ID，serializer 0 (BYTE)
    payload.append_u8(0);
    payload.append_varint(0);
    payload.append_u8(flags);
    // entry1: index 6 DATA_POSE，serializer 20 (POSE)，值 VarInt
    payload.append_u8(6);
    payload.append_varint(20);
    payload.append_varint(pose);
    if (sleep_update >= 0) {
        payload.append_u8(14);  // LivingEntity.DATA_SLEEPING_POS_ID
        payload.append_varint(11); // OPTIONAL_BLOCK_POS
        payload.append_u8(sleep_update > 0 ? 1 : 0);
        if (sleep_update > 0) payload.append_i64(bed_position);
    }
    payload.append_u8(0xFF);  // SynchedEntityData 终止符（单字节 255）
    packet_append(out, kPlayClientboundSetEntityData, payload.data(), payload.size());
}

// Entity Update Attributes（0x81）：本地玩家的 3 条基础属性。
// attribute id 来自 protocol.json 的 key mapper（网络注册表序）：
//   10 = player.entity_interaction_range，22 = generic.movement_speed，
//   6 = player.block_interaction_range。creative modifier 的 uuid/amount 与 Paper
//   run7/paper seq77 抓包逐字节一致（operation=0 = ADD）。
void append_play_player_update_attributes(WriteBuffer& out, std::int32_t entity_id,
                                          bool creative) {
    if (entity_id <= 0) {
        return;  // 无有效实体：不发半包
    }
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_varint(3);  // properties count

    // 1) player.entity_interaction_range = 10，base 3.0（creative 再 +2.0）
    payload.append_varint(10);
    append_f64_be(payload, 3.0);
    if (creative) {
        payload.append_varint(1);
        payload.append_string("minecraft:creative_mode_entity_range");
        append_f64_be(payload, 2.0);
        payload.append_u8(0);  // operation = ADD
    } else {
        payload.append_varint(0);
    }

    // 2) generic.movement_speed = 22，base 0.1，无 modifier。
    //    注意：Paper 抓包的 f64 是 `3fb99999a0000000` = 0.10000000149011612（vanilla 的
    //    默认值是 **float 0.1f 再提升为 double**，不是字面 0.1d），这里按同一取值编码，
    //    保证与 Paper 逐字节一致。
    payload.append_varint(22);
    append_f64_be(payload, static_cast<double>(0.1F));
    payload.append_varint(0);

    // 3) player.block_interaction_range = 6，base 4.5（creative 再 +0.5）
    payload.append_varint(6);
    append_f64_be(payload, 4.5);
    if (creative) {
        payload.append_varint(1);
        payload.append_string("minecraft:creative_mode_block_range");
        append_f64_be(payload, 0.5);
        payload.append_u8(0);  // operation = ADD
    } else {
        payload.append_varint(0);
    }

    packet_append(out, kPlayClientboundUpdateAttributes, payload.data(), payload.size());
}

// ===========================================================================
//  P0：Add Entity（0x01）—— 编码实现（线缆依据见 play_state.h 注释）
//
//  热路径约束：write_play_add_entity() 每实体每次只做
//    1 次定长 memcpy（模板前缀）+ 3 次 f64 大端写 + 5 次单字节写，
//  全程无堆分配、无 syscall、无锁；WriteBuffer 版本只用于进服/自测。
// ===========================================================================
namespace {

// VarInt 编码后的字节数（1..5）。
constexpr std::size_t add_entity_varint_size(std::int32_t value) noexcept {
    std::uint32_t v = static_cast<std::uint32_t>(value);
    std::size_t size = 1;
    while (v >= 0x80U) {
        v >>= 7U;
        ++size;
    }
    return size;
}

// 裸指针 VarInt 写入（与 WriteBuffer::append_varint 同语义，省掉 vector 边界检查）。
std::uint8_t* write_varint_raw(std::uint8_t* out, std::int32_t value) noexcept {
    std::uint32_t v = static_cast<std::uint32_t>(value);
    while (v >= 0x80U) {
        *out++ = static_cast<std::uint8_t>((v & 0x7FU) | 0x80U);
        v >>= 7U;
    }
    *out++ = static_cast<std::uint8_t>(v);
    return out;
}

// f64 大端写入（FriendlyByteBuf.writeDouble 逐字节一致）。
std::uint8_t* write_f64_be_raw(std::uint8_t* out, double value) noexcept {
    std::uint64_t bits = 0;
    static_assert(sizeof(bits) == sizeof(value), "double must be 64-bit");
    std::memcpy(&bits, &value, sizeof(bits));
    out[0] = static_cast<std::uint8_t>(bits >> 56);
    out[1] = static_cast<std::uint8_t>(bits >> 48);
    out[2] = static_cast<std::uint8_t>(bits >> 40);
    out[3] = static_cast<std::uint8_t>(bits >> 32);
    out[4] = static_cast<std::uint8_t>(bits >> 24);
    out[5] = static_cast<std::uint8_t>(bits >> 16);
    out[6] = static_cast<std::uint8_t>(bits >> 8);
    out[7] = static_cast<std::uint8_t>(bits);
    return out + 8;
}

// Add Entity 里 pos(y/z 之间) 之后、rot 之前的定长尾巴：LpVec3(Vec3.ZERO)=0x00。
constexpr std::size_t kAddEntityPosBytes = 24;
constexpr std::size_t kAddEntityMovementBytes = 1;
constexpr std::size_t kAddEntityRotBytes = 3;
constexpr std::size_t kAddEntityDataBytes = 1;

}  // namespace

bool play_add_entity_template_init(PlayAddEntityTemplate& tpl, std::int32_t entity_id,
                                   const std::uint8_t uuid[16],
                                   std::int32_t entity_type_id) noexcept {
    tpl.header_size = 0;
    tpl.frame_size = 0;
    tpl.valid = false;
    if (uuid == nullptr || entity_id <= 0 || entity_type_id < 0) {
        return false;  // 参数非法：绝不发半包
    }
    const std::size_t payload_len = add_entity_varint_size(entity_id) + 16U +
                                    add_entity_varint_size(entity_type_id) +
                                    kAddEntityPosBytes + kAddEntityMovementBytes +
                                    kAddEntityRotBytes + kAddEntityDataBytes;
    const std::size_t body_len =
        add_entity_varint_size(kPlayClientboundAddEntity) + payload_len;
    if (body_len > 0x7FFFFFFFU) {
        return false;  // 不可达：定长 payload 远小于 2^31
    }
    std::uint8_t* p = tpl.bytes;
    p = write_varint_raw(p, static_cast<std::int32_t>(body_len));
    p = write_varint_raw(p, kPlayClientboundAddEntity);
    p = write_varint_raw(p, entity_id);
    std::memcpy(p, uuid, 16);
    p += 16;
    p = write_varint_raw(p, entity_type_id);
    const std::size_t header_size = static_cast<std::size_t>(p - tpl.bytes);
    const std::size_t frame_size = header_size + kAddEntityPosBytes +
                                   kAddEntityMovementBytes + kAddEntityRotBytes +
                                   kAddEntityDataBytes;
    if (frame_size > kPlayAddEntityFrameMaxBytes || header_size > 0xFFU ||
        frame_size > 0xFFU) {
        return false;  // 不可达：实体 id/类型都是 int32，帧长必然 <= 58
    }
    tpl.header_size = static_cast<std::uint8_t>(header_size);
    tpl.frame_size = static_cast<std::uint8_t>(frame_size);
    tpl.valid = true;
    return true;
}

std::int8_t play_pack_degrees(float degrees) noexcept {
    // Java 侧：Mth.packDegrees(f) = (byte) Mth.floor(f * 256.0F / 360.0F)；
    // Mth.floor(float) 的字节码 = (int)f 再在 f < (float)i 时减 1（向 -inf 取整），
    // 且 float→int 在 Java 里对超界值饱和。这里逐分支复刻，避免 UB/实现差异。
    const float scaled = degrees * 256.0F / 360.0F;
    int floored = 0;
    if (scaled != scaled) {                       // NaN：Java floor=0
        floored = 0;
    } else if (scaled >= 2147483648.0F) {        // 超过 int 上界：Java 饱和到 MAX
        floored = 2147483647;
    } else if (scaled <= -2147483648.0F) {       // 低于 int 下界：Java 饱和到 MIN
        floored = -2147483647 - 1;
    } else {
        const int truncated = static_cast<int>(scaled);  // 截断（Java 语义）
        floored = (scaled < static_cast<float>(truncated)) ? truncated - 1 : truncated;
    }
    return static_cast<std::int8_t>(static_cast<std::uint8_t>(floored & 0xFF));
}

std::size_t write_play_add_entity(const PlayAddEntityTemplate& tpl, std::uint8_t* out,
                                  double x, double y, double z, float yaw,
                                  float pitch) noexcept {
    if (!tpl.valid || out == nullptr) {
        return 0;
    }
    std::memcpy(out, tpl.bytes, tpl.header_size);
    std::uint8_t* p = out + tpl.header_size;
    p = write_f64_be_raw(p, x);
    p = write_f64_be_raw(p, y);
    p = write_f64_be_raw(p, z);
    *p++ = 0x00U;  // LpVec3(Vec3.ZERO) = 单字节 0x00（速度恒 0，不伪造）
    *p++ = static_cast<std::uint8_t>(play_pack_degrees(pitch));  // xRot
    *p++ = static_cast<std::uint8_t>(play_pack_degrees(yaw));    // yRot
    *p++ = static_cast<std::uint8_t>(play_pack_degrees(yaw));    // yHeadRot
    *p++ = 0x00U;  // data VarInt(0)
    return static_cast<std::size_t>(p - out);
}

void append_play_add_entity(WriteBuffer& out, const PlayAddEntityTemplate& tpl, double x,
                            double y, double z, float yaw, float pitch) {
    std::uint8_t frame[kPlayAddEntityFrameMaxBytes];
    const std::size_t written = write_play_add_entity(tpl, frame, x, y, z, yaw, pitch);
    if (written > 0) {
        out.append(frame, written);
    }
}


namespace {

// Player Info Update 动作位图：ADD_PLAYER(bit0) | UPDATE_GAME_MODE(bit2) |
// UPDATE_LISTED(bit3) | UPDATE_LATENCY(bit4) = 0x1D。
// 动作字段严格按 enum ordinal 顺序写入（见 play_state.h 文件头 N4 表）。
constexpr std::uint8_t kPlayerInfoActionBitsAddGameModeListedLatency = 0x1D;
constexpr std::size_t kPlayerInfoNameMaxBytes = 16;

}  // namespace

void append_play_player_info_update(WriteBuffer& out, const PlayPlayerInfo& info) {
    WriteBuffer payload;
    payload.append_u8(kPlayerInfoActionBitsAddGameModeListedLatency);
    payload.append_varint(1);  // 条目数
    payload.append(info.uuid, 16);
    // ADD_PLAYER：name(String<=16) + properties(VarInt=0，离线模式没有皮肤属性)
    std::string name = info.name;
    if (name.size() > kPlayerInfoNameMaxBytes) {
        name.resize(kPlayerInfoNameMaxBytes);  // 不可达：登录层已限制 <=16
    }
    payload.append_string(name);
    payload.append_varint(0);
    // UPDATE_GAME_MODE：GameType.getId()（VarInt）
    payload.append_varint(info.gamemode);
    // UPDATE_LISTED：bool
    payload.append_u8(info.listed ? 1U : 0U);
    // UPDATE_LATENCY：VarInt（>=0）
    payload.append_varint(info.latency_ms > 0 ? info.latency_ms : 0);
    packet_append(out, kPlayClientboundPlayerInfoUpdate, payload.data(), payload.size());
}

// Player Info Update（0x44）：**只** UPDATE_GAME_MODE（fix-recv-more C10）。
// 动作位图 bit2 = 0x04（Action 枚举 ordinal 2 = UPDATE_GAME_MODE）；一条目 =
// UUID + VarInt(gamemode)。与 Paper `ServerPlayer.setGameMode` →
// `ClientboundPlayerInfoUpdatePacket(EnumSet.of(UPDATE_GAME_MODE), this)` 同语义。
void append_play_player_info_game_mode(WriteBuffer& out, const std::uint8_t uuid[16],
                                       std::int32_t gamemode) {
    if (uuid == nullptr) {
        return;  // 没有玩家身份：不发半包
    }
    WriteBuffer payload;
    payload.append_u8(0x04);   // ADD_PLAYER(0) | UPDATE_GAME_MODE(2) = 仅 bit2
    payload.append_varint(1);  // 条目数
    payload.append(uuid, 16);
    // gamemode 合法域 0..3（调用方已校验；这里兜底夹紧，绝不写出非法枚举值）。
    const std::int32_t safe_mode = (gamemode < 0) ? 0 : ((gamemode > 3) ? 3 : gamemode);
    payload.append_varint(safe_mode);
    packet_append(out, kPlayClientboundPlayerInfoUpdate, payload.data(), payload.size());
}

void append_play_player_info_remove(WriteBuffer& out, const std::uint8_t uuid[16]) {
    if (uuid == nullptr) {
        return;
    }
    WriteBuffer payload;
    payload.append_varint(1);  // UUID 个数
    payload.append(uuid, 16);
    packet_append(out, kPlayClientboundPlayerInfoRemove, payload.data(), payload.size());
}

// ===========================================================================
//  N5：破块 / 放块 / 聊天
//
//  线缆布局（774 实测，见 play_state.h 文件头 N5 注释 + Dump774.java）：
//    0x28 player_action = VarInt(action) + i64(packed BlockPos) + u8(direction) + VarInt(seq)
//    0x3F use_item_on   = VarInt(hand) + [i64(pos) + VarInt(dir) + 3×f32 + bool + bool]
//                         + VarInt(seq)
//    0x08 chat          = String(256) + i64(ts) + i64(salt) + bool(hasSig[,256B])
//                         + VarInt(lastSeenOffset) + 3B(bitset20) + u8(checksum)
//    0x06 chat_command  = String(256)
//    0x08 block_update  = i64(packed pos) + VarInt(stateId)
//    0x04 block_ack     = VarInt(sequence)
//    0x77 system_chat   = NBT(Component) + bool(overlay)；Component 顶层**强制 Compound**
//                         （0x0A + 字段 + 0x00；裸文本也写 {text:"…"}，与 Paper 实测结构一致）
// ===========================================================================
namespace {

// BlockPos 打包（与 net.minecraft.core.BlockPos.asLong 逐位一致）：
//   ((x & 0x3FFFFFF) << 38) | ((z & 0x3FFFFFF) << 12) | (y & 0xFFF)
std::int64_t pack_block_pos(int x, int y, int z) noexcept {
    const std::uint64_t ux = static_cast<std::uint64_t>(static_cast<std::uint32_t>(x));
    const std::uint64_t uy = static_cast<std::uint64_t>(static_cast<std::uint32_t>(y));
    const std::uint64_t uz = static_cast<std::uint64_t>(static_cast<std::uint32_t>(z));
    return static_cast<std::int64_t>(((ux & 0x3FFFFFFULL) << 38U) |
                                     ((uz & 0x3FFFFFFULL) << 12U) |
                                     (uy & 0xFFFULL));
}

// 解码（与 BlockPos.getX/getY/getZ 逐位一致：x 26 位有符号、z 26 位、y 12 位有符号）。
void unpack_block_pos(std::int64_t packed, int& x, int& y, int& z) noexcept {
    x = static_cast<int>(packed >> 38);
    z = static_cast<int>((packed << 26) >> 38);
    y = static_cast<int>((packed << 52) >> 52);
}

// SectionPos 打包（与 net.minecraft.core.SectionPos.asLong 逐位一致，javap 实测）：
//   ((x & 0x3FFFFF) << 42) | (y & 0xFFFFF) | ((z & 0x3FFFFF) << 20)
// 入参是 **section 坐标**（block 坐标 >> 4）。
std::int64_t pack_section_pos(int sx, int sy, int sz) noexcept {
    const std::uint64_t ux = static_cast<std::uint64_t>(static_cast<std::uint32_t>(sx));
    const std::uint64_t uy = static_cast<std::uint64_t>(static_cast<std::uint32_t>(sy));
    const std::uint64_t uz = static_cast<std::uint64_t>(static_cast<std::uint32_t>(sz));
    return static_cast<std::int64_t>(((ux & 0x3FFFFFULL) << 42U) | (uy & 0xFFFFFULL) |
                                     ((uz & 0x3FFFFFULL) << 20U));
}

// section 内局部坐标（与 SectionPos.sectionRelativePos 逐位一致，javap 实测）：
//   ((x & 15) << 8) | ((z & 15) << 4) | (y & 15)      = localPos（12 位，0..4095）
std::uint32_t pack_section_local_pos(int x, int y, int z) noexcept {
    return ((static_cast<std::uint32_t>(x) & 15U) << 8U) |
           ((static_cast<std::uint32_t>(z) & 15U) << 4U) |
           (static_cast<std::uint32_t>(y) & 15U);
}

// f32 位模式（大端）→ float；Reader 只有整数读取，这里按位取。
bool read_f32_bits(Reader& reader, float& out) {
    std::int32_t bits = 0;
    if (reader.read_i32(bits) != CodecError::none) {
        return false;
    }
    std::memcpy(&out, &bits, sizeof(out));
    return true;
}

// Java DataOutputStream.writeUTF 的 modified UTF-8（每 UTF-16 code unit 1..3 字节；
// 0x0000 写成 C0 80；增补平面拆代理对）。写 u16 长度前缀。
// 输入必须是已校验的标准 UTF-8（否则退化为替换字符，绝不输出非法 NBT）。
void append_java_modified_utf(WriteBuffer& out, const std::string& text) {
    std::vector<std::uint8_t> bytes;
    bytes.reserve(text.size() + 8);
    std::size_t i = 0;
    const std::size_t n = text.size();
    while (i < n) {
        std::uint32_t cp = 0;
        const std::uint8_t c0 = static_cast<std::uint8_t>(text[i]);
        std::size_t need = 0;
        if (c0 < 0x80U) {
            cp = c0;
            need = 1;
        } else if ((c0 & 0xE0U) == 0xC0U) {
            cp = c0 & 0x1FU;
            need = 2;
        } else if ((c0 & 0xF0U) == 0xE0U) {
            cp = c0 & 0x0FU;
            need = 3;
        } else if ((c0 & 0xF8U) == 0xF0U) {
            cp = c0 & 0x07U;
            need = 4;
        } else {
            cp = 0xFFFDU;  // 不可达：调用方已做 UTF-8 校验
            need = 1;
        }
        if (i + need > n) {
            cp = 0xFFFDU;
            need = n - i;
        }
        for (std::size_t k = 1; k < need && i + k < n; ++k) {
            const std::uint8_t ck = static_cast<std::uint8_t>(text[i + k]);
            if ((ck & 0xC0U) != 0x80U) {
                cp = 0xFFFDU;
                break;
            }
            cp = (cp << 6U) | (ck & 0x3FU);
        }
        i += need;

        // UTF-8 code point → UTF-16 code units
        if (cp <= 0xFFFFU) {
            const std::uint16_t units[1] = {static_cast<std::uint16_t>(cp)};
            for (std::uint16_t u : units) {
                if (u >= 0x0001U && u <= 0x007FU) {
                    bytes.push_back(static_cast<std::uint8_t>(u));
                } else if (u <= 0x07FFU) {
                    bytes.push_back(static_cast<std::uint8_t>(0xC0U | (u >> 6U)));
                    bytes.push_back(static_cast<std::uint8_t>(0x80U | (u & 0x3FU)));
                } else {
                    bytes.push_back(static_cast<std::uint8_t>(0xE0U | (u >> 12U)));
                    bytes.push_back(static_cast<std::uint8_t>(0x80U | ((u >> 6U) & 0x3FU)));
                    bytes.push_back(static_cast<std::uint8_t>(0x80U | (u & 0x3FU)));
                }
            }
        } else {
            const std::uint32_t v = cp - 0x10000U;
            const std::uint16_t hi = static_cast<std::uint16_t>(0xD800U + (v >> 10U));
            const std::uint16_t lo = static_cast<std::uint16_t>(0xDC00U + (v & 0x3FFU));
            const std::uint16_t units[2] = {hi, lo};
            for (std::uint16_t u : units) {
                bytes.push_back(static_cast<std::uint8_t>(0xE0U | (u >> 12U)));
                bytes.push_back(static_cast<std::uint8_t>(0x80U | ((u >> 6U) & 0x3FU)));
                bytes.push_back(static_cast<std::uint8_t>(0x80U | (u & 0x3FU)));
            }
        }
    }
    std::uint16_t len = static_cast<std::uint16_t>(bytes.size() > 0xFFFFU ? 0xFFFFU
                                                                          : bytes.size());
    out.append_u16(len);
    out.append(bytes.data(), len);
}

// 严格 UTF-8 解码并统计"字符"数（Java String.length() = UTF-16 code unit 数）。
// 返回 false = 非法 UTF-8 / 控制字符 / 超长。
bool validate_chat_utf8(const std::string& text, std::size_t& out_units,
                        std::string& why) {
    const auto* data = reinterpret_cast<const std::uint8_t*>(text.data());
    const std::size_t size = text.size();
    if (size == 0) {
        why = "empty text";
        return false;
    }
    if (size > kPlayMaxChatBytes) {
        why = "text too long (" + std::to_string(size) + " bytes > " +
              std::to_string(kPlayMaxChatBytes) + ")";
        return false;
    }
    if (!is_valid_utf8(data, size)) {
        why = "invalid UTF-8";
        return false;
    }
    std::size_t units = 0;
    std::size_t i = 0;
    while (i < size) {
        const std::uint8_t c0 = data[i];
        std::uint32_t cp = 0;
        std::size_t need = 1;
        if (c0 < 0x80U) {
            cp = c0;
        } else if ((c0 & 0xE0U) == 0xC0U) {
            cp = c0 & 0x1FU;
            need = 2;
        } else if ((c0 & 0xF0U) == 0xE0U) {
            cp = c0 & 0x0FU;
            need = 3;
        } else {
            cp = c0 & 0x07U;
            need = 4;
        }
        for (std::size_t k = 1; k < need; ++k) {
            cp = (cp << 6U) | (data[i + k] & 0x3FU);
        }
        i += need;
        // 控制字符（含 NUL / BEL / ESC 等）一律拒绝：既避免终端转义注入，
        // 也避免聊天里夹带不可见控制序列。
        if (cp < 0x20U || cp == 0x7FU) {
            why = "text contains control character (U+" + std::to_string(cp) + ")";
            return false;
        }
        units += (cp > 0xFFFFU) ? 2U : 1U;
        if (units > kPlayMaxChatLength) {
            why = "text too long (" + std::to_string(units) + " chars > " +
                  std::to_string(kPlayMaxChatLength) + ")";
            return false;
        }
    }
    out_units = units;
    return true;
}

// 统计已通过 is_valid_utf8 的 UTF-8 文本的 UTF-16 code unit 数（Java
// String.length() 口径：4 字节补充平面字符 = 2 个 unit），并检测控制字符。
// 单遍扫描（2 KB 的长文本不重复解码）：合法 UTF-8 里 U+0000..U+001F / U+007F
// 只能是 1 字节 ASCII（overlong 已被 is_valid_utf8 拒绝），故控制字符只需在
// ASCII 分支判断 —— 与 0x06 chat_command 的拒绝策略一致，避免把 ESC/NUL/换行
// 注入日志或后续处理。
std::size_t utf16_units_and_control_of_valid_utf8(const std::string& text,
                                                  bool& has_control) noexcept {
    has_control = false;
    const auto* data = reinterpret_cast<const std::uint8_t*>(text.data());
    const std::size_t size = text.size();
    std::size_t units = 0;
    std::size_t i = 0;
    while (i < size) {
        const std::uint8_t c = data[i];
        if (c < 0x80U) {
            if (c < 0x20U || c == 0x7FU) {
                has_control = true;
            }
            i += 1;
            units += 1;
        } else if ((c & 0xE0U) == 0xC0U) {
            i += 2;
            units += 1;
        } else if ((c & 0xF0U) == 0xE0U) {
            i += 3;
            units += 1;
        } else {
            i += 4;
            units += 2;
        }
    }
    return units;
}

}  // namespace

bool parse_play_player_action(const PacketView& packet, PlayPlayerAction& out,
                              std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int32_t action = 0;
    if (reader.read_varint(action) != CodecError::none) {
        why = "player_action: truncated action";
        return false;
    }
    std::int64_t packed = 0;
    if (reader.read_i64(packed) != CodecError::none) {
        why = "player_action: truncated BlockPos";
        return false;
    }
    std::uint8_t direction = 0;
    if (reader.read_u8(direction) != CodecError::none) {
        why = "player_action: truncated direction";
        return false;
    }
    std::int32_t sequence = 0;
    if (reader.read_varint(sequence) != CodecError::none) {
        why = "player_action: truncated sequence";
        return false;
    }
    if (!reader.empty()) {
        why = "player_action: " + std::to_string(reader.remaining()) +
              " trailing byte(s)";
        return false;
    }
    // 1.21.11 的 ServerboundPlayerActionPacket$Action 有 8 个序数（0..7）：
    //   STAB(7) 是穿刺武器攻击（客户端 hio.java:428 真实发送点）。旧上限 6 会把这
    //   种合法动作判成协议错误并断开连接。
    if (action < 0 || action > 7) {
        why = "player_action: invalid action ordinal " + std::to_string(action);
        return false;
    }
    if (direction > 5U) {
        why = "player_action: invalid direction " + std::to_string(direction);
        return false;
    }
    out.action = action;
    unpack_block_pos(packed, out.x, out.y, out.z);
    out.direction = static_cast<std::int32_t>(direction);
    out.sequence = sequence;
    return true;
}

// ---------------------------------------------------------------------------
//  事件生产者修复：Serverbound Use Entity(0x19) / Player Input(0x2A) 解析
//  线缆布局来自 reference/mcdata-remote/1.21.11/protocol.json（774 实测）：
//    0x19 = VarInt target + VarInt mouse(0=INTERACT 1=ATTACK 2=INTERACT_AT)
//           + [mouse==2: f32 x,f32 y,f32 z] + [mouse==0|2: VarInt hand] + bool sneaking
//    0x2A = bitflags u8（forward/backward/left/right/jump/shift/sprint）
//  只做**结构**校验（截断/多余字节/枚举越界），语义校验（目标是否在线/距离/伤害）在
//  acceptor 的 handler 里（不信任客户端）。
// ---------------------------------------------------------------------------
bool parse_play_use_entity(const PacketView& packet, PlayUseEntity& out, std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int32_t target = 0;
    std::int32_t mouse = 0;
    if (reader.read_varint(target) != CodecError::none ||
        reader.read_varint(mouse) != CodecError::none) {
        why = "use_entity: truncated target/mouse";
        return false;
    }
    if (mouse < 0 || mouse > 2) {
        why = "use_entity: invalid mouse ordinal " + std::to_string(mouse);
        return false;
    }
    if (mouse == 2) {
        // INTERACT_AT：3 个 f32 命中点。可达性由主线程按实体实际碰撞箱核验。
        if (!reader.advance(12)) {
            why = "use_entity: truncated interact-at position (3*f32)";
            return false;
        }
    }
    std::int32_t hand = -1;
    if (mouse == 0 || mouse == 2) {
        if (reader.read_varint(hand) != CodecError::none) {
            why = "use_entity: truncated hand";
            return false;
        }
        if (hand != 0 && hand != 1) {
            why = "use_entity: invalid hand ordinal " + std::to_string(hand);
            return false;
        }
    }
    std::uint8_t sneaking = 0;
    if (reader.read_u8(sneaking) != CodecError::none) {
        why = "use_entity: truncated sneaking flag";
        return false;
    }
    if (!reader.empty()) {
        why = "use_entity: " + std::to_string(reader.remaining()) + " trailing byte(s)";
        return false;
    }
    out.target = target;
    out.mouse = mouse;
    out.hand = hand;
    out.sneaking = (sneaking != 0U);
    return true;
}

bool parse_play_player_input(const PacketView& packet, PlayPlayerInput& out,
                             std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::uint8_t flags = 0;
    if (reader.read_u8(flags) != CodecError::none) {
        why = "player_input: truncated inputs bitmap";
        return false;
    }
    if (!reader.empty()) {
        why = "player_input: " + std::to_string(reader.remaining()) + " trailing byte(s)";
        return false;
    }
    out.flags = flags;
    return true;
}

// ---------------------------------------------------------------------------
//  fix-recv-more：Serverbound Entity Action(0x29) / Change Game Mode(0x04) /
//  Pick Item(0x23,0x24) 解析（线缆依据见 play_state.h 的对应段注释）
// ---------------------------------------------------------------------------
bool parse_play_entity_action(const PacketView& packet, PlayEntityAction& out,
                              std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int32_t entity_id = 0;
    std::int32_t action = 0;
    std::int32_t jump_boost = 0;
    if (reader.read_varint(entity_id) != CodecError::none ||
        reader.read_varint(action) != CodecError::none ||
        reader.read_varint(jump_boost) != CodecError::none) {
        why = "entity_action: truncated entityId/actionId/jumpBoost";
        return false;
    }
    if (!reader.empty()) {
        why = "entity_action: " + std::to_string(reader.remaining()) +
              " trailing byte(s)";
        return false;
    }
    // action 合法域 0..6（1.21.11 真实枚举；越界 = 协议错误，不猜语义）。
    if (action < 0 ||
        action > static_cast<std::int32_t>(PlayEntityActionType::start_fall_flying)) {
        why = "entity_action: invalid action ordinal " + std::to_string(action);
        return false;
    }
    if (entity_id < 0) {
        why = "entity_action: negative entityId " + std::to_string(entity_id);
        return false;
    }
    if (jump_boost < 0) {
        why = "entity_action: negative jumpBoost " + std::to_string(jump_boost);
        return false;
    }
    out.entity_id = entity_id;
    out.action = action;
    out.jump_boost = jump_boost;
    return true;
}

bool parse_play_change_game_mode(const PacketView& packet, std::int32_t& out_mode,
                                 std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int32_t mode = 0;
    if (reader.read_varint(mode) != CodecError::none) {
        why = "change_gamemode: truncated mode";
        return false;
    }
    if (!reader.empty()) {
        why = "change_gamemode: " + std::to_string(reader.remaining()) +
              " trailing byte(s)";
        return false;
    }
    // GameType id 合法域 0..3（0=survival 1=creative 2=adventure 3=spectator）。
    if (mode < 0 || mode > 3) {
        why = "change_gamemode: invalid GameType id " + std::to_string(mode);
        return false;
    }
    out_mode = mode;
    return true;
}

bool parse_play_pick_item_from_block(const PacketView& packet,
                                     PlayPickItemFromBlock& out, std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int64_t packed = 0;
    if (reader.read_i64(packed) != CodecError::none) {
        why = "pick_item_from_block: truncated BlockPos";
        return false;
    }
    std::uint8_t include_data = 0;
    if (reader.read_u8(include_data) != CodecError::none) {
        why = "pick_item_from_block: truncated includeData";
        return false;
    }
    if (!reader.empty()) {
        why = "pick_item_from_block: " + std::to_string(reader.remaining()) +
              " trailing byte(s)";
        return false;
    }
    unpack_block_pos(packed, out.x, out.y, out.z);
    out.include_data = (include_data != 0U);
    return true;
}

bool parse_play_pick_item_from_entity(const PacketView& packet,
                                      PlayPickItemFromEntity& out, std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int32_t entity_id = 0;
    if (reader.read_varint(entity_id) != CodecError::none) {
        why = "pick_item_from_entity: truncated entityId";
        return false;
    }
    std::uint8_t include_data = 0;
    if (reader.read_u8(include_data) != CodecError::none) {
        why = "pick_item_from_entity: truncated includeData";
        return false;
    }
    if (!reader.empty()) {
        why = "pick_item_from_entity: " + std::to_string(reader.remaining()) +
              " trailing byte(s)";
        return false;
    }
    if (entity_id < 0) {
        why = "pick_item_from_entity: negative entityId " + std::to_string(entity_id);
        return false;
    }
    out.entity_id = entity_id;
    out.include_data = (include_data != 0U);
    return true;
}

bool parse_play_use_item_on(const PacketView& packet, PlayUseItemOn& out,
                            std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int32_t hand = 0;
    if (reader.read_varint(hand) != CodecError::none) {
        why = "use_item_on: truncated hand";
        return false;
    }
    if (hand != 0 && hand != 1) {
        why = "use_item_on: invalid hand ordinal " + std::to_string(hand);
        return false;
    }
    std::int64_t packed = 0;
    if (reader.read_i64(packed) != CodecError::none) {
        why = "use_item_on: truncated BlockPos";
        return false;
    }
    std::int32_t face = 0;
    if (reader.read_varint(face) != CodecError::none) {
        why = "use_item_on: truncated direction";
        return false;
    }
    if (face < 0 || face > 5) {
        why = "use_item_on: invalid direction " + std::to_string(face);
        return false;
    }
    float cx = 0.0F;
    float cy = 0.0F;
    float cz = 0.0F;
    if (!read_f32_bits(reader, cx) || !read_f32_bits(reader, cy) ||
        !read_f32_bits(reader, cz)) {
        why = "use_item_on: truncated cursor position";
        return false;
    }
    std::uint8_t inside = 0;
    std::uint8_t border = 0;
    if (reader.read_u8(inside) != CodecError::none ||
        reader.read_u8(border) != CodecError::none) {
        why = "use_item_on: truncated hit flags";
        return false;
    }
    std::int32_t sequence = 0;
    if (reader.read_varint(sequence) != CodecError::none) {
        why = "use_item_on: truncated sequence";
        return false;
    }
    if (!reader.empty()) {
        why = "use_item_on: " + std::to_string(reader.remaining()) + " trailing byte(s)";
        return false;
    }
    // 不信任客户端：光标偏移必须是有限值（NaN/Inf 会污染后续放置面计算）。
    if (!std::isfinite(cx) || !std::isfinite(cy) || !std::isfinite(cz)) {
        why = "use_item_on: non-finite cursor position (NaN/Inf)";
        return false;
    }
    out.hand = hand;
    unpack_block_pos(packed, out.x, out.y, out.z);
    out.face = face;
    out.cursor_x = cx;
    out.cursor_y = cy;
    out.cursor_z = cz;
    out.inside_block = (inside != 0);
    out.world_border_hit = (border != 0);
    out.sequence = sequence;
    return true;
}

// ---------------------------------------------------------------------------
//  fix-ignored-recv：0x0B / 0x40 / 0x11 / 0x3C / 0x27 五个 serverbound 包解析
//
//  线缆来源（不是按记忆猜）：protocol.json play.toServer.types 的 packet_* 定义
//  + Paper 反编译包类（ServerboundClientCommandPacket / ServerboundUseItemPacket /
//  ServerboundContainerClickPacket / ServerboundSwingPacket /
//  ServerboundPlayerAbilitiesPacket）。所有解析都对长度严格校验：
//  "截断/多余字节/枚举越界" = 协议错误（调用方断连），语义拒绝不放这里。
// ---------------------------------------------------------------------------
namespace {

/** 严格跳过 HashedStack.ActualItem（已消费 optional presence 之后的实体部分）。 */
bool skip_hashed_actual_item(Reader& reader, std::string& why) {
    // ActualItem = holderRegistry(ITEM) VarInt + VAR_INT count + HashedPatchMap
    std::int32_t item_id = 0;
    std::int32_t count = 0;
    if (reader.read_varint(item_id) != CodecError::none ||
        reader.read_varint(count) != CodecError::none) {
        why = "window_click: truncated HashedStack item/count";
        return false;
    }
    // addedComponents = map(DATA_COMPONENT_TYPE -> INT)，ByteBufCodecs 上限 256。
    std::int32_t added = 0;
    if (reader.read_varint(added) != CodecError::none) {
        why = "window_click: truncated HashedPatchMap added count";
        return false;
    }
    if (added < 0 || added > 256) {
        why = "window_click: HashedPatchMap added count out of range (" +
              std::to_string(added) + ")";
        return false;
    }
    for (std::int32_t i = 0; i < added; ++i) {
        std::int32_t component = 0;
        std::int32_t hash = 0;
        if (reader.read_varint(component) != CodecError::none ||
            reader.read_i32(hash) != CodecError::none) {
            why = "window_click: truncated HashedPatchMap added entry";
            return false;
        }
    }
    // removedComponents = collection(DATA_COMPONENT_TYPE)，上限 256。
    std::int32_t removed = 0;
    if (reader.read_varint(removed) != CodecError::none) {
        why = "window_click: truncated HashedPatchMap removed count";
        return false;
    }
    if (removed < 0 || removed > 256) {
        why = "window_click: HashedPatchMap removed count out of range (" +
              std::to_string(removed) + ")";
        return false;
    }
    for (std::int32_t i = 0; i < removed; ++i) {
        std::int32_t component = 0;
        if (reader.read_varint(component) != CodecError::none) {
            why = "window_click: truncated HashedPatchMap removed entry";
            return false;
        }
    }
    return true;
}

/** 严格跳过一条 HashedStack（optional<ActualItem>，1.21.11 ServerboundContainerClick）。 */
bool skip_hashed_stack(Reader& reader, std::string& why) {
    std::uint8_t present = 0;
    if (reader.read_u8(present) != CodecError::none) {
        why = "window_click: truncated HashedStack presence";
        return false;
    }
    if (present == 0) {
        return true;  // HashedStack.EMPTY
    }
    return skip_hashed_actual_item(reader, why);
}

}  // namespace

bool parse_play_client_command(const PacketView& packet, PlayClientCommand& out,
                               std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int32_t action = 0;
    if (reader.read_varint(action) != CodecError::none) {
        why = "client_command: truncated action";
        return false;
    }
    if (!reader.empty()) {
        why = "client_command: " + std::to_string(reader.remaining()) +
              " trailing byte(s)";
        return false;
    }
    // ServerboundClientCommandPacket.Action：0=PERFORM_RESPAWN 1=REQUEST_STATS。
    if (action < 0 || action > 1) {
        why = "client_command: invalid action ordinal " + std::to_string(action);
        return false;
    }
    out.action = action;
    return true;
}

bool parse_play_use_item(const PacketView& packet, PlayUseItem& out, std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int32_t hand = 0;
    if (reader.read_varint(hand) != CodecError::none) {
        why = "use_item: truncated hand";
        return false;
    }
    if (hand != 0 && hand != 1) {
        why = "use_item: invalid hand ordinal " + std::to_string(hand);
        return false;
    }
    std::int32_t sequence = 0;
    if (reader.read_varint(sequence) != CodecError::none) {
        why = "use_item: truncated sequence";
        return false;
    }
    float yaw = 0.0F;
    float pitch = 0.0F;
    if (!read_f32_bits(reader, yaw) || !read_f32_bits(reader, pitch)) {
        why = "use_item: truncated rotation";
        return false;
    }
    if (!reader.empty()) {
        why = "use_item: " + std::to_string(reader.remaining()) + " trailing byte(s)";
        return false;
    }
    if (!std::isfinite(yaw) || !std::isfinite(pitch)) {
        why = "use_item: non-finite rotation (NaN/Inf)";
        return false;
    }
    out.hand = hand;
    out.sequence = sequence;
    out.yaw = yaw;
    out.pitch = pitch;
    return true;
}

bool parse_play_window_click(const PacketView& packet, PlayWindowClick& out,
                             std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int32_t window_id = 0;
    if (reader.read_varint(window_id) != CodecError::none) {
        why = "window_click: truncated windowId";
        return false;
    }
    std::int32_t state_id = 0;
    if (reader.read_varint(state_id) != CodecError::none) {
        why = "window_click: truncated stateId";
        return false;
    }
    // slotNum 是 i16（ByteBufCodecs.SHORT，大端）。
    std::uint16_t slot_raw = 0;
    if (reader.read_u16(slot_raw) != CodecError::none) {
        why = "window_click: truncated slot";
        return false;
    }
    std::uint8_t button = 0;
    if (reader.read_u8(button) != CodecError::none) {
        why = "window_click: truncated button";
        return false;
    }
    std::int32_t mode = 0;
    if (reader.read_varint(mode) != CodecError::none) {
        why = "window_click: truncated clickType";
        return false;
    }
    if (mode < 0 || mode > 9) {  // ClickType 共 10 种（PICKUP..THROW 之外的扩展未用）
        why = "window_click: invalid clickType ordinal " + std::to_string(mode);
        return false;
    }
    // changedSlots：VarInt count（vanilla 上限 128）+ count×(i16 + HashedStack)。
    std::int32_t changed = 0;
    if (reader.read_varint(changed) != CodecError::none) {
        why = "window_click: truncated changedSlots count";
        return false;
    }
    if (changed < 0 || changed > 128) {
        why = "window_click: changedSlots count out of range (" +
              std::to_string(changed) + ")";
        return false;
    }
    for (std::int32_t i = 0; i < changed; ++i) {
        std::uint16_t slot = 0;
        if (reader.read_u16(slot) != CodecError::none) {
            why = "window_click: truncated changedSlots slot";
            return false;
        }
        // fix-ui-packets：保留槽号（i16 大端），供拒绝时逐槽回 0x14 用。
        out.changed_slot_indices[i] =
            static_cast<std::int32_t>(static_cast<std::int16_t>(slot));
        if (!skip_hashed_stack(reader, why)) {
            return false;
        }
    }
    out.changed_slots = changed;
    // cursorItem：HashedStack（optional<ActualItem>）。
    std::uint8_t cursor_present = 0;
    if (reader.read_u8(cursor_present) != CodecError::none) {
        why = "window_click: truncated cursorItem presence";
        return false;
    }
    if (cursor_present != 0 && !skip_hashed_actual_item(reader, why)) {
        return false;
    }
    if (!reader.empty()) {
        why = "window_click: " + std::to_string(reader.remaining()) +
              " trailing byte(s)";
        return false;
    }
    out.window_id = window_id;
    out.state_id = state_id;
    out.slot = static_cast<std::int16_t>(slot_raw);
    out.button = static_cast<std::int32_t>(button) -
                (button >= 128U ? 256 : 0);  // i8 补码 → 有符号
    out.mode = mode;
    out.changed_slots = changed;
    out.cursor_empty = (cursor_present == 0);
    return true;
}

bool parse_play_arm_animation(const PacketView& packet, PlayArmAnimation& out,
                              std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int32_t hand = 0;
    if (reader.read_varint(hand) != CodecError::none) {
        why = "arm_animation: truncated hand";
        return false;
    }
    if (!reader.empty()) {
        why = "arm_animation: " + std::to_string(reader.remaining()) +
              " trailing byte(s)";
        return false;
    }
    if (hand != 0 && hand != 1) {
        why = "arm_animation: invalid hand ordinal " + std::to_string(hand);
        return false;
    }
    out.hand = hand;
    return true;
}

bool parse_play_abilities(const PacketView& packet, PlayAbilities& out,
                          std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::uint8_t flags = 0;
    if (reader.read_u8(flags) != CodecError::none) {
        why = "abilities: truncated flags";
        return false;
    }
    if (!reader.empty()) {
        why = "abilities: " + std::to_string(reader.remaining()) + " trailing byte(s)";
        return false;
    }
    out.flags = flags;
    return true;
}

bool parse_play_chat_message(const PacketView& packet, PlayChatMessage& out,
                             std::string& why) {
    Reader reader(packet.payload, packet.length);
    // 774 readUtf(256)：字节上限 256*3；字符数（UTF-16）上限 256。
    std::string message;
    if (reader.read_string(message, kPlayMaxChatBytes) != CodecError::none) {
        why = "chat: truncated/oversized message string";
        return false;
    }
    std::size_t units = 0;
    if (!validate_chat_utf8(message, units, why)) {
        why = "chat: " + why;
        return false;
    }
    std::int64_t timestamp_ms = 0;
    std::int64_t salt = 0;
    if (reader.read_i64(timestamp_ms) != CodecError::none ||
        reader.read_i64(salt) != CodecError::none) {
        why = "chat: truncated timestamp/salt";
        return false;
    }
    std::uint8_t has_signature = 0;
    if (reader.read_u8(has_signature) != CodecError::none) {
        why = "chat: truncated signature flag";
        return false;
    }
    if (has_signature != 0) {
        // MessageSignature.STREAM_CODEC = 256 字节（Ed25519 签名 + 版本前缀）。
        const std::uint8_t* ignored = nullptr;
        if (reader.read_bytes(256, ignored) != CodecError::none) {
            why = "chat: truncated 256-byte message signature";
            return false;
        }
        (void)ignored;  // 离线模式不验签：只消费字节，保证后续字段对齐
    }
    // LastSeenMessages.Update：VarInt offset + fixed bitset(20 -> ceil(20/8)=3 字节) + u8 checksum
    std::int32_t offset = 0;
    if (reader.read_varint(offset) != CodecError::none) {
        why = "chat: truncated last-seen offset";
        return false;
    }
    const std::uint8_t* bitset = nullptr;
    std::uint8_t checksum = 0;
    if (reader.read_bytes(3, bitset) != CodecError::none ||
        reader.read_u8(checksum) != CodecError::none) {
        why = "chat: truncated last-seen bitset/checksum";
        return false;
    }
    (void)bitset;    // 离线模式没有待确认消息表：消费但不用
    (void)checksum;  // 不验签 -> 不校验 last-seen checksum
    if (!reader.empty()) {
        why = "chat: " + std::to_string(reader.remaining()) + " trailing byte(s)";
        return false;
    }
    out.message = message;
    out.timestamp_ms = timestamp_ms;
    out.salt = salt;
    out.has_signature = (has_signature != 0);
    out.last_seen_offset = offset;
    return true;
}

bool parse_play_chat_command(const PacketView& packet, std::string& out_command,
                             std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::string command;
    if (reader.read_string(command, kPlayMaxChatBytes) != CodecError::none) {
        why = "chat_command: truncated/oversized string";
        return false;
    }
    if (!reader.empty()) {
        why = "chat_command: " + std::to_string(reader.remaining()) + " trailing byte(s)";
        return false;
    }
    std::size_t units = 0;
    if (!validate_chat_utf8(command, units, why)) {
        why = "chat_command: " + why;
        return false;
    }
    out_command = command;
    return true;
}

// fix-recv-more（C9，判据 2）：Serverbound Chat Command Signed(0x07) 解析。
//
// 客户端真实发送点：ClientPacketListener#sendCommand 的**签名分支** —— Brigadier
// 本地解析抛异常（例如只键入 `/tp` 就回车）时发本包（C:hig.java:2163），离线模式
// 同样可达（argumentSignatures 可为空）。
//
// 线缆（protocol.json play.toServer.types.packet_chat_command_signed）：
//   String(256 command) + i64(timestamp) + i64(salt)
//   + VarInt(argumentSignatures count) + count × { String(argumentName) + 256B(signature) }
//   + VarInt(messageCount) + 3B(acknowledged) + i8(checksum)
// 离线模式不验签：签名字节只消费、保证后续字段对齐（绝不因为"签名不合法"断连）。
bool parse_play_chat_command_signed(const PacketView& packet, std::string& out_command,
                                    std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::string command;
    if (reader.read_string(command, kPlayMaxChatBytes) != CodecError::none) {
        why = "chat_command_signed: truncated/oversized command string";
        return false;
    }
    std::size_t units = 0;
    if (!validate_chat_utf8(command, units, why)) {
        why = "chat_command_signed: " + why;
        return false;
    }
    std::int64_t timestamp_ms = 0;
    std::int64_t salt = 0;
    if (reader.read_i64(timestamp_ms) != CodecError::none ||
        reader.read_i64(salt) != CodecError::none) {
        why = "chat_command_signed: truncated timestamp/salt";
        return false;
    }
    // 客户端在有会话密钥时按参数逐个签名；离线/无密钥时 count=0。
    // 上限防刷：0x07 的合法参数数远小于 256（防止恶意 count 触发巨量循环）。
    std::int32_t signature_count = 0;
    if (reader.read_varint(signature_count) != CodecError::none) {
        why = "chat_command_signed: truncated argumentSignatures count";
        return false;
    }
    if (signature_count < 0 || signature_count > 256) {
        why = "chat_command_signed: invalid argumentSignatures count " +
              std::to_string(signature_count);
        return false;
    }
    for (std::int32_t i = 0; i < signature_count; ++i) {
        std::string argument_name;
        if (reader.read_string(argument_name, kPlayMaxChatBytes) != CodecError::none) {
            why = "chat_command_signed: truncated argumentSignatures[" +
                  std::to_string(i) + "] name";
            return false;
        }
        const std::uint8_t* signature = nullptr;
        if (reader.read_bytes(256, signature) != CodecError::none) {
            why = "chat_command_signed: truncated argumentSignatures[" +
                  std::to_string(i) + "] signature";
            return false;
        }
        (void)signature;  // 离线不验签：只消费字节
    }
    // LastSeenMessages.Update 的 messageCount + acknowledged(3B) + checksum(i8)。
    // 离线没有待确认消息表：消费但不用（不校验 checksum，与 0x08 同策略）。
    std::int32_t message_count = 0;
    const std::uint8_t* acknowledged = nullptr;
    std::uint8_t checksum = 0;
    if (reader.read_varint(message_count) != CodecError::none ||
        reader.read_bytes(3, acknowledged) != CodecError::none ||
        reader.read_u8(checksum) != CodecError::none) {
        why = "chat_command_signed: truncated last-seen update";
        return false;
    }
    (void)message_count;
    (void)acknowledged;
    (void)checksum;
    if (!reader.empty()) {
        why = "chat_command_signed: " + std::to_string(reader.remaining()) +
              " trailing byte(s)";
        return false;
    }
    out_command = std::move(command);
    return true;
}

bool parse_play_command_suggestion(const PacketView& packet, std::int32_t& out_id,
                                   std::string& out_text, std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int32_t id = 0;
    if (reader.read_varint(id) != CodecError::none) {
        why = "command_suggestion: truncated id";
        return false;
    }
    // 774 ServerboundCommandSuggestionPacket = readVarInt(id) + readUtf(2048)：
    // 字节上限 2048 字符 × 3；read_string 内部已做严格 UTF-8（拒绝 overlong /
    // 代理区 / >U+10FFFF / 孤立续字节）。
    std::string text;
    if (reader.read_string(text, kPlayMaxSuggestionBytes) != CodecError::none) {
        why = "command_suggestion: truncated/oversized text string";
        return false;
    }
    if (!reader.empty()) {
        why = "command_suggestion: " + std::to_string(reader.remaining()) + " trailing byte(s)";
        return false;
    }
    // readUtf(2048) 的字符数上限是 UTF-16 code unit 数（与 Java readUtf 一致）。
    // 同时拒绝控制字符（与 0x06 chat_command 同策略）：正常客户端不会发送，
    // 拒绝可避免 ESC/NUL/换行注入日志或后续处理。
    bool has_control = false;
    const std::size_t units = utf16_units_and_control_of_valid_utf8(text, has_control);
    if (has_control) {
        why = "command_suggestion: text contains control character";
        return false;
    }
    if (units > kPlayMaxSuggestionChars) {
        why = "command_suggestion: text too long (" + std::to_string(units) + " chars > " +
              std::to_string(kPlayMaxSuggestionChars) + ")";
        return false;
    }
    out_id = id;
    out_text = std::move(text);
    return true;
}

bool play_validate_chat_text(const std::string& text, std::string& why) {
    std::size_t units = 0;
    return validate_chat_utf8(text, units, why);
}

PlayBlockTargetResult play_validate_block_target(const PlayPosition& position,
                                                 const PlayChunkView& view,
                                                 mc_chunk_store* store, int x, int y,
                                                 int z) {
    PlayBlockTargetResult result;
    // 1) 世界高度域：store 段覆盖 y ∈ [-64,319]（24 段 × 16）。
    if (y < -64 || y > 319) {
        result.reason = "y=" + std::to_string(y) + " outside world height [-64,319]";
        return result;
    }
    // 2) store 必须已挂载：未挂载就没有权威世界，绝不能"假装写成功"。
    if (store == nullptr) {
        result.reason = "no chunk store attached (authoritative world unavailable)";
        return result;
    }
    const int cx = x >> 4;  // 算术右移 = floor 除法（负坐标一致）
    const int cz = z >> 4;
    result.chunk_x = cx;
    result.chunk_z = cz;
    // 3) 区块必须已装载（不是全 air 的"未装载"占位）。
    if (mc_store_has_chunk(store, cx, cz) == 0) {
        result.reason = "chunk (" + std::to_string(cx) + "," + std::to_string(cz) +
                        ") not loaded in store";
        return result;
    }
    // 4) 该区块必须已经发给过这个客户端（否则客户端不可能合法交互它）。
    if (view.sent.find(play_chunk_key(cx, cz)) == view.sent.end()) {
        result.reason = "chunk (" + std::to_string(cx) + "," + std::to_string(cz) +
                        ") not sent to this client (outside view distance)";
        return result;
    }
    // 5) 交互距离：与 vanilla 1.21.11 完全一致（Paper 反汇编权威）：
    //    ServerGamePacketListenerImpl.handleUseItemOn → ServerPlayer.
    //    isWithinBlockInteractionRange(pos, 1.0)；
    //    Player.isWithinBlockInteractionRange = AABB(blockPos).distanceToSqr(
    //        getEyePosition()) < (blockInteractionRange + buffer)^2
    //    · eye = 脚 + eye_height（站立 1.62）；
    //    · 距离 = 眼到方块 AABB 的**最近点**距离（不是到方块中心）；
    //    · 上限 = 4.5（Attributes.BLOCK_INTERACTION_RANGE 默认）+ 1.0 = 5.5，严格小于。
    const double eye_x = position.x;
    const double eye_y = position.y + position.eye_height;
    const double eye_z = position.z;
    // AABB(x,y,z) = [x,x+1) × [y,y+1) × [z,z+1)；最近点 = 各轴 clamp(eye, lo, hi)。
    const double nearest_x = std::min(std::max(eye_x, static_cast<double>(x)),
                                      static_cast<double>(x) + 1.0);
    const double nearest_y = std::min(std::max(eye_y, static_cast<double>(y)),
                                      static_cast<double>(y) + 1.0);
    const double nearest_z = std::min(std::max(eye_z, static_cast<double>(z)),
                                      static_cast<double>(z) + 1.0);
    const double ddx = eye_x - nearest_x;
    const double ddy = eye_y - nearest_y;
    const double ddz = eye_z - nearest_z;
    const double distance_sq = ddx * ddx + ddy * ddy + ddz * ddz;
    const double distance = std::sqrt(distance_sq);
    result.distance = distance;
    const double limit_sq = kPlayBlockInteractionMax * kPlayBlockInteractionMax;
    if (!(distance_sq < limit_sq)) {
        char buf[200] = {};
        std::snprintf(buf, sizeof(buf),
                      "too far from player: eye->block AABB %.3f blocks >= limit %.1f "
                      "(eye %.2f,%.2f,%.2f feet %.2f,%.2f,%.2f)",
                      distance, kPlayBlockInteractionMax, eye_x, eye_y, eye_z, position.x,
                      position.y, position.z);
        result.reason = buf;
        return result;
    }
    result.status = PlayBlockTargetStatus::ok;
    return result;
}

std::uint32_t play_store_read_block(mc_chunk_store* store, int x, int y, int z) {
    if (store == nullptr) {
        return 0;
    }
    return mc_store_get(store, x, y, z);
}

// ---------------------------------------------------------------------------
//  N5：放置目标可替换校验（语义/规则见 play_state.h 的同名声明）。
//
//  数据表 = build-time NMS 探针产物 native/gen/block_replaceable.gen.cpp：
//    mc_reg_gen_state_replaceable          —— 无参 canBeReplaced()（逐 state 1 bit）
//    mc_reg_gen_state_ctx_self(state,face) —— item=本方块物品，该面为真的上下文判定
//    mc_reg_gen_state_ctx_foreign(state,face) —— item=外来方块（STONE 代表）
//  0 命中/越界一律按"不可替换"（保守拒绝，绝不默认放行）。
// ---------------------------------------------------------------------------
extern "C" {
int mc_reg_gen_state_replaceable(std::uint32_t state);
int mc_reg_gen_state_ctx_self(std::uint32_t state, std::uint32_t face);
int mc_reg_gen_state_ctx_foreign(std::uint32_t state, std::uint32_t face);
}

bool play_place_replaces_hit(std::uint32_t hit_state, std::uint32_t held_state, std::uint32_t face) noexcept {
    if (hit_state == 0 || held_state == 0 || mc_reg_gen_state_ctx_foreign(hit_state, face) == 0) return false;
    const auto hit = mc_reg_block_of_state_exact(hit_state);
    const auto held = mc_reg_block_of_state_exact(held_state);
    if (hit == held || hit >= mc_reg_block_count() || held >= mc_reg_block_count()) return false;
    const auto* key = mc_reg_block_name(hit);
    if (!key) return false;
    const std::string_view name(key);
    return name != "air" && name != "void_air" && name != "cave_air";
}

bool play_place_target_replaceable(std::uint32_t target_state,
                                   std::uint32_t held_block_state,
                                   std::uint32_t face, std::string& why) {
    why.clear();
    if (face > 5U) {
        why = "invalid clicked face " + std::to_string(face) + " (expected 0..5)";
        return false;
    }
    // 1) 无参 canBeReplaced()：空气/草/水/火焰/雪层/藤蔓…（Bukkit isReplaceable 同一数据）。
    if (mc_reg_gen_state_replaceable(target_state) != 0) {
        return true;
    }
    // 2) 外来方块上下文：sculk_vein/glow_lichen 等可被任意方块替换。
    if (mc_reg_gen_state_ctx_foreign(target_state, face) != 0) {
        return true;
    }
    // 3) 同类合并：主手物品方块 == 目标方块，且该面在「本方物品」上下文下为真。
    if (held_block_state != 0U &&
        mc_reg_block_of_state(held_block_state) ==
            mc_reg_block_of_state(target_state) &&
        mc_reg_gen_state_ctx_self(target_state, face) != 0) {
        return true;
    }
    const std::uint32_t block_index = mc_reg_block_of_state(target_state);
    const char* block_name = mc_reg_block_name(block_index);
    why = "target state " + std::to_string(target_state) + " (" +
          (block_name != nullptr ? block_name : "?") +
          ") is NOT replaceable (canBeReplaced()=false, context face=" +
          std::to_string(face) + " self/foreign=false; held_block_state=" +
          std::to_string(held_block_state) +
          "): refusing to overwrite a non-replaceable block";
    return false;
}

// 网络层唯一的 store 写锁（放块 / 红石交互 / 回滚共用）：store 的段指针缓存与
// store_find_chunk 缓存不是多生产者安全的，两个写者并发会破坏它们。
std::mutex& play_store_write_mutex() {
    static std::mutex write_mutex;
    return write_mutex;
}

PlayStoreWriteResult play_store_write_block(mc_chunk_store* store, int x, int y, int z,
                                            std::uint32_t expected_state, std::uint32_t state,
                                            const PlayPlaceEventContext* place,
                                            std::int32_t actor_entity_id) {
    PlayStoreWriteResult result;
    if (store == nullptr) {
        result.reason = "no chunk store attached";
        return result;
    }
    if (state > 0xFFFFU) {
        result.reason = "state id " + std::to_string(state) + " exceeds u16 store range";
        return result;
    }
    // 进程内串行化：store 段指针/store_find_chunk 缓存不是多生产者安全的；
    // 网络层所有 store 写都经这一把锁（与宿主 tick 的并发窗口见交付记录"遗留"）。
    // G2：锁提为命名空间级函数——红石交互（play_redstone_toggle_block）与放块
    // 是同一把锁的两个入口，不能各自持锁（否则两个写者会并发破坏段指针缓存）。
    std::lock_guard<std::mutex> guard(play_store_write_mutex());
    result.old_state = mc_store_get(store, x, y, z);
    if (result.old_state != expected_state) {
        result.reason = "target changed before block write";
        return result;
    }
    if (result.old_state == state) {
        // 无变化：不写、不发事件（避免制造一条无意义的 EV_BLOCK2）。
        result.ok = true;
        result.changed = false;
        return result;
    }
    // A-7 的"静默写"同款原语：直接把 state 写进权威段 + 只刷新该段指针槽
    // （docs/contracts/store-view-v2.md §7）。**不走 mc_store_set+commit**：
    //   · commit 会经 store 绑定的 bridge 指针推 EV_BLOCK2，而宿主在 hold 窗口前
    //     已经 mc_bridge_destroy（main.cpp 顺序，本模块写域外）——store->bridge
    //     会变成悬垂指针；
    //   · 因此这里只在 mc_bridge_current() != nullptr 时由网络层亲自推事件，
    //     桥销毁后自然停止，绝不触碰悬垂指针。
    using mc::containers::Kind;
    if (mc::containers::kind_of_state(expected_state) != Kind::none ||
        mc::containers::kind_of_state(state) != Kind::none) {
        result.reason = "managed block requires its repository transaction";
        return result;
    }
    if (mc::store_detail::compare_exchange(store, x, y, z, expected_state, state) == 0) {
        result.reason = "block changed or store rejected the write";
        return result;
    }
    // P0 持久化接线：写成功 -> 登记脏区块（O(1)、线程安全、**不写盘**）。
    // 落盘只发生在停服清理链 / Java World.save()，不在 tick 路径。
    (void)mc_world_dirty_mark_block_dim(mc_store_dimension(store), x, y, z);
    // 事件打包（两种类型共用同一坐标公式；互斥、一条写入只推一条事件）：
    //   · place == nullptr → EV_BLOCK2_WIDE(type=5)：a=宽坐标；b=新 state；reserved=写前 state。
    //     与 store.cpp 的 commit 逐字段一致（契约 event-dual-decode-v1 §1），
    //     Java 侧派发 BlockBreakEvent（破块 / Java 直写 / 覆盖层 commit 共用）。
    //   · place != nullptr → EV_BLOCK_PLACE_WIDE(type=6)：a=宽坐标；b/reserved 与 type=4
    //     完全同义（entity_id / item_id / face / item_remaining，P1-14）。
    //     Java 侧据此派发真实 BlockPlaceEvent（含 Player/ItemStack/BlockFace 上下文）。
    //   · P0 坐标修复：a 是 u64，宽坐标 x:26|z:26|（y+64):9 —— 不再有 x&63/z&63 截断；
    //     旧 type=3/4（6 位坐标）保留为 legacy，append-only 不改变其语义。
    //   · 插件取消仍由 A-7 回滚前值；客户端纠正在连接线程的 sweep 里完成。
    mc_bridge* bridge = mc_bridge_current();
    if (bridge != nullptr) {
        // 网络破块/放块是**真实玩家动作**：始终走宽坐标 type 5/6（a[61] 来源标记=1），
        // 即使坐标恰在 legacy 6 位窗口内也不用 type 3/4 —— 下游 Interact 取消 /
        // setDropItems(false) 抑制需要来源标记与真实坐标（P0）。
        const std::uint64_t packed_pos = mc_bridge_pack_block_pos(x, y, z, true);
        mc_event ev{};
        if (place == nullptr) {
            ev.type = MC_EV_BLOCK2_WIDE;
            ev.a = packed_pos;
            ev.b = static_cast<std::uint64_t>(state);
            // append-only 玩家身份扩展：reserved 低 16 位仍是应用前旧 state（逐位不变），
            // 高 16..47 位 = 此次破块的玩家网络实体 id（i32；<=0 = 未知 → 0）。
            // Java Bootstrap 据此用 PlayerRegistry.get(entityId) 构造真实
            // BlockBreakEvent.getPlayer()（0 = 回退"唯一在线玩家"启发式，不伪造）。
            const std::uint64_t actor_bits =
                (actor_entity_id > 0)
                    ? (static_cast<std::uint64_t>(
                           static_cast<std::uint32_t>(actor_entity_id)) &
                       0xFFFFFFFFULL)
                    : 0ULL;
            ev.reserved = (static_cast<std::uint64_t>(result.old_state) & 0xFFFFULL) |
                          (actor_bits << 16U);
        } else {
            // 位域常量与 Java Bootstrap.drainEvents / EventRing.EV_BLOCK_PLACE 一一对应。
            constexpr std::uint64_t kItemBits = 16U;
            constexpr std::uint64_t kFaceBits = 3U;
            constexpr std::uint64_t kRemainBits = 12U;
            constexpr std::uint64_t kItemShift = 16U;
            constexpr std::uint64_t kFaceShift = kItemShift + kItemBits;   // 32
            constexpr std::uint64_t kRemainShift = kFaceShift + kFaceBits; // 35
            constexpr std::uint64_t kEntityShift = 16U;
            const std::uint64_t item_bits =
                (place->item_id < 0)
                    ? 0xFFFFULL  // 未知 item（无 item 形态）：显式哨兵，不冒充 0=air
                    : (static_cast<std::uint64_t>(place->item_id) & 0xFFFFULL);
            const std::uint64_t face_bits =
                (place->face < 0) ? 0ULL
                                  : (static_cast<std::uint64_t>(place->face) & 0x7ULL);
            const std::uint64_t remain_bits =
                static_cast<std::uint64_t>(place->item_remaining < 0
                                               ? 0
                                               : (place->item_remaining > 0xFFF
                                                      ? 0xFFF
                                                      : place->item_remaining)) &
                ((1ULL << kRemainBits) - 1ULL);
            ev.type = MC_EV_BLOCK_PLACE_WIDE;
            ev.a = packed_pos;
            ev.b = (static_cast<std::uint64_t>(state) & 0xFFFFULL) |
                   (item_bits << kItemShift) | (face_bits << kFaceShift) |
                   (remain_bits << kRemainShift);
            ev.reserved = (static_cast<std::uint64_t>(result.old_state) & 0xFFFFULL) |
                          ((static_cast<std::uint64_t>(
                                static_cast<std::uint32_t>(place->entity_id)) &
                            0xFFFFFFFFULL)
                           << kEntityShift);
        }
        // The player can travel before the tick thread drains this record.
        // Preserve the source dimension in reserved[48..49] alongside the
        // old state and entity id. Legacy and primary records remain zero.
        const int dim = mc_store_dimension(store);
        if (dim == 1 || dim == 2) ev.reserved |= static_cast<std::uint64_t>(dim) << 48;
        mc_bridge_push_event(bridge, &ev);
        result.event_queued = true;
    }
    // P1-13：方块变更登记（连接线程，线程安全固定环）。tick 线程在
    // play_light_flush() 通知方块刻引擎，并按光照变化发 0x2F。
    play_light_mark_change_dim(mc_store_dimension(store), x, y, z, result.old_state, state);
    result.ok = true;
    result.changed = true;
    return result;
}

bool play_store_write_state_silent(mc_chunk_store* store, int x, int y, int z,
                                   std::uint32_t expected_state, std::uint32_t state) {
    if (store == nullptr || state > 0xFFFFU || expected_state > 0xFFFFU) {
        return false;
    }
    std::lock_guard<std::mutex> guard(play_store_write_mutex());
    const std::uint32_t current = mc_store_get(store, x, y, z);
    if (current != expected_state) {
        return current == state;  // 已被其它写者改成目标态：视为成功；否则拒绝
    }
    if (current == state) {
        return true;
    }
    using mc::containers::Kind;
    if (mc::containers::kind_of_state(current) != Kind::none ||
        mc::containers::kind_of_state(state) != Kind::none) {
        return false;  // 托管容器必须走 repository 事务
    }
    if (mc::store_detail::compare_exchange(store, x, y, z, expected_state, state) == 0) {
        return false;
    }
    (void)mc_world_dirty_mark_block_dim(mc_store_dimension(store), x, y, z);
    return true;
}

std::int64_t play_set_bed_occupied(mc_chunk_store* store, int x, int y, int z,
                                   std::uint32_t head, std::uint32_t foot, bool occupied) {
    if (!store || mc_store_dimension(store) != 0 || !beds::is_bed(head) || !beds::is_bed(foot) ||
        mc_reg_block_of_state_exact(head) != mc_reg_block_of_state_exact(foot) ||
        beds::property(head, "part") != "head" || beds::property(foot, "part") != "foot" ||
        beds::property(head, "facing") != beds::property(foot, "facing") ||
        beds::property(head, "occupied") != (occupied ? "false" : "true") ||
        beds::property(foot, "occupied") != (occupied ? "false" : "true")) return 0;
    const auto facing = beds::property(head, "facing");
    for (const auto& dir : beds::kDirections) {
        if (facing != dir.name) continue;
        PairedBlock pair{x, y, z, x - dir.x, y, z - dir.z, head, 0U, foot, 0U, 0};
        if (!pair.loaded(store)) return 0;
        const auto id = mc_reg_block_of_state_exact(head);
        const char* keys[] = {"facing", "occupied", "part"};
        const char* values[] = {dir.name, occupied ? "true" : "false", "head"};
        pair.after = mc_reg_state_of(id, keys, values, 3);
        values[2] = "foot";
        pair.other_after = mc_reg_state_of(id, keys, values, 3);
        if (!pair.after || !pair.other_after || pair.after == head || pair.other_after == foot) return 0;
        if (!occupied) {
            // Commands/plugins may have removed just one half. Release the
            // surviving half only while its exact occupied state still matches.
            const auto now_head = mc_store_get(store, x, y, z);
            const auto now_foot = mc_store_get(store, pair.other_x, y, pair.other_z);
            if (head != now_head && foot != now_foot) return 0;
            if (head != now_head) pair.before = pair.after = now_head;
            if (foot != now_foot) pair.other_before = pair.other_after = now_foot;
        }
        if (!pair.commit(store)) return 0;
        // The occupied bit does not change lighting.
        if (pair.before != pair.after) play_broadcast_block_update(x, y, z, pair.after, 0);
        if (pair.other_before != pair.other_after) {
            play_broadcast_block_update(pair.other_x, y, pair.other_z, pair.other_after, 0);
        }
        return (static_cast<std::int64_t>(pair.after) << 32) | pair.other_after;
    }
    return 0;
}

int play_adjust_respawn_anchor(mc_chunk_store* store, int dim, int x, int y, int z,
                               std::uint32_t expected, int delta) {
    if (!store || dim < 0 || dim > 2 || mc_store_dimension(store) != dim ||
        (delta != 1 && (delta != -1 || dim != 1)) || expected > 0xffffU) return -1;
    const auto block = mc_reg_block_of_state(expected);
    const char* name = block < mc_reg_block_count() ? mc_reg_block_name(block) : nullptr;
    if (!name || std::strcmp(name, "respawn_anchor") != 0) return -1;
    const char* keys[1]{};
    const char* vals[1]{};
    if (mc_reg_state_props(expected, keys, vals, 1) != 1 || !keys[0] || !vals[0] ||
        std::strcmp(keys[0], "charges") != 0 || vals[0][0] < '0' || vals[0][0] > '4' ||
        vals[0][1] != 0) return -1;
    const int next = vals[0][0] - '0' + delta;
    if (next < 0 || next > 4) return -1;
    const char text[2] = {static_cast<char>('0' + next), 0};
    vals[0] = text;
    const auto updated = mc_reg_state_of(block, keys, vals, 1);
    if (!updated || updated == expected || updated > 0xffffU || mc_reg_block_of_state(updated) != block) {
        return -1;
    }
    {
        std::lock_guard<std::mutex> guard(play_store_write_mutex());
        if (!mc_store_chunk_is_loaded(store, x >> 4, z >> 4) ||
            !mc::store_detail::compare_exchange(store, x, y, z, expected, updated)) return -1;
        (void)mc_world_dirty_mark_block_dim(dim, x, y, z);
    }
    // The light queue uses the host's primary store. Never enqueue a Nether
    // coordinate there, or a respawn would modify the overworld at the same xyz.
    if (dim != 0 || store == mc_store_current()) play_light_mark_change_dim(dim, x, y, z, expected, updated);
    play_broadcast_block_update(x, y, z, updated, dim);
    return static_cast<int>(updated);
}

// ---------------------------------------------------------------------------
//  G2：右键交互（拉杆 / 按钮）—— Interact Block 语义
//
//  为什么在网络层做而不是 acceptor 里做：这里能复用 play_state 的 store 写锁、
//  play_light_mark_change（-> tick 线程通知方块刻引擎并更新光照）与
//  play_broadcast_block_update（0x08 广播），保证"拉杆状态 -> 世界 -> 所有客户端"
//  走与放块/破块同一条权威路径。
//
//  语义（来自 paper-1.21.11.jar 反汇编）：
//    · LeverBlock.useWithoutItem → pull()：powered 取反，updateNeighbours；
//    · ButtonBlock.useWithoutItem → press()：powered=true + scheduleTick(20)；
//      已按下时返回 CONSUME 但不动作；
//    · 交互**不**派发 EV_BLOCK2/EV_BLOCK_PLACE（不是破块/放块；派发会让 Java 侧
//      误发 BlockBreakEvent/BlockPlaceEvent）。Bukkit PlayerInteractEvent 的接线
//      只在放块/破块事件管道上（Java 侧改动越出写域）—— 明确否决，见 redstone.h。
//
//  返回 true = 命中拉杆/按钮且已消费本次右键（*out_new 为切换后 state；没有实际
//  变化时 == *out_old）；false = 不是可交互红石元件（调用方按原"放块"路径继续）。
// ---------------------------------------------------------------------------
bool play_redstone_toggle_block(mc_chunk_store* store, int x, int y, int z,
                                std::uint32_t* out_old, std::uint32_t* out_new) {
    if (store == nullptr) return false;
    std::uint32_t old_state = 0;
    std::uint32_t new_state = 0;
    bool handled = false;
    bool written = false;
    {
        std::lock_guard<std::mutex> guard(play_store_write_mutex());
        old_state = mc_store_get(store, x, y, z);
        if (mc_redstone_interact(store, x, y, z, &new_state) != 1) {
            return false;
        }
        handled = true;
        if (new_state != old_state) {
            if (mc_store_apply_silent(store, x, y, z, new_state) != 0) {
                written = true;
            } else {
                // 写失败（未装载/坐标非法）：保持旧 state，不广播不标脏。
                new_state = old_state;
            }
        }
    }
    if (written) {
        // P0 持久化接线：拉杆/按钮状态写成功 -> 登记脏区块（不写盘）。
        (void)mc_world_dirty_mark_block_dim(mc_store_dimension(store), x, y, z);
        // 光照 dirty + 方块更新广播（与 host_bu_observer 对规则写入做的一致）。
        // 引擎侧：play_light_flush 会在本 tick 末把这条变更 notify 给方块刻引擎，
        // 下一 tick 由红石线/灯规则结算（与玩家放块的 1 tick 延迟一致）。
        play_light_mark_change_dim(mc_store_dimension(store), x, y, z, old_state, new_state);
        play_broadcast_block_update(x, y, z, new_state, mc_store_dimension(store));
    }
    if (out_old != nullptr) *out_old = old_state;
    if (out_new != nullptr) *out_new = new_state;
    return handled;
}

// ===========================================================================
//  A3（R4 真 bug 修复）：右键方块交互分类 + 可开合方块状态切换
//
//  背景：vanilla `UseItemOn` 顺序是"先对方块交互（useInteractedBlock）→ 交互返回
//  SUCCESS/CONSUME 时不再使用物品、也不放置方块"。旧实现只接拉杆/按钮，其他方块
//  全部落到"放块"路径 → 右键箱子会在箱顶再放一个箱子，容器 GUI 永远打不开。
//
//  这里只做"分类"（决定是否消费本次右键），真正的容器包编码在
//  append_play_open_window_chest / append_play_window_items_local_slots。
//  拉杆/按钮仍由既有 play_redstone_toggle_block 处理（本函数对它们返回 none）。
// ===========================================================================
namespace {

/** 方块名（字母序 blockIndex 反解后的真实注册名）是否等于 name。 */
bool interaction_name_is(const char* name, const char* want) {
    return name != nullptr && std::strcmp(name, want) == 0;
}

/** 方块名是否以 suffix 结尾（用于 "_door"/"_trapdoor"/"_fence_gate"/"_shulker_box"）。 */
bool interaction_name_ends_with(const char* name, const char* suffix) {
    if (name == nullptr || suffix == nullptr) {
        return false;
    }
    const std::size_t name_len = std::strlen(name);
    const std::size_t suffix_len = std::strlen(suffix);
    if (suffix_len == 0 || name_len < suffix_len) {
        return false;
    }
    return std::strcmp(name + (name_len - suffix_len), suffix) == 0;
}

/**
 * 切换 `open`，并从同一份属性生成门的另一半状态（不写 store）。
 */
bool interaction_toggle_open_state(std::uint32_t state, std::uint32_t& toggled,
                                   std::uint32_t& other_half, int& other_dy) {
    const std::uint32_t block = mc_reg_block_of_state(state);
    if (block >= mc_reg_block_count()) {
        return false;
    }
    constexpr std::uint32_t kMaxProps = 8;
    const char* keys[kMaxProps] = {};
    const char* vals[kMaxProps] = {};
    const std::uint32_t count = mc_reg_state_props(state, keys, vals, kMaxProps);
    if (count == 0U || count > kMaxProps) {
        return false;
    }
    bool found_open = false;
    std::uint32_t half_index = count;
    for (std::uint32_t i = 0; i < count; ++i) {
        if (keys[i] == nullptr || vals[i] == nullptr) {
            continue;
        }
        if (std::strcmp(keys[i], "half") == 0) {
            half_index = i;
        } else if (std::strcmp(keys[i], "open") == 0) {
            vals[i] = std::strcmp(vals[i], "true") == 0 ? "false" : "true";
            found_open = true;
        }
    }
    if (!found_open) {
        return false;
    }
    toggled = mc_reg_state_of(block, keys, vals, count);
    if (toggled == state || toggled == 0U || mc_reg_block_of_state(toggled) != block) {
        return false;
    }
    if (half_index != count && interaction_name_ends_with(mc_reg_block_name(block), "_door")) {
        const bool lower = std::strcmp(vals[half_index], "lower") == 0;
        vals[half_index] = lower ? "upper" : "lower";
        other_half = mc_reg_state_of(block, keys, vals, count);
        other_dy = lower ? 1 : -1;
    }
    return true;
}

} // namespace

PlayBlockInteractionKind play_classify_block_interaction(std::uint32_t state) {
    if (state == 0U) {
        return PlayBlockInteractionKind::none;  // air：没有方块可交互
    }
    const std::uint32_t block = mc_reg_block_of_state(state);
    if (block >= mc_reg_block_count()) {
        return PlayBlockInteractionKind::none;
    }
    const char* const name = mc_reg_block_name(block);
    if (name == nullptr || name[0] == '\0') {
        return PlayBlockInteractionKind::none;
    }
    // 箱子族（27 槽容器 GUI）：chest / trapped_chest / barrel / shulker_box
    // （MenuType.GENERIC_9X3 / SHULKER_BOX；B1a 把木桶与潜影盒从 container_other 提升为真实容器）。
    if (interaction_name_is(name, "chest") ||
        interaction_name_is(name, "ender_chest") ||
        interaction_name_is(name, "trapped_chest") ||
        interaction_name_is(name, "barrel") ||
        interaction_name_is(name, "shulker_box") ||
        interaction_name_ends_with(name, "_shulker_box")) {
        return PlayBlockInteractionKind::chest;
    }
    // P1（5.5）：工作台 —— CraftingMenu（10 容器槽 + 36 玩家槽 = 46 窗口槽）。
    if (interaction_name_is(name, "crafting_table")) {
        return PlayBlockInteractionKind::crafting_table;
    }
    // P1（5.4）：熔炉族 —— AbstractFurnaceMenu（3 容器槽 + 36 玩家槽 = 39 窗口槽）；
    // 三种方块只有 MenuType/标题/烧炼时长不同（见 play_state.h 常量）。
    if (interaction_name_is(name, "furnace") ||
        interaction_name_is(name, "blast_furnace") ||
        interaction_name_is(name, "smoker")) {
        return PlayBlockInteractionKind::furnace;
    }
    // 手工可开合方块：木/铜门、木/铜活板门、栅栏门。铁门/铁活板门必须红石，
    // 手工右键在 vanilla 里返回 PASS（随后走物品使用）→ 不在这里消费。
    const bool is_door = interaction_name_ends_with(name, "_door") &&
                         !interaction_name_is(name, "iron_door");
    const bool is_trapdoor = interaction_name_ends_with(name, "_trapdoor") &&
                             !interaction_name_is(name, "iron_trapdoor");
    const bool is_fence_gate = interaction_name_ends_with(name, "_fence_gate");
    if (is_door || is_trapdoor || is_fence_gate) {
        return PlayBlockInteractionKind::openable;
    }
    // 其它容器/交互方块：交互消费（GUI 未实现，明确只消费、不放置物品）。
    static const char* const kContainerNames[] = {
        "dispenser",
        "dropper",          "hopper",            "brewing_stand",
        "enchanting_table", "anvil",
        "chipped_anvil",    "damaged_anvil",     "smithing_table",
        "cartography_table", "loom",             "stonecutter",
        "grindstone",       "lectern",           "beacon",
        "crafter",          "command_block",     "chain_command_block",
        "repeating_command_block", "jigsaw",     "structure_block",
        "vault",            "decorated_pot",
    };
    for (const char* container : kContainerNames) {
        if (interaction_name_is(name, container)) {
            return PlayBlockInteractionKind::container_other;
        }
    }
    return PlayBlockInteractionKind::none;
}

// P1（5.4）：熔炉族 GUI 参数（MenuType 注册 id / 标题键 / 标准烧炼时长）。
// 名字→参数的三条映射全部来自 build/tmp/decompiled 的 1.21.11 反编译产物：
//   MenuType.java（FURNACE=14 / BLAST_FURNACE=10 / SMOKER=22 的 register 顺序）
//   AbstractFurnaceCallback / AbstractFurnaceBlockEntity（BURN_TIME_STANDARD=200；
//   高炉/烟熏器的 AbstractFurnaceBlockEntity 子类构造传入 cookTime=100）。
bool play_furnace_menu_info(std::uint32_t state, std::int32_t* out_menu_type,
                            const char** out_title_key, std::int32_t* out_cook_ticks) {
    if (state == 0U) {
        return false;
    }
    const std::uint32_t block = mc_reg_block_of_state(state);
    if (block >= mc_reg_block_count()) {
        return false;
    }
    const char* const name = mc_reg_block_name(block);
    if (name == nullptr) {
        return false;
    }
    if (std::strcmp(name, "furnace") == 0) {
        if (out_menu_type != nullptr) *out_menu_type = kPlayMenuTypeFurnace;
        if (out_title_key != nullptr) *out_title_key = "container.furnace";
        if (out_cook_ticks != nullptr) *out_cook_ticks = kPlayFurnaceCookTicksFurnace;
        return true;
    }
    if (std::strcmp(name, "blast_furnace") == 0) {
        if (out_menu_type != nullptr) *out_menu_type = kPlayMenuTypeBlastFurnace;
        if (out_title_key != nullptr) *out_title_key = "container.blast_furnace";
        if (out_cook_ticks != nullptr) {
            *out_cook_ticks = kPlayFurnaceCookTicksBlastFurnace;
        }
        return true;
    }
    if (std::strcmp(name, "smoker") == 0) {
        if (out_menu_type != nullptr) *out_menu_type = kPlayMenuTypeSmoker;
        if (out_title_key != nullptr) *out_title_key = "container.smoker";
        if (out_cook_ticks != nullptr) *out_cook_ticks = kPlayFurnaceCookTicksSmoker;
        return true;
    }
    return false;
}

bool play_toggle_open_block(mc_chunk_store* store, int x, int y, int z,
                            std::uint32_t* out_old, std::uint32_t* out_new) {
    return play_toggle_open_block_if(store, x, y, z, 0, 0, out_old, out_new);
}

bool play_toggle_open_block_if(mc_chunk_store* store, int x, int y, int z,
                               std::uint32_t expected, std::uint32_t expected_neighbor,
                               std::uint32_t* out_old, std::uint32_t* out_new) {
    if (!store) return false;
    const int dimension = mc_store_dimension(store);
    const auto old_state = play_store_read_block(store, x, y, z);
    if ((expected && old_state != expected) ||
        play_classify_block_interaction(old_state) != PlayBlockInteractionKind::openable) return false;
    std::uint32_t new_state = 0;
    std::uint32_t other_after = 0;
    int dy = 0;
    if (!interaction_toggle_open_state(old_state, new_state, other_after, dy)) return false;

    std::uint32_t other_before = 0;
    if (dy) {
        const int neighbor_y = y + dy;
        other_before = play_store_read_block(store, x, neighbor_y, z);
        if (expected && other_before != expected_neighbor) return false;
        // Only a matching door with the opposite half inherits facing, open and hinge.
        bool matching = false;
        if (mc_reg_block_of_state_exact(other_before) == mc_reg_block_of_state_exact(old_state)) {
            const char* keys[8]{};
            const char* vals[8]{};
            const auto size = mc_reg_state_props(other_before, keys, vals, 8);
            for (std::uint32_t i = 0; i < size && i < 8; ++i) {
                if (keys[i] && vals[i] && std::strcmp(keys[i], "half") == 0 &&
                    std::strcmp(vals[i], dy > 0 ? "upper" : "lower") == 0) {
                    matching = true;
                    break;
                }
            }
        }
        if (!matching) other_after = other_before;
        const PairedBlock pair{x, y, z, x, neighbor_y, z, old_state, new_state,
                               other_before, other_after, dimension};
        if (!pair.commit(store)) return false;
    } else {
        std::lock_guard<std::mutex> guard(play_store_write_mutex());
        if (!mc::store_detail::compare_exchange(store, x, y, z, old_state, new_state)) return false;
        (void)mc_world_dirty_mark_block_dim(dimension, x, y, z);
    }
    // OPEN affects neither opacity nor emission. Publish committed changes after the write lock.
    play_light_mark_change_dim(dimension, x, y, z, old_state, new_state, false);
    play_broadcast_block_update(x, y, z, new_state, dimension);
    if (dy && other_before != other_after) {
        play_light_mark_change_dim(dimension, x, y + dy, z, other_before, other_after, false);
        play_broadcast_block_update(x, y + dy, z, other_after, dimension);
    }
    if (out_old) *out_old = old_state;
    if (out_new) *out_new = new_state;
    return true;
}

// L-P3-04：产品构建不编译该符号（避免误用把放置写死成 stone）；自检构建
// -DMCCHAJIAN_SELFTEST=ON 才编入。见 play_state.h 的说明。
#if defined(MCCHAJIAN_SELFTEST)
std::uint32_t play_default_place_state(std::string* name_out) {
    // 任务允许的简化：inventory/held item 未实现 → 用默认方块，但必须**明确**
    // 报告用了什么，不能静默假装读了客户端手持物。
    std::int32_t stone = mc_reg_find_block("stone");
    if (stone < 0) {
        stone = mc_reg_find_block("minecraft:stone");
    }
    if (stone < 0) {
        if (name_out != nullptr) {
            name_out->clear();
        }
        return 0;  // registry 不可用：返回 air，绝不编造 state id
    }
    const std::uint32_t state = mc_reg_block_default_state(static_cast<std::uint32_t>(stone));
    if (name_out != nullptr) {
        const char* name = mc_reg_block_name(static_cast<std::uint32_t>(stone));
        *name_out = (name != nullptr) ? name : "";
    }
    return state;
}
#endif

void append_play_block_update(WriteBuffer& out, int x, int y, int z,
                              std::uint32_t state_id) {
    WriteBuffer payload;
    payload.append_i64(pack_block_pos(x, y, z));
    payload.append_varint(static_cast<std::int32_t>(state_id & 0x7FFFFFFFU));
    packet_append(out, kPlayClientboundBlockUpdate, payload.data(), payload.size());
}

void append_play_block_changed_ack(WriteBuffer& out, std::int32_t sequence) {
    WriteBuffer payload;
    payload.append_varint(sequence);
    packet_append(out, kPlayClientboundBlockChangedAck, payload.data(), payload.size());
}

// Block Destruction(0x05)：破坏进度动画。
//   线缆（protocol.json packet_block_break_animation + javap 双向确认）：
//     VarInt(entity_id) + i64(packed BlockPos) + writeByte(destroyStage)
//   destroyStage 是 **i8**：0..9 = 进度，-1 = 清除。这里按 u8 低 8 位写，-1 → 0xFF。
void append_play_block_destruction(WriteBuffer& out, std::int32_t entity_id, int x, int y,
                                   int z, std::int32_t stage) {
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_i64(pack_block_pos(x, y, z));
    payload.append_u8(static_cast<std::uint8_t>(stage & 0xFF));
    packet_append(out, kPlayClientboundBlockDestruction, payload.data(), payload.size());
}

// ---------------------------------------------------------------------------
//  实体战斗反馈（0x19 / 0x29 / 0x42）—— 字段顺序与 Paper write() 逐条一致
//  （卡片/语义见 play_state.h 对应声明；这里只做线缆编码，不伪造数据）
// ---------------------------------------------------------------------------
void append_play_damage_event(WriteBuffer& out, std::int32_t entity_id,
                              std::int32_t source_type_id, std::int32_t source_cause_id,
                              std::int32_t source_direct_id) {
    WriteBuffer payload;
    payload.append_varint(entity_id);
    // Holder<DamageType>：DamageType.STREAM_CODEC = 注册表 id VarInt（no +1；与
    // ParticleTypes/SoundEvent 的 holder 编法不同，反编译 write() 逐字节确认）。
    payload.append_varint(source_type_id);
    // writeOptionalEntityId(buffer, id) = writeVarInt(id + 1)：-1 → 0（空）。
    payload.append_varint(source_cause_id + 1);
    payload.append_varint(source_direct_id + 1);
    // option<Vec3>：FriendlyByteBuf.writeOptional = bool + 3×f64。玩家近战是实体源
    // （DamageSource.sourcePositionRaw() == null）→ 0x00 空，绝不编造命中点。
    payload.append_u8(0x00U);
    packet_append(out, kPlayClientboundDamageEvent, payload.data(), payload.size());
}

void append_play_hurt_animation(WriteBuffer& out, std::int32_t entity_id, float yaw) {
    WriteBuffer payload;
    payload.append_varint(entity_id);
    append_f32_be(payload, yaw);
    packet_append(out, kPlayClientboundHurtAnimation, payload.data(), payload.size());
}

void append_play_death_combat_event(WriteBuffer& out, std::int32_t player_id,
                                    const std::string& message) {
    WriteBuffer payload;
    payload.append_varint(player_id);
    // 匿名 NBT（NbtIo.writeAnyTag：tag.getId() 后直接 tag.write()，根节点**无名字**）。
    // 纯文本组件 = 根 TAG_String；StringTag.write = writeUTF（u16 + modified UTF-8）。
    payload.append_u8(0x08U);
    append_java_modified_utf(payload, message);
    packet_append(out, kPlayClientboundDeathCombatEvent, payload.data(), payload.size());
}

void append_play_sound_effect(WriteBuffer& out, std::int32_t sound_registry_id,
                              double x, double y, double z, float volume, float pitch,
                              std::int32_t source, std::int64_t seed) {
    WriteBuffer payload;
    // Holder<SoundEvent>：SoundEvent.STREAM_CODEC = ByteBufCodecs.holder(...)，其 encoder
    // 实测写 VarInt(registry.getIdOrThrow(...) + 1)；0 保留给 Holder.direct（内联声音名）。
    // 因此这里必须 +1，直接写注册表 id 会让客户端取到**前一条**声音。
    payload.append_varint(sound_registry_id + 1);
    payload.append_varint(source);
    // 位置是 1/8 格定点 i32（ClientboundSoundPacket 构造器：dload + ldc 8.0d + dmul + d2i），
    // 不是 f64、也不是整数方块坐标。方块中心传 x+0.5 ⇒ 线缆恰为 8x+4。
    payload.append_i32(static_cast<std::int32_t>(x * 8.0));
    payload.append_i32(static_cast<std::int32_t>(y * 8.0));
    payload.append_i32(static_cast<std::int32_t>(z * 8.0));
    append_f32_be(payload, volume);
    append_f32_be(payload, pitch);
    payload.append_i64(seed);  // 1.21.x 的随机种子字段（readLong，必须写）
    packet_append(out, kPlayClientboundSoundEffect, payload.data(), payload.size());
}

// ===========================================================================
//  0x06 tile_entity_data —— 告示牌编辑确认（update_sign 的唯一真实数据源）
//
//  背景：0x06 在 774 里由服务端在方块实体 NBT 变化时下发；Paper 在 fullbot
//  run7 里只在 3 种场景发过它（写牌 / 结构方块 / jigsaw）。本仓库服务端没有
//  内存方块实体子系统（方块实体数据只在 region 文件的区块 NBT 里，chunk_packet
//  的 blockEntities 段已经按真实 NBT 下发），**运行期唯一能产生新方块实体 NBT
//  的入口就是玩家的 update_sign(0x3B)**；其它方块实体（箱子内容/结构方块配置）
//  没有数据源，不做。
//
//  线缆形态（铁律第四条：Paper 真实抓包逐字节反推，不是记忆值）
//  ---------------------------------------------------------------------------
//  payload = i64(packed BlockPos) + VarInt(BLOCK_ENTITY_TYPE 注册 id) + 网络 NBT
//    · 编解码依据：protocol.json play.toClient.types.packet_tile_entity_data
//      （position + action VarInt + anonOptionalNbt）；
//    · 真实抓包（build/tmp/fullbot/run7 paper conn01，写牌后）：
//        hex = 06 | 0000027fffffdfc5 | 07 | 0a 0a 000a "front_text" …
//      ⇒ action=7（BLOCK_ENTITY_TYPE 注册顺序 = sign，见 chunk_packet.cpp 表），
//        NBT 是**无名 any-tag**：0x0A 根 compound 直接跟条目，**没有** presence bool、
//        **没有**根名；每个嵌套 compound 以 0x00(TAG_End) 结束。
//    · NBT 结构（与 Paper 完全一致；本实现的字节已用脚本与 Paper 抓包逐字节比对
//      通过，见下方 nbt_sign_text_compound）：
//        front_text { has_glowing_text:0B, color:"black",
//                     messages:["t1","t2","t3","t4"] }   ← 4 条字符串，可含空串
//        is_waxed:0B
//        back_text  { 同上，4 条全空串 }（编辑背面时反过来）
//    · 文本为**普通字符串**（162 个 hex 字符的 Paper 消息 = "fullbot"/"sign-test"，
//      不是 JSON），与 update_sign 的 String 字段一致。
//
//  已知边界（诚实）：本函数只把新文本**发给客户端**，没有写回 region 文件
//  （仓库没有方块实体写回路径）；退出重进后客户端从区块 NBT 重读仍是旧文本。
// ===========================================================================
namespace {

// 无名网络 NBT 的条目名 = u16 大端长度 + UTF-8（无命名空间前缀）。
void nbt_entry_name(WriteBuffer& out, const char* name) noexcept {
    const std::uint16_t len = static_cast<std::uint16_t>(std::strlen(name));
    out.append_u16(len);
    out.append(name, len);
}

void nbt_string_payload(WriteBuffer& out, const std::string& text) {
    out.append_u16(static_cast<std::uint16_t>(text.size()));
    out.append(text.data(), text.size());
}

// 一个 compound 条目：TAG_String(0x08) + 名 + 值。
void nbt_string_entry(WriteBuffer& out, const char* name, const std::string& text) {
    out.append_u8(0x08);
    nbt_entry_name(out, name);
    nbt_string_payload(out, text);
}

// 一个 compound 条目：TAG_Compound(0x0A) + 名（payload 由调用方写，末尾 0x00 收）。
void nbt_compound_start(WriteBuffer& out, const char* name) noexcept {
    out.append_u8(0x0A);
    nbt_entry_name(out, name);
}

// 告示牌侧文本 compound 的 payload（不含外层 0x0A/名/结束 0x00）。
// 字段顺序与 Paper 抓包一致：has_glowing_text -> color -> messages。
void nbt_sign_text_compound(WriteBuffer& out, const std::string texts[4]) {
    out.append_u8(0x01);  // TAG_Byte
    nbt_entry_name(out, "has_glowing_text");
    out.append_u8(0x00);
    // color：Paper 默认 "black"（IntegerArgumentType/颜色枚举名）；编辑不改颜色。
    nbt_string_entry(out, "color", "black");
    out.append_u8(0x09);  // TAG_List
    nbt_entry_name(out, "messages");
    out.append_u8(0x08);  // 元素类型 = TAG_String
    out.append_i32(4);
    for (int i = 0; i < 4; ++i) {
        nbt_string_payload(out, texts[i]);
    }
}

// store 里该坐标是否告示牌 → 线缆 BLOCK_ENTITY_TYPE 名（sign / 不支持则 nullptr）。
const char* sign_block_entity_type_name(mc_chunk_store* store, int x, int y, int z,
                                        std::string& why) {
    if (store == nullptr) {
        why = "no store attached (block data unavailable)";
        return nullptr;
    }
    const std::uint32_t state = play_store_read_block(store, x, y, z);
    const std::uint32_t block = mc_reg_block_of_state(state);
    if (block >= mc_reg_block_count()) {
        why = "state " + std::to_string(state) + " has no block in registry";
        return nullptr;
    }
    const char* name = mc_reg_block_name(block);
    if (name == nullptr) {
        why = "block name unavailable (state " + std::to_string(state) + ")";
        return nullptr;
    }
    // 吊牌需要 rotation/wood/grounded 等额外 NBT 字段才能正确渲染，本轮没有该
    // 数据源 → 明确拒绝（不伪造一个渲染错误的 0x06）。
    if (std::strstr(name, "hanging_sign") != nullptr) {
        why = std::string("hanging sign (") + name +
              ") tile-entity NBT (rotation/wood) is not implemented";
        return nullptr;
    }
    if (std::strstr(name, "_sign") == nullptr) {
        why = std::string("block at (") + std::to_string(x) + "," + std::to_string(y) +
              "," + std::to_string(z) + ") is not a sign (" + name + ")";
        return nullptr;
    }
    return "minecraft:sign";  // 普通牌 / 墙牌共用同一个 BlockEntityType（id 7）
}

}  // namespace

bool parse_play_update_sign(const PacketView& packet, PlaySignUpdate& out,
                            std::string& why) {
    out = PlaySignUpdate{};
    if (packet.id != kPlayServerboundUpdateSign) {
        why = "play: Update Sign 包 ID 不符";
        return false;
    }
    Reader reader(packet.payload, packet.length);
    std::int64_t packed_pos = 0;
    if (reader.read_i64(packed_pos) != CodecError::none) {
        why = "update_sign: payload truncated (BlockPos)";
        return false;
    }
    std::uint8_t is_front = 0;
    if (reader.read_u8(is_front) != CodecError::none) {
        why = "update_sign: payload truncated (isFrontText)";
        return false;
    }
    unpack_block_pos(packed_pos, out.x, out.y, out.z);
    out.front_text = (is_front != 0);
    for (int i = 0; i < 4; ++i) {
        // 牌面单行上限按 chat 同一条安全线（768 字节）执行；空行合法（牌就是这样）。
        if (reader.read_string(out.texts[i], kPlayMaxChatBytes) != CodecError::none) {
            why = "update_sign: text" + std::to_string(i + 1) + " truncated/oversized";
            return false;
        }
        if (!out.texts[i].empty()) {
            std::size_t units = 0;
            if (!validate_chat_utf8(out.texts[i], units, why)) {
                why = "update_sign: text" + std::to_string(i + 1) + ": " + why;
                return false;
            }
        }
    }
    if (!reader.empty()) {
        why = "update_sign: " + std::to_string(reader.remaining()) + " trailing byte(s)";
        return false;
    }
    return true;
}

bool append_play_sign_tile_entity_data(WriteBuffer& out, mc_chunk_store* store,
                                       const PlaySignUpdate& update, std::string& why) {
    const char* type_name = sign_block_entity_type_name(store, update.x, update.y,
                                                        update.z, why);
    if (type_name == nullptr) {
        why = "tile_entity_data: " + why;
        return false;
    }
    const std::uint32_t type_id = mc_block_entity_type_wire_id(type_name);
    if (type_id == 0xFFFFFFFFu) {
        why = "tile_entity_data: BLOCK_ENTITY_TYPE id for " + std::string(type_name) +
              " unavailable (registry table mismatch)";
        return false;
    }

    const std::string empty[4] = {"", "", "", ""};
    const std::string* front = update.front_text ? update.texts : empty;
    const std::string* back = update.front_text ? empty : update.texts;

    WriteBuffer payload;
    payload.append_i64(pack_block_pos(update.x, update.y, update.z));
    payload.append_varint(static_cast<std::int32_t>(type_id));
    // 无名 any-tag：根 TAG_Compound(0x0A)，无 presence bool、无根名。
    payload.append_u8(0x0A);
    nbt_compound_start(payload, "front_text");
    nbt_sign_text_compound(payload, front);
    payload.append_u8(0x00);  // front_text compound 结束
    payload.append_u8(0x01);  // TAG_Byte
    nbt_entry_name(payload, "is_waxed");
    payload.append_u8(0x00);
    nbt_compound_start(payload, "back_text");
    nbt_sign_text_compound(payload, back);
    payload.append_u8(0x00);  // back_text compound 结束
    payload.append_u8(0x00);  // 根 compound 结束（TAG_End）
    packet_append(out, kPlayClientboundTileEntityData, payload.data(), payload.size());
    return true;
}

// ===========================================================================
//  0x77 System Chat —— **单一权威编码器 = Java MessageWire**（修复 conflict T3）
//
//  背景（仲裁报告 §2.2 conflict T3）：此前 0x77 的完整 payload 在 Java
//  （MessageWire.systemChatPlain）与 C++（本函数的 0x08 + modified-UTF8 + overlay）
//  各有一份完整编码，两份实现一旦不同步就是"自洽验证掩盖"的温床；且 MessageWire
//  的类注释当时声称"native 只保留加帧"，与代码事实相反。
//
//  现在：Adventure Component → NBT 的语义只留在 Java {@code MessageWire}（因为
//  Adventure 序列化本来就在 Java），native 只做：
//    1) 把 UTF-8 文本字节交给 Java（{@code MessageWire.systemChatCompoundUtf8}，JNI 1 次）；
//    2) 拿回 **已编码** payload，调用 {@code packet_append} 加帧写包。
//
//  字段结构（修复「Paper 发 Compound / 我们发纯字符串」）：权威编码入口固定为
//  **Compound 形态**（0x0A 开头），并按 Bukkit sendMessage(String) 语义先把插件回执里的
//  legacy '§' 颜色/格式码解析成 Component 样式字段 —— 既对齐 Paper 的字段结构，又不再
//  丢插件设置的颜色/格式（旧形态 TAG_String 也是合法 Component，所以客户端不报错，
//  只是"能显示但没有样式"，这类差异必须逐字节看抓包才发现）。
//
//  唯一的例外是「JVM 完全不可用」（本进程没有 JVM / Attach 失败）时的**降级**：
//  保留一段最小 inline 编码（同样是 Compound 形态，但不解析 '§'）并在 stderr 打一次
//  明确告警 —— 正常宿主运行（JVM 已 create 且 MessageWire 在 classpath）永不走到该分支。
// ===========================================================================
namespace {

using SystemChatGetCreated = jint (*)(JavaVM**, jsize, jsize*);

struct SystemChatJni {
    std::mutex init_mutex;
    bool init_tried = false;      // 已尝试解析类/方法（失败不再重试）
    bool available = false;       // 解析成功 = true
    JavaVM* vm = nullptr;
    jclass cls = nullptr;         // global ref: com/mcchajian/rt/chat/MessageWire
    jmethodID encode = nullptr;   // systemChatCompoundUtf8([BZ)[B（Compound + legacy §）
};

SystemChatJni& system_chat_jni() {
    static SystemChatJni instance;
    return instance;
}

/** 解析 MessageWire 类与 JNI 入口（成功后 available=true 并缓存 global ref）。 */
bool system_chat_java_init(SystemChatJni& j) {
    std::lock_guard<std::mutex> guard(j.init_mutex);
    if (j.available) {
        return true;
    }
    if (j.init_tried) {
        return false;
    }
    JavaVM* vm = nullptr;
    jsize vm_count = 0;
    SystemChatGetCreated get_created = nullptr;
#if defined(_WIN32)
    {
        void* const jvm_module = GetModuleHandleA("jvm.dll");
        if (jvm_module != nullptr) {
            get_created = reinterpret_cast<SystemChatGetCreated>(
                GetProcAddress(jvm_module, "JNI_GetCreatedJavaVMs"));
        }
    }
#else
    get_created = reinterpret_cast<SystemChatGetCreated>(
        dlsym(RTLD_DEFAULT, "JNI_GetCreatedJavaVMs"));
#endif
    if (get_created == nullptr || get_created(&vm, 1, &vm_count) != JNI_OK ||
        vm_count < 1 || vm == nullptr) {
        return false;  // JVM 还没创建：不置 init_tried，下一次聊天时重试
    }
    j.init_tried = true;
    j.vm = vm;

    JNIEnv* env = nullptr;
    bool attached = false;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            return false;
        }
        attached = true;
    }
    jclass local = env->FindClass("com/mcchajian/rt/chat/MessageWire");
    if (local == nullptr) {
        env->ExceptionClear();
        if (attached) {
            vm->DetachCurrentThread();
        }
        return false;
    }
    j.cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (j.cls != nullptr) {
        j.encode = env->GetStaticMethodID(j.cls, "systemChatCompoundUtf8", "([BZ)[B");
        if (env->ExceptionCheck() == JNI_TRUE) {
            env->ExceptionClear();
        }
    }
    j.available = (j.cls != nullptr && j.encode != nullptr);
    if (!j.available && j.cls != nullptr) {
        env->DeleteGlobalRef(j.cls);
        j.cls = nullptr;
    }
    if (attached) {
        vm->DetachCurrentThread();
    }
    return j.available;
}

/** 每个调用线程一份输出缓冲（复用容量；聊天是低频路径，零额外分配）。 */
thread_local std::vector<std::uint8_t> t_system_chat_payload;

/**
 * 经 JNI 取 0x77 payload（Java MessageWire 的权威编码结果，拷贝进线程局部缓冲）。
 *
 * @return true = 拿到 payload；false = JVM 不可用 / Java 异常 / 空结果（调用方走降级）
 */
bool system_chat_fetch_java_payload(const std::string& text, bool overlay,
                                    const std::uint8_t** out_bytes,
                                    std::size_t* out_len) {
    SystemChatJni& j = system_chat_jni();
    if (j.vm == nullptr || j.cls == nullptr) {
        if (!system_chat_java_init(j) || j.vm == nullptr || j.cls == nullptr) {
            return false;
        }
    }
    JNIEnv* env = nullptr;
    bool attached = false;
    if (j.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (j.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            return false;
        }
        attached = true;
    }
    jbyteArray input = env->NewByteArray(static_cast<jsize>(text.size()));
    if (input == nullptr) {
        env->ExceptionClear();
        if (attached) {
            j.vm->DetachCurrentThread();
        }
        return false;
    }
    if (!text.empty()) {
        env->SetByteArrayRegion(input, 0, static_cast<jsize>(text.size()),
                                reinterpret_cast<const jbyte*>(text.data()));
        if (env->ExceptionCheck() == JNI_TRUE) {
            env->ExceptionClear();
        }
    }
    jbyteArray result = static_cast<jbyteArray>(env->CallStaticObjectMethod(
        j.cls, j.encode, input, overlay ? JNI_TRUE : JNI_FALSE));
    env->DeleteLocalRef(input);
    bool ok = false;
    if (env->ExceptionCheck() == JNI_TRUE) {
        env->ExceptionClear();  // Java 异常：走降级，不在 C++ 侧再抛
    } else if (result != nullptr) {
        const jsize length = env->GetArrayLength(result);
        if (length >= 2) {
            jbyte* const bytes = env->GetByteArrayElements(result, nullptr);
            if (bytes != nullptr) {
                t_system_chat_payload.assign(bytes, bytes + length);
                env->ReleaseByteArrayElements(result, bytes, JNI_ABORT);
                ok = true;
            }
        }
        env->DeleteLocalRef(result);
    }
    if (attached) {
        j.vm->DetachCurrentThread();
    }
    if (ok) {
        *out_len = t_system_chat_payload.size();
        *out_bytes = t_system_chat_payload.data();
    }
    return ok;
}

/** 仅「JVM 完全不可用」时使用的最小降级（stderr 只告警一次；绝不静默）。 */
void append_play_system_chat_degraded(WriteBuffer& payload, const std::string& text,
                                      bool overlay) {
    static std::atomic<bool> degraded_logged{false};
    if (!degraded_logged.exchange(true, std::memory_order_relaxed)) {
        std::fprintf(stderr,
                     "[wire] MessageWire unavailable (no JVM / Attach 失败)：0x77 "
                     "System Chat 走 native 降级编码（仅无 JVM 错误路径；正常宿主不触发）\n");
    }
    // **强制 Compound** 形态（与 Java 权威编码 / Paper 实测结构一致）：
    //   0x0A(TAG_Compound) + [0x08 + u16 "text" + u16 长度 + Java modified UTF-8] + 0x00；
    //   随后 overlay bool。降级路径**不**解析 '§'（legacy 解析只在 Java MessageWire 里做）。
    payload.append_u8(0x0AU);
    payload.append_u8(0x08U);
    append_java_modified_utf(payload, "text");
    append_java_modified_utf(payload, text);
    payload.append_u8(0x00U);
    payload.append_u8(overlay ? 1U : 0U);
}

}  // namespace

void append_play_system_chat(WriteBuffer& out, const std::string& text, bool overlay) {
    // 单一路径：Java MessageWire 编码（权威）→ native 只 packet_append 加帧。
    const std::uint8_t* payload_bytes = nullptr;
    std::size_t payload_length = 0;
    if (system_chat_fetch_java_payload(text, overlay, &payload_bytes, &payload_length)) {
        // 证据钩子（opt-in：MCCHAJIAN_WIRE_TRACE=1；默认 0 输出，不影响门禁）：
        // 打印一次"0x77 payload 来自 Java MessageWire 权威编码器"，并附 payload 前若干字节
        // —— 纯文本时与 native 降级编码逐字节一致（含 '§' 时 Java 会多写样式字段），
        // 所以用这条日志证明
        // 运行时真的走了 Java 权威路径。
        static std::atomic<bool> trace_once{false};
        if (!trace_once.exchange(true, std::memory_order_relaxed)) {
            const char* const trace_env = std::getenv("MCCHAJIAN_WIRE_TRACE");
            if (trace_env != nullptr && trace_env[0] != '\0' &&
                std::strcmp(trace_env, "0") != 0) {
                char head[64] = {};
                const std::size_t shown = (payload_length < 12U) ? payload_length : 12U;
                for (std::size_t i = 0; i < shown; ++i) {
                    std::snprintf(head + i * 2, sizeof(head) - i * 2, "%02X",
                                  static_cast<unsigned>(payload_bytes[i]));
                }
                std::fprintf(stderr,
                             "[wire] 0x77 payload from Java MessageWire.systemChatCompoundUtf8 "
                             "(single authority; Compound + legacy §; native only frames) "
                             "len=%zu bytes=%s%s\n",
                             payload_length, head,
                             payload_length > shown ? "..." : "");
            }
        }
        packet_append(out, kPlayClientboundSystemChat, payload_bytes, payload_length);
        return;
    }
    // 无 JVM 降级（明确告警；正常宿主运行不会到这里）。
    WriteBuffer payload;
    append_play_system_chat_degraded(payload, text, overlay);
    packet_append(out, kPlayClientboundSystemChat, payload.data(), payload.size());
}

// ClientboundDisconnect(0x20) 纯文本组件帧：payload = 根 TAG_String（0x08 + u16 + mUTF），
// 与 Java MessageWire.componentNbt(Component.literal(text)) 一致（无 System Chat 的 overlay bool）。
void append_play_disconnect_plain(WriteBuffer& out, const std::string& text) {
    WriteBuffer payload;
    payload.append_u8(0x08U);
    append_java_modified_utf(payload, text);
    packet_append(out, kPlayClientboundDisconnect, payload.data(), payload.size());
}

// ===========================================================================
//  0x3F Player Chat —— 玩家/插件聊天（Paper=ClientboundPlayerChatPacket）
//
//  权威（两层都核对过，不是猜）：
//    · `javap -c -p` build/tmp/_paper_extract 的
//      ServerGamePacketListenerImpl.broadcastChatMessage → chat() →
//      new ClientboundPlayerChatPacket(globalIndex, sender, index, signature,
//      SignedMessageBody$Packed, unsignedContent, FilterMask, ChatType$Bound)；
//    · protocol.json play.toClient.types.packet_player_chat 逐字段；
//    · 真实抓包 build/tmp/fullbot/run7/paper/capture/conn01（seq1783）：
//        payload = 00 3f1624cf… 00 00 12"fullbot chat probe"
//                  000001a2628d78fb 0000000000000000 00 00 00
//                  01 080007"fullbot" 00
//  字段顺序（FriendlyByteBuf 写序）：
//    VarInt globalIndex
//    UUID sender
//    VarInt index
//    bool signature present（离线/无签名 = 0）
//    body packed = String(content<=256) + i64(timestampMillis) + i64(salt)
//                  + VarInt(lastSeenCount) + entries
//    bool unsignedContent present + [Component NBT]
//    FilterMask.write = writeEnum(Type) → VarInt(PASS_THROUGH=0)
//    ChatType.Bound:
//      Holder<ChatType> = ByteBufCodecs.holder 编码 **registryId + 1**
//      （minecraft:chat 的 registry id = 0 → 线缆 1；javap `ChatType.STREAM_CODEC =
//        ByteBufCodecs.holder(Registries.CHAT_TYPE, DIRECT_STREAM_CODEC)`）
//      + Component NBT(name) + bool targetName present
//  globalIndex 必须每连接从 0 连续递增（官方客户端 ChatListener 校验乱序即断开），
//  由调用方（acceptor 的 PlaySlot）在 write_mutex 内维护与取号。
// ===========================================================================
void append_play_player_chat(WriteBuffer& out, std::int32_t global_index,
                             const std::uint8_t sender_uuid[16],
                             const std::string& sender_name, const std::string& message,
                             std::int64_t timestamp_ms, std::int64_t salt,
                             const std::string* unsigned_line) {
    if (sender_uuid == nullptr) {
        return;  // 没有发送者 UUID：不发半包（Player Chat 必须带 sender）
    }
    std::int64_t ts = timestamp_ms;
    if (ts <= 0) {
        // 客户端时间戳缺失/非法（正常客户端不会）→ 用服务端当前 epoch 毫秒，
        // 绝不写 0（0 = 1970，客户端相对时间显示会错）。
        ts = static_cast<std::int64_t>(
            std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::system_clock::now().time_since_epoch())
                .count());
    }
    WriteBuffer payload;
    payload.append_varint(global_index >= 0 ? global_index : 0);
    payload.append(sender_uuid, 16);
    payload.append_varint(0);  // index：发送者本连接的消息序号（客户端只校验 globalIndex）
    payload.append_u8(0);      // signature = null（离线模式 / 未签名聊天）
    // body = SignedMessageBody.Packed（writeUtf(256) + writeInstant + writeLong + lastSeen）
    payload.append_string(message);
    payload.append_i64(ts);
    payload.append_i64(salt);
    payload.append_varint(0);  // LastSeenMessages.Packed = 空列表
    // unsignedContent：nullptr = 原始消息（Paper sendOriginal，客户端按 chat type 装饰）；
    // 非空 = 插件改写后的整行（Paper ChatProcessor.sendMessageChanged 的 unsignedContent）。
    if (unsigned_line == nullptr) {
        payload.append_u8(0);
    } else {
        payload.append_u8(1);  // option present
        const std::uint8_t* payload_bytes = nullptr;
        std::size_t payload_length = 0;
        if (system_chat_fetch_java_payload(*unsigned_line, false, &payload_bytes,
                                           &payload_length) &&
            payload_length > 1U) {
            // 0x77 payload = Component NBT + bool(overlay)；这里只要 NBT 部分。
            payload.append(payload_bytes, payload_length - 1U);
        } else {
            // 无 JVM 降级：TAG_String 根（合法 Component；只是不解析 legacy '§'）。
            payload.append_u8(0x08);
            append_java_modified_utf(payload, *unsigned_line);
        }
    }
    payload.append_varint(0);  // FilterMask.Type.PASS_THROUGH = 0
    payload.append_varint(1);  // ChatType holder = minecraft:chat（registry 0 的 holder 编码）
    payload.append_u8(0x08);   // name Component = 网络 NBT TAG_String
    append_java_modified_utf(payload, sender_name);
    payload.append_u8(0);  // targetName = absent
    packet_append(out, kPlayClientboundPlayerChat, payload.data(), payload.size());
}

// ===========================================================================
//  P2-05：ItemStack 的 DataComponentPatch（Java 侧编码 → C++ 原样拷贝）
//
//  为什么 C++ 不自己写 NBT：组件值（custom_name/lore 的 Component NBT、
//  enchantments 的 holder id、custom_data 的 compound）由 Java 侧
//  ItemComponentCodec 按真实 1.21.11 codec 逐字节实现（含真实 codec 黄金字节
//  自检）；C++ 只按槽取现成字节写入包内 —— 避免第二份 NBT 编码器（两份实现
//  一旦不同步就是"自洽验证掩盖"的温床，见 fix-update-tags 的教训）。
//
//  JNI 面（com.mcchajian.rt.inventory.InventoryBridge）：
//    byte[] itemComponents(int localSlot)       // 0x6A / 掉落物
//    byte[] itemComponentsOfMenu(int menuSlot)  // 0x12（InventoryMenu 菜单槽序）
//  返回字节 = VarInt(addedCount)+[VarInt(id)+值]*+VarInt(removedCount=0)，
//  **不含** count/itemId；C++ 在写完 VarInt(count)+VarInt(itemId) 之后原样追加。
//  Java 未就绪/异常/无组件 → 回退写 `0,0`（与改动前逐字节一致，绝不发半包）。
// ===========================================================================
namespace {

using ItemStackGetCreated = jint (*)(JavaVM**, jsize, jsize*);

struct ItemStackJni {
    std::mutex init_mutex;
    bool init_tried = false;
    bool available = false;
    JavaVM* vm = nullptr;
    jclass cls = nullptr;            // global ref: InventoryBridge
    jmethodID slot_method = nullptr;      // itemComponents(I)[B（旧：默认背包）
    jmethodID menu_method = nullptr;      // itemComponentsOfMenu(I)[B
    jmethodID slot_entity_method = nullptr;   // itemComponents(II)[B（P2-04：entityId+slot）
    jmethodID menu_entity_method = nullptr;   // itemComponentsOfMenu(II)[B
};

ItemStackJni& itemstack_jni() {
    static ItemStackJni instance;
    return instance;
}

bool itemstack_java_init(ItemStackJni& j) {
    std::lock_guard<std::mutex> guard(j.init_mutex);
    if (j.init_tried) {
        return j.available;
    }
    JavaVM* vm = nullptr;
    jsize vm_count = 0;
    ItemStackGetCreated get_created = nullptr;
#if defined(_WIN32)
    {
        void* const jvm_module = GetModuleHandleA("jvm.dll");
        if (jvm_module != nullptr) {
            get_created = reinterpret_cast<ItemStackGetCreated>(
                GetProcAddress(jvm_module, "JNI_GetCreatedJavaVMs"));
        }
    }
#else
    get_created = reinterpret_cast<ItemStackGetCreated>(
        dlsym(RTLD_DEFAULT, "JNI_GetCreatedJavaVMs"));
#endif
    if (get_created == nullptr || get_created(&vm, 1, &vm_count) != JNI_OK ||
        vm_count < 1 || vm == nullptr) {
        return false;  // JVM 还没创建：不置 init_tried，下次重试
    }
    j.init_tried = true;
    j.vm = vm;

    JNIEnv* env = nullptr;
    bool attached = false;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            return false;
        }
        attached = true;
    }
    jclass local = env->FindClass("com/mcchajian/rt/inventory/InventoryBridge");
    if (local == nullptr) {
        env->ExceptionClear();
        if (attached) {
            vm->DetachCurrentThread();
        }
        return false;  // 类不在 classpath：不置 init_tried（可能稍后加载）
    }
    j.cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (j.cls == nullptr) {
        if (attached) {
            vm->DetachCurrentThread();
        }
        return false;
    }
    j.slot_method = env->GetStaticMethodID(j.cls, "itemComponents", "(I)[B");
    j.menu_method = env->GetStaticMethodID(j.cls, "itemComponentsOfMenu", "(I)[B");
    if (env->ExceptionCheck() == JNI_TRUE) {
        env->ExceptionClear();
    }
    // P2-04（multi-conn-isolation）的 per-entity 重载：可选，存在则优先使用。
    j.slot_entity_method = env->GetStaticMethodID(j.cls, "itemComponents", "(II)[B");
    j.menu_entity_method = env->GetStaticMethodID(j.cls, "itemComponentsOfMenu", "(II)[B");
    if (env->ExceptionCheck() == JNI_TRUE) {
        env->ExceptionClear();
    }
    j.available = (j.slot_method != nullptr || j.slot_entity_method != nullptr);
    if (!j.available) {
        env->DeleteGlobalRef(j.cls);
        j.cls = nullptr;
    }
    if (attached) {
        vm->DetachCurrentThread();
    }
    return j.available;
}

/** 取补丁字节的线程局部缓冲（每个连接线程一份；复用容量，热路径零分配）。 */
struct ItemStackPatchScratch {
    std::vector<std::uint8_t> bytes;
};
thread_local ItemStackPatchScratch t_patch_scratch;

/**
 * 取某槽的补丁字节（拷贝进 t_patch_scratch）。
 *
 * @param slot      本地槽（menu_slot=false）或菜单槽（menu_slot=true）
 * @param menu_slot true = 0x12 的 InventoryMenu 菜单槽序
 * @return true = 拿到字节（*out_len >= 2）；false = JVM 未就绪/异常/空 = 调用方回退 0,0
 */
bool itemstack_fetch_patch(int entity_id, int slot, bool menu_slot) {
    ItemStackJni& j = itemstack_jni();
    JNIEnv* env = nullptr;
    bool attached = false;
    if (j.vm == nullptr || j.cls == nullptr) {
        if (!itemstack_java_init(j) || j.vm == nullptr || j.cls == nullptr) {
            return false;
        }
    }
    if (j.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (j.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            return false;
        }
        attached = true;
    }
    // P2-04：优先 per-entity 重载 `(II)[B`（entityId, slot）；不存在则回退旧 `(I)[B`。
    const jmethodID method = entity_id > 0
        ? (menu_slot ? j.menu_entity_method : j.slot_entity_method)
        : nullptr;
    jbyteArray array = nullptr;
    if (method != nullptr) {
        array = static_cast<jbyteArray>(env->CallStaticObjectMethod(
            j.cls, method, static_cast<jint>(entity_id), static_cast<jint>(slot)));
    } else {
        const jmethodID fallback = menu_slot ? j.menu_method : j.slot_method;
        if (fallback == nullptr) {
            if (attached) {
                j.vm->DetachCurrentThread();
            }
            return false;
        }
        array = static_cast<jbyteArray>(env->CallStaticObjectMethod(
            j.cls, fallback, static_cast<jint>(slot)));
    }
    bool ok = false;
    if (env->ExceptionCheck() == JNI_TRUE) {
        env->ExceptionClear();  // Java 异常：回退 0,0（不发半包），不在 C++ 侧再抛
    } else if (array != nullptr) {
        const jsize length = env->GetArrayLength(array);
        if (length >= 2) {
            jbyte* const bytes = env->GetByteArrayElements(array, nullptr);
            if (bytes != nullptr) {
                t_patch_scratch.bytes.assign(bytes, bytes + length);
                env->ReleaseByteArrayElements(array, bytes, JNI_ABORT);
                ok = true;
            }
        }
        env->DeleteLocalRef(array);
    }
    if (attached) {
        j.vm->DetachCurrentThread();
    }
    return ok;
}

std::uint8_t* patch_scratch_bytes(std::size_t* out_len) {
    *out_len = t_patch_scratch.bytes.size();
    return t_patch_scratch.bytes.data();
}

/** 追加一个槽的 DataComponentPatch；失败回退 `0,0`。 */
void append_item_component_patch(WriteBuffer& out, int entity_id, int slot, bool menu_slot) {
    if (itemstack_fetch_patch(entity_id, slot, menu_slot)) {
        std::size_t length = 0;
        const std::uint8_t* const bytes = patch_scratch_bytes(&length);
        if (length >= 2 && bytes != nullptr) {
            out.append(bytes, length);
            return;
        }
    }
    out.append_u8(0);  // addedDataComponents = 0
    out.append_u8(0);  // removedDataComponents = 0
}


// ---- P2-05 opt-in 性能基线（MCCHAJIAN_ITEMSTACK_CBENCH=1；默认 0 输出）----
std::once_flag g_itemstack_bench_once;

void maybe_itemstack_bench() {
    // 0 = 未探测，1 = 关闭，2 = 开启。热路径只有一次原子读（不每件物品 getenv）。
    static std::atomic<int> env_state{0};
    int state = env_state.load(std::memory_order_relaxed);
    if (state == 1) {
        return;
    }
    if (state == 0) {
        const char* const env = std::getenv("MCCHAJIAN_ITEMSTACK_CBENCH");
        const bool enabled = (env != nullptr && env[0] != '\0' && std::strcmp(env, "0") != 0);
        state = enabled ? 2 : 1;
        env_state.store(state, std::memory_order_relaxed);
        if (!enabled) {
            return;
        }
    }
    std::call_once(g_itemstack_bench_once, []() {
        constexpr int kIters = 2'000'000;
        WriteBuffer buffer;
        buffer.clear();
        // 1) 无组件快路径：VarInt(count)+VarInt(itemId)+0+0
        const auto legacy_start = std::chrono::steady_clock::now();
        for (int i = 0; i < kIters; ++i) {
            buffer.clear();
            buffer.append_varint(64);
            buffer.append_varint(1);
            buffer.append_u8(0);
            buffer.append_u8(0);
        }
        const auto legacy_end = std::chrono::steady_clock::now();
        const double legacy_ns =
            static_cast<double>(std::chrono::duration_cast<std::chrono::nanoseconds>(
                                    legacy_end - legacy_start).count()) / kIters;
        // 2) 有组件：预取补丁字节后纯 memcpy 追加（理论下限）
        double patch_ns = -1.0;
        double jni_ns = -1.0;
        const bool have_patch = itemstack_fetch_patch(0, 0, false);
        if (have_patch) {
            std::size_t length = 0;
            std::uint8_t* const bytes = patch_scratch_bytes(&length);
            const auto patch_start = std::chrono::steady_clock::now();
            for (int i = 0; i < kIters; ++i) {
                buffer.clear();
                buffer.append_varint(64);
                buffer.append_varint(1);
                if (bytes != nullptr && length >= 2) {
                    buffer.append(bytes, length);
                } else {
                    buffer.append_u8(0);
                    buffer.append_u8(0);
                }
            }
            const auto patch_end = std::chrono::steady_clock::now();
            patch_ns = static_cast<double>(std::chrono::duration_cast<std::chrono::nanoseconds>(
                                              patch_end - patch_start).count()) / kIters;
            constexpr int kJniIters = 10'000;
            const auto jni_start = std::chrono::steady_clock::now();
            for (int i = 0; i < kJniIters; ++i) {
                (void)itemstack_fetch_patch(0, 0, false);
            }
            const auto jni_end = std::chrono::steady_clock::now();
            jni_ns = static_cast<double>(std::chrono::duration_cast<std::chrono::nanoseconds>(
                                            jni_end - jni_start).count()) / kJniIters;
        }
        std::fprintf(stdout,
                     "[itemmeta.cbench] legacy_append_ns=%.1f patch_append_ns=%.1f "
                     "jni_fetch_ns=%.1f patch_bytes=%zu jvm=%d\n",
                     legacy_ns, patch_ns, jni_ns, t_patch_scratch.bytes.size(),
                     itemstack_jni().available ? 1 : 0);
        std::fflush(stdout);
    });
}

}  // namespace

/** 774 InventoryMenu 菜单槽（0..45）→ 本地背包槽（0..40）；0..4（合成输出/输入）恒 -1。 */
int itemstack_local_slot_of_menu(int menu_slot) {
    if (menu_slot < 5 || menu_slot >= 46) {
        return -1;
    }
    if (menu_slot < 9) {  // 5..8 = 头盔/胸甲/护腿/靴子 -> 本地 39/38/37/36
        return 39 - (menu_slot - 5);
    }
    if (menu_slot < 36) {  // 9..35 = 主背包
        return menu_slot;
    }
    if (menu_slot < 45) {  // 36..44 = hotbar -> 本地 0..8
        return menu_slot - 36;
    }
    return 40;  // 45 = 副手
}

// 前置声明（定义在 append_play_inventory_item 之后；container/单槽在下方调用）
void append_play_inventory_item_with_patch(WriteBuffer& out, std::int32_t count,
                                           std::int32_t item_registry_id, int local_slot,
                                           bool menu_slot);
void append_play_inventory_item_with_patch(int entity_id, WriteBuffer& out, std::int32_t count,
                                           std::int32_t item_registry_id, int local_slot,
                                           bool menu_slot);

// ---------------------------------------------------------------------------
//  玩家背包 / 物品系统（774 线缆编码；布局见 play_state.h 的实测说明）
//
//  ItemStack 线缆（无 DataComponent 的简单物品）：
//    count<=0 -> 0x00
//    count>0  -> VarInt(count) + VarInt(itemRegistryId) + VarInt(0) + VarInt(0)
//  已用真实 codec 解码回读验证（手工字节喂 ItemStack.OPTIONAL_STREAM_CODEC）：
//    stone x64 = 40 01 00 00；iron_pickaxe x1 = 01 A5 07 00 00（id=933）。
// ---------------------------------------------------------------------------
void append_play_inventory_item(WriteBuffer& out, std::int32_t count,
                                std::int32_t item_registry_id) {
    maybe_itemstack_bench();
    if (count <= 0) {
        out.append_varint(0);  // 空栈：协议只写一个 0
        return;
    }
    out.append_varint(count);
    out.append_varint(item_registry_id);
    out.append_varint(0);  // addedDataComponents：本运行时物品无 DataComponent
    out.append_varint(0);  // removedDataComponents
}

// 带 DataComponent 的 ItemStack（P2-05）：count <= 0 仍是单字节 0；
// count > 0 = VarInt(count) + VarInt(itemId) + 真实补丁字节（Java 侧按槽取）。
void append_play_inventory_item_with_patch(WriteBuffer& out, std::int32_t count,
                                           std::int32_t item_registry_id, int local_slot,
                                           bool menu_slot) {
    append_play_inventory_item_with_patch(0, out, count, item_registry_id, local_slot,
                                          menu_slot);
}

// P2-04：带 entity_id 的版本（多连接隔离时按实体 id 路由 Java 背包）。
void append_play_inventory_item_with_patch(int entity_id, WriteBuffer& out, std::int32_t count,
                                           std::int32_t item_registry_id, int local_slot,
                                           bool menu_slot) {
    if (count <= 0) {
        out.append_varint(0);  // 空栈：协议只写一个 0
        return;
    }
    out.append_varint(count);
    out.append_varint(item_registry_id);
    append_item_component_patch(out, entity_id, local_slot, menu_slot);
}

static void append_snapshot_item(int entity, WriteBuffer& out, const PlayInventoryItem& item,
                                 int slot, bool menu_slot) {
    if (item.count <= 0) {
        out.append_varint(0);
        return;
    }
    out.append_varint(item.count);
    out.append_varint(item.item_registry_id);
    if (!item.components) {
        append_item_component_patch(out, entity, slot, menu_slot);
    } else if (item.components->empty()) {
        out.append_u16(0); // two zero VarInts
    } else {
        out.append(item.components->data(), item.components->size());
    }
}

void append_play_set_held_slot(WriteBuffer& out, std::int32_t slot) {
    WriteBuffer payload;
    payload.append_varint(slot);
    packet_append(out, kPlayClientboundSetHeldSlot, payload.data(), payload.size());
}

void append_play_container_set_content(WriteBuffer& out, std::int32_t container_id,
                                       std::int32_t state_id,
                                       const PlayInventoryItem* items, std::size_t count,
                                       const PlayInventoryItem& carried) {
    append_play_container_set_content_for(0, out, container_id, state_id, items, count,
                                          carried);
}

// P2-04：按实体 id 路由组件的 0x12 编码（multi-conn-isolation 的连接线程调用）。
void append_play_container_set_content_for(std::int32_t entity_id, WriteBuffer& out,
                                           std::int32_t container_id, std::int32_t state_id,
                                           const PlayInventoryItem* items, std::size_t count,
                                           const PlayInventoryItem& carried) {
    WriteBuffer payload;
    payload.append_varint(container_id);
    payload.append_varint(state_id);
    payload.append_varint(static_cast<std::int32_t>(count));
    for (std::size_t i = 0; i < count; ++i) {
        append_snapshot_item(entity_id, payload, items[i], static_cast<int>(i), true);
    }
    // 光标物品（carried）：本运行时恒空；无槽可查 → 保持既有"无组件"字节。
    append_play_inventory_item(payload, carried.count, carried.item_registry_id);
    packet_append(out, kPlayClientboundContainerSetContent, payload.data(), payload.size());
}

void append_play_set_player_inventory(WriteBuffer& out, std::int32_t slot,
                                      const PlayInventoryItem& item) {
    append_play_set_player_inventory_for(0, out, slot, item);
}

// P2-04：按实体 id 路由组件的 0x6A 编码（multi-conn-isolation 的连接线程调用）。
void append_play_set_player_inventory_for(std::int32_t entity_id, WriteBuffer& out,
                                          std::int32_t slot, const PlayInventoryItem& item) {
    WriteBuffer payload;
    payload.append_varint(slot);
    append_snapshot_item(entity_id, payload, item, slot, false);
    packet_append(out, kPlayClientboundSetPlayerInventory, payload.data(), payload.size());
}

// fix-ui-packets：Clientbound Container Set Slot(0x14)。
// 线缆权威 = ClientboundContainerSetSlotPacket#write 反编译
// （build/tmp/decompiled/net/minecraft/network/protocol/game/）：
//   writeContainerId(=VarInt) + writeVarInt(stateId) + writeShort(slot) + ItemStack
// NON_OPTIONAL？否：编解码用 ItemStack.OPTIONAL_STREAM_CODEC（空栈 = 单字节 0x00），
// 与既有 append_play_inventory_item_with_patch 的 0x12 编码完全同口径。
void append_play_window_set_slot_for(std::int32_t entity_id, WriteBuffer& out,
                                     std::int32_t container_id, std::int32_t state_id,
                                     std::int32_t slot, const PlayInventoryItem& item,
                                     std::int32_t local_slot, bool menu_slot) {
    WriteBuffer payload;
    payload.append_varint(container_id);
    payload.append_varint(state_id);
    payload.append_u16(static_cast<std::uint16_t>(static_cast<std::int16_t>(slot)));
    append_snapshot_item(entity_id, payload, item, local_slot, menu_slot);
    packet_append(out, kPlayClientboundContainerSetSlot, payload.data(), payload.size());
}

// fix-ui-packets：Clientbound Set Cursor Item(0x5E)。
// 线缆权威 = ClientboundSetCursorItemPacket（record，composite 只编一个
// ItemStack.OPTIONAL_STREAM_CODEC）→ payload 仅一个 ItemStack。
void append_play_window_cursor_item_for(std::int32_t entity_id, WriteBuffer& out,
                                        const PlayInventoryItem& item) {
    WriteBuffer payload;
    append_play_inventory_item_with_patch(static_cast<int>(entity_id), payload, item.count,
                                          item.item_registry_id, -1, false);
    packet_append(out, kPlayClientboundSetCursorItem, payload.data(), payload.size());
}

// fix-ui-packets：Clientbound Entity Event(0x22)。
// 线缆权威 = ClientboundEntityEventPacket#write：writeInt(entityId) + writeByte(eventId)。
void append_play_entity_status(WriteBuffer& out, std::int32_t entity_id,
                               std::uint8_t event_id) {
    WriteBuffer payload;
    payload.append_i32(entity_id);
    payload.append_u8(event_id);
    packet_append(out, kPlayClientboundEntityEvent, payload.data(), payload.size());
}

// ===========================================================================
//  fix-potion-equip：状态效果 / 装备 / 乘客线缆（0x82 / 0x4C / 0x64 / 0x69）
//
//  线缆字段顺序/类型见 play_state.h 的声明注释（逐条来自反编译 write()：
//    build/tmp/decompiled/net/minecraft/network/protocol/game/
//      ClientboundUpdateMobEffectPacket.java / ClientboundRemoveMobEffectPacket.java /
//      ClientboundSetEquipmentPacket.java / ClientboundSetPassengersPacket.java）。
//  0x82 的 MobEffect.STREAM_CODEC 是 holderRegistry → VarInt(**registry id 本身**)，
//  不是 holder() 的 id+1 —— 这两套 codec 在 ByteBufCodecs.java 里是不同函数。
// ===========================================================================
void append_play_update_mob_effect(WriteBuffer& out, std::int32_t entity_id,
                                   std::int32_t effect_registry_id,
                                   std::int32_t amplifier, std::int32_t duration_ticks,
                                   std::uint8_t flags) {
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_varint(effect_registry_id);
    payload.append_varint(amplifier);
    payload.append_varint(duration_ticks);
    payload.append_u8(flags);
    packet_append(out, kPlayClientboundUpdateMobEffect, payload.data(), payload.size());
}

void append_play_remove_mob_effect(WriteBuffer& out, std::int32_t entity_id,
                                   std::int32_t effect_registry_id) {
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_varint(effect_registry_id);
    packet_append(out, kPlayClientboundRemoveMobEffect, payload.data(), payload.size());
}

void append_play_set_equipment_for(std::int32_t entity_id, WriteBuffer& out,
                                   std::int32_t equipment_entity_id,
                                   const PlayEquipmentItem* items, std::size_t count) {
    if (items == nullptr || count == 0) {
        return; // vanilla 只在 list 非空时构包（空装备=不发）
    }
    WriteBuffer payload;
    payload.append_varint(equipment_entity_id);
    for (std::size_t i = 0; i < count; ++i) {
        const std::uint8_t head =
            static_cast<std::uint8_t>((items[i].slot_ordinal & 0x7F) |
                                      ((i + 1 < count) ? 0x80u : 0x00u));
        payload.append_u8(head);
        // ItemStack.OPTIONAL_STREAM_CODEC：count<=0 只写一个 0；否则
        // VarInt(count)+VarInt(item registry id)+真实 DataComponentPatch 字节。
        append_play_inventory_item_with_patch(
            static_cast<int>(entity_id), payload, items[i].count,
            items[i].item_registry_id, static_cast<int>(items[i].local_slot),
            /*menu_slot=*/false);
    }
    packet_append(out, kPlayClientboundSetEquipment, payload.data(), payload.size());
}

void append_play_set_passengers(WriteBuffer& out, std::int32_t vehicle_id,
                                const std::int32_t* passenger_ids, std::size_t count) {
    WriteBuffer payload;
    payload.append_varint(vehicle_id);
    payload.append_varint(static_cast<std::int32_t>(count));
    for (std::size_t i = 0; i < count; ++i) {
        payload.append_varint(passenger_ids[i]);
    }
    packet_append(out, kPlayClientboundSetPassengers, payload.data(), payload.size());
}

// ===========================================================================
//  A3（R4 真 bug 修复）：容器 GUI 包编码（774）
//
//  权威来源（铁律第四条）：
//    · packet ID：reference/mcdata-remote/1.21.11/protocol.json 的 clientbound
//      映射表 —— 0x39 open_window / 0x12 window_items(container_set_content) /
//      0x07 block_action；
//    · payload：同文件 packet_open_window / packet_window_items / packet_block_action
//      （"anonymousNbt"/"position"/"u8"/"varint(blockId)" 字段顺序与类型）；
//    · 逐字节基线：Paper 1.21.11 实测抓包
//      build/tmp/r4-block/round_creative/paper/capture/conn01/capture.jsonl
//      （seq 243 open_window windowId=1 inventoryType=2 title={"translate":
//       "container.chest"}；seq 244 window_items windowId=1 stateId=1 count=63；
//       seq 248 block_action pos=(0,-59,8) b0=1 b1=1 blockId=200）。
// ===========================================================================
void append_play_open_window_chest(WriteBuffer& out, std::int32_t window_id,
                                   std::int32_t inventory_type) {
    // anonymousNbt 文本组件：TAG_Compound{ TAG_String("translate") = "container.chest" }
    // = 0x0A 0x08 0x0009 "translate" 0x000F "container.chest" 0x00（共 26 B）。
    static const std::uint8_t kChestTitle[] = {
        0x0A, 0x08, 0x00, 0x09,
        't', 'r', 'a', 'n', 's', 'l', 'a', 't', 'e',
        0x00, 0x0F,
        'c', 'o', 'n', 't', 'a', 'i', 'n', 'e', 'r',
        '.', 'c', 'h', 'e', 's', 't',
        0x00,
    };
    WriteBuffer payload;
    payload.append_varint(window_id);
    payload.append_varint(inventory_type);
    payload.append(kChestTitle, sizeof(kChestTitle));
    packet_append(out, kPlayClientboundOpenWindow, payload.data(), payload.size());
}

// P1（5.4/5.5）：泛化 Open Window(0x39)。标题线缆 = anonymousNbt 文本组件
// TAG_Compound{ TAG_String("translate") = key }，与箱子标题逐字节同构（26 B 的箱子
// 标题就是这条布局）；NBT 字符串长度是 i16 大端、名字在前值在后（NBT 规范）。
void append_play_open_window(WriteBuffer& out, std::int32_t window_id,
                             std::int32_t inventory_type, const char* translate_key) {
    WriteBuffer payload;
    payload.append_varint(window_id);
    payload.append_varint(inventory_type);
    if (translate_key == nullptr) {
        // 空组件：TAG_Compound + TAG_End（仅 2 B）。调用方不会传空（防御）。
        payload.append_u8(0x0A);
        payload.append_u8(0x00);
    } else {
        const std::size_t key_len = std::strlen(translate_key);
        payload.append_u8(0x0A);                     // TAG_Compound
        payload.append_u8(0x08);                     // TAG_String
        payload.append_u16(0x0009);                  // 名字长度（i16 大端）
        payload.append("translate", 9);              // "translate"
        payload.append_u16(static_cast<std::uint16_t>(key_len));  // 值长度
        payload.append(translate_key, key_len);
        payload.append_u8(0x00);                     // TAG_End
    }
    packet_append(out, kPlayClientboundOpenWindow, payload.data(), payload.size());
}

void append_play_update_recipes(WriteBuffer& out) {
    const auto recipes = mc::stonecutting::recipes();
    WriteBuffer payload;
    // RecipePropertySet 是普通物品列表，数量不加一；其后切石 Ingredient 才使用直接 HolderSet。
    const auto append_property = [&payload](const char* key, int slot) {
        const auto items = mc::smithing::ingredients(slot);
        payload.append_string(key);
        payload.append_varint(static_cast<std::int32_t>(items.size()));
        for (const int item : items) payload.append_varint(item);
    };
    payload.append_varint(3);
    append_property("minecraft:smithing_template", mc::smithing::kTemplate);
    append_property("minecraft:smithing_base", mc::smithing::kBase);
    append_property("minecraft:smithing_addition", mc::smithing::kAddition);
    payload.append_varint(static_cast<std::int32_t>(recipes.size()));
    for (const auto& recipe : recipes) {
        // 1.21.11 Ingredient = 直接 HolderSet（数量 + 1），SelectableRecipe 只传结果显示。
        payload.append_varint(2);
        payload.append_varint(recipe.input);
        payload.append_varint(3);  // SlotDisplay.ITEM_STACK
        payload.append_varint(recipe.count);
        payload.append_varint(recipe.output);
        payload.append_varint(0);  // DataComponentPatch added / removed
        payload.append_varint(0);
    }
    packet_append(out, kPlayClientboundUpdateRecipes, payload.data(), payload.size());
}

// P1（5.4）：Container Set Data(0x13)：VarInt(windowId) + i16(property) + i16(value)。
// 反编译 ClientboundContainerSetDataPacket.write = writeContainerId + writeShort ×2
// （FriendlyByteBuf.writeShort 是 i16 大端，与 append_u16 的字节完全一致）。
void append_play_container_set_data(WriteBuffer& out, std::int32_t window_id,
                                    std::int32_t property, std::int32_t value) {
    WriteBuffer payload;
    payload.append_varint(window_id);
    payload.append_u16(static_cast<std::uint16_t>(property));
    payload.append_u16(static_cast<std::uint16_t>(value));
    packet_append(out, kPlayClientboundContainerSetData, payload.data(), payload.size());
}

void append_play_window_items_local_slots(WriteBuffer& out, std::int32_t entity_id,
                                          std::int32_t window_id, std::int32_t state_id,
                                          const PlayInventoryItem* items,
                                          const std::int32_t* local_slots,
                                          std::size_t count,
                                          const PlayInventoryItem& carried) {
    WriteBuffer payload;
    payload.append_varint(window_id);
    payload.append_varint(state_id);
    payload.append_varint(static_cast<std::int32_t>(count));
    for (std::size_t i = 0; i < count; ++i) {
        // 组件补丁按"该窗口槽属于哪个玩家本地槽"路由（本地槽 -1 = 容器槽/空槽，
        // count<=0 时编码器在写补丁前就返回，不会越界）。
        const std::int32_t local_slot = (local_slots != nullptr) ? local_slots[i] : -1;
        append_snapshot_item(entity_id, payload, items[i], local_slot, false);
    }
    append_play_inventory_item(payload, carried.count, carried.item_registry_id);
    packet_append(out, kPlayClientboundContainerSetContent, payload.data(), payload.size());
}

void append_play_stored_window_contents(WriteBuffer& out, std::int32_t entity_id,
                                       std::int32_t window_id, std::int32_t state_id,
                                       const PlayInventoryItem* items,
                                       const std::int32_t* local_slots, std::size_t count,
                                       std::span<const std::vector<std::uint8_t>> top_patches,
                                       std::span<const std::uint8_t> cursor) {
    WriteBuffer payload;
    payload.append_varint(window_id);
    payload.append_varint(state_id);
    payload.append_varint(static_cast<std::int32_t>(count));
    for (std::size_t i = 0; i < count; ++i) {
        const auto& item = items[i];
        if (i >= top_patches.size()) {
            append_snapshot_item(entity_id, payload, item, local_slots[i], false);
        } else if (item.count <= 0) {
            payload.append_varint(0);
        } else {
            payload.append_varint(item.count);
            payload.append_varint(item.item_registry_id);
            const auto& patch = top_patches[i];
            payload.append(patch.data(), patch.size());
        }
    }
    if (cursor.empty()) payload.append_varint(0);
    else payload.append(cursor.data(), cursor.size());
    packet_append(out, kPlayClientboundContainerSetContent, payload.data(), payload.size());
}

void append_play_block_action(WriteBuffer& out, int x, int y, int z,
                              std::int32_t byte1, std::int32_t byte2,
                              std::int32_t block_id) {
    WriteBuffer payload;
    payload.append_i64(pack_block_pos(x, y, z));
    payload.append_u8(static_cast<std::uint8_t>(byte1 & 0xFF));
    payload.append_u8(static_cast<std::uint8_t>(byte2 & 0xFF));
    payload.append_varint(block_id);
    packet_append(out, kPlayClientboundBlockAction, payload.data(), payload.size());
}

bool parse_play_set_carried_item(const PacketView& packet, std::int32_t& slot,
                                 std::string& why) {
    if (packet.id != kPlayServerboundSetCarriedItem) {
        why = "play: Set Carried Item 包 ID 不符";
        return false;
    }
    // 774 实测：payload = short(slot)（2 字节大端，不是 VarInt）。
    if (packet.length != 2) {
        why = "play: invalid Set Carried Item payload length " +
              std::to_string(packet.length) + " (want 2)";
        return false;
    }
    Reader payload(packet.payload, packet.length);
    std::uint16_t raw = 0;
    if (payload.read_u16(raw) != CodecError::none || !payload.empty()) {
        why = "play: invalid Set Carried Item payload";
        return false;
    }
    slot = static_cast<std::int32_t>(static_cast<std::int16_t>(raw));
    return true;
}

// ---------------------------------------------------------------------------
//  Serverbound Set Creative Mode Slot(0x37) 解析（线缆/边界见 play_state.h 注释）
//
//  真实 codec 解码验证：slot=36 REDSTONE_BLOCK x64 = 00 24 40 CF 05 00 00
//  （short 大端 + VarInt(64) + VarInt(719) + VarInt(0) + VarInt(0)）。
//  DataComponent 补丁的值长度由各组件 codec 决定，native 无注册表 → **不猜**：
//  只要 added/removed 组件数 > 0 就标记 has_components=true，由调用方显式拒绝。
// ---------------------------------------------------------------------------
bool parse_play_set_creative_mode_slot(const PacketView& packet,
                                       PlayCreativeModeSlot& out, std::string& why) {
    if (packet.id != kPlayServerboundSetCreativeModeSlot) {
        why = "play: Set Creative Mode Slot 包 ID 不符";
        return false;
    }
    out = PlayCreativeModeSlot{};
    Reader payload(packet.payload, packet.length);
    std::uint16_t raw_slot = 0;
    if (payload.read_u16(raw_slot) != CodecError::none) {
        why = "play: Set Creative Mode Slot payload truncated (slot)";
        return false;
    }
    out.slot = static_cast<std::int32_t>(static_cast<std::int16_t>(raw_slot));
    std::int32_t count = 0;
    if (payload.read_varint(count) != CodecError::none) {
        why = "play: Set Creative Mode Slot payload truncated (count)";
        return false;
    }
    if (count <= 0) {
        // 空栈：ItemStack 线缆只写一个 0，后面不允许再有字节。
        if (!payload.empty()) {
            why = "play: Set Creative Mode Slot trailing bytes after empty stack";
            return false;
        }
        out.count = 0;
        out.item_id = 0;
        out.has_components = false;
        return true;
    }
    std::int32_t item_id = 0;
    if (payload.read_varint(item_id) != CodecError::none) {
        why = "play: Set Creative Mode Slot payload truncated (itemId)";
        return false;
    }
    if (item_id < 0) {
        why = "play: Set Creative Mode Slot negative itemId";
        return false;
    }
    out.count = count;
    out.item_id = item_id;
    std::int32_t added_components = 0;
    if (payload.read_varint(added_components) != CodecError::none) {
        why = "play: Set Creative Mode Slot payload truncated (addedComponents)";
        return false;
    }
    if (added_components > 0) {
        out.has_components = true;  // 组件值长度不可知：调用方拒绝，不伪造
        return true;
    }
    std::int32_t removed_components = 0;
    if (payload.read_varint(removed_components) != CodecError::none) {
        why = "play: Set Creative Mode Slot payload truncated (removedComponents)";
        return false;
    }
    if (removed_components > 0) {
        out.has_components = true;
        return true;
    }
    if (!payload.empty()) {
        why = "play: Set Creative Mode Slot trailing bytes";
        return false;
    }
    return true;
}

bool play_command_dispatch_available(std::string* why) {
    // P0（用户实测 bug）修复：不再硬编码 false（旧理由"getCommand() 返回 null /
    // 没有命令注册表 / C++ 无法调用命令执行"在 command-exec 交付后已全部过时）。
    // 真实探测在 acceptor.cpp（JNI 解析在该 TU）：JVM + FindClass +
    // GetStaticMethodID("executeFromNetwork","(JLjava/lang/String;)Ljava/lang/String;")
    // 命中 → true；否则 false + 当前真实原因。探测结果缓存，每命令只剩原子读。
    return play_command_bridge_probe(why);
}

// ===========================================================================
//  P1-13：光照随方块变更传播（实现）
//
//  数据流：play_store_write_block（连接线程）-> 固定环登记 -> 宿主 tick 线程
//  play_light_flush() -> 逐区块光照缓存（mc_light_domain）增量重算 -> 编码
//  Light Update (0x2F) payload -> play_send_encoded_packet 广播。
//
//  连接线程将每次方块变更写入固定容量的环。环满时丢弃超限记录并使缓存失效，
//  后续更新重新构建光照域。flush 无记录时只检查环状态。
// ===========================================================================
namespace {

constexpr std::size_t kLightPendingMax = 8192; // 变更记录固定环容量
constexpr int kLightCacheSlots = 16;          // 缓存区块光照域及最近发出的区段
constexpr std::size_t kLightJobsMax = 72;      // 单次 flush 最多区块任务数

struct LightPendingChange {
    int x = 0;
    int y = 0;
    int z = 0;
    std::uint32_t old_state = 0;
    std::uint32_t new_state = 0;
    bool update_light = true;
    bool notify_neighbors = true;
};

struct LightPendingRing {
    std::mutex mutex;
    LightPendingChange items[kLightPendingMax];
    std::size_t count = 0;
    std::uint64_t dropped_total = 0;
};

LightPendingRing& light_ring() {
    static LightPendingRing ring;
    return ring;
}

struct LightCacheSlot {
    bool used = false;
    int cx = 0;
    int cz = 0;
    std::uint64_t last_tick = 0;
    mc_light_domain* dom = nullptr;
    bool domain_current = false;
    mc_light_chunk* published = nullptr; // Last successfully sent light for this coordinate.
    bool has_baseline = false;
};

struct LightPropRuntime {
    LightCacheSlot slots[kLightCacheSlots];
    mc_chunk_store* store = nullptr;
    mc_light_chunk* lc = nullptr; // Reused export buffer; exchanged with the published snapshot.
    std::vector<std::uint8_t> encode_buf;
    PlayLightPropStats stats{};
    std::uint64_t dropped_seen = 0;            // 已并入 stats.dropped_records 的累计值
};

LightPropRuntime& light_runtime() {
    static LightPropRuntime rt;
    return rt;
}

// 整域重建任务：每个 job 对应独立缓存槽与 thread_local 光照工作区；tick 线程
// 提交后等待全部完成，期间不推进世界写入，结束后按原 job 顺序导出/发送。
struct ParallelLightBuild {
    mc_chunk_store* store = nullptr;
    LightCacheSlot* slots[kLightJobsMax]{};
    int cx[kLightJobsMax]{};
    int cz[kLightJobsMax]{};
    std::uint8_t ready[kLightJobsMax]{};
    std::uint64_t ns[kLightJobsMax]{};
    int count = 0;
};

void parallel_light_build_one(void* raw, int index) {
    auto& task = *static_cast<ParallelLightBuild*>(raw);
    if (index < 0 || index >= task.count || task.slots[index] == nullptr) return;
    const auto start = std::chrono::steady_clock::now();
    const int rc = mc_light_domain_build(task.slots[index]->dom, task.store,
                                         task.cx[index], task.cz[index]);
    task.ns[index] = static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now() - start).count());
    task.ready[index] = (rc == MC_LIGHT_OK) ? 1u : 0u;
}

// Preserve published light when rebuilding the same live domain after a stale
// old_state or multi-block change. A different coordinate starts without a baseline.
LightCacheSlot* light_slot_resolve(LightPropRuntime& rt, int cx, int cz,
                                   std::uint64_t tick_index,
                                   const LightCacheSlot* const* exclude = nullptr,
                                   int exclude_count = 0) {
    const auto excluded = [&](const LightCacheSlot* candidate) {
        if (exclude == nullptr) return false;
        for (int i = 0; i < exclude_count; ++i) {
            if (exclude[i] == candidate) return true;
        }
        return false;
    };
    LightCacheSlot* victim = nullptr;
    for (LightCacheSlot& slot : rt.slots) {
        if (slot.used && slot.cx == cx && slot.cz == cz) {
            slot.last_tick = tick_index;
            return &slot;
        }
        if (!slot.used && victim == nullptr && !excluded(&slot)) {
            victim = &slot;
        }
    }
    if (victim == nullptr) {
        for (LightCacheSlot& slot : rt.slots) {
            if (excluded(&slot)) continue;
            if (victim == nullptr || slot.last_tick < victim->last_tick) {
                victim = &slot;
            }
        }
    }
    if (victim == nullptr) return nullptr;
    victim->used = true;
    victim->cx = cx;
    victim->cz = cz;
    victim->last_tick = tick_index;
    victim->domain_current = false;
    victim->has_baseline = false;
    return victim;
}

// Lite 仅回收可从 store 重算的域，保留全部发送基线及原有坐标淘汰顺序。
// 单个域的三个 44×44×384 数组约占 2.13 MiB。tick 线程独占这些指针。
mc_light_domain* acquire_light_domain(LightPropRuntime& rt,
                                      const LightCacheSlot* const* exclude = nullptr,
                                      int exclude_count = 0) {
    const auto excluded = [&](const LightCacheSlot* candidate) {
        if (exclude == nullptr) return false;
        for (int i = 0; i < exclude_count; ++i) {
            if (exclude[i] == candidate) return true;
        }
        return false;
    };
    static const bool lite = [] {
        const char* value = std::getenv("ASTRIUM_LITE");
        return value && std::strcmp(value, "1") == 0;
    }();
    if (lite) {
        constexpr int kLiteDomains = 4;
        int allocated = 0;
        LightCacheSlot* oldest = nullptr;
        for (auto& candidate : rt.slots) {
            if (candidate.dom == nullptr) continue;
            ++allocated;
            if (excluded(&candidate)) continue;
            if (oldest == nullptr || candidate.domain_current < oldest->domain_current ||
                (candidate.domain_current == oldest->domain_current && candidate.last_tick < oldest->last_tick)) {
                oldest = &candidate;
            }
        }
        if (allocated >= kLiteDomains && oldest != nullptr) {
            oldest->domain_current = false;
            return std::exchange(oldest->dom, nullptr);
        }
    }
    return mc_light_domain_create();
}

template <typename Visit>
void for_affected_light_chunks(int x, int z, Visit&& visit) {
    const int cx = x >> 4;
    const int cz = z >> 4;
    const int lx = x & 15;
    const int lz = z & 15;
    // At least one light level is lost on every horizontal step.
    for (int dz = -1; dz <= 1; ++dz) {
        const int distance_z = dz < 0 ? lz + 1 : (dz > 0 ? 16 - lz : 0);
        for (int dx = -1; dx <= 1; ++dx) {
            const int distance_x = dx < 0 ? lx + 1 : (dx > 0 ? 16 - lx : 0);
            if (distance_x + distance_z <= MC_LIGHT_HALO) {
                visit(cx + dx, cz + dz, dx != 0 || dz != 0);
            }
        }
    }
}

// Block light in the two skyless dimensions never enters the overworld
// neighbour/sky simulation. Coalesce by resident chunk, including the halo.
// At most two stores x 4096 resident chunks can be waiting simultaneously.
struct SideLightQueue {
    struct Job {
        int dim, cx, cz;
        std::uint32_t sections;
    };
    std::mutex mutex;
    std::unordered_map<std::uint64_t, std::uint32_t> pending;
    std::array<std::uint64_t, 8192> order{};
    std::size_t head = 0;
    std::atomic<std::size_t> count{0};
    std::uint64_t dropped = 0;

    // Store coordinates are signed 17-bit numbers (-65536..65535).
    void add(Job job) noexcept {
        const auto key = (static_cast<std::uint64_t>(job.dim) << 34) |
                         (static_cast<std::uint64_t>(job.cx + 65536) << 17) |
                         static_cast<std::uint64_t>(job.cz + 65536);
        if (auto found = pending.find(key); found != pending.end()) {
            found->second |= job.sections;
            return;
        }
        if (pending.size() < order.size()) {
            try {
                order[(head + pending.size()) % order.size()] = key;
                pending.emplace(key, job.sections);
                count.store(pending.size(), std::memory_order_release);
                return;
            } catch (const std::bad_alloc&) {}
        }
        if (++dropped == 1) std::fprintf(stderr, "[light] secondary pending queue unavailable\n");
    }

    bool take(Job& out) {
        std::lock_guard lock(mutex);
        if (pending.empty()) return false;
        const auto key = order[head];
        head = (head + 1) % order.size();
        const auto it = pending.find(key);
        out = {static_cast<int>(key >> 34), static_cast<int>((key >> 17) & 0x1ffff) - 65536,
               static_cast<int>(key & 0x1ffff) - 65536, it->second};
        pending.erase(it);
        count.store(pending.size(), std::memory_order_release);
        return true;
    }
};

SideLightQueue& side_lights() {
    static SideLightQueue queue;
    return queue;
}

void flush_side_lights(LightPropRuntime& rt) {
    auto& queue = side_lights();
    if (queue.count.load(std::memory_order_acquire) == 0) return;
    auto* light = thread_light_chunk();
    if (!light) return;
    // Delay excess work, retaining the full dirty mask. Limit the number of
    // lookups as well as expensive rebuilds, even if all viewers have left.
    const auto start = std::chrono::steady_clock::now();
    unsigned rebuilds = 0;
    SideLightQueue::Job job{};
    for (int i = 0; i < 128 && rebuilds < 8 && queue.take(job); ++i) {
        auto* store = mc_store_dimension_store(job.dim);
        if (!store || !mc_store_chunk_is_loaded(store, job.cx, job.cz) ||
            !play_chunk_has_viewers(job.dim, job.cx, job.cz)) continue;
        ++rebuilds;
        mc::lighting::Revisions before, after;
        mc::lighting::revisions(store, job.cx, job.cz, before);
        const int result = mc_light_compute(light, store, job.cx, job.cz);
        mc::lighting::revisions(store, job.cx, job.cz, after);
        if (before != after) {
            std::lock_guard lock(queue.mutex);
            queue.add(job);
            break;
        }
        ++rt.stats.full_rebuilds;
        std::size_t size = 0;
        if (rt.encode_buf.empty()) rt.encode_buf.resize(MC_NET_LIGHT_UPDATE_MAX_BYTES);
        if (result == MC_LIGHT_OK && mc_net_encode_side_light_update(light, job.cx, job.cz,
                job.sections, rt.encode_buf.data(), rt.encode_buf.size(), &size) == MC_CHUNK_ENCODE_OK) {
            rt.stats.sent_conns += play_broadcast_chunk_light(job.dim, job.cx, job.cz,
                                                             rt.encode_buf.data(), size);
            ++rt.stats.chunks_flushed;
        } else {
            ++rt.stats.failed;
        }
        if (std::chrono::steady_clock::now() - start >= std::chrono::milliseconds(5)) break;
    }
}

void mark_changed_saved_light(const mc_chunk_store* store, int x, int z) {
    auto& live = live_light_chunks();
    std::lock_guard<std::mutex> guard(live.mutex);
    if (live.store != store) {
        live.store = store;
        live.chunks.clear();
        live.all = false;
    }
    if (live.all) {
        return;
    }
    try {
        for_affected_light_chunks(x, z, [&](int cx, int cz, bool) {
            live.chunks.insert(light_chunk_key(cx, cz));
        });
        if (live.chunks.size() <= 65536) {
            return;
        }
    } catch (const std::bad_alloc&) {
        // Recompute all joins if the tracker cannot keep the invalidation.
    }
    live.all = true;
    live.chunks.clear();
}

void mark_all_live_chunk_light(const mc_chunk_store* store) {
    auto& live = live_light_chunks();
    std::lock_guard<std::mutex> guard(live.mutex);
    live.store = store;
    live.all = store != nullptr;
    live.chunks.clear();
}

bool changes_light(const LightPendingChange& change) noexcept {
    return change.update_light && mc_light_state_changes(change.old_state, change.new_state) != 0;
}

std::uint32_t light_changed_sections(mc_light_chunk* before, mc_light_chunk* after,
                                    const std::uint8_t* (*section)(mc_light_chunk*, int)) {
    std::uint32_t changed = 0;
    for (int i = 0; i < MC_LIGHT_SECTIONS; ++i) {
        if (std::memcmp(section(before, i), section(after, i), MC_LIGHT_SECTION_BYTES) != 0) {
            changed |= std::uint32_t{1} << i;
        }
    }
    return changed;
}

} // namespace

static void queue_light_change(int x, int y, int z, std::uint32_t old_state,
                               std::uint32_t new_state, bool update_light, bool notify_neighbors) noexcept {
    if (old_state != new_state) {
        mark_changed_saved_light(mc_store_current(), x, z);
    }
    LightPendingRing& ring = light_ring();
    std::lock_guard<std::mutex> guard(ring.mutex);
    if (ring.count >= kLightPendingMax) {
        ++ring.dropped_total;
        return;
    }
    LightPendingChange& rec = ring.items[ring.count++];
    rec.x = x;
    rec.y = y;
    rec.z = z;
    rec.old_state = old_state;
    rec.new_state = new_state;
    rec.update_light = update_light;
    rec.notify_neighbors = notify_neighbors;
}

void play_light_mark_change(int x, int y, int z, std::uint32_t old_state,
                            std::uint32_t new_state, bool update_light) noexcept {
    queue_light_change(x, y, z, old_state, new_state, update_light, true);
}

void play_light_mark_change_dim(int dimension, int x, int y, int z, std::uint32_t old_state,
                                std::uint32_t new_state, bool update_light) noexcept {
    if (dimension == 0) {
        play_light_mark_change(x, y, z, old_state, new_state, update_light);
        return;
    }
    if ((dimension != 1 && dimension != 2) || static_cast<unsigned>(y) > 255 ||
        !update_light || play_slots_count() == 0 ||
        !mc_light_state_changes(old_state, new_state)) return;
    auto* store = mc_store_dimension_store(dimension);
    if (!store) return;
    const int bottom = 1 + (std::max(0, y - MC_LIGHT_HALO) >> 4);
    const int top = 1 + (std::min(255, y + MC_LIGHT_HALO) >> 4);
    const auto sections = (1u << (top + 1)) - (1u << bottom);
    auto& queue = side_lights();
    std::lock_guard lock(queue.mutex);
    for_affected_light_chunks(x, z, [&](int cx, int cz, bool) {
        if (mc_store_chunk_is_loaded(store, cx, cz)) queue.add({dimension, cx, cz, sections});
    });
}

void play_light_mark_engine_redstone(int x, int y, int z, std::uint32_t old_state,
                                    std::uint32_t new_state) noexcept {
    // 引擎已传播红石线或灯的变化。光照仍照常更新，刷新时再检查是否需要回退。
    queue_light_change(x, y, z, old_state, new_state, true, false);
}

void play_light_cache_invalidate() noexcept {
    for (LightCacheSlot& slot : light_runtime().slots) {
        // Clients can join against the recomputed store after an external write,
        // so an older published snapshot is no longer a common baseline.
        slot.domain_current = false;
        slot.has_baseline = false;
    }
    mark_all_live_chunk_light(mc_store_current());
}

void play_light_prop_release() noexcept {
    {
        auto& queue = side_lights();
        std::lock_guard lock(queue.mutex);
        queue.pending.clear();
        queue.count.store(0, std::memory_order_release);
        queue.head = queue.dropped = 0;
    }
    LightPropRuntime& rt = light_runtime();
    for (LightCacheSlot& slot : rt.slots) {
        mc_light_domain_destroy(slot.dom);
        mc_light_destroy(slot.published);
        slot = {};
    }
    rt.store = nullptr;
    mark_all_live_chunk_light(nullptr);
    if (rt.lc != nullptr) {
        mc_light_destroy(rt.lc);
        rt.lc = nullptr;
    }
    rt.encode_buf.clear();
    rt.encode_buf.shrink_to_fit();
}

PlayLightPropStats play_light_prop_stats() noexcept {
    LightPropRuntime& rt = light_runtime();
    PlayLightPropStats out = rt.stats;
    LightPendingRing& ring = light_ring();
    {
        std::lock_guard<std::mutex> guard(ring.mutex);
        out.pending = ring.count;
        out.dropped_records = ring.dropped_total;
    }
    {
        auto& queue = side_lights();
        std::lock_guard lock(queue.mutex);
        out.pending += queue.pending.size();
        out.dropped_records += queue.dropped;
    }
    return out;
}

// ===========================================================================
//  R4：同 tick 批量方块变更聚合（Section Blocks Update / multi_block_change 0x52）
//
//  **判据（javap ChunkHolder.broadcastChanges，发送侧权威）**：每个 section 收集本
//  tick 的变更位置 ShortSet；
//      ShortSet.size() == 1 -> ClientboundBlockUpdatePacket(0x08)（单块）
//      否则                 -> ClientboundSectionBlocksUpdatePacket(0x52)（批量）
//
//  旧实现：每个方块变更**立刻**广播 1 个 0x08 —— 同 tick 3 连放 = 3 个 0x08、
//  0 个 0x52，与 Paper 实测不符（R4 REPORT §3.3）。本模块把"发包"推迟到 tick 边界：
//    · 每个变更只入队（固定容量、无堆分配、互斥锁保护；任意线程可登记）；
//    · tick 边界（play_light_flush 入口；连接循环 200 ms 钩子仅在 tick 未驱动时兜底）
//      按 section 分组、同 localPos 后写覆盖（等价 Paper 广播时读 section 现状态），
//      然后 1 条 -> 0x08，>=2 条 -> 0x52。
//  队列上限 kBlockUpdatePendingMax：满则丢弃 + **明确日志**（绝不静默无限增长）。
// ===========================================================================
namespace {
constexpr std::size_t kBlockUpdatePendingMax = 4096;   // 16³：一个 section 的全量上限
constexpr std::uint32_t kSectionLocalMax = 4096;       // localPos 12 位 -> 0..4095
constexpr std::int64_t kBlockUpdateStaleFlushMs = 150; // 连接循环兜底阈值（> 200ms 钩子周期的一半）

struct BlockUpdatePending {
    int x;
    int y;
    int z;
    int dimension = 0;  // B2：所属维度（0/1/2）
    std::uint32_t state_id;
    std::uint64_t seq;  // 入队序号：同 localPos 去重时"后写覆盖"
};

struct BlockUpdateRing {
    std::mutex mutex;
    std::size_t count = 0;
    std::uint64_t dropped_total = 0;
    std::uint64_t next_seq = 0;
    // 写入端持有 mutex；发送端持有 flush_mutex，直到整批发送完才允许再次换页。
    unsigned writing = 0;
    BlockUpdatePending pages[2][kBlockUpdatePendingMax];
};

BlockUpdateRing& block_update_ring() noexcept {
    static BlockUpdateRing ring;
    return ring;
}

std::atomic<std::uint64_t> g_block_update_dropped_reported{0};
std::atomic<std::int64_t> g_block_update_last_flush_ms{0};

std::int64_t block_update_now_ms() noexcept {
    return static_cast<std::int64_t>(
        std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now().time_since_epoch())
            .count());
}
}  // namespace

void play_broadcast_block_update(int x, int y, int z, std::uint32_t state_id,
                                 int dimension) noexcept {
    if (play_slots_count() == 0) {
        return; // 无 PLAY 连接：连入队都不做（下次进服走整区块包）
    }
    if (dimension < 0 || dimension > 2) {
        dimension = mc_store_dimension(mc_store_current());
        if (dimension < 0 || dimension > 2) dimension = 0;
    }
    // 锻造台没有方块实体版本号，必须在合并/丢弃广播前记录曾被替换的窗口。
    mc::smithing::observe_block_update(x, y, z, state_id, dimension);
    BlockUpdateRing& ring = block_update_ring();
    std::lock_guard<std::mutex> guard(ring.mutex);
    if (ring.count >= kBlockUpdatePendingMax) {
        ++ring.dropped_total;  // 满：丢弃 + 计数（flush 时明确日志）
        return;
    }
    BlockUpdatePending& rec = ring.pages[ring.writing][ring.count++];
    rec.x = x;
    rec.y = y;
    rec.z = z;
    rec.dimension = dimension;
    rec.state_id = state_id;
    rec.seq = ring.next_seq++;
}

void play_block_updates_flush() noexcept {
    // The tick and the connection fallback must publish batches in drain order.
    static std::mutex flush_mutex;
    std::unique_lock flush_guard(flush_mutex, std::try_to_lock);
    if (!flush_guard.owns_lock()) return;
    BlockUpdateRing& ring = block_update_ring();
    BlockUpdatePending* batch = nullptr;
    std::size_t n = 0;
    std::uint64_t dropped = 0;
    {
        std::lock_guard<std::mutex> guard(ring.mutex);
        n = ring.count;
        if (n > kBlockUpdatePendingMax) {
            n = kBlockUpdatePendingMax;  // 不可达（登记时已封顶）
        }
        if (n > 0) {
            batch = ring.pages[ring.writing];
            ring.writing ^= 1u;
            ring.count = 0;
        }
        dropped = ring.dropped_total;
    }
    // 记录 flush 时刻：连接循环兜底据此判断"tick 是否在驱动"（每 tick 都更新）。
    g_block_update_last_flush_ms.store(block_update_now_ms(), std::memory_order_relaxed);
    if (dropped != 0) {
        const std::uint64_t reported =
            g_block_update_dropped_reported.exchange(dropped, std::memory_order_relaxed);
        if (reported != dropped) {
            std::fprintf(stderr,
                         "[blockupdate] pending queue FULL (cap=%zu): %llu change(s) "
                         "dropped total (clients may desync until chunk reload)\n",
                         kBlockUpdatePendingMax,
                         static_cast<unsigned long long>(dropped));
        }
    }
    if (n == 0 || play_slots_count() == 0) {
        return;
    }
    // Send the live state of each dirty position. Enqueue order can differ from
    // commit order when a network write races a plugin or engine write.
    const mc_chunk_store* store = mc_store_current();
    // 按 (维度, section) 分组（排序键 = 维度 + SectionPos 打包值；组内按入队序号）。
    std::sort(batch, batch + n,
              [](const BlockUpdatePending& a, const BlockUpdatePending& b) {
                  if (a.dimension != b.dimension) return a.dimension < b.dimension;
                  const std::int64_t ka = pack_section_pos(a.x >> 4, a.y >> 4, a.z >> 4);
                  const std::int64_t kb = pack_section_pos(b.x >> 4, b.y >> 4, b.z >> 4);
                  if (ka != kb) {
                      return ka < kb;
                  }
                  return a.seq < b.seq;
              });
    // flush_guard 覆盖排序、去重和发送；tick 与兜底线程共用一份临时表。
    // 去重 scratch：stamp/state 按 localPos 索引（generation 免每次清零）。
    static std::uint32_t stamp[kSectionLocalMax];
    static std::uint32_t state_at[kSectionLocalMax];
    static std::uint16_t pos_at[kSectionLocalMax];
    static std::uint32_t generation = 0;
    // Lite 在本轮 flush 内拼接完整帧；复用 flush_guard 保护的缓冲，不跨 tick 延迟。
    // Adjacent sections of the same chunk have the same audience. Encode
    // each section once and enqueue a bounded group per interested viewer.
    static WriteBuffer frames;
    int frames_dim = 0, frames_cx = 0, frames_cz = 0;
    const auto send_batch = [&] {
        if (!frames.empty()) {
            play_broadcast_chunk_frames(frames, frames_dim, frames_cx, frames_cz);
            frames.clear();
        }
    };
    const auto emit = [&](int dim, int cx, int cz, std::int32_t id, const WriteBuffer& payload) {
        constexpr std::size_t limit = 16 * 1024;
        if (frames_dim != dim || frames_cx != cx || frames_cz != cz ||
            frames.size() + payload.size() + 10 > limit) send_batch();
        frames_dim = dim;
        frames_cx = cx;
        frames_cz = cz;
        packet_append(frames, id, payload.data(), payload.size());
    };
    std::size_t i = 0;
    while (i < n) {
        const int gdim = batch[i].dimension;
        const auto* gstore = store && mc_store_dimension(store) == gdim
            ? store : mc_store_dimension_store(gdim);
        const int sx = batch[i].x >> 4;
        const int sy = batch[i].y >> 4;
        const int sz = batch[i].z >> 4;
        const std::int64_t section_key = pack_section_pos(sx, sy, sz);
        std::size_t j = i + 1;
        while (j < n && batch[j].dimension == gdim &&
               pack_section_pos(batch[j].x >> 4, batch[j].y >> 4,
                                batch[j].z >> 4) == section_key) {
            ++j;
        }
        ++generation;
        if (generation == 0) {  // 回绕：清 stamp 后从 1 重新开始（不可达）
            std::memset(stamp, 0, sizeof(stamp));
            generation = 1;
        }
        std::size_t uniq = 0;
        for (std::size_t k = i; k < j; ++k) {
            const std::uint32_t local =
                pack_section_local_pos(batch[k].x, batch[k].y, batch[k].z);
            if (stamp[local] != generation) {
                stamp[local] = generation;
                pos_at[uniq++] = static_cast<std::uint16_t>(local);
            }
            state_at[local] = batch[k].state_id;  // 后写覆盖 = 最新 state
        }
        const auto current_state = [&](std::uint16_t local) {
            if (gstore == nullptr) return state_at[local];
            return mc_store_get(gstore, sx * 16 + (local >> 8), sy * 16 + (local & 15),
                                sz * 16 + ((local >> 4) & 15));
        };
        if (uniq == 1) {
            // 1 条：Block Update(0x08) = i64(packed BlockPos) + VarInt(stateId)。
            WriteBuffer payload;
            payload.append_i64(pack_block_pos(batch[i].x, batch[i].y, batch[i].z));
            payload.append_varint(
                static_cast<std::int32_t>(current_state(pos_at[0]) & 0x7FFFFFFFU));
            emit(gdim, sx, sz, kPlayClientboundBlockUpdate, payload);
        } else {
            // >=2 条：Section Blocks Update(0x52) = i64(SectionPos) + VarInt(count)
            //          + count × VarLong(stateId << 12 | localPos)。
            WriteBuffer payload;
            payload.append_i64(section_key);
            payload.append_varint(static_cast<std::int32_t>(uniq));
            for (std::size_t r = 0; r < uniq; ++r) {
                const std::uint64_t packed =
                    (static_cast<std::uint64_t>(current_state(pos_at[r]) & 0x7FFFFFFFU) << 12U) |
                    static_cast<std::uint64_t>(pos_at[r] & 0xFFFU);
                payload.append_varlong(static_cast<std::int64_t>(packed));
            }
            emit(gdim, sx, sz, kPlayClientboundSectionBlocksUpdate, payload);
        }
        i = j;
    }
    send_batch();
}

void play_block_updates_flush_if_stale() noexcept {
    const std::int64_t now = block_update_now_ms();
    const std::int64_t last = g_block_update_last_flush_ms.load(std::memory_order_relaxed);
    if (last == 0 || now - last >= kBlockUpdateStaleFlushMs) {
        play_block_updates_flush();
    }
}

void play_light_flush(struct mc_chunk_store* store, std::uint64_t tick_index,
                      bool diag) noexcept {
    // R4：tick 边界先 flush 方块更新聚合队列（本 tick 的引擎写入 + 连接线程登记都
    // 已在此前完成）——同 tick 同 section >=2 条 -> 1 个 0x52，单条 -> 0x08。
    // 放在函数入口是为了覆盖本函数内部的全部提前 return 分支（无 dirty 时同样 flush）。
    play_block_updates_flush();
    const auto t0 = std::chrono::steady_clock::now();
    LightPropRuntime& rt = light_runtime();
    try {
        flush_side_lights(rt);
    } catch (const std::bad_alloc&) {
        ++rt.stats.failed;
    }
    LightPendingRing& ring = light_ring();

    static thread_local LightPendingChange batch[kLightPendingMax];
    std::size_t n = 0;
    std::uint64_t dropped_now = 0;
    {
        std::lock_guard<std::mutex> guard(ring.mutex);
        n = ring.count;
        if (n > kLightPendingMax) {
            n = kLightPendingMax; // 不可达（登记时已封顶）
        }
        if (n > 0) {
            std::memcpy(batch, ring.items, n * sizeof(batch[0]));
            ring.count = 0;
        }
        dropped_now = ring.dropped_total;
    }
    if (rt.store != store) {
        for (auto& slot : rt.slots) {
            slot.used = false;
            slot.domain_current = false;
            slot.has_baseline = false;
        }
        rt.store = store;
    }
    if (dropped_now != rt.dropped_seen) {
        // Unknown committed changes invalidate both cached calculations and joins from disk.
        rt.stats.dropped_records += dropped_now - rt.dropped_seen;
        rt.dropped_seen = dropped_now;
        play_light_cache_invalidate();
    }
    if (n == 0) {
        return; // 默认路径：无方块变更 -> 一次 mutex + 长度判断后返回，0 输出
    }
    rt.stats.dirty_records += n;

    // ---- 1) 交给方块刻引擎（tick 线程；引擎单线程，不能在连接线程调用）----
    //   引擎据此登记 6 邻居 -> 下一 tick 的 mc_world_updates_tick 处理真实规则
    //   （立地火把失去支撑掉落等）。
    std::size_t light_count = 0;
    for (std::size_t i = 0; i < n; ++i) {
        const LightPendingChange& change = batch[i];
        if (change.notify_neighbors || !mc::world::can_skip_wire_replay()) {
            (void)mc_world_updates_notify(change.x, change.y, change.z,
                                          change.old_state, change.new_state);
        }
        // Redstone placement/QC/cache notifications for every committed tick-boundary
        // change (network place/break, /setblock, /fill, plugin setType).
        mc_redstone_on_world_change(change.x, change.y, change.z,
                                    change.old_state, change.new_state);
        if (changes_light(change)) {
            if (light_count != i) batch[light_count] = change;
            ++light_count;
        }
    }
    n = light_count;
    if (n == 0) {
        return;
    }

    if (store == nullptr) {
        return;
    }

    // Group by light domain. Multiple changes in one domain use a fresh calculation.
    bool jobs_overflowed = false;
    struct Job {
        int cx;
        int cz;
        std::int32_t first;
        std::int32_t count;
        bool neighbor; // true = 跨区块边界变更触发的相邻区块重建
    };
    Job jobs[kLightJobsMax];
    std::int32_t job_count = 0;
    const auto job_find = [&](int cx, int cz) -> std::int32_t {
        for (std::int32_t k = 0; k < job_count; ++k) {
            if (jobs[k].cx == cx && jobs[k].cz == cz) {
                return k;
            }
        }
        return -1;
    };
    const auto job_add = [&](int cx, int cz, std::int32_t first, bool neighbor) {
        const std::int32_t found = job_find(cx, cz);
        if (found >= 0) {
            jobs[found].count += 1;
            jobs[found].neighbor = jobs[found].neighbor || neighbor;
            return;
        }
        if (job_count >= static_cast<std::int32_t>(kLightJobsMax)) {
            jobs_overflowed = true;
            return;
        }
        Job& job = jobs[job_count++];
        job.cx = cx;
        job.cz = cz;
        job.first = first;
        job.count = 1;
        job.neighbor = neighbor;
    };
    for (std::size_t i = 0; i < n; ++i) {
        job_add(batch[i].x >> 4, batch[i].z >> 4, static_cast<std::int32_t>(i), false);
    }
    // 边界外仍可收到大于 0 的亮度，按实际光照传播距离更新相邻区块。
    for (std::size_t i = 0; i < n; ++i) {
        const auto first = static_cast<std::int32_t>(i);
        for_affected_light_chunks(batch[i].x, batch[i].z, [&](int cx, int cz, bool neighbor) {
            if (neighbor) {
                job_add(cx, cz, first, true);
            }
        });
    }

    if (jobs_overflowed) {
        play_light_cache_invalidate();
    }
    const bool online = play_slots_count() != 0;
    for (std::int32_t k = 0; k < job_count; ++k) {
        if (!online) {
            for (auto& slot : rt.slots) {
                if (slot.used && slot.cx == jobs[k].cx && slot.cz == jobs[k].cz) {
                    slot.domain_current = false;
                    slot.has_baseline = false;
                }
            }
        }
    }
    if (!online) {
        return;
    }

    if (rt.lc == nullptr) {
        rt.lc = mc_light_create();
        if (rt.lc == nullptr) {
            ++rt.stats.failed;
            return;
        }
    }
    if (rt.encode_buf.size() != MC_NET_LIGHT_UPDATE_MAX_BYTES) {
        rt.encode_buf.resize(MC_NET_LIGHT_UPDATE_MAX_BYTES);
    }

    // 774 Play clientbound light_update. The join/view path still uses 0x2C.
    constexpr std::uint32_t kAllLightSections = (std::uint32_t{1} << MC_LIGHT_SECTIONS) - 1u;
    std::uint64_t payload_bytes = 0;
    std::uint64_t export_ns_total = 0;
    std::uint64_t diff_ns_total = 0;
    const auto elapsed_ns = [](auto start) {
        return static_cast<std::uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now() - start).count());
    };
    std::uint64_t sent_total = 0;
    std::uint64_t encode_ns_last = 0;
    std::uint64_t rebuild_ns = 0, send_ns = 0;
    // 整域并行的安全条件：仅当本次 flush 前所有缓存槽都空闲（冷启动）时，前 16 个
    // 域按旧串行顺序分配为 slots[0..n-1]，并行构建不会改变槽驱逐、基线或 delta 帧；
    // 后续任务及热缓存 tick 仍走原逐任务路径，保证逐字节包序列与旧行为一致。
    bool cold_light_cache = true;
    for (const auto& slot : rt.slots) {
        if (slot.used) { cold_light_cache = false; break; }
    }
    // 热缓存：先用与 light_slot_resolve 完全一致的影子元数据模拟旧串行分配；只有
    // 全部 job 分配到互不相同的槽（无同 tick 复用/驱逐冲突）时才整批并行，否则
    // 退回原逐任务路径。这样并行不改变槽驱逐、published 基线与 delta 帧。
    bool hot_parallel_distinct = false;
    if (!cold_light_cache && job_count > 1) {
        struct ShadowSlot {
            bool used = false;
            int cx = 0;
            int cz = 0;
            std::uint64_t last_tick = 0;
        };
        ShadowSlot shadow[kLightCacheSlots];
        for (int i = 0; i < kLightCacheSlots; ++i) {
            shadow[i].used = rt.slots[i].used;
            shadow[i].cx = rt.slots[i].cx;
            shadow[i].cz = rt.slots[i].cz;
            shadow[i].last_tick = rt.slots[i].last_tick;
        }
        bool batch_used[kLightCacheSlots] = {};
        hot_parallel_distinct = true;
        for (std::int32_t k = 0; k < job_count && hot_parallel_distinct; ++k) {
            const Job& job = jobs[k];
            if (!mc_store_has_chunk(store, job.cx, job.cz)) continue;
            int chosen = -1;
            for (int i = 0; i < kLightCacheSlots; ++i) {
                if (shadow[i].used && shadow[i].cx == job.cx && shadow[i].cz == job.cz) {
                    shadow[i].last_tick = tick_index;
                    chosen = i;
                    break;
                }
            }
            if (chosen < 0) {
                for (int i = 0; i < kLightCacheSlots; ++i) {
                    if (!shadow[i].used) {
                        chosen = i;
                        break;
                    }
                }
                if (chosen < 0) {
                    for (int i = 0; i < kLightCacheSlots; ++i) {
                        if (chosen < 0 || shadow[i].last_tick < shadow[chosen].last_tick) {
                            chosen = i;
                        }
                    }
                }
                shadow[chosen].used = true;
                shadow[chosen].cx = job.cx;
                shadow[chosen].cz = job.cz;
                shadow[chosen].last_tick = tick_index;
            }
            if (batch_used[chosen]) {
                hot_parallel_distinct = false;
                break;
            }
            batch_used[chosen] = true;
        }
    }
    const std::int32_t parallel_end = cold_light_cache
        ? std::min<std::int32_t>(job_count, kLightCacheSlots)
        : (hot_parallel_distinct ? job_count : 0);
    const bool lite_light = [] {
        const char* value = std::getenv("ASTRIUM_LITE");
        return value && std::strcmp(value, "1") == 0;
    }();
    const std::int32_t kLightBatchMax = lite_light ? 4 : kLightCacheSlots;
    for (std::int32_t base = 0; base < parallel_end; base += kLightBatchMax) {
        const std::int32_t end = std::min(parallel_end, base + kLightBatchMax);
        LightCacheSlot* batch_slots[kLightCacheSlots]{}; // 下标 < kLightBatchMax <= 16
        bool batch_skip[kLightCacheSlots]{};
        int batch_pos[kLightCacheSlots];
        for (int i = 0; i < kLightCacheSlots; ++i) batch_pos[i] = -1;
        ParallelLightBuild build_task;
        build_task.store = store;
        for (std::int32_t k = base; k < end; ++k) {
            const Job& job = jobs[k];
            const int bi = k - base;
            if (!mc_store_has_chunk(store, job.cx, job.cz)) {
                batch_skip[bi] = true;
                continue;
            }
            LightCacheSlot* resolved = light_slot_resolve(rt, job.cx, job.cz, tick_index,
                                                          batch_slots, kLightCacheSlots);
            if (resolved == nullptr) {
                ++rt.stats.failed;
                batch_skip[bi] = true;
                continue;
            }
            auto& slot = *resolved;
            if (slot.dom == nullptr) {
                slot.dom = acquire_light_domain(rt, batch_slots, kLightCacheSlots);
            }
            if (slot.published == nullptr) slot.published = mc_light_create();
            if (slot.dom == nullptr || slot.published == nullptr) {
                slot.domain_current = false;
                ++rt.stats.failed;
                batch_skip[bi] = true;
                continue;
            }
            batch_slots[bi] = &slot;
            if (!(slot.domain_current && job.count == 1 && !job.neighbor)) {
                const int pos = build_task.count++;
                batch_pos[bi] = pos;
                build_task.slots[pos] = &slot;
                build_task.cx[pos] = job.cx;
                build_task.cz[pos] = job.cz;
            }
        }
        if (build_task.count > 0) {
            mc_threadpool_parallel_for(build_task.count, &parallel_light_build_one, &build_task);
        }
        for (std::int32_t k = base; k < end; ++k) {
            const Job& job = jobs[k];
            const int bi = k - base;
            if (batch_skip[bi]) continue;
            auto& slot = *batch_slots[bi];
            bool applied = false;
            if (slot.domain_current && job.count == 1 && !job.neighbor) {
                const LightPendingChange& rec = batch[job.first];
                std::uint64_t apply_ns = 0;
                const int rc = mc_light_domain_apply_change(slot.dom, store, rec.x, rec.y, rec.z,
                                                            rec.old_state, rec.new_state, &apply_ns);
                if (rc == MC_LIGHT_OK) {
                    applied = true;
                    ++rt.stats.incremental;
                    rt.stats.last_apply_ns = apply_ns;
                }
            }
            if (!applied) {
                const int pos = batch_pos[bi];
                bool ok = false;
                if (pos >= 0 && build_task.ready[pos] != 0u) {
                    ok = true;
                    if (diag) rebuild_ns += build_task.ns[pos];
                } else {
                    // 任务异常/提交失败或旧槽不可增量时，由 tick 线程补建，保证结果正确。
                    const auto start = diag ? std::chrono::steady_clock::now() : t0;
                    ok = mc_light_domain_build(slot.dom, store, job.cx, job.cz) == MC_LIGHT_OK;
                    if (diag) rebuild_ns += elapsed_ns(start);
                }
                slot.domain_current = ok;
                if (!ok) {
                    ++rt.stats.failed;
                    continue;
                }
                ++rt.stats.full_rebuilds;
                if (job.neighbor) ++rt.stats.neighbor_rebuilds;
            }
            const auto export_start = std::chrono::steady_clock::now();
            const int erc = mc_light_domain_export(slot.dom, rt.lc);
            export_ns_total += elapsed_ns(export_start);
            if (erc != MC_LIGHT_OK) {
                ++rt.stats.failed;
                continue;
            }
            std::uint32_t sky_sections = kAllLightSections;
            std::uint32_t block_sections = kAllLightSections;
            if (slot.has_baseline) {
                const auto diff_start = std::chrono::steady_clock::now();
                sky_sections = light_changed_sections(slot.published, rt.lc, mc_light_sky);
                block_sections = light_changed_sections(slot.published, rt.lc, mc_light_block);
                diff_ns_total += elapsed_ns(diff_start);
                if ((sky_sections | block_sections) == 0u) continue;
            }
            // With no known baseline (first mutation or LRU miss), include both
            // entire light layers so the client can clear stale data from any 0x2C.
            std::size_t len = 0;
            const auto enc0 = std::chrono::steady_clock::now();
            const int crc = mc_net_encode_light_update(rt.lc, job.cx, job.cz, sky_sections,
                                                      block_sections, rt.encode_buf.data(),
                                                      rt.encode_buf.size(), &len);
            encode_ns_last = elapsed_ns(enc0);
            if (crc != MC_CHUNK_ENCODE_OK) {
                ++rt.stats.failed;
                continue;
            }
            const auto send_start = diag ? std::chrono::steady_clock::now() : t0;
            const std::uint64_t sent =
                play_broadcast_chunk_light(mc_store_dimension(store), job.cx, job.cz, rt.encode_buf.data(), len);
            if (diag) send_ns += elapsed_ns(send_start);
            if (sent != 0) {
                std::swap(slot.published, rt.lc);
                slot.has_baseline = true;
            }
            payload_bytes += len;
            sent_total += sent;
            ++rt.stats.chunks_flushed;
            rt.stats.sent_conns += sent;
        }
    }

    // 冷启动前 16 个域之外的尾部任务，以及任何热缓存 tick：保留原逐任务路径。
    for (std::int32_t k = parallel_end; k < job_count; ++k) {
        const Job& job = jobs[k];
        if (!mc_store_has_chunk(store, job.cx, job.cz)) {
            continue;
        }
        auto& slot = *light_slot_resolve(rt, job.cx, job.cz, tick_index);
        if (slot.dom == nullptr) slot.dom = acquire_light_domain(rt);
        if (slot.published == nullptr) slot.published = mc_light_create();
        if (slot.dom == nullptr || slot.published == nullptr) {
            slot.domain_current = false;
            ++rt.stats.failed;
            continue;
        }
        bool applied = false;
        if (slot.domain_current && job.count == 1 && !job.neighbor) {
            const LightPendingChange& rec = batch[job.first];
            std::uint64_t apply_ns = 0;
            const int rc = mc_light_domain_apply_change(slot.dom, store, rec.x, rec.y, rec.z,
                                                        rec.old_state, rec.new_state, &apply_ns);
            if (rc == MC_LIGHT_OK) {
                applied = true;
                ++rt.stats.incremental;
                rt.stats.last_apply_ns = apply_ns;
            }
        }
        if (!applied) {
            const auto start = diag ? std::chrono::steady_clock::now() : t0;
            slot.domain_current = mc_light_domain_build(slot.dom, store, job.cx, job.cz) == MC_LIGHT_OK;
            if (diag) rebuild_ns += elapsed_ns(start);
            if (!slot.domain_current) {
                ++rt.stats.failed;
                continue;
            }
            ++rt.stats.full_rebuilds;
            if (job.neighbor) ++rt.stats.neighbor_rebuilds;
        }
        const auto export_start = std::chrono::steady_clock::now();
        const int erc = mc_light_domain_export(slot.dom, rt.lc);
        export_ns_total += elapsed_ns(export_start);
        if (erc != MC_LIGHT_OK) {
            ++rt.stats.failed;
            continue;
        }
        std::uint32_t sky_sections = kAllLightSections;
        std::uint32_t block_sections = kAllLightSections;
        if (slot.has_baseline) {
            const auto diff_start = std::chrono::steady_clock::now();
            sky_sections = light_changed_sections(slot.published, rt.lc, mc_light_sky);
            block_sections = light_changed_sections(slot.published, rt.lc, mc_light_block);
            diff_ns_total += elapsed_ns(diff_start);
            if ((sky_sections | block_sections) == 0u) continue;
        }
        std::size_t len = 0;
        const auto enc0 = std::chrono::steady_clock::now();
        const int crc = mc_net_encode_light_update(rt.lc, job.cx, job.cz, sky_sections,
                                                  block_sections, rt.encode_buf.data(),
                                                  rt.encode_buf.size(), &len);
        encode_ns_last = elapsed_ns(enc0);
        if (crc != MC_CHUNK_ENCODE_OK) {
            ++rt.stats.failed;
            continue;
        }
        const auto send_start = diag ? std::chrono::steady_clock::now() : t0;
        const std::uint64_t sent =
            play_broadcast_chunk_light(mc_store_dimension(store), job.cx, job.cz, rt.encode_buf.data(), len);
        if (diag) send_ns += elapsed_ns(send_start);
        if (sent != 0) {
            std::swap(slot.published, rt.lc);
            slot.has_baseline = true;
        }
        payload_bytes += len;
        sent_total += sent;
        ++rt.stats.chunks_flushed;
        rt.stats.sent_conns += sent;
    }

    rt.stats.last_encode_ns = encode_ns_last;
    rt.stats.last_total_ns = static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now() - t0).count());
    if (diag) {
        std::fprintf(stderr,
                     "[lightprop] tick=%llu changes=%zu chunks=%lld inc=%llu full=%llu "
                     "neighbor=%llu apply_us=%.2f encode_us=%.2f total_us=%.3f sent=%llu "
                     "failed=%llu payload_bytes=%llu export_us=%.2f diff_us=%.2f rebuild_us=%.2f send_us=%.2f\n",
                     static_cast<unsigned long long>(tick_index), n,
                     static_cast<long long>(job_count),
                     static_cast<unsigned long long>(rt.stats.incremental),
                     static_cast<unsigned long long>(rt.stats.full_rebuilds),
                     static_cast<unsigned long long>(rt.stats.neighbor_rebuilds),
                     static_cast<double>(rt.stats.last_apply_ns) / 1000.0,
                     static_cast<double>(rt.stats.last_encode_ns) / 1000.0,
                     static_cast<double>(rt.stats.last_total_ns) / 1000.0,
                     static_cast<unsigned long long>(sent_total),
                     static_cast<unsigned long long>(rt.stats.failed),
                     static_cast<unsigned long long>(payload_bytes),
                     static_cast<double>(export_ns_total) / 1000.0,
                     static_cast<double>(diff_ns_total) / 1000.0,
                     static_cast<double>(rebuild_ns) / 1000.0,
                     static_cast<double>(send_ns) / 1000.0);
    }
}

// ===========================================================================
//  客户端状态包（774）：编码实现（declare_commands 命令树 + 首屏状态包）
//
//  契约见 play_state.h 的"客户端状态包"段：包 ID 来自 GameProtocols.listPackets
//  实测 dump，payload 布局来自 paper-1.21.11.jar 的 javap -c 反汇编 +
//  reference/mcdata-remote/1.21.11/protocol.json 的 packet_* 定义（两侧逐字段一致）。
//
//  设计约束：
//   · 命令树的数据源是 **Java 侧真实命令表**（com.mcchajian.rt.command.
//     NetworkCommandTree），native 只做"文本节点表 → 774 线缆字节"的编码，
//     不维护第二份命令名表（避免两份数据源漂移）。
//   · 所有 append_play_* 都是"全成功才写 out"：任何解析/编码失败都返回 false 并
//     填 err，out 保持原样（绝不产生半包 —— 半包会被真实客户端判成协议错误断开）。
// ===========================================================================
namespace {

// 774 COMMAND_ARGUMENT_TYPE 注册表 id（build/tmp/client_state/java/arg_ids.txt 实测；
// 与 protocol.json 的 parser mapper 一致）。只列本运行时命令树用到的那些。
enum : std::int32_t {
    kArgParserBool = 0,
    kArgParserFloat = 1,
    kArgParserDouble = 2,
    kArgParserInteger = 3,
    kArgParserLong = 4,
    kArgParserString = 5,
    kArgParserEntity = 6,
    kArgParserBlockPos = 8,
    kArgParserVec3 = 10,
    kArgParserItemStack = 14,
    kArgParserGamemode = 42,
    kArgParserTime = 43,
    kArgParserResourceKey = 47,
};

// 命令树节点（从 Java 文本快照解析出来的中间形态）。
struct PlayCommandNode {
    std::uint8_t flags = 0;                  // 774 flags 位（低 2 位 = type）
    std::int32_t parser = -1;                // 参数节点：parser 注册表 id
    std::string name;                        // 字面量名 / 参数名（根节点为空）
    // parser properties（与 protocol.json 的 properties 逐字段一致）
    std::int32_t prop_flags = 0;             // brigadier:integer/float/double/long 的位
    std::int32_t prop_min_i = 0;             // 数值 parser 的 min（prop_flags&1 时有效）
    std::int32_t prop_max_i = 0;             // 数值 parser 的 max（prop_flags&2 时有效）
    float prop_min_f = 0.0F;
    float prop_max_f = 0.0F;
    double prop_min_d = 0.0;
    double prop_max_d = 0.0;
    std::int64_t prop_min_l = 0;
    std::int64_t prop_max_l = 0;
    std::int32_t prop_string_type = 0;       // brigadier:string 的 StringType ordinal
    std::int32_t prop_entity_bits = 0;       // minecraft:entity 的 single/playersOnly 位
    std::int32_t prop_time_min = 0;          // minecraft:time 的 min（i32）
    std::string prop_registry;               // minecraft:resource_key 的注册表标识符
    std::vector<std::int32_t> children;      // 子节点下标
};

// 774 flags（ClientboundCommandsPacket 常量实测）
constexpr std::uint8_t kCmdFlagMaskType = 3U;
constexpr std::uint8_t kCmdFlagRedirect = 8U;
constexpr std::uint8_t kCmdFlagSuggestions = 16U;
constexpr std::uint8_t kCmdTypeRoot = 0U;
constexpr std::uint8_t kCmdTypeLiteral = 1U;
constexpr std::uint8_t kCmdTypeArgument = 2U;

// 文本字段解析：按 TAB 切成恰好 7 列（缺失/多余都算损坏，明确报错）。
bool split_command_node_line(const std::string& line, std::vector<std::string>& fields) {
    fields.clear();
    fields.reserve(7);
    std::size_t start = 0;
    for (;;) {
        const std::size_t tab = line.find('\t', start);
        if (tab == std::string::npos) {
            fields.push_back(line.substr(start));
            break;
        }
        fields.push_back(line.substr(start, tab - start));
        start = tab + 1;
    }
    return fields.size() == 7;
}

// 十进制整数解析（严格：全字段都要是数字，允许前导 '-'；超过 int32 范围拒绝）。
bool parse_i32_field(const std::string& text, std::int32_t& out) {
    if (text.empty()) {
        return false;
    }
    std::size_t i = 0;
    bool negative = false;
    if (text[0] == '-') {
        negative = true;
        i = 1;
        if (text.size() == 1) {
            return false;
        }
    }
    std::int64_t value = 0;
    for (; i < text.size(); ++i) {
        const char c = text[i];
        if (c < '0' || c > '9') {
            return false;
        }
        value = value * 10 + static_cast<std::int64_t>(c - '0');
        if (value > 2147483648LL) {
            return false;
        }
    }
    if (negative) {
        value = -value;
    }
    if (value < -2147483648LL || value > 2147483647LL) {
        return false;
    }
    out = static_cast<std::int32_t>(value);
    return true;
}

// parser properties 文本 → 中间字段（列与 protocol.json 的 properties 一致）。
//   i:min:max / f:min:max / d:min:max / l:min:max / s:type / e:bits / t:min / r:registry / "-"
bool parse_command_props(PlayCommandNode& node, const std::string& props, std::string& err) {
    if (node.parser == kArgParserResourceKey) {
        if (!props.starts_with("r:")) {
            err = "declare_commands: resource key parser requires r:namespace:path";
            return false;
        }
        const std::string_view registry = std::string_view(props).substr(2);
        const std::size_t separator = registry.find(':');
        if (separator == std::string_view::npos || separator == 0 ||
            separator + 1 == registry.size() || registry.size() > kPlayCommandTreeMaxNameBytes) {
            err = "declare_commands: resource key parser requires r:namespace:path";
            return false;
        }
        for (std::size_t index = 0; index < registry.size(); ++index) {
            const char c = registry[index];
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.' ||
                index == separator || (c == '/' && index > separator)) {
                continue;
            }
            err = "declare_commands: invalid resource key registry identifier";
            return false;
        }
        node.prop_registry = registry;
        return true;
    }
    if (props == "-" || props.empty()) {
        node.prop_flags = 0;
        return true;
    }
    const std::size_t colon = props.find(':');
    if (colon == std::string::npos || colon == 0) {
        err = "declare_commands: malformed props \"" + props + "\"";
        return false;
    }
    const std::string kind = props.substr(0, colon);
    const std::string rest = props.substr(colon + 1);
    if (kind == "s") {
        std::int32_t type = 0;
        if (!parse_i32_field(rest, type) || type < 0 || type > 2) {
            err = "declare_commands: string parser type out of range \"" + rest + "\"";
            return false;
        }
        node.prop_string_type = type;
        return true;
    }
    if (kind == "e") {
        std::int32_t bits = 0;
        if (!parse_i32_field(rest, bits) || bits < 0 || bits > 3) {
            err = "declare_commands: entity parser bits out of range \"" + rest + "\"";
            return false;
        }
        node.prop_entity_bits = bits;
        return true;
    }
    if (kind == "t") {
        std::int32_t min_value = 0;
        if (!parse_i32_field(rest, min_value)) {
            err = "declare_commands: time parser min invalid \"" + rest + "\"";
            return false;
        }
        node.prop_time_min = min_value;
        return true;
    }
    if (kind == "i" || kind == "f" || kind == "d" || kind == "l") {
        // 数值 parser：rest = "min:max"，空字段 = 该边界缺省（flags 对应位为 0）。
        const std::size_t sep = rest.find(':');
        if (sep == std::string::npos) {
            err = "declare_commands: numeric props must be min:max \"" + rest + "\"";
            return false;
        }
        const std::string min_text = rest.substr(0, sep);
        const std::string max_text = rest.substr(sep + 1);
        std::int32_t flag_bits = 0;
        if (!min_text.empty()) {
            flag_bits |= 1;
        }
        if (!max_text.empty()) {
            flag_bits |= 2;
        }
        node.prop_flags = flag_bits;
        if (kind == "i") {
            if ((flag_bits & 1) != 0 && !parse_i32_field(min_text, node.prop_min_i)) {
                err = "declare_commands: integer min invalid \"" + min_text + "\"";
                return false;
            }
            if ((flag_bits & 2) != 0 && !parse_i32_field(max_text, node.prop_max_i)) {
                err = "declare_commands: integer max invalid \"" + max_text + "\"";
                return false;
            }
        } else if (kind == "f") {
            node.prop_min_f = 0.0F;
            node.prop_max_f = 0.0F;
            if ((flag_bits & 1) != 0) {
                node.prop_min_f = static_cast<float>(std::strtod(min_text.c_str(), nullptr));
            }
            if ((flag_bits & 2) != 0) {
                node.prop_max_f = static_cast<float>(std::strtod(max_text.c_str(), nullptr));
            }
        } else if (kind == "d") {
            node.prop_min_d = ((flag_bits & 1) != 0) ? std::strtod(min_text.c_str(), nullptr) : 0.0;
            node.prop_max_d = ((flag_bits & 2) != 0) ? std::strtod(max_text.c_str(), nullptr) : 0.0;
        } else {
            node.prop_min_l =
                ((flag_bits & 1) != 0) ? std::strtoll(min_text.c_str(), nullptr, 10) : 0;
            node.prop_max_l =
                ((flag_bits & 2) != 0) ? std::strtoll(max_text.c_str(), nullptr, 10) : 0;
        }
        return true;
    }
    err = "declare_commands: unknown props kind \"" + kind + "\"";
    return false;
}

// 名字校验：非空、无控制字符、长度 <= kPlayCommandTreeMaxNameBytes。
bool validate_command_name(const std::string& name, std::string& err) {
    if (name.empty()) {
        err = "declare_commands: empty node name";
        return false;
    }
    if (name.size() > kPlayCommandTreeMaxNameBytes) {
        err = "declare_commands: node name too long (" + std::to_string(name.size()) + "B)";
        return false;
    }
    for (const char c : name) {
        if (static_cast<unsigned char>(c) < 0x20U || c == 0x7F) {
            err = "declare_commands: node name has control char";
            return false;
        }
    }
    return true;
}

// 属性 → 线缆字节（顺序与各 ArgumentTypeInfo.serializeToNetwork 逐字段一致）。
bool append_command_property_bytes(WriteBuffer& payload, const PlayCommandNode& node,
                                   std::string& err) {
    switch (node.parser) {
        case kArgParserInteger:
            payload.append_u8(static_cast<std::uint8_t>(node.prop_flags));
            if ((node.prop_flags & 1) != 0) {
                payload.append_i32(node.prop_min_i);
            }
            if ((node.prop_flags & 2) != 0) {
                payload.append_i32(node.prop_max_i);
            }
            return true;
        case kArgParserFloat:
            payload.append_u8(static_cast<std::uint8_t>(node.prop_flags));
            if ((node.prop_flags & 1) != 0) {
                append_f32_be(payload, node.prop_min_f);
            }
            if ((node.prop_flags & 2) != 0) {
                append_f32_be(payload, node.prop_max_f);
            }
            return true;
        case kArgParserDouble:
            payload.append_u8(static_cast<std::uint8_t>(node.prop_flags));
            if ((node.prop_flags & 1) != 0) {
                append_f64_be(payload, node.prop_min_d);
            }
            if ((node.prop_flags & 2) != 0) {
                append_f64_be(payload, node.prop_max_d);
            }
            return true;
        case kArgParserLong:
            payload.append_u8(static_cast<std::uint8_t>(node.prop_flags));
            if ((node.prop_flags & 1) != 0) {
                payload.append_i64(node.prop_min_l);
            }
            if ((node.prop_flags & 2) != 0) {
                payload.append_i64(node.prop_max_l);
            }
            return true;
        case kArgParserString:
            payload.append_varint(node.prop_string_type);  // writeEnum = VarInt(ordinal)
            return true;
        case kArgParserEntity:
            payload.append_u8(static_cast<std::uint8_t>(node.prop_entity_bits));
            return true;
        case kArgParserTime:
            payload.append_i32(node.prop_time_min);  // TimeArgument$Info = writeInt(min)
            return true;
        case kArgParserResourceKey:
            payload.append_string(node.prop_registry);
            return true;
        default:
            // 其余 parser 的 properties 是 void（SingletonArgumentInfo.serializeToNetwork
            // 什么都不写）。若 Java 侧意外给了属性会在这里暴露，而不是静默写出错字节。
            if (node.prop_flags != 0 || node.prop_string_type != 0 ||
                node.prop_entity_bits != 0 || node.prop_time_min != 0) {
                err = "declare_commands: parser " + std::to_string(node.parser) +
                      " must not carry properties";
                return false;
            }
            return true;
    }
}

// 文本快照 → 节点表（严格校验：索引连续、子节点范围、类型/flags 一致、
// 根唯一且为 0、所有节点从根可达 —— 后者是真实客户端 decode 的 validateEntries
// 的固定点可达性条件，环/不可达树会让客户端抛 "impossible command tree" 断开）。
bool parse_play_command_tree(const std::string& text, std::vector<PlayCommandNode>& nodes,
                             std::string& err) {
    nodes.clear();
    if (text.size() > kPlayCommandTreeMaxTextBytes) {
        err = "declare_commands: tree text too large (" + std::to_string(text.size()) + "B)";
        return false;
    }
    std::size_t pos = 0;
    const std::size_t total = text.size();
    bool header_seen = false;
    bool root_seen = false;
    while (pos < total) {
        std::size_t end = text.find('\n', pos);
        std::string line = text.substr(pos, end == std::string::npos ? std::string::npos
                                                                    : end - pos);
        pos = (end == std::string::npos) ? total : end + 1;
        if (!line.empty() && line.back() == '\r') {
            line.pop_back();
        }
        if (line.empty()) {
            continue;  // 空行（含末尾换行后的空串）不参与解析
        }
        if (!header_seen) {
            if (line != "MCCT1") {
                err = "declare_commands: missing MCCT1 header (got \"" +
                      line.substr(0, 24) + "\")";
                return false;
            }
            header_seen = true;
            continue;
        }
        std::vector<std::string> fields;
        if (!split_command_node_line(line, fields)) {
            err = "declare_commands: node line must have 7 TAB fields (" +
                  std::to_string(fields.size()) + " found)";
            return false;
        }
        std::int32_t index = 0;
        if (!parse_i32_field(fields[0], index)) {
            err = "declare_commands: bad node index \"" + fields[0] + "\"";
            return false;
        }
        if (index != static_cast<std::int32_t>(nodes.size())) {
            err = "declare_commands: node index out of order (expected " +
                  std::to_string(nodes.size()) + ", got " + std::to_string(index) + ")";
            return false;
        }
        if (nodes.size() >= kPlayCommandTreeMaxNodes) {
            err = "declare_commands: node count exceeds " +
                  std::to_string(kPlayCommandTreeMaxNodes);
            return false;
        }
        PlayCommandNode node;
        const std::string kind = fields[1];
        std::int32_t flags = 0;
        if (!parse_i32_field(fields[2], flags) || flags < 0 || flags > 255) {
            err = "declare_commands: bad flags \"" + fields[2] + "\"";
            return false;
        }
        node.flags = static_cast<std::uint8_t>(flags);
        if ((node.flags & kCmdFlagRedirect) != 0) {
            // 本运行时的命令树不使用 redirect（Java 侧不会产生）；显式拒绝，
            // 而不是编码一个未验证的 redirect 索引。
            err = "declare_commands: redirect nodes are not supported";
            return false;
        }
        if ((node.flags & kCmdFlagSuggestions) != 0 && kind != "A") {
            err = "declare_commands: only argument nodes can carry suggestions";
            return false;
        }
        if (kind == "R") {
            if ((node.flags & kCmdFlagMaskType) != kCmdTypeRoot) {
                err = "declare_commands: root node flags type bits != ROOT";
                return false;
            }
            if (root_seen) {
                err = "declare_commands: duplicate root node";
                return false;
            }
            root_seen = true;
            if (fields[4] != "-" || fields[5] != "-" || fields[6] != "-") {
                err = "declare_commands: root node must have parser/props/name \"-\"";
                return false;
            }
        } else if (kind == "L") {
            if ((node.flags & kCmdFlagMaskType) != kCmdTypeLiteral) {
                err = "declare_commands: literal flags type bits != LITERAL";
                return false;
            }
            if (fields[4] != "-" || fields[5] != "-") {
                err = "declare_commands: literal node carries parser/props";
                return false;
            }
            if (!validate_command_name(fields[6], err)) {
                return false;
            }
            node.name = fields[6];
        } else if (kind == "A") {
            if ((node.flags & kCmdFlagMaskType) != kCmdTypeArgument) {
                err = "declare_commands: argument flags type bits != ARGUMENT";
                return false;
            }
            if (!validate_command_name(fields[6], err)) {
                return false;
            }
            node.name = fields[6];
            std::int32_t parser = -1;
            if (!parse_i32_field(fields[4], parser) || parser < 0 || parser > 56) {
                err = "declare_commands: bad parser id \"" + fields[4] + "\"";
                return false;
            }
            node.parser = parser;
            if (!parse_command_props(node, fields[5], err)) {
                return false;
            }
        } else {
            err = "declare_commands: unknown node kind \"" + kind + "\"";
            return false;
        }
        if (fields[3] != "-") {
            std::size_t start = 0;
            const std::string& child_text = fields[3];
            for (;;) {
                const std::size_t comma = child_text.find(',', start);
                const std::string token = child_text.substr(
                    start, comma == std::string::npos ? std::string::npos : comma - start);
                std::int32_t child = 0;
                if (!parse_i32_field(token, child)) {
                    err = "declare_commands: bad child index \"" + token + "\"";
                    return false;
                }
                node.children.push_back(child);
                if (comma == std::string::npos) {
                    break;
                }
                start = comma + 1;
            }
        }
        nodes.push_back(std::move(node));
    }
    if (!header_seen) {
        err = "declare_commands: empty tree text";
        return false;
    }
    if (!root_seen || nodes.empty()) {
        err = "declare_commands: no root node";
        return false;
    }
    if ((nodes[0].flags & kCmdFlagMaskType) != kCmdTypeRoot) {
        err = "declare_commands: root node must be index 0";
        return false;
    }
    const std::int32_t node_count = static_cast<std::int32_t>(nodes.size());
    for (std::int32_t i = 0; i < node_count; ++i) {
        const std::size_t index = static_cast<std::size_t>(i);
        for (const std::int32_t child : nodes[index].children) {
            if (child < 0 || child >= node_count) {
                err = "declare_commands: child index " + std::to_string(child) +
                      " out of range [0," + std::to_string(node_count) + ")";
                return false;
            }
            if (child == i) {
                err = "declare_commands: node " + std::to_string(i) + " references itself";
                return false;
            }
        }
    }
    // 从根可达性校验（客户端 validateEntries 的固定点条件；不可达节点会让真实
    // 客户端在 decode 阶段抛 IllegalStateException 并断开）。
    std::vector<char> reachable(nodes.size(), 0);
    std::vector<std::int32_t> stack;
    stack.push_back(0);
    reachable[0] = 1;
    while (!stack.empty()) {
        const std::int32_t current = stack.back();
        stack.pop_back();
        for (const std::int32_t child : nodes[static_cast<std::size_t>(current)].children) {
            if (reachable[static_cast<std::size_t>(child)] == 0) {
                reachable[static_cast<std::size_t>(child)] = 1;
                stack.push_back(child);
            }
        }
    }
    for (std::size_t i = 0; i < nodes.size(); ++i) {
        if (reachable[i] == 0) {
            err = "declare_commands: node " + std::to_string(i) + " unreachable from root";
            return false;
        }
    }
    return true;
}

}  // namespace

void append_play_change_difficulty(WriteBuffer& out, std::int32_t difficulty, bool locked) {
    WriteBuffer payload;
    std::int32_t clamped = difficulty;
    if (clamped < kPlayDifficultyPeaceful) {
        clamped = kPlayDifficultyPeaceful;
    } else if (clamped > kPlayDifficultyHard) {
        clamped = kPlayDifficultyHard;
    }
    payload.append_varint(clamped);
    payload.append_u8(locked ? 1U : 0U);
    packet_append(out, kPlayClientboundChangeDifficulty, payload.data(), payload.size());
}

void append_play_player_abilities(WriteBuffer& out, std::uint8_t flags, float flying_speed,
                                  float walking_speed) {
    WriteBuffer payload;
    payload.append_u8(flags);
    append_f32_be(payload, flying_speed);
    append_f32_be(payload, walking_speed);
    packet_append(out, kPlayClientboundPlayerAbilities, payload.data(), payload.size());
}

void append_play_set_simulation_distance(WriteBuffer& out, std::int32_t distance) {
    WriteBuffer payload;
    const std::int32_t clamped = distance < 0 ? 0 : distance;
    payload.append_varint(clamped);
    packet_append(out, kPlayClientboundSetSimulationDistance, payload.data(), payload.size());
}

void append_play_ticking_state(WriteBuffer& out, float tick_rate, bool frozen) {
    WriteBuffer payload;
    float rate = tick_rate;
    if (!std::isfinite(rate) || rate < 1.0F) {
        rate = 20.0F;  // 宿主 tick 固定 20 TPS（非伪造值：main.cpp 的 tick 间隔即 50ms）
    } else if (rate > 10000.0F) {
        rate = 10000.0F;
    }
    append_f32_be(payload, rate);
    payload.append_u8(frozen ? 1U : 0U);
    packet_append(out, kPlayClientboundTickingState, payload.data(), payload.size());
}

void append_play_ticking_step(WriteBuffer& out, std::int32_t tick_steps) {
    WriteBuffer payload;
    const std::int32_t steps = tick_steps < 0 ? 0 : tick_steps;
    payload.append_varint(steps);
    packet_append(out, kPlayClientboundTickingStep, payload.data(), payload.size());
}

void append_play_set_health(WriteBuffer& out, float health, std::int32_t food,
                            float saturation) {
    WriteBuffer payload;
    float hp = health;
    if (!std::isfinite(hp) || hp < 0.0F) {
        hp = 0.0F;
    }
    std::int32_t food_value = food;
    if (food_value < 0) {
        food_value = 0;
    }
    float sat = saturation;
    if (!std::isfinite(sat) || sat < 0.0F) {
        sat = 0.0F;
    }
    append_f32_be(payload, hp);
    payload.append_varint(food_value);
    append_f32_be(payload, sat);
    packet_append(out, kPlayClientboundSetHealth, payload.data(), payload.size());
}

void append_play_set_experience(WriteBuffer& out, float progress, std::int32_t level,
                                std::int32_t total_experience) {
    WriteBuffer payload;
    float bar = progress;
    if (!std::isfinite(bar) || bar < 0.0F) {
        bar = 0.0F;
    } else if (bar > 1.0F) {
        bar = 1.0F;
    }
    const std::int32_t lv = level < 0 ? 0 : level;
    const std::int32_t total = total_experience < 0 ? 0 : total_experience;
    append_f32_be(payload, bar);
    payload.append_varint(lv);
    payload.append_varint(total);
    packet_append(out, kPlayClientboundSetExperience, payload.data(), payload.size());
}

void append_play_server_data(WriteBuffer& out, const std::string& motd_text,
                             const std::uint8_t* icon_bytes, std::size_t icon_len) {
    WriteBuffer payload;
    // motd = Component NBT；纯文本组件 = 裸 TAG_String（0x08 + u16 长度 +
    // Java modified UTF-8）。与 0x77 system_chat 的纯文本组件编码同源
    // （append_java_modified_utf），不是第二份 NBT 编码器。
    std::string motd = motd_text;
    if (motd.size() > kPlayServerDataMaxMotdBytes) {
        motd.resize(kPlayServerDataMaxMotdBytes);
    }
    payload.append_u8(0x08U);  // TAG_String
    append_java_modified_utf(payload, motd);
    if (icon_bytes == nullptr || icon_len == 0) {
        payload.append_varint(0);  // option<ByteArray> = 空
    } else {
        payload.append_varint(1);
        payload.append_varint(static_cast<std::int32_t>(icon_len));
        payload.append(icon_bytes, icon_len);
    }
    packet_append(out, kPlayClientboundServerData, payload.data(), payload.size());
}

void append_play_set_default_spawn_position(WriteBuffer& out,
                                            const std::string& dimension_name, int x, int y,
                                            int z, float yaw, float pitch) {
    WriteBuffer payload;
    // RespawnData = GlobalPos(dimension string + BlockPos packed i64) + f32 yaw + f32 pitch。
    payload.append_string(dimension_name);
    payload.append_i64(pack_block_pos(x, y, z));
    append_f32_be(payload, yaw);
    append_f32_be(payload, pitch);
    packet_append(out, kPlayClientboundSetDefaultSpawnPosition, payload.data(), payload.size());
}

bool append_play_declare_commands(WriteBuffer& out, const std::string& tree_text,
                                  std::string& err) {
    std::vector<PlayCommandNode> nodes;
    if (!parse_play_command_tree(tree_text, nodes, err)) {
        return false;
    }
    if (nodes.empty() || nodes.size() > kPlayCommandTreeMaxNodes) {
        err = "declare_commands: invalid node count";
        return false;
    }
    WriteBuffer payload;
    payload.append_varint(static_cast<std::int32_t>(nodes.size()));
    for (const PlayCommandNode& node : nodes) {
        payload.append_u8(node.flags);
        payload.append_varint(static_cast<std::int32_t>(node.children.size()));
        for (const std::int32_t child : node.children) {
            payload.append_varint(child);
        }
        // redirect 已在解析阶段拒绝。MCCT1 的建议提供者统一走服务端命令补全。
        const std::uint8_t type = node.flags & kCmdFlagMaskType;
        if (type == kCmdTypeLiteral) {
            payload.append_string(node.name);  // writeUtf（标准 UTF-8，VarInt 长度前缀）
        } else if (type == kCmdTypeArgument) {
            payload.append_string(node.name);
            payload.append_varint(node.parser);
            if (!append_command_property_bytes(payload, node, err)) {
                return false;
            }
            if ((node.flags & kCmdFlagSuggestions) != 0) {
                payload.append_string("minecraft:ask_server");
            }
        }
    }
    payload.append_varint(0);  // rootIndex（本实现固定 0，解析阶段已校验）
    packet_append(out, kPlayClientboundDeclareCommands, payload.data(), payload.size());
    return true;
}

// ---------------------------------------------------------------------------
//  fix-ignored-recv：clientbound Animation(0x02) / Respawn(0x50)
// ---------------------------------------------------------------------------
void append_play_animation(WriteBuffer& out, std::int32_t entity_id,
                           std::uint8_t animation) {
    WriteBuffer payload;
    payload.append_varint(entity_id);
    payload.append_u8(animation);
    packet_append(out, kPlayClientboundAnimation, payload.data(), payload.size());
}

// CommonPlayerSpawnInfo（ClientboundRespawnPacket 的前缀，1.21.11 线缆）：
//   VarInt dimensionTypeRegistryId + String dimension + i64 hashedSeed
//   + u8 gamemode + u8 previousGamemode(-1=0xFF) + bool isDebug + bool isFlat
//   + option<GlobalPos> lastDeathLocation + VarInt portalCooldown
//   + VarInt seaLevel
// 末尾 u8 dataToKeep（3 = KEEP_ALL_DATA）。
bool append_play_respawn(WriteBuffer& out, const PlayRespawnInfo& info, std::string& err) {
    if (info.gamemode < 0 || info.gamemode > 3) {
        err = "respawn: invalid gamemode " + std::to_string(info.gamemode);
        return false;
    }
    WriteBuffer payload;
    payload.reserve(info.last_death.dimension < 0 ? 64 : 96);
    const int respawn_dim = (info.dimension >= 0 && info.dimension <= 2) ? info.dimension : 0;
    payload.append_varint(play_dimension_type_id(respawn_dim));  // 11. Dimension Type registry id
    payload.append_string(play_dimension_name(respawn_dim));     // 12. Dimension name
    payload.append_i64(info.hashed_seed);          // 13. Hashed Seed（Join Game 同一值）
    payload.append_u8(static_cast<std::uint8_t>(info.gamemode));      // 14. Game Mode
    payload.append_u8(0xFFU);                      // 15. Previous Game Mode = -1
    payload.append_u8(0U);                         // 16. Is Debug = false
    payload.append_u8(info.is_flat != 0 ? 1U : 0U);  // 17. Is Flat
    const auto& death = info.last_death;            // 18. Optional GlobalPos
    if (death.dimension >= 0 && death.dimension <= 2) {
        payload.append_u8(1U);
        payload.append_string(play_dimension_name(death.dimension));
        payload.append_i64(pack_block_pos(death.x, death.y, death.z));
    } else payload.append_u8(0U);
    payload.append_varint(info.portal_cooldown);   // 19. Portal Cooldown
    payload.append_varint(info.sea_level);         // 20. Sea Level（超平坦 -63 → 5B VarInt）
    payload.append_u8(info.data_to_keep);          // 21. dataToKeep (KEEP_ALL_DATA=3)
    packet_append(out, kPlayClientboundRespawn, payload.data(), payload.size());
    return true;
}

}  // namespace mc::net
