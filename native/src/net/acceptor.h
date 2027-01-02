// ============================================================================
//  native/src/net/acceptor.h —— TCP 监听/接受 + 每连接读循环（SLP 服务端）
//
//  - 后台 accept 线程，独立于宿主 tick 线程；
//  - 每连接一个线程，跑 HANDSHAKING → STATUS → Ping/Pong 状态机；
//  - 端口来源：Acceptor(port)；host 侧用 resolve_port(argc, argv) 读
//    --net-port N / --net-port=N / MC_NET_PORT 环境变量，默认 25565。
//  - 所有网络解析都有边界检查；恶意/截断输入只会断开连接，不会崩溃。
// ============================================================================
#pragma once

#include <atomic>
#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <limits>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <unordered_set>
#include <vector>

#include "play_state.h"
#include "status.h"

struct JNIEnv_;

// worldtime 是 C ABI 的不透明结构（native/src/world/worldtime.h 的
// typedef struct mc_worldtime {...} mc_worldtime）；本头文件只需要 tag 名，
// 不把 worldtime/leveldat 头拖进网络层（宿主侧自行 include worldtime.h）。
struct mc_worldtime;

namespace mc::net {

// P2-01：每连接网络编解码状态（压缩 + AES-CFB8 加密），定义在 acceptor.cpp。
// 头文件只前向声明（宿主不需要知道其布局）。
struct NetCodec;
class ChunkCompressionCache;
class PlayWriterPool;
// P2-01：RSA-1024 服务器密钥对（crypt.h），仅 online-mode=true 时生成。
class RsaKeyPair;
namespace legacy340 { class World; }
namespace modern778 { struct Preview; }
namespace protocol_compat { class Tables; }

inline constexpr std::uint16_t kDefaultPort = 25565;
inline constexpr std::uintptr_t kInvalidSocketHandle =
    std::numeric_limits<std::uintptr_t>::max();

class Acceptor {
public:
    explicit Acceptor(std::uint16_t port = kDefaultPort, StatusConfig status = StatusConfig{},
                      std::string bind_ip = {},
                      std::vector<std::shared_ptr<const protocol_compat::Tables>> compatibility = {});
    Acceptor(std::uint16_t port, std::shared_ptr<const legacy340::World> world,
             StatusConfig status, std::int32_t compression_threshold = -1);
    Acceptor(std::uint16_t port, std::shared_ptr<const modern778::Preview> preview,
             StatusConfig status, std::int32_t max_sessions);
    ~Acceptor();

    Acceptor(const Acceptor&) = delete;
    Acceptor& operator=(const Acceptor&) = delete;
    Acceptor(Acceptor&&) = delete;
    Acceptor& operator=(Acceptor&&) = delete;

    // 在线玩家上限（-1 = 未设置；0 = 无可用名额）。
    // 线程安全：accept 线程/连接线程只读原子值；重复设置幂等。
    void set_max_players(std::int32_t max_players) noexcept {
        max_players_.store(max_players, std::memory_order_relaxed);
    }
    std::int32_t max_players() const noexcept {
        return max_players_.load(std::memory_order_relaxed);
    }

    // The host can serve status while Bootstrap and its world are initializing.
    void set_login_ready(bool ready) noexcept {
        login_ready_.store(ready, std::memory_order_release);
    }

    // 启动监听 + 后台线程。失败返回 false 并填 err（不抛异常）。
    // port==0 时由系统分配，成功后 port() 返回实际端口（自测/自动化用）。
    bool start(std::string& err);
    // 停止监听，关闭所有连接并等待连接线程退出（幂等、noexcept）。
    void stop() noexcept;

    bool running() const noexcept { return running_.load(std::memory_order_acquire); }
    std::uint16_t port() const noexcept { return port_; }

    // 遥测（原子累加，测试/日志用）
    std::uint64_t connections_total() const noexcept {
        return connections_total_.load(std::memory_order_relaxed);
    }
    std::uint64_t status_requests() const noexcept {
        return status_requests_.load(std::memory_order_relaxed);
    }
    std::uint64_t pongs() const noexcept { return pongs_.load(std::memory_order_relaxed); }

    // -----------------------------------------------------------------------
    //  世界时间 / 天气接线（唯一写者 = 宿主 tick 线程）
    //
    //  线程模型：mc_worldtime 由宿主 tick 线程独占（每 tick mc_worldtime_tick）。
    //  Acceptor 只做两件事：
    //    · 把状态复制成 PlayWorldSnapshot（连接线程进服首屏读，mutex 保护）；
    //    · 在宿主 tick 线程里向所有 PLAY 连接广播 Set Time / 天气 Game Event
    //      （写 socket 仍经每连接的 write_mutex，帧边界安全）。
    //  连接线程**从不**推进世界时间，也不直接读 mc_worldtime。
    // -----------------------------------------------------------------------
    // 用 level.dat 初始化后的世界状态建立首份快照（不广播；通常在监听刚启动、
    // 还没有玩家时调用）。未调用时 tick_world() 首次调用会隐式建立基线。
    void set_world_state(const struct mc_worldtime* world_time);
    // 宿主 tick 循环每 tick 调一次（务必与 mc_worldtime_tick 同线程）：
    //   1) 刷新快照；
    //   2) mc_worldtime_should_sync 为真（每 20 tick 或期间有变化）→ 向所有
    //      PLAY 连接广播 Set Time(0x6F)；
    //   3) Advance the weather levels and broadcast Game Events (0x26) only for
    //      changed weather state.
    void tick_world(const struct mc_worldtime* world_time);
    // 当前快照值拷贝（诊断 / 自测 / 连接线程进服首屏用；mutex 保护）。
    // out_ready 非空时写入"快照是否已建立"（= set_world_state/tick_world 是否至少
    // 调用过一次）；未建立时进服首屏回退到旧默认值（6000/晴天）。
    PlayWorldSnapshot world_snapshot(bool* out_ready = nullptr) const;

private:
    void accept_loop();
    void serve_client(std::uintptr_t socket_handle, std::uint64_t index);
    void serve_modern_client(std::uintptr_t socket_handle, std::uint64_t index);
    // out_player_name：登录成功时写入玩家名（用于断线注销），非登录包不修改。
    // codec：本连接的 P2-01 网络编解码状态（压缩/加密/登录握手临时态）；
    //        LOGIN 分支在 Set Compression / Encryption Request 处写它。
    bool handle_packet(ConnectionState& state, std::int32_t& offered_protocol,
                       const PacketView& packet, WriteBuffer& out, bool& close_after,
                       bool& status_sent, std::string& why, std::string& out_player_name,
                       NetCodec* codec);

    StatusConfig status_;
    std::uint16_t port_ = kDefaultPort;
    std::string bind_ip_;
    const std::vector<std::shared_ptr<const protocol_compat::Tables>> compatibility_;
    std::shared_ptr<const protocol_compat::Tables> adapter_for(std::int32_t protocol) const;
    const std::shared_ptr<const legacy340::World> legacy_world_;
    const std::shared_ptr<const modern778::Preview> modern_preview_;
    // A legacy Login Success reserves capacity through Configuration. STATUS
    // counts a player only after the first PLAY batch reached the socket.
    std::atomic<std::size_t> legacy_reserved_{0};
    std::atomic<std::size_t> legacy_players_{0};
    // Both 26.4 counts are guarded by clients_mutex_. A LOGIN/CONFIG reservation
    // occupies capacity, but is only counted online after the initial PLAY batch is sent.
    std::int32_t modern_reserved_ = 0;
    std::int32_t modern_online_ = 0;
    // P1-02：在线玩家上限（0 = 不限制）。登录成功注册前判定，避免超卖注册表槽位。
    std::atomic<std::int32_t> max_players_{-1};
    std::atomic<bool> login_ready_{true};

    // P2-01：网络配置（构造时从宿主设置的环境变量读取一次，连接线程只读）。
    bool online_mode_ = false;                  // MCCHAJIAN_ONLINE_MODE=true
    std::int32_t compression_threshold_ = 256;  // network-compression-threshold 默认值
    // P-perf4-H2：zlib 压缩级别（network-compression-level，1-9，默认 1）。
    std::int32_t compression_level_ = 1;
    std::shared_ptr<ChunkCompressionCache> chunk_cache_;
    std::shared_ptr<PlayWriterPool> writers_;
    bool net_profile_ = false;                  // MCCHAJIAN_NET_PROFILE=1（计时日志）
    std::string session_server_ = "https://sessionserver.mojang.com/session/minecraft/hasJoined";

    std::atomic<bool> running_{false};
    std::atomic<bool> wsa_started_{false};
    std::uintptr_t listen_socket_ = kInvalidSocketHandle;
    std::thread accept_thread_;

    mutable std::mutex clients_mutex_;
    std::set<std::uintptr_t> clients_;
    std::condition_variable idle_cv_;
    std::size_t active_clients_ = 0;  // 受 clients_mutex_ 保护

    std::atomic<std::uint64_t> connections_total_{0};
    std::atomic<std::uint64_t> status_requests_{0};
    std::atomic<std::uint64_t> pongs_{0};

    // ---- 世界时间/天气（宿主 tick 线程单写；快照拷贝由 world_mutex_ 保护）----
    // world_snapshot_ 是连接线程唯一能读到的世界状态（值拷贝，非 mc_worldtime*）。
    mutable std::mutex world_mutex_;
    PlayWorldSnapshot world_snapshot_{};
    bool world_ready_ = false;                   // 快照是否已建立（未建立时进服回退旧值）
    std::int64_t world_last_sync_ticks_ = -1;    // mc_worldtime_should_sync 的同步基线
    std::uint64_t world_last_change_seq_ = 0;

    // P2-01：online-mode=true 时的服务器 RSA 密钥对（start() 里生成一次，连接线程只读）。
    // 生成失败 → start() 明确返回错误（绝不静默降级成离线登录）。
    std::unique_ptr<RsaKeyPair> rsa_;
};

// 端口解析优先级：--net-port N / --net-port=N > MC_NET_PORT > fallback。
// 非法值（非数字 / 超出 0..65535）忽略并继续下一来源。
std::uint16_t resolve_port(int argc, char** argv, std::uint16_t fallback = kDefaultPort);

// 内部广播：只接收由 packet_append 生成的完整连续帧，仍按连接压缩、加密。
void play_broadcast_block_frames(const WriteBuffer& frames);
// B2：只发给当前维度 == dimension 的在线 PLAY 连接（方块更新/多维度）。
void play_broadcast_block_frames_dim(const WriteBuffer& frames, int dimension);
// A chunk-scoped publication shares the send gate used by respawn. It cannot
// land after a world switch on a viewer whose old world matched the packet.
bool play_chunk_has_viewers(int dimension, int cx, int cz);
std::uint64_t play_broadcast_chunk_frames(const WriteBuffer& frames, int dimension, int cx, int cz);
std::uint64_t play_broadcast_chunk_light(int dimension, int cx, int cz,
                                         const std::uint8_t* payload, std::size_t len);
struct PublishedView {
    int dimension, cx, cz, radius, requested;
};
bool play_view_snapshot(std::int32_t entity_id, PublishedView& out);
int play_save_player_data(int entity_id, int dimension, double x, double y, double z,
                          float yaw, float pitch, int mode, int held);
int play_load_player_data(JNIEnv_* env, int entity_id);
/** Last accepted movement flag for the online player. Offline slots have no ground contact. */
// Host-tick callback for a private command or natural spawn candidate.
bool approve_creature_spawn(int dimension, int wire, int origin);
bool play_player_on_ground(std::int32_t entity_id);
std::uint64_t play_send_encoded_packet_dim(int dimension, std::int32_t packet_id,
                                           const std::uint8_t* payload,
                                           std::size_t payload_len);

// P1-05：Java → C++ PLAY 发包的唯一接线点。
//   payload 不含包 ID / 长度前缀（由本函数加帧）。
//   target: 0 = 广播给所有 PLAY 连接；>0 = 只发给 PlaySlot::entity_id == target 的连接。
//   任意线程可调用（内部走 play_slots_snapshot_all + 每槽 write_mutex）。
//   返回实际写出成功的连接数。
std::uint64_t play_send_encoded_packet(std::int32_t target_entity_id,
                                       std::int32_t packet_id,
                                       const std::uint8_t* payload,
                                       std::size_t payload_len);

// Publish a temporary written book and the actual selected slot as one ordered write.
std::uint64_t play_open_book_preview(std::int32_t entity, std::int32_t item,
                                    const std::uint8_t* patch, std::size_t length);

// Single-recipient effects must still belong to the command world at enqueue.
std::uint64_t play_send_targeted_dimension_packet(std::int32_t target_entity_id,
                                                  int dimension, std::int32_t packet_id,
                                                  const std::uint8_t* payload, std::size_t payload_len);

// Client-only block previews must also belong to the recipient's committed chunk view.
std::uint64_t play_send_targeted_chunk_packet(std::int32_t target_entity_id, int dimension, int cx, int cz,
                                              std::int32_t packet_id, const std::uint8_t* payload,
                                              std::size_t payload_len);

// A caller-selected list only. An empty/invalid list must never imply a broadcast.
// Each viewer still uses its own writer for compression, encryption and protocol handling.
inline constexpr std::size_t kPlayDimensionBatchLimit = 256;
std::uint64_t play_send_targeted_dimension_batch(const std::int32_t* targets, std::size_t count,
                                                 int dimension, std::int32_t packet_id,
                                                 const std::uint8_t* payload, std::size_t payload_len);

// P-perf4-H4：在线 PLAY 连接数（原子镜像）。0 时发送路径可整体跳过 JNI 侧拷贝/组帧。
// 只读、无锁；值可能比真实槽位滞后一个 add/remove 边界（对发包语义无影响）。
std::size_t play_slots_count() noexcept;

// Managed block actions are decided and applied on the host tick thread.
using ManagedPlacementDecision = bool (*)(void*, int, int, int, int, int, int, int, int, int);
// 0 cancels, 1 suppresses drops and 2 uses the block item. For paired plants
// a custom positive value packs a registry ID in bits 8..30 and a count in 0..7.
using ManagedBreakDecision = int (*)(void*, int, int, int, int, int, bool);
using ManagedBreakNotification = void (*)(void*);
// 第 147 轮（round 109）：托管放置就绪判定（玩家注册 + 背包桥已建该实体）；未就绪延迟重试。
using ManagedReadyDecision = bool (*)(void*, int);
void managed_placement_enable(bool enabled, bool break_enabled = false) noexcept;
bool managed_placement_pending() noexcept;
void managed_placement_drain(ManagedPlacementDecision decide, ManagedBreakDecision decide_break,
                             ManagedBreakNotification after_break, ManagedReadyDecision ready,
                             void* context);

// Bukkit PLAY payload inbox. The host calls drain only on its tick thread.
using PlayPluginMessageHandler = void (*)(void*, std::int32_t, const std::string&,
                                          const std::uint8_t*, std::size_t);
void play_plugin_channels(std::unordered_set<std::string> incoming);
std::vector<std::string> play_plugin_listening_channels(std::int32_t entity_id);
bool play_plugin_send(std::int32_t entity_id, const std::string& channel,
                      const std::uint8_t* bytes, std::size_t size);
bool play_plugin_messages_pending() noexcept;
void play_plugin_messages_drain(PlayPluginMessageHandler handler, void* ctx);
void play_plugin_messages_stop();

}  // namespace mc::net

// PvP 门控（/gamerule pvp，round 133）：1 = 允许玩家间近战（默认）；0 = 拒绝。
// 在 combat_net_tick 的"玩家→玩家 Use Entity ATTACK"结算前拦截：不扣血、不发
// Damage Event(0x19)/Hurt(0x29)/Set Health(0x66)/击退/音效、不入 EV_ENTITY_DAMAGE
// 事件、不写死亡监视；mob→玩家、/damage 命令、环境/摔落/岩浆等伤害不受影响。
// 可在 tick 线程/JNI 任意线程调用（原子变量）。
void mc_acceptor_set_pvp(int enabled);
int  mc_acceptor_pvp(void);

// doTileDrops 门控（/gamerule doTileDrops，round 140）：1 = 玩家破坏方块按方块战利品表/
// 默认掉落生成掉落物实体（默认）；0 = 仅抑制方块本体掉落（方块照常破坏、容器内容物仍
// 掉落，与 vanilla 一致）。仅作用于玩家生存破坏确认路径（break_drop）；/setblock destroy、
// /fill destroy 等命令/环境破坏路径不经过此处。可在任意线程调用（原子变量）。
void mc_acceptor_set_do_tile_drops(int enabled);
int  mc_acceptor_do_tile_drops(void);

// Compatibility entry for Java runtimes that send the teleport themselves.
// Publish immediately to this player's host snapshot and connection.
void mc_acceptor_note_server_teleport(int entity_id, double x, double y, double z,
                                      double yaw, double pitch);

// doImmediateRespawn（round 144）：Java 死亡处理完成后请求自动重生。native 置位该玩家
// 连接槽的 auto_respawn_pending；连接线程在确认本命 0x42 死亡事件已写出后合成
// PERFORM_RESPAWN 走既有重生帧（0x50/0x46/0x66/0x65/0x3E），无需客户端发 0x0B。
// 任意线程可调（内部持锁查槽并原子置位）。
namespace mc::net {
void request_immediate_respawn(std::int32_t entity_id);
}
void mc_acceptor_request_immediate_respawn(int entity_id);

// 运行期 gamerules 持久化（round 145）：Java 侧 keepInventory / doImmediateRespawn 的
// native 镜像（Java PlayerDeathHandler 在 setter 时经 NativeBridge.mirrorDeathRules 推送；
// 启动时 native 从 level.dat 读入；关停时写入 level.dat）。任意线程可调（原子变量）。
void mc_acceptor_set_keep_inventory(int enabled);
int  mc_acceptor_keep_inventory(void);
void mc_acceptor_set_immediate_respawn(int enabled);
int  mc_acceptor_immediate_respawn(void);
void mc_acceptor_set_death_rules(int keep_inventory, int immediate_respawn);

// 运行期 gamerules 持久化（round 146）：max_block_modifications Java 覆盖的 native 镜像
// （默认 32768；Java setGameRuleValue 经 NativeBridge.mirrorMaxBlockModifications 推送；
// 启动时从 level.dat 读入；关停时写入 level.dat；下限 1）。
void mc_acceptor_set_max_block_modifications(int limit);
int  mc_acceptor_max_block_modifications(void);
