// ============================================================================
//  native/src/net/acceptor.cpp —— Winsock/POSIX TCP 监听 + 连接状态机
//
//  设计：accept 线程只做 accept；每个连接一个 detached 线程跑读循环。
//        stop() 通过 running_ 标志 + shutdown 客户端 socket 让连接线程退出，
//        并等待 active_clients_ 归零后再清理 WSA（避免线程访问已销毁对象）。
//  安全：所有 recv 数据先进入 incoming 缓冲，再用 Reader/packet_next 带边界
//        解帧；帧不完整 → 等更多数据；非法帧 / 端口/字符串越界 → 断开。
// ============================================================================
#if defined(_WIN32)
#  ifndef WIN32_LEAN_AND_MEAN
#    define WIN32_LEAN_AND_MEAN
#  endif
#  ifndef NOMINMAX
#    define NOMINMAX
#  endif
#  include <winsock2.h>
#  include <ws2tcpip.h>
#else
#  include <arpa/inet.h>
#  include <netinet/in.h>
#  include <netinet/tcp.h>  // TCP_NODELAY
#  include <sys/select.h>
#  include <sys/socket.h>
#  include <unistd.h>
#endif

// 玩家背包 / 物品系统：网络连接线程回调 Java com.mcchajian.rt.inventory.InventoryBridge
//
// **不能**静态 link jvm.lib（jvm.dll 在 JDK21 的 bin/server/ 下、不在 PATH，
// 静态导入会让 bridge.dll 加载期直接 0xC0000135）。宿主 JvmHost 已用完整路径
// LoadLibraryEx 加载 jvm.dll，这里按模块名取句柄后 GetProcAddress
// JNI_GetCreatedJavaVMs；decltype(&JNI_GetCreatedJavaVMs) 只取调用约定类型，
// 不产生导入表项。
#include <jni.h>
#if !defined(_WIN32)
#  include <dlfcn.h>
#endif

#include "acceptor.h"
#include "relative_move_batch.h"

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <charconv>
#include <cstring>
#include <deque>
#include <exception>   // 异常护栏：std::exception 捕获（网络线程热入口）
#include <stdexcept>   // 异常护栏测试注入：std::runtime_error
#include <map>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <string_view>
#include <utility>
#include <thread>
#include <unordered_map>
#include <unordered_set>
#include <vector>

#include "config_state.h"
#include "blockentity.h"
#include "container_transaction.h"
#include "../world/furnace_rules.h"
#include "../world/brewing_rules.h"
#include "../world/crafting_rules.h"
#include "../world/compost.h"
#include "../world/stonecutting.h"
#include "../world/smithing.h"
#include "../world/furnace_data.h"
#include "compress.h"   // P2-01：Set Compression / zlib 帧编码
#include "crypt.h"      // P2-01：AES-CFB8 / RSA-1024 / sessionserver 校验
#include "entitypool.h"
#include "handshake.h"
#include "itemdrop.h"
// 事件生产者修复（2026-11）：真实客户端攻击实体 → mc_combat_attack（C++ 战斗结算）
#include "../bridge/combat.h"
#include "login.h"
#include "legacy340.h"
#include "legacy340_session.h"
#include "modern778_preview.h"
#include "mcchajian/bridge/abi.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "packet.h"
#include "play_state.h"
#include "status.h"
#include "store.h"
#include "../world/bans.h"       // L-P1-04：封禁 / IP 封禁 / 白名单（登录拦截，纯内存查表）
#include "../world/playerdata.h"  // L-P1-04：玩家存档（进服读 / 退服写）
#include "../world/worldtime.h"  // 世界时间/天气状态机（宿主单写；本文件只读快照）
#include "../world/redstone.h"   // 容器内容变化 → 相邻比较器刷新（红石读数）
#include "../world/blockupdates.h" // 发射器放置方块 → 方块更新通知（task-190）
#include "../world/mobs.h"        // 生物子系统：/summon、AI、网络快照（mob_net_tick）
#include "../world/mob_types.h"   // 实体类型表（网络 id → 名称，死亡消息/音效）

// 原生玩家事件（v1.2）：网络层在"进 PLAY / 移动被接受 / 断开"三处把真实 entity_id +
// 玩家名 + 真实坐标上报宿主（astrium_host_player_join/move/leave）。astrium 加载器编译
// 进宿主 exe，本文件编译进 mcchajian_bridge.dll —— 方向是 bridge → exe，**不能静态
// 链接**，host.h 提供 GetProcAddress 运行期解析器（各调用点 static 缓存一次）。
#include "../astrium/host.h"

// ---------------------------------------------------------------------------
//  P0：BlockBreakEvent#setDropItems(false) 的下行抑制登记表（全局作用域）
//
//  Java tick 线程派发完 BlockBreakEvent 后发现 isDropItems()==false，经 0-JNI 的
//  "store 直写通知环"发一条 flags=kCmdRingFlagDropGuard 通知；store.cpp 的
//  cmd_ring_drain 调 play_note_block_break_drop_suppressed 登记（本表）。
//  连接线程的 sweep 在"确认掉落"（窗口结束、store 仍是 air）时先调
//  play_break_drop_suppressed：命中 = 插件不要掉落 -> 不 spawn item entity；
//  未命中 = 默认允许（真实 Bukkit 默认 true）。
//  键 = 精确坐标；消费即失效；5 s TTL / 128 条上限，过期自动清理。
// ---------------------------------------------------------------------------
namespace {
constexpr auto kBreakDropGuardTtl = std::chrono::seconds(5);
constexpr std::size_t kBreakDropGuardCap = 128;
struct BreakDropGuardEntry {
    int x = 0;
    int y = 0;
    int z = 0;
    std::chrono::steady_clock::time_point deadline{};
};
std::mutex g_break_drop_guard_mutex;
std::deque<BreakDropGuardEntry> g_break_drop_guards;
std::uint64_t g_break_drop_guards_evicted = 0;  // 仅诊断（上限淘汰）

void prune_break_drop_guards_locked(std::chrono::steady_clock::time_point now) {
    while (!g_break_drop_guards.empty() &&
           g_break_drop_guards.front().deadline <= now) {
        g_break_drop_guards.pop_front();
    }
}

// round 143：Java /tp 主动推送（NativeBridge.serverTeleport）→ 原生待采纳队列。
// 之前 native 只在 handle_play_move 里"大跳"时才向 Java 拉取 pending teleport，
// 静态客户端/机器人不发移动包 → 永不采纳；itemdrop_net_sync_players 每 tick 用旧
// PlaySlot::position 回写玩家池 → /tp 被回滚。现在 Java 在 noteServerTeleport 里主动
// 推送到 g_java_tp_pending；tick_world 开头采纳进 PlaySlot::position，并经
// g_adopted_tp 转交连接线程同步 PlayRuntime::position。
struct AcceptorJavaServerTeleport {
    double x = 0.0;
    double y = 0.0;
    double z = 0.0;
    double yaw = 0.0;
    double pitch = 0.0;
};
std::mutex g_java_tp_mutex;
std::unordered_map<std::int32_t, AcceptorJavaServerTeleport> g_java_tp_pending;
std::mutex g_adopted_tp_mutex;
std::unordered_map<std::int32_t, AcceptorJavaServerTeleport> g_adopted_tp;
std::atomic<int> g_adopted_tp_count{0};
}  // namespace

namespace mc::net {

void play_note_block_break_drop_suppressed(int x, int y, int z) {
    const auto now = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> guard(g_break_drop_guard_mutex);
    prune_break_drop_guards_locked(now);
    for (BreakDropGuardEntry& entry : g_break_drop_guards) {
        if (entry.x == x && entry.y == y && entry.z == z) {
            entry.deadline = now + kBreakDropGuardTtl;  // 同坐标刷新，不重复占位
            return;
        }
    }
    if (g_break_drop_guards.size() >= kBreakDropGuardCap) {
        g_break_drop_guards.pop_front();
        ++g_break_drop_guards_evicted;
    }
    BreakDropGuardEntry entry;
    entry.x = x;
    entry.y = y;
    entry.z = z;
    entry.deadline = now + kBreakDropGuardTtl;
    g_break_drop_guards.push_back(entry);
}

bool play_break_drop_suppressed(int x, int y, int z) {
    const auto now = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> guard(g_break_drop_guard_mutex);
    prune_break_drop_guards_locked(now);
    for (std::deque<BreakDropGuardEntry>::iterator it = g_break_drop_guards.begin();
         it != g_break_drop_guards.end(); ++it) {
        if (it->x == x && it->y == y && it->z == z) {
            g_break_drop_guards.erase(it);  // 消费即失效
            return true;
        }
    }
    return false;
}

}  // namespace mc::net

namespace mc::net {
namespace {

#if defined(_WIN32)
using socket_type = SOCKET;
using socklen_type = int;
constexpr socket_type kClosedSocket = INVALID_SOCKET;
int socket_error() noexcept { return WSAGetLastError(); }
bool is_transient_error(int error) noexcept {
    return error == WSAEWOULDBLOCK || error == WSAETIMEDOUT || error == WSAEINTR;
}
#else
using socket_type = int;
using socklen_type = socklen_t;
constexpr socket_type kClosedSocket = -1;
int socket_error() noexcept { return errno; }
bool is_transient_error(int error) noexcept {
    return error == EAGAIN || error == EWOULDBLOCK || error == EINTR;
}
#endif

socket_type to_socket(std::uintptr_t handle) noexcept {
    return static_cast<socket_type>(handle);
}
std::uintptr_t to_handle(socket_type socket) noexcept {
    return static_cast<std::uintptr_t>(socket);
}
bool socket_valid(socket_type socket) noexcept {
    return socket != kClosedSocket;
}

void close_socket(socket_type socket) noexcept {
    if (!socket_valid(socket)) {
        return;
    }
#if defined(_WIN32)
    (void)::closesocket(socket);
#else
    (void)::close(socket);
#endif
}

void shutdown_socket(socket_type socket) noexcept {
    if (!socket_valid(socket)) {
        return;
    }
#if defined(_WIN32)
    (void)::shutdown(socket, SD_BOTH);
#else
    (void)::shutdown(socket, SHUT_RDWR);
#endif
}

// ---------------------------------------------------------------------------
//  热路径异步日志（H-1：把 log_net 移出放块 / 背包同步的计时窗口）
//
//  证据（perf-fix5 对照实验）：同一二进制、同一 workload，只换宿主 stdout 去向，
//  place profile 的 avg_broadcast = 619.7 µs（管道）vs 2,776.4 µs（文件）= 4.5×。
//  根因：计时窗口里的 printf + stdout 锁 + fflush 才是主导项（宿主 stdout 是
//  _IONBF，每次 printf 都是一次 write 系统调用），日志打到哪里会直接改变性能数字。
//
//  方案（诊断不减 —— 不是删日志，而是换交付方式）：
//    · 热路径日志走 log_net_hot()：调用线程只 vsnprintf 到线程局部缓冲（不碰
//      stdout 锁、不做 write、不做 fflush），再入队；
//    · 独立刷线程每 5ms 或攒够一批后 fwrite 一次 + fflush 一次 —— 一批只占一次
//      write 系统调用（同批内行序不变），连接线程从不等 stdout；
//    · 队列满（8192 行）丢弃并计数，绝不阻塞连接线程；退出时计数上报；
//    · 默认全量：逐行文本与同步 log_net() 完全同格式（"[net] ...\n"）；
//      MCCHAJIAN_NET_LOG_LEVEL<=0 才显式关闭（实验用；退出时报告被抑制行数）。
//    · 控制 / 握手 / 登录 / 错误 / 退出 / 统计摘要继续走同步 log_net()：关键日志
//      不排队、不丢、顺序不变；同步 log_net() 写之前先把热队列排空（行序不倒挂）。
// ---------------------------------------------------------------------------
constexpr std::size_t kHotLogLineMax = 2048;   // 单行上限（超长截断，不丢整行）
constexpr std::size_t kHotLogQueueMax = 8192;  // 队列上限（满则丢 + 计数，不阻塞）

std::atomic<unsigned long long> g_hot_log_dropped{0};
std::atomic<unsigned long long> g_hot_log_suppressed{0};

// 热日志级别：默认 1（全量异步）；MCCHAJIAN_NET_LOG_LEVEL<=0 关闭（进程内只读一次）。
int hot_log_level() {
    static const int cached = [] {
        const char* text = std::getenv("MCCHAJIAN_NET_LOG_LEVEL");
        if (text != nullptr && text[0] != '\0') {
            char* end = nullptr;
            const long parsed = std::strtol(text, &end, 10);
            if (end != text && (*end == '\0' || *end == ' ' || *end == '\t' ||
                                *end == '\r' || *end == '\n')) {
                return parsed > 0 ? 1 : 0;
            }
        }
        return 1;
    }();
    return cached;
}

// 区块批包开关（MCCHAJIAN_CHUNK_BATCH，默认 1 = 发）。
//
// 语义事实（反汇编 paper-1.21.11.jar + 双端抓包）：
//   · vanilla PlayerChunkSender.sendNextChunks 在每批 Chunk Data 之前发
//     Chunk Batch Start(0x0C)，批末发 Chunk Batch Finished(0x0B, batch_size)；
//     客户端据此回 Chunk Batch Received(0x0A)，这是**原版协议语义**。
//   · Paper 的 moonrise RegionizedPlayerChunkLoader **绕过** vanilla 的
//     sendNextChunks（batch 包在那里发），所以 Paper 抓包里 0 个 batch 包；
//     这是 Paper 的调度优化，不是协议要求。
// 所以本实现默认保持 vanilla 语义（发）；需要与 Paper 抓包逐包对齐时设
// MCCHAJIAN_CHUNK_BATCH=0 关闭（只影响 4 个发送点，不动区块数据本身）。
// 进程内只读一次（连接线程热路径不做 getenv）。
bool chunk_batch_enabled() {
    static const bool cached = [] {
        const char* text = std::getenv("MCCHAJIAN_CHUNK_BATCH");
        if (text != nullptr && text[0] != '\0') {
            char* end = nullptr;
            const long parsed = std::strtol(text, &end, 10);
            if (end != text && (*end == '\0' || *end == ' ' || *end == '\t' ||
                                *end == '\r' || *end == '\n')) {
                return parsed != 0;
            }
        }
        return true;  // 缺省 / 非法值：保持 vanilla 语义（发）
    }();
    return cached;
}

// 一批行拼成单个缓冲后一次 fwrite + 一次 fflush（stdout 无缓冲 → 一批一次 write）。
void hot_log_write_batch(std::deque<std::string>& batch) {
    if (batch.empty()) {
        return;
    }
    std::string block;
    std::size_t total = 0;
    for (const std::string& line : batch) {
        total += line.size();
    }
    block.reserve(total);
    for (const std::string& line : batch) {
        block.append(line);
    }
    batch.clear();
    if (!block.empty()) {
        std::fwrite(block.data(), 1, block.size(), stdout);
        std::fflush(stdout);
    }
}

// 单例：热日志队列 + 后台刷线程。start/shutdown 幂等且可重复（测试里 Acceptor
// 可能反复构造/析构）；析构时兜底 shutdown（不会因 std::thread 未 join 而 terminate）。
class HotLogQueue {
 public:
    ~HotLogQueue() { shutdown(); }

    void start() {
        std::lock_guard<std::mutex> guard(mutex_);
        if (running_) {
            return;
        }
        running_ = true;
        stopping_ = false;
        worker_ = std::thread(&HotLogQueue::run, this);
    }

    // 只入队：短临界区只护 deque；绝不写 stdout、绝不等 I/O（连接线程不被阻塞）。
    void publish(std::string&& line) {
        std::unique_lock<std::mutex> lock(mutex_);
        if (!running_) {
            // 退出途中（刷线程已停）：这一行直接同步写，保证明细不丢。
            lock.unlock();
            std::fwrite(line.data(), 1, line.size(), stdout);
            std::fflush(stdout);
            return;
        }
        if (pending_.size() >= kHotLogQueueMax) {
            g_hot_log_dropped.fetch_add(1, std::memory_order_relaxed);
            return;
        }
        pending_.push_back(std::move(line));
        lock.unlock();
        cv_.notify_one();
    }

    // 同步日志写之前调用：尽力先刷已入队行（保持行序；由非热路径调用）。
    void drain() {
        std::deque<std::string> batch;
        {
            std::unique_lock<std::mutex> lock(mutex_);
            if (pending_.empty()) {
                return;
            }
            batch.swap(pending_);
        }
        hot_log_write_batch(batch);
    }

    void shutdown() {
        {
            std::lock_guard<std::mutex> guard(mutex_);
            if (!running_) {
                return;
            }
            stopping_ = true;
            running_ = false;
        }
        cv_.notify_all();
        if (worker_.joinable()) {
            worker_.join();
        }
    }

 private:
    void run() {
        std::unique_lock<std::mutex> lock(mutex_);
        std::deque<std::string> batch;
        while (true) {
            cv_.wait_for(lock, std::chrono::milliseconds(5), [this] {
                return !pending_.empty() || stopping_;
            });
            if (pending_.empty()) {
                if (stopping_) {
                    break;
                }
                continue;
            }
            batch.swap(pending_);
            lock.unlock();
            hot_log_write_batch(batch);
            lock.lock();
            if (stopping_ && pending_.empty()) {
                break;
            }
        }
        // 收尾：stopping 之前最后一刻入队的行也要刷干净（丢日志只允许发生在队列满）。
        if (!pending_.empty()) {
            batch.swap(pending_);
            lock.unlock();
            hot_log_write_batch(batch);
        }
    }

    std::mutex mutex_;
    std::condition_variable cv_;
    std::deque<std::string> pending_;
    std::thread worker_;
    bool running_ = false;
    bool stopping_ = false;
};

HotLogQueue& hot_log_queue() {
    static HotLogQueue queue;
    return queue;
}

void hot_log_drain() {
    hot_log_queue().drain();
}

// 热路径日志：调用线程只格式化 + 入队（永远不在连接线程写 stdout）。
void log_net_hot(const char* format, ...) {
    if (hot_log_level() <= 0) {
        g_hot_log_suppressed.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    // 线程局部缓冲：热路径无堆分配、无 stdio 锁；超长 → 截断（不丢整行）。
    static thread_local char line[kHotLogLineMax];
    constexpr std::size_t kPrefixLen = 6;  // "[net] "
    std::memcpy(line, "[net] ", kPrefixLen);
    std::va_list args;
    va_start(args, format);
    const int written = std::vsnprintf(line + kPrefixLen,
                                       kHotLogLineMax - kPrefixLen - 2, format, args);
    va_end(args);
    if (written < 0) {
        return;
    }
    std::size_t used = kPrefixLen;
    if (static_cast<std::size_t>(written) < (kHotLogLineMax - kPrefixLen - 2)) {
        used += static_cast<std::size_t>(written);
    } else {
        used += (kHotLogLineMax - kPrefixLen - 2);
    }
    line[used++] = '\n';
    line[used] = '\0';
    hot_log_queue().publish(std::string(line, used));
}

// 退出时上报（默认 0 行：只有真丢行或被显式关闭才打印，不污染默认 43 行输出）。
void hot_log_report_stats() {
    const unsigned long long dropped =
        g_hot_log_dropped.load(std::memory_order_relaxed);
    const unsigned long long suppressed =
        g_hot_log_suppressed.load(std::memory_order_relaxed);
    if (dropped == 0ULL && suppressed == 0ULL) {
        return;
    }
    std::fprintf(stdout,
                 "[net] hot log: dropped=%llu line(s) (queue full; counters/stats "
                 "unaffected) suppressed=%llu (MCCHAJIAN_NET_LOG_LEVEL<=0)\n",
                 dropped, suppressed);
    std::fflush(stdout);
}

// 线程安全日志：[net] 前缀 + 单行 + flush（用于非热路径：控制/错误/退出/摘要）。
// 写之前先排空热队列：明细行先落地，摘要/关闭行不会越过它们。
void log_net(const char* format, ...) {
    hot_log_drain();
    static std::mutex log_mutex;
    std::lock_guard<std::mutex> guard(log_mutex);
    std::va_list args;
    va_start(args, format);
    std::printf("[net] ");
    std::vprintf(format, args);
    std::printf("\n");
    va_end(args);
    std::fflush(stdout);
}


}  // 匿名命名空间（前段：日志 + 套接字工具）

// ---------------------------------------------------------------------------
//  P2-01：每连接网络编解码状态（压缩 + AES-128-CFB8 加密）
//
//  线程模型：
//    · LOGIN / CONFIGURATION：只有 owner 连接线程读写本对象；
//    · PLAY：入站仍只有 owner 线程（recv → 解密 → 解压 → 解帧）；
//            出站可能来自任意连接线程（广播），但**全部**经
//            play_slot_send() 的 write_mutex 串行 → CFB8 流状态安全；
//            两段写之间也由 owner 线程经同一把锁写，帧边界不会乱序。
//  方向独立：加密/解密各自一个 CFB8 实例（反馈寄存器不同，绝不能共用）。
// ---------------------------------------------------------------------------
struct NetCodec {
    // ---- 压缩 ----
    mc::net::PacketCompressor compressor;       // 出站（Set Compression 后启用）
    mc::net::ZlibDecompressor inflater;         // 入站
    std::vector<std::uint8_t> inflate_scratch;  // 入站解压输出（PacketView 指向它）
    std::vector<std::uint8_t> plain;            // 出站：压缩后的线缆字节（未加密）
    std::vector<std::uint8_t> wire;             // 出站：最终字节（含加密）

    // ---- 加密 ----
    bool encrypted = false;       // 双向都已启用（同一把 sharedSecret）
    mc::net::AesCfb8 enc_cipher;  // 出站
    mc::net::AesCfb8 dec_cipher;  // 入站

    // ---- LOGIN 握手临时态 ----
    bool awaiting_encryption = false;              // 已发 Encryption Request
    std::string pending_login_name;                // 已通过名字校验、待会话认证的名字
    std::vector<std::uint8_t> pending_public_key;  // 已发给客户端的公钥 DER（算 serverHash）
    std::uint8_t verify_token[4] = {};
    std::uint8_t shared_secret[16] = {};
    std::uint8_t auth_uuid[16] = {};  // 正版认证后的权威 UUID（离线模式不使用）
    bool has_auth_uuid = false;

    // ---- 性能/统计（profile=MCCHAJIAN_NET_PROFILE=1 时记录）----
    bool profile = false;
    std::uint64_t aes_ns = 0;
    std::uint64_t aes_dec_ns = 0;
    std::uint64_t inflate_ns = 0;

    bool compression_enabled() const noexcept { return compressor.enabled(); }
    bool needs_transform() const noexcept { return compression_enabled() || encrypted; }

    // 出站变换：WriteBuffer 帧字节 → 压缩线缆字节（→ AES 加密）。
    // 无需变换时 out 直接指向 data（零拷贝）。失败返回 false + err（不静默发送）。
    bool encode_out(const std::uint8_t* data, std::size_t len, const std::uint8_t** out,
                    std::size_t* out_len, std::string& err) {
        *out = data;
        *out_len = len;
        if (!needs_transform()) {
            return true;
        }
        const bool compressed = compression_enabled();
        const std::uint8_t* bytes = data;
        std::size_t bytes_len = len;
        if (compressed) {
            if (!compressor.encode(data, len, plain, err)) {
                return false;
            }
            bytes = plain.data();
            bytes_len = plain.size();
        }
        if (!encrypted) {
            *out = bytes;
            *out_len = bytes_len;
            return true;
        }
        if (compressed) {
            wire.assign(plain.begin(), plain.end());
        } else {
            wire.assign(data, data + len);
        }
        if (profile) {
            const auto start = std::chrono::steady_clock::now();
            enc_cipher.encrypt(wire.data(), wire.size());
            aes_ns += static_cast<std::uint64_t>(
                std::chrono::duration_cast<std::chrono::nanoseconds>(
                    std::chrono::steady_clock::now() - start)
                    .count());
        } else {
            enc_cipher.encrypt(wire.data(), wire.size());
        }
        *out = wire.data();
        *out_len = wire.size();
        return true;
    }
};

namespace {  // 匿名命名空间（后段：编解码发送/接收工具）

// send_all 定义在本文件的套接字工具段（后置）；这里先声明，避免前向引用。
bool send_all(socket_type socket, const std::uint8_t* data, std::size_t length) noexcept;

// 出站发送统一入口（含压缩/加密变换）；codec 为空时等价 send_all。
bool send_codec_frame(socket_type socket, NetCodec* codec, const std::uint8_t* data,
                      std::size_t len) {
    if (codec != nullptr && codec->needs_transform()) {
        const std::uint8_t* transformed = data;
        std::size_t transformed_len = len;
        std::string err;
        if (!codec->encode_out(data, len, &transformed, &transformed_len, err)) {
            log_net("net codec: encode failed: %s", err.c_str());
            return false;
        }
        return send_all(socket, transformed, transformed_len);
    }
    return send_all(socket, data, len);
}

// 入站解密：CFB8 是流密码，必须按到达顺序逐字节解，故 recv 后立刻原地解密。
void decrypt_incoming(NetCodec* codec, std::uint8_t* data, std::size_t len) noexcept {
    if (codec == nullptr || !codec->encrypted || len == 0) {
        return;
    }
    if (codec->profile) {
        const auto start = std::chrono::steady_clock::now();
        codec->dec_cipher.decrypt(data, len);
        codec->aes_dec_ns += static_cast<std::uint64_t>(
            std::chrono::duration_cast<std::chrono::nanoseconds>(
                std::chrono::steady_clock::now() - start)
                .count());
        return;
    }
    codec->dec_cipher.decrypt(data, len);
}

// L-P1-04：当前连接线程的对端 IP（serve_client 在连接建立时写入）。
// 每条连接一个线程 ⇒ thread_local 即每连接状态，无需额外锁/映射。
thread_local char g_conn_ip[64] = {};

void set_current_conn_ip(const char* ip) noexcept {
    if (ip == nullptr) {
        g_conn_ip[0] = '\0';
        return;
    }
    std::size_t i = 0;
    for (; ip[i] != '\0' && i + 1 < sizeof(g_conn_ip); ++i) {
        g_conn_ip[i] = ip[i];
    }
    g_conn_ip[i] = '\0';
}

const char* current_conn_ip() noexcept { return g_conn_ip; }

bool wait_readable(socket_type socket, int milliseconds) noexcept {
    fd_set read_set;
    FD_ZERO(&read_set);
    FD_SET(socket, &read_set);
    timeval timeout{};
    timeout.tv_sec = static_cast<long>(milliseconds / 1000);
    timeout.tv_usec = static_cast<long>(milliseconds % 1000) * 1000L;
#if defined(_WIN32)
    const int rc = ::select(0, &read_set, nullptr, nullptr, &timeout);
#else
    const int rc = ::select(socket + 1, &read_set, nullptr, nullptr, &timeout);
#endif
    return rc > 0;
}

bool set_reuse_addr(socket_type socket) noexcept {
    const int enabled = 1;
#if defined(_WIN32)
    return ::setsockopt(socket, SOL_SOCKET, SO_REUSEADDR,
                        reinterpret_cast<const char*>(&enabled),
                        static_cast<int>(sizeof(enabled))) == 0;
#else
    return ::setsockopt(socket, SOL_SOCKET, SO_REUSEADDR, &enabled,
                        static_cast<socklen_t>(sizeof(enabled))) == 0;
#endif
}

// P-perf4-H1：禁用 Nagle。MC 是"小包 + 低延迟"协议：每帧一次 send()，若保留
// Nagle，一个 20-50 字节的包头会被延迟到对端 ACK（~200 µs 量级）才发出 —— 实测
// 放块链 98% 的时间耗在这里。TCP_NODELAY 只关闭发送端合并算法，不改变任何帧语义。
bool set_tcp_nodelay(socket_type socket) noexcept {
    const int enabled = 1;
#if defined(_WIN32)
    return ::setsockopt(socket, IPPROTO_TCP, TCP_NODELAY,
                        reinterpret_cast<const char*>(&enabled),
                        static_cast<int>(sizeof(enabled))) == 0;
#else
    return ::setsockopt(socket, IPPROTO_TCP, TCP_NODELAY, &enabled,
                        static_cast<socklen_t>(sizeof(enabled))) == 0;
#endif
}

bool send_all(socket_type socket, const std::uint8_t* data, std::size_t length) noexcept {
    std::size_t offset = 0;
    while (offset < length) {
        const std::size_t chunk = std::min<std::size_t>(length - offset, 1U << 20U);
#if defined(_WIN32)
        const int sent = ::send(socket, reinterpret_cast<const char*>(data + offset),
                                static_cast<int>(chunk), 0);
#else
        const int sent = static_cast<int>(::send(socket, data + offset, chunk, MSG_NOSIGNAL));
#endif
        if (sent <= 0) {
            if (sent < 0 && is_transient_error(socket_error())) {
                continue;
            }
            return false;
        }
        offset += static_cast<std::size_t>(sent);
    }
    return true;
}

// 收缓冲上限：一个最大帧（2 MiB）+ 长度/ID 编码余量；超过即视为恶意输入
constexpr std::size_t kMaxIncomingBytes = kMaxPacketLength + 64;

// CONFIGURATION 各阶段的等待超时。真实客户端都是毫秒级响应；超时说明对端
// 卡住或恶意占用连接，必须收尾（configuration 阶段超时按"无 core 包"回退，
// 其余阶段直接断开）。
constexpr auto kLoginTimeout = std::chrono::seconds(30);
constexpr auto kLoginAckTimeout = std::chrono::seconds(10);
constexpr auto kKnownPacksTimeout = std::chrono::seconds(5);
constexpr auto kFinishConfigTimeout = std::chrono::seconds(10);

// 状态 → 该状态的等待超时（time_point::max() = 不设超时）
std::chrono::steady_clock::time_point state_deadline(ConnectionState state) noexcept {
    const auto now = std::chrono::steady_clock::now();
    switch (state) {
        case ConnectionState::login:
            // LOGIN（含 online-mode 的 RSA/AES 握手 + sessionserver 校验）超时收尾：
            // 半开连接不允许无限期占用连接线程（vanilla 同样有登录超时）。
            return now + kLoginTimeout;
        case ConnectionState::login_acknowledged:
            return now + kLoginAckTimeout;
        case ConnectionState::configuration:
            return now + kKnownPacksTimeout;
        case ConnectionState::configuration_await_finish:
            return now + kFinishConfigTimeout;
        default:
            return std::chrono::steady_clock::time_point::max();
    }
}

// CONFIGURATION 阶段除 Select Known Packs / Finish Configuration 之外，客户端
// 还会主动发这些合法包（Client Information / Cookie Response / Plugin Message /
// Keep Alive / Pong / Resource Pack / Custom Click Action / Accept Code Of
// Conduct）。它们都没有副作用，忽略即可；不在白名单里的 ID 按协议错误断开。
bool is_ignorable_config_packet(std::int32_t id) noexcept {
    switch (id) {
        case kConfigServerboundClientInformation:
        case kConfigServerboundCookieResponse:
        case kConfigServerboundCustomPayload:
        case kConfigServerboundKeepAlive:
        case kConfigServerboundPong:
        case kConfigServerboundResourcePack:
        case kConfigServerboundCustomClickAction:
        case kConfigServerboundAcceptCodeOfConduct:
            return true;
        default:
            return false;
    }
}

// 十六进制包 ID 便于日志定位（如 "0x3"）；不引入 printf 之外的依赖。
std::string packet_id_text(std::int32_t id) {
    char buffer[16] = {};
    std::snprintf(buffer, sizeof(buffer), "0x%X", static_cast<unsigned>(id));
    return std::string(buffer);
}

// ---------------------------------------------------------------------------
//  N4：PLAY 跨连接共享状态 —— 在线玩家槽
//
//  位置同步 / 玩家可见性必须跨连接：A 的移动要发给 B，B 进服要让 A 看到。每个连接
//  一个线程，"两个线程同时写同一个 socket" 会破坏帧边界，因此每个槽自带
//  write_mutex：**所有**对该 socket 的 PLAY 写（本线程 KeepAlive/区块/Pong，别的
//  线程广播的 Player Info / Teleport Entity）都经过 play_slot_send()。
//
//  槽用 shared_ptr 保活：广播方持有快照期间即使目标连接断开，对象也不会悬空。
//  closed 标记在 write_mutex 内置位/检查，close 前先置位，因此绝不会把数据写到
//  已关闭（可能已被系统复用）的句柄上。
// ---------------------------------------------------------------------------
struct OutboundFrame {
    std::shared_ptr<const std::vector<std::uint8_t>> bytes;
    bool already_encoded = false;
};

// 单调时钟毫秒（/setidletimeout 空闲计时用）。
static inline std::int64_t steady_millis_now() noexcept {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
               std::chrono::steady_clock::now().time_since_epoch())
        .count();
}

struct PlaySlot {
    std::uintptr_t socket_handle = kInvalidSocketHandle;
    std::int32_t entity_id = 0;            // Join Game 的 entity_id（广播 Teleport 用）
    std::uint64_t conn_index = 0;          // 连接序号（仅日志/诊断用）
    // /setidletimeout：最近一次"玩家动作"入站包时间（steady ms；0 = 未初始化）。
    std::atomic<std::int64_t> last_action_ms{0};
    // /fillbiome：群系覆盖变更后置位 → 连接线程重发本连接已发送的全部区块。
    std::atomic<bool> chunk_resync_requested{false};
    // round 144：doImmediateRespawn —— Java 死亡处理完成后置位；连接线程消费并合成
    // PERFORM_RESPAWN。death_event_reported：本命 0x42 是否已写出（保证 0x42 先于 0x50）。
    std::atomic<bool> auto_respawn_pending{false};
    std::atomic<bool> death_event_reported{false};
    // ---- B2：维度与传送门（0=overworld / 1=the_nether / 2=the_end）----
    // dimension 由连接线程写（进服/切维度），tick 线程读（生存/传送门/追踪过滤）。
    std::atomic<std::int32_t> dimension{0};
    // 传送门/跨维度传送请求：tick 线程（或 Java /execute in）写目标，连接线程消费。
    std::atomic<bool> portal_travel_pending{false};
    std::atomic<std::int32_t> portal_target_dim{0};
    double portal_target_x = 0.0;
    double portal_target_y = 0.0;
    double portal_target_z = 0.0;
    // 第 137 轮（round 104）：末地传送门往返——离开主世界时记录端门位置，从末地返回时回到该点。
    double end_return_x = 0.0;
    double end_return_y = 0.0;
    double end_return_z = 0.0;
    std::atomic<bool> end_return_valid{false};
    std::atomic<std::int32_t> portal_cooldown_until{0};  // 宿主 tick 序号（0=无冷却）
    // 维度切换代次：连接线程每次切换 +1；tick 线程据此重置摔落/传送门/环境状态。
    std::atomic<std::uint32_t> dimension_epoch{0};
    std::uint8_t uuid[16] = {};            // 离线 UUID（Player Info 用）
    std::string name;                      // 玩家名（注册后不再修改）
    std::int32_t gamemode = 1;             // 与 Join Game 一致：1 = creative
    // P0 玩家可见性：Add Entity(0x01) 的"不变前缀"（帧长/包 ID/entity_id/UUID/
    // entity_type）在进 PLAY 时预计算一次；之后广播只填 24B 坐标 + 5B 常量。
    mc::net::PlayAddEntityTemplate add_entity;
    // 最后广播出去的位置/朝向（新玩家进服时给它的 Add Entity 必须落在真实位置，
    // 不能是 (0,0,0)）。owner 连接线程写、别的连接线程读 → 独立小锁。
    mc::net::PlayPosition position;
    std::mutex position_mutex;
    // ---- 实体追踪基线（ServerEntity#sendChanges 等价实现）----
    // 线程模型（硬）：**除 track_force_resync 外，全部字段只由宿主 tick 线程**
    // （entity_tracking_net_tick）读/写；连接线程只写 position（position_mutex）。
    // track_force_resync 由连接线程（register_play_player 时）置位，tick 线程清零
    // → 用 atomic（等价 vanilla ServerEntity#onPlayerAdd 的 forceStateResync）。
    std::atomic<bool> track_force_resync{false};
    bool track_init = false;               // 基线是否已建立（首次 tick 建基线不发包）
    // VecDeltaCodec base：**上一次向客户端发送的位置**（相对位移的基准点）。
    double track_base_x = 0.0;
    double track_base_y = 0.0;
    double track_base_z = 0.0;
    // 已发送朝向（i8 定点 = Mth.packDegrees；含独立头朝向 headYaw）。
    std::int8_t track_last_yaw = 0;
    std::int8_t track_last_pitch = 0;
    std::int8_t track_last_head = 0;
    std::uint64_t track_ticks = 0;         // 参与追踪的 tick 数（诊断）
    std::uint64_t track_packets = 0;       // 本实体发出的追踪包数（诊断）
    std::mutex write_mutex;                // 保护 socket 写、codec 加密流与直接写路径
    // 熔炉窗口共享给宿主 tick 线程（进度/输出/点亮广播仅读此小结构；连接线程在
    // 打开/点击/关闭时更新）。tick 线程不触碰 PlayRuntime（连接线程栈局部）。
    std::mutex furnace_window_mutex;
    std::int32_t furnace_window_id = 0;
    std::int32_t furnace_window_x = 0;
    std::int32_t furnace_window_y = 0;
    std::int32_t furnace_window_z = 0;
    std::int32_t furnace_window_state = 1;
    std::atomic<bool> closed{false};
    std::atomic<bool> write_failed{false};
    // Allocated only on receipt of a valid minecraft:register. Guarded by write_mutex.
    std::unique_ptr<std::unordered_set<std::string>> plugin_channels;
    std::size_t plugin_channel_bytes = 0;
    std::size_t plugin_pending = 0;  // guarded by PluginMessageState::mutex
    std::atomic<bool> plugin_closed{false};
    // A1（R6）：Clientbound Player Chat(0x3F) 的**每连接** globalIndex。客户端
    // ChatListener 校验连续（乱序 = 断开），所以取号/递增在 write_mutex 内做。
    std::int32_t next_chat_index = 0;
    // ---- fix-gm-reconn-give：命令改背包后的重同步基线 ----
    //   "客户端上次收到的背包内容"按 InventoryMenu 菜单槽序缓存（与首屏 0x12 同口径）。
    //   命令执行后与 Java 真实背包做差分 → 只把变化的槽发 Container Set Slot(0x14)
    //   （Paper ServerPlayer.containerMenu.broadcastChanges() 语义）。
    // Serialize this player's menu state and snapshot publication across producers.
    std::mutex inventory_sync_mutex;
    mc::net::PlayInventoryItem inventory_baseline[mc::net::kPlayInventorySyncSlots];
    bool inventory_baseline_valid = false;
    // 0x14 的 stateId 必须单调递增（首屏 0x12=1、两条 0x14=2/3 → 下一条从 4 起）。
    std::int32_t next_inventory_state_id = mc::net::kPlayInventorySyncStateId + 3;
    std::uint64_t inventory_resyncs = 0;          // 已发出的 0x14 重同步次数（诊断）
    std::uint64_t inventory_resync_slots = 0;     // 累计重同步槽数（诊断）
    // ---- fix-potion-equip：装备同步基线（ServerEntity#sendPairingData /
    //      LivingEntity#handleEquipmentChanges 的 C++ 等价实现）----
    //  线程模型（硬）：除 equip_resync 外全部字段只由宿主 tick 线程读写；连接线程在
    //  register_play_player 时把 equip_resync 置位（新观察者进服 → 下 tick 全量补发）。
    //  equip_count/equip_item 是按 **EquipmentSlot ordinal**（0 MAINHAND / 1 OFFHAND /
    //  2 FEET / 3 LEGS / 4 CHEST / 5 HEAD）缓存的"上次已发给客户端的值"（0 = 空槽）；
    //  equip_local 是对应 Java 背包本地槽（主手随 heldSlot 变，其余固定 36..40）。
    std::atomic<bool> equip_resync{false};
    bool equip_tracked = false;           // 6 槽基线是否已建立（首次 poll 才广播）
    std::int32_t equip_count[6] = {0, 0, 0, 0, 0, 0};
    std::int32_t equip_item[6] = {0, 0, 0, 0, 0, 0};
    std::int32_t equip_local[6] = {-1, -1, -1, -1, -1, -1};
    // P2-01：本连接的网络编解码状态（压缩 + 加密）。PLAY 前由 owner 线程创建，
    // 广播方经 write_mutex 串行使用；与 owner 线程共享同一个 shared_ptr。
    std::shared_ptr<NetCodec> codec;
    // 出站队列：tick/广播线程只入队，writer 线程独占压缩、加密与 socket 写。
    // outbox_mutex 永不跨 socket 写持有，避免慢客户端阻塞 tick。
    std::mutex outbox_mutex;
    std::condition_variable outbox_cv;
    std::deque<OutboundFrame> outbox;
    std::size_t outbox_bytes = 0;
    bool writer_queued = false;
    // 创建时从 codec 捕获的不可变量，供共享光照压缩路径无锁选择编码组。
    bool shared_compress_ok = false;
    std::int32_t codec_threshold = -1;
    std::int32_t codec_level = -1;
};
using PlaySlotPtr = std::shared_ptr<PlaySlot>;

std::mutex& play_slots_mutex() {
    static std::mutex mutex;
    return mutex;
}
std::vector<PlaySlotPtr>& play_slots() {
    static std::vector<PlaySlotPtr> slots;
    return slots;
}
// P-perf4-H4：entity_id → 槽索引（单播快路）。与 play_slots() 由同一把
// play_slots_mutex() 保护、在 add/remove 时同步维护。单播查表只拷贝 **1 个**
// shared_ptr；旧实现每次都做 N 个 shared_ptr 的 vector 值拷贝 + O(N) 扫描。
std::unordered_map<std::int32_t, PlaySlotPtr>& play_slot_index() {
    static std::unordered_map<std::int32_t, PlaySlotPtr> index;
    return index;
}
// P-perf4-H4：在线 PLAY 连接数（原子镜像，只读快路用；权威值仍由 play_slots() +
// play_slots_mutex() 维护）。0 连接时消息发送可以完全跳过 payload 拷贝/组帧。
std::atomic<std::size_t> g_play_slot_count{0};

// 每连接有界出站队列：生产者只入队，writer 线程独占“压缩→加密→socket 写”。
// 同一连接的写仍按入队顺序逐个执行；write_mutex 只在 writer/直接写路径持有，
// 入队路径不等待 socket，因此慢客户端不会阻塞 tick。
constexpr std::size_t kPlayOutboxMaxBytes = 64u * 1024u * 1024u;
std::mutex g_play_writer_mutex;
std::condition_variable g_play_writer_cv;
std::deque<PlaySlotPtr> g_play_writer_ready;
std::once_flag g_play_writer_once;

void play_writer_loop() {
    for (;;) {
        PlaySlotPtr slot;
        {
            std::unique_lock<std::mutex> lock(g_play_writer_mutex);
            g_play_writer_cv.wait(lock, [] { return !g_play_writer_ready.empty(); });
            slot = std::move(g_play_writer_ready.front());
            g_play_writer_ready.pop_front();
        }
        for (;;) {
            OutboundFrame frame;
            {
                std::lock_guard<std::mutex> guard(slot->outbox_mutex);
                if (slot->outbox.empty()) {
                    slot->writer_queued = false;
                    slot->outbox_cv.notify_all();
                    break;
                }
                frame = std::move(slot->outbox.front());
                slot->outbox.pop_front();
                if (frame.bytes) slot->outbox_bytes -= frame.bytes->size();
            }
            if (!frame.bytes || frame.bytes->empty()) continue;
            std::lock_guard<std::mutex> guard(slot->write_mutex);
            if (slot->write_failed.load(std::memory_order_acquire)) continue;
            const auto socket = to_socket(slot->socket_handle);
            const bool ok = frame.already_encoded
                                ? send_all(socket, frame.bytes->data(), frame.bytes->size())
                                : send_codec_frame(socket, slot->codec.get(),
                                                   frame.bytes->data(), frame.bytes->size());
            if (!ok) {
                slot->write_failed.store(true, std::memory_order_release);
                std::lock_guard<std::mutex> out_guard(slot->outbox_mutex);
                slot->outbox.clear();
                slot->outbox_bytes = 0;
                slot->writer_queued = false;
                slot->outbox_cv.notify_all();
                break;
            }
        }
    }
}

void play_writer_start() {
    std::call_once(g_play_writer_once, [] {
        unsigned count = 2;
        if (const char* raw = std::getenv("MCCHAJIAN_NET_WRITERS")) {
            const int v = std::atoi(raw);
            if (v >= 1 && v <= 16) count = static_cast<unsigned>(v);
        }
        for (unsigned i = 0; i < count; ++i) {
            std::thread(play_writer_loop).detach();
        }
    });
}

void play_writer_schedule(const PlaySlotPtr& slot) {
    play_writer_start();
    {
        std::lock_guard<std::mutex> lock(g_play_writer_mutex);
        g_play_writer_ready.push_back(slot);
    }
    g_play_writer_cv.notify_one();
}

// 调用方持有 slot->outbox_mutex。
bool play_slot_append_locked(const PlaySlotPtr& slot, const std::uint8_t* data,
                             std::size_t length, bool already_encoded,
                             std::shared_ptr<const std::vector<std::uint8_t>> pre,
                             bool& schedule) {
    if (slot->closed.load(std::memory_order_acquire) ||
        slot->write_failed.load(std::memory_order_acquire)) {
        return false;
    }
    const std::size_t bytes = pre ? pre->size() : length;
    if (slot->outbox_bytes + bytes > kPlayOutboxMaxBytes) {
        return false;
    }
    if (!pre) {
        pre = std::make_shared<const std::vector<std::uint8_t>>(data, data + length);
    }
    slot->outbox.push_back(OutboundFrame{std::move(pre), already_encoded});
    slot->outbox_bytes += bytes;
    if (!slot->writer_queued) {
        slot->writer_queued = true;
        schedule = true;
    }
    return true;
}

bool play_slot_append(const PlaySlotPtr& slot, const std::uint8_t* data,
                      std::size_t length, bool already_encoded = false,
                      std::shared_ptr<const std::vector<std::uint8_t>> pre = nullptr) {
    if (!slot) return false;
    if (!pre && (data == nullptr || length == 0)) return true;
    bool schedule = false;
    bool ok;
    {
        std::lock_guard<std::mutex> guard(slot->outbox_mutex);
        ok = play_slot_append_locked(slot, data, length, already_encoded, std::move(pre), schedule);
    }
    if (ok && schedule) play_writer_schedule(slot);
    return ok;
}

// 写一帧到目标玩家的 socket（跨线程安全）。目标已关闭返回 false；成功仅表示已入队。
// P2-01：压缩/加密变换由 writer 线程在 write_mutex 内完成（CFB8 是有状态流，顺序即正确性）。
bool play_slot_send(const PlaySlotPtr& slot, const std::uint8_t* data, std::size_t length) {
    return play_slot_append(slot, data, length);
}
bool play_slot_send_frame(const PlaySlotPtr& slot, const WriteBuffer& frame) {
    return play_slot_send(slot, frame.data(), frame.size());
}
bool play_slot_send_encoded(const PlaySlotPtr& slot,
                            std::shared_ptr<const std::vector<std::uint8_t>> bytes) {
    return play_slot_append(slot, nullptr, 0, true, std::move(bytes));
}
void play_slot_mark_closed(const PlaySlotPtr& slot) {
    if (!slot) {
        return;
    }
    slot->closed.store(true, std::memory_order_release);
    { std::lock_guard<std::mutex> guard(slot->outbox_mutex); }
    slot->outbox_cv.notify_all();
}
// 断线前等待本连接已入队帧发送完（有界超时，慢客户端不能无限拖住连接线程）。
bool play_slot_drain(const PlaySlotPtr& slot, int timeout_ms = 2000) {
    if (!slot) return true;
    std::unique_lock<std::mutex> lock(slot->outbox_mutex);
    return slot->outbox_cv.wait_for(lock, std::chrono::milliseconds(timeout_ms), [&] {
        return slot->outbox.empty() && !slot->writer_queued;
    });
}

// 槽的"最后已知位置"（跨连接读）。owner 线程每帧广播前写入；新玩家进服时读取
// 用于生成已在线玩家的 Add Entity。锁只在这一对函数里持有，不跨 socket 写。
mc::net::PlayPosition play_slot_position(const PlaySlotPtr& slot) {
    if (!slot) {
        return mc::net::PlayPosition{};
    }
    std::lock_guard<std::mutex> guard(slot->position_mutex);
    return slot->position;
}
void play_slot_set_position(const PlaySlotPtr& slot, const mc::net::PlayPosition& position) {
    if (!slot) {
        return;
    }
    std::lock_guard<std::mutex> guard(slot->position_mutex);
    slot->position = position;
}

// 实体追踪基线（ServerEntity#sendChanges 等价实现）：进服注册时调用一次。
//
// 为什么必须在"Add Entity 发出的那一刻"建立基线：0x33/0x34 发的是
// **encode(cur) - encode(base)** 的相对 i16 定点位移（VecDeltaCodec），客户端把它
// 加到"自己那份实体位置"（= Add Entity 携带的坐标）上。若 base 与 Add Entity 的
// 坐标有任何偏差，观察者端的实体位置就会有一个**永久**恒定偏移（只会在下一次
// 0x23 绝对同步时才纠回）。所以基线 = spawn（Add Entity 的同一个 PlayPosition）。
void play_slot_track_init(const PlaySlotPtr& slot, const mc::net::PlayPosition& spawn) {
    if (!slot) {
        return;
    }
    slot->track_init = true;
    slot->track_base_x = spawn.x;
    slot->track_base_y = spawn.y;
    slot->track_base_z = spawn.z;
    slot->track_last_yaw = mc::net::play_pack_degrees(spawn.yaw);
    slot->track_last_pitch = mc::net::play_pack_degrees(spawn.pitch);
    // 服务端不建模独立头部朝向：yHeadRot = yaw（Add Entity 的 headYaw 也是 yaw）。
    slot->track_last_head = mc::net::play_pack_degrees(spawn.yaw);
    slot->track_ticks = 0;
    slot->track_packets = 0;
    slot->track_force_resync.store(false, std::memory_order_relaxed);
}

// 插入新玩家，返回"此前已在线"的其它玩家快照（不含自己）。
std::vector<PlaySlotPtr> play_slots_add(const PlaySlotPtr& self) {
    std::lock_guard<std::mutex> guard(play_slots_mutex());
    std::vector<PlaySlotPtr> others = play_slots();
    play_slots().push_back(self);
    // P-perf4-H4：同步维护 entity_id 索引（entity_id 在 add 前已赋值）。
    if (self && self->entity_id != 0) {
        play_slot_index()[self->entity_id] = self;
    }
    g_play_slot_count.store(play_slots().size(), std::memory_order_relaxed);
    return others;
}
// 移除玩家，返回剩余玩家快照。
std::vector<PlaySlotPtr> play_slots_remove(const PlaySlotPtr& self) {
    std::lock_guard<std::mutex> guard(play_slots_mutex());
    std::vector<PlaySlotPtr>& slots = play_slots();
    for (auto it = slots.begin(); it != slots.end(); ++it) {
        if (it->get() == self.get()) {
            slots.erase(it);
            break;
        }
    }
    // P-perf4-H4：同一把锁内清理索引（按 identity 校验，避免误删同 id 的其它槽）。
    if (self && self->entity_id != 0) {
        auto it = play_slot_index().find(self->entity_id);
        if (it != play_slot_index().end() && it->second.get() == self.get()) {
            play_slot_index().erase(it);
        }
    }
    g_play_slot_count.store(slots.size(), std::memory_order_relaxed);
    return slots;
}
// 除 self 外的在线玩家快照（位置广播用）。
std::vector<PlaySlotPtr> play_slots_snapshot_except(const PlaySlotPtr& self) {
    std::lock_guard<std::mutex> guard(play_slots_mutex());
    std::vector<PlaySlotPtr> others;
    others.reserve(play_slots().size());
    for (const PlaySlotPtr& slot : play_slots()) {
        if (slot.get() != self.get()) {
            others.push_back(slot);
        }
    }
    return others;
}

// 全部在线玩家快照（方块更新/聊天广播用；含发送者自己 —— vanilla 的 block_update
// 广播同样包含操作者，聊天广播也回显给自己）。
std::vector<PlaySlotPtr> play_slots_snapshot_all() {
    std::lock_guard<std::mutex> guard(play_slots_mutex());
    return play_slots();
}

// P-perf4-H4：单播快路 —— 按 entity_id 取单个槽（0 = 不存在；entity_id<=0 无意义）。
// 只拷贝 1 个 shared_ptr（原子递增一次），不构造 vector、不 O(N) 扫描。
PlaySlotPtr play_slot_by_entity(std::int32_t entity_id) {
    if (entity_id <= 0) {
        return PlaySlotPtr();
    }
    std::lock_guard<std::mutex> guard(play_slots_mutex());
    auto it = play_slot_index().find(entity_id);
    if (it == play_slot_index().end()) {
        return PlaySlotPtr();
    }
    return it->second;
}

// P-perf4-H4：在线 PLAY 连接数（原子镜像）。0 表示无连接 —— 消息发送可整体跳过。
// 内部名 play_slot_count_fast；公共入口 play_slots_count() 在匿名命名空间外定义。
std::size_t play_slot_count_fast() noexcept {
    return g_play_slot_count.load(std::memory_order_relaxed);
}

// ---------------------------------------------------------------------------
//  玩家背包 / 物品系统：网络层 → Java InventoryBridge（JNI upcall）
//
//  背景：权威玩家背包在 Java 运行时（com.mcchajian.rt.inventory 的 41 槽真实存储），
//  放块/破块/进服首屏同步发生在 C++ 连接线程 —— 必须跨语言同步读取。
//  这里在连接线程上 AttachCurrentThread → 调 Java 静态方法 → Detach。
//
//  设计要点（为什么不是 callback 注册）：
//    · net 模块编译进 mcchajian_bridge.dll，host（JvmHost）在 mcchajian_host.exe；
//      让 bridge 反向依赖 host 会引入链接方向问题。JNI 已是 bridge 的既有依赖
//      （native/src/bridge/entity_jni.cpp），直接 JNI_GetCreatedJavaVMs 取虚拟机
//      即可，无需改 main.cpp / jvm_host。
//    · 类/方法 ID 解析一次后缓存（global ref）；JVM 未创建时返回"未就绪"并允许
//      下一次重试（net 监听早于 jvm.start 的极短窗口）。
//    · Java 侧异常：describe 一次 + clear，返回安全默认值（调用方据此**明确拒绝**，
//      不伪造物品）。
//    · 每个连接线程的调用都是 attach/detach 成对（JNI 规范：native 线程退出前必须
//      detach；连接线程生命周期长，但只在放块/切槽/同步这些低频点调用）。
// ---------------------------------------------------------------------------
// JNI_GetCreatedJavaVMs 的动态解析（callable type 来自 decltype：不产生 import）。
using JniGetCreatedJavaVmsFn = decltype(&JNI_GetCreatedJavaVMs);

JniGetCreatedJavaVmsFn resolve_get_created_java_vms() {
#if defined(_WIN32)
    // 宿主已加载 jvm.dll（模块名恒为 jvm.dll，与加载路径无关）。
    const HMODULE jvm_module = ::GetModuleHandleA("jvm.dll");
    if (jvm_module == nullptr) {
        return nullptr;  // JVM 尚未创建（host 还没 LoadLibrary jvm.dll）
    }
    return reinterpret_cast<JniGetCreatedJavaVmsFn>(
        ::GetProcAddress(jvm_module, "JNI_GetCreatedJavaVMs"));
#else
    static const JniGetCreatedJavaVmsFn fn = []() -> JniGetCreatedJavaVmsFn {
        return reinterpret_cast<JniGetCreatedJavaVmsFn>(
            ::dlsym(RTLD_DEFAULT, "JNI_GetCreatedJavaVMs"));
    }();
    return fn;
#endif
}

struct InventoryJni {
    std::mutex init_mutex;
    bool init_tried = false;      // 类/方法解析是否已尝试（失败不再重试，避免刷日志）
    bool available = false;       // 解析成功 = true
    bool vm_missing_logged = false;
    JavaVM* vm = nullptr;
    jclass cls = nullptr;         // global ref
    jmethodID has_inventory = nullptr;
    jmethodID held_state = nullptr;
    jmethodID held_debug = nullptr;
    jmethodID held_slot = nullptr;
    jmethodID set_held_slot = nullptr;
    jmethodID consume = nullptr;
    jmethodID network_item_id = nullptr;
    jmethodID network_item_id_of_state = nullptr;  // (I)I state → 网络 item id（掉落物实体用）
    jmethodID evaluate_block_drop = nullptr;       // (II)[I 破块真实方块战利品表（第 31/34 轮 entity）
    jmethodID break_ticks = nullptr;               // (II)I 真实挖掘耗时 tick（第 48 轮：硬度+工具）
    jmethodID held_loot_context = nullptr;         // (I)I 主手抢夺/smelts_loot 上下文（第 33 轮）
    jmethodID item_count = nullptr;
    // P0/P1 drop：本地槽 DataComponentPatch 字节（(II)[B）。丢物品时随掉落物实体
    // 一起编码（0x61 Set Entity Data 的 ItemStack 组件段），自定义名/附魔不丢。
    jmethodID item_components = nullptr;
    jmethodID place_held_block = nullptr;     // ()J   原子放块事务（解析 state + 扣 1）
    // (IIF)J：entityId + clickedFace + playerYaw —— 按 NMS 导出的放置规则解析
    // state（wall_torch[facing=…]/lever[face=…] 等）；旧重载仍保留给自检/兼容路径。
    jmethodID place_held_block_face = nullptr;
    // A2（R4）：placeHeldBlock(IIFZ)J —— 第 4 参数 instabuild（创造模式不消耗物品）。
    jmethodID place_held_block_face_instabuild = nullptr;
    // 第 49 轮（B3-3）：带目标坐标/点击高度的放块（模组方块放置状态 + 门上半格）。
    jmethodID place_held_block_at = nullptr;       // (IIFZIIIF)J
    jmethodID place_secondary = nullptr;           // ()J 伴随块（门上半格；同线程紧接调用）
    jmethodID mod_neighbor_updates = nullptr;      // (IIIII)[I 模组栅栏/墙/门伴随更新
    jmethodID rollback_held_block = nullptr;  // (II)I 放块失败退还物品
    jmethodID collect_drop = nullptr;
    jmethodID collect_drop_detailed = nullptr;  // (II)J 掉落 + 第一件落位槽
    jmethodID material_name = nullptr;
    jmethodID mod_item_name = nullptr;             // (I)Ljava/lang/String; 运行时模组物品 id→名称
    jmethodID summary = nullptr;
    // 创造模式 Set Creative Mode Slot(0x37)：写该玩家自己的服务端背包。
    jmethodID set_creative_item = nullptr;   // (IIII)I entityId,menuSlot,count,itemId
    // 兼容路径（无 entityId）：写"最近登记"的当前背包（multi-conn 接线前的样子，
    // 与既有 placeHeldBlock()/setHeldSlot() 同语义）。wire-multiconn 落地后走上一项。
    jmethodID set_creative_item_current = nullptr;  // (III)I menuSlot,count,itemId
    jmethodID container_click = nullptr;
    bool container_top_payload_registered = false;
    jmethodID encode_stored_stack = nullptr;
    jmethodID stored_prototype_id = nullptr;
    jmethodID player_potion_payload = nullptr;
    jmethodID set_creative_potion = nullptr;
    jmethodID return_menu_cursor = nullptr;
    jmethodID preview_managed_placement = nullptr;
    jmethodID commit_managed_placement = nullptr;
    std::uint64_t failures = 0;
    bool failure_logged = false;
    bool unknown_item_logged = false;
};

InventoryJni& inventory_jni() {
    static InventoryJni state;
    return state;
}

void inventory_jni_note_exception(JNIEnv* env, const char* what) {
    if (env == nullptr || env->ExceptionCheck() != JNI_TRUE) {
        return;
    }
    InventoryJni& jni = inventory_jni();
    ++jni.failures;
    if (!jni.failure_logged) {
        jni.failure_logged = true;
        log_net("inventory bridge: Java exception in %s -> describe + clear "
                "(subsequent exceptions counted only)", what);
        env->ExceptionDescribe();
    }
    env->ExceptionClear();
}

/** Attach 当前线程（若需要）。成功返回 env 并写 attached。 */
JNIEnv* inventory_attach(InventoryJni& jni, bool& attached) {
    attached = false;
    if (jni.vm == nullptr) {
        return nullptr;
    }
    JNIEnv* env = nullptr;
    const jint rc = jni.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8);
    if (rc == JNI_OK && env != nullptr) {
        return env;
    }
    if (rc != JNI_EDETACHED) {
        return nullptr;
    }
    if (jni.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
        env == nullptr) {
        return nullptr;
    }
    attached = true;
    return env;
}

void inventory_detach(InventoryJni& jni, bool attached) {
    if (attached && jni.vm != nullptr) {
        (void)jni.vm->DetachCurrentThread();
    }
}

namespace container_slots = mc::net::container_slots;
namespace container_tx = mc::net::container_transaction;

struct ManagedPlacement {
    mc_chunk_store* store;
    mc::containers::Position position;
    mc::containers::Revision generation;
    std::uint32_t before;
    std::uint32_t after;
    std::int32_t entity_id;
    std::int32_t face;
    std::int32_t sequence;
    jlong held_preview;
    bool creative;
    std::optional<mc::containers::ChestAction> chest{};
    bool compost = false;
    // 第 147 轮（round 109）：就绪等待计数（最多 40 次）与 commit 重试一次标记。
    int ready_waits = 0;
    bool commit_retried = false;
};

std::mutex managed_placement_mutex;
std::vector<ManagedPlacement> managed_placements;
std::atomic<bool> managed_placement_enabled{false};
std::atomic<bool> managed_break_enabled{false};
std::atomic<bool> managed_placement_queued{false};

bool enqueue_managed_placement(ManagedPlacement request);
thread_local const ManagedPlacement* applying_managed_placement = nullptr;

jboolean JNICALL apply_managed_placement(JNIEnv*, jclass, jlong token) {
    const auto* request = applying_managed_placement;
    if (request == nullptr || token != reinterpret_cast<std::intptr_t>(request)) {
        return JNI_FALSE;
    }
    applying_managed_placement = nullptr;
    try {
        if (request->compost) {
            return mc::compost::insert(request->store, request->position, request->before,
                request->after, request->generation) ? JNI_TRUE : JNI_FALSE;
        }
        const auto status = mc::containers::apply_block(request->store, request->position,
            request->before, request->after, request->generation, nullptr,
            request->chest ? &*request->chest : nullptr);
        if (status != mc::containers::Status::ok) {
            // 第 147 轮（round 109）：apply_block 失败不再无迹可查。
            const auto [px, py, pz] = request->position;
            log_net_hot("managed apply_block rejected: pos=(%d,%d,%d) before=%u after=%u "
                        "status=%d", px, py, pz,
                        static_cast<unsigned>(request->before),
                        static_cast<unsigned>(request->after), static_cast<int>(status));
            return JNI_FALSE;
        }
        return JNI_TRUE;
    } catch (const std::exception& e) {
        log_net_hot("managed placement commit failed: %s", e.what());
        return JNI_FALSE;
    }
}

// 临时菜单不产生方块实体，也不持有成品；槽 1 仅从 input + selected 派生。
struct StonecutterWindow {
    mc::containers::Stack input;
    std::unique_ptr<mc_itemdrop_batch> input_drop;
    int selected = -1;
};

// 锻造结果只存在于本次事务的只读视图里，不能成为会话持有或关窗退还的第四件物品。
struct SmithingWindow {
    std::array<mc::containers::Stack, mc::smithing::kResult> inputs{};
    std::array<std::unique_ptr<mc_itemdrop_batch>, mc::smithing::kResult> drops{};
    std::unique_ptr<mc::smithing::TableWatch> watch;
    const mc_chunk_store* store = nullptr;
    std::uint32_t state = 0;

    bool valid(mc_chunk_store* current, mc::containers::Position p) const noexcept {
        return current && current == store && watch && watch->valid() &&
               mc::net::play_store_read_block(current, p.x, p.y, p.z) == state;
    }
};

// 菜单可跨两个实体，但实体的 NBT 槽号仍是各自的 0..26。所有 Java 源槽、
// 组件身份和线上菜单地址使用同一套平铺索引，直至提交时才切分。
static_assert(container_slots::kMaxTopSlots == 2 * mc::containers::kMaxSlots);
struct StoredWindow {
    mc::containers::Snapshot storage;
    std::optional<mc::containers::Snapshot> second;
    mc::containers::ChestBinding chest;
    container_slots::Snapshot descriptors;
    std::array<std::vector<std::uint8_t>, container_slots::kMaxTopSlots> patches;
    // 非 BE 菜单（附魔台/铁砧等）显式指定规划器菜单类型；inventory = 沿用按 kind/槽数推断。
    container_slots::MenuKind forced_menu = container_slots::MenuKind::inventory;

    int top_count() const { return storage.slot_count + (second ? second->slot_count : 0); }
    const mc::containers::Stack& top(int index) const {
        return index < storage.slot_count ? storage.slots[index]
                                          : second->slots[index - storage.slot_count];
    }
};

// B1b：附魔台窗口（无方块实体；槽 0 物品 / 槽 1 青金石 + 3 个报价）。
struct EnchantingWindow {
    mc::containers::Stack item;
    mc::containers::Stack lapis;
    std::uint64_t seed = 1;
    std::int32_t costs[3] = {0, 0, 0};
    std::int32_t clue[3] = {-1, -1, -1};
    std::int32_t clue_level[3] = {-1, -1, -1};
};

// B1b：铁砧窗口（无方块实体；槽 0 左 / 槽 1 右 / 槽 2 派生结果；cost 由 Java 求值）。
struct AnvilWindow {
    mc::containers::Stack left;
    mc::containers::Stack right;
    mc::containers::Stack result;  // 派生预览（不入库存）
    std::string rename;
    bool has_name = false;
    int cost = -1;
    int consume_right = 0;
    bool only_rename = false;
};

struct InventoryClickRequest {
    int entity_id = 0;
    mc::containers::Stack* cursor = nullptr;
    mc::containers::Stack next_cursor;
    std::unique_ptr<mc_itemdrop_batch> next_cursor_drop;
    StonecutterWindow* cutter = nullptr;
    SmithingWindow* smithing = nullptr;
    EnchantingWindow* enchanting = nullptr;
    AnvilWindow* anvil = nullptr;
    std::array<std::unique_ptr<mc_itemdrop_batch>, mc::smithing::kResult> next_smithing_drops{};
    std::unique_ptr<mc_itemdrop_batch> next_input_drop;
    std::unique_ptr<mc_itemdrop_batch> overflow_drop;
    const StoredWindow* view = nullptr;
    const mc_chunk_store* store = nullptr;
    mc::containers::Position position{};
    std::optional<std::array<mc::containers::SlotEdit, container_slots::kMaxTopSlots>> slot_edits;
    std::size_t slot_edit_count = 0;
    container_slots::Snapshot snapshot;
    container_slots::Click click;
    container_tx::Options options;
    container_tx::PreparedClick prepared;
    bool ready = false;
    bool committed = false;
    bool commit_storage = true;  // false for transient crafting windows (no block entity)
};

thread_local InventoryClickRequest* active_inventory_click = nullptr;

InventoryClickRequest* current_inventory_click(jlong token) noexcept {
    auto* request = active_inventory_click;
    return token != 0 && token == reinterpret_cast<std::intptr_t>(request) ? request : nullptr;
}

bool reserve_menu_drops(InventoryClickRequest& request);

// 仅在 InventoryBridge.containerClick 的同步回调内读取原槽。沿用现有 Java 磁盘编解码器，
// 不能从客户端预测或归一化后的线缆组件重建装备；不支持无损往返的补丁拒绝整次事务。
jbyteArray smithing_player_payload(JNIEnv* env, jint entity, jint slot) {
    if (env->PushLocalFrame(8) < 0) return nullptr;
    const auto encode = [&]() -> jobject {
        const auto bridge = inventory_jni().cls;
        const auto lookup = env->GetStaticMethodID(bridge, "inventoryOf",
                "(I)Lcom/mcchajian/rt/inventory/PlayerInventoryImpl;");
        if (!lookup) return nullptr;
        const auto inventory = env->CallStaticObjectMethod(bridge, lookup, entity);
        if (env->ExceptionCheck() || !inventory) return nullptr;
        const auto thread = env->FindClass("java/lang/Thread");
        if (!thread) return nullptr;
        const auto held = env->GetStaticMethodID(thread, "holdsLock", "(Ljava/lang/Object;)Z");
        if (!held || env->CallStaticBooleanMethod(thread, held, inventory) != JNI_TRUE ||
            env->ExceptionCheck()) return nullptr;
        const auto cls = env->GetObjectClass(inventory);
        if (!cls) return nullptr;
        const auto reliable = env->GetMethodID(cls, "isContainerItemReliable", "(I)Z");
        if (!reliable || env->CallBooleanMethod(inventory, reliable, slot) != JNI_TRUE ||
            env->ExceptionCheck()) return nullptr;
        const auto get = env->GetMethodID(cls, "internalItem", "(I)Lorg/bukkit/inventory/ItemStack;");
        if (!get) return nullptr;
        const auto stack = env->CallObjectMethod(inventory, get, slot);
        if (env->ExceptionCheck() || !stack) return nullptr;
        const auto codec = env->FindClass("com/mcchajian/rt/inventory/ContainerStackCodec");
        if (!codec) return nullptr;
        const auto disk = env->GetStaticMethodID(codec, "encodeDiskStack", "(Lorg/bukkit/inventory/ItemStack;)[B");
        if (!disk) return nullptr;
        return env->CallStaticObjectMethod(codec, disk, stack);
    };
    const auto payload = encode();
    return static_cast<jbyteArray>(env->PopLocalFrame(env->ExceptionCheck() ? nullptr : payload));
}

std::string inventory_mod_item_name(int runtime_id);

bool prepare_stored_slot_edits(JNIEnv* env, InventoryClickRequest& request) {
    auto& slot_edits = request.slot_edits.emplace();
    const auto& plan = request.prepared.transaction;
    auto& jni = inventory_jni();
    // Resolve *before* the BE compare-and-swap. The Java inventory is still locked and
    // the old cursor and top stacks remain immutable even for a two-way SWAP.
    const auto resolve = [&](const container_slots::Change& change, mc::containers::Stack& target) {
        if (change.after.empty()) return true;
        const auto source = change.after_source;
        if (source.owner == container_slots::Owner::top) {
            if (!request.view || source.index < 0 || source.index >= request.view->top_count()) return false;
            target = request.view->top(source.index);
        } else if (source.owner == container_slots::Owner::cursor && request.cursor) {
            target = *request.cursor;
        } else if (source.owner == container_slots::Owner::player) {
            const char* name = furnace_item_name_by_id(change.after.item_id);
            if (name != nullptr) {
                target.id = name;
            } else {
                // 第 51 轮：运行时模组物品（id 不在原版 furnace 表）→ 经 Java 反查完整 id。
                target.id = inventory_mod_item_name(change.after.item_id);
                if (target.id.empty()) return false;
            }
            if (change.after.components != container_slots::Components::prototype) {
                jbyteArray bytes = nullptr;
                if ((request.smithing && request.options.smithing_payloads) || request.enchanting ||
                    request.anvil) {
                    bytes = smithing_player_payload(env, request.entity_id, source.index);
                } else if (request.options.allow_potion_payloads && jni.player_potion_payload) {
                    bytes = static_cast<jbyteArray>(env->CallStaticObjectMethod(jni.cls,
                        jni.player_potion_payload, request.entity_id, source.index, change.after.item_id));
                }
                if (env->ExceptionCheck() || !bytes) return false;
                const auto size = env->GetArrayLength(bytes);
                if (size <= 0 || size > 2 * 1024 * 1024) { env->DeleteLocalRef(bytes); return false; }
                target.payload.resize(static_cast<std::size_t>(size));
                env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(target.payload.data()));
                env->DeleteLocalRef(bytes);
                if (env->ExceptionCheck()) return false;
            }
        } else {
            return false;
        }
        target.count = change.after.count;
        return !target.id.empty();
    };
    if (request.cursor && !resolve(plan.cursor, request.next_cursor)) return false;
    for (std::size_t i = 0; i < plan.change_count; ++i) {
        const auto& change = plan.changes[i];
        if (change.address.owner != container_slots::Owner::top) continue;
        auto& edit = slot_edits[request.slot_edit_count++];
        edit.slot = change.address.index;
        if (!resolve(change, edit.after)) return false;
    }
    return true;
}

jboolean JNICALL prepare_inventory_click(JNIEnv* env, jclass, jlong token, jint selected,
                                         jint limit, jintArray descriptors, jintArray edits) {
    auto* request = current_inventory_click(token);
    if (request == nullptr || request->ready || descriptors == nullptr || edits == nullptr ||
        env->GetArrayLength(descriptors) != container_tx::kDescriptorInts ||
        env->GetArrayLength(edits) != container_tx::kEditInts) {
        return JNI_FALSE;
    }
    std::array<jint, container_tx::kDescriptorInts> java_input;
    env->GetIntArrayRegion(descriptors, 0, static_cast<jsize>(java_input.size()), java_input.data());
    if (env->ExceptionCheck()) {
        return JNI_FALSE;
    }
    // On Windows JNI defines jint as long, distinct from std::int32_t (int).
    std::array<std::int32_t, container_tx::kDescriptorInts> input;
    std::copy(java_input.begin(), java_input.end(), input.begin());
    if (!container_tx::prepare_click(request->snapshot, request->click, selected, limit,
                                     input, request->options, request->prepared)) {
        return JNI_FALSE;
    }
    try {
        if (!prepare_stored_slot_edits(env, *request) || !reserve_menu_drops(*request)) return JNI_FALSE;
    } catch (const std::exception& e) {
        log_net_hot("container slot preparation failed: %s", e.what());
        return JNI_FALSE;
    }
    std::array<jint, container_tx::kEditInts> java_output;
    const auto& edits_after = request->prepared.edits;
    std::copy(edits_after.begin(), edits_after.end(), java_output.begin());
    env->SetIntArrayRegion(edits, 0, static_cast<jsize>(java_output.size()), java_output.data());
    request->ready = !env->ExceptionCheck();
    return request->ready ? JNI_TRUE : JNI_FALSE;
}

jbyteArray JNICALL read_inventory_click_top_payload(JNIEnv* env, jclass, jlong token,
                                                       jint source_slot, jint item_id, jint identity) {
    const auto* request = current_inventory_click(token);
    if (request == nullptr || !request->ready || request->committed || request->view == nullptr ||
        source_slot < -1 || source_slot >= request->view->top_count() ||
        (source_slot == -1 && !request->cursor)) return nullptr;
    const auto& descriptor = source_slot == -1 ? request->snapshot.cursor : request->snapshot.top[source_slot];
    if (descriptor.item_id != item_id || descriptor.count <= 0 || identity <= 0 ||
        descriptor.component_identity != static_cast<std::uint64_t>(identity)) return nullptr;
    const auto& payload = source_slot == -1 ? request->cursor->payload : request->view->top(source_slot).payload;
    if (payload.empty() || payload.size() > 2 * 1024 * 1024) return nullptr;
    const auto size = static_cast<jsize>(payload.size());
    const auto result = env->NewByteArray(size);
    if (result != nullptr) {
        env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte*>(payload.data()));
    }
    return result;
}

jboolean JNICALL commit_inventory_click(JNIEnv*, jclass, jlong token) {
    auto* request = current_inventory_click(token);
    if (request == nullptr || !request->ready || request->committed) {
        return JNI_FALSE;
    }
    if (request->smithing) {
        // 在 Java 发布背包前复查工作台，只移动已预留回退掉落的三个真实输入。
        auto& table = *request->smithing;
        if (!table.valid(mc_store_current(), request->position)) return JNI_FALSE;
        for (std::size_t i = 0; i < request->slot_edit_count; ++i) {
            auto& edit = (*request->slot_edits)[i];
            if (edit.slot == mc::smithing::kResult) continue;
            table.inputs[edit.slot] = std::move(edit.after);
            table.drops[edit.slot] = std::move(request->next_smithing_drops[edit.slot]);
        }
    } else if (request->enchanting) {
        // B1b：附魔台无方块实体；提交前把规划后的两个容器槽（物品/青金石）写回窗口状态。
        auto& win = *request->enchanting;
        for (std::size_t i = 0; i < request->slot_edit_count; ++i) {
            auto& edit = (*request->slot_edits)[i];
            if (edit.slot == 0) win.item = std::move(edit.after);
            else if (edit.slot == 1) win.lapis = std::move(edit.after);
        }
    } else if (request->anvil) {
        // B1b：铁砧无方块实体；只写回左/右输入槽，结果槽是派生预览。
        auto& win = *request->anvil;
        for (std::size_t i = 0; i < request->slot_edit_count; ++i) {
            auto& edit = (*request->slot_edits)[i];
            if (edit.slot == 0) win.left = std::move(edit.after);
            else if (edit.slot == 1) win.right = std::move(edit.after);
        }
    } else if (request->cutter) {
        // Java 已校验全部目标槽，且仍持有背包锁。只移动预先准备好的输入和掉落实体，
        // 不在提交之后分配槽位或再扣料；预览本身永远不与背包一同退还。
        auto& cutter = *request->cutter;
        for (std::size_t i = 0; i < request->slot_edit_count; ++i) {
            auto& edit = (*request->slot_edits)[i];
            if (edit.slot != 0) continue;
            if (edit.after.id != cutter.input.id) cutter.selected = -1;
            cutter.input = std::move(edit.after);
            cutter.input_drop = std::move(request->next_input_drop);
        }
        if (request->overflow_drop) request->overflow_drop->publish();
    } else if (request->view && request->commit_storage) {
        const auto& chest = request->view->chest;
        try {
            const auto edits = std::span(*request->slot_edits).first(request->slot_edit_count);
            const auto status = chest.layout.kind != mc::containers::Kind::none
                ? mc::containers::commit_chest(request->store, chest, edits)
                : request->view->storage.kind == mc::containers::Kind::hopper
                ? mc::containers::commit_hopper_menu(request->store, request->position,
                                                     request->view->storage, edits)
                : mc::containers::commit(request->store, request->position,
                                         request->view->storage.revision, edits);
            if (status != mc::containers::Status::ok) return JNI_FALSE;
        } catch (const std::exception& e) {
            log_net_hot("container click commit failed: %s", e.what());
            return JNI_FALSE;
        }
        // Redstone comparator readout: container content changed -> notify adjacent
        // comparators (vanilla Level.updateNeighbourForOutputSignal).  This runs on the
        // connection thread; queue for the tick thread's pump.
        mc_redstone_queue_container_change(request->position.x, request->position.y,
                                           request->position.z);
        if (chest.layout.second) {
            const auto& other = request->position == chest.layout.first ? *chest.layout.second : chest.layout.first;
            mc_redstone_queue_container_change(other.x, other.y, other.z);
        }
    }
    request->committed = true;
    return JNI_TRUE;
}

/** 解析 InventoryBridge 类与静态方法（成功后 available=true 并缓存 global ref）。 */
bool inventory_jni_ensure() {
    InventoryJni& jni = inventory_jni();
    std::lock_guard<std::mutex> guard(jni.init_mutex);
    if (jni.available) {
        return true;
    }
    if (jni.init_tried) {
        return false;
    }
    const JniGetCreatedJavaVmsFn get_created_vms = resolve_get_created_java_vms();
    JavaVM* vm = nullptr;
    jsize vm_count = 0;
    if (get_created_vms == nullptr ||
        get_created_vms(&vm, 1, &vm_count) != JNI_OK || vm_count < 1 ||
        vm == nullptr) {
        // JVM 尚未创建：不置 init_tried，下一次包处理时重试（仅记一次日志）。
        if (!jni.vm_missing_logged) {
            jni.vm_missing_logged = true;
            log_net("inventory bridge: JVM not created yet (will retry per packet)");
        }
        return false;
    }
    jni.vm = vm;
    jni.init_tried = true;  // 从这里起失败也不再重试（类/方法签名是编译期常量）

    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        log_net("inventory bridge: AttachCurrentThread failed; placement will be rejected");
        return false;
    }
    jclass local = env->FindClass("com/mcchajian/rt/inventory/InventoryBridge");
    if (local == nullptr) {
        inventory_jni_note_exception(env, "FindClass(InventoryBridge)");
        log_net("inventory bridge: class com.mcchajian.rt.inventory.InventoryBridge NOT "
                "found on classpath; placement will be rejected (no fabricated items)");
        inventory_detach(jni, attached);
        return false;
    }
    jni.cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (jni.cls == nullptr) {
        inventory_jni_note_exception(env, "NewGlobalRef(InventoryBridge)");
        inventory_detach(jni, attached);
        return false;
    }
    struct MethodSpec {
        const char* name;
        const char* signature;
        jmethodID* slot;
    };
    // L-P2-04：**带 entity_id 的重载优先绑定**（Java 侧每连接一个独立背包实例，
    // InventoryBridge.inventoryOf(entityId) 路由）。不带 entity_id 的旧重载仍留在
    // Java 侧（自检/兼容用），但网络层不再调用：否则多连接会全部落到"最近登记"的
    // 那个背包 —— A 放块扣 B 的物品、A 的破块掉进 B 背包。
    const MethodSpec specs[] = {
        {"hasInventory", "(I)I", &jni.has_inventory},
        {"heldItemBlockState", "(I)I", &jni.held_state},
        {"heldItemDebug", "(I)Ljava/lang/String;", &jni.held_debug},
        {"heldSlot", "(I)I", &jni.held_slot},
        {"setHeldSlot", "(II)I", &jni.set_held_slot},
        {"consumeHeldItem", "(II)I", &jni.consume},
        {"networkItemId", "(II)I", &jni.network_item_id},
        {"networkItemIdOfState", "(I)I", &jni.network_item_id_of_state},
        {"evaluateBlockDrop", "(II)[I", &jni.evaluate_block_drop},
        {"breakTicks", "(II)I", &jni.break_ticks},
        {"heldLootContext", "(I)I", &jni.held_loot_context},
        {"itemCount", "(II)I", &jni.item_count},
        {"itemComponents", "(II)[B", &jni.item_components},
        {"placeHeldBlock", "(I)J", &jni.place_held_block},
        {"placeHeldBlock", "(IIF)J", &jni.place_held_block_face},
        {"placeHeldBlock", "(IIFZ)J", &jni.place_held_block_face_instabuild},
        {"placeHeldBlock", "(IIFZIIIF)J", &jni.place_held_block_at},
        {"placeSecondary", "()J", &jni.place_secondary},
        {"modNeighborUpdates", "(IIIII)[I", &jni.mod_neighbor_updates},
        {"rollbackHeldBlock", "(III)I", &jni.rollback_held_block},
        {"collectBlockDrop", "(III)I", &jni.collect_drop},
        {"collectBlockDropDetailed", "(III)J", &jni.collect_drop_detailed},
        {"materialNameOfState", "(I)Ljava/lang/String;", &jni.material_name},
        {"modItemName", "(I)Ljava/lang/String;", &jni.mod_item_name},
        {"inventorySummary", "(I)Ljava/lang/String;", &jni.summary},
        {"setCreativeItem", "(IIII)I", &jni.set_creative_item},
        {"setCreativeItem", "(III)I", &jni.set_creative_item_current},
    };
    for (const MethodSpec& spec : specs) {
        *spec.slot = env->GetStaticMethodID(jni.cls, spec.name, spec.signature);
        if (*spec.slot == nullptr) {
            log_net("inventory bridge: method %s%s NOT found; placement will be rejected",
                    spec.name, spec.signature);
            inventory_jni_note_exception(env, spec.name);
            inventory_detach(jni, attached);
            return false;
        }
    }
    // Keep the existing inventory APIs available with older external classpaths.
    jni.container_click = env->GetStaticMethodID(jni.cls, "containerClick", "(IJ)Z");
    if (jni.container_click == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
    } else {
        JNINativeMethod callbacks[] = {
            {const_cast<char*>("prepareContainerClick"), const_cast<char*>("(JII[I[I)Z"),
             reinterpret_cast<void*>(&prepare_inventory_click)},
            {const_cast<char*>("commitContainerClick"), const_cast<char*>("(J)Z"),
             reinterpret_cast<void*>(&commit_inventory_click)},
        };
        if (env->RegisterNatives(jni.cls, callbacks, 2) != JNI_OK) {
            inventory_jni_note_exception(env, "RegisterNatives(containerClick)");
            jni.container_click = nullptr;
        } else if (env->GetStaticMethodID(jni.cls, "readContainerTopPayload", "(JIII)[B")) {
            JNINativeMethod payload_callback{
                const_cast<char*>("readContainerTopPayload"), const_cast<char*>("(JIII)[B"),
                reinterpret_cast<void*>(&read_inventory_click_top_payload),
            };
            if (env->RegisterNatives(jni.cls, &payload_callback, 1) != JNI_OK) {
                inventory_jni_note_exception(env, "RegisterNatives(readContainerTopPayload)");
                jni.container_click = nullptr;
            } else {
                jni.container_top_payload_registered = true;
            }
        } else if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    }
    const jmethodID preview = env->GetStaticMethodID(jni.cls, "previewManagedPlacement", "(IIF)J");
    if (env->ExceptionCheck()) env->ExceptionClear();
    const jmethodID commit = env->GetStaticMethodID(jni.cls, "commitManagedPlacement", "(IJZJ)Z");
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (preview && commit) {
        JNINativeMethod native{const_cast<char*>("applyManagedPlacement"),
                               const_cast<char*>("(J)Z"),
                               reinterpret_cast<void*>(&apply_managed_placement)};
        if (env->RegisterNatives(jni.cls, &native, 1) == JNI_OK) {
            jni.preview_managed_placement = preview;
            jni.commit_managed_placement = commit;
        } else {
            inventory_jni_note_exception(env, "RegisterNatives(managed placement)");
        }
    }
    jni.encode_stored_stack = env->GetStaticMethodID(jni.cls, "encodeStoredStack",
        "(Ljava/lang/String;I[B)[B");
    if (env->ExceptionCheck()) env->ExceptionClear();
    jni.player_potion_payload = env->GetStaticMethodID(jni.cls, "playerPotionPayload", "(III)[B");
    if (env->ExceptionCheck()) env->ExceptionClear();
    jni.set_creative_potion = env->GetStaticMethodID(jni.cls, "setCreativePotion", "(IIII)I");
    if (env->ExceptionCheck()) env->ExceptionClear();
    jni.return_menu_cursor = env->GetStaticMethodID(jni.cls, "returnMenuCursor", "(ILjava/lang/String;I[B)Z");
    if (env->ExceptionCheck()) env->ExceptionClear();
    jni.stored_prototype_id = env->GetStaticMethodID(jni.cls, "storedPrototypeId",
        "(I)Ljava/lang/String;");
    if (env->ExceptionCheck()) env->ExceptionClear();
    jni.available = true;
    log_net("inventory bridge ready: class=com.mcchajian.rt.inventory.InventoryBridge "
            "(%d static methods cached)",
            static_cast<int>(sizeof(specs) / sizeof(specs[0])));
    inventory_detach(jni, attached);
    return true;
}

// ---- 低层调用助手（attach/detach 在每次调用内成对；低频路径，成本可忽略） ----
//
// L-P2-04：这里所有 int 返回值助手都以 entity_id 为**第一个参数**（Java 侧方法名
// 与不带 entity_id 的旧重载同名、签名多一个 I）。
jint inventory_call0(jmethodID method, jint entity, const char* what, jint fallback) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || method == nullptr) {
        return fallback;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return fallback;
    }
    jint value = env->CallStaticIntMethod(jni.cls, method, entity);
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, what);
        value = fallback;
    }
    inventory_detach(jni, attached);
    return value;
}

jint inventory_call1(jmethodID method, jint arg, const char* what, jint fallback) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || method == nullptr) {
        return fallback;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return fallback;
    }
    jint value = env->CallStaticIntMethod(jni.cls, method, arg);
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, what);
        value = fallback;
    }
    inventory_detach(jni, attached);
    return value;
}

jint inventory_call2(jmethodID method, jint arg0, jint arg1, const char* what,
                     jint fallback) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || method == nullptr) {
        return fallback;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return fallback;
    }
    jint value = env->CallStaticIntMethod(jni.cls, method, arg0, arg1);
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, what);
        value = fallback;
    }
    inventory_detach(jni, attached);
    return value;
}

jint inventory_call4(jmethodID method, jint arg0, jint arg1, jint arg2, jint arg3,
                     const char* what, jint fallback) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || method == nullptr) {
        return fallback;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return fallback;
    }
    jint value = env->CallStaticIntMethod(jni.cls, method, arg0, arg1, arg2, arg3);
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, what);
        value = fallback;
    }
    inventory_detach(jni, attached);
    return value;
}

/** {@code (I)J}：entity_id 单参 → long（placeHeldBlock(I)J）。 */
jlong inventory_call1_long(jmethodID method, jint entity, const char* what,
                           jlong fallback) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || method == nullptr) {
        return fallback;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return fallback;
    }
    jlong value = env->CallStaticLongMethod(jni.cls, method, entity);
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, what);
        value = fallback;
    }
    inventory_detach(jni, attached);
    return value;
}

/**
 * {@code (IIF)J}：entity_id + clickedFace + playerYaw → long
 * （{@code placeHeldBlock(int,int,float)}：按 NMS 放置规则解析 face/yaw → state）。
 *
 * <p>clickedFace = {@code Direction.get3DDataValue()}（0..5），playerYaw = 玩家 yaw
 * （MC 约定 0=南 90=西 180=北 270=东）。Java 侧再用 {@code yawBucket()} 分桶。
 */
jlong inventory_call_face_yaw_long(jmethodID method, jint entity, jint clicked_face,
                                   jfloat player_yaw, const char* what, jlong fallback) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || method == nullptr) {
        return fallback;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return fallback;
    }
    jlong value = env->CallStaticLongMethod(jni.cls, method, entity, clicked_face,
                                            player_yaw);
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, what);
        value = fallback;
    }
    inventory_detach(jni, attached);
    return value;
}

/**
 * {@code (IIFZ)J}：entity_id + clickedFace + playerYaw + instabuild → long
 * （A2：{@code placeHeldBlock(int,int,float,boolean)} —— 创造模式不扣物品）。
 */
jlong inventory_call_face_yaw_instabuild_long(jmethodID method, jint entity,
                                              jint clicked_face, jfloat player_yaw,
                                              jboolean instabuild, const char* what,
                                              jlong fallback) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || method == nullptr) {
        return fallback;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return fallback;
    }
    jlong value = env->CallStaticLongMethod(jni.cls, method, entity, clicked_face,
                                            player_yaw, instabuild);
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, what);
        value = fallback;
    }
    inventory_detach(jni, attached);
    return value;
}

/** {@code (III)J}：entity_id + 两参 → long（collectBlockDropDetailed(III)J）。 */
jlong inventory_call3_long(jmethodID method, jint arg0, jint arg1, jint arg2,
                           const char* what, jlong fallback) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || method == nullptr) {
        return fallback;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return fallback;
    }
    jlong value = env->CallStaticLongMethod(jni.cls, method, arg0, arg1, arg2);
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, what);
        value = fallback;
    }
    inventory_detach(jni, attached);
    return value;
}

/** {@code (III)I}：entity_id + 两参 → int（rollbackHeldBlock(III)I / collectBlockDrop(III)I）。 */
jint inventory_call3(jmethodID method, jint arg0, jint arg1, jint arg2, const char* what,
                     jint fallback) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || method == nullptr) {
        return fallback;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return fallback;
    }
    jint value = env->CallStaticIntMethod(jni.cls, method, arg0, arg1, arg2);
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, what);
        value = fallback;
    }
    inventory_detach(jni, attached);
    return value;
}

std::string inventory_call_string1(jmethodID method, jint arg, const char* what) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || method == nullptr) {
        return std::string();
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return std::string();
    }
    std::string text;
    jstring result =
        static_cast<jstring>(env->CallStaticObjectMethod(jni.cls, method, arg));
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, what);
    } else if (result != nullptr) {
        const char* chars = env->GetStringUTFChars(result, nullptr);
        if (chars != nullptr) {
            text.assign(chars);
            env->ReleaseStringUTFChars(result, chars);
        } else {
            inventory_jni_note_exception(env, what);
        }
        env->DeleteLocalRef(result);
    }
    inventory_detach(jni, attached);
    return text;
}

// ---- 面向 PLAY 逻辑的高层封装 ----
//
// L-P2-04：**每连接背包路由键**。accept 模型是「每连接一个线程」，所以
// thread_local 天然就是连接身份：连接线程在进入 PLAY 时写入本连接
// PlaySlot::entity_id，之后所有 inventory_* 助手把它作为 entity_id 传给 Java
// 重载（InventoryBridge.inventoryOf(entityId)），不同连接互不串台。
//
// 非连接线程（宿主 tick 线程的掉落物拾取/背包整包同步）用
// InventoryEntityScope 显式指定本次操作属于哪个玩家 —— 不允许"默认实例"兜底
// （那会把 A 的背包内容发给 B）。
thread_local std::int32_t t_inventory_entity_id = 0;

/** 作用域内把背包路由键临时设为 entity_id（构造/析构严格成对，异常安全）。 */
struct InventoryEntityScope {
    std::int32_t previous;
    explicit InventoryEntityScope(std::int32_t entity_id) : previous(t_inventory_entity_id) {
        t_inventory_entity_id = (entity_id > 0) ? entity_id : previous;
    }
    ~InventoryEntityScope() {
        t_inventory_entity_id = previous;
    }
    InventoryEntityScope(const InventoryEntityScope&) = delete;
    InventoryEntityScope& operator=(const InventoryEntityScope&) = delete;
};

bool inventory_bridge_ready() {
    return inventory_jni_ensure();
}

/** 主手物品日志文本（ASCII；包含拒绝原因）。 */
std::string inventory_held_item_debug() {
    return inventory_call_string1(inventory_jni().held_debug, t_inventory_entity_id,
                                  "heldItemDebug");
}

int inventory_held_slot() {
    return static_cast<int>(inventory_call0(inventory_jni().held_slot,
                                            t_inventory_entity_id, "heldSlot", -1));
}

/**
 * 主手物品的方块 default state（{@code InventoryBridge.heldItemBlockState(I)I}）。
 *
 * <p>0 = 主手不是方块 / 背包未登记 / 注册表未挂载。放置目标「可替换」判定需要它做
 * 「主手物品方块 == 目标方块」的同类合并判断（slab/snow/candle 等），
 * 见 {@code play_place_target_replaceable()}（native/src/net/play_state.cpp）。
 */
int inventory_held_item_block_state() {
    return static_cast<int>(inventory_call0(inventory_jni().held_state,
                                            t_inventory_entity_id,
                                            "heldItemBlockState", 0));
}

int inventory_set_held_slot(int slot) {
    return static_cast<int>(inventory_call2(inventory_jni().set_held_slot,
                                            t_inventory_entity_id, slot, "setHeldSlot", 0));
}

/**
 * 创造模式 Set Creative Mode Slot(0x37)：把客户端选中的物品写进该玩家的服务端背包。
 *
 * <p>返回码与 Java {@code InventoryBridge.CREATIVE_SET_*} 一致：
 * 1=已写入 2=已清空 -1=该玩家背包未登记 -2=菜单槽非法 -3=itemId 未知
 * -4=count 超过 maxStackSize；-9=JNI 桥不可用（本函数兜底）。
 * 调用方据此写"applied / REJECTED(原因)"日志，绝不伪造成功。
 */
int inventory_set_creative_item(int entity_id, int menu_slot, int count, int item_id) {
    return static_cast<int>(inventory_call4(
        inventory_jni().set_creative_item, entity_id, menu_slot, count, item_id,
        "setCreativeItem", -9));
}

/**
 * 兼容路径：entityId 背包未登记时（multi-conn 接线前）写"最近登记"的当前背包。
 * 与既有 {@code placeHeldBlock()}/{@code setHeldSlot(int)} 的无参重载同语义；
 * 调用方必须先在日志里写明"entity inventory not registered -> using current()
 * compat path"（不静默降级）。wire-multiconn 接线后 entityId 路径命中，不再走这里。
 */
int inventory_set_creative_item_current(int menu_slot, int count, int item_id) {
    return static_cast<int>(inventory_call3(
        inventory_jni().set_creative_item_current, menu_slot, count, item_id,
        "setCreativeItem(current)", -9));
}

int inventory_network_item_id(int slot) {
    return static_cast<int>(inventory_call2(inventory_jni().network_item_id,
                                            t_inventory_entity_id, slot,
                                            "networkItemId", -2));
}

int inventory_item_count(int slot) {
    return static_cast<int>(inventory_call2(inventory_jni().item_count,
                                            t_inventory_entity_id, slot, "itemCount",
                                            -1));
}

/**
 * 读该玩家某**本地槽**（0..40）的 DataComponentPatch 字节（协议 774 真实线缆格式：
 * VarInt(added)+组件+VarInt(removed)，无组件 = {0,0}）。
 *
 * <p>用途（P0/P1 drop）：Q 丢物品生成 item entity 时，ItemStack 的组件段必须是**真实
 * 补丁**，否则自定义名/附魔会在掉落物上消失（拾取回来变普通物品 = 静默数据丢失）。
 *
 * @param entity_id  网络玩家实体 id（≠ thread_local；显式路由，多连接不串台）
 * @param local_slot 本地背包槽 0..40
 * @param out        输出：补丁字节本体（空 = Java 返回 null/槽无效，调用方按"无组件"处理）
 * @param max_bytes  硬上限（= ITEMDROP 侧车 nbt stride 1024）；超过 → 返回 -2（**绝不截断**）
 * @return 0 = 读取成功（out 有效）；-1 = 背包桥/JNI 不可用；-2 = 补丁超过 max_bytes
 */
int inventory_item_components(int entity_id, int local_slot,
                              std::vector<std::uint8_t>& out, std::size_t max_bytes) {
    out.clear();
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || jni.item_components == nullptr) {
        return -1;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return -1;
    }
    jbyteArray patch = static_cast<jbyteArray>(env->CallStaticObjectMethod(
        jni.cls, jni.item_components, static_cast<jint>(entity_id),
        static_cast<jint>(local_slot)));
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, "itemComponents");
        inventory_detach(jni, attached);
        return -1;
    }
    int rc = 0;
    if (patch != nullptr) {
        const jsize len = env->GetArrayLength(patch);
        if (len > 0) {
            if (static_cast<std::size_t>(len) > max_bytes) {
                rc = -2;  // 超长：调用方必须明确拒绝（不截断 = 不丢组件）
            } else {
                out.resize(static_cast<std::size_t>(len));
                env->GetByteArrayRegion(patch, 0, len,
                                        reinterpret_cast<jbyte*>(out.data()));
            }
        }
        env->DeleteLocalRef(patch);
    }
    inventory_detach(jni, attached);
    return rc;
}

std::string inventory_mod_item_name(int runtime_id) {
    return inventory_call_string1(inventory_jni().mod_item_name, runtime_id,
                                  "modItemName");
}

std::string inventory_material_name(int block_state) {
    return inventory_call_string1(inventory_jni().material_name, block_state,
                                  "materialNameOfState");
}

/**
 * 方块 state → 网络 item registry id（掉落物实体 Add Entity / Set Entity Data 用）。
 * -1 = 该 state 无对应物品（air/注册表未挂载）；调用方据此**明确不生成**掉落物。
 */
int inventory_network_item_id_of_state(int block_state) {
    return static_cast<int>(inventory_call1(
        inventory_jni().network_item_id_of_state, block_state,
        "networkItemIdOfState", -1));
}

/** 主手击杀上下文（第 33 轮）：低 8 位 = 抢夺等级，0x100 = smelts_loot（火焰附加）。 */
int inventory_held_loot_context(int entity_id) {
    return static_cast<int>(inventory_call1(
        inventory_jni().held_loot_context, entity_id, "heldLootContext", 0));
}

/**
 * 生存破块真实方块战利品表（第 31 轮）：state → Java LootTables 求值 → 交替 {itemId,count}。
 * 返回对数（>=0；0 = 表真实求值为无掉落）；-1 = 无方块 id / 无表 / 表含不支持字段 / 通道不可用
 * → 调用方回退旧的"方块自身物品"掉落路径（不静默丢掉落）。
 */
int inventory_block_drop_stacks(int block_state, int actor_entity_id, int* out_ids,
                                int* out_counts, int max_pairs) {
    InventoryJni& jni = inventory_jni();
    if (max_pairs <= 0 || out_ids == nullptr || out_counts == nullptr) {
        return -1;
    }
    if (!inventory_jni_ensure() || jni.evaluate_block_drop == nullptr) {
        return -1;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return -1;
    }
    jintArray arr = static_cast<jintArray>(env->CallStaticObjectMethod(
        jni.cls, jni.evaluate_block_drop, static_cast<jint>(block_state),
        static_cast<jint>(actor_entity_id)));
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, "evaluateBlockDrop");
        env->ExceptionClear();
        inventory_detach(jni, attached);
        return -1;
    }
    int pairs = -1;
    if (arr != nullptr) {
        const jsize n = env->GetArrayLength(arr);
        if (n >= 0 && (n % 2) == 0) {
            std::vector<jint> buf(static_cast<std::size_t>(n > 0 ? n : 1));
            if (n > 0) {
                env->GetIntArrayRegion(arr, 0, n, buf.data());
            }
            if (env->ExceptionCheck() == JNI_TRUE) {
                inventory_jni_note_exception(env, "evaluateBlockDrop.region");
                env->ExceptionClear();
            } else {
                pairs = 0;
                for (jsize i = 0; i + 1 < n && pairs < max_pairs; i += 2) {
                    out_ids[pairs] = static_cast<int>(buf[i]);
                    out_counts[pairs] = static_cast<int>(buf[i + 1]);
                    ++pairs;
                }
            }
        }
        env->DeleteLocalRef(arr);
    }
    inventory_detach(jni, attached);
    return pairs;
}

/**
 * 第 48 轮（B3-2）：主手挖掘该方块的真实预期耗时（tick）。
 * 返回 >=0：预期 tick（0 = 瞬间破坏）；-1 = 不可破坏（hardness < 0）；
 * -2 = 未知/通道不可用（调用方回退旧 1.8 s 动画近似）。
 */
int inventory_block_break_ticks(int block_state, int actor_entity_id) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || jni.break_ticks == nullptr) {
        return -2;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return -2;
    }
    const jint ticks = env->CallStaticIntMethod(
        jni.cls, jni.break_ticks, static_cast<jint>(block_state),
        static_cast<jint>(actor_entity_id));
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, "breakTicks");
        env->ExceptionClear();
        inventory_detach(jni, attached);
        return -2;
    }
    inventory_detach(jni, attached);
    return static_cast<int>(ticks);
}

/**
 * 破块掉落（带落位槽）：返回打包值低 16 位=实际放入数量、16..22 位=第一件落位槽。
 * -1 = state 无对应物品；-2 = 背包/注册表未就绪；0 = 未放入（背包满）。
 */
long long inventory_collect_block_drop_detailed(int block_state, int amount) {
    return inventory_call3_long(inventory_jni().collect_drop_detailed,
                                t_inventory_entity_id, block_state, amount,
                                "collectBlockDropDetailed", -2LL);
}

/**
 * 性能优化：PLAY 连接线程 **attach 一次**（进入 PLAY 时调用），之后所有 JNI 调用
 * 的 {@code GetEnv} 走快路径，不再每次 AttachCurrentThread/DetachCurrentThread。
 * 连接结束时由 {@link inventory_thread_detach()} 成对 detach。
 */
void inventory_thread_attach() {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure()) {
        return;  // JVM 未就绪：后续每条调用仍会按需 attach（慢路径，但功能正确）
    }
    bool attached = false;
    (void)inventory_attach(jni, attached);
}

/** 与 {@link inventory_thread_attach()} 成对：连接线程退出前 detach（JNI 规范）。 */
void inventory_thread_detach() {
    InventoryJni& jni = inventory_jni();
    if (jni.vm == nullptr) {
        return;
    }
    (void)jni.vm->DetachCurrentThread();  // 未 attach 时返回 JNI_EDETACHED，忽略即可
}

// ---------------------------------------------------------------------------
//  聊天 Bukkit 事件：网络层 → Java ChatBridge（JNI upcall）
//
//  背景：真实 Bukkit 在**异步聊天线程**派发 AsyncPlayerChatEvent / AsyncChatEvent；
//  本运行时把 Bukkit 事件派发固定在 **tick 线程**（Java→C++ 直写通知环是单生产者
//  = tick 线程契约）。因此这里的链路是：
//    连接线程 调 Java ChatBridge 静态方法 → 请求入队 → 阻塞等待（上限 500ms）
//    → tick 线程（Bootstrap.onTick）派发真实 Bukkit 事件 → 回填协议串 → 连接线程
//    按结果广播 Clientbound System Chat。
//
//  协议（ChatBridge Javadoc 已冻结，本文件逐字实现）：
//    "0"                              取消/丢弃 → 不广播（命令：不执行）
//    "2"                              未就绪/超时/参数非法 → 保持改造前行为
//    "1:<maskHex>:<line>"             统一文本；bit i ↔ recipientsCsv 第 i 项
//    "4:<maskHex>:<idx>:<esc>;..."    逐接收者文本（%25 %3B %3A %0A %0D 转义）
//    "3:<command>"                    仅命令预处理：不取消时的生效命令文本
//
//  **线程约束（关键）**：只允许从**连接线程**调用 —— 内部会阻塞等 tick 线程；
//  在 tick 线程调用会自等 500ms 超时（并拖慢 tick）。本文件的两个调用点
//  （handle_play_chat / handle_play_chat_command_text）都只在 serve_client 的
//  连接线程里执行。
//
//  与 InventoryJni 同模式：类/方法 ID 解析一次后缓存（global ref）；JVM 未创建时
//  允许下一次重试；Java 异常 → describe 一次 + clear，返回空串 = 调用方回退旧行为
//  （绝不把"通道失败"伪装成"已派发/已取消"）。
// ---------------------------------------------------------------------------
struct ChatJni {
    std::mutex init_mutex;
    bool init_tried = false;       // 类/方法解析是否已尝试（失败不再重试）
    bool available = false;        // 解析成功 = true
    bool vm_missing_logged = false;
    bool class_missing_logged = false;
    JavaVM* vm = nullptr;
    jclass cls = nullptr;          // global ref
    jmethodID handle_chat = nullptr;
    jmethodID handle_command_preprocess = nullptr;
    std::uint64_t calls = 0;
    std::uint64_t failures = 0;
    bool failure_logged = false;
};

ChatJni& chat_jni() {
    static ChatJni state;
    return state;
}

void chat_jni_note_exception(JNIEnv* env, const char* what) {
    if (env == nullptr || env->ExceptionCheck() != JNI_TRUE) {
        return;
    }
    ChatJni& jni = chat_jni();
    ++jni.failures;
    if (!jni.failure_logged) {
        jni.failure_logged = true;
        log_net("chat bridge: Java exception in %s -> describe + clear "
                "(subsequent exceptions counted only)", what);
        env->ExceptionDescribe();
    }
    env->ExceptionClear();
}

/** Attach 当前线程（若需要）。成功返回 env 并写 attached。 */
JNIEnv* chat_attach(ChatJni& jni, bool& attached) {
    attached = false;
    if (jni.vm == nullptr) {
        return nullptr;
    }
    JNIEnv* env = nullptr;
    const jint rc = jni.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8);
    if (rc == JNI_OK && env != nullptr) {
        return env;
    }
    if (rc != JNI_EDETACHED) {
        return nullptr;
    }
    if (jni.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
        env == nullptr) {
        return nullptr;
    }
    attached = true;
    return env;
}

void chat_detach(ChatJni& jni, bool attached) {
    if (attached && jni.vm != nullptr) {
        (void)jni.vm->DetachCurrentThread();
    }
}

/** 解析 ChatBridge 类与两个静态方法（成功后 available=true 并缓存 global ref）。 */
bool chat_jni_ensure() {
    ChatJni& jni = chat_jni();
    std::lock_guard<std::mutex> guard(jni.init_mutex);
    if (jni.available) {
        return true;
    }
    if (jni.init_tried) {
        return false;
    }
    const JniGetCreatedJavaVmsFn get_created_vms = resolve_get_created_java_vms();
    JavaVM* vm = nullptr;
    jsize vm_count = 0;
    if (get_created_vms == nullptr ||
        get_created_vms(&vm, 1, &vm_count) != JNI_OK || vm_count < 1 ||
        vm == nullptr) {
        // JVM 尚未创建：不置 init_tried，下一次聊天时重试（仅记一次日志）。
        if (!jni.vm_missing_logged) {
            jni.vm_missing_logged = true;
            log_net("chat bridge: JVM not created yet (chat events fall back to legacy "
                    "broadcast until it is)");
        }
        return false;
    }
    jni.vm = vm;
    jni.init_tried = true;  // 从这里起失败也不再重试（类/方法签名是编译期常量）

    bool attached = false;
    JNIEnv* env = chat_attach(jni, attached);
    if (env == nullptr) {
        log_net("chat bridge: AttachCurrentThread failed; chat events fall back to "
                "legacy broadcast");
        return false;
    }
    jclass local = env->FindClass("com/mcchajian/rt/chat/ChatBridge");
    if (local == nullptr) {
        chat_jni_note_exception(env, "FindClass(ChatBridge)");
        if (!jni.class_missing_logged) {
            jni.class_missing_logged = true;
            log_net("chat bridge: class com.mcchajian.rt.chat.ChatBridge NOT found on "
                    "classpath; chat events fall back to legacy broadcast (no fabricated "
                    "dispatch)");
        }
        chat_detach(jni, attached);
        return false;
    }
    jni.cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (jni.cls == nullptr) {
        chat_jni_note_exception(env, "NewGlobalRef(ChatBridge)");
        chat_detach(jni, attached);
        return false;
    }
    struct MethodSpec {
        const char* name;
        const char* signature;
        jmethodID* slot;
    };
    const MethodSpec specs[] = {
        {"handleChat", "(JLjava/lang/String;Ljava/lang/String;Ljava/lang/String;)"
                       "Ljava/lang/String;", &jni.handle_chat},
        {"handleCommandPreprocess", "(JLjava/lang/String;Ljava/lang/String;)"
                                    "Ljava/lang/String;",
         &jni.handle_command_preprocess},
    };
    for (const MethodSpec& spec : specs) {
        *spec.slot = env->GetStaticMethodID(jni.cls, spec.name, spec.signature);
        if (*spec.slot == nullptr) {
            log_net("chat bridge: method %s%s NOT found; chat events fall back to legacy "
                    "broadcast", spec.name, spec.signature);
            chat_jni_note_exception(env, spec.name);
            chat_detach(jni, attached);
            return false;
        }
    }
    jni.available = true;
    log_net("chat bridge ready: class=com.mcchajian.rt.chat.ChatBridge "
            "(2 static methods cached; dispatch happens on tick thread)");
    chat_detach(jni, attached);
    return true;
}

// ---- UTF-8 ↔ UTF-16（Java String 是 UTF-16；NewStringUTF 只接受 modified UTF-8，
//      遇到 4 字节 UTF-8（emoji 等补充平面字符）会按字节拆开变成乱码，故显式转换）。
//      非法序列替换成 U+FFFD：绝不因文本编码细节丢消息。 ----
std::u16string chat_utf8_to_utf16(const std::string& text) {
    std::u16string out;
    out.reserve(text.size());
    const std::size_t n = text.size();
    std::size_t i = 0;
    while (i < n) {
        const unsigned char b0 = static_cast<unsigned char>(text[i]);
        unsigned code = 0;
        std::size_t len = 0;
        if (b0 < 0x80U) {
            code = b0;
            len = 1;
        } else if ((b0 & 0xE0U) == 0xC0U) {
            code = b0 & 0x1FU;
            len = 2;
        } else if ((b0 & 0xF0U) == 0xE0U) {
            code = b0 & 0x0FU;
            len = 3;
        } else if ((b0 & 0xF8U) == 0xF0U) {
            code = b0 & 0x07U;
            len = 4;
        } else {
            out.push_back(static_cast<char16_t>(0xFFFD));
            ++i;
            continue;
        }
        if (i + len > n) {
            out.push_back(static_cast<char16_t>(0xFFFD));
            break;
        }
        bool ok = true;
        for (std::size_t k = 1; k < len; ++k) {
            const unsigned char bk = static_cast<unsigned char>(text[i + k]);
            if ((bk & 0xC0U) != 0x80U) {
                ok = false;
                break;
            }
            code = (code << 6) | (bk & 0x3FU);
        }
        if (!ok) {
            out.push_back(static_cast<char16_t>(0xFFFD));
            ++i;
            continue;
        }
        i += len;
        if (code > 0x10FFFFU || (code >= 0xD800U && code <= 0xDFFFU)) {
            out.push_back(static_cast<char16_t>(0xFFFD));
            continue;
        }
        if (code <= 0xFFFFU) {
            out.push_back(static_cast<char16_t>(code));
        } else {
            code -= 0x10000U;
            out.push_back(static_cast<char16_t>(0xD800U + (code >> 10)));
            out.push_back(static_cast<char16_t>(0xDC00U + (code & 0x3FFU)));
        }
    }
    return out;
}

void chat_append_utf8(std::string& out, unsigned code) {
    if (code <= 0x7FU) {
        out.push_back(static_cast<char>(code));
    } else if (code <= 0x7FFU) {
        out.push_back(static_cast<char>(0xC0U | (code >> 6)));
        out.push_back(static_cast<char>(0x80U | (code & 0x3FU)));
    } else if (code <= 0xFFFFU) {
        out.push_back(static_cast<char>(0xE0U | (code >> 12)));
        out.push_back(static_cast<char>(0x80U | ((code >> 6) & 0x3FU)));
        out.push_back(static_cast<char>(0x80U | (code & 0x3FU)));
    } else {
        out.push_back(static_cast<char>(0xF0U | (code >> 18)));
        out.push_back(static_cast<char>(0x80U | ((code >> 12) & 0x3FU)));
        out.push_back(static_cast<char>(0x80U | ((code >> 6) & 0x3FU)));
        out.push_back(static_cast<char>(0x80U | (code & 0x3FU)));
    }
}

std::string chat_utf16_to_utf8(const jchar* chars, jsize length) {
    std::string out;
    if (chars == nullptr || length <= 0) {
        return out;
    }
    out.reserve(static_cast<std::size_t>(length));
    for (jsize i = 0; i < length; ++i) {
        unsigned code = chars[i];
        if (code >= 0xD800U && code <= 0xDBFFU) {
            if (i + 1 < length) {
                const unsigned low = chars[i + 1];
                if (low >= 0xDC00U && low <= 0xDFFFU) {
                    code = 0x10000U + ((code - 0xD800U) << 10) + (low - 0xDC00U);
                    ++i;
                    chat_append_utf8(out, code);
                    continue;
                }
            }
            out.append("\xEF\xBF\xBD");  // U+FFFD
            continue;
        }
        if (code >= 0xDC00U && code <= 0xDFFFU) {
            out.append("\xEF\xBF\xBD");
            continue;
        }
        chat_append_utf8(out, code);
    }
    return out;
}

jstring chat_new_string(JNIEnv* env, const std::string& text) {
    if (env == nullptr) {
        return nullptr;
    }
    const std::u16string utf16 = chat_utf8_to_utf16(text);
    return env->NewString(reinterpret_cast<const jchar*>(utf16.data()),
                          static_cast<jsize>(utf16.size()));
}

std::string chat_read_string(JNIEnv* env, jstring value) {
    std::string text;
    if (env == nullptr || value == nullptr) {
        return text;
    }
    const jsize length = env->GetStringLength(value);
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (chars != nullptr) {
        text = chat_utf16_to_utf8(chars, length);
        env->ReleaseStringChars(value, chars);
    }
    return text;
}

enum class ChatBridgeCall {
    chat,
    command_preprocess,
};

/**
 * 调 Java ChatBridge 静态方法并读回 UTF-8 协议串。
 * 返回空串 = 桥未就绪 / JNI 失败 / Java 异常（调用方必须回退旧行为）。
 */
std::string chat_bridge_invoke(ChatBridgeCall which, const PlaySlotPtr& sender,
                               const std::string& message, const std::string& extra) {
    ChatJni& jni = chat_jni();
    if (!chat_jni_ensure()) {
        return std::string();
    }
    jmethodID method = (which == ChatBridgeCall::chat) ? jni.handle_chat
                                                       : jni.handle_command_preprocess;
    if (method == nullptr) {
        return std::string();
    }
    const bool with_recipients = (which == ChatBridgeCall::chat);
    const jlong sender_id = sender ? static_cast<jlong>(sender->entity_id) : 0LL;
    const std::string sender_name = sender ? sender->name : std::string("unknown");

    bool attached = false;
    JNIEnv* env = chat_attach(jni, attached);
    if (env == nullptr) {
        return std::string();
    }
    ++jni.calls;
    std::string reply;
    jstring js_name = chat_new_string(env, sender_name);
    jstring js_text = chat_new_string(env, message);
    jstring js_extra = with_recipients ? chat_new_string(env, extra) : nullptr;
    if (env->ExceptionCheck() == JNI_TRUE || js_name == nullptr || js_text == nullptr ||
        (with_recipients && js_extra == nullptr)) {
        chat_jni_note_exception(env, "NewString");
        ++jni.failures;
    } else {
        jstring result = nullptr;
        if (with_recipients) {
            result = static_cast<jstring>(env->CallStaticObjectMethod(
                jni.cls, method, sender_id, js_name, js_text, js_extra));
        } else {
            result = static_cast<jstring>(env->CallStaticObjectMethod(
                jni.cls, method, sender_id, js_name, js_text));
        }
        if (env->ExceptionCheck() == JNI_TRUE) {
            chat_jni_note_exception(env, "ChatBridge static call");
            ++jni.failures;
        } else {
            reply = chat_read_string(env, result);
        }
        if (result != nullptr) {
            env->DeleteLocalRef(result);
        }
    }
    if (js_name != nullptr) {
        env->DeleteLocalRef(js_name);
    }
    if (js_text != nullptr) {
        env->DeleteLocalRef(js_text);
    }
    if (js_extra != nullptr) {
        env->DeleteLocalRef(js_extra);
    }
    chat_detach(jni, attached);
    return reply;
}

/** 接收者 CSV："<entityId>:<name>;<entityId>:<name>;..."（顺序 = 位掩码 bit 序）。
 *  空串 = 无接收者。玩家名字符集 [A-Za-z0-9_] 不会撞 ';' / ':'。 */
std::string chat_recipients_csv(const std::vector<PlaySlotPtr>& slots) {
    std::string csv;
    csv.reserve(slots.size() * 16U);
    for (const PlaySlotPtr& slot : slots) {
        if (!slot) {
            continue;
        }
        if (!csv.empty()) {
            csv.push_back(';');
        }
        csv += std::to_string(static_cast<long long>(slot->entity_id));
        csv.push_back(':');
        csv += slot->name;
    }
    return csv;
}

/** 解析协议里的十六进制掩码（不带 0x；Java Long.toHexString 输出，非空）。 */
bool chat_parse_hex_mask(const std::string& text, std::uint64_t& mask) {
    if (text.empty() || text.size() > 16U) {
        return false;
    }
    std::uint64_t value = 0;
    for (char c : text) {
        unsigned digit = 0;
        if (c >= '0' && c <= '9') {
            digit = static_cast<unsigned>(c - '0');
        } else if (c >= 'a' && c <= 'f') {
            digit = static_cast<unsigned>(c - 'a') + 10U;
        } else if (c >= 'A' && c <= 'F') {
            digit = static_cast<unsigned>(c - 'A') + 10U;
        } else {
            return false;
        }
        value = (value << 4) | digit;
    }
    mask = value;
    return true;
}

/** 协议 "4:" 字段反转义：%25='%' %3B=';' %3A=':' %0A='\n' %0D='\r'（其它原样）。 */
std::string chat_unescape_field(const std::string& text) {
    std::string out;
    out.reserve(text.size());
    for (std::size_t i = 0; i < text.size(); ++i) {
        if (text[i] == '%' && i + 2U < text.size()) {
            const char c1 = text[i + 1];
            const char c2 = text[i + 2];
            char decoded = '\0';
            if (c1 == '2' && c2 == '5') {
                decoded = '%';
            } else if (c1 == '3' && c2 == 'B') {
                decoded = ';';
            } else if (c1 == '3' && c2 == 'A') {
                decoded = ':';
            } else if (c1 == '0' && c2 == 'A') {
                decoded = '\n';
            } else if (c1 == '0' && c2 == 'D') {
                decoded = '\r';
            }
            if (decoded != '\0') {
                out.push_back(decoded);
                i += 2;
                continue;
            }
        }
        out.push_back(text[i]);
    }
    return out;
}

// ---------------------------------------------------------------------------
//  A1（R6）：玩家/插件聊天 = Clientbound Player Chat(0x3F)（**不是** system_chat）
//
//  权威：Paper 反汇编 `ServerGamePacketListenerImpl.broadcastChatMessage` →
//  `chat()` → `new ClientboundPlayerChatPacket`（见 build/tmp/r6-chat/_sgpli.javap.txt
//  偏移 8105/8132）；真实抓包 run7/paper seq1783 的包 ID = 0x3F。
//  0x77 system_chat 从此只用于系统消息（命令回执 / 服务器公告）。
//
//  globalIndex：官方客户端 ChatListener 逐包校验（乱序/跳号 = 直接断开），
//  必须**每连接从 0 连续递增**；取号 + 写 frame 在同一把 write_mutex 内，
//  发送成功后才 ++（发送失败的帧客户端没看到，下一个 index 不能跳）。
//
//  行文本语义（与 Paper ChatProcessor 一致）：
//    line == "<name>: <message>"（DefaultChatRenderer / legacy DEFAULT_FORMAT 的默认
//    渲染）→ 消息未被插件改写 → 发原始消息（Paper sendOriginal；客户端按 chat type
//    装饰成 "<名字> 消息"）；
//    其它 → 插件改写后的整行写进 unsignedContent（Paper sendMessageChanged）。
// ---------------------------------------------------------------------------
std::uint64_t send_play_player_chat_to(const PlaySlotPtr& slot,
                                       const std::uint8_t sender_uuid[16],
                                       const std::string& sender_name,
                                       const std::string& message,
                                       std::int64_t timestamp_ms, std::int64_t salt,
                                       const std::string& line) {
    if (!slot || sender_uuid == nullptr) {
        return 0;
    }
    const std::string default_line = sender_name + ": " + message;
    const bool changed = (line != default_line);
    bool schedule = false;
    bool queued = false;
    {
        std::lock_guard<std::mutex> guard(slot->outbox_mutex);
        if (slot->closed.load(std::memory_order_acquire) ||
            slot->write_failed.load(std::memory_order_acquire)) {
            return 0;
        }
        WriteBuffer frame;
        mc::net::append_play_player_chat(frame, slot->next_chat_index, sender_uuid,
                                         sender_name, message, timestamp_ms, salt,
                                         changed ? &line : nullptr);
        queued = play_slot_append_locked(slot, frame.data(), frame.size(), false, nullptr, schedule);
        if (queued) ++slot->next_chat_index;
    }
    if (queued && schedule) play_writer_schedule(slot);
    return queued ? 1 : 0;
}

/** 统一文本广播（Player Chat 版）：只发给 mask 置位的接收者（bit i ↔ slots[i]）。 */
std::uint64_t broadcast_play_player_chat_masked(
    const std::uint8_t sender_uuid[16], const std::string& sender_name,
    const std::string& message, std::int64_t timestamp_ms, std::int64_t salt,
    const std::string& line, const std::vector<PlaySlotPtr>& slots, std::uint64_t mask) {
    if (slots.empty() || mask == 0) {
        return 0;
    }
    std::uint64_t sent = 0;
    const std::size_t limit = (slots.size() < 64U) ? slots.size() : 64U;
    for (std::size_t i = 0; i < limit; ++i) {
        if ((mask & (std::uint64_t{1} << i)) == 0) {
            continue;
        }
        sent += send_play_player_chat_to(slots[i], sender_uuid, sender_name, message,
                                         timestamp_ms, salt, line);
    }
    return sent;
}

/** 逐接收者聊天广播（Player Chat 版；协议 "4:<maskHex>:<index>:<escaped>;..."）。
 *  每个接收者的行文本可以不同（viewer-aware 渲染器），所以逐人按自己的 line 发
 *  0x3F（line != 默认 "<name>: <message>" 时进 unsignedContent）。解析失败不猜、跳过。 */
std::uint64_t send_play_player_chat_per_viewer(
    const std::string& reply, const std::vector<PlaySlotPtr>& slots,
    const std::uint8_t sender_uuid[16], const std::string& sender_name,
    const std::string& message, std::int64_t timestamp_ms, std::int64_t salt) {
    if (reply.size() < 4U || reply[0] != '4' || reply[1] != ':') {
        return 0;
    }
    const std::size_t second = reply.find(':', 2);
    if (second == std::string::npos) {
        return 0;
    }
    std::uint64_t mask = 0;
    if (!chat_parse_hex_mask(reply.substr(2, second - 2), mask)) {
        return 0;
    }
    std::uint64_t sent = 0;
    std::size_t pos = second + 1;
    while (pos <= reply.size()) {
        const std::size_t semi = reply.find(';', pos);
        const std::size_t end = (semi == std::string::npos) ? reply.size() : semi;
        const std::string record = reply.substr(pos, end - pos);
        if (!record.empty()) {
            const std::size_t colon = record.find(':');
            if (colon != std::string::npos && colon > 0 && colon <= 2) {
                unsigned index = 0;
                bool digits = true;
                for (std::size_t k = 0; k < colon; ++k) {
                    const char c = record[k];
                    if (c < '0' || c > '9') {
                        digits = false;
                        break;
                    }
                    index = index * 10U + static_cast<unsigned>(c - '0');
                }
                if (digits && index < slots.size() && index < 64U &&
                    (mask & (std::uint64_t{1} << index)) != 0) {
                    sent += send_play_player_chat_to(
                        slots[index], sender_uuid, sender_name, message, timestamp_ms, salt,
                        chat_unescape_field(record.substr(colon + 1)));
                }
            }
        }
        if (semi == std::string::npos) {
            break;
        }
        pos = semi + 1;
    }
    return sent;
}

// ---------------------------------------------------------------------------
//  命令 Tab 补全：网络层 → Java CommandBridge（JNI upcall）
//
//  客户端按 Tab 发 Serverbound Command Suggestion(0x0E) = VarInt(id)+String(2048)。
//  Java 侧 CommandBridge.suggestionsPayload(int,int,String) 直接返回**已编码好的**
//  Clientbound Command Suggestions(0x0F) payload（774 golden bytes 逐字节一致），
//  native 只做 packet_append（包 ID + 帧头）；发送沿用 serve_client 的 out 缓冲。
//  第 2 个 int = 该连接的 PlaySlot::entity_id：Java 侧据此取真实玩家权限视角
//  （P0：补全与 declare_commands 树同源裁剪，非 OP 不能枚举 OP 命令名）。
//
//  与 InventoryJni / ChatJni 同模式（类/方法解析一次缓存 global ref；JVM 未创建时
//  允许下一次重试；Java 异常 describe 一次 + clear），并针对"每按一次 Tab 一次"
//  的热点路径做了四点处理：
//    · 进入 PLAY 时连接线程已 attach（inventory_thread_attach），这里 GetEnv 命中
//      快路径，不做 Attach/Detach（JNI 往返 ≈ 纳秒级；JVM 未就绪时的慢路径仍正确）；
//    · available 用 acquire/release 原子读，命中后不加锁（省一次 mutex）；
//    · 返回值用 GetByteArrayRegion 一次拷贝进调用方复用缓冲（不 pin、不做
//      GetByteArrayElements+Release 的第二次拷贝；payload 缓冲由 PlayRuntime 持有，
//      稳态下零分配）；
//    · 参数串用 chat_new_string_for_network：直接写复用 jchar 缓冲，绕开 Debug
//      STL 下逐字符 push_back 的 2048 字符慢路径（实测总耗时 79.6→38.2 us）。
//  失败语义：类/方法缺失 → 记一次 "command_suggestions NOT WIRED" 并忽略该请求；
//  JNI/Java 异常或超限 → 记一次明细并忽略（不崩连接、不伪造建议；Java 侧本就把
//  异常兜底成合法的空建议 payload，正常情况下总有合法回包）。
// ---------------------------------------------------------------------------
// clientbound payload 硬顶：合法的 100 条命令名候选约几 KB；1 MiB 远高于任何真实
// 补全、又低于 2 MiB 协议帧上限 —— 超出说明 Java 侧异常，宁可忽略也不构造非法帧。
constexpr std::size_t kPlayMaxSuggestionPayloadBytes = 1U << 20;

struct CommandSuggestionJni {
    std::mutex init_mutex;
    std::atomic<bool> available{false};  // 解析成功 = true（acquire 读免锁快路径）
    bool init_tried = false;             // 类/方法解析是否已尝试（失败不再重试）
    bool vm_missing_logged = false;
    bool class_missing_logged = false;
    bool failure_logged = false;
    bool oversized_logged = false;
    JavaVM* vm = nullptr;
    jclass cls = nullptr;                // global ref
    jmethodID payload = nullptr;         // (IILjava/lang/String;)[B
    std::uint64_t calls = 0;
    std::uint64_t failures = 0;
};

CommandSuggestionJni& command_suggestion_jni() {
    static CommandSuggestionJni state;
    return state;
}

void command_suggestion_note_exception(JNIEnv* env, const char* what) {
    if (env == nullptr || env->ExceptionCheck() != JNI_TRUE) {
        return;
    }
    CommandSuggestionJni& jni = command_suggestion_jni();
    ++jni.failures;
    if (!jni.failure_logged) {
        jni.failure_logged = true;
        log_net("[command] command_suggestions FAILED: Java exception in %s -> describe + "
                "clear (tab requests are ignored; connection stays up; subsequent "
                "failures counted only)", what);
        env->ExceptionDescribe();
    }
    env->ExceptionClear();
}

/** Attach 当前线程（若需要）。成功返回 env 并写 attached。 */
JNIEnv* command_suggestion_attach(CommandSuggestionJni& jni, bool& attached) {
    attached = false;
    if (jni.vm == nullptr) {
        return nullptr;
    }
    JNIEnv* env = nullptr;
    const jint rc = jni.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8);
    if (rc == JNI_OK && env != nullptr) {
        return env;  // PLAY 期间连接线程已 attach：热点路径命中这里
    }
    if (rc != JNI_EDETACHED) {
        return nullptr;
    }
    if (jni.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
        env == nullptr) {
        return nullptr;
    }
    attached = true;
    return env;
}

/** 解析 CommandBridge 类与静态方法（成功后 available=true 并缓存 global ref）。 */
bool command_suggestion_jni_ensure() {
    CommandSuggestionJni& jni = command_suggestion_jni();
    if (jni.available.load(std::memory_order_acquire)) {
        return true;  // 热路径：一次 acquire load（无锁）
    }
    std::lock_guard<std::mutex> guard(jni.init_mutex);
    if (jni.available.load(std::memory_order_relaxed)) {
        return true;
    }
    if (jni.init_tried) {
        return false;
    }
    const JniGetCreatedJavaVmsFn get_created_vms = resolve_get_created_java_vms();
    JavaVM* vm = nullptr;
    jsize vm_count = 0;
    if (get_created_vms == nullptr ||
        get_created_vms(&vm, 1, &vm_count) != JNI_OK || vm_count < 1 ||
        vm == nullptr) {
        // JVM 尚未创建：不置 init_tried，下一次按 Tab 时重试（仅记一次日志）。
        if (!jni.vm_missing_logged) {
            jni.vm_missing_logged = true;
            log_net("[command] command suggestions: JVM not created yet (will retry per "
                    "tab request)");
        }
        return false;
    }
    jni.vm = vm;
    jni.init_tried = true;  // 从这里起失败也不再重试（类/方法签名是编译期常量）

    bool attached = false;
    JNIEnv* env = command_suggestion_attach(jni, attached);
    if (env == nullptr) {
        log_net("[command] command_suggestions NOT WIRED: AttachCurrentThread failed; tab "
                "requests are ignored (no fabricated suggestions)");
        return false;
    }
    jclass local = env->FindClass("com/mcchajian/rt/command/CommandBridge");
    if (local == nullptr) {
        command_suggestion_note_exception(env, "FindClass(CommandBridge)");
        if (!jni.class_missing_logged) {
            jni.class_missing_logged = true;
            log_net("[command] command_suggestions NOT WIRED: class "
                    "com.mcchajian.rt.command.CommandBridge not found on classpath; tab "
                    "requests are ignored (no fabricated suggestions)");
        }
        if (attached) {
            (void)jni.vm->DetachCurrentThread();
        }
        return false;
    }
    jni.cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (jni.cls == nullptr) {
        command_suggestion_note_exception(env, "NewGlobalRef(CommandBridge)");
        if (attached) {
            (void)jni.vm->DetachCurrentThread();
        }
        return false;
    }
    jni.payload = env->GetStaticMethodID(jni.cls, "suggestionsPayload",
                                         "(IILjava/lang/String;)[B");
    if (jni.payload == nullptr) {
        command_suggestion_note_exception(env, "GetStaticMethodID(suggestionsPayload)");
        log_net("[command] command_suggestions NOT WIRED: method "
                "suggestionsPayload(IILjava/lang/String;)[B not found; tab requests are "
                "ignored (no fabricated suggestions)");
        if (attached) {
            (void)jni.vm->DetachCurrentThread();
        }
        return false;
    }
    jni.available.store(true, std::memory_order_release);
    log_net("[command] command suggestions bridge ready: class="
            "com.mcchajian.rt.command.CommandBridge method=suggestionsPayload "
            "(clientbound 0x%X payload encoded by Java)",
            static_cast<unsigned>(mc::net::kPlayClientboundCommandSuggestions));
    if (attached) {
        (void)jni.vm->DetachCurrentThread();
    }
    return true;
}

/**
 * 命令补全文本的 UTF-8 → UTF-16 → Java String 快速转换。
 *
 * <p>为什么不复用 {@code chat_new_string}：它按字符 {@code std::u16string::push_back}
 * 构造中间串，在本仓库默认的 Debug 构建（/Od + Debug STL 检查）下 2048 字符实测
 * ~48 us —— 补全请求的文本上限恰好是 2048，长输入会白吃一半预算。这里直接写进
 * 调用方复用的 jchar 缓冲（容量上界 = UTF-8 字节数：ASCII 1:1、多字节更少），
 * 免掉中间 std::u16string 与逐字符 push_back。仍**不用** NewStringUTF（它按
 * modified UTF-8 解释，4 字节字符会错）。
 *
 * <p>调用方保证 text 已通过严格 UTF-8 校验（play_state 的 parse）；这里对非法序列
 * 仍做 U+FFFD 兜底（防御），绝不抛错、绝不产生半个代理对。
 */
jstring chat_new_string_for_network(JNIEnv* env, const std::string& text,
                                    std::vector<jchar>& scratch) {
    if (env == nullptr) {
        return nullptr;
    }
    const std::size_t size = text.size();
    // UTF-16 code unit 数 <= UTF-8 字节数（ASCII=1:1，2/3 字节=1，4 字节=2）。
    // 空串也要保证 data() 非空（NewString 的 chars 指针不允许为空）。
    if (scratch.size() < size || scratch.empty()) {
        scratch.resize(size > 0U ? size : 1U);
    }
    const auto* src = reinterpret_cast<const std::uint8_t*>(text.data());
    jchar* dst = scratch.data();
    std::size_t i = 0;
    std::size_t written = 0;
    while (i < size) {
        const std::uint8_t b0 = src[i];
        if (b0 < 0x80U) {  // ASCII 快路径（命令文本绝大多数字符走这里）
            dst[written++] = static_cast<jchar>(b0);
            ++i;
            continue;
        }
        std::uint32_t code = 0;
        std::size_t need = 0;
        if ((b0 & 0xE0U) == 0xC0U) {
            code = b0 & 0x1FU;
            need = 2;
        } else if ((b0 & 0xF0U) == 0xE0U) {
            code = b0 & 0x0FU;
            need = 3;
        } else if ((b0 & 0xF8U) == 0xF0U) {
            code = b0 & 0x07U;
            need = 4;
        } else {
            dst[written++] = static_cast<jchar>(0xFFFD);
            ++i;
            continue;
        }
        if (i + need > size) {
            dst[written++] = static_cast<jchar>(0xFFFD);
            break;
        }
        bool ok = true;
        for (std::size_t k = 1; k < need; ++k) {
            const std::uint8_t bk = src[i + k];
            if ((bk & 0xC0U) != 0x80U) {
                ok = false;
                break;
            }
            code = (code << 6U) | (bk & 0x3FU);
        }
        if (!ok) {
            dst[written++] = static_cast<jchar>(0xFFFD);
            ++i;
            continue;
        }
        i += need;
        if (code > 0x10FFFFU || (code >= 0xD800U && code <= 0xDFFFU)) {
            dst[written++] = static_cast<jchar>(0xFFFD);
        } else if (code <= 0xFFFFU) {
            dst[written++] = static_cast<jchar>(code);
        } else {
            code -= 0x10000U;
            dst[written++] = static_cast<jchar>(0xD800U + (code >> 10U));
            dst[written++] = static_cast<jchar>(0xDC00U + (code & 0x3FFU));
        }
    }
    return env->NewString(reinterpret_cast<const jchar*>(dst), static_cast<jsize>(written));
}

/**
 * 调 Java CommandBridge 取一次补全响应 payload（含 JNI + Java 补全 + 774 编码）。
 * 返回 false = 桥未就绪/JNI 失败/Java 异常/超限，out_payload 为空（调用方忽略请求）。
 * utf16_scratch 由调用方（每连接 PlayRuntime）持有并复用，避免每请求分配。
 */
bool command_suggestions_payload(std::int32_t request_id, std::int32_t entity_id,
                                 const std::string& text,
                                 std::vector<std::uint8_t>& out_payload,
                                 std::vector<jchar>& utf16_scratch, std::string& why) {
    out_payload.clear();
    CommandSuggestionJni& jni = command_suggestion_jni();
    if (!command_suggestion_jni_ensure()) {
        why = "command suggestions bridge not wired";
        return false;
    }
    bool attached = false;
    JNIEnv* env = command_suggestion_attach(jni, attached);
    if (env == nullptr) {
        ++jni.failures;
        why = "JNI AttachCurrentThread failed";
        return false;
    }
    ++jni.calls;
    // UTF-8→UTF-16→NewString（非 NewStringUTF：它按 modified UTF-8 解释，非 BMP 会错）。
    jstring js_text = chat_new_string_for_network(env, text, utf16_scratch);
    if (env->ExceptionCheck() == JNI_TRUE || js_text == nullptr) {
        command_suggestion_note_exception(env, "NewString(text)");
        why = "NewString(text) failed";
    } else {
        jbyteArray result = static_cast<jbyteArray>(env->CallStaticObjectMethod(
            jni.cls, jni.payload, static_cast<jint>(request_id), static_cast<jint>(entity_id),
            js_text));
        if (env->ExceptionCheck() == JNI_TRUE) {
            command_suggestion_note_exception(env, "CommandBridge.suggestionsPayload");
            why = "Java exception in CommandBridge.suggestionsPayload";
        } else if (result == nullptr) {
            ++jni.failures;
            why = "CommandBridge.suggestionsPayload returned null";
        } else {
            const jsize length = env->GetArrayLength(result);
            if (length <= 0) {
                ++jni.failures;
                why = "CommandBridge.suggestionsPayload returned empty payload";
            } else if (static_cast<std::size_t>(length) > kPlayMaxSuggestionPayloadBytes) {
                ++jni.failures;
                if (!jni.oversized_logged) {
                    jni.oversized_logged = true;
                    log_net("[command] command_suggestions ignored: payload %d bytes > cap "
                            "%zu (invalid frame would be sent otherwise; subsequent "
                            "oversized responses counted only)",
                            static_cast<int>(length), kPlayMaxSuggestionPayloadBytes);
                }
                why = "payload exceeds cap";
            } else {
                out_payload.resize(static_cast<std::size_t>(length));
                env->GetByteArrayRegion(result, 0, length,
                                        reinterpret_cast<jbyte*>(out_payload.data()));
                if (env->ExceptionCheck() == JNI_TRUE) {
                    command_suggestion_note_exception(env, "GetByteArrayRegion");
                    out_payload.clear();
                    why = "GetByteArrayRegion failed";
                }
            }
            env->DeleteLocalRef(result);
        }
    }
    if (js_text != nullptr) {
        env->DeleteLocalRef(js_text);
    }
    if (attached) {
        (void)jni.vm->DetachCurrentThread();
    }
    return !out_payload.empty();
}

// ---------------------------------------------------------------------------
//  P0（用户实测 bug）：网络命令执行通道 C++ → Java（JNI upcall，tick 线程执行）
//
//  故障现场：真实客户端发任何 "/命令" 都只回 "命令子系统未就绪" —— 旧
//  play_command_dispatch_available() 硬编码 return false，执行分支是死代码。
//
//  现在（command-exec 已交付后）的真实链路：
//    连接线程 handle_play_chat_command_text
//      → play_command_dispatch_available()   （真实探测：JVM+FindClass+GetStaticMethodID）
//      → command_execute_via_bridge()         （本文件 JNI upcall，连接线程阻塞等待）
//          · Java CommandBridge.executeFromNetwork 入队
//          · Bootstrap.onTick（tick 线程）CommandRegistry.dispatch 真实分发
//          · 命令输出被 CapturingCommandSender 捕获 → 回填给连接线程
//      → 连接线程用 Clientbound System Chat(0x77) 把回执逐行发给执行者
//
//  方法描述符由 javap -s **实测导出**（不手写；已踩过手写 (IDDDDFF)V 的坑）：
//    $ javap -s -p -classpath java/rt/build/classes com.mcchajian.rt.command.CommandBridge
//      public static java.lang.String executeFromNetwork(long, java.lang.String);
//        descriptor: (JLjava/lang/String;)Ljava/lang/String;
//
//  线程约束（关键）：**只允许连接线程调用** —— 内部入队后阻塞等 tick 线程执行
//  （上限约 2s：1s 等待 + 1s 宽限；vanilla 命令同样在包处理线程同步执行，KeepAlive
//  间隔 10s/连续 2 次未响应才断开，不受影响）。绝不能把命令放在连接线程直接执行：
//  命令体会写世界/实体池，而本运行时 Java→C++ 直写通知环是**单生产者 tick 线程**
//  契约（docs/contracts/cmd-ring-v1.md）。
//
//  返回语义（Java 侧协议，native 逐字实现）：null = 未执行（tick 未运行/超时/队列满）
//  → 如实回"未执行"，绝不假成功；"" = 已执行但无输出（如 /say 只广播）；文本 = 已执行
//  + 回执（'\n' 分隔多行）。与 InventoryJni/ChatJni 同模式：类/方法解析一次缓存
//  global ref；JVM 未创建时允许下一次重试；Java 异常 describe 一次 + clear。
// ---------------------------------------------------------------------------
struct CommandBridgeJni {
    std::mutex init_mutex;
    bool init_tried = false;         // 类/方法解析是否已尝试（失败不再重试）
    // 命中快路径：acquire/release 原子读，热路径（每条命令的可用性探测）不加锁。
    std::atomic<bool> available{false};
    bool vm_missing_logged = false;
    bool class_missing_logged = false;
    bool failure_logged = false;
    JavaVM* vm = nullptr;
    jclass cls = nullptr;            // global ref: com.mcchajian.rt.command.CommandBridge
    jmethodID execute = nullptr;     // executeFromNetwork(J,Ljava/lang/String;)Ljava/lang/String;
    std::string unavailable_reason;  // 探测失败的真实原因（play_command_bridge_probe 用）
    std::uint64_t calls = 0;
    std::uint64_t failures = 0;
};

CommandBridgeJni& command_bridge_jni() {
    static CommandBridgeJni state;
    return state;
}

void command_bridge_note_exception(JNIEnv* env, const char* what) {
    if (env == nullptr || env->ExceptionCheck() != JNI_TRUE) {
        return;
    }
    CommandBridgeJni& jni = command_bridge_jni();
    ++jni.failures;
    if (!jni.failure_logged) {
        jni.failure_logged = true;
        log_net("command bridge: Java exception in %s -> describe + clear "
                "(subsequent exceptions counted only)", what);
        env->ExceptionDescribe();
    }
    env->ExceptionClear();
}

/** Attach 当前连接线程（若需要）。成功返回 env 并写 attached。 */
JNIEnv* command_bridge_attach(CommandBridgeJni& jni, bool& attached) {
    attached = false;
    if (jni.vm == nullptr) {
        return nullptr;
    }
    JNIEnv* env = nullptr;
    const jint rc = jni.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8);
    if (rc == JNI_OK && env != nullptr) {
        return env;
    }
    if (rc != JNI_EDETACHED) {
        return nullptr;
    }
    if (jni.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
        env == nullptr) {
        return nullptr;
    }
    attached = true;
    return env;
}

void command_bridge_detach(CommandBridgeJni& jni, bool attached) {
    if (attached && jni.vm != nullptr) {
        (void)jni.vm->DetachCurrentThread();
    }
}

/** 解析 CommandBridge 类与 executeFromNetwork 静态方法（成功缓存 global ref）。 */
bool command_bridge_ensure() {
    CommandBridgeJni& jni = command_bridge_jni();
    // 快路径：已解析 → 一次 acquire 原子读（每条命令的可用性探测不加锁）。
    if (jni.available.load(std::memory_order_acquire)) {
        return true;
    }
    std::lock_guard<std::mutex> guard(jni.init_mutex);
    if (jni.available.load(std::memory_order_acquire)) {
        return true;
    }
    if (jni.init_tried) {
        return false;
    }
    const JniGetCreatedJavaVmsFn get_created_vms = resolve_get_created_java_vms();
    JavaVM* vm = nullptr;
    jsize vm_count = 0;
    if (get_created_vms == nullptr ||
        get_created_vms(&vm, 1, &vm_count) != JNI_OK || vm_count < 1 ||
        vm == nullptr) {
        // JVM 尚未创建：不置 init_tried，下一次命令时重试（仅记一次日志）。
        jni.unavailable_reason =
            "JVM 尚未创建（JNI_GetCreatedJavaVMs 无 VM）：命令无法 upcall "
            "com.mcchajian.rt.command.CommandBridge.executeFromNetwork";
        if (!jni.vm_missing_logged) {
            jni.vm_missing_logged = true;
            log_net("command bridge: JVM not created yet (network commands report "
                    "'not executed' until it is)");
        }
        return false;
    }
    jni.vm = vm;
    jni.init_tried = true;  // 从这里起失败也不再重试（类/方法签名是编译期常量）

    bool attached = false;
    JNIEnv* env = command_bridge_attach(jni, attached);
    if (env == nullptr) {
        jni.unavailable_reason = "AttachCurrentThread 失败（JNI 通道不可用）";
        log_net("command bridge: AttachCurrentThread failed; network commands report "
                "'not executed'");
        return false;
    }
    jclass local = env->FindClass("com/mcchajian/rt/command/CommandBridge");
    if (local == nullptr) {
        command_bridge_note_exception(env, "FindClass(CommandBridge)");
        jni.unavailable_reason =
            "类 com.mcchajian.rt.command.CommandBridge 不在 classpath 上"
            "（FindClass 失败；Java 侧命令子系统类缺失）";
        if (!jni.class_missing_logged) {
            jni.class_missing_logged = true;
            log_net("command bridge: class com.mcchajian.rt.command.CommandBridge NOT found "
                    "on classpath; network commands report 'not executed' (no fabricated "
                    "execution)");
        }
        command_bridge_detach(jni, attached);
        return false;
    }
    jni.cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (jni.cls == nullptr) {
        command_bridge_note_exception(env, "NewGlobalRef(CommandBridge)");
        jni.unavailable_reason = "NewGlobalRef(CommandBridge) 失败";
        command_bridge_detach(jni, attached);
        return false;
    }
    // 描述符由 javap -s 实测导出：(JLjava/lang/String;)Ljava/lang/String;
    jni.execute = env->GetStaticMethodID(
        jni.cls, "executeFromNetwork", "(JLjava/lang/String;)Ljava/lang/String;");
    if (jni.execute == nullptr) {
        command_bridge_note_exception(env, "GetStaticMethodID(executeFromNetwork)");
        jni.unavailable_reason =
            "方法 com.mcchajian.rt.command.CommandBridge.executeFromNetwork"
            "(JLjava/lang/String;)Ljava/lang/String; 不存在（Java 侧方法签名不匹配）";
        log_net("command bridge: method executeFromNetwork(JLjava/lang/String;)"
                "Ljava/lang/String; NOT found; network commands report 'not executed'");
        command_bridge_detach(jni, attached);
        return false;
    }
    jni.available.store(true, std::memory_order_release);
    jni.unavailable_reason.clear();
    log_net("command bridge ready: class=com.mcchajian.rt.command.CommandBridge "
            "method=executeFromNetwork (JLjava/lang/String;)Ljava/lang/String; "
            "(network commands execute on tick thread)");
    command_bridge_detach(jni, attached);
    return true;
}

/**
 * 调 Java CommandBridge.executeFromNetwork（连接线程入队 → tick 线程执行 → 回填）。
 *
 * @param sender  执行者连接槽（entity_id 用于解析 Java 侧真实 McPlayer；空 = 控制台）
 * @param command 命令行（不含前导 '/'，如 "gamemode creative"）
 * @param out_reply 回执文本（多行 '\n' 分隔；可能为空串 = 已执行无输出）
 * @param why     失败原因（未执行时）
 * @return true = Java 已执行（out_reply 有效）；false = 未执行（桥不可用/超时/JNI 异常）
 */
bool command_execute_via_bridge(const PlaySlotPtr& sender, const std::string& command,
                                std::string& out_reply, std::string& why) {
    out_reply.clear();
    CommandBridgeJni& jni = command_bridge_jni();
    if (!command_bridge_ensure()) {
        why = jni.unavailable_reason.empty()
                  ? "命令执行桥未就绪（FindClass/GetStaticMethodID 失败且未记录原因）"
                  : jni.unavailable_reason;
        return false;
    }
    bool attached = false;
    JNIEnv* env = command_bridge_attach(jni, attached);
    if (env == nullptr) {
        ++jni.failures;
        why = "JNI AttachCurrentThread 失败（命令未执行）";
        return false;
    }
    ++jni.calls;
    const jlong sender_id = sender ? static_cast<jlong>(sender->entity_id) : 0LL;
    jstring js_command = chat_new_string(env, command);
    if (env->ExceptionCheck() == JNI_TRUE || js_command == nullptr) {
        command_bridge_note_exception(env, "NewString(command)");
        why = "UTF-8→UTF-16 NewString(command) 失败（命令未执行）";
        command_bridge_detach(jni, attached);
        return false;
    }
    jstring result = static_cast<jstring>(env->CallStaticObjectMethod(
        jni.cls, jni.execute, sender_id, js_command));
    bool ok = false;
    if (env->ExceptionCheck() == JNI_TRUE) {
        command_bridge_note_exception(env, "CommandBridge.executeFromNetwork");
        why = "Java 侧 executeFromNetwork 抛异常（命令未执行）";
    } else if (result == nullptr) {
        // Java 返回 null = 未执行（tick 线程未运行/超时/队列满）：如实报告，不假成功。
        ++jni.failures;
        why = "Java executeFromNetwork 返回 null（tick 线程未运行/超时/队列满：命令未执行）";
    } else {
        out_reply = chat_read_string(env, result);
        ok = true;
    }
    if (result != nullptr) {
        env->DeleteLocalRef(result);
    }
    if (js_command != nullptr) {
        env->DeleteLocalRef(js_command);
    }
    command_bridge_detach(jni, attached);
    return ok;
}

// ---------------------------------------------------------------------------
//  L-P2-04：玩家生命周期 JNI upcall → Java 侧 PlayerRegistry
//
//  需求：C++ 连接线程在「进入 PLAY / 移动被接受 / 断开」三个真实时间点通知 Java
//  com.mcchajian.rt.player.PlayerRegistry.onJoin/onMove/onLeave，让 Java 拥有每个
//  连接一个独立 McPlayer（否则所有连接共享一个合成句柄 -> 私聊/标题/BossBar/
//  计分板广播、背包串台、event.getPlayer() 恒为同一人）。
//
//  方向说明（为什么不加 NativeBridge native 方法）：JNI native 方法 = **Java → C++**；
//  本需求是 **C++ → Java**（Java 侧是被调用的普通静态方法 onJoin/onMove/onLeave）。
//  这类调用不需要 RegisterNatives（加进去只会是零调用者的死 native，并让绑定计数漂移）。
//
//  与 InventoryJni / ChatJni 同款：JNI_GetCreatedJavaVMs + AttachCurrentThread 取 env，
//  类/方法 ID 解析一次后缓存 global ref；Java 异常 → describe 一次 + clear 并计数，
//  绝不把"通道失败"伪装成"已注册"。
//
//  **线程约束（硬）**：只允许从**连接线程**调用。连接线程进入 PLAY 后整段保持
//  attached（inventory_thread_attach），因此这里的 attach 只在 JVM 尚未创建（宿主启动
//  窗口）时失败；失败不静默也不丢：PlayRuntime.player_java_registered=false，首次
//  Move 被接受前重试 join（JVM 一定已创建）。
// ---------------------------------------------------------------------------
struct PlayerRegistryJni {
    std::mutex init_mutex;
    bool init_tried = false;        // 类/方法解析是否已尝试（失败不再重试）
    bool available = false;         // 解析成功
    bool vm_missing_logged = false;
    bool class_missing_logged = false;
    JavaVM* vm = nullptr;
    jclass cls = nullptr;           // global ref
    jmethodID on_join = nullptr;    // (ILjava/lang/String;[BDDD)V
    jmethodID on_move = nullptr;    // (IDDDFF)Z —— 返回"插件是否取消本次移动"
    jmethodID on_join_with_mode = nullptr; // (ILjava/lang/String;[BDDDI)V
    jmethodID on_join_with_rotation = nullptr; // (ILjava/lang/String;[BDDDIFF)V
    jmethodID on_leave = nullptr;   // (I)V
    // fix-reconnect-state（A3）：playerdata 背包 ↔ Java 真实背包
    jmethodID apply_inventory = nullptr;   // (ILjava/lang/String;)I
    jmethodID saved_inventory = nullptr;   // (I)Ljava/lang/String;
    // fix-reconnect-state（a2-dead-v2）：playerdata 血量/饥饿/经验 → Java 真实状态
    jmethodID apply_stats = nullptr;       // (ILjava/lang/String;)I
    jmethodID apply_recipe_book = nullptr; // (I[B)V
    jmethodID saved_recipe_book = nullptr; // (I)[B
    jmethodID on_play_ready = nullptr;     // (I)V
    jmethodID update_recipe_book_settings = nullptr; // (IIZZ)V
    jmethodID mark_recipe_book_seen = nullptr;       // (II)V
    jmethodID request_advancement_tab = nullptr;    // (ILjava/lang/String;)V
    std::uint64_t joins = 0;
    std::uint64_t moves = 0;
    std::uint64_t move_cancels = 0; // onMove 返回 true（PlayerMoveEvent 取消）的次数
    std::uint64_t leaves = 0;
    std::uint64_t skipped = 0;      // JVM 未就绪/类缺失导致的跳过数（join 会重试）
    std::uint64_t failures = 0;
    bool failure_logged = false;
};

PlayerRegistryJni& player_registry_jni() {
    static PlayerRegistryJni state;
    return state;
}

void player_registry_note_exception(JNIEnv* env, const char* what) {
    if (env == nullptr || env->ExceptionCheck() != JNI_TRUE) {
        return;
    }
    PlayerRegistryJni& jni = player_registry_jni();
    ++jni.failures;
    if (!jni.failure_logged) {
        jni.failure_logged = true;
        log_net("player registry bridge: Java exception in %s -> describe + clear "
                "(subsequent exceptions counted only)", what);
        env->ExceptionDescribe();
    }
    env->ExceptionClear();
}

/** Attach 当前线程（若需要）。成功返回 env 并写 attached。 */
JNIEnv* player_registry_attach(PlayerRegistryJni& jni, bool& attached) {
    attached = false;
    if (jni.vm == nullptr) {
        return nullptr;
    }
    JNIEnv* env = nullptr;
    const jint rc = jni.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8);
    if (rc == JNI_OK && env != nullptr) {
        return env;
    }
    if (rc != JNI_EDETACHED) {
        return nullptr;
    }
    if (jni.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
        env == nullptr) {
        return nullptr;
    }
    attached = true;
    return env;
}

void player_registry_detach(PlayerRegistryJni& jni, bool attached) {
    if (attached && jni.vm != nullptr) {
        (void)jni.vm->DetachCurrentThread();
    }
}

/** 解析 PlayerRegistry 类与三个静态方法（成功后 available=true 并缓存 global ref）。 */
bool player_registry_jni_ensure() {
    PlayerRegistryJni& jni = player_registry_jni();
    std::lock_guard<std::mutex> guard(jni.init_mutex);
    if (jni.available) {
        return true;
    }
    if (jni.init_tried) {
        return false;
    }
    const JniGetCreatedJavaVmsFn get_created_vms = resolve_get_created_java_vms();
    JavaVM* vm = nullptr;
    jsize vm_count = 0;
    if (get_created_vms == nullptr ||
        get_created_vms(&vm, 1, &vm_count) != JNI_OK || vm_count < 1 ||
        vm == nullptr) {
        // JVM 尚未创建：不置 init_tried，下一次（join 重试/move）再试（只记一次日志）。
        if (!jni.vm_missing_logged) {
            jni.vm_missing_logged = true;
            log_net("player registry bridge: JVM not created yet (join retried on first "
                    "accepted move)");
        }
        return false;
    }
    jni.vm = vm;
    jni.init_tried = true;  // 从这里起失败也不再重试（类/方法签名是编译期常量）

    bool attached = false;
    JNIEnv* env = player_registry_attach(jni, attached);
    if (env == nullptr) {
        log_net("player registry bridge: AttachCurrentThread failed; per-player identity "
                "NOT registered (all players fall back to the synthetic handle)");
        return false;
    }
    jclass local = env->FindClass("com/mcchajian/rt/player/PlayerRegistry");
    if (local == nullptr) {
        player_registry_note_exception(env, "FindClass(PlayerRegistry)");
        if (!jni.class_missing_logged) {
            jni.class_missing_logged = true;
            log_net("player registry bridge: class com.mcchajian.rt.player.PlayerRegistry "
                    "NOT found on classpath; per-player identity NOT registered (all "
                    "connections fall back to the synthetic handle)");
        }
        player_registry_detach(jni, attached);
        return false;
    }
    jni.cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (jni.cls == nullptr) {
        player_registry_note_exception(env, "NewGlobalRef(PlayerRegistry)");
        player_registry_detach(jni, attached);
        return false;
    }
    struct MethodSpec {
        const char* name;
        const char* signature;
        jmethodID* slot;
    };
    const MethodSpec specs[] = {
        {"onJoin", "(ILjava/lang/String;[BDDD)V", &jni.on_join},
        {"onMove", "(IDDDFF)Z", &jni.on_move},
        {"onLeave", "(I)V", &jni.on_leave},
        // fix-reconnect-state（A3）
        {"applySavedInventory", "(ILjava/lang/String;)I", &jni.apply_inventory},
        {"savedInventory", "(I)Ljava/lang/String;", &jni.saved_inventory},
        // fix-reconnect-state（a2-dead-v2）
        {"applySavedStats", "(ILjava/lang/String;)I", &jni.apply_stats},
    };
    for (const MethodSpec& spec : specs) {
        *spec.slot = env->GetStaticMethodID(jni.cls, spec.name, spec.signature);
        if (*spec.slot == nullptr) {
            log_net("player registry bridge: method %s%s NOT found; per-player identity "
                    "NOT registered", spec.name, spec.signature);
            player_registry_note_exception(env, spec.name);
            player_registry_detach(jni, attached);
            return false;
        }
    }
    const MethodSpec optional_specs[] = {
        {"onJoin", "(ILjava/lang/String;[BDDDI)V", &jni.on_join_with_mode},
        {"onJoin", "(ILjava/lang/String;[BDDDIFF)V", &jni.on_join_with_rotation},
        {"applySavedRecipeBook", "(I[B)V", &jni.apply_recipe_book},
        {"savedRecipeBook", "(I)[B", &jni.saved_recipe_book},
        {"onPlayReady", "(I)V", &jni.on_play_ready},
        {"updateRecipeBookSettings", "(IIZZ)V", &jni.update_recipe_book_settings},
        {"markRecipeBookSeen", "(II)V", &jni.mark_recipe_book_seen},
        {"requestAdvancementTab", "(ILjava/lang/String;)V", &jni.request_advancement_tab},
    };
    for (const MethodSpec& spec : optional_specs) {
        *spec.slot = env->GetStaticMethodID(jni.cls, spec.name, spec.signature);
        if (env->ExceptionCheck() == JNI_TRUE) {
            env->ExceptionClear();
        }
    }
    jni.available = true;
    log_net("player registry bridge ready: class=com.mcchajian.rt.player.PlayerRegistry "
            "(6 static methods cached: onJoin/onMove/onLeave/applySavedInventory/"
            "savedInventory/applySavedStats)");
    player_registry_detach(jni, attached);
    return true;
}

/** UUID 是否可用（16 字节全零 = 不可用；不伪造 UUID）。 */
bool player_registry_uuid_valid(const std::uint8_t uuid[16]) {
    if (uuid == nullptr) {
        return false;
    }
    for (int i = 0; i < 16; ++i) {
        if (uuid[i] != 0U) {
            return true;
        }
    }
    return false;
}

/** 真实玩家进入 PLAY → PlayerRegistry.onJoin（Java 侧创建/注册独立 McPlayer）。 */
bool player_registry_on_join(int entity_id, const std::string& name,
                             const std::uint8_t uuid[16], double x, double y, double z,
                             int gamemode, float yaw, float pitch) {
    PlayerRegistryJni& jni = player_registry_jni();
    if (entity_id <= 0 || name.empty()) {
        return false;
    }
    if (!player_registry_jni_ensure()) {
        ++jni.skipped;
        return false;
    }
    bool attached = false;
    JNIEnv* env = player_registry_attach(jni, attached);
    if (env == nullptr) {
        ++jni.skipped;
        return false;
    }
    jstring js_name = env->NewStringUTF(name.c_str());
    jbyteArray js_uuid = nullptr;
    bool ok = true;
    if (env->ExceptionCheck() == JNI_TRUE || js_name == nullptr) {
        player_registry_note_exception(env, "NewStringUTF(player name)");
        ok = false;
    } else if (player_registry_uuid_valid(uuid)) {
        js_uuid = env->NewByteArray(16);
        if (js_uuid == nullptr) {
            player_registry_note_exception(env, "NewByteArray(uuid)");
            ok = false;
        } else {
            env->SetByteArrayRegion(js_uuid, 0, 16,
                                    reinterpret_cast<const jbyte*>(uuid));
            if (env->ExceptionCheck() == JNI_TRUE) {
                player_registry_note_exception(env, "SetByteArrayRegion(uuid)");
                ok = false;
            }
        }
    }
    if (ok) {
        if (jni.on_join_with_rotation) {
            env->CallStaticVoidMethod(jni.cls, jni.on_join_with_rotation, static_cast<jint>(entity_id),
                js_name, js_uuid, static_cast<jdouble>(x), static_cast<jdouble>(y),
                static_cast<jdouble>(z), static_cast<jint>(gamemode), yaw, pitch);
        } else if (jni.on_join_with_mode) {
            env->CallStaticVoidMethod(jni.cls, jni.on_join_with_mode, static_cast<jint>(entity_id),
                js_name, js_uuid, static_cast<jdouble>(x), static_cast<jdouble>(y),
                static_cast<jdouble>(z), static_cast<jint>(gamemode));
        } else {
            env->CallStaticVoidMethod(jni.cls, jni.on_join, static_cast<jint>(entity_id),
                js_name, js_uuid, static_cast<jdouble>(x), static_cast<jdouble>(y),
                static_cast<jdouble>(z));
        }
        if (env->ExceptionCheck() == JNI_TRUE) {
            player_registry_note_exception(env, "PlayerRegistry.onJoin");
            ok = false;
        }
    }
    if (js_uuid != nullptr) {
        env->DeleteLocalRef(js_uuid);
    }
    if (js_name != nullptr) {
        env->DeleteLocalRef(js_name);
    }
    player_registry_detach(jni, attached);
    if (ok) {
        ++jni.joins;
    } else {
        ++jni.skipped;
    }
    return ok;
}

/**
 * 真实玩家移动（服务端已接受该包）→ PlayerRegistry.onMove。
 *
 * <p>Java 侧在同一调用里写该玩家自己的池槽 + <b>同步派发</b> PlayerMoveEvent；返回
 * 值 = 插件是否取消本次移动（取消时 Java 已把池槽坐标回滚到写前位置）。调用方
 * （{@code handle_play_move}）在取消时必须回退服务端局部位置并发 0x7B 回拉客户端。
 *
 * <p>JNI 通道失败（JVM 未就绪/Java 异常）返回 false（按"未取消"继续），但异常会
 * 记录+计数（{@link player_registry_note_exception}），绝不静默伪装成已派发。
 */
bool player_registry_on_move(int entity_id, double x, double y, double z, float yaw,
                             float pitch) {
    PlayerRegistryJni& jni = player_registry_jni();
    if (entity_id <= 0) {
        return false;
    }
    if (!player_registry_jni_ensure()) {
        return false;  // join 处已记录"JVM 未就绪"（高频路径不再刷日志）
    }
    bool attached = false;
    JNIEnv* env = player_registry_attach(jni, attached);
    if (env == nullptr) {
        return false;
    }
    const jboolean cancelled =
        env->CallStaticBooleanMethod(jni.cls, jni.on_move, static_cast<jint>(entity_id),
                                     static_cast<jdouble>(x), static_cast<jdouble>(y),
                                     static_cast<jdouble>(z), static_cast<jfloat>(yaw),
                                     static_cast<jfloat>(pitch));
    if (env->ExceptionCheck() == JNI_TRUE) {
        player_registry_note_exception(env, "PlayerRegistry.onMove");
        player_registry_detach(jni, attached);
        return false;
    }
    if (cancelled == JNI_TRUE) {
        ++jni.move_cancels;
    } else {
        ++jni.moves;
    }
    player_registry_detach(jni, attached);
    return cancelled == JNI_TRUE;
}

/** 真实玩家断开 → PlayerRegistry.onLeave（注销 + InventoryBridge.unregisterForPlayer）。 */
void player_registry_on_leave(int entity_id) {
    PlayerRegistryJni& jni = player_registry_jni();
    if (entity_id <= 0) {
        return;
    }
    if (!player_registry_jni_ensure()) {
        return;  // 从未注册（join 也没成功）：无需注销
    }
    bool attached = false;
    JNIEnv* env = player_registry_attach(jni, attached);
    if (env == nullptr) {
        return;
    }
    env->CallStaticVoidMethod(jni.cls, jni.on_leave, static_cast<jint>(entity_id));
    if (env->ExceptionCheck() == JNI_TRUE) {
        player_registry_note_exception(env, "PlayerRegistry.onLeave");
    } else {
        ++jni.leaves;
    }
    player_registry_detach(jni, attached);
}

// This bridge carries the disk NBT compound payload on the connection thread.
// A failed restore must prevent a later Java default from replacing the disk snapshot.
bool player_registry_apply_saved_recipe_book(int entity_id) {
    PlayerRegistryJni& jni = player_registry_jni();
    if (!player_registry_jni_ensure() || jni.apply_recipe_book == nullptr) {
        return false;
    }
    const std::uint8_t* data = nullptr;
    std::size_t size = 0;
    if (mc_playerdata_session_active()) {
        const int rc = mc_playerdata_session_read_recipe_book(&data, &size);
        if (rc < 0) {
            log_net("playerdata entity_id=%d recipeBook restore skipped (rc=%d); saved tag preserved",
                    entity_id, rc);
            return false;
        }
    }
    bool attached = false;
    JNIEnv* env = player_registry_attach(jni, attached);
    if (env == nullptr) {
        return false;
    }
    jbyteArray payload = nullptr;
    bool ok = true;
    if (data != nullptr) {
        const auto length = static_cast<jsize>(size);
        payload = env->NewByteArray(length);
        ok = payload != nullptr && env->ExceptionCheck() != JNI_TRUE;
        if (ok) {
            env->SetByteArrayRegion(payload, 0, length, reinterpret_cast<const jbyte*>(data));
            ok = env->ExceptionCheck() != JNI_TRUE;
        }
    }
    if (ok) {
        env->CallStaticVoidMethod(jni.cls, jni.apply_recipe_book, static_cast<jint>(entity_id), payload);
        ok = env->ExceptionCheck() != JNI_TRUE;
    }
    if (!ok) {
        player_registry_note_exception(env, "PlayerRegistry.applySavedRecipeBook");
    }
    if (payload != nullptr) {
        env->DeleteLocalRef(payload);
    }
    player_registry_detach(jni, attached);
    return ok;
}

void player_registry_on_play_ready(int entity_id) {
    PlayerRegistryJni& jni = player_registry_jni();
    if (!player_registry_jni_ensure() || jni.on_play_ready == nullptr) {
        return;
    }
    bool attached = false;
    JNIEnv* env = player_registry_attach(jni, attached);
    if (env == nullptr) {
        return;
    }
    env->CallStaticVoidMethod(jni.cls, jni.on_play_ready, static_cast<jint>(entity_id));
    player_registry_note_exception(env, "PlayerRegistry.onPlayReady");
    player_registry_detach(jni, attached);
}

// Protocol 774 PLAY serverbound (recipe_book and displayed_recipe).
constexpr std::int32_t kPlayRecipeBookSettings = 0x2D;
constexpr std::int32_t kPlayRecipeBookSeen = 0x2E;

struct RecipeBookAction {
    std::int32_t value = 0;  // Book type for settings, display ID for seen.
    std::uint8_t open = 0;
    std::uint8_t filtering = 0;
};

bool decode_recipe_book_action(const mc::net::PacketView& packet, RecipeBookAction& action) {
    mc::net::Reader reader(packet.payload, packet.length);
    using mc::net::CodecError;
    if (reader.read_varint(action.value) != CodecError::none || action.value < 0) {
        return false;
    }
    if (packet.id == kPlayRecipeBookSettings &&
        (action.value >= 4 ||
         reader.read_u8(action.open) != CodecError::none || action.open > 1 ||
         reader.read_u8(action.filtering) != CodecError::none || action.filtering > 1)) {
        return false;
    }
    return reader.empty();
}

void player_registry_recipe_book_action(int entity_id, bool settings, const RecipeBookAction& action) {
    PlayerRegistryJni& jni = player_registry_jni();
    if (!player_registry_jni_ensure()) {
        return;
    }
    const jmethodID method = settings ? jni.update_recipe_book_settings : jni.mark_recipe_book_seen;
    if (method == nullptr) {
        return;
    }
    bool attached = false;
    JNIEnv* env = player_registry_attach(jni, attached);
    if (env == nullptr) {
        return;
    }
    if (settings) {
        env->CallStaticVoidMethod(jni.cls, method, static_cast<jint>(entity_id),
                                  static_cast<jint>(action.value), static_cast<jboolean>(action.open),
                                  static_cast<jboolean>(action.filtering));
    } else {
        env->CallStaticVoidMethod(jni.cls, method, static_cast<jint>(entity_id),
                                  static_cast<jint>(action.value));
    }
    player_registry_note_exception(env, settings ? "PlayerRegistry.updateRecipeBookSettings"
                                                 : "PlayerRegistry.markRecipeBookSeen");
    player_registry_detach(jni, attached);
}

// Protocol 774 PLAY serverbound Select Advancement Tab.
constexpr std::int32_t kPlayAdvancementTab = 0x31;

bool decode_advancement_tab(const mc::net::PacketView& packet, std::string_view& id) {
    id = {};
    mc::net::Reader reader(packet.payload, packet.length);
    using mc::net::CodecError;
    std::int32_t action = 0;
    if (reader.read_varint(action) != CodecError::none || reader.position() != 1) {
        return false;
    }
    if (action == 1) {  // CLOSED_SCREEN
        return reader.empty();
    }
    if (action != 0) {  // OPENED_TAB
        return false;
    }
    std::int32_t length = 0;
    if (reader.read_varint(length) != CodecError::none || length <= 0 ||
        length > static_cast<std::int32_t>(mc::net::kMaxStringBytes)) {
        return false;
    }
    const auto size = static_cast<std::size_t>(length);
    if (reader.position() != 1 + mc::net::varint_size(static_cast<std::uint32_t>(length)) ||
        reader.remaining() != size) {
        return false;
    }
    const std::string_view key(reinterpret_cast<const char*>(reader.current()), size);
    const auto colon = key.find(':');
    if (colon == std::string_view::npos || colon == 0 || colon + 1 == size) {
        return false;
    }
    constexpr std::string_view namespace_chars = "abcdefghijklmnopqrstuvwxyz0123456789_.-";
    constexpr std::string_view path_chars = "abcdefghijklmnopqrstuvwxyz0123456789_./-";
    if (key.substr(0, colon).find_first_not_of(namespace_chars) != std::string_view::npos ||
        key.substr(colon + 1).find_first_not_of(path_chars) != std::string_view::npos) {
        return false;
    }
    id = key;
    return true;
}

void player_registry_request_advancement_tab(int entity_id, std::string_view id) {
    PlayerRegistryJni& jni = player_registry_jni();
    if (!player_registry_jni_ensure() || jni.request_advancement_tab == nullptr) {
        return;
    }
    // The decoder accepts only ASCII, which NewStringUTF takes without transcoding.
    const std::string id_string(id);
    bool attached = false;
    JNIEnv* env = player_registry_attach(jni, attached);
    if (env == nullptr) {
        return;
    }
    jstring js_id = env->NewStringUTF(id_string.c_str());
    if (js_id != nullptr && env->ExceptionCheck() != JNI_TRUE) {
        env->CallStaticVoidMethod(jni.cls, jni.request_advancement_tab,
                                  static_cast<jint>(entity_id), js_id);
    }
    player_registry_note_exception(env, "PlayerRegistry.requestAdvancementTab");
    if (js_id != nullptr) {
        env->DeleteLocalRef(js_id);
    }
    player_registry_detach(jni, attached);
}

// This upcall seals the Java session, so capture only on final disconnect.
void capture_playerdata_recipe_book(int entity_id) {
    PlayerRegistryJni& jni = player_registry_jni();
    if (!player_registry_jni_ensure() || jni.saved_recipe_book == nullptr) {
        return;
    }
    bool attached = false;
    JNIEnv* env = player_registry_attach(jni, attached);
    if (env == nullptr) {
        return;
    }
    auto payload = static_cast<jbyteArray>(env->CallStaticObjectMethod(
        jni.cls, jni.saved_recipe_book, static_cast<jint>(entity_id)));
    int rc = MC_PD_OK;
    if (env->ExceptionCheck() == JNI_TRUE) {
        player_registry_note_exception(env, "PlayerRegistry.savedRecipeBook");
    } else if (payload != nullptr) {
        const jsize length = env->GetArrayLength(payload);
        if (length <= 0) {
            rc = MC_PD_ERR_NBT;
        } else if (static_cast<std::size_t>(length) > MC_PD_RECIPE_BOOK_CAP) {
            rc = MC_PD_ERR_CAPACITY;
        } else {
            const auto size = static_cast<std::size_t>(length);
            std::unique_ptr<std::uint8_t[]> data(new (std::nothrow) std::uint8_t[size]);
            if (data == nullptr) {
                rc = MC_PD_ERR_CAPACITY;
            } else {
                env->GetByteArrayRegion(payload, 0, length, reinterpret_cast<jbyte*>(data.get()));
                if (env->ExceptionCheck() == JNI_TRUE) {
                    player_registry_note_exception(env, "GetByteArrayRegion(recipeBook)");
                } else {
                    rc = mc_playerdata_session_set_recipe_book(data.get(), size);
                }
            }
        }
    }
    if (payload != nullptr) {
        env->DeleteLocalRef(payload);
    }
    player_registry_detach(jni, attached);
    if (rc != MC_PD_OK) {
        log_net("playerdata entity_id=%d rejected Java recipeBook snapshot (rc=%d); saved tag preserved",
                entity_id, rc);
    }
}

/**
 * fix-reconnect-state（A3）：进服时把 playerdata 的背包条目写进该玩家的 Java 真实背包。
 *
 * <p>必须在**首屏背包同步（0x67/0x12）之前**调用，否则客户端拿到的是默认创造栏。
 * 条目格式见 {@code PlayerRegistry.applySavedInventory}：{@code "本地槽|物品名|数量"}
 * 换行分隔；物品名解析/物品构造全在 Java（native 不持有 item 注册表名映射）。
 *
 * @return Java 端成功写入条数；{@code -1} = 该玩家背包未登记；{@code -2} = 桥不可用
 */
int player_registry_apply_saved_inventory(int entity_id, const std::string& entries) {
    PlayerRegistryJni& jni = player_registry_jni();
    if (entity_id <= 0) {
        return -1;
    }
    if (!player_registry_jni_ensure()) {
        ++jni.skipped;
        return -2;
    }
    bool attached = false;
    JNIEnv* env = player_registry_attach(jni, attached);
    if (env == nullptr) {
        ++jni.skipped;
        return -2;
    }
    jstring js_entries = env->NewStringUTF(entries.c_str());
    if (js_entries == nullptr || env->ExceptionCheck() == JNI_TRUE) {
        player_registry_note_exception(env, "NewStringUTF(saved inventory)");
        if (js_entries != nullptr) {
            env->DeleteLocalRef(js_entries);
        }
        player_registry_detach(jni, attached);
        ++jni.skipped;
        return -2;
    }
    const jint applied = env->CallStaticIntMethod(
        jni.cls, jni.apply_inventory, static_cast<jint>(entity_id), js_entries);
    if (env->ExceptionCheck() == JNI_TRUE) {
        player_registry_note_exception(env, "PlayerRegistry.applySavedInventory");
        env->DeleteLocalRef(js_entries);
        player_registry_detach(jni, attached);
        ++jni.failures;
        return -2;
    }
    env->DeleteLocalRef(js_entries);
    player_registry_detach(jni, attached);
    return static_cast<int>(applied);
}

/**
 * fix-reconnect-state（A3）：退服时把该玩家的 Java 真实背包读成 playerdata 条目串。
 *
 * <p>必须在 {@code PlayerRegistry.onLeave} **之前**调用（onLeave 会注销 per-player
 * 背包，之后读到的就是 nullptr）。条目格式与 applySavedInventory 相同。
 *
 * @return true 且 {@code out} 已填充（可能为空串 = 背包全空）；false = 无该玩家/桥不可用
 */
bool player_registry_read_saved_inventory(int entity_id, std::string& out) {
    out.clear();
    PlayerRegistryJni& jni = player_registry_jni();
    if (entity_id <= 0) {
        return false;
    }
    if (!player_registry_jni_ensure()) {
        ++jni.skipped;
        return false;
    }
    bool attached = false;
    JNIEnv* env = player_registry_attach(jni, attached);
    if (env == nullptr) {
        ++jni.skipped;
        return false;
    }
    jstring js_text = static_cast<jstring>(env->CallStaticObjectMethod(
        jni.cls, jni.saved_inventory, static_cast<jint>(entity_id)));
    if (env->ExceptionCheck() == JNI_TRUE) {
        player_registry_note_exception(env, "PlayerRegistry.savedInventory");
        player_registry_detach(jni, attached);
        ++jni.failures;
        return false;
    }
    if (js_text == nullptr) {
        player_registry_detach(jni, attached);
        return false;  // Java 端没有该玩家的背包（已注销/未注册）
    }
    const char* chars = env->GetStringUTFChars(js_text, nullptr);
    if (chars == nullptr) {
        if (env->ExceptionCheck() == JNI_TRUE) {
            player_registry_note_exception(env, "GetStringUTFChars(saved inventory)");
        }
        env->DeleteLocalRef(js_text);
        player_registry_detach(jni, attached);
        ++jni.failures;
        return false;
    }
    out.assign(chars);
    env->ReleaseStringUTFChars(js_text, chars);
    env->DeleteLocalRef(js_text);
    player_registry_detach(jni, attached);
    return true;
}

/**
 * fix-reconnect-state（a2-dead-v2）：进服时把 playerdata 的血量/饥饿/经验写进该玩家
 * 的 Java 真实状态（{@code "health|food|saturation|progress|level|total"}）。
 *
 * <p>必须在首屏 Set Health(0x66)/Set Experience(0x65) 之前调用。
 *
 * @return Java 端 1 = 已应用 / 0 = 无或非法值 / {@code -1} = 无该玩家；
 *         {@code -2} = JNI 桥不可用（调用方保持默认，不伪造）
 */
int player_registry_apply_saved_stats(int entity_id, const std::string& stats) {
    PlayerRegistryJni& jni = player_registry_jni();
    if (entity_id <= 0) {
        return -1;
    }
    if (!player_registry_jni_ensure()) {
        ++jni.skipped;
        return -2;
    }
    bool attached = false;
    JNIEnv* env = player_registry_attach(jni, attached);
    if (env == nullptr) {
        ++jni.skipped;
        return -2;
    }
    jstring js_stats = env->NewStringUTF(stats.c_str());
    if (js_stats == nullptr || env->ExceptionCheck() == JNI_TRUE) {
        player_registry_note_exception(env, "NewStringUTF(saved stats)");
        if (js_stats != nullptr) {
            env->DeleteLocalRef(js_stats);
        }
        player_registry_detach(jni, attached);
        ++jni.skipped;
        return -2;
    }
    const jint applied = env->CallStaticIntMethod(
        jni.cls, jni.apply_stats, static_cast<jint>(entity_id), js_stats);
    if (env->ExceptionCheck() == JNI_TRUE) {
        player_registry_note_exception(env, "PlayerRegistry.applySavedStats");
        env->DeleteLocalRef(js_stats);
        player_registry_detach(jni, attached);
        ++jni.failures;
        return -2;
    }
    env->DeleteLocalRef(js_stats);
    player_registry_detach(jni, attached);
    return static_cast<int>(applied);
}

// ---------------------------------------------------------------------------
//  fix-reconnect-state（A2/A3/A4）：playerdata 存档状态 ↔ 进服首帧 / 退服写回
// ---------------------------------------------------------------------------

/**
 * A2：把 playerdata 的 Pos/Rotation 应用到进服首帧位置。
 *
 * <p>不改 {@code session.spawn_*}：0x5F Set Default Spawn Position 与重生用**世界
 * 出生点**（vanilla 语义），而 0x46 Synchronize Player Position 用玩家自己的存档
 * 位置。PlaySession 的 {@code start_*} 与 {@code spawn_*} 分离（play_state.h）。
 * 区块中心也按存档位置取，否则首屏只发 (0,0) 周围区块（远处玩家会掉进虚空）。
 *
 * @return true = 已采纳存档位置；false = 无 Pos/非法（保持出生点，旧行为不变）
 */
bool apply_playerdata_start_state(mc::net::PlaySession& session,
                                  const mc_player_profile& profile,
                                  std::uint64_t conn_index) {
    // fix-gm-reconn-give（1.7 唯一功能缺口）：playerGameType 必须采纳 —— 否则
    // /gamemode 改过之后退服写档的 playerGameType 正确、但重连 Join Game 仍用
    // server.properties 的默认模式（0x30 worldState.gamemode），玩家"重连回到创造"。
    // 只采纳 vanilla GameType 的合法枚举 0..3；非法值/无该字段 = 保持会话默认（不猜）。
    //
    // **放在 has_pos 早退之前**（边界正确性）：模式与坐标是两个独立字段，只有
    // playerGameType 而没有 Pos 的档案也必须采纳模式（否则重连仍回默认模式）。
    if (profile.has_game_type) {
        if (profile.game_type >= 0 && profile.game_type <= 3) {
            session.gamemode = profile.game_type;
            log_net("play conn=%llu reconnect state: playerdata playerGameType=%d -> "
                    "session.gamemode=%d（Join Game(0x30) 与首屏 abilities(0x3E) 用存档模式）",
                    static_cast<unsigned long long>(conn_index), profile.game_type,
                    session.gamemode);
        } else {
            log_net("play conn=%llu reconnect state: playerdata playerGameType=%d 非法"
                    "（不在 0..3）→ 保持 server.properties 会话模式 %d（不把坏值发给客户端）",
                    static_cast<unsigned long long>(conn_index), profile.game_type,
                    session.gamemode);
        }
    }
    if (!profile.has_pos) {
        return false;
    }
    const double x = profile.pos[0];
    const double y = profile.pos[1];
    const double z = profile.pos[2];
    const bool finite = std::isfinite(x) && std::isfinite(y) && std::isfinite(z);
    const bool in_world = std::fabs(x) <= 30000000.0 && std::fabs(z) <= 30000000.0 &&
                          y >= -4096.0 && y <= 4096.0;
    if (!finite || !in_world) {
        log_net("play conn=%llu playerdata Pos=(%.2f,%.2f,%.2f) 非法（非有限/越界）→ "
                "回退世界出生点 (%.2f,%.2f,%.2f)（不把坏坐标发给客户端）",
                static_cast<unsigned long long>(conn_index), x, y, z, session.spawn_x,
                session.spawn_y, session.spawn_z);
        return false;
    }
    session.start_x = x;
    session.start_y = y;
    session.start_z = z;
    if (profile.has_rotation && std::isfinite(profile.rotation[0]) &&
        std::isfinite(profile.rotation[1])) {
        session.start_yaw = static_cast<float>(profile.rotation[0]);
        session.start_pitch = static_cast<float>(profile.rotation[1]);
    }
    // 首屏区块中心 = 存档位置所在区块（与 Paper 一致：update_view_position 跟玩家）。
    session.center_cx = static_cast<int>(std::floor(x / 16.0));
    session.center_cz = static_cast<int>(std::floor(z / 16.0));
    // B2：playerdata 的 Dimension 决定进服维度（0=overworld / 1=the_nether / 2=the_end）。
    if (profile.has_dimension && profile.dimension_id >= 0 && profile.dimension_id <= 2) {
        session.dimension = profile.dimension_id;
    }
    log_net("play conn=%llu reconnect state: playerdata Dimension=%d (%s) "
            "Pos=(%.2f,%.2f,%.2f) "
            "Rotation=(%.2f,%.2f) -> start=(%.2f,%.2f,%.2f) center=(%d,%d) "
            "[0x46 用存档位置；0x5F 仍是世界出生点]",
            static_cast<unsigned long long>(conn_index), session.dimension,
            mc::net::play_dimension_name(session.dimension), x, y, z,
            profile.rotation[0], profile.rotation[1], session.start_x, session.start_y,
            session.start_z, session.center_cx, session.center_cz);
    return true;
}

/** Serialize the loaded item projection and whether its NBT confirmed a prototype. */
std::string playerdata_inventory_entries(const mc_player_profile& profile) {
    const auto prototype_slots = mc_playerdata_session_prototype_slots();
    std::string out;
    for (int i = 0; i < profile.inventory_count; ++i) {
        const mc_pd_item& item = profile.inventory[i];
        if (item.count <= 0 || item.item_id[0] == '\0') {
            continue;
        }
        if (!out.empty()) {
            out.push_back('\n');
        }
        out += std::to_string(item.local_slot);
        out.push_back('|');
        out += item.item_id;
        out.push_back('|');
        out += std::to_string(item.count);
        const bool prototype = (prototype_slots & (std::uint64_t{1} << item.local_slot)) != 0;
        std::size_t payload_size = 0;
        const auto* payload = mc_playerdata_session_inventory_payload(item.local_slot, &payload_size);
        if (payload_size == 0) {
            out += prototype ? "|1" : "|0";
        } else {
            constexpr char hex[] = "0123456789abcdef";
            out += "|h";
            out.reserve(out.size() + 2 * payload_size);
            for (std::size_t index = 0; index < payload_size; ++index) {
                const auto byte = payload[index];
                out.push_back(hex[byte >> 4]);
                out.push_back(hex[byte & 15]);
            }
        }
    }
    return out;
}

// Parse and validate the whole Java snapshot before replacing any session state.
int capture_playerdata_inventory(std::string_view text) {
    std::array<mc_pd_item, MC_PD_INVENTORY_SLOTS> items{};
    std::array<const std::uint8_t*, MC_PD_INVENTORY_SLOTS> payloads{};
    std::array<std::size_t, MC_PD_INVENTORY_SLOTS> sizes{};
    std::array<std::vector<std::uint8_t>, MC_PD_INVENTORY_SLOTS> decoded;
    mc_player_profile original{};
    bool have_original = false;
    bool legacy = false;
    bool modern = false;
    int entries = 0;
    std::uint64_t seen = 0;
    const auto parse_int = [](std::string_view field, int& value) {
        const auto result = std::from_chars(field.data(), field.data() + field.size(), value);
        return result.ec == std::errc{} && result.ptr == field.data() + field.size();
    };
    const auto nibble = [](char digit) {
        if (digit >= '0' && digit <= '9') return digit - '0';
        if (digit >= 'a' && digit <= 'f') return digit - 'a' + 10;
        return -1;
    };
    while (!text.empty()) {
        const auto end = text.find('\n');
        auto line = text.substr(0, end);
        text.remove_prefix(end == text.npos ? text.size() : end + 1);
        if (entries == MC_PD_INVENTORY_SLOTS) return MC_PD_ERR_CAPACITY;
        const auto p1 = line.find('|');
        if (p1 == line.npos) return MC_PD_ERR_NBT;
        const auto p2 = line.find('|', p1 + 1);
        if (p2 == line.npos) return MC_PD_ERR_NBT;
        const auto p3 = line.find('|', p2 + 1);
        const auto id = line.substr(p1 + 1, p2 - p1 - 1);
        const auto count_text = line.substr(p2 + 1, p3 == line.npos ? line.npos : p3 - p2 - 1);
        auto& item = items[entries];
        if (!parse_int(line.substr(0, p1), item.local_slot) || item.local_slot < 0 ||
            item.local_slot >= MC_PD_INVENTORY_SLOTS || !parse_int(count_text, item.count) ||
            item.count <= 0 || item.count > 127 || id.empty() || id.size() >= sizeof(item.item_id)) {
            return MC_PD_ERR_NBT;
        }
        const auto bit = std::uint64_t{1} << item.local_slot;
        if (seen & bit) return MC_PD_ERR_NBT;
        seen |= bit;
        std::memcpy(item.item_id, id.data(), id.size());
        if (p3 == line.npos) {
            legacy = true;
        } else {
            modern = true;
            const auto field = line.substr(p3 + 1);
            if (field == "0") {
                if (!have_original) {
                    if (mc_playerdata_session_snapshot(&original) != 1) return MC_PD_ERR_STATE;
                    have_original = true;
                }
                const mc_pd_item* begin = original.inventory;
                const mc_pd_item* limit = begin + original.inventory_count;
                const auto* before = std::find_if(begin, limit, [&](const mc_pd_item& row) {
                    return row.local_slot == item.local_slot && id == row.item_id && row.count == item.count;
                });
                if (before == limit) return MC_PD_ERR_NBT;
                payloads[entries] = mc_playerdata_session_inventory_payload(item.local_slot, &sizes[entries]);
            } else if (field.starts_with('h')) {
                const auto hex = field.substr(1);
                if (hex.empty() || (hex.size() & 1) != 0 || hex.size() / 2 > 2 * 1024 * 1024) {
                    return MC_PD_ERR_NBT;
                }
                auto& bytes = decoded[entries];
                bytes.reserve(hex.size() / 2);
                for (std::size_t i = 0; i < hex.size(); i += 2) {
                    const int high = nibble(hex[i]);
                    const int low = nibble(hex[i + 1]);
                    if (high < 0 || low < 0) return MC_PD_ERR_NBT;
                    bytes.push_back(static_cast<std::uint8_t>((high << 4) | low));
                }
                payloads[entries] = bytes.data();
                sizes[entries] = bytes.size();
            } else if (field != "1") {
                return MC_PD_ERR_NBT;
            }
        }
        ++entries;
    }
    if (legacy && modern) return MC_PD_ERR_NBT;
    const int rc = legacy ? mc_playerdata_session_set_inventory(items.data(), entries)
                          : mc_playerdata_session_set_inventory_payloads(items.data(), entries,
                                                                         payloads.data(), sizes.data());
    return rc == MC_PD_OK ? entries : rc;
}

/**
 * a2-dead-v2：playerdata 血量/饥饿/经验 → Java 状态串。
 *
 * <p>格式与 {@code com.mcchajian.rt.Bootstrap#networkPlayerStats} 完全相同：
 * {@code "health|food|saturation|progress|level|total"}（分隔符 '|'）。
 */
std::string playerdata_stats_text(const mc_player_profile& profile) {
    const double health = profile.has_health ? profile.health : 20.0;
    const int food = profile.has_food_level ? profile.food_level : 20;
    const double saturation = profile.has_food_saturation ? profile.food_saturation : 5.0;
    const double progress = profile.has_xp_p ? profile.xp_p : 0.0;
    const int level = profile.has_xp_level ? profile.xp_level : 0;
    const int total = profile.has_xp_total ? profile.xp_total : 0;
    char text[192];
    std::snprintf(text, sizeof(text), "%.6f|%d|%.6f|%.6f|%d|%d", health, food, saturation,
                  progress, level, total);
    return std::string(text);
}

/** a2-dead-v2：解析 {@code "health|food|sat|progress|level|total"}（严格 6 字段）。 */
bool parse_player_stats_text(const std::string& text, double* health, int* food,
                             double* saturation, double* progress, int* level,
                             int* total) {
    if (text.empty() || health == nullptr || food == nullptr || saturation == nullptr ||
        progress == nullptr || level == nullptr || total == nullptr) {
        return false;
    }
    char extra = 0;
    const int matched = std::sscanf(text.c_str(), "%lf|%d|%lf|%lf|%d|%d%c", health, food,
                                    saturation, progress, level, total, &extra);
    return matched == 6;  // 7 = 尾部还有多余字节（拒绝，不猜测）
}

// ---------------------------------------------------------------------------
//  仲裁真错误 #4：世界边界逐连接 InitializeBorder(0x2A)
//
//  故障现场（仲裁报告 §2.1#4）：Java McWorldBorder.joinSyncTick 的 initialSyncDone
//  是**进程级** boolean —— 只有第 1 个进服的连接收到 0x2A；第 2+ 个玩家进 PLAY 时
//  客户端边界一直停在默认值（29999984），与服务器边界状态不一致。
//
//  修复方式（authority 在 Java，native 只做进服接线）：每个连接登记 PlaySlot 后，
//  由该连接线程 upcall com.mcchajian.rt.bukkit.McWorldBorder.sendInitialToPlayer(I)I
//  —— Java 侧把**当前真实边界状态**编码成 0x2A，经既有 NativeBridge.sendPlayPacket
//  单发给 entity_id（只写那一个连接），并置位 tick 兜底标志（不再对同批连接重复广播）。
//  native 不编码边界状态（state 权威在 Java McWorldBorder；不复制第二份）。
//
//  与 PlayerRegistryJni 同款约束：只从连接线程调用；AttachCurrentThread 成对；
//  Java 异常 describe 一次 + clear；JVM/类缺失明确记日志、不伪造发包。
// ---------------------------------------------------------------------------
struct WorldBorderJni {
    std::mutex init_mutex;
    bool init_tried = false;
    bool available = false;
    bool class_missing_logged = false;
    JavaVM* vm = nullptr;
    jclass cls = nullptr;
    jmethodID send_initial = nullptr;   // (I)I
    std::uint64_t sent_packets = 0;
    std::uint64_t zero_targets = 0;
    std::uint64_t failures = 0;
};

WorldBorderJni& world_border_jni() {
    static WorldBorderJni state;
    return state;
}

bool world_border_jni_ensure() {
    WorldBorderJni& jni = world_border_jni();
    std::lock_guard<std::mutex> guard(jni.init_mutex);
    if (jni.available) {
        return true;
    }
    if (jni.init_tried) {
        return false;
    }
    const JniGetCreatedJavaVmsFn get_created_vms = resolve_get_created_java_vms();
    JavaVM* vm = nullptr;
    jsize vm_count = 0;
    if (get_created_vms == nullptr ||
        get_created_vms(&vm, 1, &vm_count) != JNI_OK || vm_count < 1 ||
        vm == nullptr) {
        if (!jni.class_missing_logged) {
            jni.class_missing_logged = true;
            log_net("world border bridge: JVM not created yet (InitializeBorder(0x2A) "
                    "per-connection skipped; no synthetic border packet)");
        }
        return false;  // JVM 未创建：不置 init_tried，允许后续连接重试
    }
    jni.vm = vm;
    jni.init_tried = true;
    JNIEnv* env = nullptr;
    const jint rc = jni.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8);
    if (rc != JNI_OK || env == nullptr) {
        ++jni.failures;
        log_net("world border bridge: JNI env unavailable (rc=%d); InitializeBorder(0x2A) "
                "per-connection NOT sent", static_cast<int>(rc));
        return false;
    }
    jclass local = env->FindClass("com/mcchajian/rt/bukkit/McWorldBorder");
    if (local == nullptr) {
        if (env->ExceptionCheck() == JNI_TRUE) {
            env->ExceptionClear();
        }
        ++jni.failures;
        log_net("world border bridge: class com.mcchajian.rt.bukkit.McWorldBorder NOT "
                "found; InitializeBorder(0x2A) per-connection NOT sent");
        jni.class_missing_logged = true;
        return false;
    }
    jni.cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (jni.cls == nullptr) {
        if (env->ExceptionCheck() == JNI_TRUE) {
            env->ExceptionClear();
        }
        ++jni.failures;
        return false;
    }
    jni.send_initial = env->GetStaticMethodID(
        jni.cls, "sendInitialToPlayer", "(I)I");
    if (jni.send_initial == nullptr) {
        if (env->ExceptionCheck() == JNI_TRUE) {
            env->ExceptionClear();
        }
        ++jni.failures;
        log_net("world border bridge: method McWorldBorder.sendInitialToPlayer(I)I NOT "
                "found; InitializeBorder(0x2A) per-connection NOT sent");
        return false;
    }
    jni.available = true;
    log_net("world border bridge ready: class=com.mcchajian.rt.bukkit.McWorldBorder "
            "(per-connection sendInitialToPlayer(I)I; InitializeBorder=0x2A)");
    return true;
}

/** 真实玩家进入 PLAY（PlaySlot 已登记）→ 只给该 entity_id 发一次 InitializeBorder。 */
void world_border_send_initial_to_player(int entity_id) {
    WorldBorderJni& jni = world_border_jni();
    if (entity_id <= 0) {
        return;
    }
    if (!world_border_jni_ensure()) {
        return;  // 原因已在 ensure 内记日志
    }
    JNIEnv* env = nullptr;
    bool attached = false;
    const jint rc = jni.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8);
    if (rc != JNI_OK || env == nullptr) {
        if (rc != JNI_EDETACHED ||
            jni.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) !=
                JNI_OK || env == nullptr) {
            ++jni.failures;
            log_net("world border bridge: AttachCurrentThread failed; "
                    "InitializeBorder(0x2A) entity_id=%d NOT sent", entity_id);
            return;
        }
        attached = true;
    }
    const jint sent =
        env->CallStaticIntMethod(jni.cls, jni.send_initial, static_cast<jint>(entity_id));
    if (env->ExceptionCheck() == JNI_TRUE) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        ++jni.failures;
        log_net("world border bridge: Java exception in "
                "McWorldBorder.sendInitialToPlayer(%d); packet not confirmed", entity_id);
    } else if (sent > 0) {
        ++jni.sent_packets;
        log_net("play world border: InitializeBorder(0x%X) -> entity_id=%d only "
                "(per-connection; sent=%d connection(s))",
                static_cast<unsigned>(0x2A), entity_id, static_cast<int>(sent));
    } else {
        ++jni.zero_targets;
        log_net("play world border: InitializeBorder(0x2A) entity_id=%d NOT written "
                "(PlaySlot not routable or no border state; no synthetic packet)",
                entity_id);
    }
    if (attached) {
        jni.vm->DetachCurrentThread();
    }
}


//
// ---------------------------------------------------------------------------
//  fix-command-visual：Java 侧状态回同步（"/gamemode 后 0x37 闸门" + "/tp 的区块闭环"）
//
//  根因（用户可见）：
//    · /gamemode 改了 Java 侧 McPlayer.getGameMode()，但 native 的
//      PlayRuntime::gamemode 仍是进服时的值 → 「/gamemode creative 后放创造物品栏
//      仍被拒」（0x37 闸门 runtime.gamemode != 1）。
//    · /tp 只改了 Java/实体池坐标，C++ 连接局部权威位置（PlayRuntime::position）与
//      PlaySlot::position 还在旧点 → 客户端 0x46 坐标同步后，服务端区块中心/广播
//      位置仍是旧的（客户端进虚空 / 其它玩家看到的坐标错）。
//
//  方向 = C++ 连接线程 → Java 静态方法（与上面的 PlayerRegistryJni 同一类 upcall，
//  不需要 RegisterNatives：那是 Java → C++）。被调用方是
//  com.mcchajian.rt.Bootstrap 的两个 public static：
//    · long pullGameModeSync(int entityId)         → (version<<8)|gamemode；-1 非法
//    · bool takeServerTeleport(int, double[5] out) → 一次性取走 /tp 待采纳位置
//
//  **version 语义（关键，保证默认行为不回退）**：version==0 表示 Java 侧从未显式
//  setGameMode 过 → native 继续用 Join Game 的会话模式（现有 creative-place-fix
//  行为逐字不变）；只有显式改过（version>=1）才覆盖 native 缓存。
//
//  性能：0x37 是玩家手动点击创造物品栏（不在 20 Hz 热路径）；/tp 采纳只在移动包
//  出现"大跳"（> kServerTeleportPullDistance）时才付出一次 JNI upcall。
//  double[5] 用**一个** global ref 复用（不每次 NewDoubleArray）；连接线程之间用
//  teleport_mutex 串行（两个连接同时 /tp 时不会互相覆盖复用缓冲）。
// ---------------------------------------------------------------------------
struct ServerSyncJni {
    std::mutex init_mutex;
    bool init_tried = false;         // 类/方法解析是否已尝试（失败不再重试）
    bool available = false;
    bool vm_missing_logged = false;
    bool class_missing_logged = false;
    JavaVM* vm = nullptr;
    jclass cls = nullptr;            // global ref: com/mcchajian/rt/Bootstrap
    jmethodID pull_game_mode = nullptr;   // (I)J
    jmethodID take_teleport = nullptr;    // (I[D)Z
    // fix-gm-reconn-give：进服时把 Java McPlayer 的 gameMode 初始化为 Join Game/存档模式
    // （nullptr = 旧版 Java 类无该方法 → 明确记日志，不阻塞其它回同步路径）。
    jmethodID apply_game_mode = nullptr; // (II)I
    jdoubleArray teleport_out = nullptr;  // global ref，长度 5（复用缓冲）
    std::mutex teleport_mutex;            // 复用缓冲的串行保护
    std::uint64_t gamemode_pulls = 0;
    std::uint64_t gamemode_overrides = 0;
    std::uint64_t teleport_pulls = 0;
    std::uint64_t teleports = 0;
    std::uint64_t skipped = 0;       // JVM 未就绪/类缺失
    std::uint64_t failures = 0;
    bool failure_logged = false;
};

/** /tp 采纳触发距离：单包正常移动 < 2 格；只有"大跳"才去问 Java（省 JNI）。 */
constexpr double kServerTeleportPullDistance = 8.0;

ServerSyncJni& server_sync_jni() {
    static ServerSyncJni state;
    return state;
}

void server_sync_note_exception(JNIEnv* env, const char* what) {
    if (env == nullptr || env->ExceptionCheck() != JNI_TRUE) {
        return;
    }
    ServerSyncJni& jni = server_sync_jni();
    ++jni.failures;
    if (!jni.failure_logged) {
        jni.failure_logged = true;
        log_net("server sync bridge: Java exception in %s -> describe + clear "
                "(subsequent exceptions counted only)", what);
        env->ExceptionDescribe();
    }
    env->ExceptionClear();
}

/** Attach 当前线程（若需要）。成功返回 env 并写 attached。与连接线程已 attached 快路。 */
JNIEnv* server_sync_attach(ServerSyncJni& jni, bool& attached) {
    attached = false;
    if (jni.vm == nullptr) {
        return nullptr;
    }
    JNIEnv* env = nullptr;
    const jint rc = jni.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8);
    if (rc == JNI_OK && env != nullptr) {
        return env;
    }
    if (rc != JNI_EDETACHED) {
        return nullptr;
    }
    if (jni.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
        env == nullptr) {
        return nullptr;
    }
    attached = true;
    return env;
}

void server_sync_detach(ServerSyncJni& jni, bool attached) {
    if (attached && jni.vm != nullptr) {
        (void)jni.vm->DetachCurrentThread();
    }
}

/** 解析 Bootstrap 类与两个静态方法（成功后 available=true 并缓存 global ref）。 */
bool server_sync_jni_ensure() {
    ServerSyncJni& jni = server_sync_jni();
    std::lock_guard<std::mutex> guard(jni.init_mutex);
    if (jni.available) {
        return true;
    }
    if (jni.init_tried) {
        return false;
    }
    const JniGetCreatedJavaVmsFn get_created_vms = resolve_get_created_java_vms();
    JavaVM* vm = nullptr;
    jsize vm_count = 0;
    if (get_created_vms == nullptr ||
        get_created_vms(&vm, 1, &vm_count) != JNI_OK || vm_count < 1 ||
        vm == nullptr) {
        // JVM 尚未创建：不置 init_tried（0x37 / 大跳移动包出现时再试；只记一次日志）。
        if (!jni.vm_missing_logged) {
            jni.vm_missing_logged = true;
            log_net("server sync bridge: JVM not created yet (gamemode/teleport sync "
                    "will retry on the next 0x37 / large move)");
        }
        return false;
    }
    jni.vm = vm;
    jni.init_tried = true;  // 从这里起失败也不再重试（类/方法签名是编译期常量）

    bool attached = false;
    JNIEnv* env = server_sync_attach(jni, attached);
    if (env == nullptr) {
        log_net("server sync bridge: AttachCurrentThread failed; /gamemode gate + /tp "
                "adoption NOT wired (native keeps session gamemode / old position)");
        return false;
    }
    jclass local = env->FindClass("com/mcchajian/rt/Bootstrap");
    if (local == nullptr) {
        server_sync_note_exception(env, "FindClass(Bootstrap)");
        if (!jni.class_missing_logged) {
            jni.class_missing_logged = true;
            log_net("server sync bridge: class com.mcchajian.rt.Bootstrap NOT found on "
                    "classpath; /gamemode gate + /tp adoption NOT wired");
        }
        server_sync_detach(jni, attached);
        return false;
    }
    jni.cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (jni.cls == nullptr) {
        server_sync_note_exception(env, "NewGlobalRef(Bootstrap)");
        server_sync_detach(jni, attached);
        return false;
    }
    jni.pull_game_mode = env->GetStaticMethodID(jni.cls, "pullGameModeSync", "(I)J");
    jni.take_teleport = env->GetStaticMethodID(jni.cls, "takeServerTeleport", "(I[D)Z");
    // fix-gm-reconn-give：可选方法（旧类缺失时只关闭"进服初始化 Java 模式"，不影响
    // 0x37 闸门 / /tp 采纳这两条必需路径 —— 不因可选能力把必需能力一起关掉）。
    jni.apply_game_mode = env->GetStaticMethodID(jni.cls, "applyGameModeFromServer", "(II)I");
    if (jni.apply_game_mode == nullptr) {
        server_sync_note_exception(env, "GetStaticMethodID(applyGameModeFromServer)");
        log_net("server sync bridge: Bootstrap.applyGameModeFromServer(II)I NOT found; "
                "Java McPlayer gamemode initialization at join DISABLED "
                "(/gamemode persistence may regress to the stale Java default)");
    }
    if (jni.pull_game_mode == nullptr || jni.take_teleport == nullptr) {
        log_net("server sync bridge: Bootstrap.pullGameModeSync(I)J / "
                "takeServerTeleport(I[D)Z NOT found; /gamemode gate + /tp adoption "
                "NOT wired");
        server_sync_note_exception(env, "Bootstrap methods");
        server_sync_detach(jni, attached);
        return false;
    }
    jdoubleArray local_out = env->NewDoubleArray(5);
    if (local_out == nullptr) {
        server_sync_note_exception(env, "NewDoubleArray(5)");
        server_sync_detach(jni, attached);
        return false;
    }
    jni.teleport_out = static_cast<jdoubleArray>(env->NewGlobalRef(local_out));
    env->DeleteLocalRef(local_out);
    if (jni.teleport_out == nullptr) {
        server_sync_note_exception(env, "NewGlobalRef(double[5])");
        server_sync_detach(jni, attached);
        return false;
    }
    jni.available = true;
    log_net("server sync bridge ready: class=com.mcchajian.rt.Bootstrap "
            "(3 static methods cached: pullGameModeSync/takeServerTeleport/"
            "applyGameModeFromServer)");
    server_sync_detach(jni, attached);
    return true;
}

/**
 * 拉取 Java 侧该玩家的游戏模式同步状态：{@code (version<<8)|gamemode}。
 *
 * @return {@code >=0} 有效；{@code -1} = 通道不可用/非法 id（调用方保持 native 缓存值）
 */
std::int64_t server_sync_pull_gamemode(int entity_id) {
    if (entity_id <= 0) {
        return -1;
    }
    ServerSyncJni& jni = server_sync_jni();
    ++jni.gamemode_pulls;
    if (!server_sync_jni_ensure()) {
        ++jni.skipped;
        return -1;
    }
    bool attached = false;
    JNIEnv* env = server_sync_attach(jni, attached);
    if (env == nullptr) {
        ++jni.skipped;
        return -1;
    }
    const jlong packed = env->CallStaticLongMethod(jni.cls, jni.pull_game_mode,
                                                   static_cast<jint>(entity_id));
    if (env->ExceptionCheck() == JNI_TRUE) {
        server_sync_note_exception(env, "Bootstrap.pullGameModeSync");
        server_sync_detach(jni, attached);
        return -1;
    }
    server_sync_detach(jni, attached);
    return static_cast<std::int64_t>(packed);
}

/**
 * fix-gm-reconn-give：进服时把 Java {@code McPlayer} 的游戏模式初始化为本连接的
 * Join Game 模式（playerdata 存档恢复值 或 server.properties 默认）。
 *
 * <p>为什么必须：{@code McPlayer.gameMode} 硬编码默认 SURVIVAL，与 Join Game 无关。
 * 在 creative 服务器上玩家 {@code /gamemode survival} 时 Java 认为"没变"→ 不登记
 * version → 退服时 {@link #server_sync_pull_gamemode} 永远拿到 version=0 → 存档写回
 * creative（用户实测 .dat playerGameType=1）。进服先对齐 Java 模式，之后任何
 * /gamemode 都是"真实变化"，version 才会递增。
 *
 * <p>只从连接线程调用（本连接 PlaySlot 已登记、首屏 0x30/0x3E 已发）。
 *
 * @return 1 = 已设置；0 = 该 entity_id 没有在线 Java 玩家；-1 = 非法参数/通道不可用
 */
int server_sync_apply_game_mode(int entity_id, std::int32_t gamemode) {
    if (entity_id <= 0 || gamemode < 0 || gamemode > 3) {
        return -1;
    }
    ServerSyncJni& jni = server_sync_jni();
    if (!server_sync_jni_ensure()) {
        ++jni.skipped;
        return -1;
    }
    if (jni.apply_game_mode == nullptr) {
        ++jni.skipped;  // 旧版 Java 类无该方法：已在上面的 ensure 里明确记日志
        return -1;
    }
    bool attached = false;
    JNIEnv* env = server_sync_attach(jni, attached);
    if (env == nullptr) {
        ++jni.skipped;
        return -1;
    }
    const jint rc = env->CallStaticIntMethod(jni.cls, jni.apply_game_mode,
                                              static_cast<jint>(entity_id),
                                              static_cast<jint>(gamemode));
    if (env->ExceptionCheck() == JNI_TRUE) {
        server_sync_note_exception(env, "Bootstrap.applyGameModeFromServer");
        server_sync_detach(jni, attached);
        return -1;
    }
    server_sync_detach(jni, attached);
    return static_cast<int>(rc);
}

/**
 * 一次性取走 Java 侧 {@code /tp} 的服务端权威位置。
 *
 * @param out 长度 5 的接收数组：{@code [x,y,z,yaw,pitch]}
 * @return true = 有并以 out 填好；false = 没有待采纳位置/通道不可用（调用方不改变位置）
 */
bool server_sync_take_teleport(int entity_id, double out[5]) {
    if (entity_id <= 0 || out == nullptr) {
        return false;
    }
    ServerSyncJni& jni = server_sync_jni();
    ++jni.teleport_pulls;
    if (!server_sync_jni_ensure()) {
        ++jni.skipped;
        return false;
    }
    std::lock_guard<std::mutex> guard(jni.teleport_mutex);
    bool attached = false;
    JNIEnv* env = server_sync_attach(jni, attached);
    if (env == nullptr) {
        ++jni.skipped;
        return false;
    }
    const jboolean got = env->CallStaticBooleanMethod(jni.cls, jni.take_teleport,
                                                      static_cast<jint>(entity_id),
                                                      jni.teleport_out);
    bool ok = (got == JNI_TRUE);
    if (env->ExceptionCheck() == JNI_TRUE) {
        server_sync_note_exception(env, "Bootstrap.takeServerTeleport");
        ok = false;
    }
    if (ok) {
        double values[5] = {0.0, 0.0, 0.0, 0.0, 0.0};
        env->GetDoubleArrayRegion(jni.teleport_out, 0, 5, values);
        if (env->ExceptionCheck() == JNI_TRUE) {
            server_sync_note_exception(env, "GetDoubleArrayRegion(teleport)");
            ok = false;
        } else {
            for (int i = 0; i < 5; ++i) {
                out[i] = values[i];
            }
            ++jni.teleports;
        }
    }
    server_sync_detach(jni, attached);
    return ok;
}

// ---------------------------------------------------------------------------
//  原生玩家事件（Astrium v1.2）：网络层 → 宿主 exe（运行期解析，不静态链接）
//
//  join / move / leave 只是把真实 entity_id、玩家名、真实坐标**入队**给宿主（固定
//  大小队列，满则丢弃并计数）；真正的插件回调在宿主 tick 线程派发 —— 连接线程
//  **不阻塞**。宿主 exe 用 /EXPORT 导出入口，bridge.dll 用 GetProcAddress 解析
//  （GetModuleHandleA(nullptr) = 宿主 exe）。解析失败（例如 bridge.dll 被单独加载
//  的调试场景）→ 明确记一次日志并停止上报，绝不伪造"已派发"。
//  首帧位置：join 之后紧跟一次 move（真实进服坐标），否则宿主不会把玩家放进实体池
//  （不编造 0,0,0）。
// ---------------------------------------------------------------------------
#if defined(_WIN32)
void astrium_player_join(const PlaySlotPtr& slot, double x, double y, double z) {
    if (!slot) {
        return;
    }
    static const AstriumHostPlayerEventFn join_fn = astrium_host_lookup_player_join();
    static const AstriumHostPlayerMoveFn move_fn = astrium_host_lookup_player_move();
    if (join_fn == nullptr) {
        static std::once_flag once;
        std::call_once(once, []() {
            log_net("astrium player events: host exe does not export "
                    "astrium_host_player_join (bridge.dll loaded without "
                    "mcchajian_host.exe?); player join/leave/move events are NOT "
                    "dispatched");
        });
        return;
    }
    join_fn(slot->entity_id, slot->name.c_str());
    if (move_fn != nullptr) {
        move_fn(slot->entity_id, x, y, z);  // 首帧真实位置（不编造 0,0,0）
    }
}

void astrium_player_move(const PlaySlotPtr& slot, double x, double y, double z) {
    if (!slot) {
        return;
    }
    static const AstriumHostPlayerMoveFn move_fn = astrium_host_lookup_player_move();
    if (move_fn == nullptr) {
        return;  // join 处已记录"宿主未导出"（避免高频路径刷日志）
    }
    move_fn(slot->entity_id, x, y, z);
}

void astrium_player_leave(const PlaySlotPtr& slot) {
    if (!slot) {
        return;
    }
    static const AstriumHostPlayerEventFn leave_fn = astrium_host_lookup_player_leave();
    if (leave_fn == nullptr) {
        return;  // join 处已记录
    }
    leave_fn(slot->entity_id, slot->name.c_str());
}
#else
// 非 Windows：宿主 exe 尚未导出玩家事件入口（astrium 玩家事件目前只接 MSVC x64
// 构建）。明确记一次日志，不静默假装派发。
void astrium_player_note_unwired() {
    static std::once_flag once;
    std::call_once(once, []() {
        log_net("astrium player events: platform has no astrium_host_player_* entry "
                "points; player join/leave/move events are NOT dispatched");
    });
}
void astrium_player_join(const PlaySlotPtr& slot, double, double, double) {
    if (slot) {
        astrium_player_note_unwired();
    }
}
void astrium_player_move(const PlaySlotPtr& slot, double, double, double) {
    // L-P3-03：移动是高频路径（每包一次），note_unwired 内部是 once_flag，
    // 只记一次日志；这里不静默空实现（否则"未接线"永远没人发现）。
    if (slot) {
        astrium_player_note_unwired();
    }
}
void astrium_player_leave(const PlaySlotPtr& slot) {
    if (slot) {
        astrium_player_note_unwired();
    }
}
#endif

// ---- 审计 #2/#3：原子放块事务（Java InventoryBridge.placeHeldBlock 打包 long） ----
// 打包布局与 Java 侧常量一致（InventoryBridge.PLACE_*）：
//   state 低 16 位、剩余数量 16..27、被扣槽 28..33、主手物品 registry id 34..49
//   （P1-14：放块事件需要"用什么放的"；0xFFFF = 该 Material 无 item 形态 = 未知）。
constexpr long long kPlaceStateMask = 0xFFFFLL;
constexpr int kPlaceRemainingShift = 16;
constexpr long long kPlaceRemainingMask = 0xFFFLL;
constexpr int kPlaceSlotShift = 28;
constexpr long long kPlaceSlotMask = 0x3FLL;
constexpr int kPlaceItemIdShift = 34;
constexpr long long kPlaceItemIdMask = 0xFFFFLL;
constexpr int kPlaceItemIdUnknown = 0xFFFF;

/** 原子放块：返回 0 = 不能放置（未扣物品）；非 0 = 已扣 1，必须随后写块。 */
long long inventory_place_held_block() {
    return static_cast<long long>(inventory_call1_long(
        inventory_jni().place_held_block, t_inventory_entity_id, "placeHeldBlock", 0LL));
}

/**
 * 原子放块（带点击面/玩家 yaw）：返回 0 = 不能放置（未扣物品）/vanilla 明确不可放；
 * 非 0 = 已扣 1，必须随后写块（state 由 Java 侧按 NMS 放置规则解析）。
 *
 * <p>用户实测 bug 修复：旧路径只取 defaultState（立地火把），忽略 face/yaw；
 * 现在把 {@code use.face} 与玩家当前 yaw 传给 Java {@code placeHeldBlock(int,int,float)}。
 */
/**
 * 原子放块（带点击面/玩家 yaw/instabuild）：返回 0 = 不能放置（未扣物品）/vanilla
 * 明确不可放；非 0 = 已扣 1（survival）或已解析 state（creative 不扣），必须随后写块。
 *
 * <p>用户实测 bug 修复：旧路径只取 defaultState（立地火把），忽略 face/yaw；
 * 现在把 {@code use.face} 与玩家当前 yaw 传给 Java {@code placeHeldBlock(int,int,float)}。
 * <p>A2（R4 真 bug）：{@code instabuild=true}（creative）时 Java 侧**不消耗**物品；
 * 值为 PlayRuntime::gamemode == 1（来自 Join Game 会话 / Java 侧 /gamemode 回同步）。
 */
long long inventory_place_held_block_with_face(int clicked_face, float player_yaw,
                                               bool instabuild) {
    return static_cast<long long>(inventory_call_face_yaw_instabuild_long(
        inventory_jni().place_held_block_face_instabuild, t_inventory_entity_id,
        clicked_face, static_cast<jfloat>(player_yaw), instabuild ? JNI_TRUE : JNI_FALSE,
        "placeHeldBlock(face,yaw,instabuild)", 0LL));
}

// 第 49 轮（B3-3）：带目标坐标 + 点击高度的放块（模组方块放置状态解析/门两格）。
long long inventory_place_held_block_at(int clicked_face, float player_yaw, bool instabuild,
                                        int tx, int ty, int tz, float click_offset_y) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || jni.place_held_block_at == nullptr) {
        return 0LL;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return 0LL;
    }
    jlong value = env->CallStaticLongMethod(
        jni.cls, jni.place_held_block_at, t_inventory_entity_id,
        static_cast<jint>(clicked_face), static_cast<jfloat>(player_yaw),
        instabuild ? JNI_TRUE : JNI_FALSE, static_cast<jint>(tx), static_cast<jint>(ty),
        static_cast<jint>(tz), static_cast<jfloat>(click_offset_y));
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, "placeHeldBlock(at)");
        value = 0LL;
    }
    inventory_detach(jni, attached);
    return static_cast<long long>(value);
}

long long inventory_place_secondary() {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || jni.place_secondary == nullptr) {
        return 0LL;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return 0LL;
    }
    jlong value = env->CallStaticLongMethod(jni.cls, jni.place_secondary);
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, "placeSecondary");
        value = 0LL;
    }
    inventory_detach(jni, attached);
    return static_cast<long long>(value);
}
int inventory_place_state(long long packed) {
    return static_cast<int>(packed & kPlaceStateMask);
}
int inventory_place_remaining(long long packed) {
    return static_cast<int>((packed >> kPlaceRemainingShift) & kPlaceRemainingMask);
}
int inventory_place_slot(long long packed) {
    return static_cast<int>((packed >> kPlaceSlotShift) & kPlaceSlotMask);
}
/** 主手物品网络 registry id（P1-14 事件字段）；-1 = 该 Material 无 item 形态/未知。 */
int inventory_place_item_id(long long packed) {
    const int raw = static_cast<int>((packed >> kPlaceItemIdShift) & kPlaceItemIdMask);
    return (raw == kPlaceItemIdUnknown) ? -1 : raw;
}

/** 放块失败补偿：把已扣的 1 个物品退还原槽；1=已退还，0=失败。 */
int inventory_rollback_held_block(int slot, int state) {
    return static_cast<int>(inventory_call3(
        inventory_jni().rollback_held_block, t_inventory_entity_id, slot, state,
        "rollbackHeldBlock", 0));
}

std::string inventory_summary() {
    return inventory_call_string1(inventory_jni().summary, t_inventory_entity_id,
                                  "inventorySummary");
}

/**
 * 读一次完整背包快照（41 本地槽 → 46 **InventoryMenu 菜单槽**）。
 *
 * <p><b>审计 #1 高危修复</b>：containerId=0 的槽序是 InventoryMenu 菜单序
 * （0=合成输出、1..4=合成输入、5..8=头盔/胸甲/护腿/靴子、9..35=主背包、
 * 36..44=hotbar、45=副手），**不是**本地背包序。必须逐槽
 * {@code play_inventory_menu_slot()} 映射；menu 0..4 恒空。
 *
 * <p>只 attach 一次（82 次 JNI 调用共用），返回 false = 背包桥未就绪。
 */
bool inventory_read_snapshot(mc::net::PlayInventoryItem* out) {
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || out == nullptr) {
        return false;
    }
    // 先全部置空（menu 0..4 合成输出/输入、以及未被覆盖的槽都保持空）。
    for (std::size_t menu = 0; menu < mc::net::kPlayInventorySyncSlots; ++menu) {
        out[menu].count = 0;
        out[menu].item_registry_id = 0;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return false;
    }
    bool ok = true;
    for (std::size_t slot = 0; slot < mc::net::kPlayInventoryLocalSlots; ++slot) {
        const int menu_slot = mc::net::play_inventory_menu_slot(static_cast<int>(slot));
        if (menu_slot < 0 || menu_slot >= static_cast<int>(mc::net::kPlayInventorySyncSlots)) {
            // 不可达（映射覆盖 0..40）；防御性跳过而不是写到越界。
            ok = false;
            break;
        }
        // L-P2-04：快照也带 entity_id —— 否则首屏会把这个"最近登记"背包的 46 槽
        // 发给另一个连接（多玩家时 A 看到 B 的物品）。
        const jint entity = static_cast<jint>(t_inventory_entity_id);
        jint item_id = env->CallStaticIntMethod(
            jni.cls, jni.network_item_id, entity, static_cast<jint>(slot));
        jint count = env->CallStaticIntMethod(
            jni.cls, jni.item_count, entity, static_cast<jint>(slot));
        if (env->ExceptionCheck() == JNI_TRUE) {
            inventory_jni_note_exception(env, "inventory snapshot");
            ok = false;
            break;
        }
        if (item_id == -1) {
            // 该 Material 没有 item 形态（LEGACY_*/CAVE_AIR 等）：不能编造 id，
            // 也不能静默当成空槽 —— 明确记录一次，并按空槽发送（客户端看不到该物品）。
            if (!jni.unknown_item_logged) {
                jni.unknown_item_logged = true;
                log_net("inventory sync: slot %zu has a Material without item registry id; "
                        "sent as empty (not fabricated)", slot);
            }
            item_id = 0;
        }
        if (item_id < 0 || count <= 0) {
            out[menu_slot].count = 0;
            out[menu_slot].item_registry_id = 0;
        } else {
            out[menu_slot].count = static_cast<std::int32_t>(count);
            out[menu_slot].item_registry_id = static_cast<std::int32_t>(item_id);
        }
    }
    inventory_detach(jni, attached);
    return ok;
}

/** 编码 Set Held Slot(0x67) + Container Set Content(0x12) 两帧。 */
bool inventory_build_sync_frames(mc::net::WriteBuffer& held_frame,
                                 mc::net::WriteBuffer& content_frame,
                                 std::int32_t state_id = mc::net::kPlayInventorySyncStateId,
                                 mc::net::PlayInventoryItem* offhand = nullptr) {
    mc::net::PlayInventoryItem items[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(items)) {
        return false;
    }
    if (offhand != nullptr) {
        *offhand = items[mc::net::play_inventory_menu_slot(40)];
    }
    const int held = inventory_held_slot();
    mc::net::append_play_set_held_slot(held_frame, held >= 0 ? held : 0);
    const mc::net::PlayInventoryItem carried{0, 0};
    mc::net::append_play_container_set_content_for(
        t_inventory_entity_id, content_frame, mc::net::kPlayInventoryContainerId,
        state_id, items, mc::net::kPlayInventorySyncSlots, carried);
    return true;
}

/** 进服首屏：直接写 socket（此刻 PLAY 槽尚未登记）。失败只记录，不致命。 */
bool inventory_send_initial(socket_type client, std::uint64_t conn_index, NetCodec* codec) {
    if (!inventory_bridge_ready()) {
        return false;
    }
    mc::net::WriteBuffer held_frame;
    mc::net::WriteBuffer content_frame;
    mc::net::PlayInventoryItem offhand_item;
    if (!inventory_build_sync_frames(held_frame, content_frame, mc::net::kPlayInventorySyncStateId,
                                     &offhand_item)) {
        return false;
    }
    // fix-reconnect-state（A3/B6）：Paper 在 Container Set Content(0x12, stateId 1) 之后
    // 紧跟两条 Container Set Slot(0x14)，参数完全一致、只有 stateId 递增：
    //   `14 00 02 002d 00`（stateId=2, slot=45=cursor, 空栈）
    //   `14 00 04 002d 00`（stateId=4，同样空栈）
    // （抓包 build/tmp/r8-reconnect/paper/B2/capture.jsonl seq57/71；Paper 在两条之间
    //  还有一次 0x12，本运行时只发一次全量 → 这里用 stateId 2/3 保持单调递增）。
    // ours 此前**完全不发** 0x14（A3 的字节级证据之一）。
    mc::net::WriteBuffer slot_frames[2];
    constexpr int offhand = 40;
    for (int i = 0; i < 2; ++i) {
        mc::net::append_play_window_set_slot_for(
            t_inventory_entity_id, slot_frames[i], mc::net::kPlayInventoryContainerId,
            mc::net::kPlayInventorySyncStateId + 1 + i, 45, offhand_item, offhand, false);
    }
    if (!send_codec_frame(client, codec, held_frame.data(), held_frame.size()) ||
        !send_codec_frame(client, codec, content_frame.data(), content_frame.size())) {
        return false;
    }
    for (const mc::net::WriteBuffer& frame : slot_frames) {
        if (!send_codec_frame(client, codec, frame.data(), frame.size())) {
            return false;
        }
    }
    log_net("play conn=%llu Set Held Slot(0x%X) slot=%d + "
            "Container Set Content(0x%X) containerId=%d stateId=%d slots=%zu "
            "+ Container Set Slot(0x%X) ×2 stateId=%d/%d slot=45(offhand) "
            "(InventoryMenu 菜单序: 0=result/1..4=craft/5..8=helmet..boots/"
            "9..35=main/36..44=hotbar/45=offhand; menu 0..4 empty) | %s",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayClientboundSetHeldSlot),
            inventory_held_slot(),
            static_cast<unsigned>(mc::net::kPlayClientboundContainerSetContent),
            static_cast<int>(mc::net::kPlayInventoryContainerId),
            static_cast<int>(mc::net::kPlayInventorySyncStateId),
            mc::net::kPlayInventorySyncSlots,
            static_cast<unsigned>(mc::net::kPlayClientboundContainerSetSlot),
            static_cast<int>(mc::net::kPlayInventorySyncStateId + 1),
            static_cast<int>(mc::net::kPlayInventorySyncStateId + 2),
            inventory_summary().c_str());
    return true;
}

/** 已登记 PLAY 槽后：整包背包同步（破块掉落/调试用）。 */
bool inventory_send_container_sync_locked(const PlaySlotPtr& slot, std::uint64_t conn_index,
                                          const char* reason) {
    // L-P2-04：本函数也会在**宿主 tick 线程**（掉落物拾取）调用，thread_local 里没有
    // 连接身份 —— 必须按 slot->entity_id 显式路由，否则同步的是"最近登记"的背包。
    const InventoryEntityScope scope(slot->entity_id);
    mc::net::WriteBuffer held_frame;
    mc::net::WriteBuffer content_frame;
    const auto state_id = slot->next_inventory_state_id & 0x7FFF;
    if (!inventory_build_sync_frames(held_frame, content_frame, state_id)) {
        return false;
    }
    const bool sent = play_slot_send_frame(slot, held_frame) &&
                      play_slot_send_frame(slot, content_frame);
    if (sent) slot->next_inventory_state_id = state_id + 1;
    log_net_hot("play conn=%llu inventory sync (%s): Set Held Slot(0x%X) slot=%d + "
            "Container Set Content(0x%X) stacks=%zu -> %s",
            static_cast<unsigned long long>(conn_index), reason,
            static_cast<unsigned>(mc::net::kPlayClientboundSetHeldSlot),
            inventory_held_slot(),
            static_cast<unsigned>(mc::net::kPlayClientboundContainerSetContent),
            mc::net::kPlayInventorySyncSlots, sent ? "sent" : "send failed");
    return sent;
}

bool inventory_send_container_sync(const PlaySlotPtr& slot, std::uint64_t conn_index,
                                   const char* reason) {
    if (!slot) return false;
    std::lock_guard<std::mutex> sync_guard(slot->inventory_sync_mutex);
    return inventory_send_container_sync_locked(slot, conn_index, reason);
}

/** 放块消耗后：只补发被消耗的那一格（Set Player Inventory 0x6A）。 */
bool inventory_send_held_slot_sync(const PlaySlotPtr& slot, std::uint64_t conn_index,
                                   const char* reason) {
    if (!slot) {
        return false;
    }
    const InventoryEntityScope scope(slot->entity_id);
    const int held = inventory_held_slot();
    if (held < 0 || held >= static_cast<int>(mc::net::kPlayInventoryLocalSlots)) {
        return false;
    }
    const int item_id = inventory_network_item_id(held);
    const int count = inventory_item_count(held);
    if (item_id < 0) {
        log_net("play conn=%llu inventory slot sync skipped: slot=%d item_id=%d "
                "(Material without item registry id; not fabricated)",
                static_cast<unsigned long long>(conn_index), held, item_id);
        return false;
    }
    mc::net::PlayInventoryItem item;
    if (item_id == 0 || count <= 0) {
        item.count = 0;
        item.item_registry_id = 0;
    } else {
        item.count = count;
        item.item_registry_id = item_id;
    }
    mc::net::WriteBuffer frame;
    mc::net::append_play_set_player_inventory_for(slot->entity_id, frame, held, item);
    const bool sent = play_slot_send_frame(slot, frame);
    log_net_hot("play conn=%llu Set Player Inventory(0x%X) slot=%d count=%d itemId=%d (%s) "
            "-> %s",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayClientboundSetPlayerInventory), held,
            item.count, item.item_registry_id, reason, sent ? "sent" : "send failed");
    return sent;
}

/**
 * 把**单槽**背包变化（Set Player Inventory 0x6A）同步给**该物品所属玩家自己的连接**。
 *
 * 性能：破块掉落 / 放块取消退还只改变一个槽，发 0x6A（VarInt slot + 一件 ItemStack，
 * ~6 字节）即可，不再每次破块都发 46 槽整包 0x12（~100+ 字节 + 82 次 JNI 读取）。
 *
 * L-P2-04：**不能广播**。旧实现把"最近登记的背包"的槽内容发给所有连接 —— 多玩家时
 * B 的客户端会被告知它自己的某个槽变成了 A 的物品（客户端背包与服务端不一致）。
 * 变更发生在 sweep（任意连接线程）里，所以实体身份必须显式传进来（记录在
 * PendingBlockRollback.payload_entity_id），不能依赖 thread_local。
 *
 * @return 成功发送到的玩家数（0 = 该玩家已断开/该槽为空/桥未就绪）
 */
std::uint64_t inventory_sync_slot_to_player(int entity_id, int local_slot,
                                            const char* reason) {
    if (entity_id <= 0 || local_slot < 0 ||
        local_slot >= static_cast<int>(mc::net::kPlayInventoryLocalSlots)) {
        return 0;
    }
    PlaySlotPtr target;
    for (const PlaySlotPtr& slot : play_slots_snapshot_all()) {
        if (slot && slot->entity_id == entity_id) {
            target = slot;
            break;
        }
    }
    if (!target) {
        return 0;  // 该玩家已断开：没有可写的连接（背包状态仍已在 Java 侧更新）
    }
    const InventoryEntityScope scope(entity_id);
    const int item_id = inventory_network_item_id(local_slot);
    const int count = inventory_item_count(local_slot);
    if (item_id < 0) {
        log_net("inventory slot sync skipped: entity_id=%d slot=%d item_id=%d "
                "(Material without item registry id; not fabricated)",
                entity_id, local_slot, item_id);
        return 0;
    }
    mc::net::PlayInventoryItem item;
    if (item_id == 0 || count <= 0) {
        item.count = 0;
        item.item_registry_id = 0;
    } else {
        item.count = count;
        item.item_registry_id = item_id;
    }
    mc::net::WriteBuffer frame;
    mc::net::append_play_set_player_inventory_for(entity_id, frame, local_slot, item);
    const bool sent = play_slot_send_frame(target, frame);
    log_net_hot("play inventory slot sync (%s): entity_id=%d Set Player Inventory(0x%X) "
            "slot=%d count=%d itemId=%d -> %s",
            reason, entity_id,
            static_cast<unsigned>(mc::net::kPlayClientboundSetPlayerInventory),
            local_slot, item.count, item.item_registry_id, sent ? "sent" : "send failed");
    return sent ? 1U : 0U;
}

// ---------------------------------------------------------------------------
//  fix-gm-reconn-give：命令改背包后的客户端重同步
//  （Paper ServerPlayer.containerMenu.broadcastChanges() 的 C++ 等价实现）
//
//  用户实测 bug：`/give Reconn minecraft:diamond 5` 在 Java 侧真实入包（回执
//  "Gave 5 diamond to Reconn"），但客户端**没收到任何** Container Set Slot(0x14) /
//  Container Set Content(0x12) 背包重同步 —— 钻石只在下次重连时由 playerdata 首屏
//  回放才出现（"服务端背包已变 / 客户端背包未更新"）。
//
//  根因：/give、/clear（以及插件在命令里改背包）都只改 Java 侧 InventoryBridge 的
//  真实背包；native 只在进服首屏 / 0x37 / 0x11 窗口点击回滚 / 拾取单槽这些时刻把
//  Java 背包发给客户端 —— **命令路径没有任何重同步**。
//
//  修法（差分，不虚构）：每条**执行成功**的网络命令之后，对在线连接做一次
//  "Java 真实背包 vs 客户端上次收到（基线）"比对，只把变化槽逐条编码成 0x14 发给
//  对应玩家。没变化（/help、/list…）→ 零发包、零字节噪声；/give 改 1 个槽 → 只发
//  1 条 ~10B 的 0x14（与 Paper broadcastChanges 等价，比整窗 0x12 轻得多）。
//
//  成本：命令是低频路径（人手输入），每次成功命令一次 41 槽快照（与进服首屏同一
//  JNI 桥；InventoryBridge 的方法 synchronized，跨线程安全）。**不在 tick 热路径**。
// ---------------------------------------------------------------------------
/** InventoryMenu 菜单槽（0..45）→ 本地背包槽（0..40）；0..4（合成槽）/越界 → -1。
 *
 *  <p>用 play_state 的**唯一权威映射** play_inventory_menu_slot(本地→菜单) 反查，
 *  不在这里复制第二份映射表（两份映射会漂移成"差一个槽"的静默错）。只在命令后
 *  的**变化槽**上调用（每命令最多 41 次 41 项线性扫描，低频路径）。 */
int inventory_local_slot_from_menu(std::int32_t menu_slot) {
    if (menu_slot < 0 ||
        menu_slot >= static_cast<std::int32_t>(mc::net::kPlayInventorySyncSlots)) {
        return -1;
    }
    for (std::int32_t local = 0;
         local < static_cast<std::int32_t>(mc::net::kPlayInventoryLocalSlots); ++local) {
        if (mc::net::play_inventory_menu_slot(local) == menu_slot) {
            return static_cast<int>(local);
        }
    }
    return -1;
}

/** 记录"客户端当前的背包内容"基线（首屏 0x12 之后 / 每次重同步之后调用）。 */
bool inventory_baseline_capture(const PlaySlotPtr& slot) {
    if (!slot || slot->entity_id <= 0) {
        return false;
    }
    const InventoryEntityScope scope(slot->entity_id);
    mc::net::PlayInventoryItem items[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(items)) {
        return false;
    }
    for (std::size_t menu = 0; menu < mc::net::kPlayInventorySyncSlots; ++menu) {
        slot->inventory_baseline[menu] = items[menu];
    }
    slot->inventory_baseline_valid = true;
    return true;
}

/**
 * 命令执行成功后把 Java 真实背包里**变化了的槽**逐条 0x14 同步给对应玩家的客户端。
 *
 * <p>差分基准 = {@code PlaySlot::inventory_baseline}（客户端"上次收到的"内容，在首屏
 * 0x12 之后与每次成功重同步之后更新）。因此"命令没改背包"时零发包，绝不无脑刷整窗。
 *
 * <p>必须只在**命令已执行成功**之后、连接线程上调用（不能从 tick 线程调，也不能在
 * 20 Hz 移动热路径上调）。{@code trigger} 只用于日志。
 */
void play_inventory_broadcast_changes(std::uint64_t conn_index, const char* trigger) {
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    for (const PlaySlotPtr& slot : slots) {
        if (!slot || slot->entity_id <= 0) {
            continue;
        }
        {
            std::lock_guard<std::mutex> guard(slot->write_mutex);
            if (slot->closed) {
                continue;
            }
        }
        std::lock_guard<std::mutex> sync_guard(slot->inventory_sync_mutex);
        const InventoryEntityScope scope(slot->entity_id);
        mc::net::PlayInventoryItem items[mc::net::kPlayInventorySyncSlots];
        if (!inventory_read_snapshot(items)) {
            continue;  // 背包桥未就绪：不猜、不发假内容
        }
        if (!slot->inventory_baseline_valid) {
            // 基线未建立（例如该连接刚进服、首屏同步尚未完成）：只建基线，本次不发包
            // —— 没有"变更"证据时宁可不发，也不伪造一次全窗刷新。
            inventory_baseline_capture(slot);
            continue;
        }
        mc::net::WriteBuffer frame;
        std::int32_t changed = 0;
        for (std::size_t menu = 0; menu < mc::net::kPlayInventorySyncSlots; ++menu) {
            const mc::net::PlayInventoryItem& now = items[menu];
            const mc::net::PlayInventoryItem& before = slot->inventory_baseline[menu];
            if (now.count == before.count &&
                now.item_registry_id == before.item_registry_id) {
                continue;
            }
            const int local_slot =
                inventory_local_slot_from_menu(static_cast<std::int32_t>(menu));
            if (local_slot < 0) {
                continue;  // menu 0..4 = 合成输出/输入槽，没有本地背包槽（恒空）
            }
            // 0x14 stateId 单调递增（首屏 0x12=1 + 0x14=2/3 之后从 4 起）。
            const std::int32_t state_id = slot->next_inventory_state_id & 0x7FFF;
            slot->next_inventory_state_id = state_id + 1;
            mc::net::append_play_window_set_slot_for(
                slot->entity_id, frame, mc::net::kPlayInventoryContainerId, state_id,
                static_cast<std::int32_t>(menu), now, local_slot, true);
            ++changed;
        }
        if (changed > 0) {
            const bool sent = play_slot_send_frame(slot, frame);
            if (sent) {
                ++slot->inventory_resyncs;
                slot->inventory_resync_slots += static_cast<std::uint64_t>(changed);
            }
            log_net("play conn=%llu inventory resync after command %s: "
                    "entity_id=%d changed_slots=%d -> Container Set Slot(0x%X) frames "
                    "(client now sees the new inventory immediately) [resyncs=%llu] | %s",
                    static_cast<unsigned long long>(conn_index), trigger, slot->entity_id,
                    static_cast<int>(changed),
                    static_cast<unsigned>(mc::net::kPlayClientboundContainerSetSlot),
                    static_cast<unsigned long long>(slot->inventory_resyncs),
                    sent ? "sent" : "SEND FAILED");
        }
        inventory_baseline_capture(slot);
    }
}

// （已删除）broadcast_inventory_sync(0x67 + 0x12 全服广播)：R1 审计确认 0 调用者，
// 且语义与 L-P2-04 相反 —— 它把"最近登记"的整包背包发给**所有**连接，多玩家时
// B 的客户端会看到 A 的背包。真实回退路径是 inventory_sync_slot_to_player(entity_id,
// slot)：sweep 退款（rollbackHeldBlock）与破块入包都按 PendingBlockRollback.payload_entity_id
// 路由（见 sweep_block_rollback_watches / handle_play_break 的调用点）。

// ---------------------------------------------------------------------------
//  世界时间 / 天气：状态机（mc_worldtime）→ POD 快照 → 广播
//
//  单写者约束：mc_worldtime 只由宿主 tick 线程推进；本文件在 tick_world() /
//  set_world_state() 里把它读成 PlayWorldSnapshot。广播在宿主 tick 线程执行，
//  对每个连接仍走 play_slot_send_frame（每槽 write_mutex），与连接线程自己的
//  KeepAlive/区块/Pong 写不会交错破坏帧边界。
// ---------------------------------------------------------------------------
PlayWorldSnapshot make_world_snapshot(const mc_worldtime& world_time) {
    PlayWorldSnapshot snapshot;
    // 两个时间字段**不同源**（Bukkit 语义）：field1 = 原版 gameTime；
    // field2 = 总 dayTime（World#getFullTime / ServerLevel.getDayTime，不归一化）。
    snapshot.game_time = mc_worldtime_game_time(&world_time);
    snapshot.day_time = mc_worldtime_full_time(&world_time);
    snapshot.daylight_cycle = mc_worldtime_daylight_cycle(&world_time) != 0;
    snapshot.weather_known = mc_worldtime_weather_known(&world_time) != 0;
    snapshot.raining = mc_worldtime_raining(&world_time) != 0;
    snapshot.thundering = mc_worldtime_thundering(&world_time) != 0;
    return snapshot;
}

// 向所有 PLAY 连接写同一帧（Set Time / 天气 Game Event 广播用）。返回送达数。
std::uint64_t broadcast_play_world_frame(const WriteBuffer& frame) {
    if (frame.size() == 0) {
        return 0;
    }
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    std::uint64_t sent = 0;
    for (const PlaySlotPtr& slot : slots) {
        if (play_slot_send_frame(slot, frame)) {
            ++sent;
        }
    }
    return sent;
}

// Serialize difficulty and spawn broadcasts with PLAY registration. Never hold
// the spawn snapshot mutex while writing sockets.
std::mutex g_difficulty_broadcast_mutex;
std::mutex g_spawn_broadcast_mutex;

void append_world_spawn(WriteBuffer& frame, const PlayWorldSpawn& spawn) {
    append_play_set_default_spawn_position(frame, "minecraft:overworld", spawn.x,
                                           spawn.y, spawn.z, spawn.yaw, spawn.pitch);
}

std::uint64_t broadcast_play_difficulty(PlayDifficultyState state) {
    WriteBuffer frame;
    append_play_change_difficulty(frame, state.difficulty, state.locked);
    return broadcast_play_world_frame(frame);
}

// 槽 → Player Info Update 的最小档案。
PlayPlayerInfo slot_player_info(const PlaySlotPtr& slot) {
    PlayPlayerInfo info;
    std::memcpy(info.uuid, slot->uuid, sizeof(info.uuid));
    info.name = slot->name;
    info.gamemode = slot->gamemode;
    info.latency_ms = 0;   // 离线模式不测 RTT，填 0 而不是伪造数值
    info.listed = true;
    return info;
}

// 进服可见性：把新玩家的 Player Info Update + Add Entity 广播给所有已在线玩家，
// 同时把每个已在线玩家的 Player Info Update + Add Entity 发给新玩家（双方列表 +
// 实体都一致）。
//
// 线缆数量（判据）：N 个玩家时新玩家进服 = 2N 个 Add Entity（N 个"别人看到我"、
// N 个"我看到别人"；不含自己）。编码次数只有 1 + N：
//   · "别人看到我"的字节对每个接收者**完全相同** → 只编码一次，复用同一份
//     WriteBuffer 扇出 N 次；
//   · "我看到别人"每个实体都不同 → 每个编码一次，但拼进同一个 WriteBuffer，
//     新玩家只收 1 次 send（不是 N 次）。
// 顺序保证：Player Info Update 必须在 Add Entity 之前 —— 客户端先有玩家档案
// （UUID/名字/profile）才创建玩家实体；离线模式 profile 属性为空 = 默认皮肤。
void register_play_player(std::uint64_t conn_index, const PlaySlotPtr& self,
                          const PlayPosition& spawn, PlayDifficultyState initial_difficulty,
                          const PlaySession& initial_session,
                          const PlayWorldSnapshot& initial_world, std::mutex& world_mutex,
                          const PlayWorldSnapshot& current_world) {
    // /setidletimeout：从注册时刻开始计空闲（此前登录/配置阶段不算）。
    self->last_action_ms.store(steady_millis_now(), std::memory_order_relaxed);
    std::vector<PlaySlotPtr> others;
    {
        // Register under the broadcast mutex so a change either reaches the new
        // slot in the broadcast or gets sent here if it followed the first packet.
        std::scoped_lock guard(g_difficulty_broadcast_mutex, g_spawn_broadcast_mutex);
        {
            // Hold the new slot's write lock before it becomes visible to the tick.
            // Later weather updates cannot overtake catch-up, and socket writes
            // never hold the world snapshot lock.
            std::lock_guard<std::mutex> write_guard(self->write_mutex);
            PlayWorldSnapshot registered_world;
            {
                std::lock_guard<std::mutex> world_guard(world_mutex);
                others = play_slots_add(self);
                registered_world = current_world;
            }
            if (!play_weather_matches(initial_world, registered_world)) {
                PlayWeatherEvent weather[kPlayMaxWeatherEvents];
                const std::size_t count =
                    plan_play_weather_change(initial_world, registered_world, weather,
                                             kPlayMaxWeatherEvents);
                if (count > 0) {
                    WriteBuffer frame;
                    append_play_weather_events(frame, weather, count);
                    if (self->closed || !send_codec_frame(to_socket(self->socket_handle),
                                                          self->codec.get(), frame.data(), frame.size())) {
                        log_net("play conn=%llu weather catch-up after registration: SEND FAILED",
                                static_cast<unsigned long long>(conn_index));
                    }
                }
            }
        }
        const auto latest = play_world_spawn();
        if (initial_session.spawn_x != latest.x + 0.5 || initial_session.spawn_y != latest.y ||
            initial_session.spawn_z != latest.z + 0.5 || initial_session.spawn_yaw != latest.yaw ||
            initial_session.spawn_pitch != latest.pitch) {
            WriteBuffer frame;
            append_world_spawn(frame, latest);
            if (!play_slot_send_frame(self, frame)) {
                log_net("play conn=%llu spawn catch-up after registration: SEND FAILED",
                        static_cast<unsigned long long>(conn_index));
            }
        }
        const PlayDifficultyState current = play_difficulty_state();
        if (current.difficulty != initial_difficulty.difficulty ||
            current.locked != initial_difficulty.locked) {
            WriteBuffer frame;
            append_play_change_difficulty(frame, current.difficulty, current.locked);
            if (!play_slot_send_frame(self, frame)) {
                log_net("play conn=%llu Change Difficulty after registration: SEND FAILED",
                        static_cast<unsigned long long>(conn_index));
            }
        }
    }
    // 等价 vanilla ServerEntity#onPlayerAdd（ChunkMap:1281：任何新观察者加入 →
    // 该实体的 ServerEntity.forceStateResync = true）：下一 tick 用 0x23 绝对同步给
    // **所有**观察者重建精确基线。为什么必须：相对位移(0x33) 是"encode(cur)-encode(base)"，
    // 新观察者的客户端把 Add Entity 的当前坐标当起点，而老实体的 base 可能落后一 tick
    // （否则观察者端的位置会有恒定偏移）。
    for (const PlaySlotPtr& other : others) {
        if (other) {
            other->track_force_resync.store(true, std::memory_order_relaxed);
        }
    }
    const PlayPlayerInfo self_info = slot_player_info(self);
    const bool have_self_add_entity = self && self->add_entity.valid;
    // fix-potion-equip：新观察者进服 → 下个宿主 tick 把其它在线玩家的 0x64 装备 +
    // 0x69 乘客列表全量补发给他（等价 ServerEntity#sendPairingData 的配对数据）。
    if (self) {
        self->equip_resync.store(true, std::memory_order_relaxed);
    }

    // ---- 1) 已在线玩家：self 的 Player Info + Add Entity（同一份字节）----
    WriteBuffer to_others;
    to_others.reserve(64 + kPlayAddEntityFrameMaxBytes);
    append_play_player_info_update(to_others, self_info);
    if (have_self_add_entity) {
        append_play_add_entity(to_others, self->add_entity, spawn.x, spawn.y, spawn.z,
                               spawn.yaw, spawn.pitch);
    }
    std::uint64_t notified_existing = 0;
    for (const PlaySlotPtr& other : others) {
        if (play_slot_send_frame(other, to_others)) {
            ++notified_existing;
        }
    }

    // ---- 2) 新玩家：每个已在线玩家一对包，拼接成一个 WriteBuffer 一次发送 ----
    WriteBuffer to_self;
    // 粗估：Player Info Update 约 40B + Add Entity 最多 64B/玩家。
    to_self.reserve(others.size() * (48 + kPlayAddEntityFrameMaxBytes) + 64);
    // P0：**自己也进 Tab 列表**。原实现只把"别人"的档案发给新玩家，单人时
    // Tab 列表恒为空；vanilla 进服会把玩家自己 ADD_PLAYER 进列表（Paper 抓包
    // seq56 的 player_info 即此项）。
    append_play_player_info_update(to_self, self_info);
    std::uint64_t learned_existing = 0;  // 写入的 Add Entity 帧数
    std::uint64_t learned_missing = 0;   // 模板缺失的玩家数（绝不发半包）
    for (const PlaySlotPtr& other : others) {
        append_play_player_info_update(to_self, slot_player_info(other));
        if (!other || !other->add_entity.valid) {
            ++learned_missing;
            continue;
        }
        const PlayPosition other_position = play_slot_position(other);
        append_play_add_entity(to_self, other->add_entity, other_position.x,
                               other_position.y, other_position.z, other_position.yaw,
                               other_position.pitch);
        ++learned_existing;
    }
    const bool self_delivered = play_slot_send_frame(self, to_self);

    if (!have_self_add_entity || learned_missing > 0) {
        // 不可达（模板初始化只会在参数非法时失败）；仍显式记录，不静默降级。
        log_net("play conn=%llu WARNING Add Entity template missing: self=%s "
                "others_missing=%llu (Player Info 已发；缺失的实体不会显示)",
                static_cast<unsigned long long>(conn_index),
                have_self_add_entity ? "ok" : "INVALID",
                static_cast<unsigned long long>(learned_missing));
    }
    log_net("play conn=%llu player visible: name=\"%s\" entity_id=%d "
            "Player Info Update(0x%X) + Add Entity(0x%X) -> %llu existing player(s); "
            "learned %llu existing player(s) [Add Entity frames=%llu, send_self=%s, "
            "encoded=%llu]",
            static_cast<unsigned long long>(conn_index), self->name.c_str(),
            self->entity_id, static_cast<unsigned>(kPlayClientboundPlayerInfoUpdate),
            static_cast<unsigned>(kPlayClientboundAddEntity),
            static_cast<unsigned long long>(notified_existing),
            static_cast<unsigned long long>(learned_existing),
            static_cast<unsigned long long>(notified_existing + learned_existing),
            self_delivered ? "ok" : "fail",
            static_cast<unsigned long long>(have_self_add_entity ? 1 : 0) + learned_existing);
}

// 离开可见性：Player Info Remove + Remove Entities 广播给剩余玩家，然后标记槽关闭。
void unregister_play_player(std::uint64_t conn_index, const PlaySlotPtr& self) {
    if (!self) {
        return;
    }
    const std::vector<PlaySlotPtr> remaining = play_slots_remove(self);
    std::int32_t entity_id = self->entity_id;
    std::uint64_t notified = 0;
    for (const PlaySlotPtr& other : remaining) {
        WriteBuffer frame;
        // fix-reconnect-state（A1）：顺序对齐 Paper（vanilla）——先 Remove Entities(0x4B)
        // 再 Player Info Remove(0x43)。抓包证据（build/tmp/r8-reconnect/paper/A）：
        // Paper = `0x4B` → `0x88` → `0x43`；ours 此前是 `0x43` → `0x4B`（反序）。
        // vanilla ServerLevel#entityManager.remove() 先删实体，PlayerList#remove 后发
        // PlayerInfoRemove；0x88 tracked_waypoint 本运行时无该子系统，按任务书跳过
        // （它夹在两包之间，不影响两者先后）。
        append_play_remove_entities(frame, &entity_id, 1);
        append_play_player_info_remove(frame, self->uuid);
        if (play_slot_send_frame(other, frame)) {
            ++notified;
        }
    }
    play_slot_mark_closed(self);
    log_net("play conn=%llu player left: name=\"%s\" entity_id=%d "
            "Remove Entities(0x%X) + Player Info Remove(0x%X) -> %llu of %zu player(s)",
            static_cast<unsigned long long>(conn_index), self->name.c_str(), entity_id,
            static_cast<unsigned>(kPlayClientboundRemoveEntities),
            static_cast<unsigned>(kPlayClientboundPlayerInfoRemove),
            static_cast<unsigned long long>(notified), remaining.size());
}

// 位置/朝向采纳：把连接线程收到的移动结果写进槽（"最后已知位置"，供新玩家进服时
// 生成已在线玩家的 Add Entity 用），**本函数不发任何包**。
//
// 为什么不再逐包广播 Teleport Entity(0x7B)：那种"每个移动包一次 63B 全量传送"既
// 不是 vanilla 行为（vanilla 由 ServerEntity#sendChanges 每 tick 收敛成一次相对位移），
// 也是带宽大头（客户端 20~40 包/秒 vs 服务端 20 tick/秒）。现在改由 tick 线程的
// entity_tracking_net_tick() 按**相对位移**（0x33 i16 定点 / 0x34 / 0x36 / 0x23 大位移）
// 与**头朝向**（0x51）下发，0x7B 只保留"PlayerMoveEvent 取消后回拉自己客户端"的修正用途。
// 返回 0（不再直接产生收件人；收件人在下一 tick 由追踪器决定）。
std::uint64_t broadcast_play_position(const PlaySlotPtr& self,
                                      const PlayPosition& position) {
    if (!self) {
        return 0;
    }
    play_slot_set_position(self, position);
    return 0;
}

// ---------------------------------------------------------------------------
//  N5：方块更新 / 聊天广播（跨连接）
//
//  R4：方块更新不再逐条立即发包 —— 统一经 mc::net::play_broadcast_block_update
//  入队，由 tick 边界的 play_block_updates_flush 聚合（同 tick 同 section
//  size==1 -> 0x08，>=2 -> 0x52，与 Paper 一致）。返回值 = **排队时**在线 PLAY
//  连接数（即未来接收者；真实写出在 flush，失败由每槽 write_mutex 路径自行记录）。
//  **不伪造**：没写入 store 就不登记（调用点先确认 store 写结果）。
// ---------------------------------------------------------------------------
std::uint64_t broadcast_play_block_update(int x, int y, int z, std::uint32_t state,
                                          int dimension = -1) {
    mc::net::play_broadcast_block_update(x, y, z, state, dimension);
    return static_cast<std::uint64_t>(play_slots_count());
}

// 第 49 轮（B3-3）：模组方块形状跟随更新（门上半格 + 邻接栅栏/墙重算）。
// 静默写（不派发 EV_BLOCK2/EV_BLOCK_PLACE，形状变化不是破块/放块），随后广播 Block Update。
void apply_mod_block_shape_followups(mc_chunk_store* store, int old_state, int new_state,
                                     int x, int y, int z, bool with_secondary) {
    if (store == nullptr) {
        return;
    }
    if (with_secondary) {
        const long long sec = inventory_place_secondary();
        if (sec != 0LL) {
            const std::uint32_t st = static_cast<std::uint32_t>(sec & 0xFFFFLL);
            const int dx = static_cast<int>((sec >> 16) & 0xFLL) - 8;
            const int dy = static_cast<int>((sec >> 20) & 0xFLL) - 8;
            const int dz = static_cast<int>((sec >> 24) & 0xFLL) - 8;
            const int sx = x + dx;
            const int sy = y + dy;
            const int sz = z + dz;
            const std::uint32_t cur = mc_store_get(store, sx, sy, sz);
            if (st != 0U && cur != st &&
                mc::net::play_store_write_state_silent(store, sx, sy, sz, cur, st)) {
                (void)broadcast_play_block_update(sx, sy, sz, st);
                log_net_hot("play mod block secondary placed: (%d,%d,%d) state=%u -> %u "
                        "(companion of (%d,%d,%d) state=%u)",
                        sx, sy, sz, static_cast<unsigned>(cur), static_cast<unsigned>(st),
                        x, y, z, static_cast<unsigned>(new_state));
            }
        }
    }
    InventoryJni& jni = inventory_jni();
    if (!inventory_jni_ensure() || jni.mod_neighbor_updates == nullptr) {
        return;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return;
    }
    jintArray arr = static_cast<jintArray>(env->CallStaticObjectMethod(
        jni.cls, jni.mod_neighbor_updates, static_cast<jint>(old_state),
        static_cast<jint>(new_state), static_cast<jint>(x), static_cast<jint>(y),
        static_cast<jint>(z)));
    if (env->ExceptionCheck() == JNI_TRUE) {
        inventory_jni_note_exception(env, "modNeighborUpdates");
        env->ExceptionClear();
        arr = nullptr;
    }
    if (arr != nullptr) {
        const jsize n = env->GetArrayLength(arr);
        std::vector<jint> buf(static_cast<std::size_t>(n > 0 ? n : 1));
        if (n > 0) {
            env->GetIntArrayRegion(arr, 0, n, buf.data());
        }
        if (env->ExceptionCheck() == JNI_TRUE) {
            inventory_jni_note_exception(env, "modNeighborUpdates.region");
            env->ExceptionClear();
        } else {
            for (jsize i = 0; i + 3 < n; i += 4) {
                const int ux = static_cast<int>(buf[i]);
                const int uy = static_cast<int>(buf[i + 1]);
                const int uz = static_cast<int>(buf[i + 2]);
                const std::uint32_t ns = static_cast<std::uint32_t>(buf[i + 3]);
                const std::uint32_t cur = mc_store_get(store, ux, uy, uz);
                if (cur == ns) {
                    continue;
                }
                if (mc::net::play_store_write_state_silent(store, ux, uy, uz, cur, ns)) {
                    (void)broadcast_play_block_update(ux, uy, uz, ns);
                    log_net_hot("play mod block shape update: (%d,%d,%d) state=%u -> %u "
                            "(after change at (%d,%d,%d) %d -> %d)",
                            ux, uy, uz, static_cast<unsigned>(cur), static_cast<unsigned>(ns),
                            x, y, z, old_state, new_state);
                }
            }
        }
        env->DeleteLocalRef(arr);
    }
    inventory_detach(jni, attached);
}

// ---------------------------------------------------------------------------
//  block_destruction(0x05) 破坏进度动画广播
//
//  语义对齐 vanilla `ServerLevel.destroyBlockProgress(breakerId, pos, progress)`
//  （javap 逐条确认）：
//    · 遍历 PlayerList，**跳过 getId() == breakerId 的玩家**（破坏者本人不收）；
//    · progress 先 clamp(0, 10)；distance²(方块, 玩家) < 1024 才发；
//    · 线缆 ClientboundBlockDestructionPacket(breakerId, pos, progress)。
//  本实现只做"排除破坏者"这半边（与既有 block update 广播一致：不裁剪视距），
//  因为协议测试客户端就在附近；不伪造：只有生存模式调用点才会进来。
// ---------------------------------------------------------------------------
std::uint64_t broadcast_play_block_destruction(std::int32_t breaker_entity_id, int x,
                                               int y, int z, std::int32_t stage) {
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    if (slots.empty()) {
        return 0;
    }
    WriteBuffer frame;
    mc::net::append_play_block_destruction(frame, breaker_entity_id, x, y, z, stage);
    std::uint64_t sent = 0;
    for (const PlaySlotPtr& slot : slots) {
        // 不给破坏者本人（vanilla 语义：动画是"别的玩家看到的"）。
        if (!slot || slot->entity_id == breaker_entity_id) {
            continue;
        }
        if (play_slot_send_frame(slot, frame)) {
            ++sent;
        }
    }
    return sent;
}

// Sound Effect(0x73) 广播（本轮接线：开箱 / 关箱 / 攻击 / 受伤 四处触发）。
//
// **不接线方块破坏/放置音**：实测 Paper 的 sound_effect 里没有这两类（vanilla 的方块音
// 是客户端本地预测播放，服务端不发），接线会导致真实客户端听到两遍。
//
// 位置有两类语义：
//   · 方块音（箱子开/合）：位置 = **方块中心**，x/y/z 传方块整数坐标（下面这个 +0.5 版）；
//   · 实体音（攻击/受伤）：位置 = **实体真实位置**（f64，vanilla 直接 ×8），用 _at 版。
// source 用 SoundSource ordinal。本轮**不做视距裁剪**（所有 PLAY 连接都收同一帧）。
std::uint64_t broadcast_play_sound_effect_at(std::int32_t sound_registry_id, double x,
                                             double y, double z, float volume,
                                             float pitch, std::int32_t source) {
    WriteBuffer frame;
    mc::net::append_play_sound_effect(frame, sound_registry_id, x, y, z, volume, pitch,
                                      source);
    const std::uint64_t sent = broadcast_play_world_frame(frame);
    log_net_hot("play Sound Effect(0x%X) id=%d wire=%d pos=(%.3f,%.3f,%.3f) "
                "vol=%.2f pitch=%.2f source=%d -> %llu player(s)",
                static_cast<unsigned>(mc::net::kPlayClientboundSoundEffect),
                static_cast<int>(sound_registry_id),
                static_cast<int>(sound_registry_id + 1), x, y, z,
                static_cast<double>(volume), static_cast<double>(pitch),
                static_cast<int>(source), static_cast<unsigned long long>(sent));
    return sent;
}

// 方块音便捷版：x/y/z = 方块整数坐标，内部转方块中心（Paper 抓包实测开箱音
// 线缆 84,-468,-36 = 方块 (10,-59,-5) 的中心，即 8x+4）。
std::uint64_t broadcast_play_sound_effect(std::int32_t sound_registry_id, int x, int y,
                                          int z, float volume, float pitch,
                                          std::int32_t source) {
    return broadcast_play_sound_effect_at(sound_registry_id,
                                          static_cast<double>(x) + 0.5,
                                          static_cast<double>(y) + 0.5,
                                          static_cast<double>(z) + 0.5, volume, pitch,
                                          source);
}

// ---------------------------------------------------------------------------
//  P1-10：掉落物实体（minecraft:item，774 ENTITY_TYPE id=71）网络接线
//
//  职责：把 C++ 侧车（native/src/bridge/itemdrop.*，128 槽 SoA）里的掉落物变成
//  客户端真实可见/可拾取的实体。**单向依赖**：net 只调用 itemdrop/entitypool 的
//  公开 C API（不改侧车实现）。
//
//  线程模型（关键，决定没有数据竞争）：
//    · itemdrop 侧车是**单写者 = 宿主 tick 线程**：spawn/tick/pickup/despawn 全部
//      在 tick 线程执行；
//    · 连接线程只在破块"确认未取消"时把 spawn 请求放进**无锁队列**（一把短锁），
//      由 tick 线程 drain 后统一 spawn —— 侧车没有并发写者；
//    · 玩家实体池槽（拾取需要池内真实坐标）同样只由 tick 线程 spawn/despawn/写坐标；
//    · 客户端广播走 play_slot_send_frame（每槽 write_mutex），与连接线程自己的
//      写不会破坏帧边界（与区块/世界时间广播同一约定）。
//
//  协议（774；见 play_state.h 的 Add Entity / Set Entity Data 说明）：
//    · Add Entity(0x01)：entity_type = 71(minecraft:item)，UUID 由 wire entity id
//      确定性派生（该实体是服务端真实生成的，UUID 只是线缆标识，不伪造物品/位置）；
//    · Set Entity Data(0x61)：DATA_ITEM(index=8, serializer=7) 携带真实
//      ItemStack(count + itemRegistryId)；
//    · Remove Entities(0x4B)：合并/拾取/超时消失时移除；
//    · 进服首屏：新玩家在同一 tick 收到当前全部存活掉落物的 Add+Data 快照（不丢）。
//
//  与旧路径的关系：破块"确认未取消"后**不再直接入包**（P1-10 接线后的正式语义），
//  改为生成掉落物实体；玩家走近 → mc_itemdrop_pickup 走 Java 背包（JNI upcall）→
//  单发整包背包同步。无事件通道（bridge absent）分支仍保留"立即入包"兼容行为。
// ---------------------------------------------------------------------------
constexpr double kItemDropPickupRange = 1.5;  // 拾取半径（格，球形）
// 连接线程 → tick 线程的 spawn 请求（唯一跨线程数据；锁保护、tick 线程 swap 走）。
//
// Q/Ctrl+Q 丢物品（P0/P1 drop）：在破块掉落的基础上追加两个**可选**字段：
//   · velocity：真实客户端丢物是"抛出"（ItemEntity 初始速度沿视线/轻微随机），
//     不设置就原地生成；0,0,0 = 不调用 set_velocity（破块掉落路径逐字节不变）；
//   · nbt：ItemStack 的 DataComponentPatch 字节本体（自定义名/附魔等），由
//     InventoryBridge.itemComponents(II)[B 读取；空 = 无组件（破块掉落路径为空）。
struct PendingItemDropSpawn {
    double x = 0.0;
    double y = 0.0;
    double z = 0.0;
    std::int32_t item_id = 0;
    std::int32_t count = 0;
    double vx = 0.0;
    double vy = 0.0;
    double vz = 0.0;
    /* 拾取延迟（tick）：方块破坏 = MC_ITEMDROP_DEFAULT_PICKUP_DELAY(10)；
     * 玩家 Q 丢 = MC_ITEMDROP_THROWN_PICKUP_DELAY(40)，见 queue_itemdrop_spawn_for_player。 */
    std::uint32_t pickup_delay = MC_ITEMDROP_DEFAULT_PICKUP_DELAY;
    /* 投掷者 wire entity id（0 = 无）：仅玩家主动丢弃路径填写（vanilla setThrower 等价）。 */
    std::uint32_t thrower_entity_id = 0U;
    std::vector<std::uint8_t> nbt;  // 空 = 无组件（0,0 线缆由编码器补）
};
std::mutex g_itemdrop_spawn_mutex;
std::vector<PendingItemDropSpawn> g_itemdrop_spawn_queue;
// 以下状态**只由宿主 tick 线程访问**（无锁）。
struct KnownItemEntity {
    std::int32_t count = 0;
};
std::map<std::uint32_t, KnownItemEntity> g_known_item_entities;  // wire entity id → 已广播数量
std::map<std::int32_t, int> g_player_pool_slots;                 // 网络玩家 id → 实体池槽
std::map<std::int32_t, bool> g_itemdrop_synced_players;          // 已收到掉落物快照的玩家
std::uint64_t g_itemdrop_spawned_total = 0;
std::uint64_t g_itemdrop_spawn_failed_total = 0;
std::uint64_t g_itemdrop_picked_total = 0;
std::uint64_t g_itemdrop_removed_total = 0;
std::uint64_t g_itemdrop_merged_total = 0;
bool g_itemdrop_pool_logged = false;

/** 掉落物实体 UUID：由 wire entity id 确定性派生（客户端只把它当实体标识）。 */
void itemdrop_entity_uuid(std::uint32_t entity_id, std::uint8_t uuid[16]) {
    std::memset(uuid, 0, 16);
    uuid[0] = 0x4D;  // 'M'
    uuid[1] = 0x43;  // 'C'
    uuid[2] = 0x49;  // 'I'
    uuid[3] = 0x54;  // 'T'
    uuid[4] = static_cast<std::uint8_t>(entity_id >> 24U);
    uuid[5] = static_cast<std::uint8_t>(entity_id >> 16U);
    uuid[6] = static_cast<std::uint8_t>(((entity_id >> 8U) & 0x0FU) | 0x30U);  // UUID v3
    uuid[7] = static_cast<std::uint8_t>(entity_id & 0xFFU);
    uuid[8] = 0x80U;  // RFC 4122 variant
    uuid[9] = static_cast<std::uint8_t>(entity_id >> 24U);
    uuid[10] = static_cast<std::uint8_t>(entity_id >> 16U);
    uuid[11] = static_cast<std::uint8_t>(entity_id >> 8U);
    uuid[12] = static_cast<std::uint8_t>(entity_id);
    uuid[13] = 0x49;
    uuid[14] = 0x54;
    uuid[15] = 0x45;
}

/** 把一条掉落物实体（Add Entity + Set Entity Data）追加到帧缓冲。 */
bool append_item_entity_spawn(WriteBuffer& frame, const mc_itemdrop_view& view) {
    if (view.entity_id == 0U || view.entity_id > 0x7FFFFFFFU || view.item_id <= 0 ||
        view.count <= 0) {
        return false;
    }
    std::uint8_t uuid[16] = {};
    itemdrop_entity_uuid(view.entity_id, uuid);
    mc::net::PlayAddEntityTemplate tpl;
    if (!mc::net::play_add_entity_template_init(
            tpl, static_cast<std::int32_t>(view.entity_id), uuid,
            mc::net::kPlayEntityTypeItem)) {
        return false;
    }
    mc::net::append_play_add_entity(frame, tpl, view.x, view.y, view.z, 0.0F, 0.0F);
    mc::net::append_play_set_entity_data_item(frame,
                                              static_cast<std::int32_t>(view.entity_id),
                                              view.count, view.item_id);
    // 0x63 Set Entity Motion：Add Entity 不带速度，客户端只按"初始速度=0"自己模拟；
    // 不补这一包，客户端看不到抛出物的向前动能（物品原地竖直落地 = 用户实测
    // "无向前动能/立刻回背包"现象）。权威：ServerEntity.sendChanges 在
    // `needsSync`（ItemEntity.tick 里 deltaMovement 变化 > 0.01）时发
    // ClientboundSetEntityMotionPacket（build/tmp/decompiled/.../ServerEntity.java:238-256）。
    // 速度取侧车权威值；破块掉落速度恒 0 → 不发包（旧路径线缆逐字节不变）。
    if (view.vx != 0.0 || view.vy != 0.0 || view.vz != 0.0) {
        mc::net::append_play_entity_velocity(frame,
                                             static_cast<std::int32_t>(view.entity_id),
                                             view.vx, view.vy, view.vz);
    }
    return true;
}

std::uint64_t broadcast_item_entity_spawn(const mc_itemdrop_view& view) {
    WriteBuffer frame;
    if (!append_item_entity_spawn(frame, view)) {
        return 0;
    }
    const std::uint64_t sent = broadcast_play_world_frame(frame);
    log_net_hot("play item entity SPAWN: entity_id=%u slot=%d itemId=%d count=%d "
            "pos=(%.2f,%.2f,%.2f) v=(%.3f,%.3f,%.3f) pickup_delay=%u thrower=%u -> "
            "Add Entity(0x%X,type=%d) + Set Entity Data(0x%X)%s -> %llu player(s)",
            view.entity_id, view.slot, view.item_id, view.count, view.x, view.y, view.z,
            view.vx, view.vy, view.vz, view.pickup_delay, view.thrower_entity_id,
            static_cast<unsigned>(mc::net::kPlayClientboundAddEntity),
            mc::net::kPlayEntityTypeItem,
            static_cast<unsigned>(mc::net::kPlayClientboundSetEntityData),
            (view.vx != 0.0 || view.vy != 0.0 || view.vz != 0.0)
                ? " + Set Entity Motion(0x63)"
                : " (静止：无 0x63)",
            static_cast<unsigned long long>(sent));
    return sent;
}

std::uint64_t broadcast_item_entity_count(const mc_itemdrop_view& view) {
    WriteBuffer frame;
    mc::net::append_play_set_entity_data_item(
        frame, static_cast<std::int32_t>(view.entity_id), view.count, view.item_id);
    if (frame.size() == 0U) {
        return 0;
    }
    return broadcast_play_world_frame(frame);
}

std::uint64_t broadcast_item_entity_remove(std::uint32_t entity_id) {
    if (entity_id == 0U || entity_id > 0x7FFFFFFFU) {
        return 0;
    }
    const std::int32_t id = static_cast<std::int32_t>(entity_id);
    WriteBuffer frame;
    mc::net::append_play_remove_entities(frame, &id, 1);
    return broadcast_play_world_frame(frame);
}

/** 实体池 48B 槽布局（entity-pool-v1 §2.1 冻结）：+8 x / +16 y / +24 z（f64）。 */
void entity_pool_write_position(int slot, double x, double y, double z) {
    if (slot < 0 || static_cast<std::uint32_t>(slot) >= mc_entity_pool_capacity()) {
        return;
    }
    auto* pool = static_cast<std::uint8_t*>(mc_entity_pool());
    if (pool == nullptr) {
        return;
    }
    std::uint8_t* const target =
        pool + static_cast<std::size_t>(slot) * 48U;  // MC_ENTITY_SLOT_BYTES
    std::memcpy(target + 8, &x, sizeof(x));
    std::memcpy(target + 16, &y, sizeof(y));
    std::memcpy(target + 24, &z, sizeof(z));
}

/** tick 线程：为每个在线玩家维护一个实体池槽（拾取 API 需要池内真实坐标）。
 * 优先复用 Java McPlayer 已登记的槽（host_player_slot），避免同一玩家占两个池槽；
 * 只有宿主映射尚未就绪时才临时新建，并在离线时由本层回收。 */
std::unordered_set<std::int32_t> g_player_pool_owned;  // 本层新建、需本层回收的槽

/** host 注入的 "entity_id → Java McPlayer 实体池槽" 查询（未注入 = nullptr）。 */
using HostPlayerSlotProvider = int (*)(int entity_id);
HostPlayerSlotProvider g_host_player_slot_provider = nullptr;

int host_player_slot(std::int32_t entity_id) {
    const HostPlayerSlotProvider provider = g_host_player_slot_provider;
    return (provider != nullptr) ? provider(entity_id) : -1;
}

void itemdrop_net_sync_players(const std::vector<PlaySlotPtr>& slots) {
    for (const PlaySlotPtr& slot : slots) {
        if (!slot || slot->entity_id <= 0) {
            continue;
        }
        const mc::net::PlayPosition position = play_slot_position(slot);
        const int host_slot = host_player_slot(slot->entity_id);
        auto found = g_player_pool_slots.find(slot->entity_id);
        if (host_slot >= 0) {
            // Java 侧槽是权威：位置由 player_registry_on_move 同步，这里只登记映射
            // 供默认（非 Lite）拾取路径使用；绝不重复 spawn。
            if (found == g_player_pool_slots.end() ||
                found->second != host_slot) {
                if (found != g_player_pool_slots.end() &&
                    g_player_pool_owned.erase(slot->entity_id) != 0) {
                    mc_entity_despawn(found->second);
                }
                g_player_pool_slots[slot->entity_id] = host_slot;
            }
            entity_pool_write_position(host_slot, position.x, position.y, position.z);
            continue;
        }
        if (found == g_player_pool_slots.end()) {
            const int pool_slot = mc_entity_spawn(
                static_cast<std::uint32_t>(mc_entity_type_player), position.x,
                position.y, position.z, 20.0);
            if (pool_slot >= 0) {
                g_player_pool_slots.emplace(slot->entity_id, pool_slot);
                g_player_pool_owned.insert(slot->entity_id);
                log_net_hot("play itemdrop: player entity_id=%d -> temporary entity pool slot=%d "
                        "pos=(%.2f,%.2f,%.2f) (host mapping not ready; pickup only)",
                        slot->entity_id, pool_slot, position.x, position.y,
                        position.z);
            } else if (!g_itemdrop_pool_logged) {
                g_itemdrop_pool_logged = true;
                log_net_hot("play itemdrop: entity pool FULL -> player pickup disabled "
                        "(不伪造坐标/不静默丢物品)");
            }
        } else {
            entity_pool_write_position(found->second, position.x, position.y,
                                       position.z);
        }
    }
    // 离线玩家：只回收本层创建的槽；Java 槽由 player_registry_on_leave 负责。
    for (auto it = g_player_pool_slots.begin(); it != g_player_pool_slots.end();) {
        bool online = false;
        for (const PlaySlotPtr& slot : slots) {
            if (slot && slot->entity_id == it->first) {
                online = true;
                break;
            }
        }
        if (online) {
            ++it;
        } else {
            if (g_player_pool_owned.erase(it->first) != 0) {
                mc_entity_despawn(it->second);
            }
            it = g_player_pool_slots.erase(it);
        }
    }
}

// ===========================================================================
//  实体追踪 tick（Paper ServerEntity#sendChanges 等价实现，774）
//
//  权威源码：build/tmp/decompiled/net/minecraft/server/level/ServerEntity.java:150-260。
//  逐条对齐（本实现的判据全部抄自源码，不猜）：
//
//    · 位置基准 = VecDeltaCodec(base)；encode(v) = Math.round(v*4096)（1/4096 格）
//    · flag  = |packDegrees(yaw) - lastSentYRot| >= 1 || |pack(pitch) - lastSentXRot| >= 1
//    · flag1 = (cur-base)² >= 7.6293945E-6（TOLERANCE_LEVEL_POSITION）
//    · flag5 = 任一轴 encode(cur)-encode(base) 超出 i16 → **必须**发 0x23（绝对同步）
//    · flag5 → 0x23 sync_entity_position
//      否则 flag1 && flag → 0x34 entity_move_look（位移 + yaw/pitch）
//      否则 flag1         → 0x33 rel_entity_move（i16 定点位移）
//      否则 flag          → 0x36 entity_look（仅 yaw/pitch）
//    · 头朝向：|packDegrees(yHeadRot) - lastSentYHeadRot| >= 1 → 0x51 entity_head_rotation
//    · 速度：deltaMovement 变化 → 0x63 entity_velocity（本实现在击退/爆炸结算点直接发）
//
//  **明确简化（不冒充 vanilla）**：
//    1) 不发 `tickCount % 60 == 0` 的周期位置心跳、不发 `teleportDelay > 400` 的
//       周期绝对重同步 —— 判据要求 "0x23 只在 >8 格时发"，这里严格按 i16 溢出阈值；
//    2) onGround 变化不触发 0x23（vanilla 触发）：0x33/0x34/0x36 本身携带 onGround，
//       客户端以包内值为准，不需要绝对重同步；
//    3) 不含矿车（0x35 move_minecart）与骑乘分支：本服务端没有实体骑乘模型。
//  观察者集合 = 水平距离 <= 64 格（vanilla player 的 clientTrackingRange = 4 chunk），
//  即真实"追踪玩家"；实体自己的连接不回发位置（客户端本地预测），但**速度包**要发给
//  自己（Player.java:1201：受害者自己的客户端要从 0x63 得到击退速度）。
// ===========================================================================
namespace {

/** vanilla player 实体追踪半径 = clientTrackingRange 4 chunk = 64 格（水平判据）。 */
constexpr double kPlayTrackRangeBlocks = 64.0;
/** 每实体前 N 个追踪包逐条打证据行（之后限流，避免刷屏）。 */
constexpr std::uint64_t kPlayTrackLogPacketCount = 5;

bool lite_move_batch_enabled(std::size_t peers) noexcept {
    static const bool lite = [] {
        const char* value = std::getenv("ASTRIUM_LITE");
        return value && std::strcmp(value, "1") == 0;
    }();
    return lite && peers >= 3 && peers <= mc::net::RelativeMoveBatch::limit;
}

/** 追踪统计（单写者 = 宿主 tick 线程；用于周期诊断/带宽证据，不进默认输出）。 */
struct EntityTrackingStats {
    std::uint64_t rel_move = 0;      // 0x33
    std::uint64_t move_look = 0;     // 0x34
    std::uint64_t look = 0;          // 0x36
    std::uint64_t head = 0;          // 0x51
    std::uint64_t sync = 0;          // 0x23
    std::uint64_t velocity = 0;      // 0x63
    std::uint64_t frame_bytes = 0;   // 实际写出的字节数（含每接收者一份）
    std::uint64_t force_resync = 0;  // 因新观察者进服而发的绝对同步数
    std::uint64_t log_ticks = 0;     // 上次日志以来的 tick 数
};
EntityTrackingStats g_entity_track_stats;

/** i8 定点角度差（Java 里 byte 相减先提升成 int，不会溢出 8 位）。 */
bool track_angle_differs(std::int8_t a, std::int8_t b) {
    const int diff = static_cast<int>(a) - static_cast<int>(b);
    return diff >= 1 || diff <= -1;
}

/**
 * 把一帧发给"观察者"（trackedPlayers 等价）。
 * @param subject 被追踪实体；@param include_self=true 时也发给它自己的连接（速度包）。
 * @return 成功写出位数；*out_bytes 累加 frame.size() × 接收者数（带宽证据）。
 */
std::uint64_t track_fanout(const std::vector<PlaySlotPtr>& slots,
                           const PlaySlotPtr& subject, bool include_self,
                           const WriteBuffer& frame, std::uint64_t* out_bytes) {
    if (frame.size() == 0U) {
        return 0;
    }
    const mc::net::PlayPosition subject_position = play_slot_position(subject);
    std::uint64_t sent = 0;
    for (const PlaySlotPtr& other : slots) {
        if (!other || other->entity_id <= 0) {
            continue;
        }
        if (!include_self && other == subject) {
            continue;  // 自己的位置由本地预测，不回发（避免抖动）
        }
        // B2：跨维度实体不可见（不同维度的观察者不收该实体追踪包）。
        if (other->dimension.load(std::memory_order_acquire) !=
            subject->dimension.load(std::memory_order_acquire)) {
            continue;
        }
        const mc::net::PlayPosition other_position = play_slot_position(other);
        const double dx = subject_position.x - other_position.x;
        const double dz = subject_position.z - other_position.z;
        if (dx * dx + dz * dz > kPlayTrackRangeBlocks * kPlayTrackRangeBlocks) {
            continue;  // 不在追踪范围：不是该实体的 tracked player
        }
        if (play_slot_send_frame(other, frame)) {
            ++sent;
        }
    }
    if (out_bytes != nullptr && sent > 0) {
        *out_bytes += static_cast<std::uint64_t>(frame.size()) * sent;
    }
    return sent;
}

}  // namespace

bool change_world_difficulty(std::int32_t difficulty) {
    if (difficulty < kPlayDifficultyPeaceful || difficulty > kPlayDifficultyHard) {
        return false;
    }
    std::lock_guard<std::mutex> guard(g_difficulty_broadcast_mutex);
    PlayDifficultyState state = play_difficulty_state();
    if (state.difficulty == difficulty) {
        return false;
    }
    const std::int32_t previous = state.difficulty;
    state.difficulty = difficulty;
    play_store_difficulty_state(state);
    const std::uint64_t recipients = broadcast_play_difficulty(state);
    log_net("play world difficulty %d -> %d locked=%d -> Change Difficulty(0x%X) "
            "broadcast to %llu PLAY connection(s)",
            static_cast<int>(previous), static_cast<int>(difficulty), state.locked ? 1 : 0,
            static_cast<unsigned>(kPlayClientboundChangeDifficulty),
            static_cast<unsigned long long>(recipients));
    return true;
}

/**
 * 0x63 entity_velocity：击退/爆炸后的速度变化广播。
 *
 * 公式 = vanilla `LivingEntity.hurtServer` 的 `knockback(0.4F, d, d1)`（源码
 * build/tmp/decompiled/net/minecraft/world/entity/LivingEntity.java:1521-1528）：
 *   d/d1 = 伤害源位置 - 受害者位置（水平两轴）；
 *   `LivingEntity.knockback`（:2030-2050）：vec3 = normalize(d,0,d1)*strength，
 *   final = (dm.x/2 - vec3.x, onGround ? min(0.4, dm.y/2+strength) : dm.y,
 *            dm.z/2 - vec3.z)。玩家 dm≈0 → v = (-unit_x*0.4, onGround?0.4:0, -unit_z*0.4)。
 * 即"把受害者朝远离攻击者方向推 0.4 格/tick"。接收者 = 观察者 + 受害者自己
 * （Player.java:1201 对受害者自己的连接发 0x63；ServerEntity:282 也 sendToTracking...AndSelf）。
 */
void entity_track_knockback(std::int32_t victim_entity_id, std::int32_t attacker_entity_id,
                            double attacker_x, double attacker_z) {
    const PlaySlotPtr victim = play_slot_by_entity(victim_entity_id);
    if (!victim) {
        return;  // 受害者已退服/离线：不发（不伪造实体）
    }
    const mc::net::PlayPosition victim_position = play_slot_position(victim);
    double dx = attacker_x - victim_position.x;
    double dz = attacker_z - victim_position.z;
    const double length = std::sqrt(dx * dx + dz * dz);
    constexpr double kHurtKnockback = 0.4;  // LivingEntity.hurtServer 的 0.4F
    double vx = 0.0;
    double vz = 0.0;
    if (length > 1.0E-5) {
        vx = -dx / length * kHurtKnockback;
        vz = -dz / length * kHurtKnockback;
    } else {
        // 完全重合（vanilla 用随机方向跳出 while(x²+z²<1e-5)；这里取确定方向，
        // 保证可复现，不用随机数）。+X 方向与攻击者朝向无关，只求不为零向量。
        vx = kHurtKnockback;
    }
    const double vy = victim_position.on_ground ? 0.4 : 0.0;
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    mc::net::WriteBuffer frame;
    mc::net::append_play_entity_velocity(frame, victim_entity_id, vx, vy, vz);
    std::uint64_t bytes = 0;
    const std::uint64_t recipients = track_fanout(slots, victim, true, frame, &bytes);
    ++g_entity_track_stats.velocity;
    g_entity_track_stats.frame_bytes += bytes;
    log_net_hot("play entity velocity(0x%X): entity_id=%d v=(%.3f,%.3f,%.3f) "
                "(knockback by attacker=%d, vanilla hurtServer 0.4F) -> %llu player(s), "
                "%zuB/frame",
                static_cast<unsigned>(mc::net::kPlayClientboundEntityVelocity),
                victim_entity_id, vx, vy, vz, attacker_entity_id,
                static_cast<unsigned long long>(recipients), frame.size());
}

/**
 * 每 tick 的实体追踪（由 Acceptor::tick_world 调用，宿主 tick 线程）。
 *
 * 单写者：PlaySlot::track_* 只在这里读写（track_force_resync 例外，见注释）。
 * 无在线玩家时只做一次 vector 快照判断即返回（默认运行零成本、零输出）。
 */
void entity_tracking_net_tick() {
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    if (slots.empty()) {
        return;  // 默认运行（无 PLAY 连接）：零成本、零输出
    }
    std::uint64_t tick_bytes = 0;
    std::uint64_t tick_packets = 0;
    const bool batch_moves = lite_move_batch_enabled(slots.size());
    RelativeMoveBatch moves;
    const auto flush_moves = [&] {
        tick_bytes += moves.flush([&](std::size_t i, RelativeMoveBatch::Bytes bytes) {
            return play_slot_send(slots[i], bytes.data(), bytes.size());
        }, [&](std::size_t i, RelativeMoveBatch::Position pos) {
            auto& player = *slots[i];
            player.track_base_x = pos.x;
            player.track_base_y = pos.y;
            player.track_base_z = pos.z;
            ++player.track_packets;
            ++g_entity_track_stats.rel_move;
            ++tick_packets;
        });
    };
    // 特殊帧与首批诊断帧仍立即发送，先提交排在它们前面的普通位移。
    const auto send_now = [&](const PlaySlotPtr& subject, const WriteBuffer& frame) {
        flush_moves();
        return track_fanout(slots, subject, false, frame, &tick_bytes);
    };
    for (std::size_t index = 0; index < slots.size(); ++index) {
        const PlaySlotPtr& subject = slots[index];
        if (!subject || subject->entity_id <= 0 || !subject->track_init) {
            continue;  // 基线未建立（不可达：注册时已 init）→ 本 tick 不发（绝不发相对位移）
        }
        const mc::net::PlayPosition position = play_slot_position(subject);
        ++subject->track_ticks;
        const std::int8_t yaw_packed = mc::net::play_pack_degrees(position.yaw);
        const std::int8_t pitch_packed = mc::net::play_pack_degrees(position.pitch);
        const bool rotation_changed =
            track_angle_differs(yaw_packed, subject->track_last_yaw) ||
            track_angle_differs(pitch_packed, subject->track_last_pitch);

        // ---- 1) 新观察者进服 → 绝对重同步（vanilla ServerEntity#onPlayerAdd 的 forceStateResync）----
        // 只有"当前权威位置/朝向已偏离 base"时才真发 0x23：新观察者的 Add Entity 用的就是
        // 当前坐标，若 base 与当前一致（实体空闲时常见），其客户端起点已经精确等于 base，
        // 再补一帧绝对包只会多一个 0x23（判据要求 0x23 只在大位移时出现）。
        bool resync_sent = false;
        if (subject->track_force_resync.exchange(false, std::memory_order_relaxed)) {
            const double rdx = position.x - subject->track_base_x;
            const double rdy = position.y - subject->track_base_y;
            const double rdz = position.z - subject->track_base_z;
            const bool base_differs =
                (rdx * rdx + rdy * rdy + rdz * rdz) >=
                    mc::net::kPlayTrackPosToleranceSq ||
                track_angle_differs(yaw_packed, subject->track_last_yaw) ||
                track_angle_differs(pitch_packed, subject->track_last_pitch);
            if (base_differs) {
                mc::net::WriteBuffer frame;
                mc::net::append_play_sync_entity_position(
                    frame, subject->entity_id, position.x, position.y, position.z, 0.0,
                    0.0, 0.0, position.yaw, position.pitch, position.on_ground);
                const std::uint64_t recipients = send_now(subject, frame);
                if (recipients > 0) {
                    subject->track_base_x = position.x;
                    subject->track_base_y = position.y;
                    subject->track_base_z = position.z;
                    subject->track_last_yaw = yaw_packed;
                    subject->track_last_pitch = pitch_packed;
                    ++subject->track_packets;
                    ++g_entity_track_stats.sync;
                    ++g_entity_track_stats.force_resync;
                    ++tick_packets;
                    resync_sent = true;
                }
            }
        }
        if (!resync_sent) {
            // ---- 2) 相对位移判据（ServerEntity:172-215 逐条）----
            const double base_dx = position.x - subject->track_base_x;
            const double base_dy = position.y - subject->track_base_y;
            const double base_dz = position.z - subject->track_base_z;
            const bool position_changed =
                (base_dx * base_dx + base_dy * base_dy + base_dz * base_dz) >=
                mc::net::kPlayTrackPosToleranceSq;
            // flag5：i16 定点能否表示（超出 → 0x23 绝对同步，阈值 ±32767/4096 ≈ ±7.9998 格）
            const std::int64_t enc_x = mc::net::play_vec_delta_encode(position.x) -
                                       mc::net::play_vec_delta_encode(subject->track_base_x);
            const std::int64_t enc_y = mc::net::play_vec_delta_encode(position.y) -
                                       mc::net::play_vec_delta_encode(subject->track_base_y);
            const std::int64_t enc_z = mc::net::play_vec_delta_encode(position.z) -
                                       mc::net::play_vec_delta_encode(subject->track_base_z);
            const bool out_of_range = enc_x < -32768 || enc_x > 32767 || enc_y < -32768 ||
                                      enc_y > 32767 || enc_z < -32768 || enc_z > 32767;
            if (out_of_range) {
                mc::net::WriteBuffer frame;
                mc::net::append_play_sync_entity_position(
                    frame, subject->entity_id, position.x, position.y, position.z, 0.0,
                    0.0, 0.0, position.yaw, position.pitch, position.on_ground);
                const std::uint64_t recipients = send_now(subject, frame);
                if (recipients > 0) {
                    subject->track_base_x = position.x;
                    subject->track_base_y = position.y;
                    subject->track_base_z = position.z;
                    subject->track_last_yaw = yaw_packed;
                    subject->track_last_pitch = pitch_packed;
                    ++subject->track_packets;
                    ++g_entity_track_stats.sync;
                    ++tick_packets;
                    log_net_hot("play entity tracking: 0x%X sync_entity_position "
                                "entity_id=%d delta=(%.3f,%.3f,%.3f) > %.4f blocks "
                                "(i16 fixed-point overflow) -> %llu player(s)",
                                static_cast<unsigned>(
                                    mc::net::kPlayClientboundSyncEntityPosition),
                                subject->entity_id, base_dx, base_dy, base_dz,
                                mc::net::kPlayRelMoveMaxBlocks,
                                static_cast<unsigned long long>(recipients));
                }
            } else if (position_changed || rotation_changed) {
                // i16 定点位移（1/4096 格；cast 不会溢出：已由 out_of_range 保证在范围内）
                const std::int16_t rel_x = static_cast<std::int16_t>(enc_x);
                const std::int16_t rel_y = static_cast<std::int16_t>(enc_y);
                const std::int16_t rel_z = static_cast<std::int16_t>(enc_z);
                mc::net::WriteBuffer frame;
                if (position_changed && rotation_changed) {
                    mc::net::append_play_entity_move_look(frame, subject->entity_id, rel_x,
                                                          rel_y, rel_z, yaw_packed,
                                                          pitch_packed, position.on_ground);
                } else if (position_changed) {
                    mc::net::append_play_rel_entity_move(frame, subject->entity_id, rel_x,
                                                         rel_y, rel_z, position.on_ground);
                } else {
                    mc::net::append_play_entity_look(frame, subject->entity_id, yaw_packed,
                                                     pitch_packed, position.on_ground);
                }
                bool queued = false;
                if (batch_moves && position_changed && !rotation_changed &&
                    subject->track_packets >= kPlayTrackLogPacketCount) {
                    const RelativeMoveBatch::Position subject_position{position.x, position.y, position.z};
                    const auto origin = play_slot_position(subject);
                    queued = moves.append(
                        index, slots.size(), subject_position,
                        RelativeMoveBatch::Bytes{frame.data(), frame.size()},
                        [&](std::size_t peer) {
                            if (!slots[peer] || slots[peer]->entity_id <= 0 || slots[peer] == subject) return false;
                            const auto observer = play_slot_position(slots[peer]);
                            return RelativeMoveBatch::in_range(
                                {origin.x, origin.y, origin.z}, {observer.x, observer.y, observer.z},
                                kPlayTrackRangeBlocks);
                        });
                }
                const std::uint64_t recipients = queued ? 0 : send_now(subject, frame);
                if (recipients > 0) {
                    if (position_changed) {  // flag3：只有真的发了位置才推进 base
                        subject->track_base_x = position.x;
                        subject->track_base_y = position.y;
                        subject->track_base_z = position.z;
                    }
                    if (rotation_changed) {
                        subject->track_last_yaw = yaw_packed;
                        subject->track_last_pitch = pitch_packed;
                    }
                    ++subject->track_packets;
                    ++tick_packets;
                    if (position_changed && rotation_changed) {
                        ++g_entity_track_stats.move_look;
                    } else if (position_changed) {
                        ++g_entity_track_stats.rel_move;
                    } else {
                        ++g_entity_track_stats.look;
                    }
                    if (subject->track_packets <= kPlayTrackLogPacketCount) {
                        // 证据行（每实体前几条）：证明 0x33 的 i16 定点位移真的上线缆
                        log_net_hot("play entity tracking: 0x%X entity_id=%d "
                                    "pos=(%.3f,%.3f,%.3f) fixed=(%d,%d,%d) "
                                    "(1/4096 block) yaw=%d pitch=%d on_ground=%d -> "
                                    "%llu player(s), %zuB/frame",
                                    static_cast<unsigned>(position_changed
                                        ? (rotation_changed ? mc::net::kPlayClientboundEntityMoveLook
                                                            : mc::net::kPlayClientboundRelEntityMove)
                                        : mc::net::kPlayClientboundEntityLook),
                                    subject->entity_id, position.x, position.y, position.z,
                                    static_cast<int>(rel_x), static_cast<int>(rel_y),
                                    static_cast<int>(rel_z), static_cast<int>(yaw_packed),
                                    static_cast<int>(pitch_packed),
                                    position.on_ground ? 1 : 0,
                                    static_cast<unsigned long long>(recipients), frame.size());
                    }
                }
            }
        }

        // ---- 3) 头朝向（ServerEntity:255-258）：|packDegrees(yHeadRot) - last| >= 1 ----
        // 本服务端的 yHeadRot = yaw（无独立头部建模），所以"转头"= yaw 变化 → 0x51。
        const std::int8_t head_packed = mc::net::play_pack_degrees(position.yaw);
        if (track_angle_differs(head_packed, subject->track_last_head)) {
            mc::net::WriteBuffer frame;
            mc::net::append_play_entity_head_rotation(frame, subject->entity_id, head_packed);
            const std::uint64_t recipients = send_now(subject, frame);
            if (recipients > 0) {
                subject->track_last_head = head_packed;
                ++subject->track_packets;
                ++g_entity_track_stats.head;
                ++tick_packets;
                if (subject->track_packets <= kPlayTrackLogPacketCount) {
                    log_net_hot("play entity tracking: 0x%X entity_head_rotation "
                                "entity_id=%d headYaw=%d (yaw=%.2f, fixed 256/360) -> "
                                "%llu player(s)",
                                static_cast<unsigned>(mc::net::kPlayClientboundEntityHeadRotation),
                                subject->entity_id, static_cast<int>(head_packed),
                                static_cast<double>(position.yaw),
                                static_cast<unsigned long long>(recipients));
                }
            }
        }
    }

    flush_moves();
    g_entity_track_stats.frame_bytes += tick_bytes;
    ++g_entity_track_stats.log_ticks;
    // 周期诊断（只在"有追踪流量"时输出；无 PLAY 连接时上方早退，默认输出逐字不变）。
    if (g_entity_track_stats.log_ticks >= 100) {
        const std::uint64_t total_frames = g_entity_track_stats.rel_move +
                                           g_entity_track_stats.move_look +
                                           g_entity_track_stats.look +
                                           g_entity_track_stats.head +
                                           g_entity_track_stats.sync +
                                           g_entity_track_stats.velocity;
        if (total_frames > 0) {
            log_net_hot("play entity tracking[100t]: 0x%X rel_move=%llu 0x%X move_look=%llu "
                        "0x%X look=%llu 0x%X head_rotation=%llu 0x%X sync_position=%llu "
                        "(force_resync=%llu) 0x%X velocity=%llu | tracked=%zu entities, "
                        "frames=%llu bytes=%llu (avg %.1fB/frame) | 旧路径每移动包 "
                        "0x%X=64B 全量传送已停用",
                        static_cast<unsigned>(mc::net::kPlayClientboundRelEntityMove),
                        static_cast<unsigned long long>(g_entity_track_stats.rel_move),
                        static_cast<unsigned>(mc::net::kPlayClientboundEntityMoveLook),
                        static_cast<unsigned long long>(g_entity_track_stats.move_look),
                        static_cast<unsigned>(mc::net::kPlayClientboundEntityLook),
                        static_cast<unsigned long long>(g_entity_track_stats.look),
                        static_cast<unsigned>(mc::net::kPlayClientboundEntityHeadRotation),
                        static_cast<unsigned long long>(g_entity_track_stats.head),
                        static_cast<unsigned>(mc::net::kPlayClientboundSyncEntityPosition),
                        static_cast<unsigned long long>(g_entity_track_stats.sync),
                        static_cast<unsigned long long>(g_entity_track_stats.force_resync),
                        static_cast<unsigned>(mc::net::kPlayClientboundEntityVelocity),
                        static_cast<unsigned long long>(g_entity_track_stats.velocity),
                        slots.size(),
                        static_cast<unsigned long long>(total_frames),
                        static_cast<unsigned long long>(g_entity_track_stats.frame_bytes),
                        static_cast<double>(g_entity_track_stats.frame_bytes) /
                            static_cast<double>(total_frames),
                        static_cast<unsigned>(mc::net::kPlayClientboundTeleportEntity));
        }
        g_entity_track_stats.log_ticks = 0;
    }
}

/** tick 线程：tick 物理 → 拾取 → 客户端实体集合 reconcile（新增/合并/移除）。 */
// ===========================================================================
//  事件生产者修复（2026-12-11）：真实客户端攻击实体（Use Entity 0x19 mouse=attack）
//
//  为什么需要本模块：仲裁报告 §2.1#6 的实测结论是"伤害事件仅探针构造，没有真实
//  生产者"—— C++ 从不推 EV_ENTITY_DAMAGE，真实客户端受击/攻击不会触发
//  EntityDamageEvent。本条链路把真实网络攻击变成真生产者：
//
//    连接线程（handle_play_use_entity）: 解析 0x19 → 校验结构 → 入线程安全队列
//    tick 线程（combat_net_tick，由 Acceptor::tick_world 在 itemdrop_net_tick 之后调）
//      → 用“网络 entity_id → Java McPlayer 池槽”绑定表解析攻击者/受害者池槽
//      → 在线/自身/距离校验 → mc_combat_attack（完整 C++ 战斗语义）结算
//      → 推 EV_ENTITY_DAMAGE(type=7)，Java tick 线程派发 Bukkit EntityDamageEvent
//      → 插件取消 → JNI combatRestoreHealth 回滚血量（真·血量回滚）
//
//  线程模型（硬）：战斗侧车 = Java tick 线程（JNI）+ 本 tick 线程写，连接线程**只入队**
//  不直接结算（避免与 Java tick 线程的 combat 访问并发）。队列有上限（256）防刷包。
//
//  **跨 target 架构约束**：绑定表（网络 entity_id → Java 实体池槽）由 **host** 侧
//  （jvm_host.cpp，知道 Java McPlayer 的池槽）维护；本文件属于 mcchajian_bridge.dll，
//  **不能直接引用 host 的符号**。因此 host 启动时通过
//  `mc_bridge_set_host_player_slot_provider()` 注入查询函数指针（host → bridge 方向
//  允许）；provider 未注入时查询返回 -1，攻击明确不结算（不伪造）。
//
//  明确简化（不冒充 vanilla）：伤害固定 = 空手 1.0 点（主手武器/附魔/暴击/护甲未建模）；
//  距离上限 6 格（vanilla 约 3 格，这里只做"明显作弊"拒绝）。
// ===========================================================================
namespace {

struct PendingEntityAttack {
    std::int32_t attacker_entity_id = 0;
    std::int32_t target_entity_id = 0;
};

std::mutex g_combat_attack_mutex;
std::vector<PendingEntityAttack> g_combat_attack_queue;

/** 空手攻击伤害（vanilla Player default attack damage = 1.0；武器未建模）。 */
constexpr float kPlayerAttackDamage = 1.0F;
/** 攻击距离上限（格）²：只用于拒绝明显作弊（vanilla 约 3 格）。 */
constexpr double kPlayerAttackMaxDistanceSq = 6.0 * 6.0;

std::atomic<std::uint64_t> g_combat_attack_received{0};
std::atomic<std::uint64_t> g_combat_attack_settled{0};
std::atomic<std::uint64_t> g_combat_attack_rejected{0};
std::atomic<std::uint64_t> g_combat_attack_overflow{0};
// round 133：/gamerule pvp 门控（玩家→玩家 Use Entity ATTACK）；默认允许。
std::atomic<bool> g_pvp_enabled{true};
// round 140：/gamerule doTileDrops 门控（玩家破坏方块的方块本体掉落）；默认 true。
// false 时方块照常破坏、方块本体/战利品表不生成掉落物；容器内容物走独立路径仍掉落。
std::atomic<bool> g_do_tile_drops{true};
// round 145：Java 侧 keepInventory / doImmediateRespawn 运行期标志的 native 镜像。
// 查询权威仍在 Java（PlayerDeathHandler）；镜像仅用于关停时写入 level.dat。
// 启动时 native 从 level.dat 读取并设置；Java Bootstrap.start 亦从 level.dat 初始化。
std::atomic<bool> g_keep_inventory{false};
std::atomic<bool> g_immediate_respawn{false};
// round 146：Java 侧 max_block_modifications 运行期覆盖的 native 镜像（默认 32768；
// 仅用于关停写入 level.dat；查询/校验权威在 Java McWorld；启动时从 level.dat 读入）。
std::atomic<int> g_max_block_modifications{32768};

/** 连接线程入口：把一次真实攻击排队给 tick 线程（不阻塞、不结算）。 */
void enqueue_player_attack(std::int32_t attacker_entity_id, std::int32_t target_entity_id) {
    constexpr std::size_t kMaxPending = 256;
    std::lock_guard<std::mutex> guard(g_combat_attack_mutex);
    if (g_combat_attack_queue.size() >= kMaxPending) {
        g_combat_attack_overflow.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    PendingEntityAttack request;
    request.attacker_entity_id = attacker_entity_id;
    request.target_entity_id = target_entity_id;
    g_combat_attack_queue.push_back(request);
    g_combat_attack_received.fetch_add(1, std::memory_order_relaxed);
}

/** 非法/被拒绝的排队攻击日志（前 8 条 + 每 100 条；不刷屏）。 */
void log_combat_attack_rejected(std::uint64_t count, std::int32_t attacker,
                                std::int32_t target, const char* reason) {
    if (count <= 8ULL || count % 100ULL == 0ULL) {
        log_net_hot("play Use Entity ATTACK rejected: attacker=%d target=%d: %s "
                    "[rejected_total=%llu; no damage settled, no event]",
                    attacker, target, reason,
                    static_cast<unsigned long long>(count));
    }
}

// ---------------------------------------------------------------------------
//  玩家死亡检测（ClientboundPlayerCombatKillPacket 0x42 的真实生产者）
//
//  Paper 发送点：ServerPlayer#die → sendClientboundPlayerCombatKillPacket
//  （任何死因都经过 die()，每条命只发一次）。本运行时存在两条死亡路径：
//    (a) C++ mc_combat_attack 返回 MC_COMBAT_KILL（正常近战致死）；
//    (b) Java 侧监听器直接写实体池（如 DemoPlugin 对 McEntity.damage()），
//        C++ 看不到 KILL 返回码，但池里 dead 位会在同一/下一 tick 变 1。
//  因此生产者取"实体池 alive→dead 的状态迁移"，而不是只认 (a)：两条路径都覆盖，
//  且同一玩家同一命只会发 1 次 0x42（重复死亡不会刷屏）。
//
//  并发：本状态只由宿主 tick 线程读写（combat_net_tick 与 player_death_watch_tick
//  同一线程调用）→ 不需要锁。killer 由 combat_net_tick 在每次成功结算时记录。
// ---------------------------------------------------------------------------
struct PlayerDeathWatch {
    std::int32_t last_attacker_id = 0;  // 最后成功伤害的攻击者网络实体 id（0=无）
    std::string last_attacker_name;     // 攻击者显示名（mob 死亡消息用；空 = 回落玩家名）
    bool death_reported = false;        // 本次死亡已发过 0x42
};
std::unordered_map<std::int32_t, PlayerDeathWatch>& player_death_watch() {
    static std::unordered_map<std::int32_t, PlayerDeathWatch> watches;
    return watches;
}

// ---------------------------------------------------------------------------
//  P0：受伤后客户端血量同步（Set Health 0x66 + Set Entity Data 0x61）
//
//  Paper 权威：ServerPlayer#hurtServer 末尾
//    this.connection.send(new ClientboundSetHealthPacket(
//        getHealth(), getFoodData().getFoodLevel(),
//        getFoodData().getSaturationLevel()))
//  → **每次真实受伤**都给受害者本人发一次 0x66；血量变化同时走 0x61（key=9 health）。
//  本运行时受伤前没有这两条发送点（0x66 只在 join/respawn/eat），受害者客户端心形
//  血条挨打后不动 —— 本条补上"战斗结算 → 受害者血量同步"。
//
//  为什么不在 combat_net_tick 里立即发（架构边界）：EV_ENTITY_DAMAGE 在 tick 末尾
//  才由 Java 派发；插件取消时 Bootstrap 会经 NativeBridge.combatRestoreHealth 回滚
//  血量。若同一 tick 立即下发，客户端会看到"已被回滚的血量"（与服务端长期脱节）。
//  因此结算时只登记"待确认"（受害者 entity id + 结算后血量），由 tick 线程下一 tick
//  （Java 派发/回滚之后）调 flush_combat_health_sync()：
//    · 血量仍等于结算值 → 真受伤，发 0x66（health/food/sat）+ 0x61（health）→ 仅受害者；
//    · 血量已变化（插件取消回滚/其它伤害）→ 不发（绝不把过期血量推给客户端）；
//    · 受害者已离线/未绑定 → 不发并记日志。
//  性能：只有真实伤害才登记；无伤害时每 tick 仅一次 unordered_map::empty() 判断，
//  不做任何血量扫描、不产生日志（默认 43 行基线不变）。
// ---------------------------------------------------------------------------
struct PendingCombatHealthSync {
    float settled_health = 0.0F;  // 结算后的服务端血量（= C++ 实体池真值）
};
std::unordered_map<std::int32_t, PendingCombatHealthSync>& combat_pending_health_sync() {
    static std::unordered_map<std::int32_t, PendingCombatHealthSync> pending;
    return pending;
}

// ---------------------------------------------------------------------------
//  B1c：生存/效果结算（药水效果、摔落/火焰/岩浆/溺水/饥饿/虚空、自然回血）
//
//  权威：玩家血量/食物/饱和度在 C++ 实体池与 Java 真实状态；效果在 ext 侧车
//  （mc_ext_state，Java 写、seqlock）。本 tick 只做"效果/环境 → 真实扣血/回血"，
//  不模拟移动（速度等客户端权威效果仍由客户端预测）。
// ---------------------------------------------------------------------------
struct SurvivalEffects {
    int strength = -1;
    int jump_boost = -1;
    int regeneration = -1;
    int resistance = -1;
    int fire_resistance = -1;
    int water_breathing = -1;
    int weakness = -1;
    int poison = -1;
    int wither = -1;
    int slow_falling = -1;
};

// ext 侧车效果表（1024 位活跃位图；MOB_EFFECT 注册表 id：
// 4 strength / 7 jump_boost / 9 regeneration / 10 resistance / 11 fire_resistance /
// 12 water_breathing / 17 weakness / 18 poison / 19 wither / 27 slow_falling）。
SurvivalEffects survival_collect_effects(const mc_ext_state* ext, std::uint64_t now,
                                         std::uint32_t entity_id) {
    SurvivalEffects out;
    if (ext == nullptr || entity_id == 0) return out;
    for (int attempt = 0; attempt < 3; ++attempt) {
        const std::uint64_t s1 = ext->header.effect_seq;
        if ((s1 & 1u) != 0u) continue;
        SurvivalEffects tmp;
        for (int i = 0; i < static_cast<int>(MC_EFFECT_CAPACITY); ++i) {
            if ((ext->header.active_effect_bitmap[i >> 3] & (1u << (i & 7))) == 0u) continue;
            const mc_effect_slot& slot = ext->effects[i];
            if (!slot.active || slot.entity_id != entity_id) continue;
            if (slot.expire_tick != 0 && slot.expire_tick <= now) continue;
            const int amp = static_cast<int>(slot.amplifier);
            switch (slot.effect_id) {
                case 4: tmp.strength = amp; break;
                case 7: tmp.jump_boost = amp; break;
                case 9: tmp.regeneration = amp; break;
                case 10: tmp.resistance = amp; break;
                case 11: tmp.fire_resistance = amp; break;
                case 12: tmp.water_breathing = amp; break;
                case 17: tmp.weakness = amp; break;
                case 18: tmp.poison = amp; break;
                case 19: tmp.wither = amp; break;
                case 27: tmp.slow_falling = amp; break;
                default: break;
            }
        }
        const std::uint64_t s2 = ext->header.effect_seq;
        if (s1 == s2) return tmp;
    }
    return out;
}

// 玩家主手物品 → 近战伤害（vanilla 1.21.11 基础值；空手 1.0，武器按材质/种类）。
// 数据源 = Java 真实背包主手物品（heldItemDebug 文本：`slot=0 DIAMOND_SWORD x1 ...`）。
// 只在真实攻击结算时查询一次；非武器/空手 = 空手伤害 1.0。
// 未建模：附魔/暴击/冷却/护甲/盾牌/横扫（与既有 combat.h 简化声明一致）。
float player_attack_damage_for(std::int32_t attacker_entity_id) {
    float damage = kPlayerAttackDamage;
    InventoryEntityScope scope(attacker_entity_id);
    const std::string held = inventory_held_item_debug();
    struct WeaponDamage { const char* material; float sword; float axe; };
    static constexpr WeaponDamage kWeapons[] = {
        {"WOODEN_", 4.0f, 7.0f}, {"STONE_", 5.0f, 9.0f}, {"IRON_", 6.0f, 9.0f},
        {"DIAMOND_", 7.0f, 9.0f}, {"GOLDEN_", 4.0f, 7.0f}, {"NETHERITE_", 8.0f, 10.0f},
    };
    if (held.find("SWORD") != std::string::npos) {
        for (const auto& w : kWeapons) {
            if (held.find(std::string(w.material) + "SWORD") != std::string::npos) {
                return w.sword;
            }
        }
    } else if (held.find("AXE") != std::string::npos) {
        for (const auto& w : kWeapons) {
            if (held.find(std::string(w.material) + "AXE") != std::string::npos) {
                return w.axe;
            }
        }
    } else if (held.find("TRIDENT") != std::string::npos) {
        return 9.0f;
    }
    // B1c：力量（+3/级）/虚弱（-4/级）实际改变近战伤害（vanilla 属性修饰符数值）；
    // 下限 0.5 与玩家基础攻击属性下限同义。
    const std::uint64_t now = mcchajian::bridge::hot::host_tick(mc_bridge_current());
    const SurvivalEffects fx = survival_collect_effects(
        mcchajian::bridge::hot::ext_state(), now,
        static_cast<std::uint32_t>(attacker_entity_id));
    if (fx.strength >= 0) {
        damage += 3.0f * static_cast<float>(fx.strength + 1);
    }
    if (fx.weakness >= 0) {
        damage -= 4.0f * static_cast<float>(fx.weakness + 1);
    }
    if (damage < 0.5f) damage = 0.5f;
    return damage;
}

/** tick 线程入口：消费攻击队列并完成 C++ 结算 + 事件入环（见上方文件级说明）。 */
void combat_net_tick() {
    std::vector<PendingEntityAttack> batch;
    {
        std::lock_guard<std::mutex> guard(g_combat_attack_mutex);
        if (g_combat_attack_queue.empty()) {
            return;  // 默认运行/无攻击：零成本、零输出
        }
        batch.swap(g_combat_attack_queue);
    }
    mc_bridge* const bridge = mc_bridge_current();
    for (const PendingEntityAttack& request : batch) {
        const std::int32_t attacker_id = request.attacker_entity_id;
        const std::int32_t target_id = request.target_entity_id;
        if (attacker_id <= 0 || target_id <= 0 || attacker_id == target_id) {
            log_combat_attack_rejected(
                g_combat_attack_rejected.fetch_add(1, std::memory_order_relaxed) + 1,
                attacker_id, target_id, "invalid attacker/target entity id");
            continue;
        }
        // 目标/攻击者都必须是**当前在线**连接（防打已退服、已被回收的实体）。
        if (!play_slot_by_entity(attacker_id)) {
            log_combat_attack_rejected(
                g_combat_attack_rejected.fetch_add(1, std::memory_order_relaxed) + 1,
                attacker_id, target_id, "attacker not online");
            continue;
        }
        // 主手武器伤害（真实背包；空手 1.0）。
        const float player_damage = player_attack_damage_for(attacker_id);
        // 目标是 mob（生物子系统 wire id）→ 走 mob 结算路径（玩家攻击生物）。
        {
            const int mob_slot = mc_mobs_pool_slot_of_wire(static_cast<std::uint32_t>(target_id));
            if (mob_slot >= 0) {
                const int attacker_slot = host_player_slot(attacker_id);
                if (attacker_slot < 0) {
                    log_combat_attack_rejected(
                        g_combat_attack_rejected.fetch_add(1, std::memory_order_relaxed) + 1,
                        attacker_id, target_id, "attacker has no entity-pool slot");
                    continue;
                }
                double ax = 0.0, ay = 0.0, az = 0.0;
                if (mcchajian::bridge::hot::entity_position(attacker_slot, &ax, &ay, &az) == 0) {
                    log_combat_attack_rejected(
                        g_combat_attack_rejected.fetch_add(1, std::memory_order_relaxed) + 1,
                        attacker_id, target_id, "empty attacker pool slot");
                    continue;
                }
                const int mob_net = mc_mobs_net_type(static_cast<std::uint32_t>(target_id));
                const double mx = mc_mobs_wire_x(static_cast<std::uint32_t>(target_id));
                const double my = mc_mobs_wire_y(static_cast<std::uint32_t>(target_id));
                const double mz = mc_mobs_wire_z(static_cast<std::uint32_t>(target_id));
                double mob_hp = 0.0;
                int killed = 0, out_slot = -1;
                // 第 33 轮：主手抢夺/火焰附加（smelts_loot）→ 本次攻击的实体战利品上下文。
                const int loot_ctx = inventory_held_loot_context(attacker_id);
                mc_mobs_set_attack_loot_context(loot_ctx & 0xFF,
                                                (loot_ctx & 0x100) != 0 ? 1 : 0);
                const int rc = mc_mobs_player_attack(
                    bridge, static_cast<std::uint32_t>(target_id), attacker_slot,
                    static_cast<double>(player_damage), ax, ay, az,
                    &mob_hp, &killed, &out_slot);
                if (rc <= 0) {
                    log_combat_attack_rejected(
                        g_combat_attack_rejected.fetch_add(1, std::memory_order_relaxed) + 1,
                        attacker_id, target_id, "mob attack rejected (immune/dead/invalid)");
                    continue;
                }
                g_combat_attack_settled.fetch_add(1, std::memory_order_relaxed);
                const auto* mob_type = mc_mobs_type_by_id(static_cast<std::int32_t>(mob_net));
                const int hurt_sound =
                    (mob_type != nullptr && std::strcmp(mob_type->name, "zombie") == 0)
                        ? mc::net::kPlaySoundRegistryZombieHurt
                        : ((mob_type != nullptr && std::strcmp(mob_type->name, "skeleton") == 0)
                               ? mc::net::kPlaySoundRegistrySkeletonHurt
                               : mc::net::kPlaySoundRegistryGenericHurt);
                (void)broadcast_play_sound_effect_at(
                    mc::net::kPlaySoundRegistryPlayerAttackStrong, mx, my, mz, 1.0f, 1.0f,
                    mc::net::kPlaySoundSourcePlayers);
                (void)broadcast_play_sound_effect_at(hurt_sound, mx, my, mz, 1.0f, 1.0f,
                                                     mc::net::kPlaySoundSourceHostile);
                // 受伤动画：实体事件 2（hurt）；致死则发实体事件 3（death）后由网络层 Remove。
                {
                    mc::net::WriteBuffer frame;
                    mc::net::append_play_entity_status(
                        frame, target_id, static_cast<std::uint8_t>(killed ? 3 : 2));
                    (void)broadcast_play_world_frame(frame);
                }
                if (killed) {
                    (void)broadcast_play_sound_effect_at(
                        (mob_type != nullptr &&
                         std::strcmp(mob_type->name, "zombie") == 0)
                            ? mc::net::kPlaySoundRegistryZombieDeath
                            : mc::net::kPlaySoundRegistryGenericDeath,
                        mx, my, mz, 1.0f, 1.0f, mc::net::kPlaySoundSourceHostile);
                }
                log_net_hot("play Use Entity ATTACK attacker=%d target=%d(mob slot=%d type=%s) "
                            "damage=%.3f -> %s hp=%.2f",
                            attacker_id, target_id, out_slot,
                            mob_type != nullptr ? mob_type->name : "?", 
                            static_cast<double>(player_damage),
                            killed ? "KILL" : "HIT", mob_hp);
                continue;
            }
        }
        if (!play_slot_by_entity(target_id)) {
            log_combat_attack_rejected(
                g_combat_attack_rejected.fetch_add(1, std::memory_order_relaxed) + 1,
                attacker_id, target_id, "target not online");
            continue;
        }
        // PvP 门控（round 133）：玩家互攻在 pvp=false 时直接拒绝，不进入任何结算
        // （不扣血/不发 0x19/0x29/0x66/击退/音效/事件/死亡监视）。自伤不在此路径。
        if (attacker_id != target_id && !g_pvp_enabled.load(std::memory_order_relaxed)) {
            log_combat_attack_rejected(
                g_combat_attack_rejected.fetch_add(1, std::memory_order_relaxed) + 1,
                attacker_id, target_id, "pvp is disabled (gamerule pvp=false)");
            continue;
        }
        const int attacker_slot = host_player_slot(attacker_id);
        const int target_slot = host_player_slot(target_id);
        if (attacker_slot < 0 || target_slot < 0) {
            log_combat_attack_rejected(
                g_combat_attack_rejected.fetch_add(1, std::memory_order_relaxed) + 1,
                attacker_id, target_id,
                "no entity-pool slot bound by McPlayer (playerBindSlot)");
            continue;
        }
        // 距离校验（只拒绝明显作弊；真实位置在池内由 PlayerRegistry.onMove 同步）。
        double ax = 0.0, ay = 0.0, az = 0.0, tx = 0.0, ty = 0.0, tz = 0.0;
        const int have_attacker_pos = mcchajian::bridge::hot::entity_position(
            attacker_slot, &ax, &ay, &az);
        const int have_target_pos = mcchajian::bridge::hot::entity_position(
            target_slot, &tx, &ty, &tz);
        if (have_attacker_pos == 0 || have_target_pos == 0) {
            log_combat_attack_rejected(
                g_combat_attack_rejected.fetch_add(1, std::memory_order_relaxed) + 1,
                attacker_id, target_id, "empty entity-pool slot");
            continue;
        }
        const double dx = tx - ax;
        const double dy = ty - ay;
        const double dz = tz - az;
        if (!(dx * dx + dy * dy + dz * dz <= kPlayerAttackMaxDistanceSq)) {
            log_combat_attack_rejected(
                g_combat_attack_rejected.fetch_add(1, std::memory_order_relaxed) + 1,
                attacker_id, target_id, "too far (attack distance > 6 blocks)");
            continue;
        }
        // 事件前血量（千分位整数承载；精确到 0.001，足够覆盖 0.5/1.0 级血量）。
        const double health_before = mc_entity_health(target_slot);
        if (!(health_before > 0.0)) {
            log_combat_attack_rejected(
                g_combat_attack_rejected.fetch_add(1, std::memory_order_relaxed) + 1,
                attacker_id, target_id, "target already dead");
            continue;
        }
        const int rc = mc_combat_attack(bridge, attacker_slot, target_slot,
                                        player_damage);
        if (rc != MC_COMBAT_HIT && rc != MC_COMBAT_KILL) {
            log_combat_attack_rejected(
                g_combat_attack_rejected.fetch_add(1, std::memory_order_relaxed) + 1,
                attacker_id, target_id,
                rc == MC_COMBAT_IMMUNE
                    ? "target in hurt-immunity window (no damage)"
                    : (rc == MC_COMBAT_INVULNERABLE ? "target invulnerable"
                                                    : "combat_attack rejected (see last_result)"));
            continue;
        }
        g_combat_attack_settled.fetch_add(1, std::memory_order_relaxed);
        // 攻击/受伤音效（本轮接线）：vanilla 在伤害真正结算后由服务端广播两条位置音——
        //   ENTITY_PLAYER_ATTACK_STRONG：source=PLAYERS，1.0/1.0，位置=受害者实体位置
        //     （Paper 抓包实测 wire 1245、soundCategory=player、vol 1.0 pitch 1.0）；
        //   ENTITY_PLAYER_HURT：同样 source=PLAYERS、位置=受害者（vanilla hurtServer 播）。
        // 只对 HIT/KILL 发（免疫/无敌/已死不发声，与 vanilla hurtServer 一致）。
        (void)broadcast_play_sound_effect_at(
            mc::net::kPlaySoundRegistryPlayerAttackStrong, tx, ty, tz, 1.0f, 1.0f,
            mc::net::kPlaySoundSourcePlayers);
        (void)broadcast_play_sound_effect_at(mc::net::kPlaySoundRegistryPlayerHurt, tx,
                                             ty, tz, 1.0f, 1.0f,
                                             mc::net::kPlaySoundSourcePlayers);
        // ---- Set Entity Motion(0x63)：击退速度（hurtServer 的 knockback(0.4F,dx,dz)）----
        // 接收者 = 该受害者的观察者 **+ 受害者自己的连接**（Player.java:1201 对受害者
        // 自己的 connection 发 0x63，客户端据此表现"被打飞"）。
        entity_track_knockback(target_id, attacker_id, ax, az);
        const bool killed = (rc == MC_COMBAT_KILL);
        const double health_after = mc_entity_health(target_slot);
        // P0：登记"受伤后血量同步"（由 flush_combat_health_sync() 在下一 tick 确认
        // 未被插件取消回滚后，给受害者本人发 0x66 + 0x61；见上方 PendingCombatHealthSync）。
        {
            PendingCombatHealthSync sync;
            sync.settled_health = static_cast<float>(health_after);
            combat_pending_health_sync()[target_id] = sync;
        }
        if (bridge != nullptr) {
            mc_event event{};
            event.type = MC_EV_ENTITY_DAMAGE;
            // a: 受害者 id（低 32）| 攻击者 id（高 32）；b: 伤害千分位 | 结果位；
            // reserved: 事件前血量千分位（取消回滚目标）。
            event.a = (static_cast<std::uint64_t>(
                           static_cast<std::uint32_t>(target_id)) & 0xFFFFFFFFULL) |
                      ((static_cast<std::uint64_t>(
                            static_cast<std::uint32_t>(attacker_id)) & 0xFFFFFFFFULL)
                       << 32);
            const std::uint64_t damage_milli = static_cast<std::uint64_t>(
                static_cast<double>(player_damage) * 1000.0 + 0.5);
            event.b = (damage_milli & 0xFFFFFFFFULL) |
                      ((killed ? 1ULL : 0ULL) << 32);
            event.reserved = static_cast<std::uint64_t>(
                                 static_cast<double>(health_before) * 1000.0 + 0.5) &
                             0xFFFFFFFFULL;
            mc_bridge_push_event(bridge, &event);
        }

        // ---- 战斗反馈包（Paper 发送点逐条补齐：0x19 / 0x29）----
        //  语义与 Paper 1.21.11 一致（逐条见 play_state.h 里 0x19/0x29 的声明注释）：
        //   · 0x19 Damage Event ← ServerLevel#broadcastDamageEvent（sendToTrackingPlayersAndSelf）。
        //     本运行时没有逐实体追踪 → 发给全部在线 PLAY 连接（**含受害者自己**）。
        //   · 0x29 Hurt Animation ← ServerPlayer#indicateDamage（this.connection.send）→
        //     **只发给受害者本人**。yaw 按 Paper 同式计算：玩家近战的 DamageSource 是
        //     实体源（sourcePosition==null）→ hurtServer 里 dx=dz=0 →
        //     hurtDir = atan2(0,0)*180/π - yRot = -yRot（受击者最近一次已知 yRot）。
        //  0x42 Death Combat Event 不在这里发：它由 player_death_watch_tick() 按
        //  "实体池 alive→dead 迁移"生产（覆盖 C++ 致死与 Java 侧致死两条路径，见上）。
        //  顺序上 EV_ENTITY_DAMAGE 先入环：Java 侧 EntityDamageEvent 的取消回滚只回滚
        //  血量/无敌帧（combat.h 已声明），这两条反馈包已经在网线上了 —— 这是既有
        //  "C++ 先结算、Java 后取消" 架构的已知边界（插件取消 lethal damage 时客户端
        //  已经看到受伤/死亡反馈），不在这里假装能同步等待 JVM 回调。
        {
            // 死亡监视：记录本次真实攻击者，供 player_death_watch_tick 拼死亡消息。
            player_death_watch()[target_id].last_attacker_id = attacker_id;
            const PlaySlotPtr victim_slot = play_slot_by_entity(target_id);
            const mc::net::PlayPosition victim_position = play_slot_position(victim_slot);
            const float hurt_yaw =
                static_cast<float>(0.0 - static_cast<double>(victim_position.yaw));
            mc::net::WriteBuffer damage_frame;
            mc::net::append_play_damage_event(damage_frame, target_id,
                                              mc::net::kPlayDamageTypePlayerAttack,
                                              attacker_id, attacker_id);
            const std::uint64_t damage_recipients = broadcast_play_world_frame(damage_frame);
            mc::net::WriteBuffer hurt_frame;
            mc::net::append_play_hurt_animation(hurt_frame, target_id, hurt_yaw);
            const bool hurt_sent =
                victim_slot && play_slot_send_frame(victim_slot, hurt_frame);
            log_net_hot("play combat feedback target=%d: Damage Event(0x19) "
                        "sourceType=%d cause=%d direct=%d -> %llu player(s); "
                        "Hurt Animation(0x29) yaw=%.2f -> victim %s",
                        target_id, mc::net::kPlayDamageTypePlayerAttack, attacker_id,
                        attacker_id, static_cast<unsigned long long>(damage_recipients),
                        static_cast<double>(hurt_yaw),
                        hurt_sent ? "sent" : "FAILED (slot closed)");
        }
        log_net_hot("play Use Entity ATTACK attacker=%d target=%d damage=%.3f "
                    "health=%.3f->%.3f result=%s | EV_ENTITY_DAMAGE(type=7) %s -> "
                    "Java dispatch EntityDamageEvent (cancellable; rollback via JNI)",
                    attacker_id, target_id, static_cast<double>(kPlayerAttackDamage),
                    health_before, health_after, killed ? "KILL" : "HIT",
                    bridge != nullptr
                        ? "queued for plugin dispatch"
                        : "NOT queued (bridge absent: no JVM/plugin dispatch)");
    }
}

// ---------------------------------------------------------------------------
//  tick 线程：玩家死亡迁移检测 → ClientboundPlayerCombatKillPacket(0x42)
//
//  语义/为什么用迁移见 PlayerDeathWatch 的说明。每 tick 调用一次（在线玩家少，
//  无玩家时一次空判断即返回；默认运行零输出、43 行基线不变）。
//  发送范围 = Paper 一致：**只发给正在死亡的玩家本人**（this.connection.send）。
// ---------------------------------------------------------------------------
void player_death_watch_tick() {
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    if (slots.empty()) {
        if (!player_death_watch().empty()) {
            player_death_watch().clear();  // 无在线玩家：清空监视状态，重进服从头开始
        }
        return;
    }
    std::unordered_map<std::int32_t, PlayerDeathWatch>& watches = player_death_watch();
    for (const PlaySlotPtr& slot : slots) {
        if (!slot) {
            continue;
        }
        const std::int32_t entity_id = slot->entity_id;
        const int pool_slot = host_player_slot(entity_id);
        if (pool_slot < 0) {
            continue;  // Java 侧尚未绑定实体池槽（进服窗口）→ 不监视、不伪造
        }
        const bool dead = mc_entity_is_dead(pool_slot) == 1;
        PlayerDeathWatch& watch = watches[entity_id];
        if (!dead) {
            if (watch.death_reported) {
                // 已复活（重生/取消回滚）：本条命结束，下一条命重新计数。
                watch.death_reported = false;
                watch.last_attacker_id = 0;
            }
            slot->death_event_reported.store(false, std::memory_order_release);
            continue;
        }
        if (watch.death_reported) {
            continue;  // 同一条命已发过 0x42：绝不重复发送
        }
        watch.death_reported = true;
        const PlaySlotPtr killer = play_slot_by_entity(watch.last_attacker_id);
        // 消息文本与 Paper 的 death.attack.player 文案同义（英文渲染；客户端死亡界面
        // 直接显示该 Component）。击杀者名字来自 Player Info 注册名（真实 username）；
        // mob 击杀用 mob 类型名（last_attacker_name，如 "Zombie"）；无击杀者 →
        // "<name> died"（与 vanilla 无击杀者消息同义）。
        std::string killer_name;
        if (killer && killer.get() != slot.get()) {
            killer_name = killer->name;
        } else if (!watch.last_attacker_name.empty()) {
            killer_name = watch.last_attacker_name;
        }
        const std::string message = !killer_name.empty()
            ? (slot->name + " was slain by " + killer_name)
            : (slot->name + " died");
        mc::net::WriteBuffer frame;
        mc::net::append_play_death_combat_event(frame, entity_id, message);
        const bool sent = play_slot_send_frame(slot, frame);
        // round 144：0x42 已写出（成功）后置 death_event_reported，连接线程据此保证
        // 自动重生 0x50 一定排在本命 0x42 之后。
        slot->death_event_reported.store(sent, std::memory_order_release);
        log_net_hot("play death watch: player_id=%d killer_id=%d message=\"%s\" -> "
                    "Death Combat Event(0x42) %s (only the dying player)",
                    entity_id, watch.last_attacker_id, message.c_str(),
                    sent ? "sent" : "FAILED (slot closed)");
        watch.last_attacker_id = 0;  // 击杀者上下文随本次死亡消费完毕
        watch.last_attacker_name.clear();
    }
    // 已离线玩家的监视项回收（避免长进程持续累积）。
    for (auto it = watches.begin(); it != watches.end();) {
        if (!play_slot_by_entity(it->first)) {
            it = watches.erase(it);
        } else {
            ++it;
        }
    }
}

// ---------------------------------------------------------------------------
//  生物子系统网络同步（mobs.h 权威状态 → 774 实体包）
//
//  权威：native/src/world/mobs.*（mc_mobs_tick 推进 AI/刷怪；mc_mobs_snapshot 快照）。
//  本层职责：
//    1) 每 tick 收集在线玩家位置 → mc_mobs_tick；
//    2) 消费 mob 发起的近战攻击 → mc_combat_attack（mob 槽 → 玩家槽）+ EV_ENTITY_DAMAGE
//       + Damage Event(0x19, damageType=mob_attack=28) + Hurt Animation(0x29) + 击退/音效
//       + PendingCombatHealthSync（下一 tick 经既有 flush_combat_health_sync 发 0x66/0x61）；
//    3) 差分下发：新 mob → Add Entity(0x01, 真实网络类型 id)；移动/转向 → Sync Entity
//       Position(0x23) + Head Rotation(0x51)；受伤 → Entity Event(0x22, 2)；移除 →
//       Remove Entities(0x4B)；后加入玩家在下一 tick 收到已广播 mob 的 Add Entity 快照。
//  默认无 mob 时只做一次空判断（零输出、零成本）。
// ---------------------------------------------------------------------------
struct MobNetTrack {
    double x = 0.0, y = 0.0, z = 0.0;
    float yaw = 0.0f;
    std::uint32_t flags = 0;
};
std::unordered_map<std::uint32_t, MobNetTrack> g_mob_track;
std::unordered_set<std::int32_t> g_mob_synced_players;

void mob_entity_uuid(std::uint32_t wire_id, std::uint8_t uuid[16]) {
    uuid[0] = 0x4D; uuid[1] = 0x43; uuid[2] = 0x4D; uuid[3] = 0x4F;  // "MCMO"
    uuid[4] = 0x42; uuid[5] = 0x53;                                   // "BS"
    uuid[6] = static_cast<std::uint8_t>(((wire_id >> 24) & 0x0FU) | 0x40U);
    uuid[7] = static_cast<std::uint8_t>((wire_id >> 16) & 0xFFU);
    uuid[8] = static_cast<std::uint8_t>(((wire_id >> 8) & 0x3FU) | 0x80U);
    uuid[9] = static_cast<std::uint8_t>(wire_id & 0xFFU);
    uuid[10] = 0x6D; uuid[11] = 0x6F; uuid[12] = 0x62; uuid[13] = 0x73;
    uuid[14] = 0x00; uuid[15] = 0x01;
}

bool append_mob_spawn_frame(mc::net::WriteBuffer& frame, const mc_mob_view& v) {
    if (v.wire_id == 0U || v.wire_id > 0x7FFFFFFFU || v.net_type <= 0) {
        return false;
    }
    std::uint8_t uuid[16] = {};
    mob_entity_uuid(v.wire_id, uuid);
    mc::net::PlayAddEntityTemplate tpl;
    if (!mc::net::play_add_entity_template_init(
            tpl, static_cast<std::int32_t>(v.wire_id), uuid, v.net_type)) {
        return false;
    }
    mc::net::append_play_add_entity(frame, tpl, v.x, v.y, v.z, v.yaw, v.pitch);
    return true;
}

std::string mob_display_name(std::uint32_t wire_id) {
    const auto* t = mc_mobs_type_by_id(mc_mobs_net_type(wire_id));
    if (t == nullptr) return "mob";
    std::string name = t->name;
    if (!name.empty() && name[0] >= 'a' && name[0] <= 'z') {
        name[0] = static_cast<char>(name[0] - 'a' + 'A');
    }
    for (char& c : name) {
        if (c == '_') c = ' ';
    }
    return name;
}

void settle_mob_attack_on_player(const mc_mob_attack_event& ev) {
    mc_bridge* const bridge = mc_bridge_current();
    const PlaySlotPtr victim = play_slot_by_entity(ev.target_player_entity_id);
    if (!victim) return;
    // 第 33 轮（原版语义）：创造/旁观模式玩家不受生物近战伤害（不扣血、不发 Damage Event/
    // hurt 动画/击退）。生物侧仍会追击并尝试攻击（mobs 的 attack 日志照常），但结算忽略。
    // 模式以 Java McPlayer.getGameMode() 的版本化回同步为准（/gamemode 由 Java 侧执行，
    // PlaySlot::gamemode 只在方块动作前刷新；生物攻击可能发生在两次动作之间）；version=0
    // （Java 从未显式改过模式）时沿用会话 Join Game 模式。
    std::int32_t mob_gamemode = victim->gamemode;
    if (victim->entity_id > 0) {
        const std::int64_t packed = server_sync_pull_gamemode(victim->entity_id);
        if (packed >= 0) {
            const std::int32_t version =
                static_cast<std::int32_t>((packed >> 8) & 0x7FFFFFFF);
            const std::int32_t pulled = static_cast<std::int32_t>(packed & 0xFF);
            if (version > 0 && pulled >= 0 && pulled <= 3) {
                mob_gamemode = pulled;
                victim->gamemode = pulled;
            }
        }
    }
    if (mob_gamemode == 1 || mob_gamemode == 3) {
        log_net("play mob melee IGNORED: victim=%d is in %s mode (vanilla: creative/"
                "spectator players are not attacked by mobs); attacker wire=%u dmg=%.2f",
                ev.target_player_entity_id,
                mob_gamemode == 1 ? "creative" : "spectator", ev.wire_id,
                ev.damage);
        return;
    }
    const int victim_slot = host_player_slot(ev.target_player_entity_id);
    if (victim_slot < 0 || ev.pool_slot < 0) return;
    const double health_before = mc_entity_health(victim_slot);
    if (!(health_before > 0.0)) return;
    const int rc = mc_combat_attack(bridge, ev.pool_slot, victim_slot,
                                    static_cast<float>(ev.damage));
    if (rc != MC_COMBAT_HIT && rc != MC_COMBAT_KILL) {
        return;  // 免疫/已死：不扣血、不发事件/反馈
    }
    const bool killed = (rc == MC_COMBAT_KILL);
    const double health_after = mc_entity_health(victim_slot);
    {
        PendingCombatHealthSync sync;
        sync.settled_health = static_cast<float>(health_after);
        combat_pending_health_sync()[ev.target_player_entity_id] = sync;
    }
    const std::string attacker_name = mob_display_name(ev.wire_id);
    if (bridge != nullptr) {
        mc_event event{};
        event.type = MC_EV_ENTITY_DAMAGE;
        event.a = (static_cast<std::uint64_t>(
                       static_cast<std::uint32_t>(ev.target_player_entity_id)) & 0xFFFFFFFFULL) |
                  ((static_cast<std::uint64_t>(ev.wire_id) & 0xFFFFFFFFULL) << 32);
        const std::uint64_t damage_milli = static_cast<std::uint64_t>(
            ev.damage * 1000.0 + 0.5);
        event.b = (damage_milli & 0xFFFFFFFFULL) |
                  ((killed ? 1ULL : 0ULL) << 32);
        event.reserved = static_cast<std::uint64_t>(health_before * 1000.0 + 0.5) &
                         0xFFFFFFFFULL;
        mc_bridge_push_event(bridge, &event);
    }
    player_death_watch()[ev.target_player_entity_id].last_attacker_id =
        static_cast<std::int32_t>(ev.wire_id);
    player_death_watch()[ev.target_player_entity_id].last_attacker_name = attacker_name;
    const PlayPosition victim_position = play_slot_position(victim);
    {
        mc::net::WriteBuffer damage_frame;
        mc::net::append_play_damage_event(damage_frame, ev.target_player_entity_id,
                                          mc::net::kPlayDamageTypeMobAttack,
                                          static_cast<std::int32_t>(ev.wire_id),
                                          static_cast<std::int32_t>(ev.wire_id));
        (void)broadcast_play_world_frame(damage_frame);
    }
    {
        mc::net::WriteBuffer hurt_frame;
        const float hurt_yaw =
            static_cast<float>(0.0 - static_cast<double>(victim_position.yaw));
        mc::net::append_play_hurt_animation(hurt_frame, ev.target_player_entity_id,
                                            hurt_yaw);
        (void)play_slot_send_frame(victim, hurt_frame);
    }
    entity_track_knockback(ev.target_player_entity_id, static_cast<std::int32_t>(ev.wire_id),
                           ev.x, ev.z);
    (void)broadcast_play_sound_effect_at(mc::net::kPlaySoundRegistryPlayerHurt,
                                         victim_position.x, victim_position.y,
                                         victim_position.z, 1.0f, 1.0f,
                                         mc::net::kPlaySoundSourcePlayers);
    log_net_hot("play mob attack: mob=%u(%s) -> player=%d dmg=%.2f health=%.2f->%.2f "
                "result=%s | EV_ENTITY_DAMAGE queued, Damage Event(0x19) + Hurt(0x29) sent",
                ev.wire_id, attacker_name.c_str(), ev.target_player_entity_id, ev.damage,
                health_before, health_after, killed ? "KILL" : "HIT");
}

void mob_net_tick(const struct mc_worldtime* world_time) {
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    mc_chunk_store* const store = mc_store_current();

    static std::vector<mc_mob_player> players;
    players.clear();
    for (const PlaySlotPtr& slot : slots) {
        if (!slot || slot->entity_id <= 0) continue;
        const PlayPosition pos = play_slot_position(slot);
        mc_mob_player p{};
        p.entity_id = slot->entity_id;
        p.x = pos.x;
        p.y = pos.y;
        p.z = pos.z;
        players.push_back(p);
    }
    const std::int64_t ticks = world_time != nullptr ? mc_worldtime_ticks(world_time) : 0;
    const std::int64_t day_time =
        world_time != nullptr ? mc_worldtime_day_time(world_time) : -1;
    mc_mobs_tick(static_cast<std::uint64_t>(ticks), store,
                 players.empty() ? nullptr : players.data(),
                 static_cast<int>(players.size()), day_time);

    // 玩家被 mob 近战：mob 槽 → 玩家槽（含事件/反馈/血量同步登记）。
    {
        mc_mob_attack_event attacks[16];
        const int n = mc_mobs_take_player_attacks(attacks, 16);
        for (int i = 0; i < n; ++i) settle_mob_attack_on_player(attacks[i]);
    }

    static std::vector<mc_mob_view> views;
    views.resize(512);
    const int vn = mc_mobs_snapshot(views.data(), 512);
    views.resize(static_cast<std::size_t>(vn));

    if (vn == 0 && g_mob_track.empty()) {
        for (auto it = g_mob_synced_players.begin(); it != g_mob_synced_players.end();) {
            bool online = false;
            for (const PlaySlotPtr& slot : slots) {
                if (slot && slot->entity_id == *it) { online = true; break; }
            }
            it = online ? std::next(it) : g_mob_synced_players.erase(it);
        }
        return;  // 默认运行（无 mob）：零输出、零成本
    }

    // 1) 新加入玩家：先收到"此前已广播"的 mob 的 Add Entity 快照。
    for (const PlaySlotPtr& slot : slots) {
        if (!slot || slot->entity_id <= 0) continue;
        if (g_mob_synced_players.find(slot->entity_id) != g_mob_synced_players.end()) continue;
        g_mob_synced_players.emplace(slot->entity_id);
        mc::net::WriteBuffer frame;
        std::size_t included = 0;
        for (const mc_mob_view& v : views) {
            if (g_mob_track.find(v.wire_id) == g_mob_track.end()) continue;
            if (append_mob_spawn_frame(frame, v)) ++included;
        }
        if (frame.size() > 0U) {
            const bool sent = play_slot_send_frame(slot, frame);
            log_net_hot("play mobs: initial snapshot for player=%d mobs=%zu -> %s",
                        slot->entity_id, included, sent ? "sent" : "send failed");
        }
    }
    for (auto it = g_mob_synced_players.begin(); it != g_mob_synced_players.end();) {
        bool online = false;
        for (const PlaySlotPtr& slot : slots) {
            if (slot && slot->entity_id == *it) { online = true; break; }
        }
        it = online ? std::next(it) : g_mob_synced_players.erase(it);
    }

    // 2) reconcile：新增 → Add Entity；移动/转向 → 0x23 + 0x51；受伤 → 0x22；消失 → 0x4B。
    for (const mc_mob_view& v : views) {
        auto it = g_mob_track.find(v.wire_id);
        if (it == g_mob_track.end()) {
            mc::net::WriteBuffer frame;
            if (append_mob_spawn_frame(frame, v)) {
                const std::uint64_t sent = broadcast_play_world_frame(frame);
                log_net_hot("play mob SPAWN: wire=%u type=%d pos=(%.2f,%.2f,%.2f) hp=%.1f "
                            "-> Add Entity(0x%X,type=%d) -> %llu player(s)",
                            v.wire_id, v.net_type, v.x, v.y, v.z, v.health,
                            static_cast<unsigned>(mc::net::kPlayClientboundAddEntity),
                            v.net_type, static_cast<unsigned long long>(sent));
            }
            MobNetTrack tr{};
            tr.x = v.x; tr.y = v.y; tr.z = v.z; tr.yaw = v.yaw; tr.flags = v.flags;
            g_mob_track[v.wire_id] = tr;
            continue;
        }
        MobNetTrack& tr = it->second;
        const bool hurt_now = (v.flags & MC_MOB_FLAG_HURT) != 0U &&
                              (tr.flags & MC_MOB_FLAG_HURT) == 0U;
        if (hurt_now) {
            mc::net::WriteBuffer frame;
            mc::net::append_play_entity_status(frame, static_cast<std::int32_t>(v.wire_id), 2);
            (void)broadcast_play_world_frame(frame);
        }
        const bool moved = std::fabs(v.x - tr.x) > 0.001 || std::fabs(v.y - tr.y) > 0.001 ||
                           std::fabs(v.z - tr.z) > 0.001 || std::fabs(v.yaw - tr.yaw) > 2.0f;
        if (moved) {
            mc::net::WriteBuffer frame;
            mc::net::append_play_sync_entity_position(
                frame, static_cast<std::int32_t>(v.wire_id), v.x, v.y, v.z, 0.0, 0.0, 0.0,
                v.yaw, v.pitch, (v.flags & MC_MOB_FLAG_ON_GROUND) != 0U);
            mc::net::append_play_entity_head_rotation(
                frame, static_cast<std::int32_t>(v.wire_id),
                mc::net::play_pack_degrees(v.yaw));
            (void)broadcast_play_world_frame(frame);
            tr.x = v.x; tr.y = v.y; tr.z = v.z; tr.yaw = v.yaw;
        }
        tr.flags = v.flags;
    }
    for (auto it = g_mob_track.begin(); it != g_mob_track.end();) {
        bool alive = false;
        for (const mc_mob_view& v : views) {
            if (v.wire_id == it->first) { alive = true; break; }
        }
        if (!alive) {
            const std::int32_t id = static_cast<std::int32_t>(it->first);
            mc::net::WriteBuffer frame;
            mc::net::append_play_remove_entities(frame, &id, 1);
            const std::uint64_t sent = broadcast_play_world_frame(frame);
            log_net_hot("play mob REMOVE: wire=%d -> Remove Entities(0x%X) -> %llu player(s)",
                        id, static_cast<unsigned>(mc::net::kPlayClientboundRemoveEntities),
                        static_cast<unsigned long long>(sent));
            it = g_mob_track.erase(it);
        } else {
            ++it;
        }
    }
}

// ---------------------------------------------------------------------------
//  fix-potion-equip：ext 侧车消费（0x82 / 0x4C / 0x64 / 0x69）
//
//  数据源/写者纪律见 bridge/combat.h 的 mc_ext_state 注释与 play_state.h 的线缆注释：
//    · 效果/乘客状态在 C++ 静态内存（实体池 + 8,320），**Java 是唯一写者**；
//    · C++ 只读，tick 线程按 seq 的 seqlock 约定取一致快照。
//
//  **性能（用户硬约束：不得影响服务端性能）**：
//    · 无 PLAY 连接时：三函数各自一次计数判断即返回（默认 40 --fast 输出 43 行不变）；
//    · 效果 tick 不扫 1,024 槽，只走"活跃位图置位项"（O(活跃效果)）；影子表
//      g_effect_shadow 本身只含**已发过 0x82 的效果**；无有限时长效果时连到期扫描也跳过；
//    · 仅 seq 变化（Java 真的 add/remove 了效果）才读侧车条目；无堆分配（静态数组）；
//    · 装备 tick 只对**在线玩家** poll（每玩家 13 次已内联的 inventory JNI 快路，tick
//      线程常驻 attach，无每包 AttachCurrentThread）；diff 命中才发包；
//    · 乘客 tick 只在 passenger_seq 变化时读 64 条载体表；变化才广播；
//    · 热路径无锁（play_slots 快照用既有 read-copy 快照语义），无 printf（log_net_hot
//      异步队列，且只在真的发包时记录）。
// ---------------------------------------------------------------------------

/** 一条"已发过 0x82 且仍活动"的效果（每个有活动的实体才有一条）。 */
struct EffectShadowEntry {
    std::int32_t effect_id = 0;
    std::int32_t amplifier = 0;
    std::int32_t flags = 0;
    std::uint64_t expire_tick = 0; // 0 = 无限
};

/** 影子中效果/到期索引。 */
std::unordered_map<std::int32_t, std::vector<EffectShadowEntry>> g_effect_shadow;
std::uint64_t g_effect_shadow_seq = 0;
/**
 * 到期索引：expire_tick → (entity_id, effect_id) 列表（按 tick 有序）。
 *
 * <p>性能守门（禁止每 tick 全量遍历）：每 tick 只做一次
 * {@code g_effect_expiry.begin()->first <= now} 判断（O(1)）；只有真有到点项才处理，
 * 且处理量 = 本 tick 到期数（O(expired)），绝不扫描全部活跃效果。
 */
std::map<std::uint64_t, std::vector<std::pair<std::int32_t, std::int32_t>>> g_effect_expiry;

/** 从到期索引摘除一项（幂等；仅 Java 效果变更时调用，低频）。 */
void effect_expiry_unindex(std::uint64_t expire_tick, std::int32_t entity_id,
                           std::int32_t effect_id) {
    if (expire_tick == 0ULL) {
        return;
    }
    auto it = g_effect_expiry.find(expire_tick);
    if (it == g_effect_expiry.end()) {
        return;
    }
    std::vector<std::pair<std::int32_t, std::int32_t>>& bucket = it->second;
    for (auto i = bucket.begin(); i != bucket.end(); ++i) {
        if (i->first == entity_id && i->second == effect_id) {
            bucket.erase(i);
            break;
        }
    }
    if (bucket.empty()) {
        g_effect_expiry.erase(it);
    }
}

/** 写入到期索引（仅 Java 效果变更/下发时调用，低频）。 */
void effect_expiry_index(std::uint64_t expire_tick, std::int32_t entity_id,
                         std::int32_t effect_id) {
    if (expire_tick == 0ULL) {
        return;
    }
    g_effect_expiry[expire_tick].emplace_back(entity_id, effect_id);
}

/** 读 seqlock 序号（volatile：防止编译器把两次读合成一次）。 */
inline std::uint64_t read_ext_seq(const std::uint64_t& seq) noexcept {
    return *reinterpret_cast<const volatile std::uint64_t*>(&seq);
}

/** v != 0 时返回最低置位的下标（位图遍历用；密度高时循环 0~几次）。 */
inline std::uint32_t lowest_bit_index(std::uint64_t v) noexcept {
    std::uint32_t index = 0;
    while ((v & 1ULL) == 0ULL) {
        v >>= 1;
        ++index;
    }
    return index;
}

void effects_net_tick() {
    if (g_play_slot_count.load(std::memory_order_relaxed) == 0) {
        if (!g_effect_shadow.empty()) {
            g_effect_shadow.clear();
        }
        if (!g_effect_expiry.empty()) {
            g_effect_expiry.clear();
        }
        g_effect_shadow_seq = 0;
        return;
    }
    const std::uint64_t now = mcchajian::bridge::hot::host_tick(mc_bridge_current());

    // ---- 1) 到期：只处理"已到点"的索引项（每 tick 一次 O(1) 判断）----
    static std::vector<std::pair<std::int32_t, std::int32_t>> s_expired;
    static mc::net::WriteBuffer s_expiry_frame; // 复用容量（到期路径零重复堆分配）
    std::size_t expired_total = 0;
    std::size_t expired_sent = 0;
    std::int32_t sample_entity = 0;
    std::int32_t sample_effect = 0;
    while (!g_effect_expiry.empty() && g_effect_expiry.begin()->first <= now) {
        s_expired.clear();
        s_expired.swap(g_effect_expiry.begin()->second);
        g_effect_expiry.erase(g_effect_expiry.begin());
        for (const std::pair<std::int32_t, std::int32_t>& expired : s_expired) {
            const std::int32_t entity_id = expired.first;
            const std::int32_t effect_id = expired.second;
            auto shadow_it = g_effect_shadow.find(entity_id);
            if (shadow_it != g_effect_shadow.end()) {
                std::vector<EffectShadowEntry>& effects = shadow_it->second;
                for (auto it = effects.begin(); it != effects.end();) {
                    if (it->effect_id == effect_id) {
                        it = effects.erase(it);
                    } else {
                        ++it;
                    }
                }
                if (effects.empty()) {
                    g_effect_shadow.erase(shadow_it);
                }
            }
            ++expired_total;
            const PlaySlotPtr player = play_slot_by_entity(entity_id);
            if (player) {
                s_expiry_frame.clear();
                mc::net::append_play_remove_mob_effect(s_expiry_frame, entity_id, effect_id);
                if (play_slot_send_frame(player, s_expiry_frame)) {
                    ++expired_sent;
                }
                if (expired_total == 1) {
                    sample_entity = entity_id;
                    sample_effect = effect_id;
                }
            }
        }
    }
    if (expired_total > 0) {
        log_net_hot("play effect: %zu effect(s) expired (first entity=%d effect_id=%d) "
                    "-> Remove Mob Effect(0x%X) sent=%zu (only affected players; "
                    "O(expired), never full scan)",
                    expired_total, sample_entity, sample_effect,
                    static_cast<unsigned>(mc::net::kPlayClientboundRemoveMobEffect),
                    expired_sent);
    }

    // ---- 2) Java 写入序号（seqlock）：未变 = 无新增/更新/移除 ----
    mc_ext_state* const ext = mcchajian::bridge::hot::ext_state();
    const std::uint64_t seq = read_ext_seq(ext->header.effect_seq);
    if (seq == g_effect_shadow_seq) {
        return;
    }
    if ((seq & 1ULL) != 0ULL) {
        return; // Java 正在写：本 tick 跳过（下 tick 再来）
    }

    // ---- 3) 读活跃位图置位项（禁止全量 1,024 槽扫描）----
    struct DesiredEffect {
        std::int32_t entity_id;
        std::int32_t effect_id;
        std::int32_t amplifier;
        std::int32_t flags;
        std::int32_t duration_ticks;
        std::uint64_t expire_tick;
    };
    static DesiredEffect s_desired[MC_EFFECT_CAPACITY]; // 静态数组：热路径零堆分配
    std::size_t desired_count = 0;
    for (std::uint32_t word_index = 0;
         word_index < MC_EFFECT_BITMAP_BYTES / 8u; ++word_index) {
        std::uint64_t bits = 0;
        std::memcpy(&bits, ext->header.active_effect_bitmap + word_index * 8u,
                    sizeof(bits));
        while (bits != 0ULL) {
            const std::uint32_t bit = lowest_bit_index(bits);
            bits &= (bits - 1ULL);
            const std::uint32_t index = word_index * 64u + bit;
            if (index >= MC_EFFECT_CAPACITY) {
                continue;
            }
            const mc_effect_slot& slot = ext->effects[index];
            if (slot.entity_id == 0 || slot.active == 0) {
                continue;
            }
            if (slot.expire_tick != 0ULL && slot.expire_tick <= now) {
                continue; // 已到期：由到期索引发 0x4C；这里不重复添加
            }
            s_desired[desired_count].entity_id = static_cast<std::int32_t>(slot.entity_id);
            s_desired[desired_count].effect_id = static_cast<std::int32_t>(slot.effect_id);
            s_desired[desired_count].amplifier = static_cast<std::int32_t>(slot.amplifier);
            s_desired[desired_count].flags = static_cast<std::int32_t>(slot.flags);
            s_desired[desired_count].duration_ticks = static_cast<std::int32_t>(
                slot.duration_ticks);
            s_desired[desired_count].expire_tick = slot.expire_tick;
            ++desired_count;
        }
    }
    // 二次读 seq：读条目期间若又被写过（或处于写入中）→ 本轮放弃，绝不发撕裂快照。
    const std::uint64_t seq_check = read_ext_seq(ext->header.effect_seq);
    if (seq_check != seq || (seq_check & 1ULL) != 0ULL) {
        return;
    }
    g_effect_shadow_seq = seq;
    // 变更路径（低频）才建 desired 键集：下半段"消失检测"用它做 O(1) 判定，
    // 避免 1,000 效果 × 1,000 影子的 O(n²) 扫描。
    static std::unordered_set<std::uint64_t> s_desired_keys;
    s_desired_keys.clear();
    for (std::size_t i = 0; i < desired_count; ++i) {
        s_desired_keys.insert(
            (static_cast<std::uint64_t>(static_cast<std::uint32_t>(
                 s_desired[i].entity_id)) << 32) |
            static_cast<std::uint32_t>(s_desired[i].effect_id));
    }
    const auto desired_key = [](std::int32_t entity_id, std::int32_t effect_id) {
        return (static_cast<std::uint64_t>(static_cast<std::uint32_t>(entity_id)) << 32) |
               static_cast<std::uint32_t>(effect_id);
    };

    // ---- 4) diff：新/改 → 0x82（只发受影响玩家）；消失 → 0x4C ----
    for (std::size_t i = 0; i < desired_count; ++i) {
        const DesiredEffect& desired = s_desired[i];
        const PlaySlotPtr player = play_slot_by_entity(desired.entity_id);
        if (!player) {
            continue; // 不在线（连接已断）：不写影子、不发包
        }
        std::vector<EffectShadowEntry>& effects = g_effect_shadow[desired.entity_id];
        EffectShadowEntry* found = nullptr;
        for (EffectShadowEntry& effect : effects) {
            if (effect.effect_id == desired.effect_id) {
                found = &effect;
                break;
            }
        }
        const bool existed = (found != nullptr);
        if (existed && found->amplifier == desired.amplifier
                && found->flags == desired.flags
                && found->expire_tick == desired.expire_tick) {
            continue; // 与已下发的一致（0x82 不重发）
        }
        const std::int32_t remaining_ticks = (desired.expire_tick == 0ULL)
            ? ((desired.duration_ticks < 0) ? -1 : desired.duration_ticks)
            : static_cast<std::int32_t>(desired.expire_tick - now);
        // Paper：onEffectAdded → blend=true（flags bit3）；onEffectUpdated → blend=false。
        const std::uint8_t flags = static_cast<std::uint8_t>(
            desired.flags & 0xFF) |
            (existed ? 0u : mc::net::kPlayMobEffectFlagBlend);
        mc::net::WriteBuffer frame;
        mc::net::append_play_update_mob_effect(frame, desired.entity_id,
                                              desired.effect_id, desired.amplifier,
                                              remaining_ticks, flags);
        const bool sent = play_slot_send_frame(player, frame);
        log_net_hot("play effect: entity=%d effect_id=%d amplifier=%d duration=%d flags=%d "
                    "(blend=%d) -> Update Mob Effect(0x%X) %s (only affected player)",
                    desired.entity_id, desired.effect_id, desired.amplifier,
                    remaining_ticks, static_cast<int>(flags), existed ? 0 : 1,
                    static_cast<unsigned>(mc::net::kPlayClientboundUpdateMobEffect),
                    sent ? "sent" : "FAILED (slot closed)");
        if (existed) {
            effect_expiry_unindex(found->expire_tick, desired.entity_id,
                                  desired.effect_id);
            found->amplifier = desired.amplifier;
            found->flags = desired.flags;
            found->expire_tick = desired.expire_tick;
            effect_expiry_index(found->expire_tick, desired.entity_id,
                                desired.effect_id);
        } else {
            effects.push_back(EffectShadowEntry{desired.effect_id, desired.amplifier,
                                                desired.flags, desired.expire_tick});
            effect_expiry_index(desired.expire_tick, desired.entity_id,
                                desired.effect_id);
        }
    }
    // 4b) 消失（Java removePotionEffect/clear）：影子有、侧车不再有 → 0x4C。
    for (auto entity_it = g_effect_shadow.begin();
         entity_it != g_effect_shadow.end();) {
        const std::int32_t entity_id = entity_it->first;
        const PlaySlotPtr player = play_slot_by_entity(entity_id);
        if (!player) {
            // 玩家已离线：静默丢弃影子 + 到期索引（连接已关闭，0x4C 无意义）。
            for (const EffectShadowEntry& effect : entity_it->second) {
                effect_expiry_unindex(effect.expire_tick, entity_id, effect.effect_id);
            }
            entity_it = g_effect_shadow.erase(entity_it);
            continue;
        }
        std::vector<EffectShadowEntry>& effects = entity_it->second;
        for (auto it = effects.begin(); it != effects.end();) {
            const bool still_present =
                s_desired_keys.find(desired_key(entity_id, it->effect_id))
                    != s_desired_keys.end();
            if (still_present) {
                ++it;
                continue;
            }
            effect_expiry_unindex(it->expire_tick, entity_id, it->effect_id);
            mc::net::WriteBuffer frame;
            mc::net::append_play_remove_mob_effect(frame, entity_id, it->effect_id);
            const bool sent = play_slot_send_frame(player, frame);
            log_net_hot("play effect: entity=%d effect_id=%d reason=removed "
                        "-> Remove Mob Effect(0x%X) %s (only affected player)",
                        entity_id, it->effect_id,
                        static_cast<unsigned>(mc::net::kPlayClientboundRemoveMobEffect),
                        sent ? "sent" : "FAILED (slot closed)");
            it = effects.erase(it);
        }
        if (effects.empty()) {
            entity_it = g_effect_shadow.erase(entity_it);
        } else {
            ++entity_it;
        }
    }
}

// ---------------------------------------------------------------------------
//  fix-potion-equip：0x64 entity_equipment（从 Java 真实背包 poll 6 个装备位）
//
//  Paper 权威 = ServerEntity#sendPairingData:360（新观察者进服全量）+ LivingEntity#
//  handleEquipmentChanges:3470（变更时只发变更槽）。本实现：
//    · 每 tick 对**在线玩家**读 6 个装备位（主手=heldSlot、副手 40、靴 36、腿 37、
//      胸 38、头 39；EquipmentSlot ordinal 0..5 与反编译 enum 一致）；
//    · diff 命中才组 0x64（变更槽；含"清空"槽 = 单个 0 的 ItemStack）；
//    · 新观察者进服（register_play_player 置 equip_resync）→ 下 tick 全量补发其它
//      在线玩家的装备 + 当前乘客列表（等价 sendPairingData）。
// ---------------------------------------------------------------------------

/** 6 个装备位的 poll 快照（顺序 = EquipmentSlot ordinal 0..5）。 */
struct EquipSnapshot {
    std::int32_t count[6] = {0, 0, 0, 0, 0, 0};
    std::int32_t item[6] = {0, 0, 0, 0, 0, 0};   // 网络 item registry id；<=0 且 count>0 = 无法编码
    std::int32_t local[6] = {-1, -1, -1, -1, -1, -1}; // Java 背包本地槽
};

/**
 * 读一个在线玩家的 6 个装备位（真实 Java 背包，经既有 InventoryBridge JNI 快路）。
 * 返回 false = 该玩家背包尚未登记（进服窗口）→ 本 tick 不判定/不发包（不伪造空装备）。
 */
bool equipment_poll_player(std::int32_t entity_id, EquipSnapshot& out) {
    const InventoryEntityScope scope(entity_id);
    const int held = inventory_held_slot();
    if (held < 0 || held > 8) {
        return false; // 背包未登记 / heldSlot 非法
    }
    const int locals[6] = {held, 40, 36, 37, 38, 39};
    for (int i = 0; i < 6; ++i) {
        const int count = inventory_item_count(locals[i]);
        if (count < 0) {
            return false; // 槽越界 / 背包未登记
        }
        const int item_id = inventory_network_item_id(locals[i]);
        if (item_id < -1) {
            return false; // 背包未登记（-2）
        }
        out.count[i] = (count > 0) ? count : 0;
        out.item[i] = (count > 0) ? item_id : 0;
        out.local[i] = locals[i];
    }
    return true;
}

/** 把 owner 的 mask 位装备编码成 0x64 并广播给全部在线 PLAY 连接。 */
void equipment_broadcast(const PlaySlotPtr& owner, const std::int32_t mask,
                         const std::int32_t* count, const std::int32_t* item,
                         const std::int32_t* local, const char* reason,
                         bool skip_empty) {
    mc::net::PlayEquipmentItem items[6];
    std::size_t encoded = 0;
    std::size_t skipped = 0;
    for (int i = 0; i < 6; ++i) {
        if (((mask >> i) & 1) == 0) {
            continue;
        }
        if (skip_empty && count[i] <= 0) {
            continue; // 首次基线：空槽不发（vanilla sendPairingData 只发非空项）
        }
        if (count[i] > 0 && item[i] <= 0) {
            ++skipped; // 该 Material 没有 item 形态：无法编码（明确跳过，不发假物品）
            continue;
        }
        items[encoded].slot_ordinal = i;
        items[encoded].local_slot = local[i];
        items[encoded].count = count[i];
        items[encoded].item_registry_id = (count[i] > 0) ? item[i] : 0;
        ++encoded;
    }
    if (encoded == 0) {
        if (skipped > 0) {
            log_net_hot("play equipment: entity=%d changed slots unencodable (%zu skipped) "
                        "-> no Set Equipment(0x64)",
                        owner->entity_id, skipped);
        }
        return;
    }
    mc::net::WriteBuffer frame;
    mc::net::append_play_set_equipment_for(owner->entity_id, frame, owner->entity_id,
                                           items, encoded);
    const std::uint64_t recipients = broadcast_play_world_frame(frame);
    log_net_hot("play equipment: entity=%d slots=%zu reason=%s -> Set Equipment(0x%X) "
                "-> %llu player(s)%s",
                owner->entity_id, encoded, reason,
                static_cast<unsigned>(mc::net::kPlayClientboundSetEquipment),
                static_cast<unsigned long long>(recipients),
                skipped > 0 ? " (unencodable slots skipped)" : "");
}

// 乘客影子（0x69）：vehicle 网络 id → 已广播的乘客网络 id 列表。
std::unordered_map<std::int32_t, std::vector<std::int32_t>> g_passenger_shadow;
std::uint64_t g_passenger_shadow_seq = 0;

void equipment_net_tick() {
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    if (slots.empty()) {
        return;
    }
    // ---- 1) 新观察者进服 → 全量补发（其它玩家的设置 + 当前所有乘客列表）----
    for (const PlaySlotPtr& self : slots) {
        if (!self) {
            continue;
        }
        if (!self->equip_resync.exchange(false, std::memory_order_relaxed)) {
            continue;
        }
        mc::net::WriteBuffer frame;
        std::size_t sent_equipment = 0;
        for (const PlaySlotPtr& other : slots) {
            if (!other || other.get() == self.get() || other->entity_id <= 0
                    || !other->equip_tracked) {
                continue;
            }
            std::int32_t mask = 0;
            for (int i = 0; i < 6; ++i) {
                if (other->equip_count[i] > 0) {
                    mask |= (1 << i);
                }
            }
            if (mask == 0) {
                continue;
            }
            mc::net::PlayEquipmentItem items[6];
            std::size_t encoded = 0;
            for (int i = 0; i < 6; ++i) {
                if (((mask >> i) & 1) == 0 || other->equip_count[i] > 0
                        && other->equip_item[i] <= 0) {
                    continue;
                }
                items[encoded].slot_ordinal = i;
                items[encoded].local_slot = other->equip_local[i];
                items[encoded].count = other->equip_count[i];
                items[encoded].item_registry_id = other->equip_item[i];
                ++encoded;
            }
            if (encoded > 0) {
                mc::net::append_play_set_equipment_for(other->entity_id, frame,
                                                       other->entity_id, items, encoded);
                ++sent_equipment;
            }
        }
        std::size_t sent_passengers = 0;
        for (const auto& entry : g_passenger_shadow) {
            if (entry.second.empty()) {
                continue;
            }
            mc::net::append_play_set_passengers(frame, entry.first, entry.second.data(),
                                                entry.second.size());
            ++sent_passengers;
        }
        if (frame.size() > 0) {
            const bool delivered = play_slot_send_frame(self, frame);
            log_net_hot("play pairing: new observer entity_id=%d -> %zu other player(s) "
                        "Set Equipment(0x%X) + %zu passenger list(s) Set Passengers(0x%X) %s",
                        self->entity_id, sent_equipment,
                        static_cast<unsigned>(mc::net::kPlayClientboundSetEquipment),
                        sent_passengers,
                        static_cast<unsigned>(mc::net::kPlayClientboundSetPassengers),
                        delivered ? "sent" : "FAILED (slot closed)");
        }
    }
    // ---- 2) poll + diff：只在 6 个槽真变化时发 0x64 ----
    for (const PlaySlotPtr& slot : slots) {
        if (!slot || slot->entity_id <= 0) {
            continue;
        }
        EquipSnapshot snapshot;
        if (!equipment_poll_player(slot->entity_id, snapshot)) {
            continue; // 背包未登记（进服窗口）：下 tick 再试
        }
        std::int32_t mask = 0;
        bool initial = false;
        if (!slot->equip_tracked) {
            initial = true;
            for (int i = 0; i < 6; ++i) {
                if (snapshot.count[i] != slot->equip_count[i]
                        || snapshot.item[i] != slot->equip_item[i]) {
                    mask |= (1 << i);
                }
            }
        } else {
            for (int i = 0; i < 6; ++i) {
                if (snapshot.count[i] != slot->equip_count[i]
                        || snapshot.item[i] != slot->equip_item[i]) {
                    mask |= (1 << i);
                }
            }
        }
        if (mask == 0) {
            slot->equip_tracked = true;
            continue;
        }
        for (int i = 0; i < 6; ++i) {
            slot->equip_count[i] = snapshot.count[i];
            slot->equip_item[i] = snapshot.item[i];
            slot->equip_local[i] = snapshot.local[i];
        }
        slot->equip_tracked = true;
        equipment_broadcast(slot, mask, slot->equip_count, slot->equip_item,
                            slot->equip_local, initial ? "initial_sync" : "equipment_changed",
                            initial);
    }
}

// ---------------------------------------------------------------------------
//  fix-potion-equip：0x69 set_passengers（乘客列表变化广播）
//  Paper 权威 = ServerEntity#sendChanges:120（乘客变化时发）。数据源 = ext 侧车
//  （Java McPlayer 的 addPassenger/removePassenger/eject/setPassenger/leaveVehicle 写入）。
//  Paper 的接收者 = 追踪玩家 + 载体自己的连接；本运行时无逐实体追踪 → 广播全部在线
//  PLAY 连接（与 0x19/0x64 同一广播口径），绝不伪造过滤。
// ---------------------------------------------------------------------------
void passengers_net_tick() {
    if (g_play_slot_count.load(std::memory_order_relaxed) == 0) {
        if (!g_passenger_shadow.empty()) {
            g_passenger_shadow.clear();
        }
        g_passenger_shadow_seq = 0;
        return;
    }
    mc_ext_state* const ext = mcchajian::bridge::hot::ext_state();
    const std::uint64_t seq = read_ext_seq(ext->header.passenger_seq);
    if (seq == g_passenger_shadow_seq) {
        return;
    }
    if ((seq & 1ULL) != 0ULL) {
        return; // Java 正在写
    }
    struct DesiredVehicle {
        std::int32_t vehicle_id;
        std::int32_t count;
        std::int32_t ids[MC_PASSENGER_MAX];
    };
    static DesiredVehicle s_vehicles[MC_PASSENGER_CAPACITY];
    std::size_t vehicles = 0;
    for (std::uint32_t i = 0; i < MC_PASSENGER_CAPACITY; ++i) {
        const mc_passenger_slot& slot = ext->passengers[i];
        if (slot.vehicle_id == 0 || slot.count == 0) {
            continue;
        }
        s_vehicles[vehicles].vehicle_id = static_cast<std::int32_t>(slot.vehicle_id);
        s_vehicles[vehicles].count =
            static_cast<std::int32_t>(std::min<std::uint32_t>(slot.count, MC_PASSENGER_MAX));
        for (std::uint32_t j = 0; j < MC_PASSENGER_MAX; ++j) {
            s_vehicles[vehicles].ids[j] = slot.passenger_ids[j];
        }
        ++vehicles;
    }
    const std::uint64_t seq_check = read_ext_seq(ext->header.passenger_seq);
    if (seq_check != seq || (seq_check & 1ULL) != 0ULL) {
        return;
    }
    g_passenger_shadow_seq = seq;

    // 变更/清零统一**批量组帧 + 一次广播**（避免 N 次 WriteBuffer/广播快照分配）。
    mc::net::WriteBuffer batch;
    std::size_t changed_vehicles = 0;
    for (std::size_t i = 0; i < vehicles; ++i) {
        const DesiredVehicle& desired = s_vehicles[i];
        std::vector<std::int32_t>& shadow = g_passenger_shadow[desired.vehicle_id];
        bool changed = (static_cast<std::int32_t>(shadow.size()) != desired.count);
        if (!changed) {
            for (std::int32_t j = 0; j < desired.count; ++j) {
                if (shadow[static_cast<std::size_t>(j)] != desired.ids[j]) {
                    changed = true;
                    break;
                }
            }
        }
        if (!changed) {
            continue;
        }
        mc::net::append_play_set_passengers(batch, desired.vehicle_id, desired.ids,
                                            static_cast<std::size_t>(desired.count));
        ++changed_vehicles;
        shadow.assign(desired.ids, desired.ids + desired.count);
    }
    // 清零/移除 → 空数组 0x69（= 解除骑乘；只对仍在线的载体发）。
    for (auto it = g_passenger_shadow.begin(); it != g_passenger_shadow.end();) {
        const std::int32_t vehicle_id = it->first;
        bool present = false;
        for (std::size_t i = 0; i < vehicles; ++i) {
            if (s_vehicles[i].vehicle_id == vehicle_id) {
                present = true;
                break;
            }
        }
        if (present) {
            ++it;
            continue;
        }
        if (play_slot_by_entity(vehicle_id)) {
            mc::net::append_play_set_passengers(batch, vehicle_id, nullptr, 0);
            ++changed_vehicles;
        }
        it = g_passenger_shadow.erase(it);
    }
    if (changed_vehicles > 0) {
        const std::uint64_t recipients = broadcast_play_world_frame(batch);
        log_net_hot("play passengers: %zu vehicle(s) changed -> Set Passengers(0x%X) "
                    "-> %llu player(s)",
                    changed_vehicles,
                    static_cast<unsigned>(mc::net::kPlayClientboundSetPassengers),
                    static_cast<unsigned long long>(recipients));
    }
}

// ---------------------------------------------------------------------------
//  fix-potion-equip：opt-in 性能基线（MCCHAJIAN_EXT_BENCH=1；默认不设 = 零成本零输出）
//
//  为什么需要（用户硬约束：改动不得影响服务端性能）：本段三个 tick 函数在
//  **无 PLAY 连接**时各自一次计数判断即返回（默认 40 --fast 43 行基线路径）；
//  有 1,000 条活动效果/乘客时只走「活跃位图置位项」/影子列表，禁止全量遍历。
//  这里把三条热路径的真实成本做成可复跑的 opt-in 微基准（只在 Acceptor::start
//  读一次 env，默认零开销），输出 [ext-bench] 行（默认输出不新增任何一行）。
//
//  测量项：
//    · empty-path      ：无 PLAY 时三函数各一次判断（默认路径）
//    · effects-steady  ：1,000 条活动效果 + 有限时长影子（每 tick 到期扫描）
//    · effects-change  ：1,000 条效果 seq 变化（读位图/条目 + diff，下发目标不在线）
//    · passengers-steady/change：64 载体 × 4 乘客（seq 不变 / 变化）
// ---------------------------------------------------------------------------
void ext_bench_if_requested() {
    const char* const env = std::getenv("MCCHAJIAN_EXT_BENCH");
    if (env == nullptr || env[0] == '\0' || env[0] == '0') {
        return; // 默认路径：一次 getenv（仅 Acceptor::start 调用一次）+ 直接返回
    }
    mc_ext_state* const ext = mcchajian::bridge::hot::ext_state();
    // 快照整块 ext（基准后原样还原，绝不污染运行期状态）。
    std::vector<std::uint8_t> backup(sizeof(mc_ext_state));
    std::memcpy(backup.data(), ext, sizeof(mc_ext_state));
    const std::size_t saved_slot_count =
        g_play_slot_count.load(std::memory_order_relaxed);
    g_effect_shadow.clear();
    g_effect_shadow_seq = 0;
    g_effect_expiry.clear();
    g_passenger_shadow.clear();
    g_passenger_shadow_seq = 0;

    using BenchClock = std::chrono::steady_clock;
    const auto ns_per = [](BenchClock::time_point a, BenchClock::time_point b,
                           std::uint64_t ops) -> double {
        const double ns = static_cast<double>(
            std::chrono::duration_cast<std::chrono::nanoseconds>(b - a).count());
        return (ops == 0) ? 0.0 : ns / static_cast<double>(ops);
    };
    const std::uint32_t kIters = 2000;

    // ---- 1) empty-path：无 PLAY（= 默认 43 行路径）----
    g_play_slot_count.store(0, std::memory_order_relaxed);
    {
        const auto t0 = BenchClock::now();
        for (std::uint32_t i = 0; i < kIters; ++i) {
            effects_net_tick();
            equipment_net_tick();
            passengers_net_tick();
        }
        const double ns = ns_per(t0, BenchClock::now(), kIters);
        std::printf("[ext-bench] empty-path (no PLAY): %.1f ns/tick (3 fns)\n", ns);
        std::fflush(stdout);
    }

    // ---- 2) effects-steady：1,000 条活动效果 + 有限时长（每 tick 只做一次到期判断）----
    {
        std::memset(ext, 0, sizeof(mc_ext_state));
        ext->header.magic = MC_EXT_MAGIC;
        ext->header.abi = MC_EXT_ABI;
        ext->header.effect_capacity = MC_EFFECT_CAPACITY;
        ext->header.effect_stride = MC_EFFECT_SLOT_STRIDE;
        ext->header.passenger_capacity = MC_PASSENGER_CAPACITY;
        ext->header.passenger_stride = MC_PASSENGER_SLOT_STRIDE;
        ext->header.passenger_max = MC_PASSENGER_MAX;
        ext->header.effect_seq = 2;
        const std::uint64_t now =
            mcchajian::bridge::hot::host_tick(mc_bridge_current());
        for (std::uint32_t i = 0; i < 1000; ++i) {
            ext->effects[i].entity_id = i + 1;
            ext->effects[i].effect_id = i % 40;
            ext->effects[i].amplifier = i % 3;
            ext->effects[i].duration_ticks = 100000;
            ext->effects[i].expire_tick = now + 100000ULL;
            ext->effects[i].flags = 6;
            ext->effects[i].active = 1;
            ext->header.active_effect_bitmap[i / 8] |=
                static_cast<std::uint8_t>(1u << (i % 8));
        }
        ext->header.active_effect_count = 1000;
        g_play_slot_count.store(1, std::memory_order_relaxed);
        g_effect_shadow_seq = 2;
        g_effect_shadow.clear();
        g_effect_expiry.clear();
        for (std::int32_t id = 1; id <= 1000; ++id) {
            g_effect_shadow[id].push_back(
                EffectShadowEntry{id % 40, id % 3, 6, now + 100000ULL});
        }
        // 单桶 1,000 项：最早到期 tick 远在未来 → 每 tick 只做一次 O(1) 判断。
        g_effect_expiry[now + 100000ULL].reserve(1000);
        const auto t0 = BenchClock::now();
        for (std::uint32_t i = 0; i < kIters; ++i) {
            effects_net_tick();
        }
        const double ns = ns_per(t0, BenchClock::now(), kIters);
        std::printf("[ext-bench] effects-steady 1000 active (O(1) expiry check): "
                    "%.1f ns/tick\n", ns);
        std::fflush(stdout);

        // ---- 2b) effects-expiry-burst：同一 tick 1,000 条同时到期（0x4C 批量）----
        {
            g_effect_expiry.clear();
            std::vector<std::pair<std::int32_t, std::int32_t>>& bucket =
                g_effect_expiry[mcchajian::bridge::hot::host_tick(mc_bridge_current())];
            bucket.reserve(1000);
            for (std::int32_t id = 1; id <= 1000; ++id) {
                bucket.emplace_back(id, id % 40);
            }
            const auto t1 = BenchClock::now();
            effects_net_tick();
            const double burst_ns = static_cast<double>(
                std::chrono::duration_cast<std::chrono::nanoseconds>(
                    BenchClock::now() - t1).count());
            std::printf("[ext-bench] effects-expiry 1000 due in one tick: %.0f ns "
                        "(低频：效果到期时刻，O(到期数))\n", burst_ns);
            std::fflush(stdout);
        }
    }

    // ---- 3) effects-change：1,000 条效果 seq 变化（读位图+diff；目标不在线→不发包）----
    {
        g_effect_shadow.clear();
        g_effect_shadow_seq = 0;
        g_effect_expiry.clear();
        ext->header.effect_seq = 2;
        const auto t0 = BenchClock::now();
        std::uint64_t seq = 2;
        for (std::uint32_t i = 0; i < kIters; ++i) {
            seq += 2; // 模拟 Java 一次写：进入时奇数、退出时偶数
            ext->header.effect_seq = seq;
            effects_net_tick();
            g_effect_shadow.clear(); // 目标不在线 → 影子为空（测"读+diff"成本上界）
            g_effect_expiry.clear();
            g_effect_shadow_seq = seq;
        }
        const double ns = ns_per(t0, BenchClock::now(), kIters);
        std::printf("[ext-bench] effects-change 1000 active (bitmap read + diff): "
                    "%.0f ns/tick (低频：仅效果 add/remove 时走)\n", ns);
        std::fflush(stdout);
    }

    // ---- 4) passengers：64 载体 × 4 乘客（steady / change）----
    {
        for (std::uint32_t i = 0; i < MC_PASSENGER_CAPACITY; ++i) {
            ext->passengers[i].vehicle_id = i + 1;
            ext->passengers[i].count = MC_PASSENGER_MAX;
            for (std::uint32_t j = 0; j < MC_PASSENGER_MAX; ++j) {
                ext->passengers[i].passenger_ids[j] =
                    static_cast<std::int32_t>(1000 + i * 4 + j);
            }
        }
        ext->header.passenger_seq = 2;
        g_passenger_shadow_seq = 2;
        g_passenger_shadow.clear();
        for (std::uint32_t i = 0; i < MC_PASSENGER_CAPACITY; ++i) {
            std::vector<std::int32_t>& shadow = g_passenger_shadow[i + 1];
            for (std::uint32_t j = 0; j < MC_PASSENGER_MAX; ++j) {
                shadow.push_back(static_cast<std::int32_t>(1000 + i * 4 + j));
            }
        }
        const auto t0 = BenchClock::now();
        for (std::uint32_t i = 0; i < kIters; ++i) {
            passengers_net_tick();
        }
        const double steady_ns = ns_per(t0, BenchClock::now(), kIters);
        std::uint64_t pseq = 2;
        const auto t1 = BenchClock::now();
        for (std::uint32_t i = 0; i < kIters; ++i) {
            pseq += 2;
            ext->header.passenger_seq = pseq;
            g_passenger_shadow.clear(); // 影子空 → 每轮都走 64 条 diff
            passengers_net_tick();
            g_passenger_shadow_seq = pseq;
        }
        const double change_ns = ns_per(t1, BenchClock::now(), kIters);
        std::printf("[ext-bench] passengers 64 vehicles x 4: steady=%.0f ns/tick "
                    "change=%.0f ns/tick\n", steady_ns, change_ns);
        std::fflush(stdout);
    }

    // ---- 还原（基准不污染任何运行期状态）----
    std::memcpy(ext, backup.data(), sizeof(mc_ext_state));
    g_play_slot_count.store(saved_slot_count, std::memory_order_relaxed);
    g_effect_shadow.clear();
    g_effect_shadow_seq = 0;
    g_effect_expiry.clear();
    g_passenger_shadow.clear();
    g_passenger_shadow_seq = 0;
}

}  // namespace

// host → bridge 注入点（host 侧 jvm_host.cpp 在 RegisterNatives 成功后调用）。
// 为什么需要：绑定表在 host（Java McPlayer 的池槽只有 host 侧 JNI 知道），而本文件
// 属于 bridge.dll（不能直接链 host 符号）；这是唯一的跨 target 依赖方向。
extern "C" void mc_bridge_set_host_player_slot_provider(HostPlayerSlotProvider fn) {
    g_host_player_slot_provider = fn;
}

void itemdrop_net_tick() {
    mc_chunk_store* const store = mc_store_current();

    // ---- 1) 连接线程投递的破块产物：统一在本线程 spawn（单写者）----
    std::vector<PendingItemDropSpawn> batch;
    {
        std::lock_guard<std::mutex> guard(g_itemdrop_spawn_mutex);
        if (!g_itemdrop_spawn_queue.empty()) {
            batch.swap(g_itemdrop_spawn_queue);
        }
    }
    for (const PendingItemDropSpawn& pending : batch) {
        const int slot = mc_itemdrop_spawn(store, pending.x, pending.y, pending.z,
                                           pending.item_id, pending.count);
        if (slot >= 0) {
            ++g_itemdrop_spawned_total;
            // Q 丢物品：ItemStack 的 DataComponentPatch（自定义名/附魔/耐久等）必须随
            // 实体一起走，否则客户端看到的掉落物会丢 NBT，拾取回来变成普通物品 =
            // 静默数据丢失。空 nbt = 无组件（破块掉落路径），跳过调用，旧路径逐字节不变。
            if (!pending.nbt.empty()) {
                const int nbt_rc = mc_itemdrop_set_nbt(slot, pending.nbt.data(),
                                                       static_cast<int>(pending.nbt.size()));
                if (nbt_rc != MC_ITEMDROP_OK) {
                    log_net("play item entity component patch NOT applied rc=%d bytes=%zu "
                            "itemId=%d count=%d (explicit; entity still spawned without "
                            "patch而不是伪造组件)",
                            nbt_rc, pending.nbt.size(), pending.item_id, pending.count);
                }
            }
            // 速度全 0 = 破块掉落路径（不调用 set_velocity，保证旧路径行为不变）。
            if (pending.vx != 0.0 || pending.vy != 0.0 || pending.vz != 0.0) {
                (void)mc_itemdrop_set_velocity(slot, pending.vx, pending.vy, pending.vz);
            }
            // 拾取延迟：spawn 默认值是 MC_ITEMDROP_DEFAULT_PICKUP_DELAY(10)，
            // 只有 **玩家主动丢弃** 走到这里（= 40，vanilla setPickUpDelay(40)）；
            // 破块/World.dropItem 不调用 → 旧路径（10）逐字节不变。
            if (pending.pickup_delay != MC_ITEMDROP_DEFAULT_PICKUP_DELAY) {
                const int delay_rc =
                    mc_itemdrop_set_pickup_delay(slot, static_cast<int>(pending.pickup_delay));
                if (delay_rc != MC_ITEMDROP_OK) {
                    log_net("play item entity pickup delay NOT applied rc=%d slot=%d "
                            "delay=%u (explicit; entity spawned with default delay)",
                            delay_rc, slot, static_cast<unsigned>(pending.pickup_delay));
                }
            }
            // 投掷者（0 = 无 → 旧路径不调用）。只记录 Owner 语义，不影响拾取判定。
            if (pending.thrower_entity_id != 0U) {
                (void)mc_itemdrop_set_thrower(slot, pending.thrower_entity_id);
            }
            // 证据：Q 丢路径把侧车**实际生效**值打出来（速度 / 拾取延迟 / thrower）。
            if (pending.vx != 0.0 || pending.vy != 0.0 || pending.vz != 0.0 ||
                pending.pickup_delay != MC_ITEMDROP_DEFAULT_PICKUP_DELAY ||
                pending.thrower_entity_id != 0U) {
                mc_itemdrop_view spawned{};
                if (mc_itemdrop_view_at(slot, &spawned) != 0) {
                    log_net_hot("play item entity THROWN: entity_id=%u slot=%d itemId=%d "
                            "count=%d pickup_delay=%u thrower=%u pos=(%.2f,%.2f,%.2f) "
                            "v=(%.3f,%.3f,%.3f) on_ground=%u",
                            spawned.entity_id, spawned.slot, spawned.item_id, spawned.count,
                            spawned.pickup_delay, spawned.thrower_entity_id, spawned.x,
                            spawned.y, spawned.z, spawned.vx, spawned.vy, spawned.vz,
                            (spawned.flags & MC_ITEMDROP_FLAG_ON_GROUND) ? 1U : 0U);
                }
            }
        } else {
            ++g_itemdrop_spawn_failed_total;
            log_net("play item entity spawn FAILED rc=%d itemId=%d count=%d "
                    "pos=(%.2f,%.2f,%.2f) (侧车满/参数非法 -> 明确记录，不伪造)",
                    slot, pending.item_id, pending.count, pending.x, pending.y,
                    pending.z);
        }
    }

    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    static const bool lite_pickup = [] {
        const char* value = std::getenv("ASTRIUM_LITE");
        return value && std::strcmp(value, "1") == 0;
    }();
    const bool any_known = !g_known_item_entities.empty();
    if (batch.empty() && !any_known && mc_itemdrop_active_count() == 0) {
        // 无掉落物：不做 tick/拾取/扫描（默认运行/无破坏时零额外成本）。
        if (!lite_pickup && !slots.empty()) {
            itemdrop_net_sync_players(slots);  // 玩家池槽仍需懒创建（首 tick 一次）
        }
        return;
    }

    // ---- 2) 物理（重力/落地/合并/超时；1 tick = 50ms）----
    (void)mc_itemdrop_tick(store, 0.05);

    // ---- 3) 玩家实体池同步 + 拾取（真实进 Java 背包）----
    // Lite 先采集全员坐标再回调 Java，维持拾取顺序，避免每个玩家重复占用实体池。
    std::vector<mc::net::PlayPosition> positions;
    bool snapshot = lite_pickup;
    if (snapshot) {
        try {
            positions.resize(slots.size());
            for (std::size_t i = 0; i < slots.size(); ++i) {
                if (slots[i]) positions[i] = play_slot_position(slots[i]);
            }
        } catch (...) {
            snapshot = false;  // 分配失败回退到实体池槽坐标路径
        }
    }
    if (!snapshot) {
        itemdrop_net_sync_players(slots);
    }
    if (!slots.empty()) {
        for (std::size_t index = 0; index < slots.size(); ++index) {
            const PlaySlotPtr& slot = slots[index];
            if (!slot || slot->entity_id <= 0) continue;
            mc_itemdrop_pickup_event events[MC_ITEMDROP_CAPACITY];
            std::uint32_t event_count;
            const auto id = static_cast<std::uint32_t>(slot->entity_id);
            int picked;
            if (snapshot) {
                const auto& pos = positions[index];
                picked = mc_itemdrop_pickup_at(pos.x, pos.y, pos.z, id,
                                               kItemDropPickupRange, events, &event_count);
            } else {
                const auto found = g_player_pool_slots.find(slot->entity_id);
                if (found == g_player_pool_slots.end()) continue;
                picked = mc_itemdrop_pickup_with_events(found->second, id,
                                                        kItemDropPickupRange, events, &event_count);
            }
            if (picked > 0) {
                WriteBuffer frame;
                for (std::uint32_t i = 0; i < event_count; ++i) {
                    const auto& event = events[i];
                    // Entities created and collected in this tick were never sent to clients.
                    if (g_known_item_entities.contains(event.entity_id)) {
                        mc::net::append_play_take_item_entity(
                            frame, static_cast<std::int32_t>(event.entity_id),
                            slot->entity_id, event.count);
                    }
                }
                if (frame.size() != 0U) {
                    for (const auto& recipient : slots) {
                        // A newly joined client receives its item snapshot later in this tick.
                        if (recipient && g_itemdrop_synced_players.contains(recipient->entity_id)) {
                            (void)play_slot_send_frame(recipient, frame);
                        }
                    }
                }
                g_itemdrop_picked_total += static_cast<std::uint64_t>(picked);
                log_net_hot("play item entity PICKUP: player entity_id=%d picked=%d item(s) "
                        "-> Java inventory (JNI) + 背包整包同步",
                        slot->entity_id, picked);
                (void)inventory_send_container_sync(slot, slot->conn_index,
                                                    "item entity pickup");
            }
        }
    }

    // ---- 4) 读全部存活掉落物（只遍历活跃位图，供 reconcile/首屏快照复用）----
    static std::vector<mc_itemdrop_view> views;  // tick 线程复用（避免每 tick 分配）
    views.clear();
    static thread_local std::array<std::int32_t, MC_ITEMDROP_CAPACITY> active_slots{};
    const std::uint32_t active_count =
        mc_itemdrop_active_slots(active_slots.data(), MC_ITEMDROP_CAPACITY);
    for (std::uint32_t n = 0; n < active_count; ++n) {
        mc_itemdrop_view view{};
        if (mc_itemdrop_view_at(active_slots[n], &view) != 0) {
            views.push_back(view);
        }
    }

    // ---- 5) 新玩家首屏：当前全部掉落物 Add+Data 一次性发给他（不丢、不重复）----
    for (const PlaySlotPtr& slot : slots) {
        if (!slot || slot->entity_id <= 0) {
            continue;
        }
        if (g_itemdrop_synced_players.find(slot->entity_id) !=
            g_itemdrop_synced_players.end()) {
            continue;
        }
        g_itemdrop_synced_players.emplace(slot->entity_id, true);
        if (views.empty()) {
            continue;
        }
        WriteBuffer frame;
        std::size_t included = 0;
        for (const mc_itemdrop_view& view : views) {
            // A4（R4 真 bug 修复：同一 entityId 重复 Add Entity）：首屏快照与
            // reconcile 共用同一个 known 集合 —— 本 tick 才生成、尚未广播过的实体
            // 由 reconcile（同一 tick 紧随其后）向所有玩家（含这名新玩家）广播；
            // 快照只补"此前已经广播过"的实体。这样任何实体在客户端只会收到一次
            // Add Entity(0x01)+Set Entity Data(0x61)，不再出现 id=6 同 UUID 两次。
            if (g_known_item_entities.find(view.entity_id) ==
                g_known_item_entities.end()) {
                continue;
            }
            (void)append_item_entity_spawn(frame, view);
            ++included;
        }
        if (frame.size() > 0U) {
            const bool sent = play_slot_send_frame(slot, frame);
            log_net_hot("play itemdrop: initial snapshot for entity_id=%d items=%zu "
                    "entity(ies) -> %s",
                    slot->entity_id, included, sent ? "sent" : "send failed");
        }
    }
    for (auto it = g_itemdrop_synced_players.begin();
         it != g_itemdrop_synced_players.end();) {
        bool online = false;
        for (const PlaySlotPtr& slot : slots) {
            if (slot && slot->entity_id == it->first) {
                online = true;
                break;
            }
        }
        it = online ? std::next(it) : g_itemdrop_synced_players.erase(it);
    }

    // ---- 6) reconcile：新增 → Add+Data；数量变化（合并）→ Set Entity Data；
    //         消失（合并/拾取/超时）→ Remove Entities。----
    std::map<std::uint32_t, std::int32_t> current;
    for (const mc_itemdrop_view& view : views) {
        current.emplace(view.entity_id, view.count);
    }
    for (const mc_itemdrop_view& view : views) {
        const auto known = g_known_item_entities.find(view.entity_id);
        if (known == g_known_item_entities.end()) {
            (void)broadcast_item_entity_spawn(view);
            continue;
        }
        if (known->second.count != view.count) {
            ++g_itemdrop_merged_total;
            log_net_hot("play item entity MERGE/COUNT: entity_id=%u count %d -> %d "
                    "(itemId=%d pos=(%.2f,%.2f,%.2f)) -> Set Entity Data(0x%X)",
                    view.entity_id, known->second.count, view.count, view.item_id,
                    view.x, view.y, view.z,
                    static_cast<unsigned>(mc::net::kPlayClientboundSetEntityData));
            (void)broadcast_item_entity_count(view);
        }
    }
    for (const auto& entry : g_known_item_entities) {
        if (current.find(entry.first) == current.end()) {
            ++g_itemdrop_removed_total;
            (void)broadcast_item_entity_remove(entry.first);
            log_net_hot("play item entity REMOVE: entity_id=%u (merged/picked/timeout) -> "
                    "Remove Entities(0x%X)",
                    entry.first, static_cast<unsigned>(mc::net::kPlayClientboundRemoveEntities));
        }
    }
    g_known_item_entities.clear();
    for (const auto& entry : current) {
        g_known_item_entities.emplace(entry.first, KnownItemEntity{entry.second});
    }
}

/** 连接线程（破块 sweep "确认未取消"分支）：把产物丢进 spawn 队列，tick 线程统一生成。 */
/** 连接线程通用入队（锁保护 + 背压；调用方已校验 item_id/count）。true = 已入队。 */
bool enqueue_itemdrop_spawn(PendingItemDropSpawn pending) {
    // 背压：宿主 tick 线程每 tick 都会 drain 本队列（20 TPS），正常永远不满；若宿主
    // 不驱动 tick_world（自定义嵌入方），队列有硬上限并明确记录 —— 绝不静默无限增长。
    constexpr std::size_t kItemDropSpawnQueueCap = 4096;
    std::lock_guard<std::mutex> guard(g_itemdrop_spawn_mutex);
    if (g_itemdrop_spawn_queue.size() >= kItemDropSpawnQueueCap) {
        static bool capped_logged = false;
        if (!capped_logged) {
            capped_logged = true;
            log_net("play itemdrop spawn queue FULL (%zu) -> host tick_world not "
                    "draining? request dropped explicitly (no silent growth)",
                    kItemDropSpawnQueueCap);
        }
        return false;
    }
    g_itemdrop_spawn_queue.push_back(std::move(pending));
    return true;
}

/** 连接线程（破块 sweep "确认未取消"分支）：把产物丢进 spawn 队列，tick 线程统一生成。 */
void queue_itemdrop_spawn(int block_x, int block_y, int block_z, int item_id, int count) {
    if (item_id <= 0 || count <= 0) {
        return;  // 明确不生成（由调用方记录原因）
    }
    PendingItemDropSpawn pending;
    pending.x = static_cast<double>(block_x) + 0.5;
    pending.y = static_cast<double>(block_y) + 0.5;
    pending.z = static_cast<double>(block_z) + 0.5;
    pending.item_id = item_id;
    pending.count = count;
    (void)enqueue_itemdrop_spawn(std::move(pending));
}

/**
 * Q / Ctrl+Q 丢物品：把玩家手上的真实 ItemStack（含组件补丁、抛出速度、拾取延迟、
 * 投掷者身份）投递给 tick 线程生成 item entity。
 *
 * 与破块掉落的差异：破块是"方块中心 + 无速度 + 无组件 + pickup_delay=10"；丢物品是
 * "眼睛高度-0.3 + 沿视线抛出 + DataComponentPatch + pickup_delay=40 + thrower"。
 * entity id 仍由 itemdrop 侧车统一分配，Add Entity(0x01, type=71) 由 tick 线程广播
 * （与破块掉物同一通道）。
 *
 * @param pickup_delay    拾取延迟 tick；vanilla Q 丢 = 40（LivingEntity.createItemStackToDrop
 *                        setPickUpDelay(40)），**不能**沿用方块破坏的 10。
 * @param thrower_entity_id 投掷者 wire entity id（= 连接的 PlaySlot::entity_id；0 = 无）。
 * @return true = 已入队（tick 线程下一拍必定 spawn 或明确记录失败）；false = 队列满。
 */
bool queue_itemdrop_spawn_for_player(double x, double y, double z, int item_id, int count,
                                     double vx, double vy, double vz,
                                     std::uint32_t pickup_delay,
                                     std::uint32_t thrower_entity_id,
                                     std::vector<std::uint8_t> nbt) {
    if (item_id <= 0 || count <= 0) {
        return false;  // 明确不生成（由调用方记录原因）
    }
    PendingItemDropSpawn pending;
    pending.x = x;
    pending.y = y;
    pending.z = z;
    pending.item_id = item_id;
    pending.count = count;
    pending.vx = vx;
    pending.vy = vy;
    pending.vz = vz;
    pending.pickup_delay = pickup_delay;
    pending.thrower_entity_id = thrower_entity_id;
    pending.nbt = std::move(nbt);
    return enqueue_itemdrop_spawn(std::move(pending));
}

// ---------------------------------------------------------------------------
//  N5 修复（审计 [严重度: 高] #1）：插件取消破块/放块后的**客户端补偿**（方案 B）
//
//  现状：网络线程收到 STOP_DESTROY_BLOCK 后立即写 store(air) → 广播 Block Update(0)
//  + 回 Block Changed Ack(0x04)；插件事件（EV_BLOCK2 → Bukkit BlockBreakEvent）要等
//  Java tick 线程下一次 drainEvents 才派发。插件取消时既有 A-7 路径用
//  mc_store_apply_silent 把 store **静默**回滚成 prevState —— 不发任何包，客户端
//  （含操作者的本地预测）便长期停在"方块已消失"的错误状态（审计 #1 高危）。
//
//  修复（不改既有立即写/广播语义，只补纠正通道；方案 A 需要 tick 线程内写/广播的
//  回调通道，见交付说明）：
//    · 一次真正写 store 且已向桥推 EV_BLOCK2（= 可能被插件取消）之后，登记一条
//      观察记录 {pos, 已写入 state, 写入前 state, deadline}；
//    · 每个连接线程在自己的 ≤200 ms 读循环里 sweep 这张共享表（进程内互斥）：
//        - store 仍 == 已写入 state → 插件未取消（或事件尚未派发），继续等；
//        - store == 写入前 state → A-7 回滚已落地（插件取消）→ 立即向**所有在线
//          玩家**（含操作者与其他玩家）广播 Block Update(0x08, state=写入前 state)，
//          客户端恢复成服务端权威状态；
//        - store 是第三个值（被后续写入覆盖）→ 静默作废（不发多余包）；
//        - 超过观察窗口（无插件/无桥、事件被丢弃等）→ 静默作废：不取消时客户端
//          只收到原来的那一个 Block Update(0)，零多余包。
//  不新增线程、不新增 JNI 面：复用连接线程既有的 wait_readable(200) 循环。
// ---------------------------------------------------------------------------
constexpr auto kBlockRollbackWatchWindow = std::chrono::seconds(5);
// 破块掉落确认窗口（审计 #4）：写入 air 后先等插件的 BlockBreakEvent 结果，
// 窗口内 store 仍是 air 才发放掉落；A-7 回滚把 store 恢复成原 state = 插件取消 -> 不发放。
// 窗口取值：Java tick 线程在下一 tick（默认 50ms）内就会派发事件，600ms 足够覆盖
// 事件环 drain 延迟；无插件通道（bridge absent）时根本不登记观察、立即发放。
constexpr auto kBlockDropConfirmWindow = std::chrono::milliseconds(600);
// P1-14：放块耗时剖析的冷启动样本数（前 N 次含 JNI/JIT 预热，不计入热路径均值）。
constexpr std::uint64_t kPlaceProfileWarmup = 10;
// 创造模式 Set Creative Mode Slot(0x37)：耗时分段采样的冷启动样本数（同样单列）。
constexpr std::uint64_t kCreativeProfileWarmup = 10;
// 创造槽明细日志上限（高频恶意客户端不刷日志；拒绝原因各自计数仍完整）。
constexpr std::uint64_t kCreativeDetailLogLimit = 8;

/** 观察记录种类（决定"确认/取消"时除了补发 Block Update 还要做什么）。 */
enum class BlockWatchKind : int {
    correction_only = 0,  // 仅取消时补发 Block Update（旧语义，保留给无附加动作的写入）
    break_drop = 1,       // 破块：确认未被取消 -> 掉落入包；取消 -> 不发放
    place_refund = 2,     // 放块：取消（A-7 回滚）-> 把已扣的 1 个物品退还
};

// task-193：容器（hopper/dispenser/brewing 等）破坏时内容物掉落项（原型物品；
// 磁盘组件载荷不随破块掉落物往返，与 managed 破块路径同一边界）。
struct PendingContainerDrop {
    std::int32_t item_id = 0;
    std::int32_t count = 0;
};

struct PendingBlockRollback {
    int x = 0;
    int y = 0;
    int z = 0;
    // B2：写入所属维度（sweep 可能在切换维度后由任意连接线程执行，必须按维度读回）。
    int dimension = 0;
    std::uint32_t written_state = 0;  // 网络层已写入并广播过的 state
    std::uint32_t restore_state = 0;  // 插件取消后 A-7 回滚成的 state（写入前值）
    std::chrono::steady_clock::time_point deadline{};
    BlockWatchKind kind = BlockWatchKind::correction_only;
    // L-P2-04：这笔写入所属的玩家（网络 entity_id）。sweep 在**任意连接线程**执行，
    // 退款/掉落入包必须按这个身份路由背包，不能依赖"最近登记"或 sweep 线程的局部键。
    int payload_entity_id = -1;
    int payload_slot = -1;            // place_refund：被扣减的本地槽（0..40）
    std::uint32_t payload_state = 0;  // place_refund：方块 default state（还原材料）
    int drop_amount = 0;              // break_drop：待发放数量
    // break_drop：容器内容物（破坏确认后生成 item entity；插件取消则不发放）。
    std::vector<PendingContainerDrop> container_drops;
};
std::mutex g_block_rollback_mutex;
std::vector<PendingBlockRollback> g_block_rollbacks;

void remember_block_rollback_watch(int x, int y, int z, std::uint32_t written_state,
                                   std::uint32_t restore_state,
                                   BlockWatchKind kind = BlockWatchKind::correction_only,
                                   int payload_entity_id = -1,
                                   int payload_slot = -1,
                                   std::uint32_t payload_state = 0U,
                                   int drop_amount = 0,
                                   std::vector<PendingContainerDrop> container_drops = {}) {
    if (written_state == restore_state) {
        return;  // 没有实际变化：既不会有插件事件，也不会有回滚
    }
    PendingBlockRollback entry;
    entry.x = x;
    entry.y = y;
    entry.z = z;
    {
        const int d = mc_store_dimension(mc_store_current());
        entry.dimension = d >= 0 && d <= 2 ? d : 0;
    }
    entry.written_state = written_state;
    entry.restore_state = restore_state;
    entry.kind = kind;
    entry.payload_entity_id = payload_entity_id;
    entry.payload_slot = payload_slot;
    entry.payload_state = payload_state;
    entry.drop_amount = drop_amount;
    entry.container_drops = std::move(container_drops);
    entry.deadline = std::chrono::steady_clock::now()
                     + ((kind == BlockWatchKind::break_drop) ? kBlockDropConfirmWindow
                                                             : kBlockRollbackWatchWindow);
    std::lock_guard<std::mutex> guard(g_block_rollback_mutex);
    // 同一坐标只保留最新一次写入的观察记录（旧记录的"已写入 state"已过时）。
    g_block_rollbacks.erase(
        std::remove_if(g_block_rollbacks.begin(), g_block_rollbacks.end(),
                       [x, y, z, dim = entry.dimension](const PendingBlockRollback& item) {
                           return item.x == x && item.y == y && item.z == z &&
                                  item.dimension == dim;
                       }),
        g_block_rollbacks.end());
    g_block_rollbacks.push_back(entry);
}

// 把容器内容物入队为掉落物实体（tick 线程统一 spawn + Add Entity 广播）。
std::size_t queue_container_drops(int x, int y, int z,
                                  const std::vector<PendingContainerDrop>& drops) {
    std::size_t queued = 0;
    for (const auto& drop : drops) {
        if (drop.item_id <= 0 || drop.count <= 0) continue;
        // 与方块本体破块掉落同口径：方块中心、零速度、pickup_delay=10；只带原型
        // 物品（组件载荷不随破块掉落物往返，见审计"诚实边界"）。
        if (queue_itemdrop_spawn_for_player(
                static_cast<double>(x) + 0.5, static_cast<double>(y) + 0.5,
                static_cast<double>(z) + 0.5, drop.item_id, drop.count, 0.0, 0.0, 0.0,
                MC_ITEMDROP_DEFAULT_PICKUP_DELAY, 0U, {})) {
            ++queued;
        }
    }
    return queued;
}

// 把"确实被插件取消（A-7 回滚已落地）"的写入补一条 Block Update 纠正包。
// 返回本次补发的纠正包条数（0 = 没有取消，或决策尚未发生；均不发包）。
std::size_t sweep_block_rollback_watches() {
    std::vector<PendingBlockRollback> batch;
    {
        std::lock_guard<std::mutex> guard(g_block_rollback_mutex);
        if (g_block_rollbacks.empty()) {
            return 0;
        }
        batch.swap(g_block_rollbacks);
    }
    mc_chunk_store* store = mc_store_current();
    const std::chrono::steady_clock::time_point now = std::chrono::steady_clock::now();
    std::vector<PendingBlockRollback> keep;
    std::size_t corrections = 0;
    for (const PendingBlockRollback& entry : batch) {
        if (store == nullptr) {
            // store 已卸载：没有权威状态可读。掉落/退还都保守作废（不凭空给物品）。
            if (entry.kind != BlockWatchKind::correction_only) {
                log_net_hot("play watch %s pos=(%d,%d,%d): store detached -> drop/refund "
                        "abandoned (no fabricated items)",
                        entry.kind == BlockWatchKind::break_drop ? "break_drop"
                                                                 : "place_refund",
                        entry.x, entry.y, entry.z);
            }
            continue;
        }
        // B2：按写入维度读回权威 store（否则切换维度后同坐标读到 air 会误判为"已回滚"）。
        mc_chunk_store* entry_store = entry.dimension == 0
            ? store : mc_store_dimension_store(entry.dimension);
        if (entry_store == nullptr) entry_store = store;
        const std::uint32_t current =
            mc::net::play_store_read_block(entry_store, entry.x, entry.y, entry.z);
        if (current == entry.written_state) {
            if (now < entry.deadline) {
                keep.push_back(entry);  // 窗口内：插件决策可能还没发生
                continue;
            }
            if (entry.kind == BlockWatchKind::break_drop) {
                // 审计 #4：确认窗口结束仍是"已写成 air" = 插件没有取消（或没有事件通道）。
                // 此刻才发放掉落 —— 取消的破块永远不会走到这里（store 会被 A-7 回滚）。
                //
                // P1-10 接线后：产物**不再直接入包**，而是排队交给宿主 tick 线程生成
                // 真实掉落物实体（itemdrop 侧车，单写者 = tick 线程），客户端收到
                // Add Entity(0x01,type=71) + Set Entity Data(0x61) 后可看见/可拾取。
                // P0：BlockBreakEvent#setDropItems(false) —— 方块照破坏但**不产生掉落物**
                // （Paper ServerPlayerGameMode：dropItems=false 时不 spawn item entity）。
                // Java 在事件派发后经通知环登记；这里消费登记项，命中则不 spawn。
                if (!mc::net::g_do_tile_drops.load(std::memory_order_relaxed)) {
                    // round 140：doTileDrops=false —— 仅抑制方块本体（及战利品表）掉落；
                    // 方块照常破坏；容器内容物走下方独立 container_drops 路径仍会掉落
                    // （vanilla：containers still drop their contents, but not themselves）。
                    log_net_hot("play Block Break drop SUPPRESSED by doTileDrops=false: "
                            "pos=(%d,%d,%d) state=%u (%s) -> NO block item entity spawned "
                            "(block is still broken; container contents still drop)",
                            entry.x, entry.y, entry.z, entry.restore_state,
                            inventory_material_name(static_cast<int>(entry.restore_state))
                                    .c_str());
                } else if (mc::net::play_break_drop_suppressed(entry.x, entry.y, entry.z)) {
                    log_net_hot("play Block Break drop SUPPRESSED by "
                            "BlockBreakEvent#setDropItems(false): pos=(%d,%d,%d) state=%u "
                            "(%s) -> NO item entity spawned (plugin requested no drops; "
                            "block is still broken)",
                            entry.x, entry.y, entry.z, entry.restore_state,
                            inventory_material_name(static_cast<int>(entry.restore_state))
                                    .c_str());
                    continue;
                } else {
                const int drop_state = static_cast<int>(entry.restore_state);
                const std::string drop_name = inventory_material_name(drop_state);
                // 第 31 轮：先走真实方块战利品表（数据包 + 模组 jar；/setblock destroy 同源）。
                // pairs==0 = 表真实求值为无掉落；pairs<0 = 无表/含不支持字段 → 回退旧路径。
                int tbl_ids[32];
                int tbl_counts[32];
                const int tbl_pairs =
                    inventory_block_drop_stacks(drop_state, entry.payload_entity_id,
                                                tbl_ids, tbl_counts, 32);
                if (tbl_pairs == 0) {
                    log_net_hot("play Block Break drop: pos=(%d,%d,%d) state=%u (%s) -> "
                            "block loot table evaluated to NO drops (explicit)",
                            entry.x, entry.y, entry.z, entry.restore_state,
                            drop_name.empty() ? "?" : drop_name.c_str());
                } else if (tbl_pairs > 0) {
                    int queued = 0;
                    int total = 0;
                    for (int pi = 0; pi < tbl_pairs; ++pi) {
                        if (tbl_ids[pi] <= 0 || tbl_counts[pi] <= 0) {
                            continue;
                        }
                        queue_itemdrop_spawn(entry.x, entry.y, entry.z, tbl_ids[pi],
                                             tbl_counts[pi]);
                        ++queued;
                        total += tbl_counts[pi];
                    }
                    log_net_hot("play Block Break drop CONFIRMED from block loot table: "
                            "pos=(%d,%d,%d) state=%u (%s) -> %d stack(s) / %d item(s) queued "
                            "(itemdrop sidecar; tick 线程统一生成 + Add Entity 广播)",
                            entry.x, entry.y, entry.z, entry.restore_state,
                            drop_name.empty() ? "?" : drop_name.c_str(), queued, total);
                } else {
                const int item_id = inventory_network_item_id_of_state(drop_state);
                if (item_id > 0) {
                    queue_itemdrop_spawn(entry.x, entry.y, entry.z, item_id,
                                         entry.drop_amount);
                    log_net_hot("play Block Break drop CONFIRMED (plugin event not cancelled "
                            "within confirm window): pos=(%d,%d,%d) state=%u (%s) -> "
                            "item entity SPAWN queued (itemId=%d count=%d; tick 线程统一 "
                            "生成 + Add Entity 广播)",
                            entry.x, entry.y, entry.z, entry.restore_state,
                            drop_name.empty() ? "?" : drop_name.c_str(), item_id,
                            entry.drop_amount);
                } else {
                    // 该 state 没有对应 item 形态（注册表/桥不可用）：不生成实体，
                    // 明确记录（绝不伪造 item id / 不静默丢物品）。
                    log_net_hot("play Block Break drop CONFIRMED: pos=(%d,%d,%d) state=%u "
                            "(%s) -> NO item registry id (itemId=%d) => no item entity "
                            "spawned (不伪造掉落物)",
                            entry.x, entry.y, entry.z, entry.restore_state,
                            drop_name.empty() ? "?" : drop_name.c_str(), item_id);
                }
                }
                }
                // task-193：容器内容物（hopper/dispenser/brewing 等）在破坏确认后同样
                // 生成掉落物实体；已取消（A-7 回滚）走不到这里 → 不会复制内容物。
                if (!entry.container_drops.empty()) {
                    const std::size_t queued = queue_container_drops(
                        entry.x, entry.y, entry.z, entry.container_drops);
                    log_net_hot("play Block Break container contents drop CONFIRMED: "
                            "pos=(%d,%d,%d) stacks=%zu queued=%zu -> item entity SPAWN "
                            "queued (itemdrop sidecar)",
                            entry.x, entry.y, entry.z, entry.container_drops.size(),
                            queued);
                }
            }
            // 其它 kind：窗口结束仍是已写入 state = 未取消，不收任何补偿。
            continue;
        }
        if (current != entry.restore_state) {
            continue;  // 被后续写入覆盖：旧观察记录不再适用，不发多余包
        }
        // current == restore_state：A-7 回滚已落地 = 插件取消了这次写入。
        const std::uint64_t recipients =
            broadcast_play_block_update(entry.x, entry.y, entry.z, entry.restore_state,
                                        entry.dimension);
        ++corrections;
        log_net_hot("play Block Update(0x%X) ROLLBACK CORRECTION pos=(%d,%d,%d) "
                "restored_state=%u (plugin cancelled; A-7 rollback wrote %u over the "
                "just-broadcast %u) -> %llu player(s)",
                static_cast<unsigned>(mc::net::kPlayClientboundBlockUpdate), entry.x,
                entry.y, entry.z, entry.restore_state, entry.restore_state,
                entry.written_state, static_cast<unsigned long long>(recipients));
        if (entry.kind == BlockWatchKind::break_drop) {
            // 审计 #4：取消的破块不发放掉落（此前"先入包"会把方块变成可复制物品）。
            log_net_hot("play Block Break drop CANCELLED: pos=(%d,%d,%d) state=%u "
                    "(plugin cancelled BlockBreakEvent; A-7 rolled the block back -> "
                    "NO drop granted, inventory unchanged)",
                    entry.x, entry.y, entry.z, entry.restore_state);
            continue;
        }
        if (entry.kind == BlockWatchKind::place_refund) {
            // 审计 #3 对称路径：插件取消了这次"放置"（EV_BLOCK2 被取消 -> 方块回滚），
            // 已扣的 1 个物品必须退还，否则"取消放块"等于凭空消耗。
            //
            // L-P2-04：sweep 可能在**另一条连接线程**里执行（谁先醒谁 sweep），所以
            // 背包路由必须用记录里的 payload_entity_id（= 放块那个玩家），不能依赖
            // 本线程的 thread_local，也不能广播给所有连接。
            const InventoryEntityScope refund_scope(entry.payload_entity_id);
            const int refunded = inventory_rollback_held_block(
                entry.payload_slot, static_cast<int>(entry.payload_state));
            log_net_hot("play Place REFUND: pos=(%d,%d,%d) state=%u slot=%d entity_id=%d "
                    "refunded=%d (plugin cancelled -> block rolled back; item returned)",
                    entry.x, entry.y, entry.z, entry.payload_state, entry.payload_slot,
                    entry.payload_entity_id, refunded);
            if (refunded > 0) {
                // 性能：退还的是已知单槽 -> 只发 0x6A 给该玩家自己，不发整包/不广播。
                (void)inventory_sync_slot_to_player(entry.payload_entity_id,
                                                    entry.payload_slot,
                                                    "place cancelled refund");
            }
        }
    }
    if (!keep.empty()) {
        std::lock_guard<std::mutex> guard(g_block_rollback_mutex);
        g_block_rollbacks.insert(g_block_rollbacks.end(), keep.begin(), keep.end());
    }
    return corrections;
}

// 玩家发言（Player Chat 0x3F 版）：发给全部在线玩家（含发送者自己 = vanilla 回显）。
std::uint64_t broadcast_play_player_chat(const std::uint8_t sender_uuid[16],
                                         const std::string& sender_name,
                                         const std::string& message,
                                         std::int64_t timestamp_ms, std::int64_t salt,
                                         const std::string& line) {
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    std::uint64_t sent = 0;
    for (const PlaySlotPtr& slot : slots) {
        sent += send_play_player_chat_to(slot, sender_uuid, sender_name, message,
                                         timestamp_ms, salt, line);
    }
    return sent;
}

// 只发给一个玩家（命令回执/私有系统消息用；vanilla 命令回执只给执行者）。
std::uint64_t send_play_system_chat_to(const PlaySlotPtr& slot, const std::string& text) {
    if (!slot) {
        return 0;
    }
    WriteBuffer frame;
    mc::net::append_play_system_chat(frame, text, false);
    return play_slot_send_frame(slot, frame) ? 1U : 0U;
}

// Direction.get3DDataValue()：0=DOWN 1=UP 2=NORTH 3=SOUTH 4=WEST 5=EAST → 单位法向。
void direction_normal(std::int32_t face, int& nx, int& ny, int& nz) noexcept {
    nx = 0;
    ny = 0;
    nz = 0;
    switch (face) {
        case 0: ny = -1; break;  // DOWN
        case 1: ny = 1; break;   // UP
        case 2: nz = -1; break;  // NORTH
        case 3: nz = 1; break;   // SOUTH
        case 4: nx = -1; break;  // WEST
        case 5: nx = 1; break;   // EAST
        default: break;
    }
}

// ---------------------------------------------------------------------------
//  P0（真实流量比对）：PLAY 首屏客户端状态包 —— Java 数据源 JNI upcall
//
//  故障现场（build/tmp/traffic/round1/2 实测）：Paper 发 1895/2139 包，我们只发
//  908/1206；**完全没发** declare_commands / abilities / health / experience /
//  difficulty / server_data / spawn_position / simulation_distance / ticking_* …
//  没有 `declare_commands(0x10)`，真实客户端<b>本地</b>就没有命令树 →
//  `/help`、`/gamemode`、Tab 补全在客户端侧就失效（比"服务端不执行"更根本）。
//
//  本段只做**数据源**（两个 C++→Java upcall），编码/发包在
//  send_play_client_state()（下面）+ play_state.cpp 的 append_play_* 里：
//    1) 命令树（declare_commands 0x10）：
//         com/mcchajian/rt/command/NetworkCommandTree.networkTree(I)Ljava/lang/String;
//       数据源 = Java 真实命令表（86 内置 + 插件 plugin.yml 命令，执行/补全同一张表）。
//       **权限裁剪**：入参 = 该连接的玩家 entity_id；Java 侧按该玩家权限
//       （Command#testPermissionSilent，与 SimpleCommandMap#dispatch 执行前同一判定）
//       剔除不可用节点 —— 等价 Paper Commands.fillUsableCommands→canUse；否则非 OP
//       的客户端 Tab/`/` 会列出 op/ban/stop/whitelist 等 OP 命令名（泄露）。
//    2) 玩家状态（set_health 0x66 / set_experience 0x65）：
//         com/mcchajian/rt/Bootstrap.networkPlayerStats(I)Ljava/lang/String;
//       数据源 = PlayerRegistry 里该连接的真实 McPlayer（血量/饥饿/饱和/经验）。
//
//  与既有 CommandBridge/PlayerRegistry JNI upcall 同一套模式：
//    · `JNI_GetCreatedJavaVMs` 运行期动态解析（不静态导入 jvm.dll）；
//    · 懒解析类/方法 + 缓存 global ref；JVM 未创建时**不置 init_tried**，允许重试；
//    · AttachCurrentThread（连接线程），用完 Detach；
//    · 绝不抛异常（JNI 异常 describe 一次后 clear），失败返回 false + why。
//  **失败策略**：JVM/Bootstrap 尚未就绪 → 本次不发并明确记日志；PlayRuntime 把
//  pending 置位，连接线程循环里按 1 s 冷却重试 —— 绝不伪造命令树或血量。
// ---------------------------------------------------------------------------
struct ClientStateJni {
    std::mutex init_mutex;
    // 命中快路径：acquire/release 原子读（每连接 1 次，不热）。
    std::atomic<bool> tree_available{false};
    std::atomic<bool> stats_available{false};
    bool tree_tried = false;          // 类/方法解析已尝试（失败不再重试）
    bool stats_tried = false;
    bool vm_missing_logged = false;
    JavaVM* vm = nullptr;
    jclass tree_cls = nullptr;        // global ref: com.mcchajian.rt.command.NetworkCommandTree
    jmethodID tree_method = nullptr;  // networkTree(I)Ljava/lang/String;（按 sender 权限裁剪）
    jmethodID permission_level_method = nullptr; // networkPermissionLevel(I)I
    jclass bootstrap_cls = nullptr;   // global ref: com.mcchajian.rt.Bootstrap
    jmethodID stats_method = nullptr; // networkPlayerStats(I)Ljava/lang/String;
    std::string tree_unavailable_reason;
    std::string stats_unavailable_reason;
    std::uint64_t tree_calls = 0;
    std::uint64_t tree_failures = 0;
    std::uint64_t stats_calls = 0;
    std::uint64_t stats_failures = 0;
    // fix-ignored-recv：Bootstrap.networkPlayerUseItem / networkPlayerRespawn
    // 两个"收包 → Java 真实状态变更"入口（懒解析，独立于 stats 的失败标志：
    // 老 Java 版缺少这两个方法时，stats 路径照常可用，只明确记录缺失）。
    std::atomic<bool> actions_available{false};
    bool actions_tried = false;
    std::string actions_unavailable_reason;
    jmethodID use_item_method = nullptr;   // networkPlayerUseItem(I)Ljava/lang/String;
    jmethodID respawn_method = nullptr;    // networkPlayerRespawn(IDDDFF)Ljava/lang/String;
    std::uint64_t actions_calls = 0;
    std::uint64_t actions_failures = 0;
};

ClientStateJni& client_state_jni() {
    static ClientStateJni state;
    return state;
}

/** Attach 当前连接线程（若需要）。成功返回 env 并写 attached。 */
JNIEnv* client_state_attach(ClientStateJni& jni, bool& attached) {
    attached = false;
    if (jni.vm == nullptr) {
        return nullptr;
    }
    JNIEnv* env = nullptr;
    const jint rc = jni.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8);
    if (rc == JNI_OK && env != nullptr) {
        return env;
    }
    if (rc != JNI_EDETACHED) {
        return nullptr;
    }
    if (jni.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
        env == nullptr) {
        return nullptr;
    }
    attached = true;
    return env;
}

void client_state_detach(ClientStateJni& jni, bool attached) {
    if (attached && jni.vm != nullptr) {
        (void)jni.vm->DetachCurrentThread();
    }
}

/** JNI 异常：describe 一次 + clear（绝不带着挂起的异常继续调 JNI）。 */
void client_state_note_exception(JNIEnv* env, const char* what) {
    if (env == nullptr || env->ExceptionCheck() != JNI_TRUE) {
        return;
    }
    log_net("client state bridge: Java exception in %s -> describe + clear", what);
    env->ExceptionDescribe();
    env->ExceptionClear();
}

/** 解析 JavaVM（每次调用都查；JVM 未创建时返回 nullptr 且**不缓存失败**）。 */
bool client_state_vm_ensure(ClientStateJni& jni) {
    if (jni.vm != nullptr) {
        return true;
    }
    const JniGetCreatedJavaVmsFn get_created_vms = resolve_get_created_java_vms();
    JavaVM* vm = nullptr;
    jsize vm_count = 0;
    if (get_created_vms == nullptr ||
        get_created_vms(&vm, 1, &vm_count) != JNI_OK || vm_count < 1 ||
        vm == nullptr) {
        if (!jni.vm_missing_logged) {
            jni.vm_missing_logged = true;
            log_net("client state bridge: JVM not created yet (declare_commands / "
                    "health / experience are NOT sent until it is; will retry)");
        }
        return false;
    }
    std::lock_guard<std::mutex> guard(jni.init_mutex);
    if (jni.vm == nullptr) {
        jni.vm = vm;
    }
    return true;
}

/** 解析 NetworkCommandTree 类 + networkTree(I) 方法（成功缓存 global ref）。 */
bool client_state_tree_ensure(std::string& why) {
    ClientStateJni& jni = client_state_jni();
    if (jni.tree_available.load(std::memory_order_acquire)) {
        return true;
    }
    if (!client_state_vm_ensure(jni)) {
        why = "JVM 尚未创建（JNI_GetCreatedJavaVMs 无 VM）";
        return false;
    }
    std::lock_guard<std::mutex> guard(jni.init_mutex);
    if (jni.tree_available.load(std::memory_order_acquire)) {
        return true;
    }
    if (jni.tree_tried) {
        why = jni.tree_unavailable_reason;
        return false;
    }
    jni.tree_tried = true;
    bool attached = false;
    JNIEnv* env = client_state_attach(jni, attached);
    if (env == nullptr) {
        why = "AttachCurrentThread 失败（JNI 通道不可用）";
        jni.tree_unavailable_reason = why;
        return false;
    }
    jclass local = env->FindClass("com/mcchajian/rt/command/NetworkCommandTree");
    if (local == nullptr) {
        client_state_note_exception(env, "FindClass(NetworkCommandTree)");
        why = "类 com.mcchajian.rt.command.NetworkCommandTree 不在 classpath 上"
              "（FindClass 失败：Java 侧命令树导出类缺失）";
        jni.tree_unavailable_reason = why;
        log_net("client state bridge: class NetworkCommandTree NOT found -> "
                "declare_commands(0x10) cannot be sent (no fabricated tree)");
        client_state_detach(jni, attached);
        return false;
    }
    jni.tree_cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (jni.tree_cls == nullptr) {
        client_state_note_exception(env, "NewGlobalRef(NetworkCommandTree)");
        why = "NewGlobalRef(NetworkCommandTree) 失败";
        jni.tree_unavailable_reason = why;
        client_state_detach(jni, attached);
        return false;
    }
    // 描述符：javap -s -p -classpath java/rt/build/classes \
    //   com.mcchajian.rt.command.NetworkCommandTree
    //   → public static java.lang.String networkTree(int);
    //     descriptor (I)Ljava/lang/String;（I = 该连接的玩家 entity_id）
    jni.tree_method = env->GetStaticMethodID(jni.tree_cls, "networkTree",
                                             "(I)Ljava/lang/String;");
    if (jni.tree_method == nullptr) {
        client_state_note_exception(env, "GetStaticMethodID(NetworkCommandTree.networkTree)");
        why = "方法 NetworkCommandTree.networkTree(I)Ljava/lang/String; 不存在";
        jni.tree_unavailable_reason = why;
        log_net("client state bridge: NetworkCommandTree.networkTree(I) NOT found -> "
                "declare_commands(0x10) cannot be sent");
        client_state_detach(jni, attached);
        return false;
    }
    jni.permission_level_method = env->GetStaticMethodID(jni.tree_cls, "networkPermissionLevel", "(I)I");
    if (jni.permission_level_method == nullptr) {
        client_state_note_exception(env, "GetStaticMethodID(NetworkCommandTree.networkPermissionLevel)");
    }
    jni.tree_available.store(true, std::memory_order_release);
    jni.tree_unavailable_reason.clear();
    log_net("client state bridge: NetworkCommandTree ready (declare_commands data source)");
    client_state_detach(jni, attached);
    return true;
}

/** 解析 Bootstrap 类 + networkPlayerStats(I) 方法（成功缓存 global ref）。 */
bool client_state_stats_ensure(std::string& why) {
    ClientStateJni& jni = client_state_jni();
    if (jni.stats_available.load(std::memory_order_acquire)) {
        return true;
    }
    if (!client_state_vm_ensure(jni)) {
        why = "JVM 尚未创建（JNI_GetCreatedJavaVMs 无 VM）";
        return false;
    }
    std::lock_guard<std::mutex> guard(jni.init_mutex);
    if (jni.stats_available.load(std::memory_order_acquire)) {
        return true;
    }
    if (jni.stats_tried) {
        why = jni.stats_unavailable_reason;
        return false;
    }
    jni.stats_tried = true;
    bool attached = false;
    JNIEnv* env = client_state_attach(jni, attached);
    if (env == nullptr) {
        why = "AttachCurrentThread 失败（JNI 通道不可用）";
        jni.stats_unavailable_reason = why;
        return false;
    }
    jclass local = env->FindClass("com/mcchajian/rt/Bootstrap");
    if (local == nullptr) {
        client_state_note_exception(env, "FindClass(Bootstrap)");
        why = "类 com.mcchajian.rt.Bootstrap 不在 classpath 上";
        jni.stats_unavailable_reason = why;
        log_net("client state bridge: class Bootstrap NOT found -> set_health/set_experience "
                "cannot be sent");
        client_state_detach(jni, attached);
        return false;
    }
    jni.bootstrap_cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (jni.bootstrap_cls == nullptr) {
        client_state_note_exception(env, "NewGlobalRef(Bootstrap)");
        why = "NewGlobalRef(Bootstrap) 失败";
        jni.stats_unavailable_reason = why;
        client_state_detach(jni, attached);
        return false;
    }
    // 描述符：javap -s -p -classpath java/rt/build/classes com.mcchajian.rt.Bootstrap
    //   → public static java.lang.String networkPlayerStats(int);
    //     descriptor (I)Ljava/lang/String;
    jni.stats_method = env->GetStaticMethodID(jni.bootstrap_cls, "networkPlayerStats",
                                              "(I)Ljava/lang/String;");
    if (jni.stats_method == nullptr) {
        client_state_note_exception(env,
                                    "GetStaticMethodID(Bootstrap.networkPlayerStats)");
        why = "方法 Bootstrap.networkPlayerStats(I)Ljava/lang/String; 不存在";
        jni.stats_unavailable_reason = why;
        log_net("client state bridge: Bootstrap.networkPlayerStats(I) NOT found -> "
                "set_health/set_experience cannot be sent");
        client_state_detach(jni, attached);
        return false;
    }
    jni.stats_available.store(true, std::memory_order_release);
    jni.stats_unavailable_reason.clear();
    log_net("client state bridge: Bootstrap.networkPlayerStats ready "
            "(set_health/set_experience data source)");
    client_state_detach(jni, attached);
    return true;
}

/**
 * 取该玩家能用的真实命令树文本（失败返回 false + why，不伪造）。
 *
 * <p>entity_id 传给 Java 侧 `networkTree(I)`：Java 按该玩家权限裁剪节点
 * （与 Paper Commands.fillUsableCommands→canUse 等价、与执行层同一张权限表），
 * 因此非 OP 的树里不会出现 op/ban/stop/whitelist 这类 OP 命令名。
 * 玩家尚未注册成 McPlayer 时 Java 返回 null → 这里返回 false，由连接线程按 1 s
 * 冷却重试（**不回退成全量树**，否则就是权限泄露）。
 */
bool play_command_tree_via_bridge(std::int32_t entity_id, std::string& out_text,
                                  int& permission_level, std::string& why) {
    out_text.clear();
    permission_level = -1;
    if (!client_state_tree_ensure(why)) {
        return false;
    }
    ClientStateJni& jni = client_state_jni();
    bool attached = false;
    JNIEnv* env = client_state_attach(jni, attached);
    if (env == nullptr) {
        ++jni.tree_failures;
        why = "JNI AttachCurrentThread 失败（命令树未取到）";
        return false;
    }
    ++jni.tree_calls;
    jstring result = static_cast<jstring>(env->CallStaticObjectMethod(
        jni.tree_cls, jni.tree_method, static_cast<jint>(entity_id)));
    bool ok = false;
    if (env->ExceptionCheck() == JNI_TRUE) {
        client_state_note_exception(env, "NetworkCommandTree.networkTree");
        why = "Java NetworkCommandTree.networkTree(I) 抛异常（命令树未取到）";
    } else if (result == nullptr) {
        why = "NetworkCommandTree.networkTree(I) 返回 null（命令表未就绪 / 玩家尚未注册）";
    } else {
        out_text = chat_read_string(env, result);
        ok = !out_text.empty();
        if (!ok) {
            why = "NetworkCommandTree.networkTree 返回空文本";
        } else if (jni.permission_level_method != nullptr) {
            const jint level = env->CallStaticIntMethod(
                jni.tree_cls, jni.permission_level_method, static_cast<jint>(entity_id));
            if (env->ExceptionCheck() == JNI_TRUE) {
                client_state_note_exception(env, "NetworkCommandTree.networkPermissionLevel");
            } else if (level >= 0 && level <= 4) {
                permission_level = level;
            }
        }
    }
    if (result != nullptr) {
        env->DeleteLocalRef(result);
    }
    if (!ok) {
        ++jni.tree_failures;
    }
    client_state_detach(jni, attached);
    return ok;
}

/** 取真实玩家状态串（"health|food|sat|progress|level|total"）。 */
bool play_player_stats_via_bridge(std::int32_t entity_id, std::string& out_text,
                                  std::string& why) {
    out_text.clear();
    if (!client_state_stats_ensure(why)) {
        return false;
    }
    ClientStateJni& jni = client_state_jni();
    bool attached = false;
    JNIEnv* env = client_state_attach(jni, attached);
    if (env == nullptr) {
        ++jni.stats_failures;
        why = "JNI AttachCurrentThread 失败（玩家状态未取到）";
        return false;
    }
    ++jni.stats_calls;
    jstring result = static_cast<jstring>(env->CallStaticObjectMethod(
        jni.bootstrap_cls, jni.stats_method, static_cast<jint>(entity_id)));
    bool ok = false;
    if (env->ExceptionCheck() == JNI_TRUE) {
        client_state_note_exception(env, "Bootstrap.networkPlayerStats");
        why = "Java Bootstrap.networkPlayerStats 抛异常";
    } else if (result == nullptr) {
        why = "该 entityId 的玩家尚未在 PlayerRegistry 注册（或状态非有限值）";
    } else {
        out_text = chat_read_string(env, result);
        env->DeleteLocalRef(result);
        ok = !out_text.empty();
        if (!ok) {
            why = "networkPlayerStats 返回空串";
        }
    }
    if (result != nullptr && !ok) {
        env->DeleteLocalRef(result);
    }
    if (!ok) {
        ++jni.stats_failures;
    }
    client_state_detach(jni, attached);
    return ok;
}

// ---------------------------------------------------------------------------
//  fix-ignored-recv：0x40 use_item / 0x0B client_command 的 Java 状态入口
//
//  为什么需要 JNI：物品行为（吃的 nutrition/saturation、重生后的饥饿值/血量）
//  的真实数据在 Java 侧（ItemComponentDefaults 的 food 组件 + McPlayer 状态），
//  native 不复制这套数据模型（也不伪造）。这两个方法只做**真实状态变更**并回
//  状态串；方法缺失/JVM 未就绪时明确记录（各包走"明确拒绝"路径，不静默）。
// ---------------------------------------------------------------------------
bool client_state_actions_ensure(std::string& why) {
    ClientStateJni& jni = client_state_jni();
    if (jni.actions_available.load(std::memory_order_acquire)) {
        return true;
    }
    std::string stats_why;
    if (!client_state_stats_ensure(stats_why)) {
        why = stats_why;  // Bootstrap 类本身不可用（同一数据源）
        return false;
    }
    std::lock_guard<std::mutex> guard(jni.init_mutex);
    if (jni.actions_available.load(std::memory_order_acquire)) {
        return true;
    }
    if (jni.actions_tried) {
        why = jni.actions_unavailable_reason;
        return false;
    }
    jni.actions_tried = true;
    bool attached = false;
    JNIEnv* env = client_state_attach(jni, attached);
    if (env == nullptr) {
        why = "AttachCurrentThread 失败（JNI 通道不可用）";
        jni.actions_unavailable_reason = why;
        return false;
    }
    // 描述符（javap -s -classpath java/rt/build/classes com.mcchajian.rt.Bootstrap）：
    //   public static java.lang.String networkPlayerUseItem(int);
    //     → (I)Ljava/lang/String;
    //   public static java.lang.String networkPlayerRespawn(int,double,double,double,float,float);
    //     → (IDDDFF)Ljava/lang/String;
    jni.use_item_method = env->GetStaticMethodID(
        jni.bootstrap_cls, "networkPlayerUseItem", "(I)Ljava/lang/String;");
    if (jni.use_item_method == nullptr) {
        client_state_note_exception(env, "GetStaticMethodID(Bootstrap.networkPlayerUseItem)");
    }
    jni.respawn_method = env->GetStaticMethodID(
        jni.bootstrap_cls, "networkPlayerRespawn", "(IDDDFF)Ljava/lang/String;");
    if (jni.respawn_method == nullptr) {
        client_state_note_exception(env, "GetStaticMethodID(Bootstrap.networkPlayerRespawn)");
    }
    if (jni.use_item_method == nullptr || jni.respawn_method == nullptr) {
        why = "Bootstrap.networkPlayerUseItem/networkPlayerRespawn 不存在"
              "（Java 侧未编译新版本）：0x40/0x0B 走明确拒绝路径";
        jni.actions_unavailable_reason = why;
        log_net("client state bridge: Bootstrap action methods NOT found -> "
                "use_item(0x40)/client_command(0x0B) will reject explicitly "
                "(no state change, no silent ignore)");
        client_state_detach(jni, attached);
        return false;
    }
    jni.actions_available.store(true, std::memory_order_release);
    jni.actions_unavailable_reason.clear();
    log_net("client state bridge: Bootstrap.networkPlayerUseItem / "
            "networkPlayerRespawn ready (0x40/0x0B Java state source)");
    client_state_detach(jni, attached);
    return true;
}

/** 调 Bootstrap.networkPlayerUseItem(I) → 结果串（异常/缺失返回 false + why）。 */
bool play_use_item_via_bridge(std::int32_t entity_id, std::string& out_text,
                              std::string& why) {
    out_text.clear();
    if (!client_state_actions_ensure(why)) {
        return false;
    }
    ClientStateJni& jni = client_state_jni();
    if (jni.use_item_method == nullptr) {
        why = "Bootstrap.networkPlayerUseItem 方法未解析";
        return false;
    }
    bool attached = false;
    JNIEnv* env = client_state_attach(jni, attached);
    if (env == nullptr) {
        ++jni.actions_failures;
        why = "JNI AttachCurrentThread 失败（use_item 未处理）";
        return false;
    }
    ++jni.actions_calls;
    jstring result = static_cast<jstring>(env->CallStaticObjectMethod(
        jni.bootstrap_cls, jni.use_item_method, static_cast<jint>(entity_id)));
    bool ok = false;
    if (env->ExceptionCheck() == JNI_TRUE) {
        client_state_note_exception(env, "Bootstrap.networkPlayerUseItem");
        why = "Java Bootstrap.networkPlayerUseItem 抛异常";
    } else if (result == nullptr) {
        why = "Bootstrap.networkPlayerUseItem 返回 null（异常路径）";
    } else {
        out_text = chat_read_string(env, result);
        env->DeleteLocalRef(result);
        ok = !out_text.empty();
        if (!ok) {
            why = "networkPlayerUseItem 返回空串";
        }
    }
    if (result != nullptr && !ok) {
        env->DeleteLocalRef(result);
    }
    if (!ok) {
        ++jni.actions_failures;
    }
    client_state_detach(jni, attached);
    return ok;
}

/** 调 Bootstrap.networkPlayerRespawn(I,DDD,FF) → "RESPAWN_OK:<stats>"。 */
bool play_respawn_via_bridge(std::int32_t entity_id, double x, double y, double z,
                             float yaw, float pitch, std::string& out_text,
                             std::string& why) {
    out_text.clear();
    if (!client_state_actions_ensure(why)) {
        return false;
    }
    ClientStateJni& jni = client_state_jni();
    if (jni.respawn_method == nullptr) {
        why = "Bootstrap.networkPlayerRespawn 方法未解析";
        return false;
    }
    bool attached = false;
    JNIEnv* env = client_state_attach(jni, attached);
    if (env == nullptr) {
        ++jni.actions_failures;
        why = "JNI AttachCurrentThread 失败（respawn 未处理）";
        return false;
    }
    ++jni.actions_calls;
    jstring result = static_cast<jstring>(env->CallStaticObjectMethod(
        jni.bootstrap_cls, jni.respawn_method, static_cast<jint>(entity_id),
        static_cast<jdouble>(x), static_cast<jdouble>(y), static_cast<jdouble>(z),
        static_cast<jfloat>(yaw), static_cast<jfloat>(pitch)));
    bool ok = false;
    if (env->ExceptionCheck() == JNI_TRUE) {
        client_state_note_exception(env, "Bootstrap.networkPlayerRespawn");
        why = "Java Bootstrap.networkPlayerRespawn 抛异常";
    } else if (result == nullptr) {
        why = "玩家未在 PlayerRegistry 注册（或状态非有限值）→ 只重置 native 实体池";
    } else {
        out_text = chat_read_string(env, result);
        env->DeleteLocalRef(result);
        ok = !out_text.empty();
        if (!ok) {
            why = "networkPlayerRespawn 返回空串";
        }
    }
    if (result != nullptr && !ok) {
        env->DeleteLocalRef(result);
    }
    if (!ok) {
        ++jni.actions_failures;
    }
    client_state_detach(jni, attached);
    return ok;
}

// 玩家状态串解析：6 段十进制（float/float/int 由 strtod/strtol 读，严格校验）。
struct PlayPlayerState {
    float health = 20.0F;
    std::int32_t food = 20;
    float saturation = 5.0F;
    float experience_progress = 0.0F;
    std::int32_t experience_level = 0;
    std::int32_t total_experience = 0;
};

bool parse_player_state_text(const std::string& text, PlayPlayerState& out,
                             std::string& why) {
    std::string fields[6];
    std::size_t start = 0;
    for (std::size_t i = 0; i < 6; ++i) {
        const std::size_t sep = text.find('|', start);
        if (i < 5) {
            if (sep == std::string::npos) {
                why = "player stats: expected 6 '|'-separated fields, got fewer";
                return false;
            }
            fields[i] = text.substr(start, sep - start);
            start = sep + 1;
        } else {
            if (sep != std::string::npos) {
                why = "player stats: expected 6 fields, got more";
                return false;
            }
            fields[i] = text.substr(start);
        }
    }
    auto parse_double = [](const std::string& value, double& out_value) {
        if (value.empty()) {
            return false;
        }
        char* end = nullptr;
        const double parsed = std::strtod(value.c_str(), &end);
        if (end == nullptr || *end != '\0' || !std::isfinite(parsed)) {
            return false;
        }
        out_value = parsed;
        return true;
    };
    double health = 0.0;
    double saturation = 0.0;
    double progress = 0.0;
    if (!parse_double(fields[0], health) || !parse_double(fields[2], saturation) ||
        !parse_double(fields[3], progress)) {
        why = "player stats: invalid numeric field";
        return false;
    }
    std::int32_t food = 0;
    std::int32_t level = 0;
    std::int32_t total = 0;
    const auto parse_int = [](const std::string& value, std::int32_t& out_value) {
        if (value.empty()) {
            return false;
        }
        char* end = nullptr;
        const long long parsed = std::strtoll(value.c_str(), &end, 10);
        if (end == nullptr || *end != '\0' || parsed < -2147483648LL ||
            parsed > 2147483647LL) {
            return false;
        }
        out_value = static_cast<std::int32_t>(parsed);
        return true;
    };
    if (!parse_int(fields[1], food) || !parse_int(fields[4], level) ||
        !parse_int(fields[5], total)) {
        why = "player stats: invalid integer field";
        return false;
    }
    out.health = static_cast<float>(health);
    out.food = food;
    out.saturation = static_cast<float>(saturation);
    out.experience_progress = static_cast<float>(progress);
    out.experience_level = level;
    out.total_experience = total;
    return true;
}

// ---------------------------------------------------------------------------
//  P0（受伤血量同步）：把上一 tick 真实伤害的"待确认"血量推给受害者客户端。
//
//  调用时机：Acceptor::tick_world 的**最前面**（在 combat_net_tick 之前）。这样
//  上一 tick 结算的伤害已经过 jvm.tick 的 EntityDamageEvent 派发（含插件取消回滚），
//  这里读到的实体池血量才是最终值；被回滚的伤害不会把过期血量推给客户端。
//
//  发送内容（Paper ServerPlayer#hurtServer 末尾 + 血量元数据同步等价）：
//    0x66 Set Health       health / food / saturation（数据源 = Java 真实 McPlayer，
//                          与 join/respawn/eat 同一条 networkPlayerStats 串）；
//    0x61 Set Entity Data  key=9 health（同一 health 值，Hat 层 127 与 join 相同）。
//  接收者：**只有受害者本人**（Paper 是 this.connection.send，不广播）。
//  无待同步项时：一次 empty() 判断即返回，零输出、零发包。
// ---------------------------------------------------------------------------
void flush_combat_health_sync() {
    std::unordered_map<std::int32_t, PendingCombatHealthSync>& pending =
        combat_pending_health_sync();
    if (pending.empty()) {
        return;  // 无真实伤害：零成本、零输出
    }
    for (auto it = pending.begin(); it != pending.end();) {
        const std::int32_t entity_id = it->first;
        const float settled_health = it->second.settled_health;
        it = pending.erase(it);
        const PlaySlotPtr victim = play_slot_by_entity(entity_id);
        const int pool_slot = host_player_slot(entity_id);
        if (!victim || pool_slot < 0) {
            log_net_hot("play health sync (after damage) entity_id=%d NOT sent: "
                        "victim offline or entity-pool slot unbound",
                        entity_id);
            continue;
        }
        const double health_now = mc_entity_health(pool_slot);
        // 结算后血量又被改写（插件取消 EntityDamageEvent → combatRestoreHealth 回滚）：
        // 不把已过期的结算值推给客户端（否则客户端血量会与服务端长期不一致）。
        if (!(std::fabs(health_now - static_cast<double>(settled_health)) <= 1.0e-4)) {
            log_net_hot("play health sync (after damage) entity_id=%d SKIPPED: "
                        "settled health %.3f rolled back to %.3f (cancelled damage; "
                        "no stale Set Health sent)",
                        entity_id, static_cast<double>(settled_health), health_now);
            continue;
        }
        // 血量/饥饿值/饱和度来自 Java 真实 McPlayer（与 join/respawn/eat 同一数据源）。
        std::string stats_text;
        std::string stats_why;
        PlayPlayerState stats;
        if (!play_player_stats_via_bridge(entity_id, stats_text, stats_why) ||
            !parse_player_state_text(stats_text, stats, stats_why)) {
            log_net_hot("play health sync (after damage) entity_id=%d NOT sent: "
                        "Java player stats unavailable: %s",
                        entity_id, stats_why.c_str());
            continue;
        }
        mc::net::WriteBuffer frame;
        frame.reserve(64);
        mc::net::append_play_set_health(frame, stats.health, stats.food, stats.saturation);
        mc::net::append_play_set_entity_data_player(frame, entity_id, stats.health);
        const bool sent = play_slot_send_frame(victim, frame);
        log_net_hot("play health sync (after damage) entity_id=%d health=%.2f food=%d "
                    "sat=%.2f -> Set Health(0x%X) + Set Entity Data(0x%X) %s "
                    "(only the victim; Paper ServerPlayer#hurtServer)",
                    entity_id, static_cast<double>(stats.health), stats.food,
                    static_cast<double>(stats.saturation),
                    static_cast<unsigned>(mc::net::kPlayClientboundSetHealth),
                    static_cast<unsigned>(mc::net::kPlayClientboundSetEntityData),
                    sent ? "sent" : "FAILED (slot closed)");
    }
}

// ---------------------------------------------------------------------------
//  P0：首屏客户端状态包发送（declare_commands + 6 类状态包）
//
//  发什么（真实流量比对里 Paper 发了、我们完全没发的项）：
//    0x0A Change Difficulty       VarInt(0..3) + bool(locked)
//    0x3E Player Abilities        i8(flags) + f32(flyingSpeed) + f32(walkingSpeed)
//    0x54 Server Data             Component NBT(MOTD) + option<ByteArray>(无图标)
//    0x5F Set Default Spawn Pos   string(dimension) + i64(packed BlockPos) + f32 yaw/pitch
//    0x6D Set Simulation Distance VarInt(distance)
//    0x7D Ticking State           f32(tick_rate) + bool(is_frozen)
//    0x7E Ticking Step            VarInt(tick_steps)
//    0x66 Set Health              f32(health) + VarInt(food) + f32(saturation)
//    0x65 Set Experience          f32(progress) + VarInt(level) + VarInt(totalExp)
//    0x10 Declare Commands        命令树（真实 Java 命令表，见上段 JNI 数据源）
//
//  **数据源（全部来自真实状态，不编造）**：
//   · difficulty ← live world state (initially server.properties, default easy).
//   · abilities ← 会话游戏模式 session.gamemode（Join Game 的同一值，
//     `MCCHAJIAN_GAMEMODE` 可覆盖）：creative=invulnerable|canFly|instabuild、
//     spectator=invulnerable|flying|canFly、survival/adventure=0。
//   · server_data ← 宿主 StatusConfig.description（server.properties 的 motd）。
//   · spawn_position ← 会话出生点 session.spawn_x/y/z（= Join Game/同步位置同一值）。
//   · simulation_distance ← session.simulation_distance。
//   · ticking_state ← 宿主 tick 固定 20 TPS（main.cpp 的 50ms tick 间隔）。
//   · health / experience ← PlayerRegistry 的**真实 McPlayer**（JNI，见上段）。
//   · declare_commands ← Java 真实命令表（JNI，见上段）。
//
//  **失败/就绪策略**：前 7 个包不依赖 JVM，首屏必发（发送失败 = 连接错误，返回
//  false）。命令树/血量经验依赖 JVM：JVM（或 Bootstrap）未就绪时**不发并明确记
//  日志**，pending 置位后由连接线程每 1 s 重试，直到成功或连接断开 —— 绝不伪造
//  命令树/血量；也绝不因为一个数据源慢就断开连接（KeepAlive/区块照常）。
// ---------------------------------------------------------------------------

// 覆盖世界维度名（与 Join Game 的 dimension 列表一致：本运行时只有 overworld）。
constexpr const char* kPlayOverworldDimensionName = "minecraft:overworld";

// 状态包发送阶段：stateless = 不依赖 JVM 的包（首屏一次）；
// data = 需要 Java 数据源的包（命令树/血量/经验；JVM 慢时延后重试）。
enum class PlayClientStatePhase { stateless, data };

// 首屏客户端状态包的 pending 标记（挂在 PlayRuntime 上，连接线程局部）。
struct PlayClientStatePending {
    PlayDifficultyState initial_difficulty;
    bool command_tree_sent = false;   // declare_commands(0x10) 已发出
    bool player_stats_sent = false;   // set_health(0x66) + set_experience(0x65) 已发出
    std::chrono::steady_clock::time_point next_retry{};
    std::uint64_t retries = 0;        // 重试轮次（日志限流用）
};

// 会话游戏模式 → vanilla Abilities 语义的 (flags, flyingSpeed, walkingSpeed)。
void play_abilities_for_gamemode(std::int32_t gamemode, std::uint8_t& flags,
                                 float& flying_speed, float& walking_speed) noexcept {
    flags = 0;
    switch (gamemode) {
        case 1:  // creative：无敌 + 可飞 + 瞬间建造
            flags = mc::net::kPlayAbilitiesInvulnerable | mc::net::kPlayAbilitiesCanFly |
                    mc::net::kPlayAbilitiesInstabuild;
            break;
        case 3:  // spectator：无敌 + 可飞 + 正在飞
            flags = mc::net::kPlayAbilitiesInvulnerable | mc::net::kPlayAbilitiesFlying |
                    mc::net::kPlayAbilitiesCanFly;
            break;
        default:  // survival / adventure：无特殊能力
            break;
    }
    flying_speed = mc::net::kPlayAbilitiesDefaultFlyingSpeed;
    walking_speed = mc::net::kPlayAbilitiesDefaultWalkingSpeed;
}

// 世界坐标 → BlockPos（floor；与 ChunkPos/BlockPos 语义一致）。
int play_block_coord(double value) noexcept {
    if (!(value > -2147483648.0 && value < 2147483647.0)) {
        return 0;
    }
    return static_cast<int>(std::floor(value));
}

/**
 * 命令树文本的顶层命令数（index 0 = root 节点的第 4 列 children；{@code -} = 0）。
 *
 * <p>只用于日志证据（"权限裁剪后的树有多少条命令"）；线缆格式的解析/校验在
 * {@code append_play_declare_commands}（严格解析，全成功才写 out）。
 */
std::size_t play_command_tree_root_children(const std::string& text) noexcept {
    const std::size_t header_end = text.find('\n');
    if (header_end == std::string::npos) {
        return 0;
    }
    const std::size_t line_end = text.find('\n', header_end + 1);
    const std::size_t stop = (line_end == std::string::npos) ? text.size() : line_end;
    std::size_t field = 0;
    std::size_t field_start = header_end + 1;
    for (std::size_t i = header_end + 1; i <= stop; ++i) {
        if (i != stop && text[i] != '\t') {
            continue;
        }
        if (field == 3) {  // children 列
            if (i <= field_start || (i - field_start == 1 && text[field_start] == '-')) {
                return 0;
            }
            std::size_t count = 1;
            for (std::size_t k = field_start; k < i; ++k) {
                if (text[k] == ',') {
                    ++count;
                }
            }
            return count;
        }
        ++field;
        field_start = i + 1;
    }
    return 0;
}

// 发一批客户端状态包（每个包 encode→立即 send；全部成功返回 true）。
//
// initial=true 的调用发生在 PLAY 首屏（不依赖 JVM 的包只在这里发一次）；
// 重试路径（initial=false）只补 JNI 依赖的包。**发送失败返回 false**（连接错误，
// 调用方断开）；数据源暂不可用**不是**发送失败（返回 true + pending 保留）。
bool send_play_client_state(socket_type client, std::uint64_t conn_index, NetCodec* codec,
                            const mc::net::PlaySession& session, const std::string& motd,
                            PlayClientStatePhase phase, bool initial,
                            PlayClientStatePending& pending, std::string& err) {
    (void)initial;  // 参数保留（首屏/重试语义由调用点的 phase 区分）；避免 C4100 警告。
    mc::net::WriteBuffer frame;
    frame.reserve(4096);
    auto emit = [&](const char* what) -> bool {
        if (!send_codec_frame(client, codec, frame.data(), frame.size())) {
            err = std::string("play: send ") + what + " failed";
            return false;
        }
        frame.clear();
        return true;
    };

    if (phase == PlayClientStatePhase::stateless) {
        // 1) Change Difficulty(0x0A) uses the live world difficulty and lock.
        const PlayDifficultyState difficulty = play_difficulty_state();
        pending.initial_difficulty = difficulty;
        append_play_change_difficulty(frame, difficulty.difficulty, difficulty.locked);
        if (!emit("Change Difficulty")) {
            return false;
        }
        log_net("play conn=%llu Change Difficulty(0x%X) difficulty=%d locked=%d "
                "(world state)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayClientboundChangeDifficulty),
                static_cast<int>(difficulty.difficulty), difficulty.locked ? 1 : 0);

        // 2) Player Abilities(0x3E)
        std::uint8_t ability_flags = 0;
        float flying_speed = 0.0F;
        float walking_speed = 0.0F;
        play_abilities_for_gamemode(session.gamemode, ability_flags, flying_speed,
                                    walking_speed);
        mc::net::append_play_player_abilities(frame, ability_flags, flying_speed, walking_speed);
        if (!emit("Player Abilities")) {
            return false;
        }
        log_net("play conn=%llu Player Abilities(0x%X) flags=0x%02X gamemode=%d "
                "flying_speed=%.3f walking_speed=%.3f",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayClientboundPlayerAbilities),
                static_cast<unsigned>(ability_flags), session.gamemode,
                static_cast<double>(flying_speed), static_cast<double>(walking_speed));

        // 3) Server Data(0x54)：MOTD（server.properties）+ 无图标（无图标数据源）
        mc::net::append_play_server_data(frame, motd, nullptr, 0);
        if (!emit("Server Data")) {
            return false;
        }
        log_net("play conn=%llu Server Data(0x%X) motd=\"%s\" icon=none",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayClientboundServerData), motd.c_str());

        // 4) Set Default Spawn Position(0x5F)
        mc::net::append_play_set_default_spawn_position(
            frame, kPlayOverworldDimensionName, play_block_coord(session.spawn_x),
            play_block_coord(session.spawn_y), play_block_coord(session.spawn_z),
            session.spawn_yaw, session.spawn_pitch);
        if (!emit("Set Default Spawn Position")) {
            return false;
        }
        log_net("play conn=%llu Set Default Spawn Position(0x%X) dim=%s pos=(%d,%d,%d) "
                "yaw=%.1f pitch=%.1f",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayClientboundSetDefaultSpawnPosition),
                kPlayOverworldDimensionName, play_block_coord(session.spawn_x),
                play_block_coord(session.spawn_y), play_block_coord(session.spawn_z),
                static_cast<double>(session.spawn_yaw),
                static_cast<double>(session.spawn_pitch));

        // 5) Set Simulation Distance(0x6D)
        mc::net::append_play_set_simulation_distance(frame, session.simulation_distance);
        if (!emit("Set Simulation Distance")) {
            return false;
        }
        log_net("play conn=%llu Set Simulation Distance(0x%X) distance=%d",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayClientboundSetSimulationDistance),
                session.simulation_distance);

        // 5b) Set Chunk Cache Radius / update_view_distance(0x5D)：真实客户端视距来自
        //     这个包（首屏不发就只按 Join Game 的 view_distance 值，Paper 首屏会发）。
        //     值 = 会话视距（与首屏实际发的 (2*view+1)² 区块网格一致，不虚报）。
        mc::net::append_play_set_chunk_cache_radius(frame, session.view_distance);
        if (!emit("Set Chunk Cache Radius")) {
            return false;
        }
        log_net("play conn=%llu Set Chunk Cache Radius(0x%X) view_distance=%d",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayClientboundSetChunkCacheRadius),
                session.view_distance);

        // 6) Ticking State(0x7D) + Ticking Step(0x7E)：宿主 20 TPS、未冻结、0 步进
        mc::net::append_play_ticking_state(frame, 20.0F, false);
        if (!emit("Ticking State")) {
            return false;
        }
        mc::net::append_play_ticking_step(frame, 0);
        if (!emit("Ticking Step")) {
            return false;
        }
        log_net("play conn=%llu Ticking State(0x%X) tick_rate=20.0 frozen=0 + "
                "Ticking Step(0x%X) steps=0",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayClientboundTickingState),
                static_cast<unsigned>(mc::net::kPlayClientboundTickingStep));

        // 7) A3（R6）：Entity Update Attributes(0x81) —— **本地玩家自己**的 3 条基础属性
        //    （entity_interaction_range 3.0 / movement_speed 0.1 / block_interaction_range
        //     4.5；creative 另加与 Paper 抓包一致的 +2.0 / +0.5 modifier）。
        //    属性 id/顺序/值来自 protocol.json + Paper run7/paper seq77（见
        //    play_state.h 的 append_play_player_update_attributes 注释）。
        mc::net::append_play_player_update_attributes(frame, session.entity_id,
                                                      session.gamemode == 1);
        if (!emit("Entity Update Attributes")) {
            return false;
        }
        log_net("play conn=%llu Entity Update Attributes(0x%X) entity_id=%d properties=3 "
                "(player.entity_interaction_range=3.0%s, generic.movement_speed=0.1, "
                "player.block_interaction_range=4.5%s) -> self",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayClientboundUpdateAttributes),
                session.entity_id, session.gamemode == 1 ? " (+2.0 creative modifier)" : "",
                session.gamemode == 1 ? " (+0.5 creative modifier)" : "");
        return true;
    }

    // ---- data 阶段：JNI 数据源（命令树 / 血量 / 经验）----
    if (!pending.command_tree_sent) {
        std::string tree_text;
        std::string why;
        int permission_level = -1;
        if (play_command_tree_via_bridge(session.entity_id, tree_text, permission_level, why)) {
            std::string encode_err;
            mc::net::WriteBuffer command_frame;
            if (mc::net::append_play_declare_commands(command_frame, tree_text, encode_err)) {
                if (permission_level >= 0) {
                    mc::net::append_play_entity_status(frame, session.entity_id,
                        static_cast<std::uint8_t>(24 + permission_level));
                    if (!emit("Entity Status (command permission)")) {
                        return false;
                    }
                }
                frame = std::move(command_frame);
                if (!emit("Declare Commands")) {
                    return false;
                }
                pending.command_tree_sent = true;
                // 节点数从文本行数推导（header 之后每行一个节点），不做重复解析。
                std::size_t nodes = 0;
                for (const char c : tree_text) {
                    if (c == '\n') {
                        ++nodes;
                    }
                }
                if (nodes > 0) {
                    --nodes;  // 减去 MCCT1 header
                }
                log_net("play conn=%llu Declare Commands(0x%X) nodes=%zu roots=%zu "
                        "entity_id=%d (permission-trimmed for this sender: same "
                        "permission table as the execution layer; OP commands are "
                        "removed, not marked unusable)",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(mc::net::kPlayClientboundDeclareCommands),
                        nodes, play_command_tree_root_children(tree_text),
                        static_cast<int>(session.entity_id));
            } else {
                // 编码拒绝（树结构非法）→ 不发半包；保持 pending → 下一轮重试
                // （下一轮仍是同一份文本，所以这里也明确告警一次）。
                log_net("play conn=%llu Declare Commands NOT sent: tree rejected: %s",
                        static_cast<unsigned long long>(conn_index), encode_err.c_str());
            }
        } else {
            ++pending.retries;
            // 前 3 次逐次记原因；之后每 20 次一条（JVM 启动窗口通常 <1 轮）。
            if (pending.retries <= 3 || (pending.retries % 20) == 0) {
                log_net("play conn=%llu Declare Commands staged (attempt %llu): %s",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned long long>(pending.retries), why.c_str());
            }
        }
    }

    if (!pending.player_stats_sent) {
        std::string stats_text;
        std::string why;
        if (play_player_stats_via_bridge(session.entity_id, stats_text, why)) {
            PlayPlayerState stats;
            if (parse_player_state_text(stats_text, stats, why)) {
                mc::net::append_play_set_health(frame, stats.health, stats.food,
                                                stats.saturation);
                if (!emit("Set Health")) {
                    return false;
                }
                // A2（R6）：Set Entity Data(0x61) —— **本地玩家自己**的 health + hat 层。
                // Paper 每次 join 都会发（run7/paper seq69 = 6101090341a0000010007fff）；
                // 血量变化时同样走这条 0x61（与 0x66 成对，客户端实体元数据才是权威）。
                mc::net::append_play_set_entity_data_player(frame, session.entity_id,
                                                            stats.health);
                if (!emit("Set Entity Data (self health/hat)")) {
                    return false;
                }
                mc::net::append_play_set_experience(frame, stats.experience_progress,
                                                    stats.experience_level,
                                                    stats.total_experience);
                if (!emit("Set Experience")) {
                    return false;
                }
                pending.player_stats_sent = true;
                log_net("play conn=%llu Set Health(0x%X) health=%.2f food=%d sat=%.2f + "
                        "Set Entity Data(0x%X) entity_id=%d health=%.2f hat=127 + "
                        "Set Experience(0x%X) progress=%.3f level=%d total=%d "
                        "(from real McPlayer)",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(mc::net::kPlayClientboundSetHealth),
                        static_cast<double>(stats.health), stats.food,
                        static_cast<double>(stats.saturation),
                        static_cast<unsigned>(mc::net::kPlayClientboundSetEntityData),
                        session.entity_id, static_cast<double>(stats.health),
                        static_cast<unsigned>(mc::net::kPlayClientboundSetExperience),
                        static_cast<double>(stats.experience_progress),
                        stats.experience_level, stats.total_experience);
            } else {
                log_net("play conn=%llu Set Health/Experience NOT sent: bad stats text: %s",
                        static_cast<unsigned long long>(conn_index), why.c_str());
            }
        } else {
            ++pending.retries;
            if (pending.retries <= 3 || (pending.retries % 20) == 0) {
                log_net("play conn=%llu Set Health/Experience staged (attempt %llu): %s",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned long long>(pending.retries), why.c_str());
            }
        }
    }
    return true;
}

// 连接线程循环里的重试（每 1 s 一次；JVM 就绪后自动补齐，不阻塞 tick/socket 收包）。
// 返回 false 只在**发送失败**（连接错误）时；数据源未就绪返回 true（保持连接）。
bool maybe_send_play_client_state_retry(socket_type client, std::uint64_t conn_index,
                                        NetCodec* codec,
                                        const mc::net::PlaySession& session,
                                        const std::string& motd,
                                        PlayClientStatePending& pending, std::string& err) {
    if (pending.command_tree_sent && pending.player_stats_sent) {
        return true;
    }
    const auto now = std::chrono::steady_clock::now();
    if (now < pending.next_retry) {
        return true;
    }
    pending.next_retry = now + std::chrono::seconds(1);
    return send_play_client_state(client, conn_index, codec, session, motd,
                                  PlayClientStatePhase::data, /*initial=*/false, pending,
                                  err);
}

// ---------------------------------------------------------------------------
//  PLAY 初始包序列（774）
//
//  进入 PLAY 后**按协议顺序**发：
//    1) Join Game(0x30)                 —— 含 CommonPlayerSpawnInfo（含 sea_level）
//    2) Set Time(0x6F)                  —— i64 game_time + i64 day_time + bool tick
//                                          （值来自宿主 tick 线程发布的世界快照）
//    2b) Game Event(0x26) × 0..3        —— 当前天气基线（仅 weather_known=1：
//                                          START/STOP_RAINING + 雨/雷等级；否则不发）
//    3) Synchronize Player Position(0x46)
//    3b) Set Center Chunk(0x5C)         —— **必须在区块之前**（Paper seq59 < 首区块 81，
//                                          否则非 (0,0) spawn 时客户端区块索引错位）
//    3c) Game Event(0x26, event=13)     —— LEVEL_CHUNKS_LOAD_START（Paper 也在区块前）
//    4) Chunk Batch Start(0x0C)         —— 空 payload（vanilla 在每批区块前发）
//    5) Chunk Data(0x2C) × (2·view+1)²  —— 未装载区块发全 air（客户端需要邻居区块）
//    6) Chunk Batch Finished(0x0B)      —— VarInt batch_size（客户端据此回
//                                          Chunk Batch Received(0x0A)）
//
//  包 ID / payload 布局来源见 play_state.h 文件头（paper-1.21.11.jar 实测 dump +
//  javap -c，**不是猜的**）。第一个 Clientbound KeepAlive(0x2B) 不在这里发：
//  它由 serve_client 的连接线程在 PLAY 运行态里按 10 s 定时发（见 play_state.h）。
//  **流式发送**：每个包编码完立即 send_all，25 × ~54KB ≈ 1.3MB 不攒在内存里。
//  失败（编码/发送）返回 false，调用方负责断开并清理连接。
// ---------------------------------------------------------------------------
bool send_play_initial(socket_type client, std::uint64_t conn_index, NetCodec* codec,
                       const mc::net::PlaySession& session,
                       const mc::net::PlayWorldSnapshot& world, mc_chunk_store* store,
                       const std::string& motd, PlayClientStatePending& client_state,
                       std::string& err) {
    mc::net::WriteBuffer frame;
    frame.reserve(mc::net::kPlayChunkPayloadMaxBytes + 64);
    std::size_t burst_bytes = 0;

    // 1) Join Game
    if (!mc::net::append_play_join_game(frame, session, err)) {
        return false;
    }
    if (!send_codec_frame(client, codec, frame.data(), frame.size())) {
        err = "play: send Join Game failed";
        return false;
    }
    burst_bytes += frame.size();
    // sea_level 读**实际发送值**（play_join_game_sea_level 与 append_play_join_game
    // 编码同一公式）；平坦世界是 -63，之前文案硬编码 63 已随 join-game-fields 修复。
    log_net_hot("play conn=%llu Join Game(0x%X) entity_id=%d gamemode=%d dim=%s "
            "(type=%d) view_distance=%d simulation_distance=%d sea_level=%d",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayClientboundJoinGame), session.entity_id,
            session.gamemode, mc::net::play_dimension_name(session.dimension),
            static_cast<int>(mc::net::play_dimension_type_id(session.dimension)),
            session.view_distance, session.simulation_distance,
            static_cast<int>(mc::net::play_join_game_sea_level(session)));
    frame.clear();

    // 进入 PLAY 后先同步真实选择列表，否则原版切石机界面没有可点击的按钮。
    mc::net::append_play_update_recipes(frame);
    if (!send_codec_frame(client, codec, frame.data(), frame.size())) {
        err = "play: send Update Recipes failed";
        return false;
    }
    burst_bytes += frame.size();
    frame.clear();

    // 1b) 客户端状态包（Paper 发了、我们此前完全没发的 8 类；不依赖 JVM）：
    //     Change Difficulty(0x0A) / Player Abilities(0x3E) / Server Data(0x54) /
    //     Set Default Spawn Position(0x5F) / Set Simulation Distance(0x6D) /
    //     Set Chunk Cache Radius(0x5D) / Ticking State(0x7D) / Ticking Step(0x7E)。
    //     数据源与失败语义见 send_play_client_state() 上方注释。
    if (!send_play_client_state(client, conn_index, codec, session, motd,
                                PlayClientStatePhase::stateless, /*initial=*/true,
                                client_state, err)) {
        return false;
    }

    // 2) Set Time（0x6F）：**服务器权威世界时间**（level.dat 的 Time/DayTime +
    //    doDaylightCycle）。i64#1 = gameTime（level.dat Time）；i64#2 = **总 dayTime**
    //    （level.dat DayTime / Bukkit getFullTime）—— 与 vanilla
    //    ClientboundSetTimePacket(level.getGameTime(), level.getDayTime(), ...) 一致，
    //    **两个都不归一化**（客户端用 dayTime/24000 算日计数与月相）。
    mc::net::append_play_set_time_snapshot(frame, world);
    if (!send_codec_frame(client, codec, frame.data(), frame.size())) {
        err = "play: send Set Time failed";
        return false;
    }
    burst_bytes += frame.size();
    log_net_hot("play conn=%llu Set Time(0x%X) game_time=%lld day_time=%lld tick_day_time=%d "
            "(world snapshot)",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayClientboundSetTime),
            static_cast<long long>(world.game_time), static_cast<long long>(world.day_time),
            world.daylight_cycle ? 1 : 0);
    frame.clear();

    // 2b) 进服天气基线（**必须**在首屏内）：客户端默认晴天，服务端当前若在下雨/
    //     打雷必须立刻告知，否则新玩家看到的世界是晴的。weather_known=0（level.dat
    //     没有天气数据）时 plan 返回 0 —— 不伪造天气、一个包都不发。
    {
        mc::net::PlayWeatherEvent weather[mc::net::kPlayMaxWeatherEvents];
        const std::size_t weather_count = mc::net::plan_play_weather_baseline(
            world, weather, mc::net::kPlayMaxWeatherEvents);
        if (weather_count > 0) {
            mc::net::append_play_weather_events(frame, weather, weather_count);
            if (!send_codec_frame(client, codec, frame.data(), frame.size())) {
                err = "play: send weather baseline failed";
                return false;
            }
            burst_bytes += frame.size();
            for (std::size_t i = 0; i < weather_count; ++i) {
                log_net_hot("play conn=%llu Game Event(0x%X) event=%u(%s) value=%.1f "
                        "(weather baseline, raining=%d thundering=%d)",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(mc::net::kPlayClientboundGameEvent),
                        static_cast<unsigned>(weather[i].event),
                        mc::net::play_game_event_name(weather[i].event),
                        static_cast<double>(weather[i].value), world.raining ? 1 : 0,
                        world.thundering ? 1 : 0);
            }
            frame.clear();
        } else {
            log_net_hot("play conn=%llu weather baseline: none (weather_known=0, stay clear)",
                    static_cast<unsigned long long>(conn_index));
        }
    }

    // 3) Synchronize Player Position（出生点，teleport_id=1）
    if (!mc::net::append_play_sync_position(frame, session, err)) {
        return false;
    }
    if (!send_codec_frame(client, codec, frame.data(), frame.size())) {
        err = "play: send Synchronize Player Position failed";
        return false;
    }
    burst_bytes += frame.size();
    log_net_hot("play conn=%llu Synchronize Player Position(0x%X) x=%.1f y=%.1f z=%.1f "
            "teleport_id=%d",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayClientboundSyncPosition), session.spawn_x,
            session.spawn_y, session.spawn_z, session.teleport_id);
    frame.clear();

    // 4) Set Center Chunk（0x5C）**必须在任何区块数据之前**。
    //    vanilla/Paper 的顺序是：Synchronize Player Position → Set Center Chunk →
    //    Level Chunk With Light …（Paper R5 抓包：update_view_position seq59、
    //    首个 map_chunk seq81）。此前本实现把 0x5C 放在全部区块之后，只是因为
    //    spawn 恰好等于默认中心 (0,0) 才没触发客户端错位；spawn 非 (0,0) 时
    //    客户端按旧中心索引区块会丢块/错位（A5 latent 顺序缺陷）。
    mc::net::append_play_set_center_chunk(frame, session);
    if (!send_codec_frame(client, codec, frame.data(), frame.size())) {
        err = "play: send Set Center Chunk failed";
        return false;
    }
    burst_bytes += frame.size();
    log_net_hot("play conn=%llu Set Center Chunk(0x%X) x=%d z=%d (before chunk data)",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayClientboundSetCenterChunk),
            session.center_cx, session.center_cz);
    frame.clear();

    // 4b) Game Event 13 = LEVEL_CHUNKS_LOAD_START（值 0.0）—— Paper 同样在
    //     "区块之前"发（R5 seq50），语义 = 客户端开始加载地形（加载画面）。
    mc::net::append_play_game_event(frame, mc::net::kPlayGameEventLevelChunksLoadStart,
                                    0.0F);
    if (!send_codec_frame(client, codec, frame.data(), frame.size())) {
        err = "play: send Game Event failed";
        return false;
    }
    burst_bytes += frame.size();
    log_net_hot("play conn=%llu Game Event(0x%X) event=%u (LEVEL_CHUNKS_LOAD_START)",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayClientboundGameEvent),
            static_cast<unsigned>(mc::net::kPlayGameEventLevelChunksLoadStart));
    frame.clear();

    // 5) Chunk Batch Start（0x0C，空 payload）：vanilla 在一批 Chunk Data 之前发。
    //    客户端据此开始累计批次；收满 Chunk Batch Finished 后回 Chunk Batch
    //    Received（desired chunks per tick）。缺了这对包，部分客户端会降速/停发
    //    区块请求（见 play_state.h 文件头）。
    //    开关 MCCHAJIAN_CHUNK_BATCH=0 时这一对不发（对齐 Paper 抓包；默认发）。
    if (chunk_batch_enabled()) {
        mc::net::append_play_chunk_batch_start(frame);
        if (!send_codec_frame(client, codec, frame.data(), frame.size())) {
            err = "play: send Chunk Batch Start failed";
            return false;
        }
        burst_bytes += frame.size();
        log_net_hot("play conn=%llu Chunk Batch Start(0x%X)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayClientboundChunkBatchStart));
        frame.clear();
    }

    // 6) Chunk Data × N（流式：编码一个发一个；未装载区块发全 air）
    const int radius = session.view_distance;
    int chunks_sent = 0;
    int chunks_with_data = 0;
    std::vector<std::uint8_t> scratch;
    const auto coordinates = mc::net::play_chunk_view_coordinates(
        session.center_cx, session.center_cz, radius);
    mc::net::PacketCompressor::Stats chunk_stats_before{};
    if (codec != nullptr) {
        chunk_stats_before = codec->compressor.stats();
    }
    for (const auto& [cx, cz] : coordinates) {
        frame.clear();
        bool loaded = false;
        if (!mc::net::append_play_chunk_data(frame, store, cx, cz, scratch, &loaded,
                                             err)) {
            return false;
        }
        if (!send_codec_frame(client, codec, frame.data(), frame.size())) {
            err = "play: send Chunk Data failed at (" + std::to_string(cx) + "," +
                  std::to_string(cz) + ")";
            return false;
        }
        burst_bytes += frame.size();
        ++chunks_sent;
        if (loaded) {
            ++chunks_with_data;
        }
    }
    log_net_hot("play conn=%llu Chunk Data(0x%X) %d chunks (%d from store, %d all-air, "
            "radius=%d, %zu bytes streamed)",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayClientboundChunkData), chunks_sent,
            chunks_with_data, chunks_sent - chunks_with_data, radius, burst_bytes);
    // P2-01：首屏区块批的压缩效果（raw = 帧 body 合计；wire = 压缩线缆字节合计）。
    if (codec != nullptr && codec->compression_enabled() && chunks_sent > 0) {
        const mc::net::PacketCompressor::Stats& after = codec->compressor.stats();
        const std::uint64_t frames_delta = after.frames - chunk_stats_before.frames;
        const std::uint64_t compressed_delta =
            after.compressed_frames - chunk_stats_before.compressed_frames;
        const std::uint64_t raw_delta = after.raw_bytes - chunk_stats_before.raw_bytes;
        const std::uint64_t wire_delta = after.wire_bytes - chunk_stats_before.wire_bytes;
        const std::uint64_t zlib_delta = after.zlib_ns - chunk_stats_before.zlib_ns;
        const double ratio = raw_delta > 0
                                 ? 100.0 * static_cast<double>(wire_delta) /
                                       static_cast<double>(raw_delta)
                                 : 0.0;
        log_net_hot("play conn=%llu chunk batch compression: chunks=%d frames=%llu "
                "compressed=%llu raw=%lluB wire=%lluB ratio=%.2f%% saved=%lldB "
                "zlib_ns=%llu",
                static_cast<unsigned long long>(conn_index), chunks_sent,
                static_cast<unsigned long long>(frames_delta),
                static_cast<unsigned long long>(compressed_delta),
                static_cast<unsigned long long>(raw_delta),
                static_cast<unsigned long long>(wire_delta), ratio,
                static_cast<long long>(raw_delta) - static_cast<long long>(wire_delta),
                static_cast<unsigned long long>(zlib_delta));
    }
    frame.clear();

    // 7) Chunk Batch Finished（0x0B，VarInt batch_size）：结束本批。客户端收到后
    //    会回 Serverbound Chunk Batch Received(0x0A)。服务端**不应**为每个
    //    Received 再回一个 Finished（那会形成 Finished→Received→Finished 死循环）；
    //    vanilla 语义就是"每批区块结束发一次 Finished"，这里严格照做。
    //    开关 MCCHAJIAN_CHUNK_BATCH=0 时整对不发（不与 Start 拆开）。
    if (chunk_batch_enabled()) {
        mc::net::append_play_chunk_batch_finished(frame, chunks_sent);
        if (!send_codec_frame(client, codec, frame.data(), frame.size())) {
            err = "play: send Chunk Batch Finished failed";
            return false;
        }
        burst_bytes += frame.size();
        log_net_hot("play conn=%llu Chunk Batch Finished(0x%X) batch_size=%d",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayClientboundChunkBatchFinished),
                chunks_sent);
        frame.clear();
    }

    // 8) 玩家背包首屏同步（Set Held Slot 0x67 + Container Set Content 0x12）。
    //    数据来自 Java 真实背包（41 槽 → 46 网络槽）；JVM 尚未就绪时**不发**并
    //    明确记录：客户端背包保持空，之后放块会被明确拒绝（绝不伪造物品）。
    if (!inventory_send_initial(client, conn_index, codec)) {
        log_net("play conn=%llu inventory sync skipped: Java inventory bridge not "
                "ready (client inventory stays empty; placement will be rejected "
                "until it is)",
                static_cast<unsigned long long>(conn_index));
    }

    // 9) 客户端状态包（依赖 Java 真实数据源）：Declare Commands(0x10) 命令树 +
    //     Set Health(0x66) + Set Experience(0x65)。
    //     **命令树是"指令能不能用"的根因**（客户端没收到就本地不认识任何命令）。
    //     JVM/Bootstrap 尚未就绪时**不发**（绝不伪造命令树/血量），pending 置位后
    //     由连接线程每 1 s 重试补齐（见 maybe_send_play_client_state_retry）。
    client_state.next_retry = std::chrono::steady_clock::now() + std::chrono::seconds(1);
    if (!send_play_client_state(client, conn_index, codec, session, motd,
                                PlayClientStatePhase::data, /*initial=*/true,
                                client_state, err)) {
        return false;
    }

    log_net("play conn=%llu initial sequence done: %zu packet kinds sent "
            "(declare_commands=%d health/experience=%d), %d chunks, %zu bytes",
            static_cast<unsigned long long>(conn_index),
            static_cast<std::size_t>(18 + (client_state.command_tree_sent ? 1 : 0) +
                                     (client_state.player_stats_sent ? 1 : 0)),
            client_state.command_tree_sent ? 1 : 0,
            client_state.player_stats_sent ? 1 : 0, chunks_sent, burst_bytes);
    return true;
}

// ---------------------------------------------------------------------------
//  PLAY 每连接运行态 + serverbound 包分发
//
//  KeepAlive / Client Information 是"每连接"状态，但 Acceptor::handle_packet 的
//  签名固定在 acceptor.h（本轮写域不含该头文件），所以 PLAY 的 serverbound 包由
//  serve_client() 直接调用下面的 handle_play_packet()，把运行态显式传进去；
//  handle_packet 的 PLAY 分支只留一条防御性错误（正常路径不会进入）。
//
//  线程模型：运行态是 serve_client() 的栈局部变量，只被该连接线程读写，不需要
//  锁；KeepAlive 用非阻塞 tick（连接线程每 ≤200ms 循环一次），不占用宿主 tick。
// ---------------------------------------------------------------------------
//  A3b（P1 5.4/5.5）：容器窗口种类。连接线程局部状态只记一个"当前打开的窗口"。
//  取值与 PlayRuntime::open_window_kind 对应；0 表示没有登记窗口。
constexpr std::int32_t kOpenWindowNone = 0;
constexpr std::int32_t kOpenWindowChest = 1;
constexpr std::int32_t kOpenWindowCrafting = 2;
constexpr std::int32_t kOpenWindowFurnace = 3;
// task-193（容器第二轮）：hopper / dispenser·dropper 真实容器窗口。
constexpr std::int32_t kOpenWindowHopper = 4;
constexpr std::int32_t kOpenWindowDispenser = 5;
constexpr std::int32_t kOpenWindowBrewing = 6;
constexpr std::int32_t kOpenWindowStonecutter = 7;
constexpr std::int32_t kOpenWindowSmithing = 8;
constexpr std::int32_t kOpenWindowEnchanting = 9;
constexpr std::int32_t kOpenWindowAnvil = 10;
constexpr std::int32_t kPlayMenuTypeBrewing = 11; // MenuType.BREWING_STAND, 1.21.11
// MenuType 注册 id（反编译 MenuType.java 注册顺序，见 play_state.h 注释）：
//   generic_3x3 = 6（dispenser/dropper 3×3），hopper = 16。
constexpr std::int32_t kPlayMenuTypeGeneric3x3 = 6;
constexpr std::int32_t kPlayMenuTypeHopper = 16;
// 槽数：hopper 5 容器槽 + 36 玩家槽 = 41；dispenser/dropper 9 + 36 = 45。
constexpr std::int32_t kPlayHopperContainerSlots = 5;
constexpr std::int32_t kPlayHopperWindowSlots = 41;
constexpr std::int32_t kPlayDispenserContainerSlots = 9;
constexpr std::int32_t kPlayDispenserWindowSlots = 45;

// 容器窗口的「容器槽数 / 窗口总槽数」——槽序来源见 play_state.h 常量注释
// （箱子 ChestMenu 63；工作台 CraftingMenu 46；熔炉族 AbstractFurnaceMenu 39；
//  hopper HopperMenu 5+36=41；dispenser/dropper DispenserMenu 9+36=45）。
std::int32_t container_window_container_slots(std::int32_t window_kind) {
    switch (window_kind) {
        case kOpenWindowChest:
            return mc::net::kPlayChestContainerSlots;
        case kOpenWindowCrafting:
            return mc::net::kPlayCraftingContainerSlots;
        case kOpenWindowSmithing:
            return mc::net::kPlaySmithingContainerSlots;
        case kOpenWindowStonecutter:
            return mc::net::kPlayStonecutterContainerSlots;
        case kOpenWindowFurnace:
            return mc::net::kPlayFurnaceContainerSlots;
        case kOpenWindowBrewing:
        case kOpenWindowHopper:
            return kPlayHopperContainerSlots;
        case kOpenWindowDispenser:
            return kPlayDispenserContainerSlots;
        case kOpenWindowEnchanting:
            return 2;  // 槽 0 物品 + 槽 1 青金石
        case kOpenWindowAnvil:
            return 3;  // 槽 0 左 / 槽 1 右 / 槽 2 派生结果
        default:
            return 0;
    }
}

std::int32_t container_window_slot_count(std::int32_t window_kind) {
    switch (window_kind) {
        case kOpenWindowChest:
            return mc::net::kPlayChestWindowSlots;
        case kOpenWindowCrafting:
            return mc::net::kPlayCraftingWindowSlots;
        case kOpenWindowSmithing:
            return mc::net::kPlaySmithingWindowSlots;
        case kOpenWindowStonecutter:
            return mc::net::kPlayStonecutterWindowSlots;
        case kOpenWindowFurnace:
            return mc::net::kPlayFurnaceWindowSlots;
        case kOpenWindowBrewing:
        case kOpenWindowHopper:
            return kPlayHopperWindowSlots;
        case kOpenWindowDispenser:
            return kPlayDispenserWindowSlots;
        case kOpenWindowEnchanting:
            return 2 + 36;
        case kOpenWindowAnvil:
            return 3 + 36;
        default:
            return 0;
    }
}

// 窗口类型日志标签（task-193 起含 hopper / dispenser）。
const char* menu_window_label(std::int32_t window_kind) {
    switch (window_kind) {
        case kOpenWindowChest: return "chest";
        case kOpenWindowCrafting: return "crafting";
        case kOpenWindowStonecutter: return "stonecutter";
        case kOpenWindowSmithing: return "smithing_table";
        case kOpenWindowFurnace: return "furnace";
        case kOpenWindowBrewing: return "brewing_stand";
        case kOpenWindowHopper: return "hopper";
        case kOpenWindowDispenser: return "dispenser";
        case kOpenWindowEnchanting: return "enchanting_table";
        case kOpenWindowAnvil: return "anvil";
        default: return "container";
    }
}

/**
 * 把玩家真实背包（46 菜单槽快照 inv）映射进容器窗口槽序：
 *   - 窗口槽 0..container_slots-1 = 容器槽（调用方零初始化 = 恒空）；
 *   - 窗口槽 container_slots+0..26 = 玩家主背包（InventoryMenu 9..35，本地同号）；
 *   - 窗口槽 container_slots+27..35 = 快捷栏（InventoryMenu 36..44，本地 0..8）。
 * local_slots[i] 写该窗口槽对应的**本地背包槽**（-1 = 容器槽/无组件可查）。
 * 与箱子实现（open_chest_window）逐槽同口径，因此箱子/工作台/熔炉共用一套映射。
 */
void build_container_window_slots(const mc::net::PlayInventoryItem* inv,
                                  std::int32_t container_slots,
                                  std::int32_t window_slots,
                                  mc::net::PlayInventoryItem* items,
                                  std::int32_t* local_slots) {
    for (std::int32_t i = 0; i < window_slots; ++i) {
        local_slots[i] = -1;
    }
    constexpr std::int32_t kMainSlots = mc::net::kPlayInventoryMenuInvSlotEnd -
                                        mc::net::kPlayInventoryMenuInvSlotStart;
    constexpr std::int32_t kHotbarSlots = mc::net::kPlayInventoryMenuHotbarSlotEnd -
                                          mc::net::kPlayInventoryMenuHotbarSlotStart;
    if (container_slots < 0 || window_slots < container_slots + kMainSlots + kHotbarSlots) {
        return;  // 参数非法（防御；调用方按槽数常量传参，理论不可达）
    }
    for (std::int32_t i = 0; i < kMainSlots; ++i) {
        const std::int32_t menu_slot = mc::net::kPlayInventoryMenuInvSlotStart + i;
        items[container_slots + i] = inv[menu_slot];
        local_slots[container_slots + i] = menu_slot;
    }
    for (std::int32_t j = 0; j < kHotbarSlots; ++j) {
        const std::int32_t menu_slot = mc::net::kPlayInventoryMenuHotbarSlotStart + j;
        items[container_slots + kMainSlots + j] = inv[menu_slot];
        local_slots[container_slots + kMainSlots + j] = j;
    }
}

// ---------------------------------------------------------------------------
struct PlayRuntime {
    mc::net::PlayKeepAlive keep_alive;
    mc::net::PlayClientInformation client_information;
    bool got_client_information = false;
    bool got_player_loaded = false;
    std::uint64_t ignored_packets = 0;   // 被安全忽略的 serverbound 包总数
    std::uint64_t chunk_batch_received = 0;
    double desired_chunks_per_tick = 0.0;
    // 每个 serverbound ID 只记一次日志：真实客户端 20 Hz 的 client_tick_end /
    // move_* 会把日志刷爆。合法 serverbound PLAY ID 都在 0..127。
    std::uint64_t logged_ids[2] = {0, 0};

    // ---- 会话参数（Join Game 的 PlaySession 值拷贝，连接线程只读）----
    // 0=生存 1=创造 2=冒险 3=旁观；创造模式才接受 Serverbound Set Creative
    // Mode Slot(0x37)，其余模式明确拒绝（防作弊）。
    std::int32_t gamemode = mc::net::kPlayDefaultGamemode;

    // A3（R4）：下一个容器窗口 id（0 = 玩家背包 InventoryMenu；容器窗口从 1 起递增，
    // 避免同一个 windowId 被重复使用造成客户端容器状态机歧义）。
    std::int32_t next_window_id = 1;
    // A3b（P1 5.4/5.5）：当前打开的容器窗口跟踪（同一连接同一时刻只有一个窗口；
    // windowId=0 玩家背包从不登记）。open_window_kind 取值见 kOpenWindow*（0=none）。
    // 箱子：关箱音效 block.chest.close 需要窗口 id + 箱子位置；
    // 工作台/熔炉：关窗只清跟踪（vanilla 这两类方块没有开/关音效）。
    std::int32_t open_window_kind = 0;   // 0=none 1=chest 2=crafting 3=furnace 4=hopper 5=dispenser
    std::int32_t open_window_id = 0;
    std::int32_t open_window_x = 0;
    std::int32_t open_window_y = 0;
    std::int32_t open_window_z = 0;
    mc::containers::Kind stored_window_kind = mc::containers::Kind::none;
    mc::containers::Revision stored_window_incarnation = 0;
    mc::containers::Revision stored_window_revision = 0;
    mc::containers::ChestBinding chest_binding;
    // Crafting table has no block entity: its 10 top slots (result + 3x3 grid) live
    // in the connection-local window state; recipe matching is native (crafting_rules).
    bool stored_crafting_window = false;
    StoredWindow crafting_window;
    StonecutterWindow cutter;
    SmithingWindow smithing;
    EnchantingWindow enchanting;
    AnvilWindow anvil;
    // Server-owned carried stack and guaranteed fallback if a transient window is
    // closed/disconnected with a full inventory. Discard the reservation on placement.
    mc::containers::Stack menu_cursor;
    std::unique_ptr<mc_itemdrop_batch> cursor_drop;
    std::array<mc::containers::Stack, BREWING_SLOT_COUNT> brewing_slots{};

    // ---- N4：移动同步 / 动态区块（全部为连接线程局部状态）----
    PlaySlotPtr slot;                      // 在线玩家槽（PLAY 注册后非空）
    bool registered = false;               // 是否已加入跨连接玩家列表
    // ---- L-P2-04：Java 玩家注册表（每连接一个独立 McPlayer）----
    bool player_java_registered = false;   // PlayerRegistry.onJoin 已成功（onLeave 需配对）
    std::int32_t player_java_entity_id = 0;  // 冗余记账（诊断；= PlaySlot::entity_id）
    bool recipe_book_restore_ok = false;   // A default book must not overwrite a failed restore.
    // ---- fix-command-visual：Java 侧状态回同步（/gamemode 闸门 + /tp 采纳）----
    // version：Java 侧 McPlayer.setGameMode() 的显式修改次数（0 = 从未显式改过 →
    // native 继续用 Join Game 的会话模式，现有创造闸门行为不变）。
    std::int64_t java_gamemode_version = 0;
    std::int32_t java_gamemode = -1;       // 最近一次采纳的 Java 模式（-1 = 未拉取）
    std::uint64_t server_teleports = 0;    // 已采纳的 Java /tp 次数
    bool auto_respawn_in_progress = false; // round 144：doImmediateRespawn 合成重生中（仅日志 trigger）
    std::uint64_t server_teleport_misses = 0;  // 大跳但 Java 没有待采纳位置（诊断）
    mc::net::PlayPosition position;        // 连接局部权威位置（服务端视角）
    mc::net::PlayChunkView chunk_view;     // 动态区块增量集合（已发区块）
    std::vector<std::uint8_t> chunk_scratch;   // Chunk Data 编码复用缓冲
    std::uint64_t move_packets = 0;
    std::uint64_t move_accepted = 0;
    std::uint64_t move_rejected = 0;
    std::uint64_t move_cancelled = 0;          // PlayerMoveEvent 取消（已回滚 + 0x7B 回拉）
    std::uint64_t move_event_corrections = 0;  // 取消后成功发出的 Teleport Entity(0x7B)
    std::uint64_t position_broadcasts = 0;     // Teleport Entity 广播次数
    std::uint64_t position_recipients = 0;     // Teleport Entity 累计送达玩家数
    std::uint64_t chunk_sends = 0;             // Level Chunk With Light 累计
    std::uint64_t chunk_forgets = 0;           // Forget Level Chunk 累计
    std::uint64_t chunk_view_updates = 0;      // 区块中心/视距变化次数
    std::uint64_t chunk_center_updates = 0;    // Set Center Chunk 累计
    std::uint64_t chunk_radius_updates = 0;    // Set Chunk Cache Radius 累计
    std::uint64_t chunk_detail_logs = 0;       // 单包明细日志条数（限流）
    bool got_first_move = false;
    // ---- fix-ignored-recv：5 个此前静默忽略的 serverbound 包的处理状态 ----
    // 会话值拷贝（Join Game 的 PlaySession 的**字节级同值**快照）：重生 0x50 的
    // CommonPlayerSpawnInfo（hashed seed / gamemode / is_flat / sea level）、
    // 0x46 Synchronize Player Position 的出生点/朝向都从这里取，绝不硬编码猜测。
    mc::net::PlaySession session;
    bool has_session = false;
    // B2：本连接当前所在维度（0/1/2）与维度切换计数（诊断）。
    int dimension = 0;
    std::uint64_t dimension_switches = 0;
    // 0x0B RESP：重生后 0x46 的 teleportId（客户端原样回 Teleport Confirm；单调递增）。
    std::int32_t next_teleport_id = 2;
    // 0x27 abilities：客户端最近一次上报的 Abilities 位图（bit1 = flying）。
    std::uint8_t ability_flags = 0;
    bool ability_initialized = false;
    std::uint64_t client_command_packets = 0;  // 0x0B 总数
    std::uint64_t respawns = 0;                // PERFORM_RESPAWN 实际生效数
    std::uint64_t respawn_rejected = 0;        // 明确拒绝数（玩家槽/实体池不可用）
    std::uint64_t stats_requests = 0;          // REQUEST_STATS 数（明确回执不支持）
    std::uint64_t use_item_packets = 0;        // 0x40 总数
    std::uint64_t use_item_applied = 0;        // 食物真实生效数
    std::uint64_t use_item_rejected = 0;       // 明确拒绝（无物品行为数据/空手）
    bool use_item_notice_sent = false;         // 已给该连接发过一次"不支持"提示
    std::uint64_t window_click_packets = 0;    // 0x11 总数
    std::uint64_t window_click_set_slots = 0;  // 逐槽回滚 0x14 累计条数（fix-ui-packets）
    std::uint64_t window_click_resyncs = 0;    // 回容器权威内容（明确拒绝 + 回滚）数
    std::uint64_t window_click_rejected = 0;   // 未知窗口等无法回包的拒绝数
    std::int32_t window_state_id = 1;         // 当前容器窗口 stateId（每次回包 +1）
    std::uint64_t arm_animation_packets = 0;   // 0x3C 总数
    std::uint64_t arm_animation_recipients = 0;  // Animation(0x02) 累计送达玩家数
    std::uint64_t abilities_packets = 0;       // 0x27 总数
    std::uint64_t abilities_applied = 0;       // flying 位真实变化并回 0x3E 数
    // G2：右键交互（拉杆/按钮）消费次数（诊断；不进既有 play stats 行，
    // 保证"未发生交互的连接"输出逐字不变）。
    std::uint64_t redstone_interact_packets = 0;

    // ---- N5：破块 / 放块 / 聊天（全部为连接线程局部状态）----
    std::uint64_t player_action_packets = 0;   // Serverbound Player Action 总数
    std::uint64_t player_action_ignored = 0;   // 不改世界的动作（丢弃/换手/释放）忽略数
    // P0/P1 drop：Serverbound Player Action(0x28) 的 3..6 分派计数（**低频路径**，
    // 只在 START/ABORT/STOP/STAB 判定之后才进入，热路径零新增分支）。
    std::uint64_t drop_item_packets = 0;       // DROP_ITEM(4)：扣 1 + 生成 item entity
    std::uint64_t drop_all_packets = 0;        // DROP_ALL_ITEMS(3)：整栈丢弃
    std::uint64_t swap_offhand_packets = 0;    // SWAP_ITEM_WITH_OFFHAND(6)：主副手交换
    std::uint64_t release_use_packets = 0;     // RELEASE_USE_ITEM(5)：显式 UOE-style no-op
    std::uint64_t drop_rejected = 0;           // 丢弃/换手被拒（空手/无桥/组件超长/无损限制）
    std::uint64_t stab_packets = 0;            // STAB(7) 穿刺攻击包数（接受、不断连）
    std::uint64_t break_packets = 0;           // 破块完成路径包数（creative START / STOP）
    std::uint64_t break_rejected = 0;          // 破块被拒（距离/区块/写失败）数
    std::uint64_t breaks_applied = 0;          // 破块实际生效数
    std::uint64_t use_item_on_packets = 0;     // Serverbound Use Item On 总数
    std::uint64_t place_rejected = 0;          // 放块被拒数
    std::uint64_t places_applied = 0;          // 放块实际生效数
    std::uint64_t block_update_broadcasts = 0; // Block Update 广播次数
    std::uint64_t block_update_recipients = 0; // Block Update 累计送达玩家数
    // block_destruction(0x05) 破坏进度动画（连接线程局部状态）：
    //   START_DESTROY_BLOCK 登记起点 → 连接线程每 ≤200 ms 循环一次按经过时间把
    //   stage 0..9 广播给**其他**玩家；STOP/ABORT 广播 stage=-1 清除。
    //   创造模式全程不发（Paper 实测 creative 无 dig progress）。
    bool dig_anim_active = false;              // 当前有未结束的破坏进度动画
    std::int32_t dig_anim_x = 0;               // 动画方块坐标
    std::int32_t dig_anim_y = 0;
    std::int32_t dig_anim_z = 0;
    std::int32_t dig_anim_stage = -1;          // 最近一次已广播的 stage（-1 = 尚未发）
    std::chrono::steady_clock::time_point dig_anim_start{};  // START 到达时刻
    std::int64_t dig_anim_total_ms = 1800;     // 第 48 轮：真实预期耗时 ms（硬度+工具；0 未知回退 1800）
    std::uint64_t dig_anim_packets = 0;        // 已广播的 0x05 包数（诊断）
    // P1-14：放块耗时分段（只在**真正写入成功**的放块上采样；断开连接时汇总打印）。
    // 分段口径：jni = 主手事务（1 次 JNI：读物品+解析 state+扣 1）；
    //           store = A-7 写 + EV_BLOCK_PLACE 入环（事件派发的 C++ 侧成本）；
    //           broadcast = Ack + Block Update 广播 + 背包单槽同步（socket 写，非事件成本）。
    // 前 kPlaceProfileWarmup 次含 JNI/JIT 冷启动，单列 cold 均值；avg/max 只统计热路径。
    std::uint64_t place_sampled_total = 0;     // 采样总数（含冷启动）
    std::uint64_t place_cold_ns = 0;           // 冷启动样本累计 ns
    std::uint64_t place_profiled = 0;          // 热路径样本数
    std::uint64_t place_total_ns = 0;          // 热路径全处理累计 ns
    std::uint64_t place_max_ns = 0;            // 热路径单次最大 ns
    std::uint64_t place_jni_ns = 0;            // 主手事务累计 ns
    std::uint64_t place_store_ns = 0;          // store 写 + 事件入环累计 ns
    std::uint64_t place_broadcast_ns = 0;      // 广播/同步累计 ns
    // 创造模式 Set Creative Mode Slot(0x37)：计数 + 处理耗时（parse + 校验 + JNI 写槽，
    // 不含日志/socket；前 kCreativeProfileWarmup 次冷启动单列）。
    std::uint64_t creative_slot_packets = 0;   // 收到的 0x37 总数
    std::uint64_t creative_slot_applied = 0;   // 已写入服务端背包数
    std::uint64_t creative_slot_cleared = 0;   // 已清空槽数（空 ItemStack）
    std::uint64_t creative_slot_rejected = 0;  // 明确拒绝数（模式/槽/物品/数量/组件）
    std::uint64_t creative_slot_detail_logs = 0;   // 明细日志条数（限流）
    std::uint64_t creative_slot_sampled = 0;   // 采样总数（含冷启动）
    std::uint64_t creative_slot_cold_ns = 0;   // 冷启动样本累计 ns
    std::uint64_t creative_slot_profiled = 0;  // 热路径样本数
    std::uint64_t creative_slot_total_ns = 0;  // 热路径累计 ns（parse+JNI）
    std::uint64_t creative_slot_max_ns = 0;    // 热路径单次最大 ns
    std::uint64_t creative_slot_jni_ns = 0;    // JNI 写槽累计 ns
    std::uint64_t chat_packets = 0;            // Serverbound Chat 总数
    std::uint64_t chat_messages = 0;           // 广播的聊天消息数
    std::uint64_t chat_commands = 0;           // /命令 总数
    std::uint64_t chat_commands_unavailable = 0;  // 因命令子系统未就绪而回执的数
    std::uint64_t chat_commands_rejected = 0;     // 空命令等被拒数
    std::uint64_t chat_broadcasts = 0;         // System Chat 累计送达玩家数
    std::uint64_t chat_cancelled = 0;              // 被插件取消/丢弃的聊天数
    std::uint64_t chat_commands_cancelled = 0;     // 被插件取消的命令数
    // P0（用户实测 bug）：经 C++ → Java CommandBridge 在 tick 线程**真实执行**的命令。
    //   executed       = Java 已执行（回执已按行发回执行者）；
    //   samples/avg/max= 端到端耗时（进函数 → 回执帧写完，含等待下一个 tick 边界）；
    //   channel_ns     = JNI 往返累计（含 tick 线程真实分发时间）。
    std::uint64_t chat_commands_executed = 0;      // 真实执行成功的命令数
    std::uint64_t chat_command_samples = 0;        // e2e 采样数（每个执行一次）
    std::uint64_t chat_command_total_ns = 0;       // e2e 累计 ns
    std::uint64_t chat_command_max_ns = 0;         // e2e 单次最大 ns
    std::uint64_t chat_command_first_ns = 0;       // 首条 e2e（含命令桥冷启动：类加载/JIT）
    std::uint64_t chat_command_channel_ns = 0;     // JNI 往返（含 tick 分发）累计 ns

    // ---- fix-recv-more：本轮补齐的收包状态（全部为连接线程局部状态）----
    // 姿态：0x29 entity_action（疾跑/滑翔）+ 0x2A player_input（shift=潜行）驱动；
    // 变化时广播 Set Entity Data(0x61) 给**其他**玩家（判据 3：他人可见）。
    bool sneaking = false;
    bool sprinting = false;
    bool fall_flying = false;
    std::uint64_t entity_action_packets = 0;   // 0x29 合法包数
    std::uint64_t entity_action_applied = 0;   // 真实改变状态的动作数
    std::uint64_t state_broadcasts = 0;        // 姿态 0x61 广播次数
    std::uint64_t state_recipients = 0;        // 姿态 0x61 累计送达观察者数
    // 0x07 签名命令（客户端本地解析失败时发）：计数 + 明确回错误提示数。
    std::uint64_t signed_command_packets = 0;
    std::uint64_t signed_command_errors = 0;   // 回 System Chat 明确错误数
    // 0x04 change_gamemode（F3+N）：解析/生效/广播计数。
    std::uint64_t gamemode_change_packets = 0;
    std::uint64_t gamemode_changes = 0;
    std::uint64_t gamemode_broadcasts = 0;
    // 0x23/0x24 中键拾取。
    std::uint64_t pick_item_packets = 0;
    std::uint64_t pick_items_applied = 0;
    std::uint64_t pick_items_rejected = 0;

    // ---- N5b：命令 Tab 补全（serverbound 0x0E → clientbound 0x0F）----
    // 全部为连接线程局部状态（与 N4/N5 同模型，不需要锁）。
    std::uint64_t suggestion_requests = 0;     // 收到的合法补全请求（解析通过）
    std::uint64_t suggestions_sent = 0;        // 成功回 0x0F 的次数
    std::uint64_t suggestions_failed = 0;      // 桥不可用/JNI 失败/超限 → 忽略的次数
    std::uint64_t suggestions_limited = 0;     // 被 20 次/秒限流丢弃的次数
    std::uint64_t suggestion_total_ns = 0;     // 处理耗时累计（parse+JNI+Java+编码+帧）
    std::uint64_t suggestion_max_ns = 0;       // 单次最大处理耗时
    std::uint64_t suggestion_parse_ns = 0;     // 分段累计：请求解析
    std::uint64_t suggestion_jni_ns = 0;       // 分段累计：JNI 往返 + Java 补全 + 774 编码
    std::uint64_t suggestion_append_ns = 0;    // 分段累计：0x0F 帧打包（packet_append）
    std::uint32_t suggestion_window_count = 0; // 当前 1 s 限流窗口内已处理数
    std::chrono::steady_clock::time_point suggestion_window_start{};  // 窗口起点
    std::vector<std::uint8_t> suggestion_payload;  // payload 复用缓冲（稳态零分配）
    std::vector<jchar> suggestion_utf16;           // UTF-8→UTF-16 复用缓冲（同上）
    std::uint64_t suggestion_detail_logs = 0;  // 明细日志前 8 条（其余只进汇总）

    // ---- P0：首屏客户端状态包（declare_commands / health / experience）----
    // JVM 数据源就绪慢时延后重试；两个 bool 一旦 true 就不再调用 JNI（稳态零开销）。
    PlayClientStatePending client_state;

    bool first_log(std::int32_t id) noexcept {
        if (id < 0 || id > 127) {
            return false;
        }
        const unsigned index = static_cast<unsigned>(id) / 64U;
        const std::uint64_t bit = 1ULL << (static_cast<unsigned>(id) % 64U);
        if ((logged_ids[index] & bit) != 0) {
            return false;
        }
        logged_ids[index] |= bit;
        return true;
    }
};

// ---------------------------------------------------------------------------
//  round 143：/tp 服务端位置持久化
// ---------------------------------------------------------------------------
/** 丢弃 native 待采纳项（移动包兜底路径已采纳同一位置时避免重复采纳）。 */
void discard_pending_java_server_teleport(std::int32_t entity_id) {
    std::lock_guard<std::mutex> guard(g_java_tp_mutex);
    g_java_tp_pending.erase(entity_id);
}

/**
 * 宿主 tick 线程调用（tick_world 开头）：把 Java 推送的 /tp 位置采纳进
 * PlaySlot::position（实体池/掉落物同步/实体追踪/红石实体坐标的权威来源），并登记
 * 到 adopted 表，由该连接线程在下一个包处理前刷进 PlayRuntime::position。
 * 无待采纳项时：一次加锁 + empty 检查即返回（零 JNI、零遍历）。
 */
bool adopt_java_server_teleports_tick() {
    bool has_pending = false;
    {
        std::lock_guard<std::mutex> guard(g_java_tp_mutex);
        has_pending = !g_java_tp_pending.empty();
    }
    if (!has_pending) {
        return false;
    }
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    std::vector<std::pair<std::int32_t, AcceptorJavaServerTeleport>> pending;
    {
        std::lock_guard<std::mutex> guard(g_java_tp_mutex);
        for (auto it = g_java_tp_pending.begin(); it != g_java_tp_pending.end();) {
            bool online = false;
            for (const PlaySlotPtr& slot : slots) {
                if (slot && slot->entity_id == it->first) {
                    online = true;
                    break;
                }
            }
            if (!online) {
                it = g_java_tp_pending.erase(it);  // 玩家已离线：不保留过期位置
                continue;
            }
            pending.emplace_back(it->first, it->second);
            it = g_java_tp_pending.erase(it);
        }
    }
    bool adopted_any = false;
    for (const auto& entry : pending) {
        const PlaySlotPtr slot = play_slot_by_entity(entry.first);
        if (!slot) {
            continue;
        }
        mc::net::PlayPosition position = play_slot_position(slot);
        position.x = entry.second.x;
        position.y = entry.second.y;
        position.z = entry.second.z;
        position.yaw = static_cast<float>(entry.second.yaw);
        position.pitch = static_cast<float>(entry.second.pitch);
        play_slot_set_position(slot, position);
        {
            std::lock_guard<std::mutex> guard(g_adopted_tp_mutex);
            g_adopted_tp[entry.first] = entry.second;
            g_adopted_tp_count.store(static_cast<int>(g_adopted_tp.size()),
                                     std::memory_order_release);
        }
        adopted_any = true;
        log_net("play conn=%llu Java /tp adopted: server position -> "
                "(%.2f,%.2f,%.2f) yaw=%.1f pitch=%.1f [on tick: entity_id=%d; "
                "PlaySlot::position updated; entity pool/itemdrop/tracking now read "
                "the new position]",
                static_cast<unsigned long long>(slot->conn_index),
                entry.second.x, entry.second.y, entry.second.z, entry.second.yaw,
                entry.second.pitch, entry.first);
    }
    return adopted_any;
}

/**
 * 连接线程调用（handle_play_packet 开头，每个包一次）：把 tick 线程已采纳的 /tp
 * 位置刷进连接局部 PlayRuntime::position（移动包相对/绝对位移、交互、区块视图、
 * 位置广播都以它为基准）。无待同步项：一次 atomic 读即返回。
 */
void apply_adopted_server_teleport(PlayRuntime& runtime) {
    if (!runtime.slot) {
        return;
    }
    if (g_adopted_tp_count.load(std::memory_order_acquire) == 0) {
        return;
    }
    AcceptorJavaServerTeleport teleport;
    bool found = false;
    {
        std::lock_guard<std::mutex> guard(g_adopted_tp_mutex);
        auto it = g_adopted_tp.find(runtime.slot->entity_id);
        if (it != g_adopted_tp.end()) {
            teleport = it->second;
            g_adopted_tp.erase(it);
            g_adopted_tp_count.store(static_cast<int>(g_adopted_tp.size()),
                                     std::memory_order_release);
            found = true;
        }
    }
    if (!found) {
        return;
    }
    runtime.position.x = teleport.x;
    runtime.position.y = teleport.y;
    runtime.position.z = teleport.z;
    runtime.position.yaw = static_cast<float>(teleport.yaw);
    runtime.position.pitch = static_cast<float>(teleport.pitch);
    log_net("play conn=%llu Java /tp synced to PlayRuntime: position=(%.2f,%.2f,%.2f) "
            "yaw=%.1f pitch=%.1f (next move/interaction uses the new position)",
            static_cast<unsigned long long>(runtime.slot->conn_index), teleport.x,
            teleport.y, teleport.z, teleport.yaw, teleport.pitch);
}

// ---------------------------------------------------------------------------
//  fix-recv-more（判据 3）：玩家姿态广播（Set Entity Data 0x61 → 其他观察者）
//
//  真实客户端从**别人**视角看到的"潜行/疾跑/鞘翅"全是实体元数据；只更新服务端
//  自己的 eye_height 不会让 B 的客户端变形。这里把 runtime 的三态（sneaking /
//  sprinting / fall_flying）编码成一帧 0x61，扇出给除自己之外的所有在线 PLAY 连接
//  （玩家自己的客户端本来就知道自己的输入，vanilla 也不给 tracker 自己发元数据）。
//  线程：由各连接自己的连接线程调用；写入其他槽走每槽 write_mutex，帧边界安全。
// ---------------------------------------------------------------------------
std::uint64_t broadcast_play_player_state(const PlayRuntime& runtime) {
    if (!runtime.slot || runtime.slot->entity_id <= 0) {
        return 0;  // 还没进 PLAY / 无有效实体：绝不编造 entity id
    }
    mc::net::WriteBuffer frame;
    mc::net::append_play_set_entity_data_player_state(
        frame, runtime.slot->entity_id, runtime.sneaking, runtime.sprinting,
        runtime.fall_flying);
    if (frame.size() == 0) {
        return 0;
    }
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    std::uint64_t sent = 0;
    for (const PlaySlotPtr& slot : slots) {
        if (!slot || slot == runtime.slot) {
            continue;  // 跳过自己（vanilla 不给自己发自身实体元数据）
        }
        if (play_slot_send_frame(slot, frame)) {
            ++sent;
        }
    }
    return sent;
}

// ---------------------------------------------------------------------------
//  N4：日志限流 / 区块坐标换算
// ---------------------------------------------------------------------------
// 真实客户端 20 Hz 发移动包：位移日志前 5 条 + 每 40 条一条；拒绝日志前 10 条 +
// 每 100 条一条；区块单包明细只记前 8 条（之后只记汇总）。这样既能看到行为，
// 又不会被高频包刷爆日志。
constexpr std::uint64_t kPlayMoveAcceptLogCount = 5;
constexpr std::uint64_t kPlayMoveAcceptLogStride = 40;
constexpr std::uint64_t kPlayMoveRejectLogLimit = 10;
// PlayerMoveEvent 取消：前 10 次逐次记录（证据/排障），之后每 100 次一条（不刷日志）。
constexpr std::uint64_t kPlayMoveCancelLogLimit = 10;
constexpr std::uint64_t kPlayChunkDetailLogLimit = 8;

// 方块坐标 → 区块坐标（向下取整；x=-0.1 → -1，与 MC ChunkPos 一致）。
int block_to_chunk_coord(double value) noexcept {
    const double chunk = std::floor(value / 16.0);
    if (!(chunk > -2147483648.0 && chunk < 2147483647.0)) {
        return 0;  // 不可达：play_apply_move_player 已限制 |x|,|z| <= 3e7
    }
    return static_cast<int>(chunk);
}

// ---------------------------------------------------------------------------
//  N4：动态区块增量发送
//
//  只在中心/视距变化时调用；delta 是差集（见 play_chunk_view_update）：
//    · Set Center Chunk(0x5C)            —— 中心变了才发
//    · Chunk Batch Start(0x0C)           —— 有新区块时包一批
//    · Forget Level Chunk(0x25) × removed —— 离开视距的区块
//    · Level Chunk With Light(0x2C) × added —— 进入视距的区块
//    · Chunk Batch Finished(0x0B)         —— batch_size = added 数量
//  **流式**：每帧编码完立即发，不会把多个 54KB 区块攒在内存里。
//  失败返回 false（协议错误/连接断开），由调用方断开连接。
// ---------------------------------------------------------------------------
bool send_play_chunk_delta(std::uint64_t conn_index, PlayRuntime& runtime,
                           bool center_changed, const mc::net::PlayChunkDelta& delta,
                           std::string& err) {
    if (!runtime.slot) {
        err = "play: chunk delta requested before player slot registration";
        return false;
    }
    if (!center_changed && delta.added.empty() && delta.removed.empty()) {
        return true;
    }
    // B2：区块数据来自本连接当前维度的 store（overworld 用全局/TLS 当前 store）。
    mc_chunk_store* store = mc_store_dimension_store(runtime.dimension);
    if (store == nullptr) store = mc_store_current();
    mc::net::WriteBuffer frame;
    if (!delta.added.empty()) {
        frame.reserve(mc::net::kPlayChunkPayloadMaxBytes + 64);
    }

    if (center_changed) {
        frame.clear();
        mc::net::append_play_set_center_chunk_coords(frame, runtime.chunk_view.center_cx,
                                                     runtime.chunk_view.center_cz);
        if (!play_slot_send_frame(runtime.slot, frame)) {
            err = "play: send Set Center Chunk failed";
            return false;
        }
        ++runtime.chunk_center_updates;
    }

    // 有新区块时先开一批（vanilla：Chunk Batch Start -> Chunk Data… -> Finished）。
    // Forget 不属于任何批，夹在 Batch Start 与 Chunk Data 之间（顺序不影响语义）。
    // MCCHAJIAN_CHUNK_BATCH=0 时与首屏一样整对不发（对齐 Paper 抓包）。
    if (chunk_batch_enabled() && !delta.added.empty()) {
        frame.clear();
        mc::net::append_play_chunk_batch_start(frame);
        if (!play_slot_send_frame(runtime.slot, frame)) {
            err = "play: send Chunk Batch Start failed";
            return false;
        }
    }

    for (const auto& coord : delta.removed) {
        frame.clear();
        mc::net::append_play_forget_level_chunk(frame, coord.first, coord.second);
        if (!play_slot_send_frame(runtime.slot, frame)) {
            err = "play: send Forget Level Chunk failed";
            return false;
        }
        ++runtime.chunk_forgets;
        if (runtime.chunk_detail_logs < kPlayChunkDetailLogLimit) {
            ++runtime.chunk_detail_logs;
            log_net_hot("play conn=%llu Forget Level Chunk(0x%X) (%d,%d) [离开视距]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(kPlayClientboundForgetLevelChunk), coord.first,
                    coord.second);
        }
    }

    if (!delta.added.empty()) {
        std::int32_t batch_size = 0;
        for (const auto& coord : delta.added) {
            frame.clear();
            bool loaded = false;
            if (!mc::net::append_play_chunk_data(frame, store, coord.first, coord.second,
                                                 runtime.chunk_scratch, &loaded, err)) {
                return false;
            }
            if (!play_slot_send_frame(runtime.slot, frame)) {
                err = "play: send Level Chunk With Light failed at (" +
                      std::to_string(coord.first) + "," + std::to_string(coord.second) +
                      ")";
                return false;
            }
            ++batch_size;
            ++runtime.chunk_sends;
            if (runtime.chunk_detail_logs < kPlayChunkDetailLogLimit) {
                ++runtime.chunk_detail_logs;
                log_net_hot("play conn=%llu Level Chunk With Light(0x%X) (%d,%d) %s "
                        "[进入视距]",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(kPlayClientboundChunkData), coord.first,
                        coord.second, loaded ? "from store" : "all-air");
            }
        }
        // MCCHAJIAN_CHUNK_BATCH=0 时同样不发 Finished（与 Start 成对关闭）。
        if (chunk_batch_enabled()) {
            frame.clear();
            mc::net::append_play_chunk_batch_finished(frame, batch_size);
            if (!play_slot_send_frame(runtime.slot, frame)) {
                err = "play: send Chunk Batch Finished failed";
                return false;
            }
        }
    }

    log_net_hot("play conn=%llu chunk view delta: center=(%d,%d) view_distance=%d "
            "center_changed=%d -> Forget Level Chunk(0x%X)x%zu + Level Chunk "
            "With Light(0x%X)x%zu + Chunk Batch Finished(0x%X) | chunk_batch=%d "
            "tracked=%zu (incremental, no full resend)",
            static_cast<unsigned long long>(conn_index), runtime.chunk_view.center_cx,
            runtime.chunk_view.center_cz, runtime.chunk_view.view_distance,
            center_changed ? 1 : 0, static_cast<unsigned>(kPlayClientboundForgetLevelChunk),
            delta.removed.size(), static_cast<unsigned>(kPlayClientboundChunkData),
            delta.added.size(), static_cast<unsigned>(kPlayClientboundChunkBatchFinished),
            chunk_batch_enabled() ? 1 : 0, runtime.chunk_view.sent.size());
    return true;
}

// ---------------------------------------------------------------------------
//  N4：处理 Serverbound Move Player（0x1D / 0x1E / 0x1F / 0x20）
//
//  流程：解析（严格长度）→ 防作弊校验（有限值/世界边界/单包位移 ≤100 格）
//        → 更新连接局部位置 → 广播 Teleport Entity 给其它玩家（自己不发）
//        → 跨区块边界时按差集发 Forget/LevelChunk 并更新 Set Center Chunk。
//  返回值：false = 协议错误（截断/长度不符 → 断开）；作弊包只拒绝、不断开。
// ---------------------------------------------------------------------------
bool handle_play_move(std::uint64_t conn_index, const mc::net::PacketView& packet,
                      PlayRuntime& runtime, std::string& why) {
    mc::net::PlayMovePacket move;
    if (!mc::net::parse_play_move_player(packet, move, why)) {
        // 长度/字段截断属于协议错误：断开该连接（进程与其他连接不受影响）。
        return false;
    }
    ++runtime.move_packets;

    // fix-command-visual：Java 侧 /tp 的服务端权威位置采纳。
    //   Java 已经发 Synchronize Player Position(0x46) 让客户端就位，但 C++ 连接局部
    //   权威位置（PlayRuntime::position）与 PlaySlot::position 还是旧点 → 不采纳的话
    //   客户端从新位置发来的这一包会被"单包位移 ≤100 格"校验判作弊丢弃，服务端就
    //   永远停在旧位置（区块中心/其它玩家看到的坐标全错）。
    //   只在"大跳"（单包位移 > kServerTeleportPullDistance）时才问 Java：正常移动每包
    //   < 2 格 → 热路径零 JNI；/tp 之后客户端必发位置包（0x46 改了它的位置），所以
    //   采纳一定发生在这一包上，随后同一包的区块增量/广播逻辑自动补齐 Set Center Chunk。
    if (runtime.slot && move.has_position) {
        const double jump_x = move.x - runtime.position.x;
        const double jump_y = move.y - runtime.position.y;
        const double jump_z = move.z - runtime.position.z;
        const double jump = std::sqrt(jump_x * jump_x + jump_y * jump_y + jump_z * jump_z);
        if (jump > kServerTeleportPullDistance) {
            double teleport[5] = {0.0, 0.0, 0.0, 0.0, 0.0};
            if (server_sync_take_teleport(runtime.slot->entity_id, teleport)) {
                runtime.position.x = teleport[0];
                runtime.position.y = teleport[1];
                runtime.position.z = teleport[2];
                runtime.position.yaw = static_cast<float>(teleport[3]);
                runtime.position.pitch = static_cast<float>(teleport[4]);
                // PlaySlot::position 是宿主 tick 线程（实体池同步/拾取坐标）读的权威值。
                play_slot_set_position(runtime.slot, runtime.position);
                // round 143：移动包先于 tick 采纳时，丢弃 native 待采纳项避免重复采纳。
                discard_pending_java_server_teleport(runtime.slot->entity_id);
                ++runtime.server_teleports;
                log_net("play conn=%llu Java /tp adopted: server position -> "
                        "(%.2f,%.2f,%.2f) yaw=%.1f pitch=%.1f (client already got "
                        "Synchronize Player Position(0x%X); chunk center delta follows "
                        "in this move packet) [server_teleports=%llu]",
                        static_cast<unsigned long long>(conn_index),
                        runtime.position.x, runtime.position.y, runtime.position.z,
                        static_cast<double>(runtime.position.yaw),
                        static_cast<double>(runtime.position.pitch),
                        static_cast<unsigned>(mc::net::kPlayClientboundSyncPosition),
                        static_cast<unsigned long long>(runtime.server_teleports));
            } else {
                ++runtime.server_teleport_misses;
                if (runtime.server_teleport_misses <= 3) {
                    log_net("play conn=%llu large movement (%.2f blocks > %.2f) but "
                            "no pending server teleport from Java "
                            "[server_teleport_misses=%llu]",
                            static_cast<unsigned long long>(conn_index), jump,
                            kServerTeleportPullDistance,
                            static_cast<unsigned long long>(runtime.server_teleport_misses));
                }
            }
        }
    }

    // 审计 §1.11 修复：先留"写前"服务端位置快照。PlayerMoveEvent 取消时用它回退
    // 服务端局部位置（后续广播/区块/校验都只能看到旧位置 = 玩家原地不动）。
    const mc::net::PlayPosition position_before = runtime.position;
    const mc::net::PlayMoveResult result =
        mc::net::play_apply_move_player(runtime.position, move);
    if (result.status != mc::net::PlayMoveStatus::accepted) {
        ++runtime.move_rejected;
        if (runtime.move_rejected <= kPlayMoveRejectLogLimit ||
            runtime.move_rejected % 100 == 0) {
            log_net_hot("play conn=%llu movement rejected (packet id=%s): %s "
                    "[rejected_total=%llu; server position unchanged]",
                    static_cast<unsigned long long>(conn_index),
                    packet_id_text(packet.id).c_str(), result.reason.c_str(),
                    static_cast<unsigned long long>(runtime.move_rejected));
        }
        return true;  // 拒绝这一包，连接保留（不信任客户端坐标）
    }
    ++runtime.move_accepted;
    // L-P2-04：Java PlayerRegistry.onMove —— 真实服务端位置/朝向写进该玩家**自己的**
    // C++ 实体池槽（0 JNI Java 侧），因此两个玩家的 getLocation() 互不影响。
    // 启动窗口内 onJoin 被跳过（JVM 尚未创建）的兜底重试也放在这里：此刻 JVM 一定
    // 已创建（否则客户端根本进不到 PLAY 移动包）。
    //
    // 审计 §1.11（P1）：onMove 现在**同步派发 PlayerMoveEvent 并返回是否取消**（与
    // CraftBukkit handleMovePlayer 一致）。取消 = 权威语义"玩家原地不动"：
    //   1) Java 侧已把该玩家实体池槽坐标回滚到写前位置；
    //   2) 这里回退服务端局部位置 runtime.position；
    //   3) 不发位置广播、不更新区块视图、不上报宿主原生玩家事件；
    //   4) 发 Teleport Entity(0x7B)（绝对坐标、deltaMovement=0）把客户端拉回原位置，
    //      否则客户端本地预测会继续漂移。
    bool move_event_cancelled = false;
    if (runtime.slot) {
        if (!runtime.player_java_registered) {
            runtime.player_java_registered = player_registry_on_join(
                runtime.slot->entity_id, runtime.slot->name, runtime.slot->uuid,
                runtime.position.x, runtime.position.y, runtime.position.z, runtime.gamemode,
                runtime.position.yaw, runtime.position.pitch);
            if (runtime.player_java_registered) {
                runtime.recipe_book_restore_ok =
                    player_registry_apply_saved_recipe_book(runtime.slot->entity_id);
                if (runtime.recipe_book_restore_ok) {
                    player_registry_on_play_ready(runtime.slot->entity_id);
                }
            }
            log_net("play conn=%llu player registry retry on first move: entity_id=%d "
                    "onJoin=%s",
                    static_cast<unsigned long long>(conn_index), runtime.slot->entity_id,
                    runtime.player_java_registered ? "registered" : "still-skipped");
        }
        move_event_cancelled = player_registry_on_move(
            runtime.slot->entity_id, runtime.position.x, runtime.position.y,
            runtime.position.z, runtime.position.yaw, runtime.position.pitch);
        if (!move_event_cancelled && !runtime.got_first_move) {
            // 证据行（每连接仅一次）：证明 Java 侧 onMove upcall 真的被真实移动包调用，
            // 且坐标写的是该玩家自己的池槽（不是共享位置）。
            log_net("play conn=%llu player registry: onMove entity_id=%d first accepted "
                    "move pos=(%.2f,%.2f,%.2f) yaw=%.1f pitch=%.1f (own pool slot)",
                    static_cast<unsigned long long>(conn_index),
                    runtime.slot->entity_id, runtime.position.x, runtime.position.y,
                    runtime.position.z, static_cast<double>(runtime.position.yaw),
                    static_cast<double>(runtime.position.pitch));
        }
    }

    if (move_event_cancelled) {
        ++runtime.move_cancelled;
        // 服务端权威位置回退到写前值（Java 侧实体池槽已由 onMove 回滚）。
        const double predicted_x = runtime.position.x;
        const double predicted_y = runtime.position.y;
        const double predicted_z = runtime.position.z;
        runtime.position = position_before;
        // 回拉客户端：0x7B Teleport Entity（自己的 entity_id；绝对坐标、deltaMovement=0）。
        mc::net::WriteBuffer correction;
        mc::net::append_play_teleport_entity(correction, runtime.slot->entity_id,
                                             position_before);
        if (!play_slot_send_frame(runtime.slot, correction)) {
            why = "play: Teleport Entity(0x7B) PlayerMoveEvent correction send failed";
            return false;  // 写 socket 失败 = 连接错误（与其他发送失败同语义）
        }
        ++runtime.move_event_corrections;
        if (runtime.move_cancelled <= kPlayMoveCancelLogLimit ||
            runtime.move_cancelled % 100 == 0) {
            log_net("play conn=%llu PlayerMoveEvent CANCELLED by plugin: entity_id=%d "
                    "server pos kept=(%.2f,%.2f,%.2f) yaw=%.1f pitch=%.1f (client "
                    "predicted=(%.2f,%.2f,%.2f)) -> entity pool reverted + Teleport "
                    "Entity(0x%X) correction sent [cancelled_total=%llu]",
                    static_cast<unsigned long long>(conn_index),
                    runtime.slot->entity_id, runtime.position.x, runtime.position.y,
                    runtime.position.z, static_cast<double>(runtime.position.yaw),
                    static_cast<double>(runtime.position.pitch), predicted_x, predicted_y,
                    predicted_z, static_cast<unsigned>(kPlayClientboundTeleportEntity),
                    static_cast<unsigned long long>(runtime.move_cancelled));
        }
        return true;  // 取消：不广播、不更新区块视图、不上报宿主原生玩家事件
    }

    // 原生玩家事件（v1.2）：把**被接受且未被插件取消**的真实坐标上报宿主
    // （tick 线程写实体池/派发）。取消的移动绝不进入宿主实体池。
    astrium_player_move(runtime.slot, runtime.position.x, runtime.position.y,
                        runtime.position.z);

    if (!runtime.got_first_move || runtime.move_accepted <= kPlayMoveAcceptLogCount ||
        runtime.move_accepted % kPlayMoveAcceptLogStride == 0) {
        log_net_hot("play conn=%llu Move Player(%s) pos=(%.2f,%.2f,%.2f) yaw=%.1f "
                "pitch=%.1f on_ground=%d step=%.2f accepted=%llu",
                static_cast<unsigned long long>(conn_index),
                packet_id_text(packet.id).c_str(), runtime.position.x, runtime.position.y,
                runtime.position.z, static_cast<double>(runtime.position.yaw),
                static_cast<double>(runtime.position.pitch),
                runtime.position.on_ground ? 1 : 0, result.step,
                static_cast<unsigned long long>(runtime.move_accepted));
        runtime.got_first_move = true;
    }

    // 位置同步：Pos / PosRot / Rot 才广播；StatusOnly 只有 onGround 变化，不广播。
    if (move.has_position || move.has_rotation) {
        const std::uint64_t recipients =
            broadcast_play_position(runtime.slot, runtime.position);
        if (recipients > 0) {
            ++runtime.position_broadcasts;
            runtime.position_recipients += recipients;
            if (runtime.position_broadcasts <= kPlayMoveAcceptLogCount) {
                log_net_hot("play conn=%llu Teleport Entity(0x%X) entity_id=%d "
                        "pos=(%.2f,%.2f,%.2f) -> %llu other player(s)",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(kPlayClientboundTeleportEntity),
                        runtime.slot ? runtime.slot->entity_id : -1, runtime.position.x,
                        runtime.position.y, runtime.position.z,
                        static_cast<unsigned long long>(recipients));
            }
        }
    }

    // 动态区块：只有位置包会跨区块（旋转包不会）。
    if (move.has_position) {
        const int cx = block_to_chunk_coord(runtime.position.x);
        const int cz = block_to_chunk_coord(runtime.position.z);
        const bool center_changed =
            (cx != runtime.chunk_view.center_cx || cz != runtime.chunk_view.center_cz);
        if (center_changed) {
            const int old_cx = runtime.chunk_view.center_cx;
            const int old_cz = runtime.chunk_view.center_cz;
            const std::int32_t view_distance = runtime.chunk_view.view_distance;
            mc::net::PlayChunkDelta delta;
            mc::net::play_chunk_view_update(runtime.chunk_view, cx, cz, view_distance,
                                            delta);
            ++runtime.chunk_view_updates;
            log_net_hot("play conn=%llu crossed chunk boundary (%d,%d) -> (%d,%d) "
                    "view_distance=%d: +%zu new / -%zu old chunk(s) (incremental)",
                    static_cast<unsigned long long>(conn_index), old_cx, old_cz, cx, cz,
                    view_distance, delta.added.size(), delta.removed.size());
            if (!send_play_chunk_delta(conn_index, runtime, true, delta, why)) {
                return false;
            }
        }
    }
    return true;
}


// ---------------------------------------------------------------------------
//  A1/A2/A3（R4 真 bug 修复）：动作前的有效游戏模式 / 容器 GUI / 方块交互
//
//  为什么在 acceptor 层：破块/放块/交互都在这条连接线程的权威路径上；gamemode 的
//  会话默认值来自 Join Game 的 PlaySession（`mc::net::play_join_game_*` 写入
//  PlayRuntime::gamemode），/gamemode 在 Java 侧改了 McPlayer 的真实模式后由
//  fix-command-visual 的 Bootstrap.pullGameModeSync() 回同步（这里每次动作前拉一次，
//  只在 version 变新时采纳，零额外分支）。
// ---------------------------------------------------------------------------
std::int32_t refresh_runtime_gamemode(PlayRuntime& runtime, std::uint64_t conn_index) {
    if (!runtime.slot || runtime.slot->entity_id <= 0) {
        return runtime.gamemode;
    }
    const std::int64_t packed = server_sync_pull_gamemode(runtime.slot->entity_id);
    if (packed < 0) {
        return runtime.gamemode;  // JNI/类不可用：保持会话模式（Join Game 值）
    }
    const std::int64_t version = packed >> 8;
    const std::int32_t pulled = static_cast<std::int32_t>(packed & 0xFF);
    if (version > runtime.java_gamemode_version) {
        runtime.java_gamemode_version = version;
        runtime.java_gamemode = pulled;
        if (pulled >= 0 && pulled <= 3 && pulled != runtime.gamemode) {
            const std::int32_t previous = runtime.gamemode;
            runtime.gamemode = pulled;
            runtime.slot->gamemode = pulled;
            ++server_sync_jni().gamemode_overrides;
            log_net("play conn=%llu gamemode sync before block action: %d -> %d "
                    "(Java McPlayer.setGameMode authoritative; drop/consume uses it)",
                    static_cast<unsigned long long>(conn_index), previous, pulled);
        }
    }
    return runtime.gamemode;
}

// 仓库锁外编码独立快照。双箱窗口 0..26 = RIGHT、27..53 = LEFT，
// 54..80 = 主背包、81..89 = 快捷栏；其他窗口继续采用自身的容器槽数。
bool encode_stored_window(StoredWindow& view) {
    if (!inventory_jni_ensure()) return false;
    auto& jni = inventory_jni();
    if (!jni.encode_stored_stack) return false;
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (!env) return false;
    struct Detach {
        InventoryJni& jni;
        bool attached;
        ~Detach() { inventory_detach(jni, attached); }
    } detach{jni, attached};
    auto& descriptors = view.descriptors;
    // task-193：菜单类型优先按 BE kind 判定（hopper 5 槽 / dispenser·dropper 9 槽），
    // 其余沿用既有按槽数判定（furnace 3 / crafting 10 / chest 27）。
    // B1b：附魔台等非 BE 菜单由 forced_menu 显式指定（2 槽与 furnace 无关）。
    if (view.forced_menu != container_slots::MenuKind::inventory) {
        descriptors.menu = view.forced_menu;
    } else {
        const auto stored_kind = view.storage.kind;
        if (stored_kind == mc::containers::Kind::brewing_stand) {
            descriptors.menu = container_slots::MenuKind::brewing;
        } else if (stored_kind == mc::containers::Kind::hopper) {
            descriptors.menu = container_slots::MenuKind::hopper;
        } else if (stored_kind == mc::containers::Kind::dispenser ||
                   stored_kind == mc::containers::Kind::dropper) {
            descriptors.menu = container_slots::MenuKind::dispenser;
        } else if (stored_kind == mc::containers::Kind::furnace ||
                   stored_kind == mc::containers::Kind::blast_furnace ||
                   stored_kind == mc::containers::Kind::smoker ||
                   view.storage.slot_count == 3) {
            descriptors.menu = container_slots::MenuKind::furnace;
        } else if (view.storage.slot_count == mc::net::kPlaySmithingContainerSlots) {
            descriptors.menu = container_slots::MenuKind::smithing;
        } else if (view.storage.slot_count == mc::net::kPlayStonecutterContainerSlots) {
            descriptors.menu = container_slots::MenuKind::stonecutter;
        } else if (view.storage.slot_count == 10) {
            descriptors.menu = container_slots::MenuKind::crafting;
        } else if (view.storage.slot_count == 5) {
            descriptors.menu = container_slots::MenuKind::hopper;
        } else if (view.storage.slot_count == 9) {
            descriptors.menu = container_slots::MenuKind::dispenser;
        } else {
            descriptors.menu = container_slots::MenuKind::chest;
        }
    }
    descriptors.top_count = view.top_count();
    if (descriptors.top_count < 0 || descriptors.top_count > container_slots::kMaxTopSlots) return false;
    // Reset cached top descriptors/patches: an emptied slot must not keep the previous
    // stack in descriptors.top (otherwise the resync frame shows a ghost item).
    for (int slot = 0; slot < descriptors.top_count; ++slot) {
        descriptors.top[slot] = container_slots::Stack{};
        view.patches[slot].clear();
    }
    const auto encode = [&](int index) {
        const auto& stack = view.top(index);
        if (stack.count == 0) return true;
        if (stack.payload.size() > 2 * 1024 * 1024 || env->PushLocalFrame(3) < 0) return false;
        struct LocalFrame {
            JNIEnv* env;
            ~LocalFrame() { env->PopLocalFrame(nullptr); }
        } frame{env};
        const auto id = env->NewStringUTF(stack.id.c_str());
        if (!id) return false;
        const auto payload = env->NewByteArray(static_cast<jsize>(stack.payload.size()));
        if (!payload) return false;
        if (!stack.payload.empty()) {
            env->SetByteArrayRegion(payload, 0, static_cast<jsize>(stack.payload.size()),
                                    reinterpret_cast<const jbyte*>(stack.payload.data()));
            if (env->ExceptionCheck()) return false;
        }
        const auto result = static_cast<jbyteArray>(env->CallStaticObjectMethod(
            jni.cls, jni.encode_stored_stack, id, static_cast<jint>(stack.count), payload));
        if (env->ExceptionCheck() || !result) return false;
        constexpr jsize kHeaderSize = 6;
        const auto size = env->GetArrayLength(result);
        if (size < kHeaderSize + 2) return false;
        std::array<std::uint8_t, kHeaderSize> header;
        env->GetByteArrayRegion(result, 0, kHeaderSize, reinterpret_cast<jbyte*>(header.data()));
        if (env->ExceptionCheck()) return false;
        auto& patch = view.patches[index];
        patch.resize(static_cast<std::size_t>(size - kHeaderSize));
        env->GetByteArrayRegion(result, kHeaderSize, size - kHeaderSize,
                                reinterpret_cast<jbyte*>(patch.data()));
        if (env->ExceptionCheck()) return false;
        auto& description = descriptors.top[index];
        const int traits = (header[3] << 8) | header[4];
        description.item_id = (header[0] << 8) | header[1];
        description.count = stack.count;
        description.max_count = header[2];
        description.equipment = static_cast<container_slots::Equipment>(traits & 0xff);
        description.stackable = (traits & container_tx::kStackable) != 0;
        description.empty_bucket = (traits & container_tx::kEmptyBucket) != 0;
        description.custom_pickup = (traits & container_tx::kCustomPickup) != 0;
        if (!stack.payload.empty()) {
            description.components = container_slots::Components::known;
            // Equality of the full disk payload is sufficient for equality of the components.
            description.component_identity = static_cast<std::uint64_t>(index + 1);
            for (int previous = 0; previous < index; ++previous) {
                const auto& other = view.top(previous);
                if (stack.id == other.id && stack.payload == other.payload) {
                    description.component_identity = descriptors.top[previous].component_identity;
                    break;
                }
            }
        }
        return true;
    };
    for (int slot = 0; slot < descriptors.top_count; ++slot) {
        if (!encode(slot)) {
            inventory_jni_note_exception(env, "encodeStoredStack");
            return false;
        }
    }
    return true;
}

// Reuse the exact same Java disk -> registry/stream projection for the cursor.
// This is an encoding scratch view, never a second store of inventory contents.
bool encode_menu_cursor(const mc::containers::Stack& cursor, StoredWindow& view) {
    view.storage.slot_count = 1;
    view.storage.slots[0] = cursor;
    if (!encode_stored_window(view)) return false;
    auto& descriptor = view.descriptors.top[0];
    if (!cursor.payload.empty()) descriptor.component_identity = container_slots::kMaxTopSlots + 1;
    return !descriptor.empty();
}

// 在提交前为临时输入、光标和快捷取出尾数预留掉落实体。失败则整个事务不生效。
bool reserve_menu_drops(InventoryClickRequest& request) {
    if (!request.cutter && !request.smithing && !request.enchanting && !request.anvil &&
        request.snapshot.menu != container_slots::MenuKind::brewing &&
        request.snapshot.menu != container_slots::MenuKind::chest) return true;
    const auto& p = request.position;
    const auto reserve = [&](auto& batch, const mc_itemdrop_batch_entry& drop) {
        batch = std::make_unique<mc_itemdrop_batch>();
        return batch->reserve(p.x + 0.5, p.y + 0.5, p.z + 0.5, &drop, 1) == MC_ITEMDROP_OK;
    };
    const auto reserve_stack = [&](auto& batch, const mc::containers::Stack& stack) {
        StoredWindow view;
        if (!encode_menu_cursor(stack, view)) return false;
        const auto& patch = view.patches[0];
        const auto size = stack.payload.empty() ? 0u : static_cast<std::uint32_t>(patch.size());
        return reserve(batch, {view.descriptors.top[0].item_id, stack.count,
                               size ? patch.data() : nullptr, size});
    };
    if (request.smithing) {
        for (std::size_t i = 0; i < request.slot_edit_count; ++i) {
            const auto& edit = (*request.slot_edits)[i];
            if (edit.slot < 0 || edit.slot > mc::smithing::kResult) return false;
            if (edit.slot == mc::smithing::kResult) {
                if (edit.after.count) return false;
                continue;
            }
            if (edit.after.count && !reserve_stack(request.next_smithing_drops[edit.slot], edit.after))
                return false;
        }
    } else if (request.cutter) {
        for (std::size_t i = 0; i < request.slot_edit_count; ++i) {
            const auto& edit = (*request.slot_edits)[i];
            if (edit.slot == 0 && edit.after.count && !reserve_stack(request.next_input_drop, edit.after))
                return false;
        }
        const auto& overflow = request.prepared.transaction.drop.after;
        if (!overflow.empty() && !reserve(request.overflow_drop, {overflow.item_id, overflow.count, nullptr, 0}))
            return false;
    } else if (request.enchanting) {
        // 附魔台输入槽不是独立库存（物品始终在窗口状态里）；只有交换/回退溢出会掉落。
        const auto& overflow = request.prepared.transaction.drop.after;
        if (!overflow.empty() && !reserve(request.overflow_drop, {overflow.item_id, overflow.count, nullptr, 0}))
            return false;
    } else if (request.anvil) {
        // 铁砧同理：左/右输入存窗口状态，溢出/光标丢弃走原子预留。
        const auto& overflow = request.prepared.transaction.drop.after;
        if (!overflow.empty() && !reserve(request.overflow_drop, {overflow.item_id, overflow.count, nullptr, 0}))
            return false;
    }
    return !request.next_cursor.count || (request.cursor && request.next_cursor == *request.cursor) ||
           reserve_stack(request.next_cursor_drop, request.next_cursor);
}

// Closing, replacing or disconnecting a window must settle the carried item once,
// before player data is saved. A full inventory falls back to an atomic item drop.
bool settle_menu_stack(PlayRuntime& runtime, mc::containers::Stack& cursor,
                       std::unique_ptr<mc_itemdrop_batch>& fallback) {
    if (cursor.count == 0) return true;
    if (!runtime.slot || !inventory_jni_ensure()) {
        if (!fallback) return false;
        fallback->publish();
        fallback.reset();
        cursor = {};
        return true;
    }
    auto& jni = inventory_jni();
    bool attached = false;
    bool returned = false;
    if (jni.return_menu_cursor) {
        if (auto* env = inventory_attach(jni, attached)) {
            const auto id = env->NewStringUTF(cursor.id.c_str());
            const auto size = static_cast<jsize>(cursor.payload.size());
            const auto data = id ? env->NewByteArray(size) : nullptr;
            if (data && size) env->SetByteArrayRegion(data, 0, size,
                    reinterpret_cast<const jbyte*>(cursor.payload.data()));
            if (data && !env->ExceptionCheck()) {
                returned = env->CallStaticBooleanMethod(jni.cls, jni.return_menu_cursor,
                    runtime.slot->entity_id, id, cursor.count, data) == JNI_TRUE;
            }
            inventory_jni_note_exception(env, "returnMenuCursor");
            if (data) env->DeleteLocalRef(data);
            if (id) env->DeleteLocalRef(id);
            inventory_detach(jni, attached);
        }
    }
    if (fallback) {
        if (!returned) fallback->publish();
        fallback.reset();
    } else if (!returned) {
        StoredWindow view;
        if (!encode_menu_cursor(cursor, view)) return false;
        const auto& patch = view.patches[0];
        const mc_itemdrop_batch_entry drop{view.descriptors.top[0].item_id, cursor.count,
            patch.data(), static_cast<std::uint32_t>(patch.size())};
        mc_itemdrop_batch drops;
        const auto& p = runtime.position;
        if (drops.reserve(p.x, p.y + 0.5, p.z, &drop, 1) != MC_ITEMDROP_OK) return false;
        drops.publish();
    }
    cursor = {};
    return true;
}

bool settle_menu_items(PlayRuntime& runtime) {
    if (!settle_menu_stack(runtime, runtime.menu_cursor, runtime.cursor_drop)) return false;
    if (runtime.open_window_kind == kOpenWindowSmithing) {
        auto& table = runtime.smithing;
        for (int i = 0; i < mc::smithing::kResult; ++i) {
            if (!settle_menu_stack(runtime, table.inputs[i], table.drops[i])) return false;
        }
        table = {};
        return true;
    }
    if (runtime.open_window_kind == kOpenWindowEnchanting) {
        // B1b：附魔台关闭/失效时把槽 0 物品与槽 1 青金石退还玩家（满则掉落）。
        std::unique_ptr<mc_itemdrop_batch> fallback;
        if (!settle_menu_stack(runtime, runtime.enchanting.item, fallback)) return false;
        if (!settle_menu_stack(runtime, runtime.enchanting.lapis, fallback)) return false;
        runtime.enchanting = {};
        return true;
    }
    if (runtime.open_window_kind == kOpenWindowAnvil) {
        // B1b：铁砧关闭/失效时退还左/右输入（结果槽是派生预览，不持有物品）。
        std::unique_ptr<mc_itemdrop_batch> fallback;
        if (!settle_menu_stack(runtime, runtime.anvil.left, fallback)) return false;
        if (!settle_menu_stack(runtime, runtime.anvil.right, fallback)) return false;
        runtime.anvil = {};
        return true;
    }
    if (runtime.open_window_kind != kOpenWindowStonecutter) return true;
    if (!settle_menu_stack(runtime, runtime.cutter.input, runtime.cutter.input_drop)) return false;
    runtime.cutter.selected = -1;
    return true;
}

bool append_stored_window(WriteBuffer& frame, int entity, int window, int state,
                          const StoredWindow& contents, const mc::net::PlayInventoryItem* inv,
                          const mc::containers::Stack* cursor = nullptr) {
    constexpr int max_window_slots = container_slots::kMaxTopSlots + 36;
    mc::net::PlayInventoryItem items[max_window_slots] = {};
    std::int32_t local_slots[max_window_slots];
    const auto storage_slots = contents.top_count();
    if (storage_slots < 0 || storage_slots > container_slots::kMaxTopSlots) return false;
    const auto window_slots = storage_slots + 36;
    build_container_window_slots(inv, storage_slots, window_slots, items, local_slots);
    for (int slot = 0; slot < storage_slots; ++slot) {
        const auto& stack = contents.descriptors.top[slot];
        items[slot] = {stack.count, stack.item_id};
    }
    WriteBuffer carried;
    if (cursor && cursor->count > 0) {
        StoredWindow view;
        if (!encode_menu_cursor(*cursor, view)) return false;
        carried.append_varint(cursor->count);
        carried.append_varint(view.descriptors.top[0].item_id);
        carried.append(view.patches[0].data(), view.patches[0].size());
    }
    mc::net::append_play_stored_window_contents(frame, entity, window, state, items, local_slots,
        static_cast<std::size_t>(window_slots),
        std::span(contents.patches).first(static_cast<std::size_t>(storage_slots)),
        std::span(carried.data(), carried.size()));
    if (contents.storage.kind == mc::containers::Kind::brewing_stand) {
        mc::net::append_play_container_set_data(frame, window, 0, contents.storage.brew_time);
        mc::net::append_play_container_set_data(frame, window, 1, contents.storage.brew_fuel);
    }
    return true;
}

// Publish this connection's open furnace window to the tick thread (locked small copy).
void publish_furnace_window(PlayRuntime& runtime, std::int32_t window_id,
                            std::int32_t x, std::int32_t y, std::int32_t z,
                            std::int32_t state) {
    if (!runtime.slot) return;
    std::lock_guard<std::mutex> guard(runtime.slot->furnace_window_mutex);
    runtime.slot->furnace_window_id = window_id;
    runtime.slot->furnace_window_x = x;
    runtime.slot->furnace_window_y = y;
    runtime.slot->furnace_window_z = z;
    runtime.slot->furnace_window_state = state;
}

void update_furnace_window_state(PlayRuntime& runtime, std::int32_t state) {
    if (!runtime.slot) return;
    std::lock_guard<std::mutex> guard(runtime.slot->furnace_window_mutex);
    if (runtime.slot->furnace_window_id != 0) {
        runtime.slot->furnace_window_state = state;
    }
}

void clear_furnace_window(PlayRuntime& runtime) {
    if (!runtime.slot) return;
    std::lock_guard<std::mutex> guard(runtime.slot->furnace_window_mutex);
    runtime.slot->furnace_window_id = 0;
    runtime.slot->furnace_window_state = 1;
}

bool open_chest_window(PlayRuntime& runtime, std::uint64_t conn_index,
                       const mc::net::PlayUseItemOn& use, std::uint32_t chest_state) {
    if (!runtime.slot || runtime.slot->entity_id <= 0) {
        return false;
    }
    if (!settle_menu_items(runtime)) return false;
    mc::net::PlayInventoryItem inv[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(inv)) {
        log_net("play conn=%llu chest GUI: inventory bridge not ready -> window NOT "
                "opened (interaction still consumed; no block placed, no item consumed)",
                static_cast<unsigned long long>(conn_index));
        return false;
    }
    // 窗口 id 从 1 起（0 = 玩家背包 InventoryMenu）；每次打开递增，避免复用产生
    // 客户端"同 id 窗口已存在"的状态机歧义。
    std::int32_t window_id = runtime.next_window_id;
    if (window_id < 1 || window_id > 100) {
        window_id = 1;
    }
    runtime.next_window_id = (window_id >= 100) ? 1 : (window_id + 1);

    const auto kind = mc::containers::kind_of_state(chest_state);
    StoredWindow contents;
    const auto status = mc::containers::read_chest(mc_store_current(), {use.x, use.y, use.z}, kind,
                                                   contents.chest, contents.storage, contents.second);
    if (status != mc::containers::Status::ok || !encode_stored_window(contents)) {
        log_net_hot("play conn=%llu chest unavailable: position=(%d,%d,%d) storage status=%d",
                    static_cast<unsigned long long>(conn_index), use.x, use.y, use.z,
                    static_cast<int>(status));
        return false;
    }

    WriteBuffer frame;
    constexpr std::int32_t kGeneric9x6 = 5;  // MenuType.java: generic_9x1..generic_9x6
    // B1a：木桶 = generic_9x3 / container.barrel；潜影盒 = MenuType 20 / container.shulkerBox。
    const bool barrel = kind == mc::containers::Kind::barrel;
    const bool shulker = kind == mc::containers::Kind::shulker_box;
    constexpr std::int32_t kShulkerBoxMenuType = 20;  // MenuType.java 注册序号：SHULKER_BOX
    const auto type = contents.second ? kGeneric9x6
        : (shulker ? kShulkerBoxMenuType : mc::net::kPlayMenuTypeGeneric9x3);
    const char* const title = contents.second ? "container.chestDouble"
        : (barrel ? "container.barrel"
                  : (shulker ? "container.shulkerBox" : "container.chest"));
    mc::net::append_play_open_window(frame, window_id, type, title);
    if (!append_stored_window(frame, runtime.slot->entity_id, window_id, 1, contents, inv)) return false;
    // 774 Block Action 用原版注册顺序，不是 mc_reg_* 内部按名称排序的索引。
    // 只有箱子族发 Block Action（开/关动画）；木桶与潜影盒不发（vanilla 只有声音/动画实体）。
    std::int32_t block_id = 0;
    if (mc::containers::chest_kind(kind)) {
        constexpr std::int32_t kTrappedChestBlockRegistryId = 468;
        block_id = kind == mc::containers::Kind::trapped_chest
            ? kTrappedChestBlockRegistryId : mc::net::kPlayChestBlockRegistryId;
        const auto action = [&](mc::containers::Position p) {
            mc::net::append_play_block_action(frame, p.x, p.y, p.z, 1, 1, block_id);
        };
        action(contents.chest.layout.first);
        if (contents.chest.layout.second) action(*contents.chest.layout.second);
    }
    // 开箱音效（sound_effect 0x73）：Paper 抓包实测顺序是
    // `block_place → sound_effect → open_window`；按容器种类取真实注册表 id
    // （箱子 block.chest.open / 木桶 block.barrel.open / 潜影盒 block.shulker_box.open）。
    const auto open_sound = barrel ? mc::net::kPlaySoundRegistryBlockBarrelOpen
        : (shulker ? mc::net::kPlaySoundRegistryBlockShulkerBoxOpen
                   : mc::net::kPlaySoundRegistryBlockChestOpen);
    (void)broadcast_play_sound_effect(open_sound, use.x,
                                      use.y, use.z, 0.5f, 1.0f,
                                      mc::net::kPlaySoundSourceBlocks);
    const bool sent = play_slot_send_frame(runtime.slot, frame);
    if (sent) {
        // 登记箱子窗口（关箱时用同一 windowId 匹配 + 同一箱子位置发 block.chest.close）。
        clear_furnace_window(runtime);
        runtime.stored_crafting_window = false;
        runtime.open_window_kind = kOpenWindowChest;
        runtime.chest_binding = contents.chest;
        runtime.stored_window_kind = kind;
        runtime.stored_window_incarnation = contents.storage.incarnation;
        runtime.stored_window_revision = contents.storage.revision;
        runtime.open_window_id = window_id;
        runtime.window_state_id = 1;
        runtime.open_window_x = use.x;
        runtime.open_window_y = use.y;
        runtime.open_window_z = use.z;
    }
    log_net_hot("play conn=%llu chest GUI: hit=(%d,%d,%d) state=%u -> Open Window(0x%X) "
                "windowId=%d type=%d + Window Items(0x%X) slots=%d + Block Action(0x%X) "
                "blockId=%d b0=1 b1=1 -> %s",
                static_cast<unsigned long long>(conn_index), use.x, use.y, use.z,
                chest_state, static_cast<unsigned>(mc::net::kPlayClientboundOpenWindow),
                window_id, type,
                static_cast<unsigned>(mc::net::kPlayClientboundContainerSetContent),
                contents.top_count() + 36,
                static_cast<unsigned>(mc::net::kPlayClientboundBlockAction), block_id,
                sent ? "sent" : "send failed");
    return sent;
}

/**
 * A3b（P1 5.4/5.5）：打开工作台 / 熔炉族 GUI（Open Window 0x39 + Window Items 0x12）。
 *
 * <p>vanilla 菜单：CraftingMenu（0 输出 + 1..9 合成格 = 10 容器槽 + 36 玩家槽 = 46）
 * 与 AbstractFurnaceMenu（0 输入 / 1 燃料 / 2 输出 = 3 容器槽 + 36 玩家槽 = 39）。
 * 容器槽内容恒为 0（本运行时没有方块实体物品存储；与箱子"容器槽恒空"同口径）。
 * 不发 Block Action(0x07)：那是箱子 ChestBlockEntity 的 open 动画事件；工作台/熔炉
 * 在 vanilla 里没有开/关音效，因此也不广播 sound_effect。
 *
 * <p>熔炉刻（litTime 递减 / cookTime 递增 / 200 tick 产出 / 0x13 进度条）**未实现**：
 * 点击槽位仍走"明确拒绝 + 权威回滚"，燃料/输入无法进入容器槽，硬做 tick 只能烧空气
 * → 打开时显式 UOE 日志，绝不伪造进度包（判据 5 的诚实出口）。
 *
 * @return true = Open Window + Window Items 已写出并登记窗口；false = 背包桥未就绪
 *         或发送失败（调用方仍然消费本次右键、不放块）。
 */
bool open_menu_window(PlayRuntime& runtime, std::uint64_t conn_index,
                      const mc::net::PlayUseItemOn& use, std::uint32_t hit_state,
                      std::int32_t window_kind) {
    if (!runtime.slot || runtime.slot->entity_id <= 0) {
        return false;
    }
    if (!settle_menu_items(runtime)) return false;
    mc::net::PlayInventoryItem inv[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(inv)) {
        log_net("play conn=%llu %s GUI: inventory bridge not ready -> window NOT "
                "opened (interaction still consumed; no block placed, no item consumed)",
                static_cast<unsigned long long>(conn_index),
                menu_window_label(window_kind));
        return false;
    }
    // 窗口 id 从 1 起（0 = 玩家背包 InventoryMenu）；每次打开递增（同开箱语义）。
    std::int32_t window_id = runtime.next_window_id;
    if (window_id < 1 || window_id > 100) {
        window_id = 1;
    }
    runtime.next_window_id = (window_id >= 100) ? 1 : (window_id + 1);

    const std::int32_t container_slots = container_window_container_slots(window_kind);
    const std::int32_t window_slots = container_window_slot_count(window_kind);
    mc::net::PlayInventoryItem items[mc::net::kPlayChestWindowSlots] = {};
    std::int32_t local_slots[mc::net::kPlayChestWindowSlots];
    build_container_window_slots(inv, container_slots, window_slots, items, local_slots);

    // 熔炉族：读取真实 block-entity 快照（输入/燃料/输出 + 4 个计时器），与箱子
    // 共用 stored-window 事务；工作台仍走无 block-entity 的 46 槽空菜单（合成另见）。
    StoredWindow contents;
    mc::containers::Kind furnace_kind = mc::containers::Kind::none;
    mc::containers::Kind hopper_dispenser_kind = mc::containers::Kind::none;
    if (window_kind == kOpenWindowCrafting) {
        contents.storage.slot_count = 10;
        contents.storage.revision = 1;
        contents.storage.incarnation = 1;
        if (!encode_stored_window(contents)) {
            log_net("play conn=%llu crafting GUI: encode failed -> window NOT opened",
                    static_cast<unsigned long long>(conn_index));
            return false;
        }
    }
    if (window_kind == kOpenWindowFurnace) {
        furnace_kind = mc::containers::kind_of_state(hit_state);
        if (furnace_kind == mc::containers::Kind::none) {
            furnace_kind = mc::containers::Kind::furnace;
        }
        const auto status = mc::containers::read(mc_store_current(),
                                                 {use.x, use.y, use.z}, furnace_kind,
                                                 contents.storage);
        if (status != mc::containers::Status::ok || contents.storage.slot_count != 3 ||
            !encode_stored_window(contents)) {
            log_net("play conn=%llu furnace GUI: block-entity read failed at (%d,%d,%d) "
                    "status=%d -> window NOT opened (interaction still consumed)",
                    static_cast<unsigned long long>(conn_index), use.x, use.y, use.z,
                    static_cast<int>(status));
            return false;
        }
    }
    if (window_kind == kOpenWindowBrewing || window_kind == kOpenWindowHopper || window_kind == kOpenWindowDispenser) {
        // task-193：hopper（5 槽）/ dispenser·dropper（9 槽）读真实 block-entity 快照；
        // 与箱子/熔炉共用同一 stored-window 事务（点击提交回 BE、关闭/断开不丢改动）。
        const bool want_hopper = window_kind == kOpenWindowHopper;
        const bool brewing = window_kind == kOpenWindowBrewing;
        hopper_dispenser_kind = mc::containers::kind_of_state(hit_state);
        const bool kind_ok = brewing ? hopper_dispenser_kind == mc::containers::Kind::brewing_stand
            : want_hopper ? hopper_dispenser_kind == mc::containers::Kind::hopper
                          : (hopper_dispenser_kind == mc::containers::Kind::dispenser ||
                             hopper_dispenser_kind == mc::containers::Kind::dropper);
        if (!kind_ok) return false;
        auto status = mc::containers::read(mc_store_current(), {use.x, use.y, use.z},
                                           hopper_dispenser_kind, contents.storage);
        if (status == mc::containers::Status::absent) {
            // 旧存档/程序化放置（apply_silent 绕过 apply_block）没有 NBT 实体：按
            // "放置即新建空 BE"补齐后重读（与 mc_container_set_slot 同口径）。
            (void)mc::containers::block_changed(mc_store_current(),
                                                {use.x, use.y, use.z},
                                                mc::containers::Kind::none,
                                                hopper_dispenser_kind);
            status = mc::containers::read(mc_store_current(), {use.x, use.y, use.z},
                                          hopper_dispenser_kind, contents.storage);
        }
        const int want_slots =
            brewing ? BREWING_SLOT_COUNT : want_hopper ? kPlayHopperContainerSlots : kPlayDispenserContainerSlots;
        if (status != mc::containers::Status::ok ||
            contents.storage.slot_count != want_slots || !encode_stored_window(contents)) {
            log_net("play conn=%llu %s GUI: block-entity read failed at (%d,%d,%d) "
                    "status=%d slots=%d -> window NOT opened (interaction still consumed)",
                    static_cast<unsigned long long>(conn_index), menu_window_label(window_kind),
                    use.x, use.y, use.z, static_cast<int>(status),
                    contents.storage.slot_count);
            return false;
        }
    }

    // MenuType 注册 id + 标题语言键（工作台固定 = CraftingMenu；熔炉族按方块真实名；
    // hopper = 16 / container.hopper；dispenser·dropper = 6 / container.dispenser|dropper）。
    std::int32_t menu_type = mc::net::kPlayMenuTypeCrafting;
    const char* title = "container.crafting";
    SmithingWindow table;
    EnchantingWindow enchanting;
    AnvilWindow anvil_window;
    if (window_kind == kOpenWindowAnvil) {
        // B1b：铁砧 MenuType.ANVIL(8) / container.repair；3 容器槽 + 36 玩家槽。
        menu_type = 8;
        title = "container.repair";
        contents.forced_menu = container_slots::MenuKind::anvil;
        contents.storage.slot_count = 3;
        contents.storage.revision = 1;
        contents.storage.incarnation = 1;
        if (!encode_stored_window(contents)) {
            log_net("play conn=%llu anvil GUI: encode failed -> window NOT opened",
                    static_cast<unsigned long long>(conn_index));
            return false;
        }
    } else if (window_kind == kOpenWindowEnchanting) {
        // B1b：附魔台 MenuType.ENCHANTMENT(13) / container.enchant；2 容器槽 + 36 玩家槽。
        menu_type = 13;
        title = "container.enchant";
        contents.forced_menu = container_slots::MenuKind::enchanting;
        contents.storage.slot_count = 2;
        contents.storage.revision = 1;
        contents.storage.incarnation = 1;
        const auto ticks = std::chrono::steady_clock::now().time_since_epoch().count();
        enchanting.seed = (static_cast<std::uint64_t>(ticks) ^
                           (static_cast<std::uint64_t>(runtime.slot->entity_id) *
                            0x9E3779B97F4A7C15ULL)) &
                          0x7FFFFFFFULL;
        if (enchanting.seed == 0) enchanting.seed = 1;
        if (!encode_stored_window(contents)) {
            log_net("play conn=%llu enchanting GUI: encode failed -> window NOT opened",
                    static_cast<unsigned long long>(conn_index));
            return false;
        }
    } else if (window_kind == kOpenWindowSmithing) {
        menu_type = mc::net::kPlayMenuTypeSmithing;
        title = "container.upgrade";
        table.store = mc_store_current();
        table.state = hit_state;
        table.watch = std::make_unique<mc::smithing::TableWatch>(use.x, use.y, use.z, hit_state);
        if (!table.valid(mc_store_current(), {use.x, use.y, use.z})) return false;
    } else if (window_kind == kOpenWindowStonecutter) {
        menu_type = mc::net::kPlayMenuTypeStonecutter;
        title = "container.stonecutter";
    } else if (window_kind == kOpenWindowBrewing) {
        menu_type = kPlayMenuTypeBrewing;
        title = "container.brewing";
    } else if (window_kind == kOpenWindowHopper) {
        menu_type = kPlayMenuTypeHopper;
        title = "container.hopper";
    } else if (window_kind == kOpenWindowDispenser) {
        menu_type = kPlayMenuTypeGeneric3x3;
        title = hopper_dispenser_kind == mc::containers::Kind::dropper ? "container.dropper"
                                                                       : "container.dispenser";
    } else if (window_kind == kOpenWindowFurnace) {
        if (!mc::net::play_furnace_menu_info(hit_state, &menu_type, &title, nullptr)) {
            // 分类是 furnace 但名字不在熔炉族（理论不可达）：按普通熔炉 GUI 处理并记录。
            menu_type = mc::net::kPlayMenuTypeFurnace;
            title = "container.furnace";
            log_net("play conn=%llu furnace GUI: hit_state=%u not a known furnace-family "
                    "block -> fallback MenuType.FURNACE (type=%d)",
                    static_cast<unsigned long long>(conn_index), hit_state,
                    static_cast<int>(menu_type));
        }
    }

    WriteBuffer frame;
    mc::net::append_play_open_window(frame, window_id, menu_type, title);
    if (window_kind == kOpenWindowFurnace || window_kind == kOpenWindowHopper ||
        window_kind == kOpenWindowBrewing || window_kind == kOpenWindowDispenser) {
        append_stored_window(frame, runtime.slot->entity_id, window_id, 1, contents, inv);
        if (window_kind == kOpenWindowFurnace) {
            // AbstractFurnaceMenu ContainerData: 0=litTimeRemaining, 1=litTotalTime,
            // 2=cookingTimer, 3=cookingTotalTime.  Vanilla sends these after the content.
            const auto& t = contents.storage.timers;
            mc::net::append_play_container_set_data(frame, window_id, 0, t.lit_time_remaining);
            mc::net::append_play_container_set_data(frame, window_id, 1, t.lit_total_time);
            mc::net::append_play_container_set_data(frame, window_id, 2, t.cooking_time_spent);
            mc::net::append_play_container_set_data(frame, window_id, 3, t.cooking_total_time);
        }
    } else if (window_kind == kOpenWindowCrafting) {
        append_stored_window(frame, runtime.slot->entity_id, window_id, 1, contents, inv);
    } else if (window_kind == kOpenWindowAnvil) {
        append_stored_window(frame, runtime.slot->entity_id, window_id, 1, contents, inv);
        // AnvilMenu ContainerData：仅 0 = repair cost（无结果/初始为 -1；开窗先发 0 与 vanilla 初始一致）。
        mc::net::append_play_container_set_data(frame, window_id, 0, 0);
    } else if (window_kind == kOpenWindowEnchanting) {
        append_stored_window(frame, runtime.slot->entity_id, window_id, 1, contents, inv);
        // EnchantmentMenu ContainerData：0..2 cost / 3 enchantmentSeed / 4..6 enchantClue /
        // 7..9 levelClue（反编译 EnchantmentMenu.java 的 addDataSlot 顺序）。
        for (int i = 0; i < 3; ++i) {
            mc::net::append_play_container_set_data(frame, window_id, i, 0);
        }
        mc::net::append_play_container_set_data(
            frame, window_id, 3, static_cast<std::int32_t>(enchanting.seed & 0x7FFFFFFFULL));
        for (int i = 0; i < 3; ++i) {
            mc::net::append_play_container_set_data(frame, window_id, 4 + i, -1);
        }
        for (int i = 0; i < 3; ++i) {
            mc::net::append_play_container_set_data(frame, window_id, 7 + i, -1);
        }
    } else {
        const mc::net::PlayInventoryItem carried{0, 0};
        mc::net::append_play_window_items_local_slots(
            frame, runtime.slot->entity_id, window_id, 1, items, local_slots,
            static_cast<std::size_t>(window_slots), carried);
        if (window_kind == kOpenWindowStonecutter)
            mc::net::append_play_container_set_data(frame, window_id, 0, -1);
        if (window_kind == kOpenWindowSmithing)
            mc::net::append_play_container_set_data(frame, window_id, 0, 0);
    }
    const bool sent = play_slot_send_frame(runtime.slot, frame);
    if (sent) {
        runtime.open_window_kind = window_kind;
        runtime.open_window_id = window_id;
        runtime.window_state_id = 1;
        runtime.menu_cursor = mc::containers::Stack{};
        runtime.open_window_x = use.x;
        runtime.open_window_y = use.y;
        runtime.open_window_z = use.z;
        if (window_kind == kOpenWindowStonecutter || window_kind == kOpenWindowSmithing) {
            // 客户端可直接打开另一菜单，不能把上一窗口的 BE 或工作台视图用作临时菜单。
            clear_furnace_window(runtime);
            runtime.stored_window_kind = mc::containers::Kind::none;
            runtime.stored_window_incarnation = 0;
            runtime.stored_window_revision = 0;
            runtime.stored_crafting_window = false;
            runtime.cutter = {};
            runtime.smithing = std::move(table);
        } else if (window_kind == kOpenWindowEnchanting) {
            clear_furnace_window(runtime);
            runtime.stored_window_kind = mc::containers::Kind::none;
            runtime.stored_window_incarnation = 0;
            runtime.stored_window_revision = 0;
            runtime.stored_crafting_window = false;
            runtime.enchanting = std::move(enchanting);
        } else if (window_kind == kOpenWindowAnvil) {
            clear_furnace_window(runtime);
            runtime.stored_window_kind = mc::containers::Kind::none;
            runtime.stored_window_incarnation = 0;
            runtime.stored_window_revision = 0;
            runtime.stored_crafting_window = false;
            runtime.anvil = std::move(anvil_window);
        } else if (window_kind == kOpenWindowFurnace) {
            runtime.stored_window_kind = furnace_kind;
            runtime.stored_window_incarnation = contents.storage.incarnation;
            runtime.stored_window_revision = contents.storage.revision;
            publish_furnace_window(runtime, window_id, use.x, use.y, use.z, 1);
        } else if (window_kind == kOpenWindowBrewing || window_kind == kOpenWindowHopper || window_kind == kOpenWindowDispenser) {
            // 与箱子/熔炉共用 stored-window 事务：连接循环按 menu_generation 变化
            // 重同步（hoppers tick 改槽后 GUI 生效），点击提交回 BE。
            runtime.stored_window_kind = hopper_dispenser_kind;
            if (window_kind == kOpenWindowBrewing) {
                std::copy_n(contents.storage.slots.begin(), BREWING_SLOT_COUNT, runtime.brewing_slots.begin());
            }
            runtime.stored_window_incarnation = contents.storage.incarnation;
            runtime.stored_window_revision = contents.storage.menu_revision();
        } else if (window_kind == kOpenWindowCrafting) {
            runtime.stored_crafting_window = true;
            runtime.crafting_window = contents;
        }
    }
    log_net_hot("play conn=%llu %s GUI: hit=(%d,%d,%d) state=%u -> Open Window(0x%X) "
                "windowId=%d type=%d title=%s + Window Items(0x%X) slots=%d -> %s",
                static_cast<unsigned long long>(conn_index), menu_window_label(window_kind),
                use.x, use.y, use.z, hit_state,
                static_cast<unsigned>(mc::net::kPlayClientboundOpenWindow), window_id,
                static_cast<int>(menu_type), title,
                static_cast<unsigned>(mc::net::kPlayClientboundContainerSetContent),
                static_cast<int>(window_slots), sent ? "sent" : "send failed");
    if (sent && window_kind == kOpenWindowFurnace) {
        log_net_hot("play conn=%llu furnace GUI: tick active (layout=AbstractFurnaceMenu, "
                    "slots=3+36, timers lit=%d/%d cook=%d/%d, windowId=%d, pos=(%d,%d,%d))",
                    static_cast<unsigned long long>(conn_index),
                    contents.storage.timers.lit_time_remaining,
                    contents.storage.timers.lit_total_time,
                    contents.storage.timers.cooking_time_spent,
                    contents.storage.timers.cooking_total_time,
                    window_id, use.x, use.y, use.z);
    }
    return sent;
}

/**
 * A3：方块交互优先于物品使用（vanilla UseItemOn 顺序）。
 *
 * @return true = 本次右键已被方块交互消费（**不放置、不扣物品**）；false = 该
 *         方块不可交互，调用方继续原放块路径。
 */
bool handle_play_block_interaction(std::uint64_t conn_index, PlayRuntime& runtime,
                                   mc_chunk_store* store,
                                   const mc::net::PlayUseItemOn& use,
                                   std::uint32_t hit_state) {
    const mc::net::PlayBlockInteractionKind kind =
        mc::net::play_classify_block_interaction(hit_state);
    if (kind == mc::net::PlayBlockInteractionKind::none) {
        return false;
    }
    bool gui_opened = false;
    bool toggled = false;
    std::uint32_t toggle_old = 0;
    std::uint32_t toggle_new = 0;
    // task-193：container_other 里 hopper/dispenser/dropper 现在打开真实容器窗口；
    // 其余容器（桶/附魔台等）仍只消费右键（GUI 未实现，诚实记录）。
    std::string container_gui_label;
    switch (kind) {
        case mc::net::PlayBlockInteractionKind::chest:
            gui_opened = open_chest_window(runtime, conn_index, use, hit_state);
            break;
        case mc::net::PlayBlockInteractionKind::crafting_table:
            gui_opened = open_menu_window(runtime, conn_index, use, hit_state,
                                          kOpenWindowCrafting);
            break;
        case mc::net::PlayBlockInteractionKind::furnace:
            gui_opened = open_menu_window(runtime, conn_index, use, hit_state,
                                          kOpenWindowFurnace);
            break;
        case mc::net::PlayBlockInteractionKind::openable:
            toggled = mc::net::play_toggle_open_block(store, use.x, use.y, use.z,
                                                      &toggle_old, &toggle_new);
            break;
        case mc::net::PlayBlockInteractionKind::container_other: {
            // task-193：hopper -> HopperMenu（MenuType 16，5+36 槽）；dispenser/dropper ->
            // DispenserMenu（MenuType generic_3x3=6，9+36 槽）。其余容器仍只消费右键。
            const std::uint32_t block = mc_reg_block_of_state_exact(hit_state);
            const char* block_name = (block < mc_reg_block_count())
                                         ? mc_reg_block_name(block)
                                         : nullptr;
            const std::string_view name = block_name != nullptr ? block_name : "";
            if (name == "smithing_table") {
                container_gui_label = "smithing_table";
                gui_opened = open_menu_window(runtime, conn_index, use, hit_state, kOpenWindowSmithing);
            } else if (name == "enchanting_table") {
                container_gui_label = "enchanting_table";
                gui_opened = open_menu_window(runtime, conn_index, use, hit_state, kOpenWindowEnchanting);
            } else if (name == "anvil" || name == "chipped_anvil" || name == "damaged_anvil") {
                container_gui_label = "anvil";
                gui_opened = open_menu_window(runtime, conn_index, use, hit_state, kOpenWindowAnvil);
            } else if (name == "stonecutter") {
                container_gui_label = "stonecutter";
                gui_opened = open_menu_window(runtime, conn_index, use, hit_state, kOpenWindowStonecutter);
            } else if (name == "brewing_stand") {
                container_gui_label = "brewing_stand";
                gui_opened = open_menu_window(runtime, conn_index, use, hit_state, kOpenWindowBrewing);
            } else if (name == "hopper") {
                container_gui_label = "hopper";
                gui_opened = open_menu_window(runtime, conn_index, use, hit_state,
                                              kOpenWindowHopper);
            } else if (name == "dispenser" || name == "dropper") {
                container_gui_label = name == "dropper" ? "dropper" : "dispenser";
                gui_opened = open_menu_window(runtime, conn_index, use, hit_state,
                                              kOpenWindowDispenser);
            }
            break;
        }
        default:
            break;
    }
    if (runtime.slot) {
        WriteBuffer ack;
        mc::net::append_play_block_changed_ack(ack, use.sequence);
        (void)play_slot_send_frame(runtime.slot, ack);
    }
    // 客户端右键时会本地预测"在点击面外侧放块"（主手是方块时）。服务端权威纠正
    // 该位置为 air（Paper 对箱子右键也发这条 0x08）。
    int nx = 0;
    int ny = 0;
    int nz = 0;
    direction_normal(use.face, nx, ny, nz);
    const int px = use.x + nx;
    const int py = use.y + ny;
    const int pz = use.z + nz;
    if (mc::net::play_store_read_block(store, px, py, pz) == 0U) {
        (void)broadcast_play_block_update(px, py, pz, 0U);
    }
    if (kind == mc::net::PlayBlockInteractionKind::chest ||
        kind == mc::net::PlayBlockInteractionKind::container_other ||
        kind == mc::net::PlayBlockInteractionKind::crafting_table ||
        kind == mc::net::PlayBlockInteractionKind::furnace) {
        // Paper 对被点击方块也重发一次权威 state（箱子打开时 block_change=3787）。
        (void)broadcast_play_block_update(use.x, use.y, use.z, hit_state);
    }
    std::string interaction_detail;
    switch (kind) {
        case mc::net::PlayBlockInteractionKind::chest:
            interaction_detail = gui_opened ? "chest GUI opened"
                                            : "chest GUI FAILED (not ready) — still consumed";
            break;
        case mc::net::PlayBlockInteractionKind::crafting_table:
            interaction_detail = gui_opened ? "crafting GUI opened"
                                            : "crafting GUI FAILED (not ready) — still consumed";
            break;
        case mc::net::PlayBlockInteractionKind::furnace:
            interaction_detail = gui_opened ? "furnace GUI opened"
                                            : "furnace GUI FAILED (not ready) — still consumed";
            break;
        case mc::net::PlayBlockInteractionKind::openable:
            interaction_detail = toggled ? "openable toggled" : "openable (no open property)";
            break;
        case mc::net::PlayBlockInteractionKind::container_other:
            if (!container_gui_label.empty()) {
                interaction_detail = gui_opened
                    ? (container_gui_label + " GUI opened")
                    : (container_gui_label + " GUI FAILED (not ready) — still consumed");
            } else {
                interaction_detail = "container (GUI not implemented)";
            }
            break;
        default:
            interaction_detail = "none";
            break;
    }
    log_net_hot("play conn=%llu Use Item On(0x%X) hit=(%d,%d,%d) hit_state=%u -> "
                "block interaction kind=%d consumed: %s | Block Changed Ack(0x%X) "
                "seq=%d -> self | NO item consumed, NO block placed",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn), use.x, use.y,
                use.z, hit_state, static_cast<int>(kind), interaction_detail.c_str(),
                static_cast<unsigned>(mc::net::kPlayClientboundBlockChangedAck),
                use.sequence);
    return true;
}

// ---------------------------------------------------------------------------
//  事件生产者修复：Serverbound Use Entity(0x19) —— 真实客户端攻击/交互实体
//
//  为什么这是"伤害事件真实生产者"：vanilla 的攻击结算入口是 Use Entity(mouse=ATTACK)；
//  只有从这里进来，服务端伤害才是真实玩家动作（而不是探针合成）。本运行时只对
//  mouse=ATTACK(1) 结算伤害（经 tick 线程 mcdm_combat_attack + EV_ENTITY_DAMAGE）；
//  INTERACT(0)/INTERACT_AT(2) 对应的 PlayerInteractEntityEvent 尚未建模 —— 明确记日志
//  并计数，**绝不**伪造一个"已派发"的假事件。
//
//  不信任客户端：结构非法 → 协议错误断开；语义非法（target<=0/自打/未在线/距离过远/
//  免伤）只拒绝该次攻击并记日志，连接保留（与破块/放置的拒绝策略一致）。
// ---------------------------------------------------------------------------
namespace {
// 未建模的 interact 包计数（只用于限流日志；默认无客户端 interact 时零输出）。
std::atomic<std::uint64_t> g_entity_interact_ignored{0};
}  // namespace

bool handle_play_use_entity(std::uint64_t conn_index, const mc::net::PacketView& packet,
                            PlayRuntime& runtime, std::string& why) {
    mc::net::PlayUseEntity action;
    if (!mc::net::parse_play_use_entity(packet, action, why)) {
        return false;  // 结构非法（截断/多余字节/枚举越界）= 协议错误
    }
    const std::int32_t attacker =
        (runtime.slot != nullptr) ? runtime.slot->entity_id : 0;
    if (action.mouse == 1) {
        // ATTACK：真实客户端攻击实体 → 排队给 tick 线程做 C++ 结算并推伤害事件。
        if (attacker <= 0 || action.target <= 0 || action.target == attacker) {
            log_net_hot("play conn=%llu Use Entity(0x%X) ATTACK attacker=%d target=%d "
                        "REJECTED: invalid attacker/target (no damage, no event)",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(mc::net::kPlayServerboundUseEntity), attacker,
                        action.target);
            return true;
        }
        enqueue_player_attack(attacker, action.target);
        log_net_hot("play conn=%llu Use Entity(0x%X) ATTACK attacker=%d target=%d "
                    "sneaking=%d -> queued for tick-thread combat settlement "
                    "(EntityDamageEvent producer)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundUseEntity), attacker,
                    action.target, action.sneaking ? 1 : 0);
        return true;
    }
    // INTERACT(0) / INTERACT_AT(2)：PlayerInteractEntityEvent 未建模 —— 明确记录。
    const std::uint64_t ignored =
        g_entity_interact_ignored.fetch_add(1, std::memory_order_relaxed) + 1;
    if (ignored <= 8ULL || ignored % 100ULL == 0ULL) {
        log_net_hot("play conn=%llu Use Entity(0x%X) mouse=%d target=%d IGNORED: "
                    "PlayerInteractEntityEvent NOT modeled (honest: no event fabricated) "
                    "[ignored_total=%llu]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundUseEntity), action.mouse,
                    action.target, static_cast<unsigned long long>(ignored));
    }
    return true;
}

// ---------------------------------------------------------------------------
//  Serverbound Container Close(0x12) → 关箱音效 block.chest.close
//
//  vanilla 语义：关闭箱子时 `ChestBlockEntity` 把 open 计数减到 0 → `playSound(
//  SoundEvents.CHEST_CLOSE, 0.5F, 0.9..1.0)`，并广播给附近玩家。Paper 抓包实测：
//  C2S close_window(0x12) 之后紧跟 S2C sound_effect（wire 328 = id 327 =
//  block.chest.close，pos=箱子中心，volume 0.5，source=block）。
//
//  本实现只对**本连接当前跟踪的箱子窗口**发声：windowId 不匹配（含 windowId=0 玩家
//  背包）→ 只消费关窗、不发音。客户端主动关窗不需要 Close Window(0x11) 回包。
// ---------------------------------------------------------------------------
bool handle_play_container_close(std::uint64_t conn_index,
                                 const mc::net::PacketView& packet,
                                 PlayRuntime& runtime, std::string& why) {
    mc::net::Reader payload(packet.payload, packet.length);
    std::int32_t window_id = -1;
    if (payload.read_varint(window_id) != mc::net::CodecError::none || !payload.empty()) {
        why = "play: invalid Container Close payload";
        return false;  // 结构非法 = 协议错误
    }
    if (runtime.open_window_kind == kOpenWindowNone ||
        window_id != runtime.open_window_id) {
        return true;   // 非本连接登记的窗口（含背包 0）：只消费关窗，不发包/音效
    }
    const bool return_chest_cursor = runtime.open_window_kind == kOpenWindowChest && runtime.menu_cursor.count > 0;
    if (!settle_menu_items(runtime)) {
        log_net("container close deferred: cannot return cursor; preserving the open transaction");
        return true;
    }
    const auto closed_container_kind = runtime.stored_window_kind;
    const std::int32_t kind = runtime.open_window_kind;
    runtime.open_window_kind = kOpenWindowNone;
    runtime.open_window_id = 0;
    runtime.stored_window_kind = mc::containers::Kind::none;
    runtime.stored_window_incarnation = 0;
    runtime.stored_window_revision = 0;
    runtime.stored_crafting_window = false;
    runtime.crafting_window = StoredWindow{};
    runtime.menu_cursor = mc::containers::Stack{};
    clear_furnace_window(runtime);
    if (kind == kOpenWindowSmithing)
        return inventory_send_container_sync(runtime.slot, conn_index, "smithing close");
    if (kind == kOpenWindowStonecutter)
        return inventory_send_container_sync(runtime.slot, conn_index, "stonecutter close");
    if (kind != kOpenWindowChest) {
        // A3b（P1 5.4/5.5）：工作台/熔炉关窗 —— vanilla 这两类方块没有开/关 SoundEvent，
        // 只清跟踪；绝不借用 chest 音效（那会是伪造的声音）。
        log_net_hot("play conn=%llu Container Close(0x%X) windowId=%d (kind=%s) -> "
                    "tracked window cleared (no container sound for this block)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundContainerClose),
                    window_id, menu_window_label(kind));
        return true;
    }
    // B1a：按被关闭容器类型取真实关箱音（箱子/木桶/潜影盒）；未知类型回退箱子音。
    const auto close_sound =
        closed_container_kind == mc::containers::Kind::barrel
            ? mc::net::kPlaySoundRegistryBlockBarrelClose
            : (closed_container_kind == mc::containers::Kind::shulker_box
                   ? mc::net::kPlaySoundRegistryBlockShulkerBoxClose
                   : mc::net::kPlaySoundRegistryBlockChestClose);
    const std::uint64_t sent = broadcast_play_sound_effect(
        close_sound, runtime.open_window_x,
        runtime.open_window_y, runtime.open_window_z, 0.5f, 1.0f,
        mc::net::kPlaySoundSourceBlocks);
    log_net_hot("play conn=%llu Container Close(0x%X) windowId=%d (chest-family kind=%d) -> "
                "Sound Effect(0x%X) close_sound=%d pos=(%d,%d,%d) -> %llu player(s)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundContainerClose), window_id,
                static_cast<int>(closed_container_kind),
                static_cast<unsigned>(mc::net::kPlayClientboundSoundEffect), close_sound,
                runtime.open_window_x, runtime.open_window_y, runtime.open_window_z,
                static_cast<unsigned long long>(sent));
    return !return_chest_cursor || inventory_send_container_sync(runtime.slot, conn_index, "chest close");
}

// ---------------------------------------------------------------------------
//  低危 #2：Serverbound Player Input(0x2A) → 真实潜行状态 → 潜行眼高（1.27）
//
//  vanilla Player.getEyeHeight(Pose.SNEAKING)=1.27、站立 1.62；交互距离校验
//  （play_validate_block_target）用的是 position.eye_height。之前该字段恒为站立值
//  （"潜行眼高未建模"）；现在用客户端真实 Player Input 位图的 shift 位维护它。
//  爬行 0.27 仍**未建模**（本运行时没有 Pose 状态机，玩家也不会爬行）。
//  局限（诚实声明）：只影响"眼→方块 AABB 最近点"距离判定，不改变玩家碰撞箱/姿态。
// ---------------------------------------------------------------------------
// ===========================================================================
//  fix-ignored-recv：5 个此前被"安全忽略"的 serverbound 包
//
//  审计 build/tmp/srcdiff/recv-matrix.md 的 C1/C2/C3/C5/C6：客户端真实会发、
//  Paper 有处理、我们走 ignored 分支 → 用户可见 bug（死亡不重生 / 吃东西无效 /
//  箱子 GUI 点不动 / 他人看不到挥臂 / 创造飞行脱节）。本段把 5 个包全部变成
//  **显式处理**；数据/行为模型缺失时一律"明确回执 + 日志"，绝不静默丢弃。
// ===========================================================================

// ---------------------------------------------------------------------------
//  Serverbound Client Command(0x0B)：PERFORM_RESPAWN / REQUEST_STATS
//
//  Paper：handleClientCommand → PlayerList.respawn（发 ClientboundRespawn(0x50)
//  + 重置位置/血量）→ 客户端 handleRespawn 里 `if (screen instanceof DeathScreen)
//  setScreen(null)` —— **0x50 才是死亡屏关闭的真正触发**，只回执不发包没用。
//
//  明确偏差（诚实记录）：vanilla 在 health>0 时直接 return（防重生滥用）。本运行时
//  没有死亡状态机（从未下发 Set Health=0，客户端不会进死亡屏），若照抄该闸门，
//  重生按钮永远无效（= 当前 bug 本身）。因此本实现不按血量闸门，而是记录实际血量
//  后真实重生；血量/饥饿值/位置全部来自 Java 真实状态（不伪造）。
// ---------------------------------------------------------------------------
bool handle_play_client_command(std::uint64_t conn_index,
                                const mc::net::PacketView& packet,
                                PlayRuntime& runtime, std::string& why) {
    mc::net::PlayClientCommand command;
    if (!mc::net::parse_play_client_command(packet, command, why)) {
        return false;  // 结构非法 = 协议错误
    }
    ++runtime.client_command_packets;
    if (command.action == 1) {
        // REQUEST_STATS：Paper 回 Statistics(0x03)。本运行时没有统计模型 →
        // 明确回执（不伪造数据），并在日志里点名。
        ++runtime.stats_requests;
        if (runtime.slot) {
            mc::net::WriteBuffer notice;
            mc::net::append_play_system_chat(
                notice,
                "Statistics are not implemented in this runtime (no fake stats)",
                true);  // overlay=true = action bar（不刷聊天区）
            (void)play_slot_send_frame(runtime.slot, notice);
        }
        log_net("play conn=%llu Client Command(0x%X) REQUEST_STATS -> EXPLICITLY "
                "UNSUPPORTED (Statistics(0x03) not modeled; action-bar receipt sent, "
                "no fabricated stats) [stats_requests=%llu]",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundClientCommand),
                static_cast<unsigned long long>(runtime.stats_requests));
        return true;
    }

    // ---- PERFORM_RESPAWN ----
    if (!runtime.slot || !runtime.has_session) {
        ++runtime.respawn_rejected;
        log_net("play conn=%llu Client Command(0x%X) PERFORM_RESPAWN REJECTED: "
                "player slot/session not ready (no fabricated respawn)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundClientCommand));
        return true;  // 只消费，不断连
    }
    const std::int32_t entity_id = runtime.slot->entity_id;
    const int pool_slot = host_player_slot(entity_id);
    const double health_before = (pool_slot >= 0) ? mc_entity_health(pool_slot) : -1.0;
    const mc::net::PlaySession& session = runtime.session;
    // The join snapshot predates any /setworldspawn issued during this session.
    const auto spawn = play_world_spawn();
    const double spawn_x = spawn.x + 0.5;
    const double spawn_y = spawn.y;
    const double spawn_z = spawn.z + 0.5;
    const float spawn_yaw = spawn.yaw;
    const float spawn_pitch = spawn.pitch;
    std::int32_t teleport_id = runtime.next_teleport_id;
    if (teleport_id <= 0 || teleport_id > 0x3FFFFF) {
        teleport_id = 2;  // VarInt 正数安全域（客户端只原样回传）
    }

    // Java 真实状态重置（血量/饥饿值/饱和度 + 实体池坐标）；JVM 未就绪时明确
    // 记录并退回"只重置 native 实体池血量"（不假装位置/饥饿值已重置）。
    std::string java_result;
    std::string java_why;
    const bool java_ok = play_respawn_via_bridge(entity_id, spawn_x, spawn_y, spawn_z,
                                                 spawn_yaw, spawn_pitch, java_result,
                                                 java_why);
    bool native_health_reset = false;
    if (!java_ok && pool_slot >= 0) {
        mc_entity_set_health(pool_slot, 20.0);
        native_health_reset = true;
    }

    // 重生后的真实状态（Java 可用时从 networkPlayerStats 串解析；否则用 vanilla
    // 重生默认值，并在日志里标注数据源）。前缀 "RESPAWN_OK:"。
    PlayPlayerState stats;
    stats.health = 20.0F;
    stats.food = 20;
    stats.saturation = 5.0F;
    std::string stats_source = "vanilla-default (Java bridge unavailable)";
    if (java_ok && java_result.rfind("RESPAWN_OK:", 0) == 0) {
        std::string stats_text = java_result.substr(std::strlen("RESPAWN_OK:"));
        std::string stats_why;
        if (parse_player_state_text(stats_text, stats, stats_why)) {
            stats_source = "PlayerRegistry (Java)";
        }
    }

    // 服务端权威位置 → 连接局部位置 + 跨玩家槽（其它玩家看到的坐标必须跟着变）。
    runtime.position.x = spawn_x;
    runtime.position.y = spawn_y;
    runtime.position.z = spawn_z;
    runtime.position.yaw = spawn_yaw;
    runtime.position.pitch = spawn_pitch;
    runtime.position.on_ground = true;
    runtime.position.eye_height = mc::net::kPlayEyeHeightStanding;
    play_slot_set_position(runtime.slot, runtime.position);
    const std::uint64_t moved_others =
        broadcast_play_position(runtime.slot, runtime.position);

    // 单连接响应帧：Respawn(0x50) → Sync Position(0x46) → Set Health(0x66) →
    // Player Abilities(0x3E)。顺序与 Paper PlayerList.respawn 的客户端可见效果一致：
    // 0x50 先让客户端重建本地玩家/关死亡屏，0x46 才把新位置下发。
    mc::net::PlayRespawnInfo respawn_info;
    respawn_info.gamemode = runtime.gamemode;
    respawn_info.hashed_seed = session.hashed_seed;
    respawn_info.is_flat = session.is_flat;
    respawn_info.sea_level =
        (session.is_flat != 0) ? mc::net::kPlayFlatSeaLevel : mc::net::kPlayNormalSeaLevel;
    mc::net::PlaySession sync_session = session;
    sync_session.teleport_id = teleport_id;
    // Use the same snapshot as server-side movement, not the saved reconnect position.
    sync_session.start_x = spawn_x;
    sync_session.start_y = spawn_y;
    sync_session.start_z = spawn_z;
    sync_session.start_yaw = spawn_yaw;
    sync_session.start_pitch = spawn_pitch;
    mc::net::WriteBuffer frame;
    frame.reserve(160);
    if (!mc::net::append_play_respawn(frame, respawn_info, why)) {
        return false;
    }
    if (!mc::net::append_play_sync_position(frame, sync_session, why)) {
        return false;
    }
    mc::net::append_play_set_health(frame, stats.health, stats.food, stats.saturation);
    // Paper 重生后还会补发 Set Experience(0x65)（dataToKeep=0 时客户端会重置经验，
    // 必须用服务端权威值覆盖）。数据源与 Set Health 同一条 Java 状态串。
    mc::net::append_play_set_experience(frame, stats.experience_progress,
                                        stats.experience_level,
                                        stats.total_experience);
    std::uint8_t ability_flags = 0;
    float flying_speed = 0.0F;
    float walking_speed = 0.0F;
    play_abilities_for_gamemode(runtime.gamemode, ability_flags, flying_speed,
                                walking_speed);
    if (runtime.gamemode != 3) {
        ability_flags &= static_cast<std::uint8_t>(~mc::net::kPlayAbilitiesFlying);
    }
    mc::net::append_play_player_abilities(frame, ability_flags, flying_speed,
                                          walking_speed);
    runtime.ability_flags = ability_flags;
    {
        // Respawn resets the client level. Re-send its current spawn without
        // letting a concurrent command's newer 0x5F get overtaken by this frame.
        std::lock_guard guard(g_spawn_broadcast_mutex);
        append_world_spawn(frame, play_world_spawn());
        if (!play_slot_send_frame(runtime.slot, frame)) {
            why = "play: respawn response frames send failed";
            return false;
        }
    }
    runtime.next_teleport_id = teleport_id + 1;
    ++runtime.respawns;

    // 位置跨区块：重生点与死亡点不在同一区块时必须补发中心/区块增量（复用 N4 路径）。
    const int cx = block_to_chunk_coord(runtime.position.x);
    const int cz = block_to_chunk_coord(runtime.position.z);
    if (cx != runtime.chunk_view.center_cx || cz != runtime.chunk_view.center_cz) {
        mc::net::PlayChunkDelta delta;
        mc::net::play_chunk_view_update(runtime.chunk_view, cx, cz,
                                        runtime.chunk_view.view_distance, delta);
        ++runtime.chunk_view_updates;
        if (!send_play_chunk_delta(conn_index, runtime, true, delta, why)) {
            return false;
        }
    }

    const char* respawn_trigger = runtime.auto_respawn_in_progress
            ? "doImmediateRespawn" : "client-0x0B";
    log_net("play conn=%llu Client Command(0x%X) PERFORM_RESPAWN health_before=%.2f "
            "trigger=%s -> RESPAWN applied: health=%.2f food=%d sat=%.2f source=%s "
            "pos=(%.2f,%.2f,%.2f) yaw=%.1f | Respawn(0x%X) + Sync Position(0x%X) "
            "teleportId=%d + Set Health(0x%X) + Player Abilities(0x%X) flags=0x%02X "
            "-> self; Teleport Entity(0x%X) -> %llu other player(s)%s "
            "[respawns=%llu]",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayServerboundClientCommand),
            health_before, respawn_trigger, static_cast<double>(stats.health), stats.food,
            static_cast<double>(stats.saturation), stats_source.c_str(), spawn_x,
            spawn_y, spawn_z, static_cast<double>(spawn_yaw),
            static_cast<unsigned>(mc::net::kPlayClientboundRespawn),
            static_cast<unsigned>(mc::net::kPlayClientboundSyncPosition), teleport_id,
            static_cast<unsigned>(mc::net::kPlayClientboundSetHealth),
            static_cast<unsigned>(mc::net::kPlayClientboundPlayerAbilities),
            static_cast<unsigned>(ability_flags),
            static_cast<unsigned>(mc::net::kPlayClientboundTeleportEntity),
            static_cast<unsigned long long>(moved_others),
            java_ok ? "" : (native_health_reset
                                ? " [Java bridge unavailable: native entity-pool health "
                                  "reset only, position/food not Java-synced]"
                                : " [Java bridge unavailable: entity-pool slot not bound, "
                                  "only server-side position reset]"),
            static_cast<unsigned long long>(runtime.respawns));
    return true;
}

// ---------------------------------------------------------------------------
//  Serverbound Arm Animation(0x3C)：摆臂 → 广播 Clientbound Animation(0x02)
//
//  客户端 LocalPlayer.swing(hand) 每次摆臂都发（C:hnh.java:207）。Paper handleAnimate
//  → player.swing(hand) → 服务端把 Animation 发给**追踪该玩家的其他玩家**。
//  animation 值：0 = SWING_MAIN_HAND，3 = SWING_OFF_HAND（ClientboundAnimatePacket）。
//  自己不回发（客户端本地已播放摆臂动画，回发会让本地手臂重复/抖动）。
// ---------------------------------------------------------------------------
bool handle_play_arm_animation(std::uint64_t conn_index,
                               const mc::net::PacketView& packet,
                               PlayRuntime& runtime, std::string& why) {
    mc::net::PlayArmAnimation animation;
    if (!mc::net::parse_play_arm_animation(packet, animation, why)) {
        return false;  // 结构非法 = 协议错误
    }
    ++runtime.arm_animation_packets;
    if (!runtime.slot) {
        return true;  // PLAY 槽未登记（理论不可达）：只消费
    }
    const std::uint8_t action = (animation.hand == 0) ? 0U : 3U;
    const std::int32_t self_id = runtime.slot->entity_id;
    mc::net::WriteBuffer frame;
    mc::net::append_play_animation(frame, self_id, action);
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    std::uint64_t sent = 0;
    for (const PlaySlotPtr& other : slots) {
        if (!other || other->entity_id == self_id) {
            continue;  // 发给自己没有意义（本地已有摆臂动画）
        }
        if (play_slot_send_frame(other, frame)) {
            ++sent;
        }
    }
    runtime.arm_animation_recipients += sent;
    if (runtime.arm_animation_packets <= 8ULL ||
        runtime.arm_animation_packets % 100ULL == 0ULL) {
        log_net_hot("play conn=%llu Arm Animation(0x%X) hand=%d -> Animation(0x%X) "
                    "entity_id=%d action=%d -> %llu other player(s) "
                    "[arm_animations=%llu, recipients_total=%llu]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundArmAnimation),
                    animation.hand, static_cast<unsigned>(mc::net::kPlayClientboundAnimation),
                    self_id, static_cast<unsigned>(action),
                    static_cast<unsigned long long>(sent),
                    static_cast<unsigned long long>(runtime.arm_animation_packets),
                    static_cast<unsigned long long>(runtime.arm_animation_recipients));
    }
    return true;
}

// ---------------------------------------------------------------------------
//  Serverbound Player Abilities(0x27)：创造双击空格切飞行 → 更新飞行位 + 回 0x3E
//
//  Paper handlePlayerAbilities：只有 mayfly（创造/旁观）才处理；flying 与当前不同
//  时改 abilities.flying 并 onUpdateAbilities（回 Player Abilities 0x3E）。
//  本运行时没有 Bukkit PlayerToggleFlightEvent 的插件派发（诚实声明），只做服务端
//  权威状态 + 回包——否则客户端与服务端的 flying 位会长期脱节。
// ---------------------------------------------------------------------------
bool handle_play_abilities(std::uint64_t conn_index,
                           const mc::net::PacketView& packet,
                           PlayRuntime& runtime, std::string& why) {
    mc::net::PlayAbilities abilities;
    if (!mc::net::parse_play_abilities(packet, abilities, why)) {
        return false;  // 结构非法 = 协议错误
    }
    ++runtime.abilities_packets;
    const bool mayfly = (runtime.gamemode == 1 || runtime.gamemode == 3);
    const bool requested_flying = abilities.flying();
    const bool current_flying =
        (runtime.ability_flags & mc::net::kPlayAbilitiesFlying) != 0U;
    if (!mayfly || !runtime.slot) {
        log_net_hot("play conn=%llu Player Abilities(0x%X) flags=0x%02X flying=%d "
                    "IGNORED: gamemode=%d has no mayfly (Paper same semantics)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundAbilities),
                    static_cast<unsigned>(abilities.flags), requested_flying ? 1 : 0,
                    runtime.gamemode);
        return true;
    }
    if (requested_flying == current_flying) {
        return true;  // 无变化：Paper 也不回包（客户端只在变化时发该包）
    }
    std::uint8_t flags = 0;
    float flying_speed = 0.0F;
    float walking_speed = 0.0F;
    play_abilities_for_gamemode(runtime.gamemode, flags, flying_speed, walking_speed);
    if (requested_flying) {
        flags = static_cast<std::uint8_t>(flags | mc::net::kPlayAbilitiesFlying);
    } else {
        flags = static_cast<std::uint8_t>(flags & ~mc::net::kPlayAbilitiesFlying);
    }
    runtime.ability_flags = flags;
    ++runtime.abilities_applied;
    mc::net::WriteBuffer frame;
    mc::net::append_play_player_abilities(frame, flags, flying_speed, walking_speed);
    if (!play_slot_send_frame(runtime.slot, frame)) {
        why = "play: Player Abilities(0x3E) send failed";
        return false;
    }
    log_net("play conn=%llu Player Abilities(0x%X) flags=0x%02X flying=%d -> "
            "flying %d -> %d, Player Abilities(0x%X) flags=0x%02X echoed to self "
            "[abilities_applied=%llu]",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayServerboundAbilities),
            static_cast<unsigned>(abilities.flags), requested_flying ? 1 : 0,
            current_flying ? 1 : 0, requested_flying ? 1 : 0,
            static_cast<unsigned>(mc::net::kPlayClientboundPlayerAbilities),
            static_cast<unsigned>(flags),
            static_cast<unsigned long long>(runtime.abilities_applied));
    return true;
}

// ---------------------------------------------------------------------------
//  Serverbound Use Item(0x40)：右键空气/直接使用（吃/投掷/桶/弓/珍珠/药水）
//
//  与 0x3F 的分工（recv-matrix 关键结论 #17）：命中方块 → 0x3F；空气/直接使用 → 0x40。
//  此前 0x40 完全 ignore → 吃东西/投掷/桶/弓全部没有服务端效果。
//
//  处理：
//    1) 先照 Paper ackBlockChangesUpTo(sequence) → **Block Changed Ack(0x04)** 回执
//       （客户端预测序号被确认，不卡预测状态）；
//    2) Java InventoryBridge/Bootstrap 的真实物品数据源：
//       · 食物（food 组件，44 个物品有真实 nutrition/saturation）→ 真实生效：
//         扣 1 个物品 + 饥饿值/饱和度增长 + Set Health(0x66) + Set Player
//         Inventory(0x6A) 同步被消耗的格子；
//       · 其它物品行为（桶/投掷物/弓/珍珠/药水）本运行时**没有行为数据模型** →
//         明确拒绝：日志点名 + 首次 action-bar 回执（UnsupportedOperationException
//         语义，绝不静默丢弃）；
//       · 空手 → vanilla 无效果（只 ack + 日志）。
// ---------------------------------------------------------------------------
bool handle_play_use_item(std::uint64_t conn_index,
                          const mc::net::PacketView& packet,
                          PlayRuntime& runtime, std::string& why) {
    mc::net::PlayUseItem use;
    if (!mc::net::parse_play_use_item(packet, use, why)) {
        return false;  // 结构非法 = 协议错误
    }
    ++runtime.use_item_packets;
    if (!runtime.slot) {
        return true;  // 只消费
    }
    // 1) 预测序号回执（Paper handleUseItem 的第一条真实动作）。
    {
        mc::net::WriteBuffer ack;
        mc::net::append_play_block_changed_ack(ack, use.sequence);
        (void)play_slot_send_frame(runtime.slot, ack);
    }
    // 2) Java 真实数据源（吃的 nutrition/saturation、消耗真实背包物品）。
    std::string result;
    std::string java_why;
    const bool java_ok = play_use_item_via_bridge(runtime.slot->entity_id, result, java_why);
    const bool eat = java_ok && result.rfind("EAT_OK:", 0) == 0;
    const bool drink = java_ok && result.rfind("DRINK_OK:", 0) == 0;
    if (eat || drink) {
        PlayPlayerState stats;
        const std::size_t prefix = eat ? std::strlen("EAT_OK:") : std::strlen("DRINK_OK:");
        std::string stats_text = result.substr(prefix);
        std::string stats_why;
        if (parse_player_state_text(stats_text, stats, stats_why)) {
            mc::net::WriteBuffer frame;
            mc::net::append_play_set_health(frame, stats.health, stats.food,
                                            stats.saturation);
            // fix-ui-packets：Entity Event(0x22) event=9 —— Paper
            // ServerPlayer#completeUsingItem 在物品使用完成时给本人发同一条
            // ClientboundEntityEventPacket(this, (byte)9)；食物/药水饮用完成 = 该触发点。
            // 与 Set Health 同帧（顺序：血量 → 事件），客户端据此收尾使用动画。
            // B1c：饮用（药水/牛奶桶）同帧；持续效果由 Java ext 侧车在 effects_net_tick
            // 差分下发 0x82（新效果）/0x4C（移除），瞬时治疗/伤害已体现在 Set Health。
            mc::net::append_play_entity_status(frame, runtime.slot->entity_id,
                                                mc::net::kPlayEntityEventCompleteUsingItem);
            (void)play_slot_send_frame(runtime.slot, frame);
            // 主手真实扣减 1 个 / 替换为玻璃瓶/桶 → 同步被消耗的那一格（0x6A）。
            (void)inventory_send_held_slot_sync(runtime.slot, conn_index,
                                                eat ? "use_item: food consumed"
                                                    : "use_item: drink consumed");
            ++runtime.use_item_applied;
            log_net("play conn=%llu Use Item(0x%X) hand=%d seq=%d yaw=%.1f pitch=%.1f "
                    "-> %s APPLIED: health=%.2f food=%d sat=%.2f "
                    "(Block Changed Ack(0x%X) seq=%d + Set Health(0x%X) + Set Player "
                    "Inventory(0x%X) held slot) [use_item_applied=%llu]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundUseItem), use.hand,
                    use.sequence, static_cast<double>(use.yaw),
                    static_cast<double>(use.pitch), eat ? "EAT" : "DRINK",
                    static_cast<double>(stats.health),
                    stats.food, static_cast<double>(stats.saturation),
                    static_cast<unsigned>(mc::net::kPlayClientboundBlockChangedAck),
                    use.sequence,
                    static_cast<unsigned>(mc::net::kPlayClientboundSetHealth),
                    static_cast<unsigned>(mc::net::kPlayClientboundSetPlayerInventory),
                    static_cast<unsigned long long>(runtime.use_item_applied));
            return true;
        }
        // 状态串解析失败：已消耗但不伪造数值 → 归入明确拒绝并记录。
        ++runtime.use_item_rejected;
        log_net("play conn=%llu Use Item(0x%X) %s consumed but stats text invalid "
                "(no fabricated Set Health; explicit reject logged)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundUseItem),
                eat ? "food" : "drink");
        return true;
    }
    // EMPTY = 主手无物品（vanilla 也没有效果），其余 = 明确不支持。
    if (java_ok && result == "EMPTY") {
        log_net_hot("play conn=%llu Use Item(0x%X) hand=%d seq=%d -> EMPTY HAND: "
                    "no item effect (Block Changed Ack(0x%X) seq=%d sent; vanilla "
                    "same: nothing to use)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundUseItem), use.hand,
                    use.sequence,
                    static_cast<unsigned>(mc::net::kPlayClientboundBlockChangedAck),
                    use.sequence);
        return true;
    }
    ++runtime.use_item_rejected;
    const std::string reason = java_ok ? result : java_why;
    if (!runtime.use_item_notice_sent) {
        runtime.use_item_notice_sent = true;
        mc::net::WriteBuffer notice;
        mc::net::append_play_system_chat(
            notice,
            "Item use not implemented in this runtime: bucket placement/projectile/"
            "bow/crossbow/pearl/spyglass unsupported; food, potion, milk and honey "
            "bottle are supported",
            true);
        (void)play_slot_send_frame(runtime.slot, notice);
    }
    if (runtime.use_item_rejected <= 8ULL ||
        runtime.use_item_rejected % 100ULL == 0ULL) {
        log_net_hot("play conn=%llu Use Item(0x%X) hand=%d seq=%d yaw=%.1f pitch=%.1f "
                    "-> EXPLICITLY UNSUPPORTED (UnsupportedOperationException "
                    "equivalent): %s | Block Changed Ack(0x%X) seq=%d sent; no item "
                    "consumed, no world change [use_item_rejected=%llu]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundUseItem), use.hand,
                    use.sequence, static_cast<double>(use.yaw),
                    static_cast<double>(use.pitch), reason.c_str(),
                    static_cast<unsigned>(mc::net::kPlayClientboundBlockChangedAck),
                    use.sequence,
                    static_cast<unsigned long long>(runtime.use_item_rejected));
    }
    return true;
}

// ---------------------------------------------------------------------------
// Serverbound Container Click (0x11). Predictions only identify slots to resync.
// ---------------------------------------------------------------------------
bool apply_menu_click(int entity_id, const mc::net::PlayWindowClick& click,
                      container_tx::PreparedClick& output, const StoredWindow* view = nullptr,
                      const mc_chunk_store* store = nullptr, mc::containers::Position position = {},
                      bool commit_storage = true,
                      std::vector<mc::containers::SlotEdit>* out_edits = nullptr,
                      mc::containers::Stack* cursor = nullptr,
                      std::unique_ptr<mc_itemdrop_batch>* fallback = nullptr,
                      StonecutterWindow* cutter = nullptr, SmithingWindow* smithing = nullptr,
                      EnchantingWindow* enchanting = nullptr, AnvilWindow* anvil = nullptr) {
    if (!inventory_jni_ensure() || active_inventory_click != nullptr) {
        return false;
    }
    InventoryJni& jni = inventory_jni();
    if (jni.container_click == nullptr) {
        return false;
    }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) {
        return false;
    }
    InventoryClickRequest request;
    request.entity_id = entity_id;
    request.cursor = cursor;
    request.cutter = cutter;
    request.smithing = smithing;
    request.enchanting = enchanting;
    request.anvil = anvil;
    // B1b：附魔台/铁砧与锻造台同用 Java 锁内无损组件往返（物品/青金石/附魔物品/铁砧输入）。
    request.options.smithing_payloads =
        (smithing || enchanting || anvil) && jni.container_top_payload_registered && jni.return_menu_cursor;
    request.options.allow_drop = cutter && click.slot == 1 && click.mode == 1;
    if (view) {
        request.view = view;
        request.store = store;
        request.position = position;
        request.snapshot = view->descriptors;
        if (view->storage.kind == mc::containers::Kind::brewing_stand) {
            request.options.brewing_slot = [](int slot, int id) noexcept {
                return mc::brewing::may_place(slot, furnace_item_name_by_id(id));
            };
        }
        if (view->storage.kind == mc::containers::Kind::brewing_stand || view->second) {
            // 双箱沿用已验证的 NBT 往返路径，不能把另一半的带组件物品降级为原型。
            request.options.allow_potion_payloads = jni.player_potion_payload &&
                jni.return_menu_cursor && jni.container_top_payload_registered;
        }
        request.options.allow_top = true;
        request.options.allow_top_to_player_patch = jni.container_top_payload_registered;
        if (view->storage.kind == mc::containers::Kind::furnace ||
            view->storage.kind == mc::containers::Kind::blast_furnace ||
            view->storage.kind == mc::containers::Kind::smoker) {
            const auto* storage = &view->storage;
            const int cook_kind = storage->kind == mc::containers::Kind::blast_furnace
                                      ? 1
                                      : (storage->kind == mc::containers::Kind::smoker ? 2 : 0);
            request.options.classification_context = storage;
            request.options.is_smeltable = [](const void* ctx,
                                              const container_slots::Stack& stack) noexcept {
                const auto* snap = static_cast<const mc::containers::Snapshot*>(ctx);
                const int k = snap->kind == mc::containers::Kind::blast_furnace
                                  ? 1
                                  : (snap->kind == mc::containers::Kind::smoker ? 2 : 0);
                return furnace_item_is_smeltable_id(stack.item_id, k) != 0;
            };
            request.options.is_fuel = [](const void*,
                                         const container_slots::Stack& stack) noexcept {
                return furnace_item_is_fuel_id(stack.item_id) != 0;
            };
            (void)cook_kind;
        }
    }
    if (cursor && cursor->count > 0) {
        StoredWindow encoded;
        if (!encode_menu_cursor(*cursor, encoded)) {
            inventory_detach(jni, attached);
            return false;
        }
        request.snapshot.cursor = encoded.descriptors.top[0];
    }
    request.click = {click.slot, click.button, static_cast<container_slots::ClickType>(click.mode)};
    request.commit_storage = commit_storage;
    request.options.allow_cursor = true;
    active_inventory_click = &request;
    const jboolean success = env->CallStaticBooleanMethod(jni.cls, jni.container_click, entity_id,
            static_cast<jlong>(reinterpret_cast<std::intptr_t>(&request)));
    active_inventory_click = nullptr;
    const bool failed = env->ExceptionCheck();
    inventory_jni_note_exception(env, "containerClick");
    inventory_detach(jni, attached);
    if (failed || success != JNI_TRUE || !request.committed) {
        log_net_hot("container click NOT committed: slot=%d button=%d mode=%d cursor=%d "
                    "failed=%d success=%d committed=%d rejection=%d ready=%d",
                    click.slot, click.button, click.mode,
                    cursor != nullptr ? cursor->count : -1, failed ? 1 : 0,
                    success == JNI_TRUE ? 1 : 0, request.committed ? 1 : 0,
                    static_cast<int>(request.prepared.transaction.rejection),
                    request.ready ? 1 : 0);
        return false;
    }
    if (fallback && (request.next_cursor_drop || !request.next_cursor.count)) {
        *fallback = std::move(request.next_cursor_drop);
    }
    if (cursor) *cursor = std::move(request.next_cursor);
    output = request.prepared;
    if (out_edits != nullptr) {
        out_edits->clear();
        if (request.slot_edits) {
            out_edits->assign(request.slot_edits->begin(),
                              request.slot_edits->begin() +
                                  static_cast<std::ptrdiff_t>(request.slot_edit_count));
        }
    }
    return true;
}

bool close_stored_window(PlayRuntime& runtime) {
    const bool cutter = runtime.open_window_kind == kOpenWindowStonecutter;
    const bool smithing = runtime.open_window_kind == kOpenWindowSmithing;
    const bool return_chest_cursor = runtime.open_window_kind == kOpenWindowChest && runtime.menu_cursor.count > 0;
    if (!settle_menu_items(runtime)) return false;
    WriteBuffer payload;
    payload.append_varint(runtime.open_window_id);
    WriteBuffer frame;
    packet_append(frame, mc::net::kPlayClientboundCloseWindow, payload.data(), payload.size());
    runtime.open_window_kind = kOpenWindowNone;
    runtime.open_window_id = 0;
    runtime.stored_window_kind = mc::containers::Kind::none;
    runtime.stored_window_incarnation = 0;
    runtime.stored_window_revision = 0;
    runtime.stored_crafting_window = false;
    runtime.crafting_window = StoredWindow{};
    runtime.menu_cursor = mc::containers::Stack{};
    clear_furnace_window(runtime);
    if (!play_slot_send_frame(runtime.slot, frame)) return false;
    // 失效关窗路径在同步锁内；退还后同步背包，不能再次申请同一把锁。
    return (!smithing && !cutter && !return_chest_cursor) || inventory_send_container_sync_locked(
        runtime.slot, runtime.slot->conn_index, smithing ? "smithing invalidated" :
            cutter ? "stonecutter invalidated" : "chest invalidated");
}

// Recompute the crafting result slot (index 0) from grid slots 1..9 (row-major 3x3).
void recompute_crafting_result(StoredWindow& window) {
    const char* grid[9] = {};
    for (int i = 0; i < 9; ++i) {
        const auto& stack = window.storage.slots[i + 1];
        grid[i] = (stack.count > 0 && !stack.id.empty()) ? stack.id.c_str() : "";
    }
    char result[64] = {};
    int count = 0;
    auto& out = window.storage.slots[0];
    if (crafting_find_recipe(grid, result, sizeof(result), &count) != 0) {
        out.id = result;
        out.count = count;
        out.payload.clear();
    } else {
        out = mc::containers::Stack{};
    }
}

// Crafting table window: 10 top slots (result + 3x3 grid) live in connection-local
// state; clicks run the same native slot transaction as chest/furnace, then recipe
// accounting consumes one of each grid stack when the result is taken.
bool sync_crafting_window(PlayRuntime& runtime, const mc::net::PlayWindowClick* click) {
    if (runtime.open_window_kind != kOpenWindowCrafting || !runtime.slot ||
        !runtime.stored_crafting_window) {
        return close_stored_window(runtime);
    }
    StoredWindow& contents = runtime.crafting_window;
    contents.storage.slot_count = 10;
    recompute_crafting_result(contents);
    if (!encode_stored_window(contents)) return close_stored_window(runtime);
    const InventoryEntityScope scope(runtime.slot->entity_id);
    if (click != nullptr) {
        bool accepted = false;
        if (click->state_id == runtime.window_state_id && click->mode >= 0 &&
            click->mode <= 2 &&
            refresh_runtime_gamemode(runtime, runtime.slot->conn_index) != 3) {
            container_tx::PreparedClick prepared;
            std::vector<mc::containers::SlotEdit> edits;
            if (apply_menu_click(runtime.slot->entity_id, *click, prepared, &contents,
                                 nullptr, {}, false, &edits, &runtime.menu_cursor)) {
                bool result_taken = false;
                for (std::size_t i = 0; i < prepared.transaction.change_count; ++i) {
                    const auto& change = prepared.transaction.changes[i];
                    if (change.address.owner == container_slots::Owner::top &&
                        change.address.index == 0 && change.before.count > 0 &&
                        change.after.count < change.before.count) {
                        result_taken = true;
                    }
                }
                log_net_hot("crafting click: slot=%d mode=%d changes=%zu top_edits=%zu "
                            "result_taken=%d sent_state=%d",
                            click->slot, click->mode, prepared.transaction.change_count,
                            edits.size(), result_taken ? 1 : 0, click->state_id);
                for (std::size_t i = 0; i < prepared.transaction.change_count; ++i) {
                    const auto& c = prepared.transaction.changes[i];
                    log_net_hot("crafting change[%zu]: owner=%d index=%d before=%d/id%d "
                                "after=%d/id%d source=%d",
                                i, static_cast<int>(c.address.owner), c.address.index,
                                c.before.count, c.before.item_id,
                                c.after.count, c.after.item_id,
                                static_cast<int>(c.after_source.owner));
                }
                for (const auto& e : edits) {
                    log_net_hot("crafting edit: slot=%d after=%d/%s",
                                e.slot, e.after.count, e.after.id.c_str());
                }
                for (const auto& edit : edits) {
                    if (edit.slot >= 0 && edit.slot < 10) {
                        contents.storage.slots[edit.slot] = edit.after;
                    }
                }
                if (result_taken) {
                    for (int i = 1; i < 10; ++i) {
                        auto& grid = contents.storage.slots[i];
                        if (grid.count > 0) {
                            --grid.count;
                            if (grid.count <= 0) grid = mc::containers::Stack{};
                        }
                    }
                }
                ++contents.storage.revision;
                accepted = true;
                ++runtime.window_click_set_slots;
            }
        }
        if (!accepted) ++runtime.window_click_rejected;
        recompute_crafting_result(contents);
        if (!encode_stored_window(contents)) return close_stored_window(runtime);
    }
    mc::net::PlayInventoryItem inventory[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(inventory)) return close_stored_window(runtime);
    const auto state = (runtime.window_state_id + 1) & 0x7fff;
    WriteBuffer frame;
    if (!append_stored_window(frame, runtime.slot->entity_id, runtime.open_window_id, state,
                              contents, inventory, &runtime.menu_cursor)) return close_stored_window(runtime);
    if (!play_slot_send_frame(runtime.slot, frame)) return false;
    runtime.window_state_id = state;
    return true;
}

bool stonecutter_view(const StonecutterWindow& cutter, StoredWindow& contents) {
    contents.storage.slot_count = mc::net::kPlayStonecutterContainerSlots;
    contents.storage.slots[0] = cutter.input;
    auto& result = contents.storage.slots[1];
    result = {};
    if (cutter.selected >= 0) {
        const auto choices = mc::stonecutting::for_input(furnace_item_id_by_name(cutter.input.id.c_str()));
        const auto button = static_cast<std::size_t>(cutter.selected);
        if (!cutter.input.count || button >= choices.size()) return false;
        const char* id = furnace_item_name_by_id(choices[button].output);
        if (!id) return false;
        result.id = id;
        result.count = choices[button].count;
    }
    return encode_stored_window(contents);
}

// 按钮没有 stateId；只接受本连接当前窗口、当前方块、当前输入所对应的局部序号。
// 与普通点击共用一把同步锁；空轮询只检查方块和距离，不重复发布状态。
bool sync_stonecutter(PlayRuntime& runtime, const mc::net::PlayWindowClick* click,
                      std::optional<int> button = std::nullopt) {
    const mc::containers::Position pos{runtime.open_window_x, runtime.open_window_y,
                                       runtime.open_window_z};
    auto* store = mc_store_current();
    if (mc::net::play_validate_block_target(runtime.position, runtime.chunk_view, store,
            pos.x, pos.y, pos.z).status != mc::net::PlayBlockTargetStatus::ok)
        return close_stored_window(runtime);
    const auto block = mc_reg_block_of_state_exact(mc::net::play_store_read_block(store, pos.x, pos.y, pos.z));
    const char* name = block < mc_reg_block_count() ? mc_reg_block_name(block) : nullptr;
    if (!name || std::string_view(name) != "stonecutter") return close_stored_window(runtime);
    if (!click && !button) return true;

    const auto entity = runtime.slot->entity_id;
    const InventoryEntityScope scope(entity);
    auto& cutter = runtime.cutter;
    StoredWindow contents;
    const bool spectator = refresh_runtime_gamemode(runtime, runtime.slot->conn_index) == 3;
    if (button && !spectator && *button >= 0 && cutter.input.count > 0) {
        const auto choices = mc::stonecutting::for_input(furnace_item_id_by_name(cutter.input.id.c_str()));
        if (static_cast<std::size_t>(*button) < choices.size()) cutter.selected = *button;
    }
    if (!stonecutter_view(cutter, contents)) return close_stored_window(runtime);
    if (click) {
        container_tx::PreparedClick prepared;
        if (!spectator && click->state_id == runtime.window_state_id && click->mode >= 0 &&
            click->mode <= 2 && apply_menu_click(entity, *click, prepared, &contents, store, pos,
                false, nullptr, &runtime.menu_cursor, &runtime.cursor_drop, &cutter)) {
            ++runtime.window_click_set_slots;
            if (!stonecutter_view(cutter, contents)) return close_stored_window(runtime);
        } else {
            ++runtime.window_click_rejected;
        }
    }
    mc::net::PlayInventoryItem inventory[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(inventory)) return close_stored_window(runtime);
    const auto state = (runtime.window_state_id + 1) & 0x7fff;
    WriteBuffer frame;
    if (!append_stored_window(frame, entity, runtime.open_window_id, state, contents, inventory,
                              &runtime.menu_cursor)) return close_stored_window(runtime);
    mc::net::append_play_container_set_data(frame, runtime.open_window_id, 0, cutter.selected);
    if (!play_slot_send_frame(runtime.slot, frame)) return false;
    runtime.window_state_id = state;
    return true;
}

void broadcast_menu_level_event(mc::containers::Position pos, int event_id, int data);

// 调用 Java 侧 InventoryBridge.smithingTrimPayload 写入 trim 组件。
// 返回 false = 无法编码（JVM 未就绪/方法缺失/异常），调用方不给预览。
// 返回 true 且 out 为空 = 同纹饰（无操作）。
bool smithing_trim_payload(const char* base_id, const std::vector<std::uint8_t>& payload,
                           int material, int pattern, std::vector<std::uint8_t>& out) {
    if (!inventory_jni_ensure()) { log_net_hot("[trimjni] ensure failed"); return false; }
    auto& jni = inventory_jni();
    if (!jni.cls) { log_net_hot("[trimjni] cls null"); return false; }
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (!env) { log_net_hot("[trimjni] attach failed"); return false; }
    struct Detach {
        InventoryJni& jni;
        bool attached;
        ~Detach() { inventory_detach(jni, attached); }
    } detach{jni, attached};
    if (env->PushLocalFrame(8) < 0) { log_net_hot("[trimjni] push frame failed"); return false; }
    const auto method = env->GetStaticMethodID(jni.cls, "smithingTrimPayload",
            "(Ljava/lang/String;[BII)[B");
    if (!method) { env->PopLocalFrame(nullptr); return false; }
    const auto base = env->NewStringUTF(base_id);
    if (!base) { env->PopLocalFrame(nullptr); return false; }
    jbyteArray in = nullptr;
    if (!payload.empty()) {
        in = env->NewByteArray(static_cast<jsize>(payload.size()));
        if (!in) { env->PopLocalFrame(nullptr); return false; }
        env->SetByteArrayRegion(in, 0, static_cast<jsize>(payload.size()),
                                reinterpret_cast<const jbyte*>(payload.data()));
    }
    const auto result = static_cast<jbyteArray>(env->CallStaticObjectMethod(
            jni.cls, method, base, in, static_cast<jint>(material), static_cast<jint>(pattern)));
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        env->PopLocalFrame(nullptr);
        return false;
    }
    if (!result) { env->PopLocalFrame(nullptr); return false; }  // null = 拒绝
    const auto size = env->GetArrayLength(result);
    out.resize(static_cast<std::size_t>(size));
    if (size > 0) {
        env->GetByteArrayRegion(result, 0, size, reinterpret_cast<jbyte*>(out.data()));
    }
    env->PopLocalFrame(nullptr);
    return true;
}

bool smithing_view(const SmithingWindow& table, StoredWindow& view) {
    using namespace mc::smithing;
    auto& slots = view.storage.slots;
    view.storage.slot_count = mc::net::kPlaySmithingContainerSlots;
    std::copy(table.inputs.begin(), table.inputs.end(), slots.begin());
    slots[kResult] = {};
    const auto id = [&](int slot) {
        return slots[slot].count > 0 ? furnace_item_id_by_name(slots[slot].id.c_str()) : 0;
    };
    const auto* recipe = match(id(kTemplate), id(kBase), id(kAddition));
    if (recipe && recipe->operation == Operation::transform && slots[kBase].count == 1) {
        const char* output = furnace_item_name_by_id(recipe->output);
        if (!output) return false;
        // TransmuteResult.apply：新物品使用自己的原型，仅继承底材显式补丁（含损伤、附魔和名称）。
        slots[kResult].id = output;
        slots[kResult].count = 1;
        slots[kResult].payload = slots[kBase].payload;
    } else if (slots[kTemplate].count >= 1 && slots[kBase].count == 1 &&
               slots[kAddition].count >= 1) {
        // 盔甲纹饰：产物是同一件盔甲加上 trim 组件，所以预览 = 底材补丁 + 组件写入。
        // 组件编码只在 Java 侧（ContainerStackCodec 的无损往返），这里通过
        // InventoryBridge.smithingTrimPayload 拿到替换补丁；拒绝则不留预览。
        const auto trim = mc::smithing::match_trim(id(kTemplate), id(kBase), id(kAddition));
        {
            char hex[256] = {};
            const std::size_t n = slots[kBase].payload.size() < 100 ? slots[kBase].payload.size() : 100;
            for (std::size_t bi = 0; bi < n; ++bi) {
                std::snprintf(hex + bi * 2, sizeof(hex) - bi * 2, "%02x", slots[kBase].payload[bi]);
            }
            log_net_hot("[trimdbg] t=%d b=%d a=%d matched=%d p=%d m=%d payload=%zu baseid=%s hex=%s",
                        id(kTemplate), id(kBase), id(kAddition), trim.matched() ? 1 : 0,
                        trim.pattern, trim.material, slots[kBase].payload.size(),
                        slots[kBase].id.c_str(), hex);
        }
        if (trim.matched()) {
            std::vector<std::uint8_t> patched;
            const bool trimOk = smithing_trim_payload(slots[kBase].id.c_str(), slots[kBase].payload,
                                       trim.material, trim.pattern, patched);
            log_net_hot("[trimdbg] payload ok=%d len=%zu", trimOk ? 1 : 0, patched.size());
            if (!trimOk) {
                // 无预览；点击结果槽会被规划器拒绝，不会静默替换。仍然要走
                // encode_stored_window，否则 descriptors.menu 不会更新成 smithing。
                return encode_stored_window(view);
            }
            if (patched.empty()) return encode_stored_window(view);  // 同纹饰：无操作，不消耗
            slots[kResult].id = slots[kBase].id;
            slots[kResult].count = 1;
            slots[kResult].payload = std::move(patched);
        }
    }
    return encode_stored_window(view);
}

bool sync_smithing(PlayRuntime& runtime, const mc::net::PlayWindowClick* click) {
    const mc::containers::Position pos{runtime.open_window_x, runtime.open_window_y, runtime.open_window_z};
    auto* store = mc_store_current();
    auto& table = runtime.smithing;
    if (!table.valid(store, pos) || mc::net::play_validate_block_target(runtime.position,
            runtime.chunk_view, store, pos.x, pos.y, pos.z).status != mc::net::PlayBlockTargetStatus::ok)
        return close_stored_window(runtime);
    if (!click) return true;

    const auto entity = runtime.slot->entity_id;
    const InventoryEntityScope scope(entity);
    StoredWindow contents;
    if (!smithing_view(table, contents)) return close_stored_window(runtime);
    container_tx::PreparedClick prepared;
    if (click->state_id == runtime.window_state_id && click->mode >= 0 && click->mode <= 2 &&
        refresh_runtime_gamemode(runtime, runtime.slot->conn_index) != 3 &&
        apply_menu_click(entity, *click, prepared, &contents, store, pos, false, nullptr,
                         &runtime.menu_cursor, &runtime.cursor_drop, nullptr, &table)) {
        ++runtime.window_click_set_slots;
        if (click->slot == mc::smithing::kResult && prepared.transaction.outcome == container_slots::Outcome::applied)
            broadcast_menu_level_event(pos, 1044, 0);
        if (!smithing_view(table, contents)) return close_stored_window(runtime);
    } else {
        ++runtime.window_click_rejected;
    }
    if (!table.valid(mc_store_current(), pos)) return close_stored_window(runtime);
    mc::net::PlayInventoryItem inventory[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(inventory)) return close_stored_window(runtime);
    const auto state = (runtime.window_state_id + 1) & 0x7fff;
    WriteBuffer frame;
    if (!append_stored_window(frame, entity, runtime.open_window_id, state, contents, inventory,
                              &runtime.menu_cursor)) return close_stored_window(runtime);
    const bool error = !contents.storage.slots[mc::smithing::kResult].count &&
        std::all_of(table.inputs.begin(), table.inputs.end(), [](const auto& input) { return input.count > 0; });
    mc::net::append_play_container_set_data(frame, runtime.open_window_id, 0, error ? 1 : 0);
    if (!play_slot_send_frame(runtime.slot, frame)) return false;
    runtime.window_state_id = state;
    return true;
}

// ---------------------------------------------------------------------------
//  B1b：附魔台（MenuType 13，2 容器槽 + 10 数据槽；无方块实体）
// ---------------------------------------------------------------------------
bool enchanting_offers_jni(int entity_id, int item_id, const std::vector<std::uint8_t>& payload,
                           std::uint64_t seed, int power, int out[9]) {
    if (out == nullptr || !inventory_jni_ensure()) return false;
    auto& jni = inventory_jni();
    if (jni.cls == nullptr) return false;
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) return false;
    struct Detach {
        InventoryJni& jni;
        bool attached;
        ~Detach() { inventory_detach(jni, attached); }
    } detach{jni, attached};
    const auto method = env->GetStaticMethodID(jni.cls, "enchantingOffers", "(II[BJI)[I");
    if (method == nullptr) {
        env->ExceptionClear();
        return false;
    }
    jbyteArray in = nullptr;
    if (!payload.empty()) {
        in = env->NewByteArray(static_cast<jsize>(payload.size()));
        if (in == nullptr) return false;
        env->SetByteArrayRegion(in, 0, static_cast<jsize>(payload.size()),
                                reinterpret_cast<const jbyte*>(payload.data()));
    }
    const auto result = static_cast<jintArray>(env->CallStaticObjectMethod(
        jni.cls, method, static_cast<jint>(entity_id), static_cast<jint>(item_id), in,
        static_cast<jlong>(seed), static_cast<jint>(power)));
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        return false;
    }
    if (result == nullptr || env->GetArrayLength(result) != 9) return false;
    jint values[9] = {};
    env->GetIntArrayRegion(result, 0, 9, values);
    if (env->ExceptionCheck()) return false;
    for (int i = 0; i < 9; ++i) out[i] = static_cast<int>(values[i]);
    return true;
}

bool enchanting_apply_jni(int entity_id, int slot, int item_id,
                          const std::vector<std::uint8_t>& payload, std::uint64_t seed, int cost,
                          int* out_item_id, bool* out_consume_lapis,
                          std::vector<std::uint8_t>& out_payload) {
    if (out_item_id == nullptr || out_consume_lapis == nullptr || !inventory_jni_ensure()) {
        return false;
    }
    auto& jni = inventory_jni();
    if (jni.cls == nullptr) return false;
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) return false;
    struct Detach {
        InventoryJni& jni;
        bool attached;
        ~Detach() { inventory_detach(jni, attached); }
    } detach{jni, attached};
    const auto method = env->GetStaticMethodID(jni.cls, "enchantingApply", "(III[BJI)[B");
    if (method == nullptr) {
        env->ExceptionClear();
        return false;
    }
    jbyteArray in = nullptr;
    if (!payload.empty()) {
        in = env->NewByteArray(static_cast<jsize>(payload.size()));
        if (in == nullptr) return false;
        env->SetByteArrayRegion(in, 0, static_cast<jsize>(payload.size()),
                                reinterpret_cast<const jbyte*>(payload.data()));
    }
    const auto result = static_cast<jbyteArray>(env->CallStaticObjectMethod(
        jni.cls, method, static_cast<jint>(entity_id), static_cast<jint>(slot),
        static_cast<jint>(item_id), in, static_cast<jlong>(seed), static_cast<jint>(cost)));
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        return false;
    }
    if (result == nullptr) return false;
    const jsize size = env->GetArrayLength(result);
    if (size < 5) return false;
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(size));
    env->GetByteArrayRegion(result, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) return false;
    *out_item_id = (static_cast<int>(bytes[0]) << 24) | (static_cast<int>(bytes[1]) << 16) |
                   (static_cast<int>(bytes[2]) << 8) | static_cast<int>(bytes[3]);
    *out_consume_lapis = bytes[4] != 0;
    out_payload.assign(bytes.begin() + 5, bytes.end());
    return *out_item_id > 0;
}

bool enchanting_is_air(mc_chunk_store* store, int x, int y, int z) {
    const auto state = mc::net::play_store_read_block(store, x, y, z);
    if (state == 0U) return true;
    const auto block = mc_reg_block_of_state_exact(state);
    const char* name = block < mc_reg_block_count() ? mc_reg_block_name(block) : nullptr;
    return name != nullptr &&
           (std::strcmp(name, "air") == 0 || std::strcmp(name, "cave_air") == 0 ||
            std::strcmp(name, "void_air") == 0);
}

bool enchanting_is_bookshelf(mc_chunk_store* store, int x, int y, int z) {
    const auto state = mc::net::play_store_read_block(store, x, y, z);
    if (state == 0U) return false;
    const auto block = mc_reg_block_of_state_exact(state);
    const char* name = block < mc_reg_block_count() ? mc_reg_block_name(block) : nullptr;
    if (name == nullptr) return false;
    const std::size_t n = std::strlen(name);
    return std::strcmp(name, "bookshelf") == 0 ||
           (n > 10 && std::strcmp(name + n - 10, "_bookshelf") == 0);
}

// EnchantingTableBlock.isValidBookShelf：2 格范围内（|x|==2 或 |z|==2，y=0..1）的书架 +
// 书架与附魔台之间的方块为空气（enchantment_power_transmitter 的常见成员）。
int enchanting_bookshelf_power(mc_chunk_store* store, mc::containers::Position table) {
    int count = 0;
    for (int ox = -2; ox <= 2; ++ox) {
        for (int oz = -2; oz <= 2; ++oz) {
            if (std::abs(ox) != 2 && std::abs(oz) != 2) continue;
            for (int oy = 0; oy <= 1; ++oy) {
                if (count >= 15) return 15;
                if (!enchanting_is_bookshelf(store, table.x + ox, table.y + oy, table.z + oz)) continue;
                if (!enchanting_is_air(store, table.x + ox / 2, table.y + oy, table.z + oz / 2)) continue;
                ++count;
            }
        }
    }
    return count;
}

bool enchanting_view(const EnchantingWindow& win, StoredWindow& view) {
    view.storage = mc::containers::Snapshot{};
    view.storage.slot_count = 2;
    view.storage.slots[0] = win.item;
    view.storage.slots[1] = win.lapis;
    view.forced_menu = container_slots::MenuKind::enchanting;
    return encode_stored_window(view);
}

// 重算 3 个报价（Java EnchantingRules.offers：真实权重/成本/冲突/可附魔值）。
void enchanting_recompute(EnchantingWindow& win, int entity_id, mc_chunk_store* store,
                          mc::containers::Position table) {
    for (int i = 0; i < 3; ++i) {
        win.costs[i] = 0;
        win.clue[i] = -1;
        win.clue_level[i] = -1;
    }
    if (win.item.count <= 0 || store == nullptr) return;
    const int item_id = furnace_item_id_by_name(win.item.id.c_str());
    if (item_id <= 0) return;
    const int power = enchanting_bookshelf_power(store, table);
    int offers[9] = {};
    if (!enchanting_offers_jni(entity_id, item_id, win.item.payload, win.seed, power, offers)) {
        return;
    }
    for (int i = 0; i < 3; ++i) {
        win.costs[i] = offers[i * 3];
        win.clue[i] = offers[i * 3 + 1];
        win.clue_level[i] = offers[i * 3 + 2];
    }
}

bool sync_enchanting(PlayRuntime& runtime, const mc::net::PlayWindowClick* click,
                     std::optional<int> button = std::nullopt) {
    const mc::containers::Position pos{runtime.open_window_x, runtime.open_window_y,
                                       runtime.open_window_z};
    auto* store = mc_store_current();
    if (mc::net::play_validate_block_target(runtime.position, runtime.chunk_view, store, pos.x,
            pos.y, pos.z).status != mc::net::PlayBlockTargetStatus::ok) {
        return close_stored_window(runtime);
    }
    const auto block = mc_reg_block_of_state_exact(
        mc::net::play_store_read_block(store, pos.x, pos.y, pos.z));
    const char* name = block < mc_reg_block_count() ? mc_reg_block_name(block) : nullptr;
    if (name == nullptr || std::string_view(name) != "enchanting_table") {
        return close_stored_window(runtime);
    }
    if (click == nullptr && !button.has_value()) return true;

    const auto entity = runtime.slot->entity_id;
    const InventoryEntityScope scope(entity);
    auto& win = runtime.enchanting;

    if (button.has_value()) {
        const int gamemode = refresh_runtime_gamemode(runtime, runtime.slot->conn_index);
        const int slot = *button;
        if (gamemode != 3 && slot >= 0 && slot <= 2 && win.costs[slot] > 0 && win.item.count > 0) {
            const bool creative = gamemode == 1;
            if (creative || win.lapis.count >= slot + 1) {
                const int item_id = furnace_item_id_by_name(win.item.id.c_str());
                int result_id = 0;
                bool consume_lapis = true;
                std::vector<std::uint8_t> result_payload;
                if (item_id > 0 &&
                    enchanting_apply_jni(entity, slot, item_id, win.item.payload, win.seed,
                                         win.costs[slot], &result_id, &consume_lapis,
                                         result_payload)) {
                    const char* result_name = furnace_item_name_by_id(result_id);
                    if (result_name != nullptr) {
                        const char* old_name = win.item.id.c_str();
                        win.item.id = result_name;
                        win.item.count = 1;
                        win.item.payload = std::move(result_payload);
                        if (consume_lapis && !creative && win.lapis.count >= slot + 1) {
                            win.lapis.count -= slot + 1;
                            if (win.lapis.count <= 0) win.lapis = {};
                        }
                        // vanilla onEnchantmentPerformed：下一次报价换新种子。
                        win.seed = (win.seed * 0x9E3779B97F4A7C15ULL + 0x2545F4914F6CDD1DULL) &
                                   0x7FFFFFFFULL;
                        if (win.seed == 0) win.seed = 1;
                        log_net_hot("play enchanting applied: slot=%d cost=%d clue=%d/%d "
                                    "item=%s -> %s (lapis=%d seed=%llu)",
                                    slot, win.costs[slot], win.clue[slot], win.clue_level[slot],
                                    old_name, win.item.id.c_str(), win.lapis.count,
                                    static_cast<unsigned long long>(win.seed));
                    }
                }
            }
        }
        enchanting_recompute(win, entity, store, pos);
    } else if (click != nullptr) {
        StoredWindow contents;
        if (!enchanting_view(win, contents)) return close_stored_window(runtime);
        container_tx::PreparedClick prepared;
        const bool spectator = refresh_runtime_gamemode(runtime, runtime.slot->conn_index) == 3;
        if (!spectator && click->state_id == runtime.window_state_id && click->mode >= 0 &&
            click->mode <= 2 &&
            apply_menu_click(entity, *click, prepared, &contents, store, pos, false, nullptr,
                             &runtime.menu_cursor, &runtime.cursor_drop, nullptr, nullptr,
                             &win)) {
            ++runtime.window_click_set_slots;
        } else {
            ++runtime.window_click_rejected;
        }
        enchanting_recompute(win, entity, store, pos);
    }

    StoredWindow contents;
    if (!enchanting_view(win, contents)) return close_stored_window(runtime);
    mc::net::PlayInventoryItem inventory[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(inventory)) return close_stored_window(runtime);
    const auto state = (runtime.window_state_id + 1) & 0x7fff;
    WriteBuffer frame;
    if (!append_stored_window(frame, entity, runtime.open_window_id, state, contents, inventory,
                              &runtime.menu_cursor)) {
        return close_stored_window(runtime);
    }
    for (int i = 0; i < 3; ++i) {
        mc::net::append_play_container_set_data(frame, runtime.open_window_id, i, win.costs[i]);
    }
    mc::net::append_play_container_set_data(frame, runtime.open_window_id, 3,
                                            static_cast<std::int32_t>(win.seed & 0x7FFFFFFFULL));
    for (int i = 0; i < 3; ++i) {
        mc::net::append_play_container_set_data(frame, runtime.open_window_id, 4 + i, win.clue[i]);
    }
    for (int i = 0; i < 3; ++i) {
        mc::net::append_play_container_set_data(frame, runtime.open_window_id, 7 + i,
                                                win.clue_level[i]);
    }
    if (!play_slot_send_frame(runtime.slot, frame)) return false;
    runtime.window_state_id = state;
    return true;
}

// ---------------------------------------------------------------------------
//  B1b：铁砧（MenuType 8，3 容器槽 + 1 数据槽；无方块实体）
// ---------------------------------------------------------------------------
bool anvil_evaluate_jni(int left_id, const std::vector<std::uint8_t>& left_payload,
                        int right_id, const std::vector<std::uint8_t>& right_payload,
                        int right_count, const std::string& rename, bool has_name, bool creative,
                        std::vector<std::uint8_t>& out) {
    if (!inventory_jni_ensure()) return false;
    auto& jni = inventory_jni();
    if (jni.cls == nullptr) return false;
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) return false;
    struct Detach {
        InventoryJni& jni;
        bool attached;
        ~Detach() { inventory_detach(jni, attached); }
    } detach{jni, attached};
    if (env->PushLocalFrame(10) < 0) return false;
    const auto method = env->GetStaticMethodID(jni.cls, "anvilEvaluate",
            "(I[BI[BILjava/lang/String;ZZ)[B");
    if (method == nullptr) {
        env->ExceptionClear();
        env->PopLocalFrame(nullptr);
        return false;
    }
    const auto to_bytes = [&](const std::vector<std::uint8_t>& payload) -> jbyteArray {
        if (payload.empty()) return nullptr;
        auto* arr = env->NewByteArray(static_cast<jsize>(payload.size()));
        if (arr == nullptr) return nullptr;
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(payload.size()),
                                reinterpret_cast<const jbyte*>(payload.data()));
        return arr;
    };
    jbyteArray left_arr = to_bytes(left_payload);
    jbyteArray right_arr = to_bytes(right_payload);
    const auto name = env->NewStringUTF(rename.c_str());
    const auto result = static_cast<jbyteArray>(env->CallStaticObjectMethod(
        jni.cls, method, static_cast<jint>(left_id), left_arr, static_cast<jint>(right_id),
        right_arr, static_cast<jint>(right_count), name,
        static_cast<jboolean>(has_name ? JNI_TRUE : JNI_FALSE),
        static_cast<jboolean>(creative ? JNI_TRUE : JNI_FALSE)));
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        env->PopLocalFrame(nullptr);
        return false;
    }
    if (result == nullptr) {
        env->PopLocalFrame(nullptr);
        return false;
    }
    const jsize size = env->GetArrayLength(result);
    if (size < 13) {
        env->PopLocalFrame(nullptr);
        return false;
    }
    out.resize(static_cast<std::size_t>(size));
    env->GetByteArrayRegion(result, 0, size, reinterpret_cast<jbyte*>(out.data()));
    env->PopLocalFrame(nullptr);
    return !env->ExceptionCheck();
}

bool anvil_player_jni(const char* method_name, const char* signature, int entity_id, int cost) {
    if (!inventory_jni_ensure()) return false;
    auto& jni = inventory_jni();
    if (jni.cls == nullptr) return false;
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    if (env == nullptr) return false;
    struct Detach {
        InventoryJni& jni;
        bool attached;
        ~Detach() { inventory_detach(jni, attached); }
    } detach{jni, attached};
    const auto method = env->GetStaticMethodID(jni.cls, method_name, signature);
    if (method == nullptr) {
        env->ExceptionClear();
        return false;
    }
    const jboolean ok = env->CallStaticBooleanMethod(jni.cls, method, static_cast<jint>(entity_id),
                                                    static_cast<jint>(cost));
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        return false;
    }
    return ok == JNI_TRUE;
}

int be32(const std::vector<std::uint8_t>& b, std::size_t off) {
    return (static_cast<int>(b[off]) << 24) | (static_cast<int>(b[off + 1]) << 16) |
           (static_cast<int>(b[off + 2]) << 8) | static_cast<int>(b[off + 3]);
}

int anvil_item_id(const mc::containers::Stack& stack) {
    return stack.count > 0 && !stack.id.empty() ? furnace_item_id_by_name(stack.id.c_str()) : 0;
}

// 调 Java 求值并把结果/成本/消耗数写回窗口状态（result 为派生预览，不持有物品）。
void anvil_eval(AnvilWindow& win, bool creative) {
    win.result = {};
    win.cost = -1;
    win.consume_right = 0;
    win.only_rename = false;
    const int left_id = anvil_item_id(win.left);
    if (left_id <= 0) return;
    const int right_id = anvil_item_id(win.right);
    std::vector<std::uint8_t> out;
    if (!anvil_evaluate_jni(left_id, win.left.payload, right_id, win.right.payload,
                            win.right.count, win.rename, win.has_name, creative, out)) {
        return;
    }
    const int result_id = be32(out, 0);
    const int cost = be32(out, 4);
    const int consume_right = be32(out, 8);
    if (result_id <= 0 || cost < 0) return;
    const char* name = furnace_item_name_by_id(result_id);
    if (name == nullptr) return;
    win.result.id = name;
    win.result.count = 1;
    win.result.payload.assign(out.begin() + 13, out.end());
    win.cost = cost;
    win.consume_right = consume_right;
    win.only_rename = (out[12] & 0x01) != 0;
}

bool anvil_view(AnvilWindow& win, StoredWindow& view, bool creative) {
    anvil_eval(win, creative);
    view.storage = mc::containers::Snapshot{};
    view.storage.slot_count = 3;
    view.storage.slots[0] = win.left;
    view.storage.slots[1] = win.right;
    view.storage.slots[2] = win.result;
    view.forced_menu = container_slots::MenuKind::anvil;
    return encode_stored_window(view);
}

bool send_anvil_frame(PlayRuntime& runtime, StoredWindow& contents, const AnvilWindow& win) {
    mc::net::PlayInventoryItem inventory[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(inventory)) return close_stored_window(runtime);
    const auto state = (runtime.window_state_id + 1) & 0x7fff;
    WriteBuffer frame;
    if (!append_stored_window(frame, runtime.slot->entity_id, runtime.open_window_id, state,
                              contents, inventory, &runtime.menu_cursor)) {
        return close_stored_window(runtime);
    }
    mc::net::append_play_container_set_data(frame, runtime.open_window_id, 0, win.cost);
    if (!play_slot_send_frame(runtime.slot, frame)) return false;
    runtime.window_state_id = state;
    return true;
}

bool sync_anvil(PlayRuntime& runtime, const mc::net::PlayWindowClick* click) {
    const mc::containers::Position pos{runtime.open_window_x, runtime.open_window_y,
                                       runtime.open_window_z};
    auto* store = mc_store_current();
    if (mc::net::play_validate_block_target(runtime.position, runtime.chunk_view, store, pos.x,
            pos.y, pos.z).status != mc::net::PlayBlockTargetStatus::ok) {
        return close_stored_window(runtime);
    }
    const auto block = mc_reg_block_of_state_exact(
        mc::net::play_store_read_block(store, pos.x, pos.y, pos.z));
    const char* name = block < mc_reg_block_count() ? mc_reg_block_name(block) : nullptr;
    const std::string_view block_name = name != nullptr ? name : "";
    if (block_name != "anvil" && block_name != "chipped_anvil" &&
        block_name != "damaged_anvil") {
        return close_stored_window(runtime);
    }
    auto& win = runtime.anvil;
    const auto entity = runtime.slot->entity_id;
    const InventoryEntityScope scope(entity);
    const int gamemode = refresh_runtime_gamemode(runtime, runtime.slot->conn_index);
    const bool creative = gamemode == 1;
    if (click == nullptr) {
        // 重命名/重同步：重新求值并下发窗口 + 成本。
        StoredWindow contents;
        if (!anvil_view(win, contents, creative)) return close_stored_window(runtime);
        return send_anvil_frame(runtime, contents, win);
    }
    StoredWindow contents;
    if (!anvil_view(win, contents, creative)) return close_stored_window(runtime);
    const bool usable = gamemode != 3 && click->state_id == runtime.window_state_id &&
                        click->mode >= 0 && click->mode <= 2;
    if (!usable) {
        ++runtime.window_click_rejected;
        return send_anvil_frame(runtime, contents, win);
    }
    // 取走结果前检查经验等级（vanilla AnvilMenu.mayPickup）。
    if (click->slot == 2 && win.result.count > 0 &&
        (win.cost < 0 || !anvil_player_jni("anvilCanTake", "(II)Z", entity, win.cost))) {
        ++runtime.window_click_rejected;
        return send_anvil_frame(runtime, contents, win);
    }
    const int pre_right_count = win.right.count;
    const int pre_consume_right = win.consume_right;
    container_tx::PreparedClick prepared;
    if (apply_menu_click(entity, *click, prepared, &contents, store, pos, false, nullptr,
                         &runtime.menu_cursor, &runtime.cursor_drop, nullptr, nullptr, nullptr,
                         &win)) {
        ++runtime.window_click_set_slots;
        bool result_taken = false;
        for (std::size_t i = 0; i < prepared.transaction.change_count; ++i) {
            const auto& ch = prepared.transaction.changes[i];
            if (ch.address.owner == container_slots::Owner::top && ch.address.index == 2 &&
                ch.before.count > 0 && ch.after.count == 0) {
                result_taken = true;
            }
        }
        if (result_taken) {
            (void)anvil_player_jni("anvilTake", "(II)Z", entity, win.cost);
            // 材料修理可能一次消耗多件右槽材料（vanilla repairItemCountCost）。
            const int remain = pre_right_count - pre_consume_right;
            if (remain <= 0) {
                win.right = {};
            } else {
                win.right.count = remain;
            }
            log_net_hot("play anvil took result: cost=%d consumeRight=%d rightRemain=%d "
                        "onlyRename=%d", win.cost, pre_consume_right, remain,
                        win.only_rename ? 1 : 0);
        }
    } else {
        ++runtime.window_click_rejected;
    }
    StoredWindow after;
    if (!anvil_view(win, after, creative)) return close_stored_window(runtime);
    return send_anvil_frame(runtime, after, win);
}

bool handle_play_rename_item(std::uint64_t conn_index, const mc::net::PacketView& packet,
                             PlayRuntime& runtime, std::string& why) {
    mc::net::Reader reader(packet.payload, packet.length);
    std::string name;
    if (reader.read_string(name, 150) != mc::net::CodecError::none) {
        why = "play: invalid Rename Item payload";
        return false;
    }
    if (runtime.open_window_kind != kOpenWindowAnvil) {
        log_net_hot("play conn=%llu Rename Item(0x2F) ignored: no anvil window (name_len=%zu)",
                    static_cast<unsigned long long>(conn_index), name.size());
        return true;
    }
    if (name.size() > 150) return true;  // >50 字符：vanilla validateName 拒绝
    if (!runtime.slot) return true;
    std::lock_guard<std::mutex> lock(runtime.slot->inventory_sync_mutex);
    runtime.anvil.rename = name;
    runtime.anvil.has_name = true;
    return sync_anvil(runtime, nullptr);
}

bool sync_stored_window(PlayRuntime& runtime, const mc::net::PlayWindowClick* click) {
    if (runtime.open_window_kind == kOpenWindowEnchanting) return sync_enchanting(runtime, click);
    if (runtime.open_window_kind == kOpenWindowAnvil) return sync_anvil(runtime, click);
    if (runtime.open_window_kind == kOpenWindowSmithing) return sync_smithing(runtime, click);
    if (runtime.open_window_kind == kOpenWindowStonecutter) return sync_stonecutter(runtime, click);
    if (runtime.open_window_kind == kOpenWindowCrafting && runtime.stored_crafting_window) {
        return sync_crafting_window(runtime, click);
    }
    const mc::containers::Position pos{runtime.open_window_x, runtime.open_window_y,
                                       runtime.open_window_z};
    auto* store = mc_store_current();
    if (mc::net::play_validate_block_target(runtime.position, runtime.chunk_view, store,
            pos.x, pos.y, pos.z).status != mc::net::PlayBlockTargetStatus::ok ||
        mc::containers::kind_of_state(mc::net::play_store_read_block(store, pos.x, pos.y, pos.z))
            != runtime.stored_window_kind) {
        return close_stored_window(runtime);
    }
    const bool chest = runtime.open_window_kind == kOpenWindowChest;
    if (!click && (chest ? mc::containers::chest_current(store, runtime.chest_binding)
                         : mc::containers::menu_generation(store, pos) == runtime.stored_window_revision)) {
        return true;
    }
    StoredWindow contents;
    const auto read = [&] {
        if (chest) {
            // 用点击坐标重新解析。另一半消失、换代或方向变化均使原菜单失效，
            // 不能把原 54 槽窗口悄悄切到剩下的 27 槽或另一对实体。
            return mc::containers::read_chest(store, pos, runtime.stored_window_kind, contents.chest,
                        contents.storage, contents.second) == mc::containers::Status::ok &&
                   contents.chest.layout == runtime.chest_binding.layout &&
                   contents.chest.incarnations == runtime.chest_binding.incarnations;
        }
        return mc::containers::read(store, pos, runtime.stored_window_kind, contents.storage) ==
                   mc::containers::Status::ok &&
               contents.storage.incarnation == runtime.stored_window_incarnation;
    };
    if (!read()) return close_stored_window(runtime);
    const bool brewing = runtime.open_window_kind == kOpenWindowBrewing;
    const bool slots_changed = brewing && !std::equal(runtime.brewing_slots.begin(),
        runtime.brewing_slots.end(), contents.storage.slots.begin());
    // A timer tick changes the repository revision, not the menu state id. Advancing
    // that id for progress alone would invalidate in-flight clicks on real clients.
    if (brewing && !click && !slots_changed) {
        WriteBuffer progress;
        mc::net::append_play_container_set_data(progress, runtime.open_window_id, 0, contents.storage.brew_time);
        mc::net::append_play_container_set_data(progress, runtime.open_window_id, 1, contents.storage.brew_fuel);
        if (!play_slot_send_frame(runtime.slot, progress)) return false;
        runtime.stored_window_revision = contents.storage.revision;
        return true;
    }
    if (!encode_stored_window(contents)) return close_stored_window(runtime);
    const InventoryEntityScope scope(runtime.slot->entity_id);
    if (click) {
        container_tx::PreparedClick prepared;
        // 箱子 stateId 只证明客户端收过本连接的帧。其他人写任一半后，在
        // 本连接轮询刷新前到达的旧点击也必须拒绝，不能对新槽内容重新解释。
        const bool stale_chest = chest && contents.chest.revisions != runtime.chest_binding.revisions;
        const bool stale_hopper = runtime.open_window_kind == kOpenWindowHopper &&
            contents.storage.menu_revision() != runtime.stored_window_revision;
        const bool committed = (chest ||
                                runtime.open_window_kind == kOpenWindowFurnace ||
                                runtime.open_window_kind == kOpenWindowBrewing ||
                                runtime.open_window_kind == kOpenWindowHopper ||
                                runtime.open_window_kind == kOpenWindowDispenser) &&
            !stale_chest && !stale_hopper && !slots_changed && click->state_id == runtime.window_state_id &&
            refresh_runtime_gamemode(runtime, runtime.slot->conn_index) != 3 &&
            click->mode >= 0 && click->mode <= 2 &&
            apply_menu_click(runtime.slot->entity_id, *click, prepared, &contents, store, pos,
                             true, nullptr, &runtime.menu_cursor, &runtime.cursor_drop);
        if (committed) {
            if (prepared.transaction.change_count != 0) ++runtime.window_click_set_slots;
            log_net_hot("container click committed: window=%d slot=%d mode=%d changes=%zu "
                        "cursor_after=%d",
                        runtime.open_window_id, click->slot, click->mode,
                        prepared.transaction.change_count,
                        prepared.transaction.cursor.after.count);
        } else {
            ++runtime.window_click_rejected;
            log_net_hot("container click rejected: window=%d slot=%d mode=%d cursor_before=%d "
                        "state=%d/%d revision=%llu/%llu",
                        runtime.open_window_id, click->slot, click->mode,
                        runtime.menu_cursor.count, click->state_id,
                        runtime.window_state_id,
                        static_cast<unsigned long long>(contents.storage.menu_revision()),
                        static_cast<unsigned long long>(runtime.stored_window_revision));
        }
        if (chest ? !mc::containers::chest_current(store, contents.chest)
                  : mc::containers::menu_generation(store, pos) != contents.storage.menu_revision()) {
            contents = {};
            if (!read() || !encode_stored_window(contents)) return close_stored_window(runtime);
        }
    }
    mc::net::PlayInventoryItem inventory[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(inventory)) return close_stored_window(runtime);
    const auto state = (runtime.window_state_id + 1) & 0x7fff;
    WriteBuffer frame;
    if (!append_stored_window(frame, runtime.slot->entity_id, runtime.open_window_id, state,
                              contents, inventory, &runtime.menu_cursor)) return close_stored_window(runtime);
    if (!play_slot_send_frame(runtime.slot, frame)) return false;
    runtime.window_state_id = state;
    runtime.stored_window_revision = contents.storage.menu_revision();
    if (chest) runtime.chest_binding = contents.chest;
    if (brewing) std::copy_n(contents.storage.slots.begin(), BREWING_SLOT_COUNT, runtime.brewing_slots.begin());
    if (runtime.open_window_kind == kOpenWindowFurnace) {
        update_furnace_window_state(runtime, state);
    }
    return true;
}

bool handle_play_window_click(std::uint64_t conn_index,
                              const mc::net::PacketView& packet,
                              PlayRuntime& runtime, std::string& why) {
    mc::net::PlayWindowClick click;
    if (!mc::net::parse_play_window_click(packet, click, why)) {
        return false;  // 结构非法 = 协议错误
    }
    ++runtime.window_click_packets;
    if (!runtime.slot) {
        return true;  // 只消费
    }
    const bool player_menu = click.window_id == mc::net::kPlayInventoryContainerId;
    const auto active_window = runtime.open_window_kind == kOpenWindowNone
        ? mc::net::kPlayInventoryContainerId : runtime.open_window_id;
    if (click.window_id != active_window) {
        ++runtime.window_click_rejected;
        return true;
    }
    std::lock_guard<std::mutex> inventory_sync_lock(runtime.slot->inventory_sync_mutex);
    if (runtime.stored_window_kind != mc::containers::Kind::none ||
        runtime.stored_crafting_window || runtime.open_window_kind == kOpenWindowStonecutter ||
        runtime.open_window_kind == kOpenWindowSmithing ||
        runtime.open_window_kind == kOpenWindowEnchanting ||
        runtime.open_window_kind == kOpenWindowAnvil) {
        if (!sync_stored_window(runtime, &click)) {
            why = "play: stored menu sync failed";
            return false;
        }
        return true;
    }
    const std::int32_t current_state = player_menu
        ? (runtime.slot->next_inventory_state_id - 1) & 0x7FFF
        : runtime.window_state_id;
    const std::int32_t state_id = (current_state + 1) & 0x7FFF;
    const bool stale = click.state_id != current_state;
    const InventoryEntityScope scope(runtime.slot->entity_id);
    container_tx::PreparedClick prepared;
    const bool committed = player_menu && runtime.open_window_kind == kOpenWindowNone &&
                           !stale && runtime.gamemode != 3 && click.mode >= 0 && click.mode <= 2 &&
                           apply_menu_click(runtime.slot->entity_id, click, prepared, nullptr,
                                            nullptr, {}, true, nullptr, &runtime.menu_cursor);
    mc::net::WriteBuffer frame;
    // fix-ui-packets：先统一收集「窗口槽序 → 权威内容」，0x14 逐槽回滚与 0x12
    // 全量回滚共用同一份数据（绝不发与权威内容不一致的槽）。
    mc::net::PlayInventoryItem items[mc::net::kPlayChestWindowSlots] = {};
    std::int32_t local_slots[mc::net::kPlayChestWindowSlots];
    for (std::int32_t i = 0; i < mc::net::kPlayChestWindowSlots; ++i) {
        local_slots[i] = -1;
    }
    std::int32_t slot_count = 0;
    bool menu_slot_route = false;  // true = 背包窗口：槽号是 InventoryMenu 菜单序 0..45
    bool supported_window = false;
    if (click.window_id == 0) {
        // 玩家背包窗口（InventoryMenu）：46 菜单槽的权威内容。
        if (inventory_read_snapshot(items)) {
            slot_count = static_cast<std::int32_t>(mc::net::kPlayInventorySyncSlots);
            menu_slot_route = true;
            supported_window = true;
        }
    } else if (runtime.open_window_kind != kOpenWindowNone &&
               click.window_id == runtime.open_window_id) {
        // A3b：箱子/工作台/熔炉窗口 —— 前 container_slots 个容器槽恒空（与打开时同一
        // 口径）+ 36 玩家槽（真实背包映射）。点击仍被"明确拒绝 + 权威回滚"，因此这里
        // 回的内容必须与打开时一致（0x14 逐槽 / 0x12 全量两条回滚路径共用）。
        const std::int32_t kContainerSlots =
            container_window_container_slots(runtime.open_window_kind);
        const std::int32_t kWindowSlots =
            container_window_slot_count(runtime.open_window_kind);
        mc::net::PlayInventoryItem inv[mc::net::kPlayInventorySyncSlots];
        if (kWindowSlots > 0 && kWindowSlots <= mc::net::kPlayChestWindowSlots &&
            inventory_read_snapshot(inv)) {
            build_container_window_slots(inv, kContainerSlots, kWindowSlots, items,
                                          local_slots);
            slot_count = kWindowSlots;
            supported_window = true;
        }
    }
    if (!supported_window) {
        ++runtime.window_click_rejected;
        log_net("play conn=%llu Window Click(0x%X) window=%d stateId=%d slot=%d "
                "button=%d mode=%d -> EXPLICIT REJECT: unknown/unsupported window or "
                "inventory bridge not ready (no response frame; click consumed, no "
                "fabricated slot move) [window_click_rejected=%llu]",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundWindowClick),
                click.window_id, click.state_id, click.slot, click.button, click.mode,
                static_cast<unsigned long long>(runtime.window_click_rejected));
        return true;
    }
    // Include server changes even when the client omitted or mispredicted a slot.
    std::array<bool, mc::net::kPlayChestWindowSlots> dirty{};
    bool per_slot_ok = !stale;
    for (std::int32_t i = 0; i < click.changed_slots; ++i) {
        const auto slot = click.changed_slot_indices[i];
        if (slot < 0 || slot >= slot_count) {
            per_slot_ok = false;
            break;
        }
        dirty[slot] = true;
    }
    if (committed) {
        for (std::size_t i = 0; i < prepared.transaction.change_count; ++i) {
            const auto& change = prepared.transaction.changes[i];
            if (change.address.owner == container_slots::Owner::player) {
                const int slot = mc::net::play_inventory_menu_slot(change.address.index);
                if (slot >= 0 && slot < slot_count) dirty[slot] = true;
            }
        }
    }
    std::int32_t set_slot_count = 0;
    if (per_slot_ok) {
        for (std::int32_t slot = 0; slot < slot_count; ++slot) {
            if (!dirty[slot]) continue;
            const auto local_slot = menu_slot_route ? slot : local_slots[slot];
            mc::net::append_play_window_set_slot_for(runtime.slot->entity_id, frame,
                click.window_id, state_id, slot, items[slot], local_slot, menu_slot_route);
            ++set_slot_count;
        }
    }
    const mc::net::PlayInventoryItem carried{0, 0};  // 权威光标：本运行时恒空
    if (per_slot_ok) {
        // 客户端也可能只预测了光标（changedSlots 为空）→ 0x5E 始终下发。
        mc::net::append_play_window_cursor_item_for(runtime.slot->entity_id, frame, carried);
    } else {
        frame.clear();
        if (menu_slot_route) {
            mc::net::append_play_container_set_content_for(
                runtime.slot->entity_id, frame, mc::net::kPlayInventoryContainerId, state_id, items,
                mc::net::kPlayInventorySyncSlots, carried);
        } else {
            mc::net::append_play_window_items_local_slots(
                frame, runtime.slot->entity_id, click.window_id, state_id, items,
                local_slots, static_cast<std::size_t>(slot_count), carried);
        }
    }
    if (!play_slot_send_frame(runtime.slot, frame)) {
        why = per_slot_ok ? "play: window_click Set Slot(0x14)/Set Cursor(0x5E) send failed"
                          : "play: window_click Container Set Content resync send failed";
        return false;
    }
    if (player_menu) {
        if (!per_slot_ok || set_slot_count != 0) {
            runtime.slot->next_inventory_state_id = state_id + 1;
        }
        if (!per_slot_ok) {
            std::copy_n(items, mc::net::kPlayInventorySyncSlots, runtime.slot->inventory_baseline);
            runtime.slot->inventory_baseline_valid = true;
        } else if (runtime.slot->inventory_baseline_valid) {
            for (int slot = 0; slot < slot_count; ++slot) {
                if (dirty[slot]) runtime.slot->inventory_baseline[slot] = items[slot];
            }
        }
    } else if (!per_slot_ok || set_slot_count != 0) {
        runtime.window_state_id = state_id;
    }
    if (per_slot_ok) {
        runtime.window_click_set_slots += static_cast<std::uint64_t>(set_slot_count);
        if (runtime.window_click_set_slots <= 8ULL ||
            runtime.window_click_set_slots % 100ULL == 0ULL) {
            log_net_hot("play conn=%llu Window Click(0x%X) window=%d stateId=%d slot=%d "
                        "button=%d mode=%d changedSlots=%d cursor_empty=%d result=%s "
                        "Set Slot(0x%X) x%d + Set Cursor Item(0x%X) -> self "
                        "[window_click_set_slots=%llu]",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(mc::net::kPlayServerboundWindowClick),
                        click.window_id, click.state_id, click.slot, click.button, click.mode,
                        click.changed_slots, click.cursor_empty ? 1 : 0,
                        committed ? "accepted" : "rejected",
                        static_cast<unsigned>(mc::net::kPlayClientboundContainerSetSlot),
                        static_cast<int>(set_slot_count),
                        static_cast<unsigned>(mc::net::kPlayClientboundSetCursorItem),
                        static_cast<unsigned long long>(runtime.window_click_set_slots));
        }
    } else {
        ++runtime.window_click_resyncs;
        if (runtime.window_click_resyncs <= 8ULL ||
            runtime.window_click_resyncs % 100ULL == 0ULL) {
            log_net_hot("play conn=%llu Window Click(0x%X) window=%d stateId=%d slot=%d "
                        "button=%d mode=%d changedSlots=%d result=%s reason=%s "
                        "Container Set Content(0x%X) window=%d stateId=%d "
                        "slots=%d authoritative resync -> self "
                        "[window_click_resyncs=%llu]",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(mc::net::kPlayServerboundWindowClick),
                        click.window_id, click.state_id, click.slot, click.button, click.mode,
                        click.changed_slots, committed ? "accepted" : "rejected",
                        stale ? "stale-state" : "prediction-slot-outside-window",
                        static_cast<unsigned>(mc::net::kPlayClientboundContainerSetContent),
                        click.window_id, state_id, static_cast<int>(slot_count),
                        static_cast<unsigned long long>(runtime.window_click_resyncs));
        }
    }
    return true;
}

bool handle_play_player_input(std::uint64_t conn_index, const mc::net::PacketView& packet,
                              PlayRuntime& runtime, std::string& why) {
    mc::net::PlayPlayerInput input;
    if (!mc::net::parse_play_player_input(packet, input, why)) {
        return false;  // 结构非法 = 协议错误
    }
    const double before = runtime.position.eye_height;
    const bool sneaking = input.shift();
    runtime.position.eye_height = sneaking ? mc::net::kPlayEyeHeightSneaking
                                           : mc::net::kPlayEyeHeightStanding;
    // fix-recv-more（C4，判据 3）：shift 位是**潜行姿态的真实数据源**
    // （Paper handlePlayerInput：shift 位变化 → PlayerToggleSneakEvent + setShiftKeyDown；
    //   1.21.11 的 entity_action 包已不再携带 START/STOP_SNEAKING）。
    // 服务端状态变化时广播 Set Entity Data(0x61)（shared flags + Pose）给其他玩家，
    // 否则别人的客户端看不到我蹲下（只有本地 eye_height 变，毫无外部可见性）。
    const bool sneaking_changed = (runtime.sneaking != sneaking);
    if (sneaking_changed) {
        runtime.sneaking = sneaking;
        const std::uint64_t recipients = broadcast_play_player_state(runtime);
        if (recipients > 0) {
            ++runtime.state_broadcasts;
            runtime.state_recipients += recipients;
        }
        log_net_hot("play conn=%llu Player Input(0x%X) flags=0x%02X sneak=%d -> "
                    "eye_height %.2f -> %.2f | Set Entity Data(0x%X) flags=0x%02X "
                    "pose=%d -> %llu other player(s)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundPlayerInput),
                    static_cast<unsigned>(input.flags), sneaking ? 1 : 0, before,
                    runtime.position.eye_height,
                    static_cast<unsigned>(mc::net::kPlayClientboundSetEntityData),
                    static_cast<unsigned>(sneaking ? mc::net::kPlayEntityFlagSneaking : 0U),
                    sneaking ? mc::net::kPlayPoseCrouching : mc::net::kPlayPoseStanding,
                    static_cast<unsigned long long>(recipients));
    }
    return true;
}

// ---------------------------------------------------------------------------
//  fix-recv-more（C4，判据 3）：Serverbound Entity Action(0x29) —— 疾跑/起床/滑翔等
//
//  1.21.11 的 action 枚举（protocol.json mapper）见 play_state.h 的 PlayEntityActionType：
//    0=stop_sleeping 1=start_sprinting 2=stop_sprinting 3=start_riding_jump
//    4=stop_riding_jump 5=open_inventory 6=start_fall_flying
//  Paper `handlePlayerCommand`（SGPLI:2618）语义：
//    · START/STOP_SPRINTING：PlayerToggleSprintEvent → setSprinting(true/false)
//      （服务端实体 sharedFlags bit3）
//    · STOP_SLEEPING：isSleeping → stopSleepInBed（本运行时没有睡眠状态机 → 只记账）
//    · START/STOP_RIDING_JUMP：需要 PlayerRideableJumping 载具（本运行时无载具 → 只记账）
//    · OPEN_INVENTORY：需要 HasCustomInventoryScreen 载具（无载具 → 只记账）
//    · START_FALL_FLYING：tryToStartFallFlying（服务端 Pose=FALL_FLYING）
//  状态真正变化时广播 Set Entity Data(0x61)（其他玩家可见），绝不编造未建模的状态。
// ---------------------------------------------------------------------------
bool handle_play_entity_action(std::uint64_t conn_index, const mc::net::PacketView& packet,
                               PlayRuntime& runtime, std::string& why) {
    mc::net::PlayEntityAction action;
    if (!mc::net::parse_play_entity_action(packet, action, why)) {
        return false;  // 结构非法 = 协议错误（不断连合法包）
    }
    ++runtime.entity_action_packets;
    using Action = mc::net::PlayEntityActionType;
    bool state_changed = false;
    const char* action_name = "unknown";
    switch (static_cast<Action>(action.action)) {
        case Action::start_sprinting:
            action_name = "start_sprinting";
            if (!runtime.sprinting) {
                runtime.sprinting = true;
                state_changed = true;
            }
            break;
        case Action::stop_sprinting:
            action_name = "stop_sprinting";
            if (runtime.sprinting) {
                runtime.sprinting = false;
                state_changed = true;
            }
            break;
        case Action::start_fall_flying:
            action_name = "start_fall_flying";
            if (!runtime.fall_flying) {
                runtime.fall_flying = true;
                state_changed = true;
            }
            break;
        case Action::stop_sleeping:
            // 本运行时没有床/睡眠状态机：接受、记账，绝不伪造"已起床"的世界效果。
            action_name = "stop_sleeping";
            log_net_hot("play conn=%llu Entity Action(0x%X) stop_sleeping accepted "
                        "(sleep state machine not modelled; no fabricated effect)",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(mc::net::kPlayServerboundEntityAction));
            break;
        case Action::start_riding_jump:
        case Action::stop_riding_jump:
            action_name =
                (static_cast<Action>(action.action) == Action::start_riding_jump)
                    ? "start_riding_jump" : "stop_riding_jump";
            log_net_hot("play conn=%llu Entity Action(0x%X) %s jumpBoost=%d accepted "
                        "(no rideable vehicle in this runtime; no fabricated movement)",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(mc::net::kPlayServerboundEntityAction),
                        action_name, action.jump_boost);
            break;
        case Action::open_inventory:
            action_name = "open_inventory";
            log_net_hot("play conn=%llu Entity Action(0x%X) open_inventory accepted "
                        "(no custom-inventory vehicle in this runtime; no fabricated GUI)",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(mc::net::kPlayServerboundEntityAction));
            break;
    }
    if (state_changed) {
        ++runtime.entity_action_applied;
        const std::uint64_t recipients = broadcast_play_player_state(runtime);
        if (recipients > 0) {
            ++runtime.state_broadcasts;
            runtime.state_recipients += recipients;
        }
        log_net("play conn=%llu Entity Action(0x%X) %s (packet entity_id=%d) -> "
                "state updated (sneak=%d sprint=%d gliding=%d) | Set Entity Data(0x%X) "
                "flags+pose -> %llu other player(s)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundEntityAction), action_name,
                action.entity_id, runtime.sneaking ? 1 : 0, runtime.sprinting ? 1 : 0,
                runtime.fall_flying ? 1 : 0,
                static_cast<unsigned>(mc::net::kPlayClientboundSetEntityData),
                static_cast<unsigned long long>(recipients));
    }
    return true;
}

// ---------------------------------------------------------------------------
//  fix-recv-more（C10，判据 5）：Serverbound Change Game Mode(0x04) —— F3+N / 模式切换器
//
//  Paper `handleChangeGameMode`（SGPLI:3547）：GameModeCommand.PERMISSION_CHECK 通过
//  → GameModeCommand.setGameMode → ServerPlayer.setGameMode → 广播
//  Player Info Update(0x44, EnumSet.of(UPDATE_GAME_MODE)) + onUpdateAbilities
//  （ClientboundPlayerAbilities 0x3E）。
//  本运行时没有权限闸门（与 0x1C lock_difficulty 同现状，审计记为 B 类策略差异）：
//  直接更新会话模式 + PlaySlot::gamemode，广播 Player Info Update（含自己），
//  并回 Player Abilities（按新模式算 mayfly/flying_speed）。
// ---------------------------------------------------------------------------
bool handle_play_change_game_mode(std::uint64_t conn_index,
                                  const mc::net::PacketView& packet,
                                  PlayRuntime& runtime, std::string& why) {
    std::int32_t mode = 0;
    if (!mc::net::parse_play_change_game_mode(packet, mode, why)) {
        return false;  // 非法 GameType id = 协议错误
    }
    ++runtime.gamemode_change_packets;
    const std::int32_t previous = runtime.gamemode;
    if (mode == previous) {
        log_net_hot("play conn=%llu Change Game Mode(0x%X) mode=%d -> no-op (already %d)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundChangeGameMode), mode,
                    previous);
        return true;
    }
    runtime.gamemode = mode;
    if (runtime.slot) {
        runtime.slot->gamemode = mode;
    }
    ++runtime.gamemode_changes;
    // 1) 广播 Player Info Update(0x44)：只 UPDATE_GAME_MODE，含自己（Tab 列表模式列）。
    std::uint64_t info_recipients = 0;
    if (runtime.slot) {
        mc::net::WriteBuffer info_frame;
        mc::net::append_play_player_info_game_mode(info_frame, runtime.slot->uuid, mode);
        info_recipients = broadcast_play_world_frame(info_frame);
        if (info_recipients > 0) {
            ++runtime.gamemode_broadcasts;
        }
    }
    // 2) 回 Player Abilities(0x3E) 给发起者（Paper setGameMode → onUpdateAbilities）。
    if (runtime.slot) {
        std::uint8_t ability_flags = 0;
        float flying_speed = 0.05F;
        float walking_speed = 0.1F;
        play_abilities_for_gamemode(mode, ability_flags, flying_speed, walking_speed);
        mc::net::WriteBuffer ability_frame;
        mc::net::append_play_player_abilities(ability_frame, ability_flags, flying_speed,
                                              walking_speed);
        (void)play_slot_send_frame(runtime.slot, ability_frame);
    }
    log_net("play conn=%llu Change Game Mode(0x%X) mode=%d (previous=%d) -> session mode "
            "updated (slot gamemode=%d) | Player Info Update(0x%X) UPDATE_GAME_MODE -> "
            "%llu player(s) | Player Abilities(0x%X) sent to issuer",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayServerboundChangeGameMode), mode, previous,
            runtime.slot ? runtime.slot->gamemode : -1,
            static_cast<unsigned>(mc::net::kPlayClientboundPlayerInfoUpdate),
            static_cast<unsigned long long>(info_recipients),
            static_cast<unsigned>(mc::net::kPlayClientboundPlayerAbilities));
    return true;
}

// ---------------------------------------------------------------------------
//  fix-recv-more（C7/C8）：中键拾取物品（0x23 方块 / 0x24 实体）
//
//  Paper `handlePickItemFromBlock/Entity` → `tryPickItem`：
//    找物品 → 选出快捷栏目标槽（空槽优先/否则当前选中槽）→ 写入 → 回
//    ClientboundSetHeldSlotPacket(0x67) + inventoryMenu.broadcastChanges（容器内容）。
//  本运行时：state/实体 → 物品（item registry id）后写快捷栏槽，回 0x67 + 0x6A
//  （Set Player Inventory 单槽同步）。找不到对应物品/未建模实体 → 明确拒绝（不回假包）。
// ---------------------------------------------------------------------------
int play_pick_target_hotbar_slot() {
    const int held = inventory_held_slot();
    const int preferred = (held >= 0 && held < 9) ? held : 0;
    // 选中槽为空 → 直接用它（vanilla 行为：创造拾取优先"合适的空快捷栏槽"）。
    const int preferred_item = inventory_network_item_id(preferred);
    const int preferred_count = inventory_item_count(preferred);
    if (preferred_item <= 0 || preferred_count <= 0) {
        return preferred;
    }
    for (int slot = 0; slot < 9; ++slot) {
        if (slot == preferred) {
            continue;
        }
        if (inventory_network_item_id(slot) <= 0 || inventory_item_count(slot) <= 0) {
            return slot;
        }
    }
    return preferred;  // 没有空槽：替换当前选中槽（vanilla getSuitableHotbarSlot 同义）
}

// 把拾取到的物品写进快捷栏并同步（0x67 + 0x6A）。返回是否成功。
// Paper `tryPickItem` 的"物品不在背包里 → addAndPickItem"分支需要
// `hasInfiniteMaterials()`（创造模式）；非创造模式只允许选中背包里**已有**的物品。
// 本运行时不做背包搜索，因此非创造模式明确拒绝（不伪造"捡到了"）。
bool play_apply_pick_item(std::uint64_t conn_index, PlayRuntime& runtime,
                          std::int32_t item_id, std::int32_t count,
                          const char* reason) {
    if (runtime.gamemode != 1) {
        ++runtime.pick_items_rejected;
        log_net("play conn=%llu Pick Item -> REJECTED (%s): gamemode=%d != 1(creative) "
                "and the runtime does not search the inventory for an existing stack "
                "(Paper: hasInfiniteMaterials required for addAndPickItem)",
                static_cast<unsigned long long>(conn_index), reason,
                runtime.gamemode);
        return false;
    }
    if (!runtime.slot || item_id <= 0 || count <= 0) {
        ++runtime.pick_items_rejected;
        log_net("play conn=%llu Pick Item -> REJECTED (%s): item_id=%d count=%d "
                "(no item mapping / no player slot; nothing fabricated)",
                static_cast<unsigned long long>(conn_index), reason, item_id, count);
        return false;
    }
    const int hotbar = play_pick_target_hotbar_slot();
    const std::int32_t menu_slot =
        static_cast<std::int32_t>(mc::net::kPlayInventoryMenuHotbarSlotStart + hotbar);
    const int status = inventory_set_creative_item(runtime.slot->entity_id, menu_slot,
                                                   count, item_id);
    if (status != 1) {
        ++runtime.pick_items_rejected;
        log_net("play conn=%llu Pick Item -> REJECTED (%s): inventory write status=%d "
                "(hotbar=%d menu_slot=%d item_id=%d)",
                static_cast<unsigned long long>(conn_index), reason, status, hotbar,
                menu_slot, item_id);
        return false;
    }
    (void)inventory_set_held_slot(hotbar);
    // 回 0x67 Set Held Slot（选中该快捷栏槽）+ 0x6A 单槽同步（Paper tryPickItem 的
    // ClientboundSetHeldSlotPacket + inventoryMenu.broadcastChanges 的本运行时等价物）。
    {
        mc::net::WriteBuffer held_frame;
        mc::net::append_play_set_held_slot(held_frame, hotbar);
        (void)play_slot_send_frame(runtime.slot, held_frame);
    }
    (void)inventory_sync_slot_to_player(runtime.slot->entity_id, hotbar, "pick item");
    ++runtime.pick_items_applied;
    log_net("play conn=%llu Pick Item -> applied (%s): item_id=%d count=%d -> hotbar=%d "
            "| Set Held Slot(0x%X) + Set Player Inventory(0x%X)",
            static_cast<unsigned long long>(conn_index), reason, item_id, count, hotbar,
            static_cast<unsigned>(mc::net::kPlayClientboundSetHeldSlot),
            static_cast<unsigned>(mc::net::kPlayClientboundSetPlayerInventory));
    return true;
}

bool handle_play_pick_item_from_block(std::uint64_t conn_index,
                                      const mc::net::PacketView& packet,
                                      PlayRuntime& runtime, std::string& why) {
    mc::net::PlayPickItemFromBlock pick;
    if (!mc::net::parse_play_pick_item_from_block(packet, pick, why)) {
        return false;  // 结构非法 = 协议错误
    }
    ++runtime.pick_item_packets;
    mc_chunk_store* store = mc_store_current();
    if (store == nullptr) {
        ++runtime.pick_items_rejected;
        log_net_hot("play conn=%llu Pick Item From Block(0x%X) pos=(%d,%d,%d) -> REJECTED "
                    "(no world store attached)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundPickItemFromBlock),
                    pick.x, pick.y, pick.z);
        return true;
    }
    const std::uint32_t state = mc::net::play_store_read_block(store, pick.x, pick.y, pick.z);
    if (state == 0U) {
        ++runtime.pick_items_rejected;
        log_net_hot("play conn=%llu Pick Item From Block(0x%X) pos=(%d,%d,%d) -> REJECTED "
                    "(air / unloaded chunk; nothing to pick)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundPickItemFromBlock),
                    pick.x, pick.y, pick.z);
        return true;
    }
    const int item_id = inventory_network_item_id_of_state(static_cast<int>(state));
    (void)play_apply_pick_item(conn_index, runtime, item_id, 1,
                               pick.include_data ? "block clone (includeData)" : "block clone");
    return true;
}

// 实体池：wire entity id → 池槽（本运行时没有反向索引；池容量 64，线性扫描可接受）。
int play_entity_pool_slot_of_entity_id(std::int32_t entity_id) {
    if (entity_id <= 0) {
        return -1;
    }
    const std::uint32_t capacity = mc_entity_pool_capacity();
    for (std::uint32_t slot = 0; slot < capacity; ++slot) {
        if (mc_entity_id(static_cast<int>(slot)) ==
            static_cast<std::uint32_t>(entity_id)) {
            return static_cast<int>(slot);
        }
    }
    return -1;
}

bool handle_play_pick_item_from_entity(std::uint64_t conn_index,
                                       const mc::net::PacketView& packet,
                                       PlayRuntime& runtime, std::string& why) {
    mc::net::PlayPickItemFromEntity pick;
    if (!mc::net::parse_play_pick_item_from_entity(packet, pick, why)) {
        return false;  // 结构非法 = 协议错误
    }
    ++runtime.pick_item_packets;
    // 实体 → pick 结果：本运行时的实体池只有 player/zombie/item 三类（见
    // native/src/bridge/entitypool.h）。player 无 pick 结果（vanilla 语义），
    // zombie = zombie_spawn_egg（items.json id 1182，与 ItemRegistryIds 同源），
    // item 实体 = 该掉落物自身 ItemStack（mc_itemdrop_view.item_id/count）。
    const int drop_slot = mc_itemdrop_slot_of_entity_id(
        static_cast<std::uint32_t>(pick.entity_id > 0 ? pick.entity_id : 0));
    if (drop_slot >= 0) {
        mc_itemdrop_view view{};
        if (mc_itemdrop_view_at(drop_slot, &view)) {
            (void)play_apply_pick_item(conn_index, runtime, view.item_id, view.count,
                                       "entity item drop");
            return true;
        }
    }
    // 实体池里查类型（zombie=1 → zombie_spawn_egg；player=0 → 无 pick 结果）。
    const int pool_slot = play_entity_pool_slot_of_entity_id(pick.entity_id);
    if (pool_slot >= 0) {
        const int type = mc_entity_type(pool_slot);
        if (type == mc_entity_type_zombie) {
            (void)play_apply_pick_item(conn_index, runtime,
                                       mc::net::kPlayItemZombieSpawnEggId, 1,
                                       "zombie spawn egg");
            return true;
        }
        ++runtime.pick_items_rejected;
        log_net_hot("play conn=%llu Pick Item From Entity(0x%X) entity_id=%d type=%d -> "
                    "REJECTED (player/unknown entity has no pick result)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundPickItemFromEntity),
                    pick.entity_id, type);
        return true;
    }
    ++runtime.pick_items_rejected;
    log_net_hot("play conn=%llu Pick Item From Entity(0x%X) entity_id=%d -> REJECTED "
                "(entity not found in this runtime's entity pool)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPickItemFromEntity),
                pick.entity_id);
    return true;
}

// ---------------------------------------------------------------------------
//  block_destruction(0x05) 破坏进度动画（N5 增量）—— 连接线程局部推进
//
//  第 48 轮（B3-2）：进度按 **真实方块硬度 + 主手工具** 计算（Java BlockHarvest.breakTicks，
//  公式 ceil(hardness * (canHarvest ? 30 : 100) / speed)）：START 时记下预期耗时
//  dig_anim_total_ms → stage = elapsed * 10 / total_ms（封顶 9，客户端把 stage/10.0 画成裂纹）。
//  未知/通道不可用时回退旧 1.8 s 近似（每 180 ms 一档）。挖石徒手 7.5 s → 铁镐 0.75 s，
//  钻石镐挖黑曜石 9.4 s → 进度速度真实反映硬度与工具。
//
//  只在**破坏者自己的连接线程**里调用（连接循环每 ≤200 ms 走一次，期间客户端的移动
//  包会让它更频繁）；stage 单调递增，变化时才广播，避免刷包。收尾：STOP/ABORT →
//  stage=-1（见 handle_play_player_action）。创造模式全程不进来（调用点已判 gamemode==0）。
// ---------------------------------------------------------------------------
void tick_play_break_animation(PlayRuntime& runtime, std::uint64_t conn_index) {
    if (!runtime.dig_anim_active || runtime.slot == nullptr) {
        return;
    }
    const std::chrono::milliseconds elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - runtime.dig_anim_start);
    const std::int64_t total_ms = runtime.dig_anim_total_ms > 0 ? runtime.dig_anim_total_ms : 1800;
    std::int32_t stage = static_cast<std::int32_t>(elapsed.count() * 10 / total_ms);
    if (stage > 9) {
        stage = 9;
    }
    if (stage <= runtime.dig_anim_stage) {
        return;
    }
    runtime.dig_anim_stage = stage;
    const std::uint64_t sent = broadcast_play_block_destruction(
        runtime.slot->entity_id, runtime.dig_anim_x, runtime.dig_anim_y,
        runtime.dig_anim_z, stage);
    ++runtime.dig_anim_packets;
    log_net_hot("play conn=%llu Block Destruction(0x%X) pos=(%d,%d,%d) stage=%d -> %llu "
            "other player(s) (break animation)",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayClientboundBlockDestruction),
            runtime.dig_anim_x, runtime.dig_anim_y, runtime.dig_anim_z, stage,
            static_cast<unsigned long long>(sent));
}

// ---------------------------------------------------------------------------
//  A1/A2（P0）：破坏动作的 sequence Ack
//
//  Paper 对 START/ABORT/STOP **统一**调用 `ackBlockChangesUpTo(sequence)`
//  （ServerGamePacketListenerImpl.handlePlayerAction:1968/1987；tick 末尾统一发
//  ClientboundBlockChangedAck(0x04)）。客户端靠它清方块预测队列；旧实现只在 STOP
//  写入成功后才回 ack，创造模式 START（客户端唯一会发的破坏动作）永不 ack。
//  这里给三种破坏动作统一回 ack（负序号在调用方按 Paper 语义判协议错误）。
// ---------------------------------------------------------------------------
void ack_player_action_sequence(PlayRuntime& runtime, std::int32_t sequence) {
    if (runtime.slot == nullptr) {
        return;
    }
    WriteBuffer ack;
    mc::net::append_play_block_changed_ack(ack, sequence);
    (void)play_slot_send_frame(runtime.slot, ack);
}

// ---------------------------------------------------------------------------
//  P0/P1 drop：Serverbound Player Action(0x28) 的 DROP_ALL_ITEMS(3) / DROP_ITEM(4) /
//  RELEASE_USE_ITEM(5) / SWAP_ITEM_WITH_OFFHAND(6) 实处理
//
//  权威（1.21.11 jar 反汇编，铁律第四条）：
//    · `ServerboundPlayerActionPacket$Action` <clinit> 的 ordinal：
//        3=DROP_ALL_ITEMS / 4=DROP_ITEM / 5=RELEASE_USE_ITEM /
//        6=SWAP_ITEM_WITH_OFFHAND / 7=STAB；
//    · `ServerGamePacketListenerImpl.handlePlayerAction` tableswitch：
//        DROP_ALL_ITEMS → player.drop(false)（整栈）;
//        DROP_ITEM      → player.drop(true) （1 个）;
//        RELEASE_USE_ITEM → player.releaseUsingItem();
//        SWAP_ITEM_WITH_OFFHAND → PlayerSwapHandItemsEvent + setItemInHand 主/副手互换。
//  三者都会生成真实 ItemEntity（Add Entity 0x01, type=71 item），不是"不改世界"。
//
//  实现边界（不伪造、不改 java/**）：
//    · 背包是 Java 侧权威（每连接一个 PlayerInventoryImpl，JNI 按 entity_id 路由）；
//      native 只用**现有** Java 方法：networkItemId/itemCount/itemComponents（只读）+
//      consumeHeldItem（扣减）+ setCreativeItem（写普通物品，换手用）；
//    · 组件（自定义名/附魔）随掉落物实体走：itemdrop 侧车 nbt 列 → 0x61 组件段，
//      拾取回来仍是同一 ItemStack；
//    · 换手遇到带组件的物品 → **明确拒绝**：Java 侧没有无损写回 setter，
//      硬写会静默丢 NBT；宁可拒绝也不丢数据（日志写明原因）。
//    · 所有失败路径只记日志 + 计数，不断连（这些都是合法包）。
//  性能：本段只在 action 3..6 时执行（低频）；START/ABORT/STOP/STAB 热路径零新增分支。
// ---------------------------------------------------------------------------

/** 由 (yaw,pitch)（度）算 MC 视线向量：x=-sin(yaw)cos(pitch) / y=-sin(pitch) / z=cos(yaw)cos(pitch)。 */
void play_look_vector(float yaw_deg, float pitch_deg, double& vx, double& vy,
                      double& vz) noexcept {
    constexpr double kDegToRad = 3.14159265358979323846 / 180.0;
    const double yaw = static_cast<double>(yaw_deg) * kDegToRad;
    const double pitch = static_cast<double>(pitch_deg) * kDegToRad;
    vx = -std::sin(yaw) * std::cos(pitch);
    vy = -std::sin(pitch);
    vz = std::cos(yaw) * std::cos(pitch);
}

/** DataComponentPatch 是否"无组件"（空数组或 774 空补丁 {0,0}）。 */
bool play_component_patch_empty(const std::vector<std::uint8_t>& patch) noexcept {
    return patch.empty() ||
           (patch.size() == 2U && patch[0] == 0U && patch[1] == 0U);
}

/**
 * DROP_ALL_ITEMS(3) / DROP_ITEM(4)：真实扣背包并生成 item entity。
 *
 * <p>流程（先读后扣、扣成功才生成，绝不出现"物品没扣却掉出来"）：
 *  1) 读主手本地槽/网络 item id/数量/组件补丁；
 *  2) 空手 / 桥未就绪 / 组件超长 → 明确拒绝（不扣、不生成）；
 *  3) consumeHeldItem(amount)（1 或整栈）→ 返回剩余数量；负数 = 扣失败 → 拒绝；
 *  4) 排队给 tick 线程生成 item entity（Add Entity 0x01, type=71）+ 组件补丁 + 抛出速度；
 *  5) 回 Set Player Inventory(0x6A) 单槽同步给操作者（背包真扣可见）。
 */
bool play_drop_action_handled(std::uint64_t conn_index, std::int32_t action_ordinal,
                              PlayRuntime& runtime) {
    const bool drop_all =
        action_ordinal == static_cast<std::int32_t>(
                              mc::net::PlayPlayerActionType::drop_item_stack);
    if (!runtime.slot || runtime.slot->entity_id <= 0) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=%d -> REJECTED: no registered "
                "player slot (nothing dropped, nothing consumed)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
                action_ordinal);
        return true;
    }
    const std::int32_t entity_id = runtime.slot->entity_id;
    if (!inventory_bridge_ready()) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=%d -> REJECTED: inventory bridge "
                "not ready (JVM/class absent; nothing dropped, nothing consumed)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
                action_ordinal);
        return true;
    }
    const InventoryEntityScope scope(entity_id);
    const int held = inventory_held_slot();
    const int item_id =
        (held >= 0 && held < static_cast<int>(mc::net::kPlayInventoryLocalSlots))
            ? inventory_network_item_id(held)
            : -1;
    const int count = (item_id > 0) ? inventory_item_count(held) : 0;
    if (held < 0 || item_id <= 0 || count <= 0) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=%d DROP -> REJECTED: empty hand "
                "(held slot=%d itemId=%d count=%d; nothing dropped, nothing consumed)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
                action_ordinal, held, item_id, count);
        return true;
    }
    std::vector<std::uint8_t> patch;
    const int patch_rc =
        inventory_item_components(entity_id, held, patch, MC_ITEMDROP_NBT_STRIDE);
    if (patch_rc == -1) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=%d DROP -> REJECTED: component "
                "patch read failed (inventory bridge); nothing dropped/consumed",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
                action_ordinal);
        return true;
    }
    if (patch_rc == -2) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=%d DROP -> REJECTED: component "
                "patch exceeds itemdrop stride %u bytes (would need truncation = silent "
                "data loss; nothing dropped/consumed)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
                action_ordinal, static_cast<unsigned>(MC_ITEMDROP_NBT_STRIDE));
        return true;
    }
    const int amount = drop_all ? count : 1;
    const int remaining = static_cast<int>(inventory_call2(
        inventory_jni().consume, entity_id, amount, "consumeHeldItem(drop)", -1));
    if (remaining < 0) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=%d DROP -> REJECTED: "
                "consumeHeldItem(%d) failed (bridge/exception); nothing dropped",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
                action_ordinal, amount);
        return true;
    }
    const int dropped = count - remaining;
    if (dropped <= 0) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=%d DROP -> REJECTED: nothing "
                "consumed (count=%d remaining=%d)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
                action_ordinal, count, remaining);
        return true;
    }
    // 位置/速度：vanilla LivingEntity.drop → createItemStackToDrop（反编译
    // build/tmp/decompiled/net/minecraft/world/entity/LivingEntity.java:3956-3997）：
    //   位置 = (getX, getEyeY - 0.3F, getZ)；
    //   setDeltaMovement(
    //       -sin(yaw)*cos(pitch)*0.3 + cos(f2)*f3,                    // 水平 X
    //       -sin(pitch)*0.3 + 0.1 + (rand()-rand())*0.1,               // 垂直 Y
    //        cos(yaw)*cos(pitch)*0.3 + sin(f2)*f3                     // 水平 Z
    //   )（f3 = 0.02*rand，随机项这里省略：确定性可复现、客户端可见）。
    // play_look_vector 输出正好是 (-sin(yaw)cos(pitch), -sin(pitch), cos(yaw)cos(pitch))，
    // 所以三轴都只要 *0.3，Y 额外 +0.1 —— 修前 `vy = 0.2` 恒定覆盖了 -sin(pitch)*0.3，
    // 这就是"看哪都往上抛、无向前动能"的直接原因。
    const mc::net::PlayPosition position = runtime.position;
    double vx = 0.0;
    double vy = 0.0;
    double vz = 0.0;
    play_look_vector(position.yaw, position.pitch, vx, vy, vz);
    const double spawn_x = position.x;
    const double spawn_y = position.y + position.eye_height - 0.3;
    const double spawn_z = position.z;
    vx *= 0.3;
    vy = vy * 0.3 + 0.1;  // pitch=0 平视 → +0.1；pitch=90 看地 → -0.2；pitch=-90 看天 → +0.4
    vz *= 0.3;
    const bool queued = queue_itemdrop_spawn_for_player(
        spawn_x, spawn_y, spawn_z, item_id, dropped, vx, vy, vz,
        MC_ITEMDROP_THROWN_PICKUP_DELAY,
        static_cast<std::uint32_t>(entity_id), std::move(patch));
    if (drop_all) {
        ++runtime.drop_all_packets;
    } else {
        ++runtime.drop_item_packets;
    }
    if (!queued) {
        log_net("play conn=%llu Player Action(0x%X) action=%d DROP: consumed %d item(s) but "
                "itemdrop spawn queue FULL (4096) -> item(s) LOST (explicit; host tick not "
                "draining?)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
                action_ordinal, dropped);
    }
    (void)inventory_send_held_slot_sync(runtime.slot, conn_index, "drop item");
    log_net_hot("play conn=%llu Player Action(0x%X) action=%d DROP_%s: held slot=%d "
            "itemId=%d count=%d -> dropped=%d remaining=%d | item entity spawn queued "
            "(Add Entity 0x%X type=%d, pos=(%.2f,%.2f,%.2f), v=(%.3f,%.3f,%.3f), "
            "pickup_delay=%u, thrower=%d) + Set Player Inventory(0x%X) "
            "[drop_item_total=%llu drop_all_total=%llu]",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction), action_ordinal,
            drop_all ? "ALL_ITEMS" : "ITEM", held, item_id, count, dropped, remaining,
            static_cast<unsigned>(mc::net::kPlayClientboundAddEntity),
            mc::net::kPlayEntityTypeItem, spawn_x, spawn_y, spawn_z, vx, vy, vz,
            static_cast<unsigned>(MC_ITEMDROP_THROWN_PICKUP_DELAY), entity_id,
            static_cast<unsigned>(mc::net::kPlayClientboundSetPlayerInventory),
            static_cast<unsigned long long>(runtime.drop_item_packets),
            static_cast<unsigned long long>(runtime.drop_all_packets));
    return true;
}

/**
 * SWAP_ITEM_WITH_OFFHAND(6)：主手 ↔ 副手交换 + 双槽 0x6A 背包同步。
 *
 * <p>无组件（普通方块/工具）→ 用 Java 现有 {@code setCreativeItem} 写回两个槽
 * （本地槽映射到 InventoryMenu 菜单槽 36+held / 45），语义 = "两个槽内容互换"；
 * 有组件（自定义名/附魔/耐久）→ **明确拒绝**（Java 侧没有无损写回 setter，
 * 硬写会静默丢 NBT = 数据丢失；日志写明原因，不扣不改）。
 */
bool play_swap_offhand_action_handled(std::uint64_t conn_index, PlayRuntime& runtime) {
    if (!runtime.slot || runtime.slot->entity_id <= 0) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=6 SWAP -> REJECTED: no registered "
                "player slot (no state change)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction));
        return true;
    }
    const std::int32_t entity_id = runtime.slot->entity_id;
    if (!inventory_bridge_ready()) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=6 SWAP -> REJECTED: inventory "
                "bridge not ready (no state change)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction));
        return true;
    }
    const int held = inventory_held_slot();
    const int main_local = held;
    const int off_local = static_cast<int>(mc::net::kPlayInventoryLocalSlots) - 1;  // 40
    if (main_local < 0 || main_local >= static_cast<int>(mc::net::kPlayInventoryLocalSlots)) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=6 SWAP -> REJECTED: held slot=%d "
                "out of range (no state change)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction), held);
        return true;
    }
    std::vector<std::uint8_t> main_patch;
    std::vector<std::uint8_t> off_patch;
    const int main_patch_rc = inventory_item_components(entity_id, main_local, main_patch,
                                                        MC_ITEMDROP_NBT_STRIDE);
    const int off_patch_rc = inventory_item_components(entity_id, off_local, off_patch,
                                                       MC_ITEMDROP_NBT_STRIDE);
    if (main_patch_rc != 0 || off_patch_rc != 0) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=6 SWAP -> REJECTED: component "
                "read failed rc=%d/%d (no state change)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
                main_patch_rc, off_patch_rc);
        return true;
    }
    const bool lossless = play_component_patch_empty(main_patch) &&
                          play_component_patch_empty(off_patch);
    if (!lossless) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=6 SWAP -> REJECTED: item carries "
                "data components (main=%zuB offhand=%zuB) and this runtime has no lossless "
                "Java inventory setter (writing plain ItemStack would silently drop "
                "NBT/name/enchantments) -> no state change [explicit, not ignored]",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
                main_patch.size(), off_patch.size());
        return true;
    }
    const int main_id = inventory_network_item_id(main_local);
    const int main_count = (main_id > 0) ? inventory_item_count(main_local) : 0;
    const int off_id = inventory_network_item_id(off_local);
    const int off_count = (off_id > 0) ? inventory_item_count(off_local) : 0;
    if (main_id < 0 || off_id < 0) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=6 SWAP -> REJECTED: slot has a "
                "Material without item registry id (main=%d offhand=%d; not fabricated)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction), main_id,
                off_id);
        return true;
    }
    // 写回：副手菜单槽 45 ← 旧主手；主手菜单槽 36+held ← 旧副手。count<=0 = 清空该槽。
    constexpr std::int32_t kMenuOffhand = 45;  // InventoryMenu SHIELD_SLOT
    const std::int32_t main_menu = mc::net::kPlayInventoryMenuHotbarSlotStart + held;
    const int off_status =
        inventory_set_creative_item(entity_id, kMenuOffhand, main_count, main_id);
    const int main_status =
        inventory_set_creative_item(entity_id, main_menu, off_count, off_id);
    const bool written = (off_status == 1 || off_status == 2) &&
                         (main_status == 1 || main_status == 2);
    if (!written) {
        ++runtime.drop_rejected;
        log_net("play conn=%llu Player Action(0x%X) action=6 SWAP -> WRITE FAILED "
                "(offStatus=%d mainStatus=%d; inventory may be partially swapped — "
                "explicit, not silent)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction), off_status,
                main_status);
        return true;
    }
    // 双槽 0x6A：客户端背包立即反映交换结果（主手/副手各发一条）。
    (void)inventory_sync_slot_to_player(entity_id, main_local, "swap offhand main");
    (void)inventory_sync_slot_to_player(entity_id, off_local, "swap offhand off");
    ++runtime.swap_offhand_packets;
    log_net_hot("play conn=%llu Player Action(0x%X) action=6 SWAP_ITEM_WITH_OFFHAND applied: "
            "main slot=%d itemId=%d count=%d <-> offhand slot=%d itemId=%d count=%d | "
            "Set Player Inventory(0x%X) x2 -> self [swap_total=%llu]",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction), main_local,
            main_id, main_count, off_local, off_id, off_count,
            static_cast<unsigned>(mc::net::kPlayClientboundSetPlayerInventory),
            static_cast<unsigned long long>(runtime.swap_offhand_packets));
    return true;
}

/**
 * RELEASE_USE_ITEM(5)：释放使用（弓/食物）。本运行时**没有 active-use 状态机**
 * （Use Item(0x40) 的进食路径是即时的，没有 "开始使用 → 使用中 → 释放" 三态），
 * 因此按判据给**明确 UOE-style 拒绝**（诚实日志 + 计数），绝不伪造"已释放/已蓄力"，
 * 也绝不因合法包断连。
 */
bool play_release_use_action_handled(std::uint64_t conn_index, PlayRuntime& runtime) {
    ++runtime.release_use_packets;
    log_net_hot("play conn=%llu Player Action(0x%X) action=5 RELEASE_USE_ITEM accepted but "
            "NOT modelled (no active-use state machine for bow/food in this runtime) -> "
            "explicit UOE-style no-op, no fabricated release/cancel, connection kept "
            "[release_total=%llu]",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
            static_cast<unsigned long long>(runtime.release_use_packets));
    return true;
}

// ---------------------------------------------------------------------------
//  N5：Serverbound Player Action（0x28）—— 破块
//
//  action 合法域 0..7（全部接受，不再因 STAB(7)/丢弃等断开连接）：
//    · START(0)：**创造模式立即毁块**（Paper `instabuild → destroyAndAck`，见 A2）；
//                生存/冒险/旁观只登记破坏进度动画（生存发 0x05）；
//    · ABORT(1) ：取消该位置的破坏状态（清除裂纹动画），**绝不毁块**；
//    · STOP(2)  ：生存模式正常完成破块（保持既有行为）；
//    · STAB(7)  ：穿刺武器攻击（接受、不断连；实体命中结算未建模，见 A1）；
//    · 3..6     ：DROP_ALL(3)=整栈丢弃 / DROP_ITEM(4)=丢 1 个（扣背包 + 生成 item
//                 entity，见 play_drop_action_handled）/ RELEASE_USE(5)=明确 UOE-style
//                 no-op / SWAP_OFFHAND(6)=主副手交换（见 play_swap_offhand_action_handled）。
//  三种破坏动作**都回 Block Changed Ack(0x04)**（A1：Paper 统一 ackBlockChangesUpTo）。
//
//  流程（不信任客户端）：
//    1) 解析（结构非法/action 越界/负 sequence → 协议错误断开）；
//    2) 校验目标：已加载区块 / 已发给客户端 / y 域 / 距离 <= 6 格；
//    3) 读 store 旧 state → 写 air（state 0）→ commit（store 绑定 bridge 时 commit
//       逐条推 EV_BLOCK2，Java tick 线程据此派发 Bukkit BlockBreakEvent；插件取消
//       由既有 A-7 静默回滚，见 play_state.h N5 注释）；
//    4) Block Changed Ack(0x04) 给操作者（破坏动作进入本函数时即回）；Block
//       Update(0x08) 广播给所有玩家。
//    5) 审计 #1 修复：登记观察记录；tick 线程回滚落地后由 sweep 向所有在线玩家补发
//       Block Update(旧 state)（见 remember_block_rollback_watch/sweep_block_rollback_watches）。
//  返回值：false = 协议错误（截断/非法字段 → 断开）；校验失败只拒绝该包。
// ---------------------------------------------------------------------------
bool handle_play_player_action(std::uint64_t conn_index,
                               const mc::net::PacketView& packet,
                               PlayRuntime& runtime, std::string& why) {
    mc::net::PlayPlayerAction action;
    if (!mc::net::parse_play_player_action(packet, action, why)) {
        return false;  // 结构非法 = 协议错误
    }
    ++runtime.player_action_packets;
    const std::int32_t action_ordinal = action.action;

    // ---- A1（P0）：STAB(7) 穿刺武器攻击 ----
    //   Paper `handlePlayerAction` 有 `case STAB:`（SGPLI:1869）；客户端在
    //   `hio.java:428`（MultiPlayerGameMode#stab）发 0x28/action=7。旧解析器把合法域
    //   定成 0..6 → 协议错误断连。这里接受该动作、记账并返回 true（**不断开**）。
    //   实体命中结算（vanilla `PiercingWeapon.attack` → 前方实体的伤害）需要实体
    //   命中查询，本运行时尚未建模；因此只接受、不伪造伤害、不拒绝。
    if (action_ordinal ==
        static_cast<std::int32_t>(mc::net::PlayPlayerActionType::stab)) {
        ++runtime.stab_packets;
        if (runtime.stab_packets <= kPlayMoveAcceptLogCount) {
            log_net_hot("play conn=%llu Player Action(0x%X) action=7 STAB accepted "
                    "(piercing-weapon attack; not an error -> connection kept; "
                    "entity hit settlement not modelled) [stab_total=%llu]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
                    static_cast<unsigned long long>(runtime.stab_packets));
        }
        return true;
    }

    const bool is_start =
        action_ordinal == static_cast<std::int32_t>(
                              mc::net::PlayPlayerActionType::start_destroy_block);
    const bool is_abort =
        action_ordinal == static_cast<std::int32_t>(
                              mc::net::PlayPlayerActionType::abort_destroy_block);
    const bool is_stop =
        action_ordinal == static_cast<std::int32_t>(
                              mc::net::PlayPlayerActionType::stop_destroy_block);
    if (!is_start && !is_abort && !is_stop) {
        // ---- P0/P1 drop：3..6 实处理（jar 枚举 ordinal 权威）----
        //   3=DROP_ALL_ITEMS / 4=DROP_ITEM → 扣背包 + 生成 ItemEntity（Add Entity 0x01）
        //   5=RELEASE_USE_ITEM → 明确 UOE-style no-op（无 active-use 状态机）
        //   6=SWAP_ITEM_WITH_OFFHAND → 主/副手交换 + 双槽 0x6A 同步
        //   只有未知 action（解析器合法域 0..7 内已全部覆盖）才落回 ignored 记账。
        const bool is_drop_all =
            action_ordinal == static_cast<std::int32_t>(
                                  mc::net::PlayPlayerActionType::drop_item_stack);
        const bool is_drop_item =
            action_ordinal == static_cast<std::int32_t>(
                                  mc::net::PlayPlayerActionType::drop_item);
        const bool is_release =
            action_ordinal == static_cast<std::int32_t>(
                                  mc::net::PlayPlayerActionType::release_use_item);
        const bool is_swap =
            action_ordinal == static_cast<std::int32_t>(
                                  mc::net::PlayPlayerActionType::swap_item_with_offhand);
        if (is_drop_all || is_drop_item) {
            return play_drop_action_handled(conn_index, action_ordinal, runtime);
        }
        if (is_release) {
            return play_release_use_action_handled(conn_index, runtime);
        }
        if (is_swap) {
            return play_swap_offhand_action_handled(conn_index, runtime);
        }
        // 不可达（解析器合法域 0..7 已被 START/ABORT/STOP/STAB/3..6 全覆盖）；
        // 防御性记账 + 限流日志，绝不静默。
        ++runtime.player_action_ignored;
        if (runtime.player_action_ignored <= kPlayMoveAcceptLogCount) {
            log_net_hot("play conn=%llu Player Action(0x%X) action=%d pos=(%d,%d,%d) "
                    "unmodelled action (defensive; legal domain 0..7 fully covered) "
                    "[ignored_total=%llu]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction),
                    action_ordinal, action.x, action.y, action.z,
                    static_cast<unsigned long long>(runtime.player_action_ignored));
        }
        return true;
    }

    // ---- 破坏动作（START/ABORT/STOP）：sequence 必须 ack ----
    //   Paper 对这三种动作**统一** `ackBlockChangesUpTo(sequence)`（SGPLI:1968/1987），
    //   客户端用它清方块预测队列。旧实现只在 STOP 写入成功后才回 ack，创造 START
    //   永不 ack → 预测队列卡住。这里三种动作都回；负序号按 Paper 语义 = 协议错误。
    if (action.sequence < 0) {
        why = "player_action: negative sequence " + std::to_string(action.sequence);
        return false;
    }
    const std::int32_t action_gamemode = refresh_runtime_gamemode(runtime, conn_index);
    // A1/A2（P0）：**所有破坏动作**（创造 START / 生存 START / ABORT / STOP）进入这里
    // 就回 Block Changed Ack(0x04)。Paper 对三种动作统一 ackBlockChangesUpTo(sequence)
    // （SGPLI:1968/1987）；客户端据此确认方块预测。旧实现只在 STOP 写入成功后才回，
    // 创造模式 START（客户端唯一会发的破坏动作）永不 ack。
    ack_player_action_sequence(runtime, action.sequence);

    if (is_abort) {
        // ABORT(1)：取消该位置的破坏状态（vanilla `destroyBlockProgress(id,pos,-1)`），
        //   **绝不毁块**（不发 Block Update）。生存模式清除已广播的挖掘裂纹（stage=-1）；
        //   创造模式本来没有 0x05 进度，无需发。ack 已在上方统一发出。
        if (action_gamemode == 0 && runtime.slot != nullptr && runtime.dig_anim_active) {
            runtime.dig_anim_active = false;
            runtime.dig_anim_stage = -1;
            const std::uint64_t anim_sent = broadcast_play_block_destruction(
                runtime.slot->entity_id, runtime.dig_anim_x, runtime.dig_anim_y,
                runtime.dig_anim_z, -1);
            ++runtime.dig_anim_packets;
            log_net_hot("play conn=%llu Block Destruction(0x%X) pos=(%d,%d,%d) "
                    "stage=-1 -> %llu other player(s) (dig ABORT)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayClientboundBlockDestruction),
                    runtime.dig_anim_x, runtime.dig_anim_y, runtime.dig_anim_z,
                    static_cast<unsigned long long>(anim_sent));
        }
        return true;
    }

    // ---- A2（P0）：创造模式 START 立即毁块 ----
    //   Paper `ServerPlayerGameMode.handleBlockBreakAction`:
    //     `if (player.getAbilities().instabuild) { destroyAndAck(pos, sequence,
    //      "creative destroy"); return; }`
    //   客户端创造分支**只发 START、永不发 STOP**（`hio.java:94-104/167-180`；
    //   STOP 只在生存进度 >= 1.0 时发，`hio.java:202`）。旧实现只认 STOP ⇒ 真实
    //   客户端创造挖方块被忽略（幽灵方块/回弹）。这里把 creative START 直接送进
    //   下方共享破块完成路径（写 store + 广播 Block Update + 掉落判断，创造无掉落）。
    const bool creative_instant_break = is_start && action_gamemode == 1;
    if (is_start && !creative_instant_break) {
        // 生存 START：只登记破坏进度动画（vanilla destroyBlockProgress id/pos/stage 0），
        // 不写 store；真正毁块由 STOP 完成（既有生存行为不变）。创造模式无 0x05 动画。
        if (action_gamemode == 0 && runtime.slot != nullptr) {
            // 换目标：先把上一处的裂纹清掉（vanilla 一次只跟踪一个挖掘目标）。
            if (runtime.dig_anim_active &&
                (runtime.dig_anim_x != action.x || runtime.dig_anim_y != action.y ||
                 runtime.dig_anim_z != action.z)) {
                (void)broadcast_play_block_destruction(
                    runtime.slot->entity_id, runtime.dig_anim_x, runtime.dig_anim_y,
                    runtime.dig_anim_z, -1);
                ++runtime.dig_anim_packets;
            }
            runtime.dig_anim_active = true;
            runtime.dig_anim_x = action.x;
            runtime.dig_anim_y = action.y;
            runtime.dig_anim_z = action.z;
            runtime.dig_anim_start = std::chrono::steady_clock::now();
            runtime.dig_anim_stage = 0;
            // 第 48 轮（B3-2）：真实硬度 + 工具 → 预期耗时，驱动 0x05 进度阶段。
            int expected_ticks = -2;
            mc_chunk_store* anim_store = mc_store_current();
            if (anim_store != nullptr) {
                const std::uint32_t anim_state =
                    mc_store_get(anim_store, action.x, action.y, action.z);
                if (anim_state != 0U) {
                    expected_ticks = inventory_block_break_ticks(
                        static_cast<int>(anim_state), runtime.slot->entity_id);
                }
            }
            runtime.dig_anim_total_ms = expected_ticks > 0
                ? static_cast<std::int64_t>(expected_ticks) * 50
                : (expected_ticks == 0 ? 50 : 1800);
            const std::uint64_t anim_sent = broadcast_play_block_destruction(
                runtime.slot->entity_id, action.x, action.y, action.z, 0);
            ++runtime.dig_anim_packets;
            log_net_hot("play conn=%llu Block Destruction(0x%X) pos=(%d,%d,%d) "
                    "stage=0 -> %llu other player(s) (dig START; expected_ticks=%d total_ms=%lld)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayClientboundBlockDestruction),
                    action.x, action.y, action.z,
                    static_cast<unsigned long long>(anim_sent), expected_ticks,
                    static_cast<long long>(runtime.dig_anim_total_ms));
        }
        return true;
    }

    // ---- 共享破块完成路径：创造 START（立即毁块）或 STOP(2) ----
    ++runtime.break_packets;
    // ---- block_destruction(0x05) 收尾：STOP = 挖掘结束 ----
    // vanilla 破块完成时 ServerLevel.destroyBlockProgress(id, pos, -1)：向**其他**玩家
    // 广播 stage=-1 清除裂纹（破坏者本人本来就没收到过）。生存模式才发；创造 START
    // 不走破坏进度动画（无 0x05）。
    if (is_stop && action_gamemode == 0 && runtime.slot != nullptr) {
        const std::uint64_t anim_sent = broadcast_play_block_destruction(
            runtime.slot->entity_id, action.x, action.y, action.z, -1);
        ++runtime.dig_anim_packets;
        runtime.dig_anim_active = false;
        runtime.dig_anim_stage = -1;
        log_net_hot("play conn=%llu Block Destruction(0x%X) pos=(%d,%d,%d) stage=-1 -> "
                "%llu other player(s) (dig STOP/completed)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayClientboundBlockDestruction), action.x,
                action.y, action.z, static_cast<unsigned long long>(anim_sent));
    }
    mc_chunk_store* store = mc_store_current();
    const mc::net::PlayBlockTargetResult target =
        mc::net::play_validate_block_target(runtime.position, runtime.chunk_view, store,
                                            action.x, action.y, action.z);
    if (target.status != mc::net::PlayBlockTargetStatus::ok) {
        ++runtime.break_rejected;
        if (runtime.break_rejected <= kPlayMoveRejectLogLimit ||
            runtime.break_rejected % 100 == 0) {
            log_net_hot("play conn=%llu Block Break(0x%X) pos=(%d,%d,%d) REJECTED: %s "
                    "[rejected_total=%llu; store unchanged]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction), action.x,
                    action.y, action.z, target.reason.c_str(),
                    static_cast<unsigned long long>(runtime.break_rejected));
        }
        return true;  // 拒绝这一包，连接保留
    }

    const std::uint32_t old_state =
        mc::net::play_store_read_block(store, action.x, action.y, action.z);
    if (managed_break_enabled.load(std::memory_order_acquire) &&
        mc::containers::kind_of_state(old_state) != mc::containers::Kind::none) {
        const mc::containers::Position position{action.x, action.y, action.z};
        if (runtime.slot && action_gamemode < 2 &&
            enqueue_managed_placement({store, position, mc::containers::block_generation(store, position),
                old_state, 0, runtime.slot->entity_id, 0, action.sequence, 0, action_gamemode == 1})) {
            return true;
        }
        ++runtime.break_rejected;
        WriteBuffer correction;
        mc::net::append_play_block_update(correction, action.x, action.y, action.z, old_state);
        if (runtime.slot) (void)play_slot_send_frame(runtime.slot, correction);
        return true;
    }
    // task-193：破坏容器（hopper/dispenser/brewing 等）时先记录内容物；survival 破块
    // 的掉落路径（deferred 确认 / 无事件通道立即路径）会将其生成掉落物实体；creative
    // 维持既有"无掉落"口径（不登记）。
    std::vector<PendingContainerDrop> container_drops;
    if (old_state != 0U && action_gamemode == 0) {
        const auto break_container_kind = mc::containers::kind_of_state(old_state);
        if (break_container_kind != mc::containers::Kind::none) {
            mc::containers::Snapshot contents;
            if (mc::containers::read(store, {action.x, action.y, action.z},
                                     break_container_kind, contents) ==
                mc::containers::Status::ok) {
                for (int slot = 0; slot < contents.slot_count; ++slot) {
                    const auto& stack = contents.slots[static_cast<std::size_t>(slot)];
                    if (stack.count <= 0) continue;
                    const int item_id = furnace_item_id_by_name(stack.id.c_str());
                    if (item_id <= 0) continue;
                    container_drops.push_back(PendingContainerDrop{item_id, stack.count});
                }
            }
        }
    }
    // 事件生产者修复：把"谁破坏的"（本连接的真实玩家 entity id）随 EV_BLOCK2_WIDE 的
    // reserved 高位带上，Java 侧据此构造真实 BlockBreakEvent.getPlayer()（不再是 null）。
    const std::int32_t break_actor_entity_id =
        (runtime.slot != nullptr) ? runtime.slot->entity_id : -1;
    const mc::net::PlayStoreWriteResult write = mc::net::play_store_write_block(
        store, action.x, action.y, action.z, old_state, 0U, nullptr, break_actor_entity_id);
    if (!write.ok) {
        ++runtime.break_rejected;
        log_net("play conn=%llu Block Break(0x%X) pos=(%d,%d,%d) REJECTED: store write "
                "failed: %s [rejected_total=%llu; store unchanged]",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction), action.x,
                action.y, action.z, write.reason.c_str(),
                static_cast<unsigned long long>(runtime.break_rejected));
        if (runtime.slot) {
            WriteBuffer correction;
            mc::net::append_play_block_update(correction, action.x, action.y, action.z,
                mc::net::play_store_read_block(store, action.x, action.y, action.z));
            (void)play_slot_send_frame(runtime.slot, correction);
        }
        return true;
    }
    ++runtime.breaks_applied;

    // Block Changed Ack(0x04) 已在进入破坏动作时统一回给操作者（见上方
    // ack_player_action_sequence；Paper 对 START/ABORT/STOP 统一 ackBlockChangesUpTo）。
    const std::uint64_t recipients =
        broadcast_play_block_update(action.x, action.y, action.z, 0U);
    runtime.block_update_recipients += recipients;
    ++runtime.block_update_broadcasts;
    // 第 49 轮（B3-3）：破坏门一半 → 另一格一并移除；邻接模组栅栏/墙取消/更新连接。
    apply_mod_block_shape_followups(store, static_cast<int>(old_state), 0,
                                    action.x, action.y, action.z, false);
    // 本轮（lead 修正）：**不在此处发 sound_effect**。实测 Paper 的 sound_effect 里没有
    // 方块破坏音——vanilla 的破块音是客户端本地预测播放，服务端不发；这里再发一遍会让
    // 真实客户端听到两遍。方块音效只保留编码器（append_play_sound_effect），不接线。
    log_net_hot("play conn=%llu Block Break(0x%X) pos=(%d,%d,%d) old_state=%u -> air "
            "(state 0) | store_write=%s old=%u | Block Changed Ack(0x%X) seq=%d -> self "
            "| Block Update(0x%X) state=0 -> %llu player(s) | %s",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayServerboundPlayerAction), action.x,
            action.y, action.z, old_state, write.changed ? "applied" : "no-change",
            write.old_state, static_cast<unsigned>(mc::net::kPlayClientboundBlockChangedAck),
            action.sequence, static_cast<unsigned>(mc::net::kPlayClientboundBlockUpdate),
            static_cast<unsigned long long>(recipients),
            write.event_queued
                ? "EV_BLOCK2 queued for plugin dispatch (BlockBreakEvent on Java tick thread)"
                : "bridge absent (no JVM/plugin dispatch): event NOT queued");
    // 审计 #1 高危修复（方案 B）：这次写入已广播、且插件可能取消（EV_BLOCK2 已入环）。
    // 登记观察记录；若 A-7 回滚把 store 恢复成 old_state，sweep 会向所有在线玩家补发
    // Block Update(old_state)，让客户端（操作者预测 + 其他玩家）与权威状态一致。
    //
    // 审计 #4 高危修复：掉落**不在**这里入包 —— 先登记 break_drop 观察记录，等
    // 确认窗口结束（store 仍是 air = 插件没有取消）后才由 sweep 发放；
    // 若 A-7 回滚（插件取消）则只补发 Block Update、绝不发放掉落（否则 = 复制方块）。
    //
    // A2（P0）：vanilla `ServerPlayerGameMode.destroyBlock` 对 **creative** 只
    // removeBlock、**不生成掉落物/不入背包**（Paper 实测 creative 破块 0 个
    // spawn_entity）。因此只有 survival(0) 才登记掉落：creative/adventure/
    // spectator 一律不发放（也不登记观察记录，sweep 不会多包）。创造 START 与
    // 生存 STOP 共用本路径，故创意立即毁块天然无掉落。
    // 注：有效模式已在上方"破坏动作"处取过一次（action_gamemode），这里直接复用。
    if (old_state != 0U && action_gamemode == 0) {
        if (write.event_queued) {
            const int actor_entity_id = runtime.slot ? runtime.slot->entity_id : -1;
            remember_block_rollback_watch(action.x, action.y, action.z, 0U, old_state,
                                          BlockWatchKind::break_drop, actor_entity_id,
                                          -1, 0U, 1, std::move(container_drops));
            log_net_hot("play conn=%llu Block Break drop DEFERRED: state=%u (%s) -> wait for "
                    "plugin event result (confirm_window=%lldms; cancelled -> no drop)",
                    static_cast<unsigned long long>(conn_index), old_state,
                    inventory_material_name(static_cast<int>(old_state)).c_str(),
                    static_cast<long long>(kBlockDropConfirmWindow.count()));
        } else {
            // 没有事件通道（bridge absent / 无 JVM 插件派发）：不存在取消可能 -> 立即发放。
            // L-P2-04：只扣/只同步**操作者自己**的背包（连接线程上 thread_local 已是
            // 本连接 entity_id；再用显式 scope 保证 sweep 线程模型变化时不串台）。
            const int actor_entity_id = runtime.slot ? runtime.slot->entity_id : -1;
            const InventoryEntityScope drop_scope(actor_entity_id);
            const long long drop_packed =
                inventory_collect_block_drop_detailed(static_cast<int>(old_state), 1);
            const int drop_added =
                (drop_packed >= 0LL) ? static_cast<int>(drop_packed & 0xFFFFLL) : 0;
            const int drop_slot =
                (drop_packed >= 0LL) ? static_cast<int>((drop_packed >> 16) & 0x3FLL) : -1;
            const std::string drop_name =
                inventory_material_name(static_cast<int>(old_state));
            log_net_hot("play conn=%llu Block Break drop: state=%u (%s) -> inventory "
                    "added=%d %s",
                    static_cast<unsigned long long>(conn_index), old_state,
                    drop_name.empty() ? "?" : drop_name.c_str(), drop_added,
                    drop_added > 0
                        ? "(无插件事件通道 -> 兼容旧行为立即入包; 有事件通道时改走"
                          " P1-10 掉落物实体)"
                        : "(未放入: 背包满或该 state 无对应物品)");
            if (drop_added > 0) {
                // 性能：只同步掉落落位的单槽（0x6A），且只发给操作者自己。
                (void)inventory_sync_slot_to_player(actor_entity_id, drop_slot,
                                                    "block break drop (immediate)");
            }
            // task-193：无事件通道时容器内容物直接入队掉落物实体（无取消风险）。
            if (!container_drops.empty()) {
                (void)queue_container_drops(action.x, action.y, action.z, container_drops);
            }
        }
    }
    return true;
}

// ---------------------------------------------------------------------------
//  N5：Serverbound Use Item On（0x3F）—— 放块（真实物品驱动）
//
//  物品来源：主手真实背包（Java `InventoryBridge.placeHeldBlock()` 经 JNI，**原子**：
//  读 held slot + 读 ItemStack + 判方块 + 解析 registry default state + 扣 1 全部在
//  同一把锁内）。空手/非方块/注册表未挂载 -> 0 -> **明确拒绝**，绝不回退默认 stone。
//
//  顺序（审计 #3 高危修复）：先扣物品（原子），扣成功才写 store；写 store 失败 ->
//  `rollbackHeldBlock()` 精确退还 1 个；目标本来就是同 state（no-change）-> 同样退还。
//  这样"扣物品失败"从结构上就不可能让方块落地（旧顺序是写块之后才扣 = 无限免费放块）。
//
//  放置位置按 vanilla 语义：命中方块 + 命中面法向（face）。命中面/放置位置都要过
//  与破块相同的校验（距离/已加载/已发送区块/y 域）。
//
//  事件（P1-14 已接线）：写入成功后由 play_store_write_block 推 **EV_BLOCK_PLACE
//  （type=4）**——在 EV_BLOCK2 的坐标/新旧 state 字段上**只追加** entity_id（谁）、
//  item_id（用什么）、face（哪个面）、item_remaining（扣后剩余，用于还原事件
//  ItemStack 数量）。Java tick 线程解析后派发**真实 Bukkit `BlockPlaceEvent`**
//  （placed Block / replacedState / ItemStack itemInHand / Player / BlockFace），
//  因此插件可以像原版一样拦截网络放块；取消 → Java 侧 A-7 storeApplySilent 把 world
//  回滚成写前 state，连接线程的 sweep 观察记录（place_refund）随后：
//    · 向所有在线玩家补发 Block Update(old_state)（客户端纠正，P1-15）；
//    · 把已扣的 1 个物品退还原槽（place REFUND）。
//  破块仍走 EV_BLOCK2（type=3）→ BlockBreakEvent，语义不变。
//
//  测试注入：`MCCHAJIAN_TEST_PLACE_STORE_FAIL=1` 时，扣物品后强制 store 写失败，
//  用于验证"写块失败 -> 退还"补偿路径（默认关闭、零输出）。
// ---------------------------------------------------------------------------
bool place_store_fail_injected() {
    static const bool enabled = []() {
        const char* value = std::getenv("MCCHAJIAN_TEST_PLACE_STORE_FAIL");
        return value != nullptr && value[0] != '\0' && std::strcmp(value, "0") != 0;
    }();
    return enabled;
}

// 测试注入：`MCCHAJIAN_TEST_INJECT_CPP_EXCEPTION=1` 时，每个 PLAY serverbound 包进入
// handle_play_packet 后立刻 throw std::runtime_error —— 用于验证异常护栏（宿主不崩、
// 连接被关、日志明确）。默认关闭（静态缓存，热路径只有 1 次 const bool 读 + 分支）。
bool net_test_exception_injected() {
    static const bool enabled = []() {
        const char* value = std::getenv("MCCHAJIAN_TEST_INJECT_CPP_EXCEPTION");
        return value != nullptr && value[0] != '\0' && std::strcmp(value, "0") != 0;
    }();
    return enabled;
}

void correct_managed_placement(const PlaySlotPtr& slot, mc::containers::Position pos,
                               std::uint32_t state, int sequence) {
    WriteBuffer frame;
    mc::net::append_play_block_update(frame, pos.x, pos.y, pos.z, state);
    mc::net::append_play_block_changed_ack(frame, sequence);
    (void)play_slot_send_frame(slot, frame);
}

bool enqueue_managed_placement(ManagedPlacement request) {
    std::lock_guard<std::mutex> guard(managed_placement_mutex);
    constexpr std::size_t kMaxQueuedPlacements = 64;
    const auto& enabled = request.after == 0 ? managed_break_enabled : managed_placement_enabled;
    if (!enabled.load(std::memory_order_relaxed) ||
        managed_placements.size() >= kMaxQueuedPlacements) {
        return false;
    }
    managed_placements.push_back(request);
    managed_placement_queued.store(true, std::memory_order_release);
    return true;
}

// commitManagedPlacement 在同一把背包锁内复核槽、物品、数量和模式，执行一次
// applyManagedPlacement(token)，仅在方块 CAS 成功后才消耗 1 份（创造模式除外）。
bool commit_managed_item(const ManagedPlacement& request) {
    if (!inventory_jni_ensure() || applying_managed_placement) return false;
    InventoryJni& jni = inventory_jni();
    bool attached = false;
    JNIEnv* env = inventory_attach(jni, attached);
    bool committed = false;
    if (env && jni.commit_managed_placement) {
        applying_managed_placement = &request;
        committed = env->CallStaticBooleanMethod(jni.cls, jni.commit_managed_placement,
            static_cast<jint>(request.entity_id), request.held_preview,
            request.creative ? JNI_TRUE : JNI_FALSE,
            static_cast<jlong>(reinterpret_cast<std::intptr_t>(&request))) == JNI_TRUE;
        applying_managed_placement = nullptr;
        inventory_jni_note_exception(env, "commitManagedPlacement");
    }
    inventory_detach(jni, attached);
    if (!committed) {
        // 第 147 轮（round 109）：静默回滚不可诊断——commit 失败明确记日志（含实体/预览）。
        log_net_hot("managed placement Java commit returned false: entity=%d item=%d "
                    "slot=%d remaining=%d creative=%d",
                    static_cast<int>(request.entity_id),
                    inventory_place_item_id(request.held_preview),
                    inventory_place_slot(request.held_preview),
                    inventory_place_remaining(request.held_preview),
                    request.creative ? 1 : 0);
    }
    return committed;
}

void broadcast_menu_level_event(mc::containers::Position p, int event_id, int data) {
    // PLAY 774 ClientboundLevelEventPacket: COMPOSTER_FILL=1500, SMITHING_TABLE_USE=1044。
    constexpr int kLevelEvent = 0x2D;
    const auto packed = ((static_cast<std::uint64_t>(p.x) & 0x3FFFFFFULL) << 38) |
                        ((static_cast<std::uint64_t>(p.z) & 0x3FFFFFFULL) << 12) |
                         (static_cast<std::uint64_t>(p.y) & 0xFFFULL);
    WriteBuffer payload, frame;
    payload.append_i32(event_id);
    payload.append_i64(static_cast<std::int64_t>(packed));
    payload.append_i32(data);
    payload.append_u8(0);
    packet_append(frame, kLevelEvent, payload.data(), payload.size());
    (void)broadcast_play_world_frame(frame);
}

bool handle_composter(PlayRuntime& runtime, mc_chunk_store* store, const PlayUseItemOn& use,
                      std::uint32_t state, int mode) {
    const int level = mc::compost::level(state);
    if (level < 0) return false;
    const mc::containers::Position pos{use.x, use.y, use.z};
    const auto correct = [&] {
        correct_managed_placement(runtime.slot, pos, play_store_read_block(store, pos.x, pos.y, pos.z),
                                  use.sequence);
        return true;
    };
    // 通用放置读取主手。副手请求不能落入该分支而意外扣掉主手方块。
    if (use.hand != 0 || !runtime.slot || (mode != 0 && mode != 1)) return correct();
    if (runtime.sneaking) return false;
    if (level == 8) {
        if (!mc::compost::extract(store, pos)) return correct();
    } else {
        const int held = inventory_held_slot();
        if (held < 0 || held > 8) return correct();
        const int item = inventory_network_item_id(held);
        // 空手点到已被漏斗或另一玩家取空的桶也必须确认预测序号，回送最新桶状态。
        if (item <= 0) return correct();
        const auto probability = mc::compost::chance(item);
        if (probability == 0.0F) return false; // PASS：非堆肥料仍可正常放置。
        if (level == 7) {
            mc::compost::observe_full(store, pos);
            return correct();
        }
        const int count = inventory_item_count(held);
        if (count <= 0 || count > kPlaceRemainingMask || place_store_fail_injected()) return correct();
        // 非方块物品也能投料。这里仅组装预览，真正的权威校验在背包锁内完成。
        const jlong preview = (static_cast<jlong>(item) << kPlaceItemIdShift) |
                              (static_cast<jlong>(held) << kPlaceSlotShift) |
                              (static_cast<jlong>(count) << kPlaceRemainingShift);
        const bool raised = mc::compost::raises(level, probability);
        ManagedPlacement request{store, pos, mc::containers::block_generation(store, pos),
            state, state + (raised ? 1u : 0u), runtime.slot->entity_id, use.face, use.sequence,
            preview, mode == 1};
        request.compost = true;
        if (!commit_managed_item(request)) {
            (void)inventory_sync_slot_to_player(request.entity_id, held, "compost rejected");
            return correct();
        }
        if (!request.creative) {
            (void)inventory_sync_slot_to_player(request.entity_id, held, "compost");
        }
        broadcast_menu_level_event(pos, 1500, raised ? 1 : 0);
    }
    WriteBuffer ack;
    append_play_block_changed_ack(ack, use.sequence);
    (void)play_slot_send_frame(runtime.slot, ack);
    return true;
}

// 本块内独立实现（与下方 survival_block_name 同义；避免跨命名空间前置声明歧义）。
std::string dim_block_name(mc_chunk_store* store, int x, int y, int z) {
    if (store == nullptr) return {};
    const std::uint32_t state = mc::net::play_store_read_block(store, x, y, z);
    const auto block = mc_reg_block_of_state_exact(state);
    const char* name = block < mc_reg_block_count() ? mc_reg_block_name(block) : nullptr;
    return name != nullptr ? std::string(name) : std::string();
}

// ---------------------------------------------------------------------------
//  B2：多维度辅助（方块状态查找 / 按需加载区块 / 下界传送门搜索与搭建 / 点燃）
//
//  传送门语义（如实）：obsidian 框（内空 2 宽 × 3 高，axis=x 或 z）+ flint_and_steel
//  点燃 → 内部生成 nether_portal[axis]；玩家站在 portal 中 4 s（80 tick）→ 切维度：
//  overworld(x,z) ↔ nether(x/8,z/8)；落点附近 16 格内已有传送门则复用，否则按目标
//  地表搭建（obsidian 框 + portal）。末地无传送门（用 /execute in ... run tp 进入）。
// ---------------------------------------------------------------------------
std::uint32_t dim_block_state(const char* name, const char* const* keys = nullptr,
                              const char* const* vals = nullptr, int n = 0) {
    if (name == nullptr) return 0;
    const std::uint32_t count = mc_reg_block_count();
    for (std::uint32_t i = 0; i < count; ++i) {
        const char* bn = mc_reg_block_name(i);
        if (bn != nullptr && std::strcmp(bn, name) == 0) {
            const std::uint32_t st = mc_reg_state_of(
                i, keys, vals, static_cast<std::uint32_t>(n));
            return st <= 0xFFFFu ? st : 0;
        }
    }
    return 0;
}

bool dim_load_chunk(mc_chunk_store* s, int cx, int cz) {
    if (s == nullptr) return false;
    char err[128] = {};
    const int rc = mc_store_load_chunk(s, cx, cz, err, sizeof(err));
    return rc == MC_STORE_CHUNK_LOADED || rc == MC_STORE_CHUNK_MISSING;
}

bool dim_is_air_name(const std::string& n) {
    return n.empty() || n == "air" || n == "cave_air" || n == "void_air";
}
bool dim_is_lava_name(const std::string& n) { return n == "lava" || n == "flowing_lava"; }
bool dim_is_water_name(const std::string& n) { return n == "water" || n == "bubble_column" || n == "flowing_water"; }

// 在目标维度 store 的 (tx, ty_hint, tz) 附近找现成传送门或搭建一个。
// 成功写回玩家落点 (ox, oy, oz)（站在 portal 方块内）；调用方须先把 TLS 切到 s。
bool ensure_portal_in_store(mc_chunk_store* s, int dim, int tx, int y_hint, int tz,
                            double* ox, double* oy, double* oz) {
    if (s == nullptr || ox == nullptr || oy == nullptr || oz == nullptr) return false;
    if (dim != 0 && dim != 1) return false;
    if (tx < -29999000 || tx > 29999000 || tz < -29999000 || tz > 29999000) return false;
    const int ccx = tx >> 4;
    const int ccz = tz >> 4;
    for (int dx = -1; dx <= 1; ++dx) {
        for (int dz = -1; dz <= 1; ++dz) (void)dim_load_chunk(s, ccx + dx, ccz + dz);
    }
    // 1) 搜索已有传送门（x/z ±16，y 范围按维度）。
    const int ylo = dim == 0 ? std::max(-60, y_hint - 24) : std::max(3, y_hint - 24);
    const int yhi = dim == 0 ? std::min(300, y_hint + 24) : std::min(124, y_hint + 24);
    for (int x = tx - 16; x <= tx + 16; ++x) {
        for (int z = tz - 16; z <= tz + 16; ++z) {
            for (int y = yhi; y >= ylo; --y) {
                if (dim_block_name(s, x, y, z) == "nether_portal") {
                    *ox = static_cast<double>(x) + 0.5;
                    *oy = static_cast<double>(y);
                    *oz = static_cast<double>(z) + 0.5;
                    return true;
                }
            }
        }
    }
    // 2) 搭建新传送门：找地表。
    int y0 = 0;
    if (dim == 1) {
        auto solid_at = [&](int y) {
            const std::string n = dim_block_name(s, tx, y, tz);
            return !dim_is_air_name(n) && !dim_is_lava_name(n) && n != "nether_portal" &&
                   n != "fire" && n != "soul_fire";
        };
        int probe = std::min(118, std::max(36, y_hint + 8));
        // 起点可能埋在地形里：先向上爬到空气，再向下找最高实心面（避免把传送门修进山体）。
        while (probe < 122 && solid_at(probe)) ++probe;
        int surf = -1;
        for (int y = probe; y >= 2; --y) {
            if (solid_at(y)) {
                surf = y;
                break;
            }
        }
        if (surf < 2) surf = 31;
        y0 = surf + 1;
    } else {
        const int start = std::min(300, std::max(-50, y_hint + 8));
        int surf = -10000;
        for (int y = start; y >= -62; --y) {
            const std::string n = dim_block_name(s, tx, y, tz);
            if (!dim_is_air_name(n) && !dim_is_water_name(n) && !dim_is_lava_name(n) &&
                n != "nether_portal" && n != "fire" && n != "soul_fire") {
                surf = y;
                break;
            }
        }
        if (surf < -62) {
            // 无地表（虚空/未生成）：在 y_hint 附近用黑曜石平台自建落点。
            surf = std::max(-60, std::min(280, y_hint - 1));
        }
        y0 = surf + 1;
    }
    const std::uint32_t obsidian = dim_block_state("obsidian");
    const char* axis_keys[] = {"axis"};
    const char* axis_vals[] = {"x"};
    const std::uint32_t portal_x = dim_block_state("nether_portal", axis_keys, axis_vals, 1);
    if (obsidian == 0 || portal_x == 0 || y0 < 1 || y0 + 3 > 320) return false;
    const int x0 = tx;
    const int z0 = tz;
    auto put = [&](int x, int y, int z, std::uint32_t st) -> bool {
        const std::uint32_t old = mc_store_get(s, x, y, z);
        if (old == st) return true;
        return play_store_write_block(s, x, y, z, old, st).ok;
    };
    for (int x = x0 - 1; x <= x0 + 2; ++x) {
        if (!put(x, y0 - 1, z0, obsidian)) return false;
        if (!put(x, y0 + 3, z0, obsidian)) return false;
    }
    for (int y = y0; y <= y0 + 2; ++y) {
        if (!put(x0 - 1, y, z0, obsidian)) return false;
        if (!put(x0 + 2, y, z0, obsidian)) return false;
        if (!put(x0, y, z0, portal_x)) return false;
        if (!put(x0 + 1, y, z0, portal_x)) return false;
    }
    *ox = static_cast<double>(x0) + 0.5;
    *oy = static_cast<double>(y0);
    *oz = static_cast<double>(z0) + 0.5;
    return true;
}

// ============================================================================
//  第 137 轮（round 104）：末地传送门（ender_eye 填框 → 12 眼激活 3x3 end_portal →
//  站入传送至末地；末地平台含返回 end_portal → 站入回到进入前的要塞端门位置）。
//  边界：末地平台为固定 (0, 99, 0) 5×5 黑曜石 + (0,100,0) 返回门；到达 (0.5,100,2.5)；
//  返回目标 = 离开主世界时的位置（end_return_*；通常即要塞端门中心），200 tick 冷却；
//  未通过端门进入末地（如 /execute in the_end）者无返回点 → 返回门不传送（明确日志）。
// ============================================================================
bool read_end_frame_props(std::uint32_t st, bool* eye, std::string* facing) {
    if (eye != nullptr) *eye = false;
    if (facing != nullptr) *facing = "north";
    const char* keys[8] = {};
    const char* vals[8] = {};
    const std::uint32_t n = mc_reg_state_props(st, keys, vals, 8);
    bool ok = false;
    for (std::uint32_t i = 0; i < n && i < 8; ++i) {
        if (keys[i] == nullptr || vals[i] == nullptr) continue;
        if (std::strcmp(keys[i], "eye") == 0) {
            if (eye != nullptr) *eye = std::strcmp(vals[i], "true") == 0;
            ok = true;
        } else if (std::strcmp(keys[i], "facing") == 0) {
            if (facing != nullptr) *facing = vals[i];
        }
    }
    return ok;
}

// 12 眼齐 → 在 5×5 框架环中心写 3×3 end_portal（只替换空气；广播 Block Update）。
// 成功返回 true 并写中心坐标；未激活/已开返回 false。
bool try_open_end_portal(mc_chunk_store* s, int fx, int fy, int fz, int dim,
                         int* out_cx, int* out_cz) {
    if (s == nullptr) return false;
    const std::uint32_t end_portal = dim_block_state("end_portal");
    if (end_portal == 0) return false;
    for (int ccx = fx - 2; ccx <= fx + 2; ++ccx) {
        for (int ccz = fz - 2; ccz <= fz + 2; ++ccz) {
            bool ring_ok = true;
            bool all_eyes = true;
            int frames = 0;
            for (int dz = -2; dz <= 2 && ring_ok; ++dz) {
                for (int dx = -2; dx <= 2; ++dx) {
                    const int ax = dx < 0 ? -dx : dx;
                    const int az = dz < 0 ? -dz : dz;
                    if (ax != 2 && az != 2) continue;
                    if (ax == 2 && az == 2) continue;
                    const std::uint32_t st = play_store_read_block(s, ccx + dx, fy, ccz + dz);
                    if (st == 0) {
                        ring_ok = false;
                        break;
                    }
                    const auto blk = mc_reg_block_of_state_exact(st);
                    const char* nm = blk < mc_reg_block_count() ? mc_reg_block_name(blk) : nullptr;
                    if (nm == nullptr || std::strcmp(nm, "end_portal_frame") != 0) {
                        ring_ok = false;
                        break;
                    }
                    bool eye = false;
                    std::string face;
                    (void)read_end_frame_props(st, &eye, &face);
                    if (!eye) all_eyes = false;
                    ++frames;
                }
            }
            if (!ring_ok || frames != 12 || !all_eyes) continue;
            int placed = 0;
            for (int dz = -1; dz <= 1; ++dz) {
                for (int dx = -1; dx <= 1; ++dx) {
                    const int x = ccx + dx;
                    const int z = ccz + dz;
                    const std::uint32_t old = mc_store_get(s, x, fy, z);
                    if (old == end_portal) continue;
                    if (!dim_is_air_name(dim_block_name(s, x, fy, z))) continue;
                    if (play_store_write_block(s, x, fy, z, old, end_portal).ok) {
                        ++placed;
                        (void)broadcast_play_block_update(x, fy, z, end_portal, dim);
                    }
                }
            }
            if (placed > 0) {
                if (out_cx != nullptr) *out_cx = ccx;
                if (out_cz != nullptr) *out_cz = ccz;
                return true;
            }
        }
    }
    return false;
}

// 末地落点平台：y=99 的 5×5 黑曜石 + (0,100,0) 返回 end_portal；到达 (0.5,100,2.5)。
// 调用方须先把 TLS 切到末地 store。
bool ensure_end_arrival_platform(mc_chunk_store* s, double* ox, double* oy, double* oz) {
    if (s == nullptr || ox == nullptr || oy == nullptr || oz == nullptr) return false;
    for (int dx = -1; dx <= 1; ++dx) {
        for (int dz = -1; dz <= 1; ++dz) (void)dim_load_chunk(s, dx, dz);
    }
    const std::uint32_t obsidian = dim_block_state("obsidian");
    const std::uint32_t end_portal = dim_block_state("end_portal");
    if (obsidian == 0 || end_portal == 0) return false;
    auto put = [&](int x, int y, int z, std::uint32_t st) -> bool {
        const std::uint32_t old = mc_store_get(s, x, y, z);
        if (old == st) return true;
        return play_store_write_block(s, x, y, z, old, st).ok;
    };
    for (int x = -2; x <= 2; ++x) {
        for (int z = -2; z <= 2; ++z) {
            if (!put(x, 99, z, obsidian)) return false;
        }
    }
    if (!put(0, 100, 0, end_portal)) return false;
    *ox = 0.5;
    *oy = 100.0;
    *oz = 2.5;
    return true;
}

// 检查 (x0..x0+1, y0..y0+2, z0) 或 (x0, y0..y0+2, z0..z0+1) 是否为合法空框，
// 若合法则写入 portal 方块并广播。返回写入的 portal 数（0 = 不合法）。
int build_portal_at_frame(mc_chunk_store* s, int axis, int x0, int y0, int z0) {
    const std::uint32_t obsidian = dim_block_state("obsidian");
    const char* axis_keys[] = {"axis"};
    const char* axis_vals[] = {axis == 0 ? "x" : "z"};
    const std::uint32_t portal = dim_block_state("nether_portal", axis_keys, axis_vals, 1);
    if (obsidian == 0 || portal == 0) return 0;
    const int wx = axis == 0 ? 2 : 1;
    const int wz = axis == 0 ? 1 : 2;
    auto solid_obsidian = [&](int x, int y, int z) {
        const std::uint32_t st = mc_store_get(s, x, y, z);
        if (st == 0) return false;
        const auto blk = mc_reg_block_of_state_exact(st);
        const char* nm = blk < mc_reg_block_count() ? mc_reg_block_name(blk) : nullptr;
        return nm != nullptr && std::strcmp(nm, "obsidian") == 0;
    };
    auto empty_or_portal = [&](int x, int y, int z) {
        const std::string n = dim_block_name(s, x, y, z);
        return dim_is_air_name(n) || n == "nether_portal" || n == "fire" ||
               n == "soul_fire" || n == "short_grass" || n == "fern";
    };
    // 框：底 y0-1 / 顶 y0+3（宽 wx+2），两侧 x/z 列 y0..y0+2。
    for (int d = -1; d <= wx; ++d) {
        const int x = axis == 0 ? x0 + d : x0;
        const int z = axis == 0 ? z0 : z0 + d;
        if (!solid_obsidian(x, y0 - 1, z) || !solid_obsidian(x, y0 + 3, z)) return 0;
    }
    for (int y = y0; y <= y0 + 2; ++y) {
        const int xa = axis == 0 ? x0 - 1 : x0;
        const int za = axis == 0 ? z0 : z0 - 1;
        const int xb = axis == 0 ? x0 + wx : x0;
        const int zb = axis == 0 ? z0 : z0 + wx;
        if (!solid_obsidian(xa, y, za) || !solid_obsidian(xb, y, zb)) return 0;
    }
    for (int y = y0; y <= y0 + 2; ++y) {
        for (int dx = 0; dx < wx; ++dx) {
            for (int dz = 0; dz < wz; ++dz) {
                if (!empty_or_portal(x0 + dx, y, z0 + dz)) return 0;
            }
        }
    }
    int placed = 0;
    for (int y = y0; y <= y0 + 2; ++y) {
        for (int dx = 0; dx < wx; ++dx) {
            for (int dz = 0; dz < wz; ++dz) {
                const int x = x0 + dx;
                const int z = z0 + dz;
                const std::uint32_t old = mc_store_get(s, x, y, z);
                if (old == portal) continue;
                if (play_store_write_block(s, x, y, z, old, portal).ok) ++placed;
            }
        }
    }
    return placed;
}

// 打火石点燃：在点击的 obsidian 附近尝试所有 2×3 空框（X/Z 轴；y0 取点击 y 的 ±2）。
bool try_ignite_nether_portal(PlayRuntime& runtime, mc_chunk_store* store, int cx, int cy,
                              int cz, std::uint32_t sequence) {
    if (runtime.dimension != 0 && runtime.dimension != 1) return false;
    for (int axis = 0; axis <= 1; ++axis) {
        for (int dy = -2; dy <= 2; ++dy) {
            for (int dx = -3; dx <= 2; ++dx) {
                for (int dz = -3; dz <= 2; ++dz) {
                    const int x0 = cx + dx;
                    const int y0 = cy + dy;
                    const int z0 = cz + dz;
                    if (axis == 0 && z0 != cz) continue;
                    if (axis == 1 && x0 != cx) continue;
                    const int placed = build_portal_at_frame(store, axis, x0, y0, z0);
                    if (placed > 0) {
                        // 广播 portal 方块（Block Update 队列）+ 回执。
                        const char* axis_keys[] = {"axis"};
                        const char* axis_vals[] = {axis == 0 ? "x" : "z"};
                        const std::uint32_t portal =
                            dim_block_state("nether_portal", axis_keys, axis_vals, 1);
                        const int wx = axis == 0 ? 2 : 1;
                        const int wz = axis == 0 ? 1 : 2;
                        for (int y = y0; y <= y0 + 2; ++y) {
                            for (int ddx = 0; ddx < wx; ++ddx) {
                                for (int ddz = 0; ddz < wz; ++ddz) {
                                    (void)broadcast_play_block_update(x0 + ddx, y, z0 + ddz,
                                                                      portal,
                                                                      runtime.dimension);
                                }
                            }
                        }
                        if (runtime.slot) {
                            mc::net::WriteBuffer ack;
                            mc::net::append_play_block_changed_ack(ack, sequence);
                            (void)play_slot_send_frame(runtime.slot, ack);
                        }
                        log_net("play conn=%llu Use Item On(0x%X) -> PORTAL IGNITED: "
                                "obsidian frame axis=%c inner=(%d,%d,%d) 2x3 portal blocks=%d "
                                "(flint_and_steel; no item consumed: durability not modelled)",
                                static_cast<unsigned long long>(runtime.slot
                                    ? runtime.slot->conn_index : 0),
                                static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn),
                                axis == 0 ? 'x' : 'z', x0, y0, z0, placed);
                        return true;
                    }
                }
            }
        }
    }
    return false;
}

bool handle_play_use_item_on(std::uint64_t conn_index,
                             const mc::net::PacketView& packet, PlayRuntime& runtime,
                             std::string& why) {
    mc::net::PlayUseItemOn use;
    if (!mc::net::parse_play_use_item_on(packet, use, why)) {
        return false;  // 结构非法 = 协议错误
    }
    ++runtime.use_item_on_packets;
    // A1/A2/A3（R4 真 bug 修复）：刷新本连接的有效游戏模式（Join Game 会话值 +
    // /gamemode 的 Java 侧回同步）→ creative(1) 放块**不扣物品**、破块**不掉落**。
    const std::int32_t action_gamemode = refresh_runtime_gamemode(runtime, conn_index);
    const bool instabuild = (action_gamemode == 1);
    mc_chunk_store* store = mc_store_current();

    // 先校验命中方块本身（保证客户端确实站在合法交互范围内）。
    const mc::net::PlayBlockTargetResult hit = mc::net::play_validate_block_target(
        runtime.position, runtime.chunk_view, store, use.x, use.y, use.z);
    if (hit.status != mc::net::PlayBlockTargetStatus::ok) {
        ++runtime.place_rejected;
        if (runtime.place_rejected <= kPlayMoveRejectLogLimit ||
            runtime.place_rejected % 100 == 0) {
            log_net_hot("play conn=%llu Use Item On(0x%X) hit=(%d,%d,%d) REJECTED: %s "
                    "[rejected_total=%llu; store unchanged]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn), use.x,
                    use.y, use.z, hit.reason.c_str(),
                    static_cast<unsigned long long>(runtime.place_rejected));
        }
        return true;
    }

    // ---- 第 137 轮（round 104）：ender_eye 右键 end_portal_frame 填眼；12 眼开 3x3 end_portal ----
    //   顺序：先做方块交互（填眼消费本次右键，不放置方块、不再走物品使用）。
    if (store != nullptr) {
        const std::uint32_t frame_state =
            mc::net::play_store_read_block(store, use.x, use.y, use.z);
        if (frame_state != 0) {
            const auto frame_block = mc_reg_block_of_state_exact(frame_state);
            const char* frame_name = frame_block < mc_reg_block_count()
                                         ? mc_reg_block_name(frame_block) : nullptr;
            if (frame_name != nullptr && std::strcmp(frame_name, "end_portal_frame") == 0) {
                const std::string held = inventory_held_item_debug();
                if (held.find("ENDER_EYE") != std::string::npos) {
                    bool eye_already = false;
                    std::string facing = "north";
                    (void)read_end_frame_props(frame_state, &eye_already, &facing);
                    auto ack_sequence = [&]() {
                        if (runtime.slot) {
                            mc::net::WriteBuffer ack;
                            mc::net::append_play_block_changed_ack(ack, use.sequence);
                            (void)play_slot_send_frame(runtime.slot, ack);
                        }
                    };
                    if (eye_already) {
                        ack_sequence();
                        log_net_hot("play conn=%llu Use Item On(0x%X) hit=(%d,%d,%d) "
                                    "end portal frame already has eye (no item consumed, "
                                    "no block change)", static_cast<unsigned long long>(conn_index),
                                    static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn),
                                    use.x, use.y, use.z);
                        return true;
                    }
                    const char* keys[] = {"eye", "facing"};
                    const char* vals[] = {"true", facing.c_str()};
                    const std::uint32_t new_state =
                        dim_block_state("end_portal_frame", keys, vals, 2);
                    if (new_state == 0) {
                        log_net("play conn=%llu Use Item On(0x%X) end portal frame: cannot "
                                "resolve eye=true state (registry); rejected",
                                static_cast<unsigned long long>(conn_index),
                                static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn));
                        return true;
                    }
                    int remaining = -1;
                    bool consumed = true;
                    if (!instabuild) {
                        const std::int32_t eid = runtime.slot ? runtime.slot->entity_id : 0;
                        if (eid > 0) {
                            InventoryEntityScope scope(eid);
                            remaining = static_cast<int>(inventory_call2(
                                inventory_jni().consume, eid, 1,
                                "consumeHeldItem(end portal eye)", -1));
                            consumed = remaining >= 0;
                        } else {
                            consumed = false;
                        }
                    } else {
                        remaining = inventory_item_count(inventory_held_slot());
                    }
                    if (!consumed) {
                        ack_sequence();
                        log_net("play conn=%llu Use Item On(0x%X) end portal frame: "
                                "consumeHeldItem failed (bridge/empty) -> REJECTED, nothing "
                                "changed", static_cast<unsigned long long>(conn_index),
                                static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn));
                        return true;
                    }
                    if (!play_store_write_block(store, use.x, use.y, use.z, frame_state,
                                                new_state).ok) {
                        ack_sequence();
                        log_net("play conn=%llu Use Item On(0x%X) end portal frame: block "
                                "write failed at (%d,%d,%d) -> rejected",
                                static_cast<unsigned long long>(conn_index),
                                static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn),
                                use.x, use.y, use.z);
                        return true;
                    }
                    (void)broadcast_play_block_update(use.x, use.y, use.z, new_state,
                                                      runtime.dimension);
                    ack_sequence();
                    if (!instabuild && runtime.slot) {
                        (void)inventory_send_held_slot_sync(runtime.slot, conn_index,
                                                            "end portal eye");
                    }
                    int ocx = 0;
                    int ocz = 0;
                    const bool opened = try_open_end_portal(store, use.x, use.y, use.z,
                                                            runtime.dimension, &ocx, &ocz);
                    log_net("play conn=%llu Use Item On(0x%X) -> END PORTAL FRAME eye set: "
                            "(%d,%d,%d) eye=true facing=%s %s remaining=%d%s",
                            static_cast<unsigned long long>(conn_index),
                            static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn),
                            use.x, use.y, use.z, facing.c_str(),
                            instabuild ? "creative(no consume)" : "survival(consumed 1)",
                            remaining,
                            opened ? " | PORTAL OPENED: 12 eyes -> 3x3 end_portal" : "");
                    return true;
                }
            }
        }
    }

    // ---- B2：flint_and_steel + obsidian → 点燃下界传送门（2×3 空框 + portal）----
    if (runtime.dimension == 0 || runtime.dimension == 1) {
        const std::uint32_t click_state =
            mc::net::play_store_read_block(store, use.x, use.y, use.z);
        if (click_state != 0) {
            const auto click_block = mc_reg_block_of_state_exact(click_state);
            const char* cb_name = click_block < mc_reg_block_count()
                                      ? mc_reg_block_name(click_block) : nullptr;
            if (cb_name != nullptr && std::strcmp(cb_name, "obsidian") == 0 &&
                inventory_held_item_debug().find("FLINT_AND_STEEL") != std::string::npos &&
                try_ignite_nether_portal(runtime, store, use.x, use.y, use.z, use.sequence)) {
                return true;
            }
        }
    }

    // ---- G2：先做方块交互（拉杆/按钮），再走物品使用/放块 ----
    //  vanilla UseItemOn 的顺序是"对方块先交互、交互消费了就不再使用物品"；
    //  这里命中拉杆/按钮即消费本次右键（写回 + 0x08 广播 + 光照 dirty 由
    //  play_redstone_toggle_block 完成），**不扣物品、不放块**。
    //  未命中则继续原有放块路径（默认输出与既有行为不变）。
    {
        std::uint32_t rs_old = 0;
        std::uint32_t rs_new = 0;
        if (mc::net::play_redstone_toggle_block(store, use.x, use.y, use.z, &rs_old, &rs_new)) {
            ++runtime.redstone_interact_packets;
            if (runtime.slot) {
                WriteBuffer ack;
                mc::net::append_play_block_changed_ack(ack, use.sequence);
                (void)play_slot_send_frame(runtime.slot, ack);
            }
            log_net_hot("play conn=%llu Use Item On(0x%X) hand=%d hit=(%d,%d,%d) -> "
                        "redstone interact: old_state=%u new_state=%u (changed=%d) | "
                        "Block Changed Ack(0x%X) seq=%d -> self | "
                        "Block Update(0x%X) -> %llu player(s) | %s",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn), use.hand,
                        use.x, use.y, use.z, rs_old, rs_new, rs_old != rs_new ? 1 : 0,
                        static_cast<unsigned>(mc::net::kPlayClientboundBlockChangedAck),
                        use.sequence,
                        static_cast<unsigned>(mc::net::kPlayClientboundBlockUpdate),
                        static_cast<unsigned long long>(play_slots_count()),
                        "lever/button consumed (no item consumed, no block placed)");
            return true;
        }
    }

    // ---- A3（R4 真 bug 修复）：先做"方块交互"（容器/门/工作台…）----
    //  vanilla UseItemOn 的顺序是"`useInteractedBlock()` 处理成功 → 不再使用物品、
    //  不再放置"。箱子/熔炉/工作台等容器方块在这里消费本次右键；旧实现只接拉杆/
    //  按钮，其余方块一律走放块路径 → 右键箱子会在箱顶再放一个箱子、GUI 永远打不开。
    std::optional<std::uint32_t> secondary_held;
    {
        const std::uint32_t hit_state =
            mc::net::play_store_read_block(store, use.x, use.y, use.z);
        if (handle_composter(runtime, store, use, hit_state, action_gamemode)) return true;
        // 手持箱子潜行侧击时让放置规则选择连接对象；空手仍可正常开箱。
        if (runtime.sneaking && mc::containers::chest_kind(mc::containers::kind_of_state(hit_state))) {
            secondary_held = static_cast<std::uint32_t>(inventory_held_item_block_state());
        }
        if ((!secondary_held || !mc::containers::chest_kind(mc::containers::kind_of_state(*secondary_held))) &&
            handle_play_block_interaction(conn_index, runtime, store, use, hit_state)) {
            return true;  // 交互消费：不扣物品、不放块
        }
    }

    int nx = 0;
    int ny = 0;
    int nz = 0;
    direction_normal(use.face, nx, ny, nz);
    const int px = use.x + nx;
    const int py = use.y + ny;
    const int pz = use.z + nz;
    const mc::net::PlayBlockTargetResult target = mc::net::play_validate_block_target(
        runtime.position, runtime.chunk_view, store, px, py, pz);
    if (target.status != mc::net::PlayBlockTargetStatus::ok) {
        ++runtime.place_rejected;
        if (runtime.place_rejected <= kPlayMoveRejectLogLimit ||
            runtime.place_rejected % 100 == 0) {
            log_net_hot("play conn=%llu Use Item On(0x%X) place=(%d,%d,%d) (hit (%d,%d,%d) "
                    "face=%d) REJECTED: %s [rejected_total=%llu; store unchanged]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn), px, py, pz,
                    use.x, use.y, use.z, use.face, target.reason.c_str(),
                    static_cast<unsigned long long>(runtime.place_rejected));
        }
        return true;
    }

    // ---- 仲裁真错误 #3（实测证据：往 store 里的 stone 放块也能写成功）----
    //  vanilla BlockPlaceContext.canPlace() 要求目标方块 canBeReplaced(context)，旧实现
    //  完全不读目标 state 就扣物品+写 store。这里在**扣物品之前**用 NMS 探针导出的
    //  权威数据（reference/mcdata/block_replaceable.json -> native/gen/block_replaceable.gen.cpp）
    //  校验；拒绝时不写 store、不扣物品。判定规则（含同类合并/外来方块替换的保守化）
    //  见 play_state.h 的 play_place_target_replaceable() 注释。
    const std::uint32_t target_state = mc::net::play_store_read_block(store, px, py, pz);
    const auto held_state = secondary_held ? *secondary_held : static_cast<std::uint32_t>(inventory_held_item_block_state());
    {
        std::string replace_why;
        if (!mc::net::play_place_target_replaceable(
                target_state, held_state, static_cast<std::uint32_t>(use.face), replace_why)) {
            ++runtime.place_rejected;
            if (runtime.place_rejected <= kPlayMoveRejectLogLimit ||
                runtime.place_rejected % 100 == 0) {
                log_net_hot("play conn=%llu Use Item On(0x%X) place=(%d,%d,%d) face=%d "
                        "REJECTED: %s [rejected_total=%llu; store unchanged, item NOT "
                        "consumed]",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn), px, py,
                        pz, use.face, replace_why.c_str(),
                        static_cast<unsigned long long>(runtime.place_rejected));
            }
            return true;
        }
    }

    if (managed_placement_enabled.load(std::memory_order_acquire) &&
        (mc::containers::kind_of_state(held_state) != mc::containers::Kind::none ||
         mc::containers::kind_of_state(target_state) != mc::containers::Kind::none)) {
        const mc::containers::Position pos{px, py, pz};
        const auto generation = mc::containers::block_generation(store, pos);
        const auto preview = inventory_call_face_yaw_long(
            inventory_jni().preview_managed_placement, t_inventory_entity_id,
            use.face, static_cast<jfloat>(runtime.position.yaw), "previewManagedPlacement", 0LL);
        const auto state = static_cast<std::uint32_t>(inventory_place_state(preview));
        if (runtime.slot && action_gamemode < 2 && state != 0 && state != target_state &&
            !place_store_fail_injected()) {
            ManagedPlacement request{store, pos, generation, target_state, state,
                runtime.slot->entity_id, use.face, use.sequence, preview, instabuild};
            if (mc::containers::chest_kind(mc::containers::kind_of_state(state))) {
                auto& chest = request.chest.emplace();
                chest.yaw = runtime.position.yaw;
                if (runtime.sneaking) chest.secondary_hit = mc::containers::Position{use.x, use.y, use.z};
            }
            if (enqueue_managed_placement(request)) return true;
        }
        ++runtime.place_rejected;
        correct_managed_placement(runtime.slot, pos,
            mc::net::play_store_read_block(store, px, py, pz), use.sequence);
        return true;
    }

    // ---- 审计 #3 高危修复：先原子扣物品（含 state 解析），扣成功才允许写 store ----
    // P1-16（用户实测 bug 修复）：state 解析不再只用 defaultState —— 把**点击面**和
    // **玩家 yaw** 传给 Java（NMS 探针导出的放置规则：wall_torch[facing]、lever[face]、
    // 楼梯 half/facing 等）。face=0..5 = Direction.get3DDataValue()。
    const auto t_place_start = std::chrono::steady_clock::now();
    // 第 49 轮（B3-3）：点击点 y 相对目标方块原点（侧面上半/下半 → 楼梯/台阶/活板门 half）。
    const float click_offset_y = static_cast<float>(
        (static_cast<double>(use.y) + static_cast<double>(use.cursor_y))
        - static_cast<double>(py));
    const long long place_tx = inventory_place_held_block_at(
        use.face, runtime.position.yaw, instabuild, px, py, pz, click_offset_y);
    if (place_tx == 0LL) {
        ++runtime.place_rejected;
        const std::string held_debug = inventory_held_item_debug();
        log_net_hot("play conn=%llu Use Item On(0x%X) hit=(%d,%d,%d) face=%d "
                "place=(%d,%d,%d) REJECTED: main hand cannot place a block (no item "
                "consumed; vanilla 在该面/该 yaw 不允许时同样拒绝) | %s "
                "[rejected_total=%llu; store unchanged]",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn), use.x,
                use.y, use.z, use.face, px, py, pz, held_debug.c_str(),
                static_cast<unsigned long long>(runtime.place_rejected));
        return true;
    }
    const auto t_place_jni = std::chrono::steady_clock::now();
    const int place_state = inventory_place_state(place_tx);
    const int item_left = inventory_place_remaining(place_tx);
    const int consumed_slot = inventory_place_slot(place_tx);
    const int item_id = inventory_place_item_id(place_tx);
    const std::string place_name = inventory_material_name(place_state);
    const std::uint32_t old_state = target_state;
    // P1-14：EV_BLOCK_PLACE 事件上下文（"谁/什么物品/哪个面/扣后剩余"）。
    // 纯事件字段，不参与任何玩法判定；未知字段诚实填 -1（Java 侧据此不伪造）。
    mc::net::PlayPlaceEventContext place_event;
    place_event.entity_id = (runtime.slot != nullptr) ? runtime.slot->entity_id : -1;
    place_event.item_id = item_id;
    place_event.face = use.face;
    place_event.item_remaining = item_left;
    mc::net::PlayStoreWriteResult write;
    if (place_store_fail_injected()) {
        write.ok = false;
        write.changed = false;
        write.event_queued = false;
        write.old_state = old_state;
        write.reason =
            "TEST INJECTION MCCHAJIAN_TEST_PLACE_STORE_FAIL (item already consumed)";
        log_net("play conn=%llu TEST INJECTION: MCCHAJIAN_TEST_PLACE_STORE_FAIL=1 -> "
                "forcing store write failure after item consumption (verify refund)",
                static_cast<unsigned long long>(conn_index));
    } else {
        write = mc::net::play_store_write_block(
            store, px, py, pz, target_state, static_cast<std::uint32_t>(place_state), &place_event);
    }
    const auto t_place_store = std::chrono::steady_clock::now();
    if (!write.ok) {
        // 审计 #3：写块失败 -> 把刚扣掉的 1 个还回去（不能"扣了物品不给方块"）。
        // A2（R4 真 bug 修复）：creative(instabuild) 没有扣物品 → 不退款（退款会凭空 +1）。
        const int refunded =
            instabuild ? 0 : inventory_rollback_held_block(consumed_slot, place_state);
        ++runtime.place_rejected;
        log_net("play conn=%llu Use Item On(0x%X) place=(%d,%d,%d) REJECTED: store write "
                "failed: %s [item refunded=%d slot=%d; rejected_total=%llu; store unchanged]",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn), px, py, pz,
                write.reason.c_str(), refunded, consumed_slot,
                static_cast<unsigned long long>(runtime.place_rejected));
        if (runtime.slot) {
            correct_managed_placement(runtime.slot, {px, py, pz},
                mc::net::play_store_read_block(store, px, py, pz), use.sequence);
            if (refunded > 0) {
                (void)inventory_send_held_slot_sync(runtime.slot, conn_index,
                                                    "place store-failed refund");
            }
        }
        return true;
    }
    if (!write.changed) {
        // 目标本来就是同 state（没有实际变化）：不消耗物品 -> 退还，只回 Ack 清预测。
        // A2：creative(instabuild) 本来就没扣 → refunded=0，不会凭空多物品。
        const int refunded =
            instabuild ? 0 : inventory_rollback_held_block(consumed_slot, place_state);
        log_net_hot("play conn=%llu Use Item On(0x%X) place=(%d,%d,%d) NO-CHANGE (already "
                "state=%u): item refunded=%d slot=%d",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn), px, py, pz,
                place_state, refunded, consumed_slot);
        if (runtime.slot) {
            WriteBuffer ack;
            mc::net::append_play_block_changed_ack(ack, use.sequence);
            (void)play_slot_send_frame(runtime.slot, ack);
            if (refunded > 0) {
                (void)inventory_send_held_slot_sync(runtime.slot, conn_index,
                                                    "place no-change refund");
            }
        }
        return true;
    }
    ++runtime.places_applied;

    if (runtime.slot) {
        WriteBuffer ack;
        mc::net::append_play_block_changed_ack(ack, use.sequence);
        (void) play_slot_send_frame(runtime.slot, ack);
    }
    const std::uint64_t recipients =
        broadcast_play_block_update(px, py, pz, place_state);
    runtime.block_update_recipients += recipients;
    ++runtime.block_update_broadcasts;
    // 第 49 轮（B3-3）：门上半格（伴随块）+ 邻接模组栅栏/墙连接重算。
    apply_mod_block_shape_followups(store, static_cast<int>(old_state), place_state,
                                    px, py, pz, true);
    // 本轮（lead 修正）：**不在此处发 sound_effect**（同破块：Paper 的服务端不发放块音，
    // 客户端本地预测已有；再发一遍 = 两遍）。编码器保留，发送点不接线。
    // H-1：逐事件明细日志**移出计时窗口** —— 统一在 t_place_end（计时采样点）之后
    // 输出，并把输送方式改为异步队列（log_net_hot），计时里不再含 printf/fflush。

    // 消耗后单格同步（客户端看到主手数量减少/变空）。
    // A2：creative(instabuild) 不消耗 → 不发 0x6A（Paper 用 set_slot 回写创造栏，且
    // 数量保持 64；本轮判据 = count 不变，跳过扣减同步可同时消掉该高频包）。
    if (runtime.slot && !instabuild) {
        (void)inventory_send_held_slot_sync(runtime.slot, conn_index, "place consume");
    }
    // 审计 #1/#3 高危修复（方案 B + 退还）：放块现在经 **EV_BLOCK_PLACE(type=4)**
    // 派发真实 BlockPlaceEvent（P1-14）；插件取消会 A-7 回滚到 old_state，此时除
    // 补发 Block Update(old_state)（客户端纠正，P1-15）外，还要把已扣的 1 个物品
    // 退还（sweep place_refund）。
    if (write.event_queued) {
        // L-P2-04：记录这笔扣减属于哪个玩家 —— sweep 可能在另一条连接线程执行，
        // 退款与单槽同步都按 payload_entity_id 路由（不广播、不依赖 thread_local）。
        const int actor_entity_id = runtime.slot ? runtime.slot->entity_id : -1;
        if (instabuild) {
            // A2：creative 没有扣减 → 只登记客户端纠正（插件取消时补发 Block Update
            // 回滚），**不登记 place_refund**（否则 sweep 会凭空退还 1 个物品）。
            remember_block_rollback_watch(
                px, py, pz, static_cast<std::uint32_t>(place_state), old_state,
                BlockWatchKind::correction_only, actor_entity_id, -1, 0U, 0);
        } else {
            remember_block_rollback_watch(px, py, pz,
                                          static_cast<std::uint32_t>(place_state),
                                          old_state, BlockWatchKind::place_refund,
                                          actor_entity_id, consumed_slot,
                                          static_cast<std::uint32_t>(place_state), 0);
        }
    }
    // P1-14：放块耗时分段采样（只统计真正写入成功的放块）。clock 调用本身 ~20 ns，
    // 相对一次放块（1 次 JNI + store 写 + 广播）可忽略；用于验收报告给出实测 ns/op。
    const auto t_place_end = std::chrono::steady_clock::now();
    const auto segment_ns = [](std::chrono::steady_clock::time_point a,
                               std::chrono::steady_clock::time_point b) {
        return static_cast<std::uint64_t>(
            std::chrono::duration_cast<std::chrono::nanoseconds>(b - a).count());
    };
    const std::uint64_t total_ns = segment_ns(t_place_start, t_place_end);
    ++runtime.place_sampled_total;
    // H-1：放块明细日志在计时采样点之后输出 —— 它不在 total/jni/store/broadcast
    // 任一分段内，且走异步队列（log_net_hot），因此 stdout 去向（管道 vs 文件）
    // 不再改变计时数字；日志内容与原版逐字段一致（诊断不减）。
    log_net_hot("play conn=%llu Use Item On(0x%X) hand=%d hit=(%d,%d,%d) face=%d cursor="
                "(%.3f,%.3f,%.3f) -> place=(%d,%d,%d) old_state=%u new_state=%u (%s) | "
                "held item = slot=%d %s state=%d (consumed=%d, left=%d) | store_write=%s | "
                "Block Changed Ack(0x%X) seq=%d -> self | Block Update(0x%X) -> %llu player(s) "
                "| %s | event=EV_BLOCK_PLACE(0x%llX) entity_id=%d item_id=%d face=%d "
                "item_remaining=%d",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundUseItemOn), use.hand, use.x,
                use.y, use.z, use.face, static_cast<double>(use.cursor_x),
                static_cast<double>(use.cursor_y), static_cast<double>(use.cursor_z), px, py,
                pz, old_state, place_state, place_name.c_str(), consumed_slot,
                place_name.c_str(), place_state, instabuild ? 0 : 1, item_left,
                write.changed ? "applied" : "no-change",
                static_cast<unsigned>(mc::net::kPlayClientboundBlockChangedAck), use.sequence,
                static_cast<unsigned>(mc::net::kPlayClientboundBlockUpdate),
                static_cast<unsigned long long>(recipients),
                write.event_queued
                    ? "EV_BLOCK_PLACE queued for plugin dispatch (BlockPlaceEvent on Java "
                      "tick thread)"
                    : "bridge absent (no JVM/plugin dispatch): event NOT queued",
                static_cast<unsigned long long>(MC_EV_BLOCK_PLACE),
                place_event.entity_id, place_event.item_id, place_event.face,
                place_event.item_remaining);
    if (runtime.place_sampled_total <= kPlaceProfileWarmup) {
        runtime.place_cold_ns += total_ns;  // 前 N 次：JNI/JIT 预热，单独统计
        return true;
    }
    ++runtime.place_profiled;
    runtime.place_total_ns += total_ns;
    runtime.place_jni_ns += segment_ns(t_place_start, t_place_jni);
    runtime.place_store_ns += segment_ns(t_place_jni, t_place_store);
    runtime.place_broadcast_ns += segment_ns(t_place_store, t_place_end);
    if (total_ns > runtime.place_max_ns) {
        runtime.place_max_ns = total_ns;
    }
    return true;
}

// ---------------------------------------------------------------------------
//  N5：Serverbound Chat（0x08）/ Chat Command（0x06）
//
//  安全（判据"恶意输入不崩不执行"）：
//    · 消息长度：774 readUtf(256) —— 字节 <= 768 且 UTF-16 字符数 <= 256；
//    · 严格 UTF-8（read_string 已校验）+ 控制字符拒绝 + 非空；
//    · **绝不**把普通聊天当命令执行；只有以 '/' 开头（或走 0x06 的 chat_command）
//      才进入命令分支；
//    · 玩家/插件聊天广播用 Clientbound Player Chat(0x3F)（Paper 同包）；0x77
//      system_chat **只**用于系统消息（命令回执 / 公告），不再顶替玩家发言。
//
//  Bukkit 聊天事件（**已接线**，见上方 ChatJni）：普通聊天在广播前经连接线程调
//  com.mcchajian.rt.chat.ChatBridge.handleChat → tick 线程派发真实
//  AsyncPlayerChatEvent / AsyncChatEvent → 按插件结果（取消 / 改写 / 逐接收者 /
//  接收者掩码）广播；"2"/超时/异常 = 回退改造前的 "<name>: <message>" 原样广播。
//  "/" 命令文本同样先经 handleCommandPreprocess 派发 PlayerCommandPreprocessEvent，
//  取消 = 不执行；"3:<command>" = 使用插件改写后的命令文本。
// ---------------------------------------------------------------------------


// 命令文本处理的前向声明（handle_play_chat 里 "/" 开头的消息会转到这里）。
// fix-recv-more：out_reply_lines（可选）= 本函数实际发出的 System Chat 回执行数，
// 供 0x07（signed）判定"服务端是否给出了明确反馈"（=0 时补一条明确错误）。
bool handle_play_chat_command_text(std::uint64_t conn_index, std::string command,
                                   PlayRuntime& runtime, std::string& why,
                                   std::size_t* out_reply_lines = nullptr);

bool handle_play_chat(std::uint64_t conn_index, const mc::net::PacketView& packet,
                      PlayRuntime& runtime, std::string& why) {
    mc::net::PlayChatMessage chat;
    if (!mc::net::parse_play_chat_message(packet, chat, why)) {
        return false;  // 非法 UTF-8/超长/截断 = 协议错误
    }
    ++runtime.chat_packets;
    // 普通聊天不以 '/' 解释为命令（除非消息本身以 '/' 开头，见下）。
    if (!chat.message.empty() && chat.message[0] == '/') {
        // 与 0x06 同一处理：客户端本不该这样发，但恶意客户端可以 —— 仍按命令处理，
        // 绝不把 "/" 开头的文本原样广播成聊天。
        return handle_play_chat_command_text(conn_index, chat.message, runtime, why);
    }
    const std::string name =
        runtime.slot ? runtime.slot->name : std::string("unknown");
    // A1（R6）：Player Chat(0x3F) 的 sender = 发言者自己（UUID + 显示名）。
    // PLAY 里发言必须已有已注册槽（否则没有合法 sender identity）；缺失时明确记录
    // 并丢弃该条发言，绝不退回 0x77 顶替（0x77 只用于系统消息）。
    if (!runtime.slot) {
        log_net("play conn=%llu Chat(0x%X) DROPPED: sender slot missing (PLAY invariant "
                "violated; Player Chat(0x%X) needs sender UUID/name)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundChat),
                static_cast<unsigned>(mc::net::kPlayClientboundPlayerChat));
        return true;
    }
    const std::uint8_t* const sender_uuid = runtime.slot->uuid;
    const std::int64_t chat_timestamp_ms = chat.timestamp_ms;
    const std::int64_t chat_salt = chat.salt;
    // 接收者快照（含发送者自己：vanilla 聊天回显给自己）+ CSV（顺序 = 位掩码 bit 序）。
    const std::vector<PlaySlotPtr> recipients = play_slots_snapshot_all();
    const std::string recipients_csv = chat_recipients_csv(recipients);
    // **连接线程**调 Java（阻塞 ≤500ms 等 tick 线程派发真实 Bukkit 事件；
    // 绝不能在 tick 线程调用 —— 会自等超时）。
    const std::string reply =
        chat_bridge_invoke(ChatBridgeCall::chat, runtime.slot, chat.message, recipients_csv);

    // 协议："2"/空 = 未就绪/超时/参数非法/JNI 失败 → 回退改造前行为（原样广播，
    // 绝不丢消息）；"0" = 插件取消 → 不广播；"1:"/"4:" = 按插件结果广播。
    if (reply.empty() || reply == "2") {
        const std::string line = name + ": " + chat.message;
        const std::uint64_t sent = broadcast_play_player_chat(
            sender_uuid, name, chat.message, chat_timestamp_ms, chat_salt, line);
        runtime.chat_broadcasts += sent;
        ++runtime.chat_messages;
        log_net_hot("play conn=%llu Chat(0x%X) message=\"%s\" (len=%zu, signed=%d) -> "
                "chat event FALLBACK (ChatBridge reply=\"%s\") -> "
                "Player Chat(0x%X) sender=%s -> %llu player(s)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundChat), chat.message.c_str(),
                chat.message.size(), chat.has_signature ? 1 : 0, reply.c_str(),
                static_cast<unsigned>(mc::net::kPlayClientboundPlayerChat), name.c_str(),
                static_cast<unsigned long long>(sent));
        return true;
    }
    if (reply == "0") {
        ++runtime.chat_cancelled;
        log_net_hot("play conn=%llu Chat(0x%X) message=\"%s\" (len=%zu) -> CANCELLED by "
                "plugin (AsyncPlayerChatEvent/AsyncChatEvent cancelled; no Player "
                "Chat/System Chat sent)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundChat), chat.message.c_str(),
                chat.message.size());
        return true;
    }

    const bool uniform = (reply.size() > 2U && reply[0] == '1' && reply[1] == ':');
    const bool per_viewer = (reply.size() > 2U && reply[0] == '4' && reply[1] == ':');
    std::uint64_t mask = 0;
    std::string line;
    std::uint64_t sent = 0;
    bool parsed = false;
    if (uniform) {
        const std::size_t second = reply.find(':', 2);
        if (second != std::string::npos &&
            chat_parse_hex_mask(reply.substr(2, second - 2), mask)) {
            line = reply.substr(second + 1);
            sent = broadcast_play_player_chat_masked(sender_uuid, name, chat.message,
                                                     chat_timestamp_ms, chat_salt, line,
                                                     recipients, mask);
            parsed = true;
        }
    } else if (per_viewer) {
        // "4:" 的掩码由 send_play_player_chat_per_viewer 内部再解析一次；
        // 这里只需要知道广播是否成功解析（失败 → 显式回退，不假装派发）。
        sent = send_play_player_chat_per_viewer(reply, recipients, sender_uuid, name,
                                                chat.message, chat_timestamp_ms, chat_salt);
        const std::size_t second = reply.find(':', 2);
        parsed = second != std::string::npos &&
                 chat_parse_hex_mask(reply.substr(2, second - 2), mask);
    }
    if (!parsed) {
        // 协议外回复：明确回退旧行为（既不丢消息，也不假装"已按插件结果广播"）。
        const std::string fallback = name + ": " + chat.message;
        sent = broadcast_play_player_chat(sender_uuid, name, chat.message,
                                          chat_timestamp_ms, chat_salt, fallback);
        runtime.chat_broadcasts += sent;
        ++runtime.chat_messages;
        log_net("play conn=%llu Chat(0x%X) -> ChatBridge reply protocol error "
                "(prefix=\"%.12s\"); fallback Player Chat(0x%X) sender=%s -> %llu player(s)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundChat), reply.c_str(),
                static_cast<unsigned>(mc::net::kPlayClientboundPlayerChat),
                name.c_str(), static_cast<unsigned long long>(sent));
        return true;
    }
    runtime.chat_broadcasts += sent;
    ++runtime.chat_messages;
    log_net_hot("play conn=%llu Chat(0x%X) message=\"%s\" (len=%zu, signed=%d) -> "
            "chat event dispatched (%s, mask=0x%llX, recipients=%zu) -> "
            "Player Chat(0x%X) sender=%s \"%s\" -> %llu player(s)",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayServerboundChat), chat.message.c_str(),
            chat.message.size(), chat.has_signature ? 1 : 0,
            uniform ? "uniform" : "per-viewer", static_cast<unsigned long long>(mask),
            recipients.size(),
            static_cast<unsigned>(mc::net::kPlayClientboundPlayerChat), name.c_str(),
            uniform ? line.c_str() : "(per-viewer)",
            static_cast<unsigned long long>(sent));
    return true;
}


// 命令文本（可带前导 '/'；0x06 的 String 通常不带）→ 明确回执。
bool handle_play_chat_command_text(std::uint64_t conn_index, std::string command,
                                   PlayRuntime& runtime, std::string& why,
                                   std::size_t* out_reply_lines) {
    (void) why;
    if (out_reply_lines != nullptr) {
        *out_reply_lines = 0;  // 默认"没有发出任何回执"（0x07 据此补明确错误）
    }
    // P0：端到端计时起点 = 进入本函数（含 PlayerCommandPreprocessEvent JNI、命令桥
    // 真实探测（仅首条冷启动）、入队等 tick 线程分发、回执帧写完）。
    const auto t_command_entry = std::chrono::steady_clock::now();
    // PlayerCommandPreprocessEvent（**连接线程**调 Java，阻塞 ≤500ms 等 tick 线程
    // 派发；绝不能在 tick 线程调用）。
    //   "0" = 插件取消 → 命令不执行（不进入下面的命令分支、不回执）；
    //   "3:<command>" = 生效命令文本（含前导 '/'，可被插件改写）；
    //   "2"/空/未知 = 未就绪/超时/协议异常 → 保持改造前行为。
    const std::string preprocess_reply =
        chat_bridge_invoke(ChatBridgeCall::command_preprocess, runtime.slot, command,
                           std::string());
    if (preprocess_reply == "0") {
        ++runtime.chat_commands_cancelled;
        log_net_hot("play conn=%llu Chat Command(0x%X) \"%s\" -> CANCELLED by plugin "
                "(PlayerCommandPreprocessEvent cancelled; command NOT executed)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundChatCommand),
                command.c_str());
        return true;
    }
    if (preprocess_reply.size() >= 2U && preprocess_reply[0] == '3' &&
        preprocess_reply[1] == ':') {
        command = preprocess_reply.substr(2);  // 插件改写后的生效命令文本
    }
    while (!command.empty() && command[0] == '/') {
        command.erase(command.begin());
    }

    // 去掉首尾空白并切出命令名（不执行任何外部逻辑，先如实报告状态）。
    const std::size_t begin = command.find_first_not_of(" \t");
    if (begin == std::string::npos) {
        ++runtime.chat_commands_rejected;
        log_net_hot("play conn=%llu Command REJECTED: empty command text",
                static_cast<unsigned long long>(conn_index));
        return true;
    }
    const std::size_t end = command.find_last_not_of(" \t");
    command = command.substr(begin, end - begin + 1);
    const std::size_t space = command.find(' ');
    const std::string name = command.substr(0, space);
    ++runtime.chat_commands;

    std::string why_unavailable;
    if (!mc::net::play_command_dispatch_available(&why_unavailable)) {
        // 真正的"不可用"（JVM 未起 / CommandBridge 类或方法缺失）才走这里：
        // 明确回执（System Chat）+ 日志，不静默丢弃、不假装执行。
        ++runtime.chat_commands_unavailable;
        const std::string reply =
            "命令未执行（命令子系统不可用）: /" + name + " -- " + why_unavailable;
        const std::uint64_t recipients = send_play_system_chat_to(runtime.slot, reply);
        runtime.chat_broadcasts += recipients;
        if (out_reply_lines != nullptr) {
            *out_reply_lines = 1;  // 明确回执（未执行原因）
        }
        log_net_hot("play conn=%llu Chat Command(0x%X) \"/%s\" -> NOT EXECUTED (command "
                "subsystem unavailable): %s | System Chat(0x%X) reply sent to issuer only "
                "(%llu player(s))",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundChatCommand), command.c_str(),
                why_unavailable.c_str(),
                static_cast<unsigned>(mc::net::kPlayClientboundSystemChat),
                static_cast<unsigned long long>(recipients));
        return true;
    }

    // ---- 命令真实执行（tick 线程）：C++ → Java CommandBridge.executeFromNetwork ----
    // 本线程（连接线程）阻塞等待 tick 线程分发 + 回执回填（上限约 2s）。分段计时：
    //   channel_ns = JNI 往返（含等待下一个 tick 边界 + Java tick 线程真实分发）；
    //   e2e_ns     = 从进入命令处理到所有回执帧写完（客户端可见的端到端成本）。
    std::string exec_why;
    std::string reply;
    const auto t_before_call = std::chrono::steady_clock::now();
    const bool executed = command_execute_via_bridge(runtime.slot, command, reply, exec_why);
    const auto t_after_call = std::chrono::steady_clock::now();
    const std::uint64_t channel_ns = static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(t_after_call - t_before_call)
            .count());
    runtime.chat_command_channel_ns += channel_ns;
    if (!executed) {
        // 通道失败/超时 = 命令**未执行**：如实回执（绝不把失败伪装成已执行）。
        ++runtime.chat_commands_unavailable;
        const std::string fallback =
            "命令未执行（命令通道失败）: /" + name + " -- " + exec_why;
        const std::uint64_t recipients = send_play_system_chat_to(runtime.slot, fallback);
        runtime.chat_broadcasts += recipients;
        if (out_reply_lines != nullptr) {
            *out_reply_lines = 1;  // 明确回执（命令通道失败）
        }
        log_net_hot("play conn=%llu Chat Command(0x%X) \"/%s\" -> NOT EXECUTED: %s "
                "(channel_ns=%llu) | System Chat(0x%X) reply sent to issuer only "
                "(%llu player(s))",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundChatCommand), command.c_str(),
                exec_why.c_str(), static_cast<unsigned long long>(channel_ns),
                static_cast<unsigned>(mc::net::kPlayClientboundSystemChat),
                static_cast<unsigned long long>(recipients));
        return true;
    }

    ++runtime.chat_commands_executed;
    // fix-gm-reconn-give：命令可能改了背包（/give、/clear、插件在命令里改 ItemStack…）
    // → 立刻把**变化了的槽**逐条 Container Set Slot(0x14) 同步给客户端。差分基准是
    // 首屏/上次重同步后建立的基线：没改背包的命令零发包（不刷整窗、不产生噪声）。
    // 这条路径只在**命令执行成功**后跑一次（低频），不在 20 Hz tick/移动热路径。
    play_inventory_broadcast_changes(conn_index, name.c_str());
    // ---- 回执：逐行 Clientbound System Chat(0x77) 只发给执行者（vanilla 命令反馈语义）----
    std::uint64_t recipients = 0;
    std::size_t reply_lines = 0;
    if (!reply.empty()) {
        std::size_t start = 0;
        while (start <= reply.size()) {
            const std::size_t newline = reply.find('\n', start);
            const std::size_t line_end =
                (newline == std::string::npos) ? reply.size() : newline;
            const std::string line = reply.substr(start, line_end - start);
            if (!line.empty()) {
                recipients += send_play_system_chat_to(runtime.slot, line);
                ++reply_lines;
            }
            if (newline == std::string::npos) {
                break;
            }
            start = newline + 1;
        }
    }
    runtime.chat_broadcasts += recipients;
    if (out_reply_lines != nullptr) {
        *out_reply_lines = reply_lines;  // 已执行：真实回执行数（可能为 0，如 /say）
    }
    const auto t_command_end = std::chrono::steady_clock::now();
    const std::uint64_t e2e_ns = static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(t_command_end - t_command_entry)
            .count());
    ++runtime.chat_command_samples;
    runtime.chat_command_total_ns += e2e_ns;
    if (runtime.chat_command_samples == 1U) {
        runtime.chat_command_first_ns = e2e_ns;  // 首条 = 冷启动样本（类加载/JIT 暖机）
    }
    if (e2e_ns > runtime.chat_command_max_ns) {
        runtime.chat_command_max_ns = e2e_ns;
    }
    log_net_hot("play conn=%llu Chat Command(0x%X) \"/%s\" -> EXECUTED via CommandBridge "
            "(Java tick thread): reply_lines=%zu | System Chat(0x%X) * %zu sent to issuer "
            "only (%llu player(s)) | channel_ns=%llu e2e_ns=%llu",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayServerboundChatCommand), command.c_str(),
            reply_lines, static_cast<unsigned>(mc::net::kPlayClientboundSystemChat),
            reply_lines, static_cast<unsigned long long>(recipients),
            static_cast<unsigned long long>(channel_ns),
            static_cast<unsigned long long>(e2e_ns));
    return true;
}

bool handle_play_chat_command_packet(std::uint64_t conn_index,
                                     const mc::net::PacketView& packet,
                                     PlayRuntime& runtime, std::string& why) {
    std::string command;
    if (!mc::net::parse_play_chat_command(packet, command, why)) {
        return false;  // 非法 UTF-8/超长/截断 = 协议错误
    }
    return handle_play_chat_command_text(conn_index, command, runtime, why);
}

// fix-recv-more（C9，判据 2）：Serverbound Chat Command Signed(0x07)。
//
// 客户端语义（C:hig.java:2163）：聊天栏输入 `/cmd` 回车时，若 Brigadier **本地解析
// 抛异常**（例如只键入 `/tp` 缺参数），就走签名分支发 0x07（离线也发，签名列表可为空）。
// 服务端语义（Paper `performSignedChatCommand`）：用服务端命令树重新解析 →
// 失败/缺参 → 命令反馈（usage / 错误文本，System Chat）；执行成功 → 正常回执。
//
// 本运行时：把命令交给与 0x06 完全相同的命令通道（Java 真实分发），并检查它是否
// **真的产生了回执**。若一条都没有（客户端解析失败但服务端也无需回复的极少数场景），
// 必须补一条明确的 System Chat 错误 —— 绝不 silent（旧实现整包 ignore，客户端拿不到
// 任何命令用法错误）。
bool handle_play_chat_command_signed_packet(std::uint64_t conn_index,
                                            const mc::net::PacketView& packet,
                                            PlayRuntime& runtime, std::string& why) {
    std::string command;
    if (!mc::net::parse_play_chat_command_signed(packet, command, why)) {
        return false;  // 结构非法（截断/超长/非法 UTF-8/多余字节）= 协议错误
    }
    ++runtime.signed_command_packets;
    std::size_t reply_lines = 0;
    const bool keep =
        handle_play_chat_command_text(conn_index, command, runtime, why, &reply_lines);
    if (reply_lines == 0U) {
        // 命令通道没有给出任何回执（如命令为空 / 服务端无从解析）：补明确错误。
        std::string display = command;
        while (!display.empty() && display[0] == '/') {
            display.erase(display.begin());
        }
        const std::string text =
            "命令无法执行（语法错误）: /" + (display.empty() ? std::string("?") : display);
        const std::uint64_t sent = send_play_system_chat_to(runtime.slot, text);
        runtime.chat_broadcasts += sent;
        ++runtime.signed_command_errors;
        log_net("play conn=%llu Chat Command Signed(0x%X) command=/\"%s\" -> "
                "command channel produced NO reply; explicit System Chat(0x%X) error sent "
                "to issuer (never silent) [signed_errors=%llu]",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundChatCommandSigned),
                display.c_str(), static_cast<unsigned>(mc::net::kPlayClientboundSystemChat),
                static_cast<unsigned long long>(runtime.signed_command_errors));
        return keep;
    }
    log_net("play conn=%llu Chat Command Signed(0x%X) command=/\"%s\" -> routed to the "
            "real command channel; reply_lines=%zu (explicit System Chat(0x%X) answers "
            "the client's local parse failure)",
            static_cast<unsigned long long>(conn_index),
            static_cast<unsigned>(mc::net::kPlayServerboundChatCommandSigned),
            command.c_str(), reply_lines,
            static_cast<unsigned>(mc::net::kPlayClientboundSystemChat));
    return keep;
}

// 每连接补全请求限流（次/秒）：vanilla 的 tab-complete 线程同样丢弃 spam 请求。
// 固定 1 s 窗口即可（真实客户端按 Tab 远低于该频率；被刷时只掉多余请求）。
constexpr std::uint32_t kPlaySuggestionRateLimitPerSecond = 20;

// 命令 Tab 补全（serverbound Command Suggestion 0x0E → clientbound 0x0F）。
//
// 链路：native 解析（VarInt id + String(2048)）→ JNI upcall Java CommandBridge
// （按本连接 entity_id 取真实玩家 sender → 权限裁剪补全 → 774 编码，一次静态调用）
// → packet_append 回 0x0F 帧。
// 失败只忽略该请求（不崩连接、不伪造建议）；成功时把 payload 写进 out，由
// serve_client 的统一发送路径发回（不需要第二套发送代码）。
bool handle_play_command_suggestion(std::uint64_t conn_index,
                                    const mc::net::PacketView& packet,
                                    mc::net::WriteBuffer& out, PlayRuntime& runtime,
                                    std::string& why) {
    using SuggestionClock = std::chrono::steady_clock;
    const auto t_entry = SuggestionClock::now();
    std::int32_t request_id = 0;
    std::string text;
    if (!mc::net::parse_play_command_suggestion(packet, request_id, text, why)) {
        return false;  // 结构非法（截断/超长/非法 UTF-8/多余字节）= 协议错误
    }
    ++runtime.suggestion_requests;
    const auto t_parsed = SuggestionClock::now();
    runtime.suggestion_parse_ns += static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(t_parsed - t_entry).count());

    // ---- 限流：每连接 20 次/秒（固定窗口）----
    if (runtime.suggestion_window_start == SuggestionClock::time_point{} ||
        t_parsed - runtime.suggestion_window_start >= std::chrono::seconds(1)) {
        runtime.suggestion_window_start = t_parsed;
        runtime.suggestion_window_count = 0;
    }
    if (runtime.suggestion_window_count >= kPlaySuggestionRateLimitPerSecond) {
        ++runtime.suggestions_limited;
        if (runtime.suggestions_limited == 1) {
            log_net("play conn=%llu Command Suggestion(0x%X) RATE-LIMITED (>%u/s); "
                    "request dropped, connection kept (subsequent drops counted only)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundCommandSuggestion),
                    kPlaySuggestionRateLimitPerSecond);
        }
        return true;
    }
    ++runtime.suggestion_window_count;

    // ---- JNI upcall：Java 侧按该连接 entity_id 取 sender + 权限裁剪补全 + 编码 0x0F ----
    // entity_id 来自该连接自己的 PlayRuntime（= PlaySlot::entity_id，进服后 > 0）；
    // 0/未登记时 Java 返回合法空建议（绝不回退成全量，避免泄露 OP 命令名）。
    std::string jni_why;
    const bool jni_ok = command_suggestions_payload(
        request_id, runtime.player_java_entity_id, text, runtime.suggestion_payload,
        runtime.suggestion_utf16, jni_why);
    const auto t_jni = SuggestionClock::now();
    runtime.suggestion_jni_ns += static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(t_jni - t_parsed).count());
    if (!jni_ok) {
        ++runtime.suggestions_failed;
        if (runtime.suggestions_failed == 1) {
            log_net("play conn=%llu Command Suggestion(0x%X) id=%d -> IGNORED: %s "
                    "(connection kept; no fabricated suggestions)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundCommandSuggestion),
                    request_id, jni_why.c_str());
        }
        return true;
    }

    // ---- 回包：包 ID + 帧头（payload 由 Java 编码，native 不重拼字段）----
    mc::net::packet_append(out, mc::net::kPlayClientboundCommandSuggestions,
                           runtime.suggestion_payload.data(),
                           runtime.suggestion_payload.size());
    ++runtime.suggestions_sent;
    const auto finished = SuggestionClock::now();
    runtime.suggestion_append_ns += static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(finished - t_jni).count());
    const std::uint64_t elapsed_ns = static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(finished - t_entry).count());
    runtime.suggestion_total_ns += elapsed_ns;
    if (elapsed_ns > runtime.suggestion_max_ns) {
        runtime.suggestion_max_ns = elapsed_ns;
    }
    // 明细只记前 8 条（真实客户端每次补全一条；刷包时只保留汇总，避免刷爆日志）。
    // 文本截断到 48 字节预览：2048 字符的合法边界请求不会把日志打爆。
    if (runtime.suggestion_detail_logs < 8U) {
        ++runtime.suggestion_detail_logs;
        const std::string preview =
            text.size() <= 48U ? text : (text.substr(0, 48U) + "...");
        log_net("play conn=%llu Command Suggestion(0x%X) id=%d text=\"%s\" (len=%zu) -> "
                "Command Suggestions(0x%X) payload=%zu bytes in %llu ns "
                "(parse+JNI+Java completion+encode)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundCommandSuggestion),
                request_id, preview.c_str(), text.size(),
                static_cast<unsigned>(mc::net::kPlayClientboundCommandSuggestions),
                runtime.suggestion_payload.size(),
                static_cast<unsigned long long>(elapsed_ns));
    }
    return true;
}

// ---------------------------------------------------------------------------
//  创造模式：Serverbound Set Creative Mode Slot(0x37)
//
//  背景（用户实测 bug）：客户端在创造物品栏选中方块时发 0x37；旧实现把它当
//  "未实现包"安全忽略 -> 服务端背包仍是进服夹具 STONE x64 -> 放块写 state=1
//  (stone)，再被 0x6A/0x12 同步回客户端（手里也变回 stone）。
//
//  安全 / 防作弊：
//    · 只有 gamemode==1(creative) 接受；生存/冒险/旁观模式明确拒绝（不改背包）；
//    · 只写"该玩家自己"的背包（runtime.slot->entity_id → Java BY_ENTITY_ID）；
//    · 菜单槽越界(0..4 合成槽/45 之外) / itemId 不在注册表 / count>maxStackSize /
//      携带 DataComponent 补丁 一律明确拒绝（日志写原因；绝不伪造、绝不静默成功）；
//    · 明细日志前 kCreativeDetailLogLimit 条，之后仅计数（防刷日志）。
//
//  性能：= payload 解析(≤ ~10B) + 1 次 JNI（Java 侧 O(1) 数组索引 + 槽写）。
//  前 kCreativeProfileWarmup 次为冷启动；断开连接时打印热路径 avg/max ns。
// ---------------------------------------------------------------------------
bool handle_play_set_creative_mode_slot(std::uint64_t conn_index,
                                        const mc::net::PacketView& packet,
                                        PlayRuntime& runtime, std::string& why) {
    const auto t_start = std::chrono::steady_clock::now();
    mc::net::PlayCreativeModeSlot creative;
    if (!mc::net::parse_play_set_creative_mode_slot(packet, creative, why)) {
        return false;  // 截断/多余字节/负 itemId = 协议错误
    }
    ++runtime.creative_slot_packets;
    // 1) 模式闸门：非创造模式直接拒绝（这是防作弊语义，不是"没实现"）。
    //    fix-command-visual：/gamemode 改的是 Java 侧 McPlayer.getGameMode()，native
    //    的 PlayRuntime::gamemode 只在进服时取过一次 → 每次 0x37 前向 Java 拉一次
    //    （0x37 是玩家手动点击创造物品栏，不在 20 Hz 热路径；一次 JNI upcall）。
    //    version 语义：Java 从未显式 setGameMode（version=0）时保持 native 会话模式，
    //    现有创造闸门行为逐字不变；显式改过才覆盖缓存。
    if (runtime.slot) {
        const std::int64_t packed = server_sync_pull_gamemode(runtime.slot->entity_id);
        if (packed >= 0) {
            const std::int32_t version =
                static_cast<std::int32_t>((packed >> 8) & 0x7FFFFFFF);
            const std::int32_t pulled = static_cast<std::int32_t>(packed & 0xFF);
            if (version > runtime.java_gamemode_version && pulled >= 0 && pulled <= 3 &&
                pulled != runtime.gamemode) {
                const std::int32_t previous = runtime.gamemode;
                runtime.gamemode = pulled;
                runtime.java_gamemode = pulled;
                runtime.java_gamemode_version = version;
                runtime.slot->gamemode = pulled;
                ++server_sync_jni().gamemode_overrides;
                log_net("play conn=%llu gamemode sync from Java: %d -> %d "
                        "(entity_id=%d, version=%d; 0x37 creative gate now uses the "
                        "Java-side McPlayer.getGameMode())",
                        static_cast<unsigned long long>(conn_index), previous, pulled,
                        runtime.slot->entity_id, version);
            } else if (version > runtime.java_gamemode_version) {
                // 模式值相同也记版本（避免每包重复比较；不打印日志）。
                runtime.java_gamemode = pulled;
                runtime.java_gamemode_version = version;
            }
        }
    }
    if (runtime.gamemode != 1) {
        ++runtime.creative_slot_rejected;
        if (runtime.creative_slot_detail_logs < kCreativeDetailLogLimit) {
            ++runtime.creative_slot_detail_logs;
            log_net("play conn=%llu Set Creative Mode Slot(0x%X) slot=%d count=%d "
                    "itemId=%d -> REJECTED (gamemode=%d != 1(creative); server "
                    "inventory unchanged) [rejected_total=%llu]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundSetCreativeModeSlot),
                    creative.slot, creative.count, creative.item_id, runtime.gamemode,
                    static_cast<unsigned long long>(runtime.creative_slot_rejected));
        }
        return true;
    }
    // 2) 仅药水走下方校验过的组件 49 路径；不支持的药水补丁绝不降级为裸物品。
    //    其余物品沿用既有 B18 基础 id/count 兼容路径并记录未建模组件。
    const char* type = furnace_item_name_by_id(creative.item_id);
    const bool potion = type && mc::brewing::may_place(0, type) &&
                        !std::string_view(type).ends_with("glass_bottle");
    int base_potion = -1;
    if (potion && creative.has_components) {
        // ServerboundSetCreativeModeSlot uses DELIMITED_STREAM_CODEC. Only a single
        // base potion, with no removals or optional custom fields, is supported.
        mc::net::Reader in(packet.payload, packet.length);
        std::uint16_t slot = 0;
        const auto expect = [&](int expected) {
            std::int32_t actual = -1;
            return in.read_varint(actual) == mc::net::CodecError::none && actual == expected;
        };
        if (in.read_u16(slot) != mc::net::CodecError::none || creative.count != 1 ||
            !expect(1) || !expect(creative.item_id) || !expect(1) || !expect(0) || !expect(49) ||
            !expect(5) || !expect(1) || in.read_varint(base_potion) != mc::net::CodecError::none ||
            base_potion < 0 || !expect(0) || !expect(0) || !expect(0) || !in.empty()) {
            ++runtime.creative_slot_rejected;
            return true;
        }
    }
    const bool components_unmodeled = creative.has_components && !potion;
    // 3) 写该玩家自己的服务端背包（entity_id 路由）。
    const std::int32_t entity_id =
        (runtime.slot != nullptr) ? runtime.slot->entity_id : 0;
    const auto t_jni = std::chrono::steady_clock::now();
    int status = base_potion >= 0 ? inventory_call4(inventory_jni().set_creative_potion, entity_id,
        creative.slot, creative.item_id, base_potion, "setCreativePotion", -3) :
        inventory_set_creative_item(entity_id, creative.slot, creative.count, creative.item_id);
    bool compat_path = false;
    if (status == -1 && base_potion < 0) {
        // multi-conn 接线前（PlayerRegistry.onJoin 尚无调用点）：BY_ENTITY_ID 为空。
        // 与既有放块/切槽一致走 current() 兼容路径，但**日志必须写明**，不静默降级。
        compat_path = true;
        status = inventory_set_creative_item_current(creative.slot, creative.count,
                                                     creative.item_id);
    }
    const auto t_end = std::chrono::steady_clock::now();
    // 4) 处理耗时采样（parse + 校验 + JNI；不含日志/socket）。
    const auto segment_ns = [](std::chrono::steady_clock::time_point a,
                               std::chrono::steady_clock::time_point b) {
        return static_cast<std::uint64_t>(
            std::chrono::duration_cast<std::chrono::nanoseconds>(b - a).count());
    };
    const std::uint64_t total_ns = segment_ns(t_start, t_end);
    const std::uint64_t jni_ns = segment_ns(t_jni, t_end);
    ++runtime.creative_slot_sampled;
    if (runtime.creative_slot_sampled <= kCreativeProfileWarmup) {
        runtime.creative_slot_cold_ns += total_ns;
    } else {
        ++runtime.creative_slot_profiled;
        runtime.creative_slot_total_ns += total_ns;
        runtime.creative_slot_jni_ns += jni_ns;
        if (total_ns > runtime.creative_slot_max_ns) {
            runtime.creative_slot_max_ns = total_ns;
        }
    }
    // 5) 结果分类 + 明确日志（detail 限流；计数始终完整）。
    const std::string compat_note =
        compat_path ? " | creative slot: entity inventory not registered -> using "
                      "current() compat path (multi-conn 接线后自动切回 entityId)"
                    : "";
    // fix-recv-more（B18 放宽）：带 DataComponent 补丁的栈已按基础物品接受；
    // 日志必须明确写出"组件补丁未保留"（可观测的降级，不是静默丢弃）。
    const std::string component_note =
        components_unmodeled
            ? " | DataComponentPatch NOT preserved (base item applied; runtime has no "
              "component registry -> no fabricated components)"
            : "";
    if (status == 1) {
        ++runtime.creative_slot_applied;
        if (runtime.creative_slot_detail_logs < kCreativeDetailLogLimit) {
            ++runtime.creative_slot_detail_logs;
            const std::string held_debug =
                inventory_held_item_debug();  // 仅在明细日志路径（不进耗时）
            log_net("play conn=%llu Set Creative Mode Slot(0x%X) entity_id=%d slot=%d "
                    "(menu) count=%d itemId=%d -> applied (server inventory updated)%s%s%s "
                    "[applied_total=%llu]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundSetCreativeModeSlot),
                    entity_id, creative.slot, creative.count, creative.item_id,
                    held_debug.empty() ? "" : (" | held item = " + held_debug).c_str(),
                    compat_note.c_str(), component_note.c_str(),
                    static_cast<unsigned long long>(runtime.creative_slot_applied));
        }
        return true;
    }
    if (status == 2) {
        ++runtime.creative_slot_cleared;
        if (runtime.creative_slot_detail_logs < kCreativeDetailLogLimit) {
            ++runtime.creative_slot_detail_logs;
            log_net("play conn=%llu Set Creative Mode Slot(0x%X) entity_id=%d slot=%d "
                    "-> applied (slot cleared; empty ItemStack)%s [cleared_total=%llu]",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundSetCreativeModeSlot),
                    entity_id, creative.slot, compat_note.c_str(),
                    static_cast<unsigned long long>(runtime.creative_slot_cleared));
        }
        return true;
    }
    ++runtime.creative_slot_rejected;
    if (runtime.creative_slot_detail_logs < kCreativeDetailLogLimit) {
        ++runtime.creative_slot_detail_logs;
        const char* reason =
            (status == -1) ? "player inventory not registered"
            : (status == -2) ? "menu slot invalid (valid: 5..45; 0..4 are crafting slots)"
            : (status == -3) ? "itemId not in item registry"
            : (status == -4) ? "count exceeds maxStackSize"
            : (status == -9) ? "inventory JNI bridge unavailable"
                              : "inventory bridge rejected";
        log_net("play conn=%llu Set Creative Mode Slot(0x%X) entity_id=%d slot=%d "
                "(menu) count=%d itemId=%d -> REJECTED (%s; server inventory unchanged)%s "
                "[rejected_total=%llu]",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundSetCreativeModeSlot),
                entity_id, creative.slot, creative.count, creative.item_id, reason,
                compat_note.c_str(),
                static_cast<unsigned long long>(runtime.creative_slot_rejected));
    }
    return true;
}

// 处理一个 PLAY 阶段的 serverbound 包。返回 false = 协议错误（调用方断开）。
// out 可追加要回给客户端的帧（Ping Request → Pong Response）。
// Only Play custom payloads touch these queues. Normal ticks perform one atomic test.
constexpr std::string_view kRegisterPluginChannel = "minecraft:register";
constexpr std::string_view kUnregisterPluginChannel = "minecraft:unregister";
constexpr std::size_t kClientPluginChannelsMax = 1024;
constexpr std::size_t kPluginInboxMax = 512;
constexpr std::size_t kPluginInboxPerPlayerMax = 32;
constexpr std::size_t kPluginDrainBudget = 64;

struct PluginChannelHash {
    using is_transparent = void;
    std::size_t operator()(std::string_view name) const noexcept {
        return std::hash<std::string_view>{}(name);
    }
};
using PluginChannels = std::unordered_set<std::string, PluginChannelHash, std::equal_to<>>;
struct PendingPluginMessage {
    PlaySlotPtr owner;
    std::string channel;
    std::vector<std::uint8_t> bytes;
};
struct PluginMessageState {
    std::mutex mutex;
    std::mutex advertise_mutex;
    PluginChannels incoming;
    std::deque<PendingPluginMessage> inbox;
};
std::atomic<bool> g_plugin_incoming{false};
std::atomic<bool> g_plugin_pending{false};
PluginMessageState& plugin_messages() {
    static PluginMessageState state;
    return state;
}

// Minecraft Identifier syntax. The codec supplies the default namespace when omitted.
bool valid_plugin_identifier(std::string_view id) {
    const auto colon = id.find(':');
    const auto path = colon == id.npos ? id : id.substr(colon + 1);
    if (path.empty()) return false;
    const auto common = [](char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') ||
               c == '_' || c == '-' || c == '.';
    };
    if (colon != id.npos && !std::all_of(id.begin(), id.begin() + colon, common)) return false;
    return std::all_of(path.begin(), path.end(), [&](char c) { return common(c) || c == '/'; });
}

void apply_client_plugin_channels(const PlaySlotPtr& slot, bool add, std::string_view body) {
    std::lock_guard<std::mutex> lock(slot->write_mutex);
    if (slot->plugin_closed.load(std::memory_order_acquire)) return;
    while (!body.empty()) {
        const auto end = body.find('\0');
        auto key = body.substr(0, end);
        if (key == "BungeeCord") key = "bungeecord:main";
        if (key.find(':') != key.npos && key.front() != ':' && valid_plugin_identifier(key) &&
            key != kRegisterPluginChannel && key != kUnregisterPluginChannel) {
            if (add) {
                if (!slot->plugin_channels) {
                    slot->plugin_channels = std::make_unique<std::unordered_set<std::string>>();
                }
                if (slot->plugin_channels->size() < kClientPluginChannelsMax &&
                    slot->plugin_channel_bytes + key.size() <= 65536) {
                    const auto inserted = slot->plugin_channels->emplace(key).second;
                    if (inserted) slot->plugin_channel_bytes += key.size();
                }
            } else if (slot->plugin_channels && slot->plugin_channels->erase(std::string(key))) {
                slot->plugin_channel_bytes -= key.size();
                if (slot->plugin_channels->empty()) slot->plugin_channels.reset();
            }
        }
        if (end == body.npos) break;
        body.remove_prefix(end + 1);
    }
}

// Return false only for a malformed packet or an overloaded subscriber. Unknown channels
// retain the existing benign-ignore path and never allocate a JNI array or queue record.
bool receive_plugin_payload(const PlaySlotPtr& slot, const PacketView& packet,
                            bool& handled, std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::int32_t length = 0;
    const std::uint8_t* chars = nullptr;
    if (reader.read_varint(length) != CodecError::none || length <= 0 ||
        static_cast<std::size_t>(length) > kMaxStringBytes ||
        reader.read_bytes(static_cast<std::size_t>(length), chars) != CodecError::none ||
        reader.remaining() > kPlayServerboundCustomPayloadMax) {
        why = "play: invalid custom payload length";
        return false;
    }
    const std::string_view identifier(reinterpret_cast<const char*>(chars),
                                      static_cast<std::size_t>(length));
    if (!valid_plugin_identifier(identifier)) {
        why = "play: invalid custom payload Identifier";
        return false;
    }
    std::string default_namespace;
    std::string_view channel = identifier;
    if (const auto colon = identifier.find(':'); colon == identifier.npos || colon == 0) {
        default_namespace = "minecraft:";
        default_namespace.append(colon == 0 ? identifier.substr(1) : identifier);
        channel = default_namespace;
    }
    const bool control = channel == kRegisterPluginChannel || channel == kUnregisterPluginChannel;
    if (!slot) return true;
    const bool active = g_plugin_incoming.load(std::memory_order_acquire);
    if (!active && !control) return true;

    auto& state = plugin_messages();
    std::unique_lock<std::mutex> lock(state.mutex);
    if (!control && !state.incoming.contains(channel)) return true;
    handled = true;
    // Keep control packets ordered with already queued data even after a listener is removed.
    if (control && state.incoming.empty() && slot->plugin_pending == 0) {
        apply_client_plugin_channels(slot, channel == kRegisterPluginChannel,
            std::string_view(reinterpret_cast<const char*>(reader.current()), reader.remaining()));
        return true;
    }
    if (state.inbox.size() >= kPluginInboxMax || slot->plugin_pending >= kPluginInboxPerPlayerMax) {
        why = "play: custom payload inbox limit";
        return false;
    }
    state.inbox.push_back({slot, std::string(channel),
        std::vector<std::uint8_t>(reader.current(), reader.current() + reader.remaining())});
    ++slot->plugin_pending;
    g_plugin_pending.store(true, std::memory_order_release);
    return true;
}

void discard_client_plugin_messages(const PlaySlotPtr& slot) {
    if (!slot) return;
    slot->plugin_closed.store(true, std::memory_order_release);
    if (!g_plugin_pending.load(std::memory_order_acquire)) return;
    auto& state = plugin_messages();
    std::lock_guard<std::mutex> lock(state.mutex);
    if (slot->plugin_pending != 0) {
        std::erase_if(state.inbox, [&](const auto& msg) { return msg.owner == slot; });
        slot->plugin_pending = 0;
        g_plugin_pending.store(!state.inbox.empty(), std::memory_order_release);
    }
}

void append_custom_payload_frame(WriteBuffer& frame, std::string_view channel,
                                 const std::uint8_t* bytes, std::size_t size) {
    const auto channel_len = static_cast<std::int32_t>(channel.size());
    const auto length = size + channel.size() + varint_size(static_cast<std::uint32_t>(channel_len)) + 1;
    frame.append_varint(static_cast<std::int32_t>(length));
    frame.append_varint(kPlayClientboundCustomPayload);
    frame.append_varint(channel_len);
    frame.append(channel.data(), channel.size());
    if (size != 0) frame.append(bytes, size);
}

void send_plugin_advertisement(const std::vector<PlaySlotPtr>& slots,
                               std::string_view control, const PluginChannels& names) {
    if (names.empty() || slots.empty()) return;
    WriteBuffer body;
    WriteBuffer frame;
    // The Paper convention terminates each channel with NUL. Split at complete entries.
    for (const auto& name : names) {
        if (body.size() + name.size() + 1 > kPlayClientboundCustomPayloadMax) {
            append_custom_payload_frame(frame, control, body.data(), body.size());
            for (const auto& slot : slots) (void)play_slot_send_frame(slot, frame);
            body.clear();
            frame.clear();
        }
        body.append(name.data(), name.size());
        body.append_u8(0);
    }
    append_custom_payload_frame(frame, control, body.data(), body.size());
    for (const auto& slot : slots) (void)play_slot_send_frame(slot, frame);
}

void advertise_plugin_channels_to(const PlaySlotPtr& slot) {
    if (!g_plugin_incoming.load(std::memory_order_acquire)) return;
    auto& state = plugin_messages();
    std::lock_guard<std::mutex> lock(state.advertise_mutex);
    // This mutex serializes publishing and sending. The inbox lock is never held here.
    send_plugin_advertisement({slot}, kRegisterPluginChannel, state.incoming);
}

bool handle_play_packet(std::uint64_t conn_index, const mc::net::PacketView& packet,
                        mc::net::WriteBuffer& out, PlayRuntime& runtime,
                        std::string& why) {
    // 异常护栏（审计 §5.1/§5.2，判据 3）：**包处理最外层** try/catch。
    // 之前的实现这里 catch 计数 = 0：任何 C++ 异常（bad_alloc/std::string/system_error）
    // 会一路穿到 std::thread 入口 → std::terminate（整进程退出、清理路径不执行）。
    // 这里捕获 → 明确日志 + 协议错误（调用方 serve_client 关该连接，其他连接不受影响）。
    // 性能：零成本异常模型 —— 不抛异常时 try/catch 不产生任何指令（仅异常表/展开信息）。
    try {
    // 只对移动包注入：客户端还能正常完成 LOGIN/CONFIG/PLAY 首屏（Accept Teleportation /
    // Client Information / Player Loaded 等都不是移动包），随后第一个移动包触发异常。
    if (net_test_exception_injected() &&
        (packet.id == mc::net::kPlayServerboundMovePlayerPos ||
         packet.id == mc::net::kPlayServerboundMovePlayerPosRot ||
         packet.id == mc::net::kPlayServerboundMovePlayerRot ||
         packet.id == mc::net::kPlayServerboundMovePlayerStatusOnly)) {
        throw std::runtime_error(
            "TEST INJECTION MCCHAJIAN_TEST_INJECT_CPP_EXCEPTION=1: forced C++ exception "
            "in play packet handler (move packet)");
    }
    // round 143：tick 线程已采纳的 Java /tp 位置 → 先同步连接局部权威位置，
    // 再做本包处理（移动包位移/交互/区块视图均基于新位置）。
    apply_adopted_server_teleport(runtime);
    // /setidletimeout：记录"玩家动作"包的最后时间。排除后台/保活类包（与原版
    // resetLastActionTime 只覆盖移动/交互/聊天/命令/容器等动作的语义一致），否则空闲玩家
    // 会因 keepalive 回复而永不被踢。
    if (runtime.slot) {
        const std::int32_t pid = packet.id;
        const bool background =
            pid == mc::net::kPlayServerboundKeepAlive ||
            pid == mc::net::kPlayServerboundPong ||
            pid == mc::net::kPlayServerboundPingRequest ||
            pid == mc::net::kPlayServerboundAcceptTeleportation ||
            pid == mc::net::kPlayServerboundChunkBatchReceived ||
            pid == mc::net::kPlayServerboundClientTickEnd ||
            pid == mc::net::kPlayServerboundClientInformation ||
            pid == mc::net::kPlayServerboundCommandSuggestion ||
            pid == mc::net::kPlayServerboundCustomPayload ||
            pid == 0x30; // Serverbound Resource Pack
        if (!background) {
            runtime.slot->last_action_ms.store(steady_millis_now(),
                                               std::memory_order_relaxed);
        }
    }
    // Serverbound KeepAlive(0x1B)：i64 id。fix-recv-more（B9，判据 4）：**宽容** ——
    // 乱序/迟到/重复 id 都不再立刻断连（见 play_state.h kPlayKeepAliveMaxUnmatched）。
    if (packet.id == mc::net::kPlayServerboundKeepAlive) {
        std::int64_t id = 0;
        if (!mc::net::parse_play_keep_alive(packet, id, why)) {
            return false;
        }
        const std::uint64_t unmatched_before = runtime.keep_alive.unmatched_total;
        const std::uint64_t out_of_order_before = runtime.keep_alive.out_of_order_total;
        std::int64_t latency_ms = -1;
        std::string keepalive_why;
        if (!mc::net::play_keep_alive_on_response(runtime.keep_alive, id,
                                                  std::chrono::steady_clock::now(),
                                                  &latency_ms, keepalive_why)) {
            // 只有"长期无匹配"（累计达上限）才到这里：真正的协议错误。
            why = keepalive_why;
            return false;
        }
        log_net("play conn=%llu KeepAlive response(0x%X) id=%lld rtt=%lldms "
                "pending=%zu answered=%llu out_of_order=%llu unmatched=%llu%s",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundKeepAlive),
                static_cast<long long>(id), static_cast<long long>(latency_ms),
                runtime.keep_alive.outstanding.size(),
                static_cast<unsigned long long>(runtime.keep_alive.answered_total),
                static_cast<unsigned long long>(runtime.keep_alive.out_of_order_total),
                static_cast<unsigned long long>(runtime.keep_alive.unmatched_total),
                (runtime.keep_alive.out_of_order_total != out_of_order_before)
                    ? " (out-of-order TOLERATED; connection kept)"
                    : (runtime.keep_alive.unmatched_total != unmatched_before
                           ? " (unmatched TOLERATED; connection kept)"
                           : ""));
        return true;
    }

    // Serverbound Chunk Batch Received(0x0A)：f32 desired chunks per tick。
    // 注意：这里**不**回 Chunk Batch Finished —— vanilla 语义是"服务端发完一批
    // 区块后发 Finished，客户端再回 Received"，Finished 已在 send_play_initial()
    // 里按批发出。若为每个 Received 再回 Finished，会形成
    // Finished → Received → Finished 死循环。这里只记录（供后续调速用）。
    if (packet.id == mc::net::kPlayServerboundChunkBatchReceived) {
        if (packet.length != 4) {
            why = "play: invalid Chunk Batch Received payload length " +
                  std::to_string(packet.length) + " (want 4)";
            return false;
        }
        mc::net::Reader payload(packet.payload, packet.length);
        std::int32_t bits = 0;
        if (payload.read_i32(bits) != mc::net::CodecError::none || !payload.empty()) {
            why = "play: invalid Chunk Batch Received payload";
            return false;
        }
        float desired = 0.0F;
        std::memcpy(&desired, &bits, sizeof(desired));
        ++runtime.chunk_batch_received;
        runtime.desired_chunks_per_tick = static_cast<double>(desired);
        log_net_hot("play conn=%llu Chunk Batch Received(0x%X) desired_chunks_per_tick=%.2f "
                "(batches=%llu)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundChunkBatchReceived),
                static_cast<double>(desired),
                static_cast<unsigned long long>(runtime.chunk_batch_received));
        return true;
    }

    // Serverbound Update Sign(0x3B)：玩家完成告示牌编辑 → Clientbound Tile Entity
    // Data(0x06) 回给编辑者（与 Paper 行为一致：只在写牌后发 1 条，见 fullbot
    // run7 抓包 seq 343/349）。服务端没有内存方块实体子系统，本路径是唯一能产生
    // "新方块实体 NBT" 的入口；只接受 store 里**确实是告示牌**的坐标，否则明确
    // 拒绝并**不发包**（append_play_sign_tile_entity_data 负责校验并给 why）。
    if (packet.id == mc::net::kPlayServerboundUpdateSign) {
        mc::net::PlaySignUpdate update{};
        if (!mc::net::parse_play_update_sign(packet, update, why)) {
            return false;
        }
        mc_chunk_store* sign_store = mc_store_current();
        WriteBuffer sign_frame;
        std::string sign_reject;
        if (mc::net::append_play_sign_tile_entity_data(sign_frame, sign_store, update,
                                                       sign_reject)) {
            if (!play_slot_send_frame(runtime.slot, sign_frame)) {
                why = "play: send Tile Entity Data(0x06) failed";
                return false;
            }
            log_net("play conn=%llu Update Sign(0x%X) pos=(%d,%d,%d) front=%d "
                    "texts=[%s|%s|%s|%s] -> Tile Entity Data(0x%X) "
                    "(%zu bytes)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundUpdateSign), update.x,
                    update.y, update.z, update.front_text ? 1 : 0, update.texts[0].c_str(),
                    update.texts[1].c_str(), update.texts[2].c_str(),
                    update.texts[3].c_str(),
                    static_cast<unsigned>(mc::net::kPlayClientboundTileEntityData),
                    sign_frame.size());
        } else {
            log_net("play conn=%llu Update Sign(0x%X) pos=(%d,%d,%d) REJECTED: %s "
                    "(no Tile Entity Data sent)",
                    static_cast<unsigned long long>(conn_index),
                    static_cast<unsigned>(mc::net::kPlayServerboundUpdateSign), update.x,
                    update.y, update.z, sign_reject.c_str());
        }
        return true;
    }

    // Serverbound Client Information(0x0D)：解析 locale / view_distance / 其余字段。
    if (packet.id == mc::net::kPlayServerboundClientInformation) {
        mc::net::PlayClientInformation info;
        if (!mc::net::parse_play_client_information(packet, info, why)) {
            return false;
        }
        runtime.client_information = info;
        runtime.got_client_information = true;
        // 视距：客户端请求先 clamp 到 [2,8]，再与**服务端 server.properties 的
        // view-distance** 取 min（服务端权威上界；Paper/moonrise getSendViewDistance
        // 实测：客户端只能逼近、不能越过）。
        const std::int32_t server_view =
            mc::net::play_join_game_config().view_distance;
        const std::int32_t effective_view =
            mc::net::play_clamp_view_distance(info.view_distance, server_view);
        log_net("play conn=%llu Client Information(0x%X) locale=\"%s\" "
                "view_distance=%d (server=%d effective=%d, clamp=[%d,%d]) chat_visibility=%d "
                "chat_colors=%d skin_parts=0x%02X main_hand=%d text_filtering=%d "
                "allows_listing=%d particle_status=%d",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundClientInformation),
                info.locale.c_str(), info.view_distance, server_view, effective_view,
                mc::net::kPlayMinViewDistance, mc::net::kPlayMaxViewDistance,
                info.chat_visibility, info.chat_colors ? 1 : 0,
                static_cast<unsigned>(info.skin_parts), info.main_hand,
                info.text_filtering_enabled ? 1 : 0, info.allows_listing ? 1 : 0,
                info.particle_status);
        // 视距变化 → 按差集补发/裁撤区块（中心不变，只发变化的圈层）。
        if (runtime.slot && effective_view != runtime.chunk_view.view_distance) {
            const std::int32_t old_view = runtime.chunk_view.view_distance;
            mc::net::PlayChunkDelta delta;
            mc::net::play_chunk_view_update(runtime.chunk_view,
                                            runtime.chunk_view.center_cx,
                                            runtime.chunk_view.center_cz, effective_view,
                                            delta);
            if (!delta.added.empty() || !delta.removed.empty()) {
                ++runtime.chunk_view_updates;
                // 先同步客户端的"渲染半径"（否则服务端发 8 圈、客户端还以为 2 圈）。
                WriteBuffer radius_frame;
                mc::net::append_play_set_chunk_cache_radius(radius_frame, effective_view);
                if (!play_slot_send_frame(runtime.slot, radius_frame)) {
                    why = "play: send Set Chunk Cache Radius failed";
                    return false;
                }
                ++runtime.chunk_radius_updates;
                log_net("play conn=%llu Set Chunk Cache Radius(0x%X) radius=%d",
                        static_cast<unsigned long long>(conn_index),
                        static_cast<unsigned>(mc::net::kPlayClientboundSetChunkCacheRadius),
                        effective_view);
                log_net("play conn=%llu view distance change %d -> %d: +%zu / -%zu "
                        "chunk(s) (incremental)",
                        static_cast<unsigned long long>(conn_index), old_view,
                        effective_view, delta.added.size(), delta.removed.size());
                if (!send_play_chunk_delta(conn_index, runtime, false, delta, why)) {
                    return false;
                }
            }
        }
        return true;
    }

    // fix-recv-more（C10，判据 5）：Serverbound Change Game Mode(0x04) —— F3+N。
    // handler 内：更新会话模式 + 广播 Player Info Update(0x44 UPDATE_GAME_MODE) +
    // 回 Player Abilities(0x3E)（Paper GameModeCommand.setGameMode 同语义）。
    if (packet.id == mc::net::kPlayServerboundChangeGameMode) {
        return handle_play_change_game_mode(conn_index, packet, runtime, why);
    }

    // Serverbound Lock Difficulty(0x1C) updates the world lock and broadcasts
    // the resulting difficulty/lock pair to everyone, including the sender.
    if (packet.id == mc::net::kPlayServerboundLockDifficulty) {
        bool locked = false;
        if (!mc::net::parse_play_lock_difficulty(packet, locked, why)) {
            return false;  // 长度/结构非法 = 协议错误（调用方断开该连接）
        }
        std::lock_guard<std::mutex> guard(g_difficulty_broadcast_mutex);
        PlayDifficultyState state = play_difficulty_state();
        const bool previous = state.locked;
        state.locked = locked;
        play_store_difficulty_state(state);
        const std::uint64_t recipients = broadcast_play_difficulty(state);
        log_net("play conn=%llu Lock Difficulty(0x%X) locked=%d (world state %d -> %d) "
                "-> Change Difficulty(0x%X) difficulty=%d locked=%d broadcast to %llu "
                "PLAY connection(s)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundLockDifficulty),
                locked ? 1 : 0, previous ? 1 : 0, locked ? 1 : 0,
                static_cast<unsigned>(mc::net::kPlayClientboundChangeDifficulty),
                static_cast<int>(state.difficulty), locked ? 1 : 0,
                static_cast<unsigned long long>(recipients));
        return true;
    }

    // Serverbound Set Carried Item(0x34)：客户端切换 hotbar → 写 Java 真实背包
    // 的 held slot（之后放块读到的就是新槽物品）。非法 slot 由 Java 侧拒绝并
    // 保持原值（不伪造切换成功）。
    if (packet.id == mc::net::kPlayServerboundSetCarriedItem) {
        std::int32_t slot = -1;
        if (!mc::net::parse_play_set_carried_item(packet, slot, why)) {
            return false;  // 长度/结构非法 = 协议错误
        }
        const int applied = inventory_set_held_slot(static_cast<int>(slot));
        log_net_hot("play conn=%llu Set Carried Item(0x%X) slot=%d -> %s | %s",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundSetCarriedItem), slot,
                applied == 1 ? "applied (held slot updated)"
                             : "REJECTED (must be 0..8; held slot unchanged)",
                inventory_held_item_debug().c_str());
        return true;
    }

    // Serverbound Set Creative Mode Slot(0x37)：创造模式选物 → 写该玩家服务端背包。
    // （此前被"安全忽略"导致实测 bug：放块用服务端夹具 STONE，再同步回客户端。）
    if (packet.id == mc::net::kPlayServerboundSetCreativeModeSlot) {
        return handle_play_set_creative_mode_slot(conn_index, packet, runtime, why);
    }

    // Serverbound Move Player(0x1D/0x1E/0x1F/0x20)：位置解析 + 防作弊 + 同步 +
    // 动态区块增量（见 handle_play_move）。
    if (packet.id == mc::net::kPlayServerboundMovePlayerPos ||
        packet.id == mc::net::kPlayServerboundMovePlayerPosRot ||
        packet.id == mc::net::kPlayServerboundMovePlayerRot ||
        packet.id == mc::net::kPlayServerboundMovePlayerStatusOnly) {
        return handle_play_move(conn_index, packet, runtime, why);
    }

    // Serverbound Ping Request(0x25)：i64 time → Clientbound Pong Response(0x3C) 回显。
    if (packet.id == mc::net::kPlayServerboundPingRequest) {
        std::int64_t time = 0;
        if (!mc::net::parse_play_ping_request(packet, time, why)) {
            return false;
        }
        mc::net::append_play_pong_response(out, time);
        log_net_hot("play conn=%llu Ping Request(0x%X) time=0x%llX -> Pong Response(0x%X)",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundPingRequest),
                static_cast<unsigned long long>(time),
                static_cast<unsigned>(mc::net::kPlayClientboundPongResponse));
        return true;
    }

    // Serverbound Accept Teleportation(0x00)：Teleport ID (VarInt)
    if (packet.id == mc::net::kPlayServerboundAcceptTeleportation) {
        mc::net::Reader payload(packet.payload, packet.length);
        std::int32_t teleport_id = -1;
        if (payload.read_varint(teleport_id) != mc::net::CodecError::none ||
            !payload.empty()) {
            why = "play: invalid Accept Teleportation payload";
            return false;
        }
        // teleport_id 合法即可（PLAY 尚未实现传送状态机，确认包只作信息记录）：
        // 服务端发出的 teleport_id 有两个来源 —— 进服首屏的 session.teleport_id(=1)，
        // 以及 Java 侧 /tp 的 Synchronize Player Position(0x46)（由 Java 发号，
        // native 不参与发号，所以不能把"不是 1"当成客户端状态错乱）。
        // 本任务（fix-command-visual）新增 /tp 的 0x46，因此这里按 id>0 判合法。
        log_net_hot("play conn=%llu Accept Teleportation(0x%X) teleport_id=%d %s",
                static_cast<unsigned long long>(conn_index),
                static_cast<unsigned>(mc::net::kPlayServerboundAcceptTeleportation),
                teleport_id,
                teleport_id > 0 ? "ok (server-initiated teleport confirmed)"
                                : "invalid (teleport_id <= 0)");
        return true;
    }

    // N5：破块（0x28）/ 放块（0x3F）—— 真实写 store + 广播 Block Update。
    if (packet.id == mc::net::kPlayServerboundPlayerAction) {
        return handle_play_player_action(conn_index, packet, runtime, why);
    }
    if (packet.id == mc::net::kPlayServerboundUseItemOn) {
        return handle_play_use_item_on(conn_index, packet, runtime, why);
    }

    // 事件生产者修复：真实客户端攻击实体（0x19, mouse=attack）→ 伤害事件真实生产者；
    // Player Input(0x2A) → 潜行眼高（1.27）真实数据源。
    if (packet.id == mc::net::kPlayServerboundUseEntity) {
        return handle_play_use_entity(conn_index, packet, runtime, why);
    }
    if (packet.id == mc::net::kPlayServerboundPlayerInput) {
        return handle_play_player_input(conn_index, packet, runtime, why);
    }
    // fix-recv-more（C4，判据 3）：Entity Action(0x29) —— 疾跑/起床/滑翔/骑乘跳/开物品栏。
    if (packet.id == mc::net::kPlayServerboundEntityAction) {
        return handle_play_entity_action(conn_index, packet, runtime, why);
    }
    // fix-recv-more（C7/C8）：中键拾取（0x23 方块 / 0x24 实体）→ 写快捷栏 + 0x67/0x6A。
    if (packet.id == mc::net::kPlayServerboundPickItemFromBlock) {
        return handle_play_pick_item_from_block(conn_index, packet, runtime, why);
    }
    if (packet.id == mc::net::kPlayServerboundPickItemFromEntity) {
        return handle_play_pick_item_from_entity(conn_index, packet, runtime, why);
    }
    // 本轮：关窗（0x12）—— 只处理"关闭当前箱子窗口"这一种，发 block.chest.close。
    if (packet.id == mc::net::kPlayServerboundContainerClose) {
        return handle_play_container_close(conn_index, packet, runtime, why);
    }
    // B1b：重命名（0x2F）—— 仅铁砧窗口生效；其它窗口明确忽略并计数日志。
    if (packet.id == 0x2F) {
        return handle_play_rename_item(conn_index, packet, runtime, why);
    }

    // fix-ignored-recv：5 个此前静默忽略的真实客户端包（recv-matrix C1/C2/C3/C5/C6）。
    // 全部在 ignore 分支之前路由，任何数据/行为模型缺失都在 handler 内"明确回执+日志"。
    if (packet.id == mc::net::kPlayServerboundClientCommand) {
        return handle_play_client_command(conn_index, packet, runtime, why);
    }
    if (packet.id == mc::net::kPlayServerboundUseItem) {
        return handle_play_use_item(conn_index, packet, runtime, why);
    }
    if (packet.id == mc::net::kPlayServerboundContainerButtonClick &&
        (runtime.open_window_kind == kOpenWindowStonecutter ||
         runtime.open_window_kind == kOpenWindowEnchanting)) {
        mc::net::Reader payload(packet.payload, packet.length);
        std::int32_t window = 0, button = -1;
        if (payload.read_varint(window) != mc::net::CodecError::none ||
            payload.read_varint(button) != mc::net::CodecError::none || !payload.empty()) {
            why = "play: invalid Container Button Click payload";
            return false;
        }
        if (!runtime.slot || window != runtime.open_window_id) return true;
        std::lock_guard<std::mutex> lock(runtime.slot->inventory_sync_mutex);
        if (runtime.open_window_kind == kOpenWindowEnchanting) {
            return sync_enchanting(runtime, nullptr, button);
        }
        return sync_stonecutter(runtime, nullptr, button);
    }
    if (packet.id == mc::net::kPlayServerboundWindowClick) {
        return handle_play_window_click(conn_index, packet, runtime, why);
    }
    if (packet.id == mc::net::kPlayServerboundArmAnimation) {
        return handle_play_arm_animation(conn_index, packet, runtime, why);
    }
    if (packet.id == mc::net::kPlayServerboundAbilities) {
        return handle_play_abilities(conn_index, packet, runtime, why);
    }

    // N5：聊天（0x08）/ 命令（0x06）—— 校验后广播 System Chat；命令子系统未就绪
    // 时明确回执（不静默丢弃、不伪造执行）。
    if (packet.id == mc::net::kPlayServerboundChat) {
        return handle_play_chat(conn_index, packet, runtime, why);
    }
    if (packet.id == mc::net::kPlayServerboundChatCommand) {
        return handle_play_chat_command_packet(conn_index, packet, runtime, why);
    }
    // fix-recv-more（C9，判据 2）：签名命令（客户端 Brigadier 本地解析失败时发）。
    if (packet.id == mc::net::kPlayServerboundChatCommandSigned) {
        return handle_play_chat_command_signed_packet(conn_index, packet, runtime, why);
    }
    // N5b：命令 Tab 补全（0x0E → 0x0F）：Java 侧计算并编码 payload，native 只回帧；
    // 每连接 20 次/秒限流；桥不可用/异常只忽略该请求（不崩连接、不伪造建议）。
    if (packet.id == mc::net::kPlayServerboundCommandSuggestion) {
        return handle_play_command_suggestion(conn_index, packet, out, runtime, why);
    }

    if (packet.id == mc::net::kPlayServerboundCustomPayload) {
        bool handled = false;
        if (!receive_plugin_payload(runtime.slot, packet, handled, why)) return false;
        if (handled) return true;
    }

    if (packet.id == kPlayRecipeBookSettings || packet.id == kPlayRecipeBookSeen) {
        RecipeBookAction action;
        if (!decode_recipe_book_action(packet, action)) {
            why = "play: invalid recipe book packet payload";
            return false;
        }
        if (runtime.registered && runtime.player_java_registered && runtime.recipe_book_restore_ok) {
            player_registry_recipe_book_action(runtime.player_java_entity_id,
                                                packet.id == kPlayRecipeBookSettings, action);
        }
        return true;
    }

    if (packet.id == kPlayAdvancementTab) {
        std::string_view tab_id;
        if (!decode_advancement_tab(packet, tab_id)) {
            why = "play: invalid advancement tab packet payload";
            return false;
        }
        if (!tab_id.empty() && runtime.registered && runtime.player_java_registered) {
            player_registry_request_advancement_tab(runtime.player_java_entity_id, tab_id);
        }
        return true;
    }

    // 其余合法 serverbound 包：安全忽略（不假装实现玩法包），每个 ID 首次记录，
    // 并在断线清理时汇总总数。包括 Player Loaded / Client Tick End / Pong /
    // Custom Payload / swing / player_input 等真实客户端高频包。
    // （move_* 已由上面的 handle_play_move 真正处理，不再走忽略分支。）
    ++runtime.ignored_packets;
    if (runtime.first_log(packet.id)) {
        const bool benign = packet.id == mc::net::kPlayServerboundPlayerLoaded ||
                            packet.id == mc::net::kPlayServerboundClientTickEnd ||
                            packet.id == mc::net::kPlayServerboundPong ||
                            packet.id == mc::net::kPlayServerboundCustomPayload;
        log_net("play conn=%llu ignore %s packet id=%s (%zu bytes; log first time only)",
                static_cast<unsigned long long>(conn_index),
                benign ? "benign" : "unimplemented", packet_id_text(packet.id).c_str(),
                packet.length);
    }
    // fix-recv-more：Player Loaded(0x2B) 的**语义**照旧（benign：本运行时没有
    // hasClientLoaded 闸门），但标记必须每次都置位（旧实现在 first_log 内，重复包
    // 不再置位 —— 无实际影响，属完整性修复）。
    if (packet.id == mc::net::kPlayServerboundPlayerLoaded) {
        runtime.got_player_loaded = true;
    }
    return true;
    } catch (const std::exception& e) {
        log_net("play conn=%llu EXCEPTION in play packet handler id=%s: %s -> closing "
                "connection (host stays alive, other connections unaffected)",
                static_cast<unsigned long long>(conn_index),
                packet_id_text(packet.id).c_str(), e.what());
        why = std::string("play: C++ exception in packet handler: ") + e.what();
        return false;
    } catch (...) {
        log_net("play conn=%llu EXCEPTION in play packet handler id=%s: non-standard C++ "
                "exception -> closing connection (host stays alive, other connections "
                "unaffected)",
                static_cast<unsigned long long>(conn_index),
                packet_id_text(packet.id).c_str());
        why = "play: non-standard C++ exception in packet handler";
        return false;
    }
}

// ---------------------------------------------------------------------------
//  P2-01：网络配置读取（进程启动时读一次，连接线程只读）
//
//  宿主（native/src/host/main.cpp，本任务写域外）已先写环境变量再构造 Acceptor：
//    MCCHAJIAN_ONLINE_MODE       = "true"/"false"（server.properties online-mode）
//    MCCHAJIAN_SERVER_PROPS      = server.properties 路径
//    MCCHAJIAN_NET_PROFILE       = 可选，性能计时日志
//    MCCHAJIAN_COMPRESSION_THRESHOLD = 可选，覆盖 network-compression-threshold
//    MCCHAJIAN_SESSION_SERVER    = 可选，会话校验端点覆盖（私有认证源/测试）
// ---------------------------------------------------------------------------
bool env_flag(const char* name) {
    const char* value = std::getenv(name);
    if (value == nullptr) {
        return false;
    }
    return std::strcmp(value, "1") == 0 || std::strcmp(value, "true") == 0 ||
           std::strcmp(value, "TRUE") == 0 || std::strcmp(value, "yes") == 0;
}

std::int32_t parse_int_text(const char* text, bool& ok) {
    ok = false;
    if (text == nullptr || *text == '\0') {
        return 0;
    }
    char* end = nullptr;
    const long parsed = std::strtol(text, &end, 10);
    if (end == text) {
        return 0;
    }
    if (*end != '\0' && *end != '\r' && *end != '\n' && *end != ' ' && *end != '\t') {
        return 0;
    }
    if (parsed < -1 || parsed > 2147483647L) {
        return 0;
    }
    ok = true;
    return static_cast<std::int32_t>(parsed);
}

// 从 server.properties 读一个整型键（文件缺失/键不存在/值非法 → fallback，
// 不静默改成别的语义）。用于 network-compression-threshold（-1 = 禁用）与
// P-perf4-H2 的 network-compression-level。
std::int32_t read_int_property(const char* path, const char* key, std::int32_t fallback) {
    if (path == nullptr || *path == '\0') {
        return fallback;
    }
    std::FILE* file = std::fopen(path, "rb");
    if (file == nullptr) {
        return fallback;
    }
    std::int32_t result = fallback;
    char line[512];
    bool found = false;
    while (!found && std::fgets(line, sizeof(line), file) != nullptr) {
        char* cursor = line;
        while (*cursor == ' ' || *cursor == '\t') {
            ++cursor;
        }
        if (*cursor == '#' || *cursor == '!') {
            continue;
        }
        const std::size_t key_len = std::strlen(key);
        if (key_len == 0U || std::strncmp(cursor, key, key_len) != 0) {
            continue;
        }
        cursor += key_len;
        while (*cursor == ' ' || *cursor == '\t') {
            ++cursor;
        }
        if (*cursor != '=' && *cursor != ':') {
            continue;
        }
        ++cursor;
        while (*cursor == ' ' || *cursor == '\t') {
            ++cursor;
        }
        bool ok = false;
        const std::int32_t value = parse_int_text(cursor, ok);
        if (ok) {
            result = value;
            found = true;
        }
    }
    std::fclose(file);
    return result;
}

}  // namespace

bool play_change_world_difficulty(std::int32_t difficulty) {
    return change_world_difficulty(difficulty);
}

bool play_change_world_spawn(PlayWorldSpawn spawn) {
    // Level.isInSpawnableBounds and LevelData.RespawnData.of (1.21.11).
    if (spawn.x < -30000000 || spawn.x >= 30000000 ||
        spawn.z < -30000000 || spawn.z >= 30000000 ||
        spawn.y < -20000000 || spawn.y >= 20000000 ||
        !std::isfinite(spawn.yaw) || !std::isfinite(spawn.pitch)) return false;
    spawn.yaw = std::fmod(spawn.yaw, 360.0F);
    if (spawn.yaw >= 180.0F) spawn.yaw -= 360.0F;
    if (spawn.yaw < -180.0F) spawn.yaw += 360.0F;
    spawn.pitch = std::clamp(spawn.pitch, -90.0F, 90.0F);

    std::lock_guard guard(g_spawn_broadcast_mutex);
    if (spawn == play_world_spawn()) return true;
    WriteBuffer frame;
    append_world_spawn(frame, spawn);
    play_store_world_spawn(spawn);
    (void)broadcast_play_world_frame(frame);
    return true;
}

// P-perf4-H4：在线 PLAY 连接数（公共只读入口；0 时发送方可跳过 Java 侧拷贝/组帧）。
std::size_t play_slots_count() noexcept {
    return play_slot_count_fast();
}

// /setidletimeout：玩家空闲踢出阈值（分钟；0 = 关闭）；连接线程每 ≤200ms 读取一次。
namespace {
std::atomic<int> g_idle_timeout_minutes{0};
} // namespace

void set_idle_timeout_minutes(int minutes) noexcept {
    g_idle_timeout_minutes.store(minutes > 0 ? minutes : 0, std::memory_order_relaxed);
}

int idle_timeout_minutes() noexcept {
    return g_idle_timeout_minutes.load(std::memory_order_relaxed);
}

// /fillbiome：群系覆盖变更后通知所有在线连接重发已发送区块。
void play_request_chunk_resync_all() noexcept {
    for (const PlaySlotPtr& slot : play_slots_snapshot_all()) {
        if (slot) {
            slot->chunk_resync_requested.store(true, std::memory_order_release);
        }
    }
}

void managed_placement_enable(bool enabled, bool break_enabled) noexcept {
    std::lock_guard<std::mutex> guard(managed_placement_mutex);
    managed_placement_enabled.store(enabled, std::memory_order_release);
    managed_break_enabled.store(break_enabled, std::memory_order_release);
    if (!enabled && !break_enabled) {
        managed_placements.clear();
        managed_placement_queued.store(false, std::memory_order_release);
    }
}

bool managed_placement_pending() noexcept {
    return managed_placement_queued.load(std::memory_order_acquire);
}

static bool apply_managed_break(const ManagedPlacement& request, int decision,
                                mc::containers::Snapshot&& snapshot) {
    if (decision == 0 || mc::containers::block_generation(request.store, request.position) !=
            snapshot.revision) return false;
    const auto [x, y, z] = request.position;
    const auto revision = snapshot.revision;
    mc_itemdrop_batch drops;
    if (decision == 2) {
        std::array<mc_itemdrop_batch_entry, 2 * mc::containers::kMaxSlots + 1> entries;
        std::uint32_t size = 0;
        // round 140：doTileDrops=false —— managed 容器破坏路径同样只抑制容器本体掉落；
        // 下方容器内容物条目照常加入（vanilla：containers still drop contents, not themselves）。
        const bool tile_drops =
            mc::net::g_do_tile_drops.load(std::memory_order_relaxed);
        if (!request.creative && tile_drops) {
            const auto block_item = inventory_network_item_id_of_state(static_cast<int>(request.before));
            if (block_item <= 0) return false;
            entries[size++] = {block_item, 1, nullptr, 0};
        } else if (!request.creative) {
            log_net_hot("managed break: block item drop SUPPRESSED by doTileDrops=false "
                        "pos=(%d,%d,%d) state=%u (container contents still drop)",
                        x, y, z, static_cast<unsigned>(request.before));
        }
        // Reserve the *actual* component patches ahead of the block CAS. If a stack
        // cannot be represented in the drop pool, leave the block and its NBT intact.
        StoredWindow encoded;
        encoded.storage = snapshot;
        if (!encode_stored_window(encoded)) return false;
        for (int i = 0; i < snapshot.slot_count; ++i) {
            const auto& stack = snapshot.slots[static_cast<std::size_t>(i)];
            if (stack.count <= 0) continue;
            const int item_id = furnace_item_id_by_name(stack.id.c_str());
            if (item_id <= 0) return false;
            const auto& patch = encoded.patches[i];
            const auto size_bytes = static_cast<std::uint32_t>(stack.payload.empty() ? 0 : patch.size());
            constexpr int max_count = static_cast<int>(MC_ITEMDROP_MAX_STACK);
            for (int remaining = stack.count; remaining > 0; remaining -= max_count) {
                if (size == entries.size()) return false;
                entries[size++] = {item_id, std::min(remaining, max_count),
                                   size_bytes ? patch.data() : nullptr, size_bytes};
            }
        }
        if (drops.reserve(x + 0.5, y + 0.25, z + 0.5, entries.data(), size) != MC_ITEMDROP_OK) {
            return false;
        }
    }
    if (mc::containers::apply_block(request.store, request.position, request.before, 0,
            revision, nullptr, request.chest ? &*request.chest : nullptr) != mc::containers::Status::ok)
        return false;
    drops.publish();
    return true;
}

static void publish_managed_block(const ManagedPlacement& request) {
    const auto [x, y, z] = request.position;
    play_light_mark_change(x, y, z, request.before, request.after);
    (void)broadcast_play_block_update(x, y, z, request.after);
    if (request.chest && request.chest->neighbor) {
        const auto& other = *request.chest->neighbor;
        const auto [ox, oy, oz] = other.position;
        (void)broadcast_play_block_update(ox, oy, oz, other.after);
    }
}

void managed_placement_drain(ManagedPlacementDecision decide, ManagedBreakDecision decide_break,
                             ManagedBreakNotification after_break, ManagedReadyDecision ready,
                             void* context) {
    std::vector<ManagedPlacement> batch;
    {
        std::lock_guard<std::mutex> guard(managed_placement_mutex);
        batch.swap(managed_placements);
        managed_placement_queued.store(false, std::memory_order_release);
    }
    for (auto& request : batch) {
        const auto slot = play_slot_by_entity(request.entity_id);
        auto* store = mc_store_current();
        if (!slot || slot->plugin_closed.load(std::memory_order_acquire) || store == nullptr) {
            continue;
        }
        const auto [x, y, z] = request.position;
        if (request.after == 0) {
            bool removed = false;
            if (decide_break && store == request.store &&
                play_store_read_block(store, x, y, z) == request.before &&
                mc::containers::block_generation(store, request.position) == request.generation) {
                try {
                    mc::containers::Snapshot before;
                    const auto kind = mc::containers::kind_of_state(request.before);
                    if (mc::containers::read(store, request.position, kind, before) ==
                            mc::containers::Status::ok &&
                        (request.generation == 0 || request.generation == before.revision) &&
                        (!mc::containers::chest_kind(kind) || mc::containers::preview_chest_action(
                            store, request.position, request.before, request.after, request.chest.emplace()))) {
                        const int decision = decide_break(context, x, y, z,
                            static_cast<int>(request.before), request.entity_id, request.creative);
                        if (!slot->plugin_closed.load(std::memory_order_acquire)) {
                            removed = apply_managed_break(request, decision, std::move(before));
                        }
                    }
                } catch (const std::exception& e) {
                    log_net_hot("managed break failed: %s", e.what());
                }
            }
            if (removed) {
                publish_managed_block(request);
                if (after_break) after_break(context);
            } else {
                WriteBuffer correction;
                append_play_block_update(correction, x, y, z, play_store_read_block(store, x, y, z));
                (void)play_slot_send_frame(slot, correction);
            }
            continue;
        }
        // 第 147 轮（round 109）：Java 玩家/背包未就绪时延迟重试（最多 40 tick；不派发
        // 事件、不静默回滚、不先发 correction）；只有仍失败才回滚 + 记录阶段。
        if (ready != nullptr && !ready(context, request.entity_id)) {
            if (request.ready_waits < 40) {
                ++request.ready_waits;
                const int waits = request.ready_waits;
                const int eid = request.entity_id;
                bool requeued = false;
                {
                    std::lock_guard<std::mutex> guard(managed_placement_mutex);
                    if (managed_placement_enabled.load(std::memory_order_relaxed) &&
                        managed_placements.size() < 64) {
                        managed_placements.push_back(std::move(request));
                        managed_placement_queued.store(true, std::memory_order_release);
                        requeued = true;
                    }
                }
                if (requeued) {
                    if (waits == 1 || waits % 10 == 0) {
                        log_net_hot("managed placement deferred: player/inventory not ready "
                                    "(wait=%d/40) pos=(%d,%d,%d) entity=%d",
                                    waits, x, y, z, eid);
                    }
                    continue;
                }
                log_net_hot("managed placement FAILED: not ready and queue full/disabled "
                            "pos=(%d,%d,%d) entity=%d", x, y, z, eid);
                correct_managed_placement(slot, request.position,
                                          play_store_read_block(store, x, y, z),
                                          request.sequence);
                continue;
            }
            log_net_hot("managed placement FAILED: player/inventory not ready after %d waits "
                        "pos=(%d,%d,%d) entity=%d", request.ready_waits, x, y, z,
                        static_cast<int>(request.entity_id));
            correct_managed_placement(slot, request.position,
                                      play_store_read_block(store, x, y, z), request.sequence);
            continue;
        }
        bool committed = false;
        const bool state_ok = decide && store == request.store &&
            play_store_read_block(store, x, y, z) == request.before &&
            mc::containers::block_generation(store, request.position) == request.generation &&
            // 在 tick 排到本事件时才看邻格，同批连续放置的第二个箱子才能看见第一个。
            (!request.chest || mc::containers::preview_chest_action(store, request.position,
                request.before, request.after, *request.chest));
        bool event_ok = false;
        if (state_ok) {
            event_ok = decide(context, x, y, z, static_cast<int>(request.before),
                static_cast<int>(request.after), request.entity_id,
                inventory_place_item_id(request.held_preview), request.face,
                inventory_place_remaining(request.held_preview));
            if (event_ok && !slot->plugin_closed.load(std::memory_order_acquire)) {
                committed = commit_managed_item(request);
            }
        }
        // 第 147 轮（round 109）：事件已通过但 commit 失败（进服/物品同步边界等瞬态）→
        // 延迟重试一次（不重复派发事件）；仍失败则回滚 + 诊断日志。
        bool commit_requeued = false;
        if (!committed && event_ok && !request.commit_retried && slot &&
            !slot->plugin_closed.load(std::memory_order_acquire)) {
            request.commit_retried = true;
            const int eid = request.entity_id;
            {
                std::lock_guard<std::mutex> guard(managed_placement_mutex);
                if (managed_placement_enabled.load(std::memory_order_relaxed) &&
                    managed_placements.size() < 64) {
                    managed_placements.push_back(std::move(request));
                    managed_placement_queued.store(true, std::memory_order_release);
                    commit_requeued = true;
                }
            }
            if (commit_requeued) {
                log_net_hot("managed placement commit deferred (retry once): "
                            "pos=(%d,%d,%d) entity=%d", x, y, z, eid);
                continue;
            }
        }
        if (committed) {
            publish_managed_block(request);
            WriteBuffer ack;
            append_play_block_changed_ack(ack, request.sequence);
            (void)play_slot_send_frame(slot, ack);
            if (!request.creative) {
                (void)inventory_sync_slot_to_player(request.entity_id,
                    inventory_place_slot(request.held_preview), "managed placement");
            }
        } else {
            // 第 147 轮（round 109）：托管放置失败不再静默——记录阶段（stale / 事件取消 /
            // Java commit 拒绝）与重试计数，便于区分真实取消与进服竞态。
            log_net_hot("managed placement FAILED: pos=(%d,%d,%d) before=%u after=%u "
                        "entity=%d item=%d face=%d count=%d seq=%d stage=%s "
                        "(state_ok=%d event_ok=%d closed=%d ready_waits=%d commit_retried=%d)",
                        x, y, z, static_cast<unsigned>(request.before),
                        static_cast<unsigned>(request.after), static_cast<int>(request.entity_id),
                        inventory_place_item_id(request.held_preview), static_cast<int>(request.face),
                        inventory_place_remaining(request.held_preview),
                        static_cast<int>(request.sequence),
                        !state_ok ? "stale" : (!event_ok ? "cancelled-or-not-ready" : "commit"),
                        state_ok ? 1 : 0, event_ok ? 1 : 0,
                        slot->plugin_closed.load(std::memory_order_acquire) ? 1 : 0,
                        request.ready_waits, request.commit_retried ? 1 : 0);
            correct_managed_placement(slot, request.position, play_store_read_block(store, x, y, z),
                                      request.sequence);
        }
    }
}

void play_plugin_channels(std::unordered_set<std::string> incoming) {
    PluginChannels next;
    for (const auto& key : incoming) {
        if (key.size() <= kMaxStringBytes && key.find(':') != key.npos &&
            valid_plugin_identifier(key) && key != kRegisterPluginChannel &&
            key != kUnregisterPluginChannel) next.insert(key);
    }
    auto& state = plugin_messages();
    std::lock_guard<std::mutex> publish(state.advertise_mutex);
    PluginChannels added;
    PluginChannels removed;
    {
        std::lock_guard<std::mutex> lock(state.mutex);
        for (const auto& key : next) if (!state.incoming.contains(key)) added.insert(key);
        for (const auto& key : state.incoming) if (!next.contains(key)) removed.insert(key);
        state.incoming.swap(next);
        g_plugin_incoming.store(!state.incoming.empty(), std::memory_order_release);
    }
    if ((!added.empty() || !removed.empty()) && play_slots_count() != 0) {
        const auto slots = play_slots_snapshot_all();
        send_plugin_advertisement(slots, kUnregisterPluginChannel, removed);
        send_plugin_advertisement(slots, kRegisterPluginChannel, added);
    }
}

std::vector<std::string> play_plugin_listening_channels(std::int32_t entity_id) {
    const auto slot = play_slot_by_entity(entity_id);
    if (!slot) return {};
    std::lock_guard<std::mutex> lock(slot->write_mutex);
    if (slot->plugin_closed.load(std::memory_order_acquire) || !slot->plugin_channels) return {};
    return {slot->plugin_channels->begin(), slot->plugin_channels->end()};
}

bool play_plugin_send(std::int32_t entity_id, const std::string& channel,
                      const std::uint8_t* bytes, std::size_t size) {
    if (entity_id <= 0 || channel.size() > kMaxStringBytes ||
        !valid_plugin_identifier(channel) || (size != 0 && bytes == nullptr) ||
        size > kPlayClientboundCustomPayloadMax) return false;
    const auto slot = play_slot_by_entity(entity_id);
    if (!slot) return false;
    std::lock_guard<std::mutex> lock(slot->write_mutex);
    if (slot->closed || slot->plugin_closed.load(std::memory_order_acquire) ||
        !slot->plugin_channels || !slot->plugin_channels->contains(channel)) return false;
    // Own the frame through compression/encryption and socket write. Do not retain up to 1 MiB
    // in a long-lived thread-local buffer for this optional path.
    WriteBuffer frame;
    frame.reserve(size + channel.size() + 9);
    append_custom_payload_frame(frame, channel, bytes, size);
    return play_slot_append(slot, frame.data(), frame.size(), false);
}

bool play_plugin_messages_pending() noexcept {
    return g_plugin_pending.load(std::memory_order_acquire);
}

void play_plugin_messages_drain(PlayPluginMessageHandler handler, void* ctx) {
    auto& state = plugin_messages();
    for (std::size_t i = 0; i < kPluginDrainBudget; ++i) {
        PendingPluginMessage msg;
        {
            std::lock_guard<std::mutex> lock(state.mutex);
            if (state.inbox.empty()) return;
            msg = std::move(state.inbox.front());
            state.inbox.pop_front();
            --msg.owner->plugin_pending;
            g_plugin_pending.store(!state.inbox.empty(), std::memory_order_release);
        }
        if (msg.owner->plugin_closed.load(std::memory_order_acquire)) continue;
        if (msg.channel == kRegisterPluginChannel || msg.channel == kUnregisterPluginChannel) {
            if (!msg.bytes.empty()) {
                apply_client_plugin_channels(msg.owner, msg.channel == kRegisterPluginChannel,
                    std::string_view(reinterpret_cast<const char*>(msg.bytes.data()), msg.bytes.size()));
            }
        } else if (handler != nullptr) {
            handler(ctx, msg.owner->entity_id, msg.channel, msg.bytes.data(), msg.bytes.size());
        }
    }
}

void play_plugin_messages_stop() {
    auto& state = plugin_messages();
    std::lock_guard<std::mutex> publish(state.advertise_mutex);
    std::lock_guard<std::mutex> lock(state.mutex);
    for (const auto& msg : state.inbox) --msg.owner->plugin_pending;
    state.inbox.clear();
    state.incoming.clear();
    g_plugin_pending.store(false, std::memory_order_release);
    g_plugin_incoming.store(false, std::memory_order_release);
}

// ---------------------------------------------------------------------------
//  P0：命令子系统**真实可用性探测**（play_state.cpp 的
//  play_command_dispatch_available 委托到这里；JNI 解析在本 TU）。
//
//  返回 true = JVM 已创建且 com.mcchajian.rt.command.CommandBridge.executeFromNetwork
//  (JLjava/lang/String;)Ljava/lang/String; 可解析（命令可以在 tick 线程真实分发）。
//  返回 false = 不可用，why 填**当前**真实原因（JVM 未创建 / 类缺失 / 方法缺失 /
//  Attach 失败）—— 不再是改造前的过时文案。
//
//  结果缓存：首次解析后 available 命中只剩一次 load（acquire）；JVM 未创建时允许
//  下一次重试，因此"宿主起点即探测一次、JVM 起来后自动变成 true"。
// ---------------------------------------------------------------------------
bool play_command_bridge_probe(std::string* why) {
    CommandBridgeJni& jni = command_bridge_jni();
    if (command_bridge_ensure()) {
        if (why != nullptr) {
            *why =
                "命令子系统已就绪：com.mcchajian.rt.command.CommandBridge.executeFromNetwork"
                "(JLjava/lang/String;)Ljava/lang/String; 已解析；命令在 tick 线程经 "
                "SimpleCommandMap 真实分发（内置执行器 + 插件命令 + 权限检查）";
        }
        return true;
    }
    if (why != nullptr) {
        *why = jni.unavailable_reason.empty()
                   ? "命令执行通道未就绪：FindClass/GetStaticMethodID 失败且未记录原因"
                   : jni.unavailable_reason;
    }
    return false;
}

// ---------------------------------------------------------------------------
//  P1-05：Java → C++ PLAY 发包（唯一接线点）
//
//  Java 侧把 Component 编码成 774 网络 NBT 字节，本函数只负责「加帧 + 写到连接」，
//  不做任何语义解析 —— 这样 Java 的 Adventure 语义与 C++ 的帧格式各自单一真源。
//
//  target_entity_id: 0 = 广播给所有 PLAY 连接；>0 = 只发给该 entity_id 的连接。
//  线程：任意线程可调用（快照 + 每槽 write_mutex）。
//  返回：实际写出成功的连接数。
// ---------------------------------------------------------------------------
void play_broadcast_block_frames(const WriteBuffer& frames) {
    // 不绕过每条连接的写锁、关闭检查和逐帧压缩。
    (void)broadcast_play_world_frame(frames);
}

// B2：只发给当前维度 == dimension 的 PLAY 连接（方块更新按维度隔离）。
void play_broadcast_block_frames_dim(const WriteBuffer& frames, int dimension) {
    if (frames.empty()) return;
    if (dimension < 0 || dimension > 2) {
        (void)broadcast_play_world_frame(frames);
        return;
    }
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    for (const PlaySlotPtr& slot : slots) {
        if (!slot || slot->closed.load(std::memory_order_acquire) ||
            slot->write_failed.load(std::memory_order_acquire)) {
            continue;
        }
        if (slot->dimension.load(std::memory_order_acquire) != dimension) continue;
        (void)play_slot_send_frame(slot, frames);
    }
}

// 仅在一次光照广播内复用压缩后的完整帧。每次 deflate 完成后流都会重置，
// 不共享连接缓冲、握手状态或密文。调用期间 frame 不变，按原顺序逐连接加锁。
static std::uint64_t broadcast_large_light(const std::vector<PlaySlotPtr>& slots,
                                           const WriteBuffer& frame) {
    // 共享压缩结果只依赖 threshold/level，用独立压缩器在 tick 线程编码一次；
    // 每个连接的加密/发送由 writer 线程按 outbox 顺序完成。未加密且配置相同的连接
    // 共用同一份已压缩字节；其它连接回退为原始帧（writer 按各自 codec 编码）。
    std::map<std::pair<std::int32_t, std::int32_t>,
             std::shared_ptr<const std::vector<std::uint8_t>>> groups;
    std::uint64_t sent = 0;
    for (const auto& slot : slots) {
        if (!slot || slot->closed.load(std::memory_order_acquire) ||
            slot->write_failed.load(std::memory_order_acquire)) {
            continue;
        }
        if (!slot->shared_compress_ok) {
            if (play_slot_send_frame(slot, frame)) ++sent;
            continue;
        }
        const auto key = std::make_pair(slot->codec_threshold, slot->codec_level);
        auto found = groups.find(key);
        if (found == groups.end()) {
            PacketCompressor compressor;
            compressor.set_threshold(key.first);
            compressor.set_level(key.second);
            std::vector<std::uint8_t> encoded;
            std::string err;
            if (!compressor.encode(frame.data(), frame.size(), encoded, err)) {
                log_net("net codec: encode failed: %s", err.c_str());
                if (play_slot_send_frame(slot, frame)) ++sent;
                continue;
            }
            auto shared = std::make_shared<const std::vector<std::uint8_t>>(std::move(encoded));
            found = groups.emplace(key, std::move(shared)).first;
        }
        if (play_slot_send_encoded(slot, found->second)) ++sent;
    }
    return sent;
}

std::uint64_t play_send_encoded_packet_dim(int dimension, std::int32_t packet_id,
                                           const std::uint8_t* payload,
                                           std::size_t payload_len) {
    if (packet_id < 0 || payload == nullptr || payload_len == 0) return 0;
    if (dimension < 0 || dimension > 2) {
        return play_send_encoded_packet(0, packet_id, payload, payload_len);
    }
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    if (slots.empty()) return 0;
    std::uint64_t sent = 0;
    for (const PlaySlotPtr& slot : slots) {
        if (!slot || slot->closed.load(std::memory_order_acquire) ||
            slot->write_failed.load(std::memory_order_acquire)) {
            continue;
        }
        if (slot->dimension.load(std::memory_order_acquire) != dimension) continue;
        WriteBuffer frame;
        packet_append(frame, packet_id, payload, payload_len);
        if (play_slot_send_frame(slot, frame)) ++sent;
    }
    return sent;
}

std::uint64_t play_send_encoded_packet(std::int32_t target_entity_id,
                                       std::int32_t packet_id,
                                       const std::uint8_t* payload,
                                       std::size_t payload_len) {
    if (packet_id < 0 || payload == nullptr || payload_len == 0) {
        return 0;
    }
    // P-perf4-H4：0 连接快路 —— 无 PLAY 连接时直接返回 0，不构造帧、不拷贝 payload。
    if (play_slots_count() == 0) {
        return 0;
    }
    // P-perf4-H4：thread-local 帧缓冲 —— 每次调用不再构造/扩容 WriteBuffer
    // （原实现每消息一次堆分配 + 一次 payload 拷贝）。
    static thread_local WriteBuffer frame;
    frame.clear();
    packet_append(frame, packet_id, payload, payload_len);
    // 单播快路：按 entity_id 直接查槽（1 个 shared_ptr），不再做全员快照 + 扫描。
    if (target_entity_id > 0) {
        const PlaySlotPtr slot = play_slot_by_entity(target_entity_id);
        if (!slot) {
            return 0;
        }
        return play_slot_send_frame(slot, frame) ? 1 : 0;
    }
    // 广播仍需全员快照（包含发送者自己）。
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    if (packet_id == 0x2F && payload_len >= kLargeFrameFastLevelBytes && slots.size() > 1) {
        static const bool lite = [] {
            const char* value = std::getenv("ASTRIUM_LITE");
            return value && std::strcmp(value, "1") == 0;
        }();
        if (lite) return broadcast_large_light(slots, frame);
    }
    std::uint64_t sent = 0;
    for (const PlaySlotPtr& slot : slots) {
        if (play_slot_send_frame(slot, frame)) {
            ++sent;
        }
    }
    return sent;
}

// ---------------------------------------------------------------------------
//  端口解析
// ---------------------------------------------------------------------------
std::uint16_t resolve_port(int argc, char** argv, std::uint16_t fallback) {
    auto parse_port = [](const char* text) -> long {
        if (text == nullptr || *text == '\0') {
            return -1;
        }
        char* end = nullptr;
        const long value = std::strtol(text, &end, 10);
        if (end == text || (end != nullptr && *end != '\0') || value < 0 || value > 65535) {
            return -1;
        }
        return value;
    };

    long from_argv = -1;
    for (int i = 1; i < argc && argv != nullptr; ++i) {
        const char* arg = argv[i];
        if (arg == nullptr) {
            continue;
        }
        if (std::strcmp(arg, "--net-port") == 0 && i + 1 < argc) {
            from_argv = parse_port(argv[i + 1]);
            ++i;
        } else if (std::strncmp(arg, "--net-port=", 11) == 0) {
            from_argv = parse_port(arg + 11);
        }
        if (from_argv >= 0) {
            break;
        }
    }
    if (from_argv >= 0) {
        return static_cast<std::uint16_t>(from_argv);
    }

    const long from_env = parse_port(std::getenv("MC_NET_PORT"));
    if (from_env >= 0) {
        return static_cast<std::uint16_t>(from_env);
    }
    return fallback;
}

// ---------------------------------------------------------------------------
//  Acceptor
// ---------------------------------------------------------------------------
Acceptor::Acceptor(std::uint16_t port, StatusConfig status, std::string bind_ip)
    : status_(std::move(status)), port_(port), bind_ip_(std::move(bind_ip)) {
    // P2-01：配置只读一次（宿主先写 env 再构造，连接线程只读）。
    online_mode_ = env_flag("MCCHAJIAN_ONLINE_MODE");
    net_profile_ = env_flag("MCCHAJIAN_NET_PROFILE");
    compression_threshold_ = kDefaultCompressionThreshold;
    compression_level_ = kDefaultCompressionLevel;
    const char* props_path = std::getenv("MCCHAJIAN_SERVER_PROPS");
    if (props_path != nullptr) {
        compression_threshold_ = read_int_property(
            props_path, "network-compression-threshold", compression_threshold_);
        // P-perf4-H2：zlib 级别（1-9，默认 1）；越界/非法按默认处理（clamp 后仍合法）。
        compression_level_ =
            read_int_property(props_path, "network-compression-level", compression_level_);
    }
    const char* threshold_override = std::getenv("MCCHAJIAN_COMPRESSION_THRESHOLD");
    if (threshold_override != nullptr) {
        bool ok = false;
        const std::int32_t value = parse_int_text(threshold_override, ok);
        if (ok) {
            compression_threshold_ = value;
        }
    }
    const char* level_override = std::getenv("MCCHAJIAN_COMPRESSION_LEVEL");
    if (level_override != nullptr) {
        bool ok = false;
        const std::int32_t value = parse_int_text(level_override, ok);
        if (ok) {
            compression_level_ = value;
        }
    }
    // clamp 到 [1, 9]（zlib 合法级别；越界值不静默丢弃，钳到最近合法值）。
    if (compression_level_ < kMinCompressionLevel) {
        compression_level_ = kMinCompressionLevel;
    } else if (compression_level_ > kMaxCompressionLevel) {
        compression_level_ = kMaxCompressionLevel;
    }
    const char* session_override = std::getenv("MCCHAJIAN_SESSION_SERVER");
    if (session_override != nullptr && session_override[0] != '\0') {
        session_server_ = session_override;
    }

    // 可选：进程内密码学/压缩自检（env MCCHAJIAN_NET_SELFTEST=1）。
    // 默认不跑（不影响 43 行默认输出与启动耗时）；结果逐项打印，失败不静默。
    if (env_flag("MCCHAJIAN_NET_SELFTEST")) {
        std::string report;
        const bool ok = mc::net::net_selftest(report);
        std::printf("[net-selftest] RESULT: %s\n", ok ? "PASS" : "FAIL");
        std::printf("%s", report.c_str());
        std::fflush(stdout);
    }
}

Acceptor::Acceptor(std::uint16_t port, std::shared_ptr<const legacy340::World> world,
                   StatusConfig status)
    : status_(std::move(status)), port_(port), bind_ip_("127.0.0.1"),
      legacy_world_(std::move(world)) {
    if (!legacy_world_) {
        throw std::invalid_argument("legacy 1.12.2 listener requires a validated world");
    }
    status_.version_name = "1.12.2";
    status_.protocol = legacy340::kProtocolVersion;
    compression_threshold_ = -1;
}

Acceptor::Acceptor(std::uint16_t port, std::shared_ptr<const modern778::Preview> preview,
                   StatusConfig status, std::int32_t max_sessions)
    : status_(std::move(status)), port_(port), bind_ip_("127.0.0.1"),
      modern_preview_(std::move(preview)) {
    if (!modern_preview_) {
        throw std::invalid_argument("26.4 listener requires validated registry and world data");
    }
    if (max_sessions < 1 || max_sessions > modern778::kMaxPreviewSessions) {
        throw std::invalid_argument("Invalid 26.4 preview session capacity");
    }
    status_.version_name = "26.4";
    status_.protocol = modern778::kProtocolVersion;
    status_.max_players = max_sessions;
    compression_threshold_ = -1;
}

Acceptor::~Acceptor() {
    stop();
}

bool Acceptor::start(std::string& err) {
    if (running_.load(std::memory_order_acquire)) {
        err = "acceptor: already running";
        return false;
    }
    if (accept_thread_.joinable()) {
        err = "acceptor: previous accept thread still joinable (call stop first)";
        return false;
    }

    // P2-01：online-mode=true 需要 RSA-1024 服务器密钥对。生成失败直接拒绝启动
    // （绝不静默降级成离线登录 —— 否则未认证连接会被当成正版玩家）。
    if (online_mode_) {
        rsa_ = std::make_unique<mc::net::RsaKeyPair>();
        std::string key_err;
        if (!rsa_->generate(key_err)) {
            rsa_.reset();
            err = "acceptor: online-mode=true but RSA key generation failed: " + key_err;
            return false;
        }
        log_net("P2-01 net codec: online_mode=1 compression_threshold=%d "
                "compression_level=%d session_server=%s rsa=RSA-1024(bcrypt)",
                compression_threshold_, compression_level_, session_server_.c_str());
    } else {
        log_net("P2-01 net codec: online_mode=0 (offline login) compression_threshold=%d "
                "compression_level=%d",
                compression_threshold_, compression_level_);
    }

#if defined(_WIN32)
    if (!wsa_started_.exchange(true, std::memory_order_acq_rel)) {
        WSADATA wsa_data{};
        const int rc = ::WSAStartup(MAKEWORD(2, 2), &wsa_data);
        if (rc != 0) {
            wsa_started_.store(false, std::memory_order_release);
            err = "acceptor: WSAStartup failed (code " + std::to_string(rc) + ")";
            return false;
        }
    }
#endif

    const socket_type listen_socket = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (!socket_valid(listen_socket)) {
#if defined(_WIN32)
        (void)::WSACleanup();
        wsa_started_.store(false, std::memory_order_release);
#endif
        err = "acceptor: socket() failed (code " + std::to_string(socket_error()) + ")";
        return false;
    }

    auto fail = [&](const char* what) {
        const int code = socket_error();
        close_socket(listen_socket);
#if defined(_WIN32)
        (void)::WSACleanup();
        wsa_started_.store(false, std::memory_order_release);
#endif
        err = std::string("acceptor: ") + what + " failed (code " + std::to_string(code) + ")";
        return false;
    };

    (void)set_reuse_addr(listen_socket);

    sockaddr_in address{};
    address.sin_family = AF_INET;
    address.sin_addr.s_addr = htonl(INADDR_ANY);
    if (!bind_ip_.empty() && ::inet_pton(AF_INET, bind_ip_.c_str(), &address.sin_addr) != 1) {
        (void)fail("bind address");
        err = "acceptor: invalid IPv4 bind address: " + bind_ip_;
        return false;
    }
    address.sin_port = htons(port_);
    if (::bind(listen_socket, reinterpret_cast<const sockaddr*>(&address),
               static_cast<socklen_type>(sizeof(address))) != 0) {
        return fail("bind");
    }
    if (::listen(listen_socket, SOMAXCONN) != 0) {
        return fail("listen");
    }

    sockaddr_in bound{};
    socklen_type bound_length = static_cast<socklen_type>(sizeof(bound));
    if (::getsockname(listen_socket, reinterpret_cast<sockaddr*>(&bound), &bound_length) == 0) {
        port_ = ntohs(bound.sin_port);
    }

    listen_socket_ = to_handle(listen_socket);
    running_.store(true, std::memory_order_release);
    // fix-potion-equip：opt-in 性能基线（MCCHAJIAN_EXT_BENCH=1）。默认只读一次 env
    // 即返回；基准前后快照/还原 ext 侧车，不污染运行期状态。
    ext_bench_if_requested();
    // H-1：热路径日志刷线程随 acceptor 生命周期启停（幂等；反复构造/析构安全）。
    hot_log_queue().start();
    accept_thread_ = std::thread(&Acceptor::accept_loop, this);
    log_net("listening on %s:%u (protocol=%d version=\"%s\")",
            bind_ip_.empty() ? "0.0.0.0" : bind_ip_.c_str(),
            static_cast<unsigned>(port_), status_.protocol, status_.version_name.c_str());
    err.clear();
    return true;
}

void Acceptor::stop() noexcept {
    const bool was_running = running_.exchange(false, std::memory_order_acq_rel);
    if (!was_running && !accept_thread_.joinable()) {
        close_socket(to_socket(listen_socket_));
        listen_socket_ = kInvalidSocketHandle;
        // 已是停止态也要收尾：把热日志刷线程停掉并上报（保证退出不丢明细）。
        hot_log_queue().shutdown();
        hot_log_report_stats();
        return;
    }
    if (accept_thread_.joinable()) {
        accept_thread_.join();
    }
    {
        std::lock_guard<std::mutex> guard(clients_mutex_);
        for (const std::uintptr_t handle : clients_) {
            shutdown_socket(to_socket(handle));
        }
    }
    {
        std::unique_lock<std::mutex> lock(clients_mutex_);
        const bool drained = idle_cv_.wait_for(
            lock, std::chrono::seconds(5), [this] { return active_clients_ == 0; });
        if (!drained) {
            log_net("stop: %zu client thread(s) still active after 5s",
                    active_clients_);
        }
    }
    close_socket(to_socket(listen_socket_));
    listen_socket_ = kInvalidSocketHandle;
#if defined(_WIN32)
    if (wsa_started_.exchange(false, std::memory_order_acq_rel)) {
        (void)::WSACleanup();
    }
#endif
    // H-1：所有连接线程已归零后再停刷线程（队列里剩余行在 join 前刷完，退出不丢）。
    hot_log_queue().shutdown();
    hot_log_report_stats();
}

// ---------------------------------------------------------------------------
//  世界时间 / 天气接线（实现说明见 acceptor.h）
//
//  线程模型（硬约束）：
//    · 本文件三个公开方法**只允许宿主 tick 线程**调用；
//    · mc_worldtime 不进入 Acceptor 长期状态 —— 每次调用读成 PlayWorldSnapshot
//      值拷贝，连接线程只能通过 world_snapshot() 拿到这份拷贝；
//    · 广播写 socket 走 play_slot_send_frame()（每连接 write_mutex），与连接
//      线程自己的 KeepAlive/区块写互斥，帧边界不会交织。
// ---------------------------------------------------------------------------
void Acceptor::set_world_state(const struct mc_worldtime* world_time) {
    if (world_time == nullptr) {
        return;
    }
    PlayWorldSnapshot snapshot = make_world_snapshot(*world_time);
    initialize_play_weather_levels(snapshot);
    {
        std::lock_guard<std::mutex> guard(world_mutex_);
        world_snapshot_ = snapshot;
        world_ready_ = true;
    }
    // 建立同步/天气基线：这里**不广播**（通常在监听刚启动、还没有 PLAY 连接时
    // 调用）。下一次 tick_world 起按 should_sync 的 20 tick 节奏开始发 Set Time。
    world_last_sync_ticks_ = mc_worldtime_ticks(world_time);
    world_last_change_seq_ = mc_worldtime_change_seq(world_time);
    log_net("world state: game_time=%lld day_time=%lld tick_day_time=%d weather_known=%d "
            "raining=%d thundering=%d (snapshot ready, no broadcast)",
            static_cast<long long>(snapshot.game_time), static_cast<long long>(snapshot.day_time),
            snapshot.daylight_cycle ? 1 : 0, snapshot.weather_known ? 1 : 0,
            snapshot.raining ? 1 : 0, snapshot.thundering ? 1 : 0);
}

// Furnace block-entity tick: advance tracked furnace-family block entities, broadcast
// lit block updates, and push Container Set Data(0x13) / output resync (0x12) to players
// that currently have the matching furnace window open.  Tick thread only; the open
// window identity is a small mutex-guarded copy on PlaySlot.
static void play_furnace_tick() {
    auto* store = mc_store_current();
    if (store == nullptr) return;
    std::vector<mc::containers::FurnaceTickChange> changes;
    if (mc::containers::tick_furnaces(store, changes) <= 0) return;
    const auto slots = play_slots_snapshot_all();
    for (const auto& change : changes) {
        // Furnace item/timer changes change the analog output; refresh adjacent comparators.
        mc_redstone_notify_container_change(change.position.x, change.position.y,
                                            change.position.z);
        if (change.lit_changed) {
            (void)broadcast_play_block_update(change.position.x, change.position.y,
                                              change.position.z, change.block_state);
        }
        if (slots.empty()) continue;
        StoredWindow view;
        view.storage = change.snapshot;
        const bool encoded = encode_stored_window(view);
        if (change.lit_changed || change.slots_changed) {
            log_net_hot("furnace tick: pos=(%d,%d,%d) lit %d->%d cook %d/%d->%d/%d "
                        "slots_changed=%d block_state=%u",
                        change.position.x, change.position.y, change.position.z,
                        change.before_timers.lit_time_remaining,
                        change.snapshot.timers.lit_time_remaining,
                        change.before_timers.cooking_time_spent,
                        change.before_timers.cooking_total_time,
                        change.snapshot.timers.cooking_time_spent,
                        change.snapshot.timers.cooking_total_time,
                        change.slots_changed ? 1 : 0, change.block_state);
        }
        for (const auto& slot : slots) {
            if (!slot) continue;
            std::int32_t window_id = 0, wx = 0, wy = 0, wz = 0, state = 1;
            {
                std::lock_guard<std::mutex> guard(slot->furnace_window_mutex);
                window_id = slot->furnace_window_id;
                wx = slot->furnace_window_x;
                wy = slot->furnace_window_y;
                wz = slot->furnace_window_z;
                state = slot->furnace_window_state;
            }
            if (window_id == 0 || wx != change.position.x || wy != change.position.y ||
                wz != change.position.z) {
                continue;
            }
            // The tick thread has no connection-local InventoryEntityScope; pin the
            // target player explicitly or the snapshot would read the default player.
            const InventoryEntityScope scope(slot->entity_id);
            mc::net::PlayInventoryItem inventory[mc::net::kPlayInventorySyncSlots];
            const bool inv_ok = inventory_read_snapshot(inventory);
            WriteBuffer frame;
            if (change.slots_changed && encoded && inv_ok) {
                append_stored_window(frame, slot->entity_id, window_id, state, view,
                                     inventory);
            }
            const auto& before = change.before_timers;
            const auto& after = change.snapshot.timers;
            if (after.lit_time_remaining != before.lit_time_remaining) {
                mc::net::append_play_container_set_data(frame, window_id, 0,
                                                        after.lit_time_remaining);
            }
            if (after.lit_total_time != before.lit_total_time) {
                mc::net::append_play_container_set_data(frame, window_id, 1,
                                                        after.lit_total_time);
            }
            if (after.cooking_time_spent != before.cooking_time_spent) {
                mc::net::append_play_container_set_data(frame, window_id, 2,
                                                        after.cooking_time_spent);
            }
            if (after.cooking_total_time != before.cooking_total_time) {
                mc::net::append_play_container_set_data(frame, window_id, 3,
                                                        after.cooking_total_time);
            }
            if (frame.size() > 0) {
                (void)play_slot_send_frame(slot, frame);
            }
        }
    }
}

// task-190 容器扩展 tick：hopper 传输 / dispenser·dropper 触发；把变更转成
// 比较器刷新通知、方块状态 0x08 广播与方块更新/红石通知（tick 线程；无容器时零成本）。
static void play_container_tick() {
    auto* store = mc_store_current();
    if (store == nullptr) return;
    std::vector<mc::containers::ContainerTickChange> changes;
    if (mc::containers::tick_containers(store, changes) <= 0) return;
    for (const auto& change : changes) {
        if (change.block_changed) {
            // 漏斗投料和玩家共用事件 1500；概率未中也有音效，但没有方块/红石变化。
            const auto& p = change.block_position;
            const int level = mc::compost::level(change.block_old_state);
            if (level >= 0 && level < 7) {
                const bool raised = change.block_new_state != change.block_old_state;
                broadcast_menu_level_event(p, 1500, raised ? 1 : 0);
                if (!raised) continue;
            }
            (void)mc_world_updates_notify(p.x, p.y, p.z, change.block_old_state,
                                          change.block_new_state);
            mc_redstone_on_world_change(p.x, p.y, p.z, change.block_old_state,
                                        change.block_new_state);
            (void)broadcast_play_block_update(p.x, p.y, p.z, change.block_new_state);
            continue;
        }
        if (change.slots_changed) {
            mc_redstone_notify_container_change(change.position.x, change.position.y,
                                                change.position.z);
        }
        if (change.state_changed) {
            (void)broadcast_play_block_update(change.position.x, change.position.y,
                                              change.position.z, change.block_state);
        }
    }
}

// ---------------------------------------------------------------------------
//  B1c：每 tick 生存结算（效果 + 环境 + 自然回血）。只在有在线玩家时运行；
//  无玩家时一次 empty 判断返回（零输出、零成本）。所有扣血/回血都以 C++ 实体池
//  与 Java 真实状态为源，不伪造数值；环境伤害经 Set Health(0x66) + Damage Event
//  (0x19) + Entity Event(0x22, hurt=2) 同步，死亡由 player_death_watch_tick 发 0x42。
// ---------------------------------------------------------------------------
struct SurvivalTrack {
    std::uint64_t next_regen = 0;
    std::uint64_t next_poison = 0;
    std::uint64_t next_wither = 0;
    std::uint64_t next_starve = 0;
    std::uint64_t next_fire = 0;
    std::uint64_t next_lava = 0;
    std::uint64_t next_drown = 0;
    std::uint64_t next_void = 0;
    std::uint64_t next_natural = 0;
    std::uint64_t next_stats = 0;
    int air = 300;
    int food = 20;
    double last_x = 0.0;
    double last_y = 0.0;
    double last_z = 0.0;
    double fall = 0.0;
    bool has_last = false;
    // B2：传送门驻留计时（80 tick = 4 s 切维度）与维度切换代次。
    int portal_ticks = 0;
    std::uint32_t dim_epoch = 0;
    std::uint64_t fall_damage_count = 0;
    std::uint64_t env_damage_count = 0;
};

std::unordered_map<std::int32_t, SurvivalTrack>& survival_tracks() {
    static std::unordered_map<std::int32_t, SurvivalTrack> tracks;
    return tracks;
}

std::string survival_block_name(mc_chunk_store* store, int x, int y, int z) {
    if (store == nullptr) return {};
    const std::uint32_t state = mc::net::play_store_read_block(store, x, y, z);
    const auto block = mc_reg_block_of_state_exact(state);
    const char* name = block < mc_reg_block_count() ? mc_reg_block_name(block) : nullptr;
    return name != nullptr ? std::string(name) : std::string();
}

bool survival_is_water(const std::string& n) {
    return n == "water" || n == "bubble_column" || n == "flowing_water";
}

bool survival_is_lava(const std::string& n) {
    return n == "lava" || n == "flowing_lava";
}

bool survival_is_fire(const std::string& n) {
    return n == "fire" || n == "soul_fire";
}

bool survival_is_solid(const std::string& n) {
    if (n.empty() || n == "air" || n == "cave_air" || n == "void_air" ||
        survival_is_water(n) || survival_is_lava(n) || survival_is_fire(n)) {
        return false;
    }
    return true;
}

// 回血后同步 Set Health(0x66)：读取 Java 真实状态（血量已从 C++ 池直读），不伪造数值。
void survival_sync_health(const PlaySlotPtr& slot, const char* why) {
    if (!slot) return;
    PlayPlayerState stats;
    std::string text;
    std::string stats_why;
    if (!play_player_stats_via_bridge(slot->entity_id, text, stats_why) ||
        !parse_player_state_text(text, stats, stats_why)) {
        return;
    }
    mc::net::WriteBuffer frame;
    mc::net::append_play_set_health(frame, stats.health, stats.food, stats.saturation);
    (void)play_slot_send_frame(slot, frame);
    log_net_hot("play survival heal: player=%d %s health=%.2f food=%d", slot->entity_id, why,
                static_cast<double>(stats.health), stats.food);
}

// 对玩家施加一次环境/效果伤害：C++ 池扣血 → Set Health + Damage Event + Hurt 事件。
void survival_apply_damage(const PlaySlotPtr& slot, int pool_slot, double amount, int dtype,
                           const char* cause, double resistance_mult) {
    if (!slot || pool_slot < 0 || !(amount > 0.0)) return;
    const double before = mc_entity_health(pool_slot);
    if (!(before > 0.0)) return;
    const double mult = std::max(0.0, std::min(1.0, resistance_mult));
    const double dmg = amount * mult;
    const double after = std::max(0.0, before - dmg);
    mc_entity_set_health(pool_slot, after);
    PlayPlayerState stats;
    std::string text;
    std::string why;
    const bool stats_ok = play_player_stats_via_bridge(slot->entity_id, text, why) &&
                          parse_player_state_text(text, stats, why);
    mc::net::WriteBuffer frame;
    if (stats_ok) {
        mc::net::append_play_set_health(frame, stats.health, stats.food, stats.saturation);
    } else {
        mc::net::append_play_set_health(frame, static_cast<float>(after), 20, 5.0f);
    }
    mc::net::append_play_damage_event(frame, slot->entity_id, dtype, 0, 0);
    mc::net::append_play_entity_status(frame, slot->entity_id, 2 /* hurt */);
    (void)play_slot_send_frame(slot, frame);
    if (after <= 0.0) {
        auto& watch = player_death_watch()[slot->entity_id];
        watch.last_attacker_id = 0;
        watch.last_attacker_name.clear();
    }
    log_net_hot("play survival damage: player=%d cause=%s dmg=%.2f (mult=%.2f) health "
                "%.2f -> %.2f type=%d", slot->entity_id, cause, dmg, mult, before, after,
                dtype);
}

void survival_tick() {
    const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
    if (slots.empty()) {
        if (!survival_tracks().empty()) survival_tracks().clear();
        return;
    }
    const std::uint64_t now = mcchajian::bridge::hot::host_tick(mc_bridge_current());
    mc_ext_state* const ext = mcchajian::bridge::hot::ext_state();
    mc_chunk_store* const store = mc_store_current();
    auto& tracks = survival_tracks();
    for (const PlaySlotPtr& slot : slots) {
        if (!slot || slot->entity_id <= 0) continue;
        const std::int32_t entity_id = slot->entity_id;
        SurvivalTrack& t = tracks[entity_id];
        // 模式：Java 版本化回同步优先；创造/旁观免疫环境与效果伤害。
        std::int32_t gm = slot->gamemode;
        const std::int64_t packed = server_sync_pull_gamemode(entity_id);
        if (packed >= 0) {
            const std::int32_t version = static_cast<std::int32_t>((packed >> 8) & 0x7FFFFFFF);
            const std::int32_t pulled = static_cast<std::int32_t>(packed & 0xFF);
            if (version > 0 && pulled >= 0 && pulled <= 3) {
                gm = pulled;
                slot->gamemode = pulled;
            }
        }
        const int pool_slot = host_player_slot(entity_id);
        if (pool_slot < 0) continue;
        const bool dead = mc_entity_is_dead(pool_slot) == 1;
        double health = mc_entity_health(pool_slot);
        if (dead || !(health > 0.0) || gm == 1 || gm == 3) {
            t.next_regen = t.next_poison = t.next_wither = t.next_starve = 0;
            t.next_fire = t.next_lava = t.next_drown = t.next_void = t.next_natural = 0;
            t.air = 300;
            t.fall = 0.0;
            t.has_last = false;
            continue;
        }
        const int pdim = slot->dimension.load(std::memory_order_acquire);
        mc_chunk_store* pstore = mc_store_dimension_store(pdim);
        if (pstore == nullptr) pstore = store;
        // 维度切换后重置位置基准/摔落/传送门/环境状态（否则跨维度坐标差会误算成摔落）。
        {
            const std::uint32_t epoch = slot->dimension_epoch.load(std::memory_order_acquire);
            if (t.dim_epoch != epoch) {
                t.dim_epoch = epoch;
                t.has_last = false;
                t.fall = 0.0;
                t.portal_ticks = 0;
                t.air = 300;
                t.next_fire = t.next_lava = t.next_drown = t.next_void = 0;
                t.next_regen = t.next_poison = t.next_wither = t.next_starve = 0;
                t.next_natural = 0;
                t.next_stats = 0;
            }
        }
        const PlayPosition pos = play_slot_position(slot);
        const int bx = static_cast<int>(std::floor(pos.x));
        const int by = static_cast<int>(std::floor(pos.y));
        const int bz = static_cast<int>(std::floor(pos.z));
        const std::string feet = survival_block_name(pstore, bx, by, bz);
        const std::string head = survival_block_name(pstore, bx, by + 1, bz);
        const std::string below = survival_block_name(pstore, bx, by - 1, bz);
        // ---- B2：下界传送门旅行（站在 nether_portal 中 4 s = 80 tick）----
        // ---- 第 137 轮（round 104）：末地传送门旅行（站在 end_portal 中 2 s = 40 tick）----
        //   主世界端门 → 末地固定平台 (0.5,100,2.5)（含返回门 (0,100,0)）；末地返回门 →
        //   离开主世界时记录的端门位置（end_return_*，通常是要塞端门中心），40 tick 冷却。
        {
            const bool in_nether_portal = (feet == "nether_portal" || head == "nether_portal");
            const bool in_end_portal = (feet == "end_portal" || head == "end_portal");
            const std::int32_t cooldown = slot->portal_cooldown_until.load(std::memory_order_acquire);
            const bool ready = cooldown <= static_cast<std::int32_t>(now) &&
                !slot->portal_travel_pending.load(std::memory_order_acquire);
            bool handled = false;
            if (in_nether_portal && !in_end_portal && (pdim == 0 || pdim == 1) && ready) {
                handled = true;
                t.portal_ticks += 1;
                if (t.portal_ticks >= 80) {
                    const int dest_dim = pdim == 0 ? 1 : 0;
                    mc_chunk_store* dstore = mc_store_dimension_store(dest_dim);
                    if (dstore != nullptr) {
                        double tx = pdim == 0 ? pos.x / 8.0 : pos.x * 8.0;
                        double ty = pos.y;
                        double tz = pdim == 0 ? pos.z / 8.0 : pos.z * 8.0;
                        double ox = 0.0, oy = 0.0, oz = 0.0;
                        mc_store_set_thread_current(dstore);
                        const bool ok = ensure_portal_in_store(
                            dstore, dest_dim, static_cast<int>(std::floor(tx)),
                            static_cast<int>(std::floor(ty)),
                            static_cast<int>(std::floor(tz)), &ox, &oy, &oz);
                        mc_store_set_thread_current(nullptr);
                        if (ok) {
                            slot->portal_target_dim.store(dest_dim, std::memory_order_relaxed);
                            slot->portal_target_x = ox;
                            slot->portal_target_y = oy;
                            slot->portal_target_z = oz;
                            slot->portal_cooldown_until.store(
                                static_cast<std::int32_t>(now + 200), std::memory_order_release);
                            slot->portal_travel_pending.store(true, std::memory_order_release);
                            log_net_hot("play portal travel requested: player=%d %s -> %s "
                                        "pos=(%.2f,%.2f,%.2f) -> (%.2f,%.2f,%.2f) [80 ticks]",
                                        entity_id, pdim == 0 ? "overworld" : "the_nether",
                                        dest_dim == 1 ? "the_nether" : "overworld", pos.x,
                                        pos.y, pos.z, ox, oy, oz);
                        } else {
                            log_net("play portal travel failed: player=%d no safe portal in "
                                    "destination %s", entity_id,
                                    dest_dim == 1 ? "the_nether" : "overworld");
                        }
                        t.portal_ticks = 0;
                    }
                }
            } else if (in_end_portal && !in_nether_portal && (pdim == 0 || pdim == 2) && ready) {
                handled = true;
                t.portal_ticks += 1;
                if (t.portal_ticks >= 40) {
                    const int dest_dim = pdim == 0 ? 2 : 0;
                    mc_chunk_store* dstore = mc_store_dimension_store(dest_dim);
                    if (dstore != nullptr) {
                        double ox = 0.0, oy = 0.0, oz = 0.0;
                        bool ok = false;
                        mc_store_set_thread_current(dstore);
                        if (dest_dim == 2) {
                            // 记录主世界端门位置，供末地返回门回到原地。
                            slot->end_return_x = pos.x;
                            slot->end_return_y = pos.y;
                            slot->end_return_z = pos.z;
                            slot->end_return_valid.store(true, std::memory_order_release);
                            ok = ensure_end_arrival_platform(dstore, &ox, &oy, &oz);
                            if (!ok) slot->end_return_valid.store(false, std::memory_order_release);
                        } else if (slot->end_return_valid.load(std::memory_order_acquire)) {
                            ox = slot->end_return_x;
                            oy = slot->end_return_y;
                            oz = slot->end_return_z;
                            ok = true;
                        }
                        mc_store_set_thread_current(nullptr);
                        if (ok) {
                            slot->portal_target_dim.store(dest_dim, std::memory_order_relaxed);
                            slot->portal_target_x = ox;
                            slot->portal_target_y = oy;
                            slot->portal_target_z = oz;
                            // 端门冷却 40 tick（2 s）：到达末地平台/回到要塞端门后 2 s 内不重复
                            // 触发；玩家可走出端门；避免 200 tick 长冷却挡住末地返回门即时使用。
                            slot->portal_cooldown_until.store(
                                static_cast<std::int32_t>(now + 40), std::memory_order_release);
                            slot->portal_travel_pending.store(true, std::memory_order_release);
                            if (dest_dim == 0) {
                                slot->end_return_valid.store(false, std::memory_order_release);
                            }
                            log_net("play end portal travel requested: player=%d %s -> %s "
                                    "pos=(%.2f,%.2f,%.2f) -> (%.2f,%.2f,%.2f) [40 ticks]",
                                    entity_id, pdim == 0 ? "overworld" : "the_end",
                                    dest_dim == 2 ? "the_end" : "overworld", pos.x, pos.y,
                                    pos.z, ox, oy, oz);
                        } else {
                            log_net("play end portal travel failed: player=%d %s -> %s "
                                    "(no arrival platform / no recorded return portal)",
                                    entity_id, pdim == 0 ? "overworld" : "the_end",
                                    dest_dim == 2 ? "the_end" : "overworld");
                        }
                        t.portal_ticks = 0;
                    }
                }
            }
            if (!handled) {
                t.portal_ticks = 0;
            }
        }
        const bool feet_water = survival_is_water(feet) || survival_is_water(head);
        const bool feet_lava = survival_is_lava(feet) || survival_is_lava(head);
        const bool feet_fire = survival_is_fire(feet) || survival_is_fire(head);
        const bool ground = survival_is_solid(below);
        const SurvivalEffects fx = survival_collect_effects(ext, now, entity_id);
        const double resistance = fx.resistance >= 0
            ? std::max(0.2, 1.0 - 0.2 * static_cast<double>(fx.resistance + 1))
            : 1.0;

        // 每秒刷新一次 Java 真实食物值（饥饿/自然回血数据源）。
        if (t.next_stats <= now) {
            PlayPlayerState stats;
            std::string text;
            std::string why;
            if (play_player_stats_via_bridge(entity_id, text, why) &&
                parse_player_state_text(text, stats, why)) {
                t.food = stats.food;
            }
            t.next_stats = now + 20;
        }

        // ---- 效果：再生 / 中毒 / 凋零 ----
        if (fx.regeneration >= 0) {
            const std::uint64_t interval = 50ull >> std::min<std::uint32_t>(static_cast<std::uint32_t>(fx.regeneration), 5u);
            if (t.next_regen == 0) t.next_regen = now + interval;
            if (now >= t.next_regen) {
                if (health < 20.0) {
                    mc_entity_set_health(pool_slot, std::min(20.0, health + 1.0));
                    health = mc_entity_health(pool_slot);
                    survival_sync_health(slot, "regeneration");
                }
                t.next_regen = now + interval;
            }
        } else {
            t.next_regen = 0;
        }
        if (fx.poison >= 0) {
            const std::uint64_t interval = 25ull >> std::min<std::uint32_t>(static_cast<std::uint32_t>(fx.poison), 5u);
            if (t.next_poison == 0) t.next_poison = now + interval;
            if (now >= t.next_poison) {
                if (health > 1.0) {
                    const double dmg = std::min(1.0, health - 1.0);
                    survival_apply_damage(slot, pool_slot, dmg, 27 /* magic */, "poison", 1.0);
                    health = mc_entity_health(pool_slot);
                }
                t.next_poison = now + interval;
            }
        } else {
            t.next_poison = 0;
        }
        if (fx.wither >= 0) {
            const std::uint64_t interval = 40ull >> std::min<std::uint32_t>(static_cast<std::uint32_t>(fx.wither), 5u);
            if (t.next_wither == 0) t.next_wither = now + interval;
            if (now >= t.next_wither) {
                survival_apply_damage(slot, pool_slot, 1.0, 48 /* wither */, "wither", 1.0);
                health = mc_entity_health(pool_slot);
                t.next_wither = now + interval;
            }
        } else {
            t.next_wither = 0;
        }

        // ---- 自然回血 / 饥饿 ----
        if (t.food >= 18 && health < 20.0) {
            if (t.next_natural == 0) t.next_natural = now + 80;
            if (now >= t.next_natural) {
                mc_entity_set_health(pool_slot, std::min(20.0, health + 1.0));
                health = mc_entity_health(pool_slot);
                survival_sync_health(slot, "natural");
                t.next_natural = now + 80;
            }
        } else {
            t.next_natural = 0;
        }
        if (t.food <= 0 && health > 1.0) {
            if (t.next_starve == 0) t.next_starve = now + 80;
            if (now >= t.next_starve) {
                survival_apply_damage(slot, pool_slot, 1.0, 40 /* starve */, "starve", 1.0);
                health = mc_entity_health(pool_slot);
                t.next_starve = now + 80;
            }
        } else {
            t.next_starve = 0;
        }

        // ---- 摔落伤害（按真实位置变化累计；落地结算，水/传送重置） ----
        if (!t.has_last) {
            t.last_x = pos.x;
            t.last_y = pos.y;
            t.last_z = pos.z;
            t.has_last = true;
            t.fall = 0.0;
        } else {
            const double dx = std::abs(pos.x - t.last_x);
            const double dz = std::abs(pos.z - t.last_z);
            const double dy = pos.y - t.last_y;
            const bool teleported = dx > 8.0 || dz > 8.0 || dy > 8.0;
            if (teleported || feet_water || feet_lava) {
                t.fall = 0.0;
            } else if (dy < -0.001) {
                t.fall += -dy;
            } else if (dy > 0.001) {
                t.fall = 0.0;  // 上升（跳起/台阶）重新累计
            }
            if (ground && !feet_water && t.fall > 0.0) {
                double safe = 3.0;
                if (fx.jump_boost >= 0) safe += static_cast<double>(fx.jump_boost + 1);
                if (fx.slow_falling >= 0) safe = 1.0e9;
                const double dmg = std::floor(t.fall - safe);
                if (dmg >= 1.0) {
                    ++t.fall_damage_count;
                    survival_apply_damage(slot, pool_slot, dmg, 10 /* fall */, "fall",
                                          resistance);
                    health = mc_entity_health(pool_slot);
                    log_net_hot("play survival fall: player=%d distance=%.2f safe=%.1f "
                                "dmg=%.0f -> health=%.2f", entity_id, t.fall, safe, dmg,
                                health);
                }
                t.fall = 0.0;
            }
            t.last_x = pos.x;
            t.last_y = pos.y;
            t.last_z = pos.z;
        }

        // ---- 溺水（空气 300 tick；耗尽后每 20 tick 2 点伤害；水下呼吸/含水重置） ----
        if (feet_water) {
            if (fx.water_breathing >= 0) {
                t.air = 300;
                t.next_drown = 0;
            } else {
                t.air -= 1;
                if (t.air <= 0) {
                    if (t.next_drown == 0) t.next_drown = now + 20;
                    if (now >= t.next_drown) {
                        survival_apply_damage(slot, pool_slot, 2.0, 6 /* drown */, "drown",
                                              1.0);
                        health = mc_entity_health(pool_slot);
                        t.next_drown = now + 20;
                    }
                }
            }
        } else {
            t.air = std::min(300, t.air + 5);
            t.next_drown = 0;
        }

        // ---- 火焰 / 岩浆（火抗免疫；水/岩浆重置节奏） ----
        if (feet_fire && fx.fire_resistance < 0) {
            if (t.next_fire == 0) t.next_fire = now + 10;
            if (now >= t.next_fire) {
                survival_apply_damage(slot, pool_slot, 1.0, 21 /* in_fire */, "fire",
                                      resistance);
                health = mc_entity_health(pool_slot);
                t.next_fire = now + 10;
            }
        } else {
            t.next_fire = 0;
        }
        if (feet_lava && fx.fire_resistance < 0) {
            if (t.next_lava == 0) t.next_lava = now + 10;
            if (now >= t.next_lava) {
                survival_apply_damage(slot, pool_slot, 4.0, 24 /* lava */, "lava",
                                      resistance);
                health = mc_entity_health(pool_slot);
                t.next_lava = now + 10;
            }
        } else {
            t.next_lava = 0;
        }
        if (feet_water) {
            t.next_fire = 0;
            t.next_lava = 0;
        }

        // ---- 虚空 ----
        if (pos.y < -70.0) {
            if (t.next_void == 0) t.next_void = now + 10;
            if (now >= t.next_void) {
                survival_apply_damage(slot, pool_slot, 4.0, 32 /* out_of_world */, "void",
                                      1.0);
                health = mc_entity_health(pool_slot);
                t.next_void = now + 10;
            }
        } else {
            t.next_void = 0;
        }
    }
    // 离线玩家回收（避免长进程持续累积）。
    for (auto it = tracks.begin(); it != tracks.end();) {
        if (!play_slot_by_entity(it->first)) {
            it = tracks.erase(it);
        } else {
            ++it;
        }
    }
}

// ---------------------------------------------------------------------------
//  B2：维度切换（连接线程执行）：Respawn(0x50) + Sync Position(0x46) + Health/XP/
//  Abilities + world spawn，随后按新维度 store 重发整个视距的 Level Chunk With Light
//  （Chunk Batch Start → 0x2C × N → Finished）。目标坐标由 tick/传送门或
//  /execute in ... run tp 写入 slot->portal_target_*。
// ---------------------------------------------------------------------------
bool perform_dimension_switch(std::uint64_t conn_index, PlayRuntime& runtime,
                              int target_dim, double x, double y, double z,
                              std::string& why) {
    if (runtime.slot == nullptr || !runtime.has_session) {
        why = "dimension switch without slot/session";
        return false;
    }
    if (target_dim < 0 || target_dim > 2) {
        why = "invalid target dimension";
        return false;
    }
    mc_chunk_store* target_store = mc_store_dimension_store(target_dim);
    if (target_store == nullptr) {
        why = "target dimension store not attached";
        return false;
    }
    const int old_dim = runtime.dimension;
    if (!(std::isfinite(x) && std::isfinite(y) && std::isfinite(z)) ||
        std::fabs(x) > 30000000.0 || std::fabs(z) > 30000000.0 || y < -100.0 || y > 400.0) {
        why = "invalid dimension target position";
        return false;
    }
    mc_store_set_thread_current(target_store);
    const mc::net::PlayPosition old_pos = play_slot_position(runtime.slot);
    const float yaw = old_pos.yaw;
    const float pitch = old_pos.pitch;

    mc::net::PlayRespawnInfo info;
    info.gamemode = runtime.gamemode;
    info.hashed_seed = runtime.session.hashed_seed;
    info.is_flat = runtime.session.is_flat;
    info.sea_level = mc::net::play_join_game_sea_level(runtime.session);
    info.dimension = target_dim;
    info.portal_cooldown = 0;
    mc::net::PlaySession sync_session = runtime.session;
    sync_session.teleport_id = runtime.next_teleport_id;
    sync_session.start_x = x;
    sync_session.start_y = y;
    sync_session.start_z = z;
    sync_session.start_yaw = yaw;
    sync_session.start_pitch = pitch;

    PlayPlayerState stats;
    std::string stats_text;
    std::string stats_why;
    const bool stats_ok = play_player_stats_via_bridge(runtime.slot->entity_id, stats_text,
                                                       stats_why) &&
                          parse_player_state_text(stats_text, stats, stats_why);

    mc::net::WriteBuffer frame;
    frame.reserve(200);
    if (!mc::net::append_play_respawn(frame, info, why)) return false;
    if (!mc::net::append_play_sync_position(frame, sync_session, why)) return false;
    if (stats_ok) {
        mc::net::append_play_set_health(frame, stats.health, stats.food, stats.saturation);
        mc::net::append_play_set_experience(frame, stats.experience_progress,
                                            stats.experience_level,
                                            stats.total_experience);
    }
    std::uint8_t ability_flags = 0;
    float flying_speed = 0.0F;
    float walking_speed = 0.0F;
    play_abilities_for_gamemode(runtime.gamemode, ability_flags, flying_speed, walking_speed);
    if (runtime.gamemode != 3) {
        ability_flags &= static_cast<std::uint8_t>(~mc::net::kPlayAbilitiesFlying);
    }
    mc::net::append_play_player_abilities(frame, ability_flags, flying_speed, walking_speed);
    runtime.ability_flags = ability_flags;
    {
        std::lock_guard guard(g_spawn_broadcast_mutex);
        append_world_spawn(frame, play_world_spawn());
        if (!play_slot_send_frame(runtime.slot, frame)) {
            why = "dimension respawn frame send failed";
            return false;
        }
    }
    runtime.next_teleport_id = sync_session.teleport_id + 1;

    mc::net::PlayPosition np;
    np.x = x;
    np.y = y;
    np.z = z;
    np.yaw = yaw;
    np.pitch = pitch;
    np.on_ground = true;
    np.eye_height = mc::net::kPlayEyeHeightStanding;
    runtime.dimension = target_dim;
    runtime.session.dimension = target_dim;
    runtime.session.start_x = x;
    runtime.session.start_y = y;
    runtime.session.start_z = z;
    runtime.session.start_yaw = yaw;
    runtime.session.start_pitch = pitch;
    runtime.session.center_cx = block_to_chunk_coord(x);
    runtime.session.center_cz = block_to_chunk_coord(z);
    runtime.position = np;
    play_slot_set_position(runtime.slot, np);
    runtime.slot->dimension.store(target_dim, std::memory_order_release);
    runtime.slot->dimension_epoch.fetch_add(1, std::memory_order_acq_rel);
    runtime.slot->track_force_resync.store(true, std::memory_order_release);
    (void)player_registry_on_move(runtime.slot->entity_id, x, y, z, yaw, pitch);
    const std::uint64_t moved_others = broadcast_play_position(runtime.slot, np);

    // 全量区块（新维度 store）：中心变更 + 视距内全部坐标。
    const int ncx = runtime.session.center_cx;
    const int ncz = runtime.session.center_cz;
    const std::int32_t vd = runtime.chunk_view.view_distance;
    mc::net::PlayChunkDelta delta;
    delta.removed.clear();
    delta.added = mc::net::play_chunk_view_coordinates(ncx, ncz, vd);
    runtime.chunk_view.center_cx = ncx;
    runtime.chunk_view.center_cz = ncz;
    ++runtime.chunk_view_updates;
    if (!send_play_chunk_delta(conn_index, runtime, true, delta, why)) {
        return false;
    }
    mc::net::play_chunk_view_reset(runtime.chunk_view, ncx, ncz, vd);

    // 跨维度可见性：给本人与其它玩家补发 Remove Entities（同维度过滤见 track_fanout）。
    {
        const std::vector<PlaySlotPtr> slots = play_slots_snapshot_all();
        std::vector<std::int32_t> others;
        for (const PlaySlotPtr& o : slots) {
            if (o && o != runtime.slot && o->entity_id > 0) others.push_back(o->entity_id);
        }
        if (!others.empty()) {
            mc::net::WriteBuffer rm;
            mc::net::append_play_remove_entities(rm, others.data(), others.size());
            (void)play_slot_send_frame(runtime.slot, rm);
        }
        mc::net::WriteBuffer rmself;
        mc::net::append_play_remove_entities(rmself, &runtime.slot->entity_id, 1);
        for (const PlaySlotPtr& o : slots) {
            if (o && o != runtime.slot) (void)play_slot_send_frame(o, rmself);
        }
    }
    ++runtime.dimension_switches;
    log_net("play conn=%llu DIMENSION SWITCH: %s -> %s pos=(%.2f,%.2f,%.2f) "
            "Respawn(0x%X) + Sync Position(0x%X) teleportId=%d + full chunks=%zu + "
            "Teleport Entity(0x%X)->%llu other player(s) [switches=%llu]",
            static_cast<unsigned long long>(conn_index),
            mc::net::play_dimension_name(old_dim), mc::net::play_dimension_name(target_dim),
            x, y, z, static_cast<unsigned>(mc::net::kPlayClientboundRespawn),
            static_cast<unsigned>(mc::net::kPlayClientboundSyncPosition),
            sync_session.teleport_id, delta.added.size(),
            static_cast<unsigned>(mc::net::kPlayClientboundTeleportEntity),
            static_cast<unsigned long long>(moved_others),
            static_cast<unsigned long long>(runtime.dimension_switches));
    return true;
}

extern "C" int mc_play_player_dimension(int entity_id) {
    if (entity_id <= 0) return -1;
    const PlaySlotPtr slot = play_slot_by_entity(entity_id);
    if (!slot) return -1;
    return slot->dimension.load(std::memory_order_acquire);
}

// B2：Java 命令（/execute in <dimension> run tp）→ 请求连接线程执行维度切换。
// 在 Java tick 线程调用：写目标连接 PlaySlot 的 pending 字段；连接线程 ≤200ms 消费。
// 返回 1 = 已登记；0 = 玩家不在线/参数非法/维度 store 未挂载。
extern "C" int mc_play_request_dimension_tp(int entity_id, int dimension, double x,
                                            double y, double z) {
    if (entity_id <= 0 || dimension < 0 || dimension > 2) return 0;
    if (!(std::isfinite(x) && std::isfinite(y) && std::isfinite(z))) return 0;
    if (std::fabs(x) > 30000000.0 || std::fabs(z) > 30000000.0 || y < -100.0 || y > 400.0) {
        return 0;
    }
    const PlaySlotPtr slot = play_slot_by_entity(entity_id);
    if (!slot) return 0;
    if (mc_store_dimension_store(dimension) == nullptr) return 0;
    slot->portal_target_dim.store(dimension, std::memory_order_relaxed);
    slot->portal_target_x = x;
    slot->portal_target_y = y;
    slot->portal_target_z = z;
    // 显式 /execute in tp 不设传送门冷却（否则回到主世界后立刻走回传送门会被 10s 冷却挡住）。
    slot->portal_cooldown_until.store(0, std::memory_order_relaxed);
    slot->portal_travel_pending.store(true, std::memory_order_release);
    log_net("play command dimension tp requested: player=%d -> %s pos=(%.2f,%.2f,%.2f)",
            entity_id, mc::net::play_dimension_name(dimension), x, y, z);
    return 1;
}

// round 144：doImmediateRespawn —— Java 死亡处理完成后请求自动重生（tick/JNI 线程调用）。
// 置位连接槽 pending；连接线程在确认本命 0x42 已写出后合成 Client Command(0x0B)
// PERFORM_RESPAWN，走既有重生帧路径（不等待客户端点死亡屏）。
// 定义放在 mc::net 非匿名作用域（外部链接），供文件尾 C API mc_acceptor_request_immediate_respawn 调用。
void request_immediate_respawn(std::int32_t entity_id) {
    if (entity_id <= 0) {
        return;
    }
    const PlaySlotPtr slot = play_slot_by_entity(entity_id);
    if (!slot) {
        return;
    }
    slot->auto_respawn_pending.store(true, std::memory_order_release);
}

void Acceptor::tick_world(const struct mc_worldtime* world_time) {
    if (world_time == nullptr) {
        return;
    }
    // round 143：先采纳 Java /tp 位置 → 本 tick 的实体池同步/掉落物/追踪/红石坐标
    // 与玩家可见位置全部使用新坐标（修复静态客户端 /tp 被池同步回滚）。
    adopt_java_server_teleports_tick();
    // round2 红石输入：世界时间（阳光传感器）+ 在线玩家坐标（压力板）。
    // 下一 tick 的 host_blockupdates_tick → mc_redstone_tick_pump 消费这些值。
    {
        mc_redstone_set_day_time(mc_worldtime_day_time(world_time));
        const std::vector<PlaySlotPtr> rs_slots = play_slots_snapshot_all();
        double xs[256], ys[256], zs[256];
        int n = 0;
        for (const PlaySlotPtr& slot : rs_slots) {
            if (!slot || slot->entity_id <= 0 || n >= 256) continue;
            const PlayPosition pos = play_slot_position(slot);
            xs[n] = pos.x;
            ys[n] = pos.y;
            zs[n] = pos.z;
            ++n;
        }
        mc_redstone_set_entities(xs, ys, zs, n);
    }
    play_furnace_tick();
    play_container_tick();
    // P0（受伤血量同步）：上一 tick 真实伤害（HIT/KILL）→ 受害者 Set Health(0x66) +
    // Set Entity Data(0x61)。必须在 combat_net_tick 之前：上一 tick 的 EV_ENTITY_DAMAGE
    // 已由 jvm.tick 派发完毕，插件取消回滚后的血量才是最终值（回滚项不发过期血量）。
    // 无待同步项时一次 empty() 判断即返回（默认运行零输出、43 行基线不变）。
    flush_combat_health_sync();
    // P1-10：掉落物实体（spawn 队列 drain / 物理 / 拾取 / 客户端 Add-Data-Remove 同步）。
    // 全部在宿主 tick 线程执行（itemdrop 侧车单写者 = 本线程）；无掉落物/无线上玩家时
    // 只做一次"空队列 + active=0"判断即返回（默认运行零额外成本、零输出）。
    itemdrop_net_tick();
    // 生物子系统：AI/刷怪/近战攻击 → 玩家掉血/事件；mob 快照 → Add/Move/Hurt/Remove。
    // 无 mob 时一次空判断即返回（默认运行零输出、零成本）。
    mob_net_tick(world_time);
    // 事件生产者修复：真实客户端攻击实体（Use Entity 0x19）→ C++ 战斗结算 →
    // EV_ENTITY_DAMAGE 入环（下一行 jvm.tick 派发 EntityDamageEvent）。无攻击时零成本。
    combat_net_tick();
    // B1c：生存结算（药水效果/摔落/火/岩浆/溺水/饥饿/虚空/自然回血）→ 真实扣血/回血
    // + Set Health/Damage Event/Hurt；死亡由下一行 death watch 统一发 0x42。
    survival_tick();
    // 战斗反馈：玩家死亡迁移检测 → ClientboundPlayerCombatKillPacket(0x42)
    // （覆盖 C++ 致死与 Java 侧致死两条路径；每 tick 一次，无在线玩家零成本）。
    player_death_watch_tick();
    // fix-potion-equip：ext 侧车（状态效果 0x82/0x4C、装备 0x64、乘客 0x69）。
    // 无 PLAY 连接时各自一次计数判断即返回（默认运行零额外成本、零输出）。效果 tick
    // 只走活跃位图置位项 / 影子列表，绝不每 tick 全量遍历实体或 1,024 效果槽。
    //
    // MCCHAJIAN_PE_DISABLE=1：仅用于性能 A/B（同一二进制、同一 workload 下关掉本特性），
    // 生产环境不设 → 默认启用；函数局部 static 只做一次 getenv（后续一次 guard 判断）。
    static const bool pe_sync_disabled = []() noexcept {
        const char* const env = std::getenv("MCCHAJIAN_PE_DISABLE");
        return env != nullptr && env[0] == '1';
    }();
    if (!pe_sync_disabled) {
        effects_net_tick();
        equipment_net_tick();
        passengers_net_tick();
    }
    // 实体追踪 tick（ServerEntity#sendChanges 等价）：把本 tick 收敛后的玩家位置/朝向
    // 按 0x33/0x34/0x36/0x51/0x23 下发给观察者。无 PLAY 连接时一次空判断即返回
    // （默认运行零成本、零输出，43 行基线逐字不变）。
    entity_tracking_net_tick();
    PlayWorldSnapshot snapshot = make_world_snapshot(*world_time);
    PlayWorldSnapshot previous;
    std::vector<PlaySlotPtr> weather_slots;
    {
        std::lock_guard<std::mutex> guard(world_mutex_);
        previous = world_snapshot_;
        if (world_ready_) {
            advance_play_weather_levels(previous, snapshot);
            if (snapshot.weather_known && !play_weather_matches(previous, snapshot)) {
                // A join registering after this snapshot gets the current levels
                // from its catch-up path. No socket writes under the world lock.
                weather_slots = play_slots_snapshot_all();
            }
        } else {
            initialize_play_weather_levels(snapshot);
        }
        world_snapshot_ = snapshot;
        world_ready_ = true;
    }

    // ---- 1) Set Time 周期同步：每 MC_WORLD_TIME_SYNC_INTERVAL(20) tick 一次，
    //         或期间发生不连续变化（set_day_time/天气切换/规则切换）立即同步。
    const std::int64_t ticks = mc_worldtime_ticks(world_time);
    const std::uint64_t change_seq = mc_worldtime_change_seq(world_time);
    if (mc_worldtime_should_sync(world_time, world_last_sync_ticks_, world_last_change_seq_,
                                 MC_WORLD_TIME_SYNC_INTERVAL)) {
        WriteBuffer frame;
        mc::net::append_play_set_time_snapshot(frame, snapshot);
        const std::uint64_t recipients = broadcast_play_world_frame(frame);
        world_last_sync_ticks_ = ticks;
        world_last_change_seq_ = change_seq;
        log_net_hot("world sync: Set Time(0x%X) game_time=%lld day_time=%lld tick_day_time=%d "
                "-> %llu PLAY connection(s) [ticks=%lld seq=%llu]",
                static_cast<unsigned>(mc::net::kPlayClientboundSetTime),
                static_cast<long long>(snapshot.game_time),
                static_cast<long long>(snapshot.day_time), snapshot.daylight_cycle ? 1 : 0,
                static_cast<unsigned long long>(recipients),
                static_cast<long long>(ticks),
                static_cast<unsigned long long>(change_seq));
    }

    // ---- 2) Weather deltas: no packet planning or encoding on stable ticks.
    if (weather_slots.empty()) {
        return;
    }
    mc::net::PlayWeatherEvent weather[mc::net::kPlayMaxWeatherEvents];
    const std::size_t weather_count =
        mc::net::plan_play_weather_change(previous, snapshot, weather,
                                          mc::net::kPlayMaxWeatherEvents);
    if (weather_count > 0) {
        WriteBuffer frame;
        mc::net::append_play_weather_events(frame, weather, weather_count);
        std::uint64_t recipients = 0;
        for (const PlaySlotPtr& slot : weather_slots) {
            if (play_slot_send_frame(slot, frame)) {
                ++recipients;
            }
        }
        for (std::size_t i = 0; i < weather_count; ++i) {
            log_net_hot("world weather: Game Event(0x%X) event=%u(%s) value=%.3f "
                    "-> %llu PLAY connection(s) [raining %d->%d thundering %d->%d "
                    "weather_known %d->%d]",
                    static_cast<unsigned>(mc::net::kPlayClientboundGameEvent),
                    static_cast<unsigned>(weather[i].event),
                    mc::net::play_game_event_name(weather[i].event),
                    static_cast<double>(weather[i].value),
                    static_cast<unsigned long long>(recipients),
                    previous.raining ? 1 : 0, snapshot.raining ? 1 : 0,
                    previous.thundering ? 1 : 0, snapshot.thundering ? 1 : 0,
                    previous.weather_known ? 1 : 0, snapshot.weather_known ? 1 : 0);
        }
    }
}

PlayWorldSnapshot Acceptor::world_snapshot(bool* out_ready) const {
    std::lock_guard<std::mutex> guard(world_mutex_);
    if (out_ready != nullptr) {
        *out_ready = world_ready_;
    }
    return world_snapshot_;
}

void Acceptor::accept_loop() {
    while (running_.load(std::memory_order_acquire)) {
        const socket_type listen_socket = to_socket(listen_socket_);
        if (!socket_valid(listen_socket)) {
            break;
        }
        if (!wait_readable(listen_socket, 100)) {
            continue;  // 周期性检查 running_，保证 stop() 响应 ≤100ms
        }
        sockaddr_in peer{};
        socklen_type peer_length = static_cast<socklen_type>(sizeof(peer));
        const socket_type client =
            ::accept(listen_socket, reinterpret_cast<sockaddr*>(&peer), &peer_length);
        if (!socket_valid(client)) {
            if (!running_.load(std::memory_order_acquire)) {
                break;
            }
            continue;  // EINTR / 对端复位等瞬时错误
        }

        const std::uint64_t index =
            connections_total_.fetch_add(1, std::memory_order_relaxed) + 1;
        // P-perf4-H1：接受连接后立刻关掉 Nagle（每帧一次 send() 的小包协议，
        // 保留 Nagle 会让每帧等对端 delayed-ACK，实测 ~200 µs/包）。
        if (!set_tcp_nodelay(client)) {
            log_net("accept conn=%llu: setsockopt(TCP_NODELAY) failed (code %d)",
                    static_cast<unsigned long long>(index), socket_error());
        }
        {
            std::lock_guard<std::mutex> guard(clients_mutex_);
            if (!running_.load(std::memory_order_acquire)) {
                close_socket(client);
                break;
            }
            clients_.insert(to_handle(client));
            ++active_clients_;
        }
        log_net("accept conn=%llu", static_cast<unsigned long long>(index));
        // 异常护栏（同 §5.1）：std::thread 构造可能抛 std::system_error（线程/内存耗尽）。
        // 原先异常会穿出 accept 线程 → std::terminate。这里捕获 → 明确日志 + 关闭该
        // 客户端 + 从 clients_ 撤登记；监听循环继续 accept（不崩宿主、不漏计数）。
        try {
            std::thread worker(&Acceptor::serve_client, this, to_handle(client), index);
            worker.detach();
        } catch (const std::exception& e) {
            log_net("accept conn=%llu worker thread creation failed: %s -> closing client "
                    "(listener keeps accepting)",
                    static_cast<unsigned long long>(index), e.what());
            {
                std::lock_guard<std::mutex> guard(clients_mutex_);
                clients_.erase(to_handle(client));
                if (active_clients_ > 0) {
                    --active_clients_;
                }
                idle_cv_.notify_all();
            }
            close_socket(client);
            continue;
        }
    }
}

void Acceptor::serve_modern_client(std::uintptr_t socket_handle, std::uint64_t index) {
    const socket_type client = to_socket(socket_handle);
    const auto connection = static_cast<unsigned long long>(index);
    using Session = modern778::Session;
    using Clock = Session::Clock;
    constexpr auto kInitialTimeout = std::chrono::seconds(15);
    constexpr std::size_t kPreviewIncomingBytes = 64U * 1024U;
    bool slot_reserved = false;
    bool slot_online = false;
    try {
        ConnectionState state = ConnectionState::handshaking;
        std::int32_t offered_protocol = 0;
        std::unique_ptr<Session> session;
        auto deadline = Clock::now() + kInitialTimeout;
        std::vector<std::uint8_t> incoming;
        WriteBuffer out;
        std::string why;
        bool status_sent = false;
        bool close_after = false;
        while (!close_after && running_.load(std::memory_order_acquire)) {
            const auto now = Clock::now();
            if (session) {
                out.clear();
                const bool alive = session->tick(out, now, why);
                if (!send_all(client, out.data(), out.size()) || !alive) break;
            } else if (now >= deadline) {
                why = "26.4 preview handshake, status or login-start timed out";
                break;
            }
            if (!wait_readable(client, 200)) continue;
            std::uint8_t received[4096];
            const int count = ::recv(client, reinterpret_cast<char*>(received), static_cast<int>(sizeof(received)), 0);
            if (count <= 0) {
                if (count < 0 && is_transient_error(socket_error())) continue;
                break;
            }
            incoming.insert(incoming.end(), received, received + count);
            if (incoming.size() > kPreviewIncomingBytes) {
                why = "26.4 preview input buffer exceeded 64 KiB";
                break;
            }

            Reader reader(incoming);
            while (!close_after && running_.load(std::memory_order_acquire)) {
                PacketView packet;
                const auto decoded = packet_next(reader, packet);
                if (decoded == FrameStatus::need_more) break;
                if (decoded != FrameStatus::ok) {
                    why = "Invalid 26.4 preview frame";
                    close_after = true;
                    break;
                }
                out.clear();
                bool send_spawn_batch = false;
                bool send_window_update = false;
                const auto stamp = Clock::now();
                if (session) {
                    const auto previous_phase = session->phase();
                    const auto previous_progress = session->progress();
                    const auto previous_window = session->window_update().batch;
                    close_after = !session->handle(packet, out, stamp, why);
                    send_spawn_batch = !close_after && previous_phase != Session::Phase::play &&
                                       session->phase() == Session::Phase::play;
                    send_window_update = !close_after && session->window_update().batch != previous_window;
                    const auto& progress = session->progress();
                    if (progress.teleport_ack && !previous_progress.teleport_ack) {
                        log_net("[778] teleport acknowledged conn=%llu", connection);
                    }
                    if (progress.chunk_batches_acknowledged != previous_progress.chunk_batches_acknowledged) {
                        if (modern_preview_->roam_radius != 0) {
                            log_net("[778] chunk batch acknowledged conn=%llu batch=%llu", connection,
                                    static_cast<unsigned long long>(progress.chunk_batches_acknowledged));
                        } else {
                            log_net("[778] chunk batch acknowledged conn=%llu", connection);
                        }
                    }
                    if (progress.player_loaded && !previous_progress.player_loaded) {
                        log_net("[778] player loaded conn=%llu", connection);
                    }
                    if (progress.keep_alive_replies != previous_progress.keep_alive_replies) {
                        log_net("[778] keepalive echoed conn=%llu id=%lld", connection,
                                static_cast<long long>(progress.keep_alive_replies));
                    }
                    const auto movement_log_limit = modern_preview_->roam_radius == 0 ? 128U : 2048U;
                    if (progress.accepted_position_moves != previous_progress.accepted_position_moves &&
                        (progress.accepted_position_moves <= movement_log_limit || send_window_update)) {
                        const auto& pos = session->position();
                        log_net("[778] movement accepted conn=%llu moves=%llu x=%.9f y=%.9f z=%.9f",
                                connection, static_cast<unsigned long long>(progress.accepted_position_moves),
                                pos.x, pos.y, pos.z);
                    }
                } else if (state == ConnectionState::handshaking) {
                    HandshakeInfo info;
                    if (!handshake_parse(packet, info, why)) {
                        close_after = true;
                    } else {
                        state = connection_state_from_next_state(info.next_state);
                        offered_protocol = info.protocol_version;
                        deadline = stamp + kInitialTimeout;
                        if (state != ConnectionState::status && state != ConnectionState::login) {
                            why = "Unsupported 26.4 preview handshake intention";
                            close_after = true;
                        }
                    }
                } else if (state == ConnectionState::status) {
                    if (packet.id == kPacketIdStatusRequest && packet.length == 0) {
                        if (!status_sent) {
                            StatusConfig status = status_;
                            {
                                std::lock_guard<std::mutex> guard(clients_mutex_);
                                status.online_players = modern_online_;
                            }
                            append_status_response(out, status);
                            status_sent = true;
                            (void)status_requests_.fetch_add(1, std::memory_order_relaxed);
                        }
                    } else {
                        std::int64_t payload = 0;
                        CodecError code = CodecError::none;
                        if (packet.id == kPacketIdPing && parse_ping_payload(packet, payload, code)) {
                            append_pong(out, payload);
                            (void)pongs_.fetch_add(1, std::memory_order_relaxed);
                        } else {
                            why = "Invalid 26.4 preview status packet";
                        }
                        close_after = true;
                    }
                } else if (offered_protocol != modern778::kProtocolVersion) {
                    append_login_disconnect(out, "This AstriumCore listener requires Minecraft 26.4 (protocol 778).");
                    close_after = true;
                } else {
                    {
                        std::lock_guard<std::mutex> guard(clients_mutex_);
                        if (modern_reserved_ < status_.max_players) {
                            ++modern_reserved_;
                            slot_reserved = true;
                        }
                    }
                    if (!slot_reserved) {
                        append_login_disconnect(out, status_.max_players == 1
                            ? "The 26.4 preview already has a connection."
                            : "The 26.4 preview is full.");
                        close_after = true;
                    } else {
                        modern778::Uuid session_id{};
                        if (!random_bytes(session_id.data(), session_id.size())) {
                            append_login_disconnect(out, "Cannot start a 26.4 preview session.");
                            close_after = true;
                        } else {
                            session_id[6] = static_cast<std::uint8_t>((session_id[6] & 0x0fU) | 0x40U);
                            session_id[8] = static_cast<std::uint8_t>((session_id[8] & 0x3fU) | 0x80U);
                            session = std::make_unique<Session>(modern_preview_, session_id, stamp, status_.max_players);
                            close_after = !session->handle(packet, out, stamp, why);
                        }
                    }
                }
                if (!send_all(client, out.data(), out.size())) {
                    why = "26.4 preview frame send failed";
                    close_after = true;
                } else if (send_spawn_batch) {
                    const auto& batch = modern_preview_->spawn_batch;
                    if (!send_all(client, batch.data(), batch.size())) {
                        why = "26.4 preview chunk batch send failed";
                        close_after = true;
                    } else {
                        {
                            std::lock_guard<std::mutex> guard(clients_mutex_);
                            ++modern_online_;
                            slot_online = true;
                        }
                        log_net("[778] initial chunks sent conn=%llu chunks=%d bytes=%zu",
                                connection, modern778::kPreviewChunkCount, batch.size());
                        if (modern_preview_->roam_radius != 0) {
                            log_net("[778] chunk window sent conn=%llu batch=1 cx=%d cz=%d add=%d forget=0",
                                    connection, modern_preview_->chunk_x, modern_preview_->chunk_z,
                                    modern778::kPreviewChunkCount);
                        }
                    }
                } else if (send_window_update) {
                    const auto& update = session->window_update();
                    // Control frames (center, unloads, Batch Start) have already
                    // been flushed. Stream immutable chunk frames without staging
                    // another copy of their payloads in the session's buffer.
                    for (std::size_t i = 0; i < update.added; ++i) {
                        const auto frame = update.chunks[i];
                        if (!send_all(client, frame.data(), frame.size())) {
                            close_after = true;
                            break;
                        }
                    }
                    if (!close_after) {
                        out.clear();
                        modern778::append_preview_batch_finish(out, static_cast<std::int32_t>(update.added));
                        close_after = !send_all(client, out.data(), out.size());
                    }
                    if (close_after) {
                        why = "26.4 preview window batch send failed";
                    } else {
                        log_net("[778] chunk window sent conn=%llu batch=%llu cx=%d cz=%d add=%zu forget=%zu",
                                connection, static_cast<unsigned long long>(update.batch), update.cx, update.cz,
                                update.added, update.forgotten);
                    }
                }
            }
            const auto consumed = static_cast<std::ptrdiff_t>(reader.position());
            incoming.erase(incoming.begin(), incoming.begin() + consumed);
        }
        if (!why.empty()) log_net("[778] conn=%llu closed: %s", connection, why.c_str());
    } catch (const std::exception& error) {
        log_net("[778] conn=%llu closed on exception: %s", connection, error.what());
    } catch (...) {
        log_net("[778] conn=%llu closed on unknown exception", connection);
    }
    std::lock_guard<std::mutex> guard(clients_mutex_);
    shutdown_socket(client);
    close_socket(client);
    clients_.erase(socket_handle);
    if (slot_online) --modern_online_;
    if (slot_reserved) --modern_reserved_;
    --active_clients_;
    idle_cv_.notify_all();
}

void Acceptor::serve_client(std::uintptr_t socket_handle, std::uint64_t index) {
    if (modern_preview_) {
        serve_modern_client(socket_handle, index);
        return;
    }
    const socket_type client = to_socket(socket_handle);
    // L-P1-04：记录对端 IP。封禁检查与玩家存档日志都用真实来源地址（不编造）。
    {
        sockaddr_storage peer{};
        socklen_type peer_len = static_cast<socklen_type>(sizeof(peer));
        char ip_text[64] = {};
        if (::getpeername(client, reinterpret_cast<sockaddr*>(&peer), &peer_len) == 0) {
            if (peer.ss_family == AF_INET) {
                const auto* v4 = reinterpret_cast<const sockaddr_in*>(&peer);
                (void)::inet_ntop(AF_INET, &v4->sin_addr, ip_text, sizeof(ip_text));
            } else if (peer.ss_family == AF_INET6) {
                const auto* v6 = reinterpret_cast<const sockaddr_in6*>(&peer);
                (void)::inet_ntop(AF_INET6, &v6->sin6_addr, ip_text, sizeof(ip_text));
            }
        }
        set_current_conn_ip(ip_text);
    }
    ConnectionState state = ConnectionState::handshaking;
    std::int32_t offered_protocol = 0;
    std::unique_ptr<legacy340::Session> legacy_session;
    bool legacy_slot_reserved = false;
    std::vector<std::uint8_t> incoming;
    WriteBuffer out;
    bool status_sent = false;
    bool close_after = false;
    std::string conn_player_name; // 登录成功的玩家名（断线注销用）
    auto deadline = std::chrono::steady_clock::time_point::max();
    PlayRuntime play_runtime;     // PLAY 每连接运行态（KeepAlive / Client Info）
    std::string close_reason;     // 断开原因（KeepAlive 超时等，清理时记录）
    // 性能：PLAY 后本线程 attach 一次，连接结束再 detach（不再每次 JNI 调用 Attach/Detach）。
    bool inventory_thread_attached = false;

    // P2-01：本连接的压缩/加密状态。LOGIN 阶段由 handle_packet 写入（Set Compression /
    // Encryption Request）；PLAY 时把同一个 shared_ptr 挂到 PlaySlot，广播线程写 socket
    // 也走同一把 AES 流（写序由 slot->write_mutex 保证）。
    std::shared_ptr<NetCodec> codec = std::make_shared<NetCodec>();
    codec->profile = net_profile_;
    codec->compressor.set_profile(net_profile_);
    // P-perf4-H2：按 server.properties 的 network-compression-level 配置 zlib 级别
    // （大帧在 encode 内自适应 level 1）。压缩启用前设置一次，帧中途不切换。
    codec->compressor.set_level(compression_level_);

    // N4：PLAY 阶段的 socket 写入统一走这里 —— 本线程写（KeepAlive/Pong/区块）与
    // 别的连接线程广播来的 Player Info / Teleport Entity 都经过槽的 write_mutex，
    // 避免两个线程同时写同一 socket 把帧边界打乱。未进入 PLAY 时直接 send_all
    // （P2-01：同样经 send_codec_frame 做压缩/加密变换，LOGIN/CONFIG 阶段也需要）。
    auto send_out = [&](const WriteBuffer& frame) -> bool {
        if (state == ConnectionState::play && play_runtime.slot) {
            return play_slot_send_frame(play_runtime.slot, frame);
        }
        return send_codec_frame(client, codec.get(), frame.data(), frame.size());
    };

    // 异常护栏（审计 §5.1，判据 3）：连接线程**循环层**顶层 try/catch。
    // 原先此处 catch 计数 = 0：连接线程里任何 C++ 异常（std::bad_alloc / std::string /
    // std::system_error，例如本循环内的区块编码、日志字符串、JNI 包装）都会穿出
    // std::thread 入口 → std::terminate（整进程退出，且本连接的 onLeave/实体池/背包
    // 注销清理路径不会执行）。现在：捕获 → 明确日志 + close_reason → **继续走下方
    // 既有的完整清理段**（playerdata 写回 / 退服注销 / detach / 关 socket），只关闭
    // 该连接，宿主与其他连接不受影响。不是吞异常：日志含 what 与连接号，且连接被明
    // 确关闭。
    // 性能：零成本异常模型（C++ 零成本异常）—— 不抛异常时 try/catch 不产生任何指令。
    // handle_play_packet 还有内层同款护栏（包处理最外层），两层都不抛时均为零开销。
    try {
    while (running_.load(std::memory_order_acquire) && !close_after) {
        // 审计 #1 高危修复（方案 B）：把"插件取消破块/放块"后的 A-7 回滚补偿成客户端
        // 可见的 Block Update(原 state)。本循环每 ≤200 ms 走一次（wait_readable 超时
        // 保证），观察表跨连接共享；无待观察记录时只是一次空表检查（锁内 empty 判断）。
        if (state == ConnectionState::play) {
            (void) sweep_block_rollback_watches();
            if (play_runtime.stored_window_kind != mc::containers::Kind::none ||
                play_runtime.open_window_kind == kOpenWindowStonecutter ||
                play_runtime.open_window_kind == kOpenWindowSmithing) {
                std::lock_guard<std::mutex> inventory_lock(play_runtime.slot->inventory_sync_mutex);
                if (!sync_stored_window(play_runtime, nullptr)) {
                    close_reason = "play: stored menu refresh failed";
                    break;
                }
            }
            // block_destruction(0x05) 破坏进度动画推进：只有**本连接**有未结束的挖掘时
            // 才做事；本循环每 ≤200 ms 走一次（客户端移动包更频繁），stage 变化时才广播。
            tick_play_break_animation(play_runtime, index);
            // R4：方块更新聚合的兜底 flush —— 正常宿主 tick 每 tick 的 play_light_flush
            // 已经 flush（这里只读两个原子量就返回）；仅当 tick 循环未被驱动（距上次
            // flush >=150 ms）时才补一次，避免把同 tick 的批量变更拆成多个 0x08。
            mc::net::play_block_updates_flush_if_stale();
        }
        // PLAY 保活：连接线程每 ≤200 ms 循环一次（wait_readable 的超时保证），
        // 到 10 s 发一个 Clientbound KeepAlive(0x2B)；连续 2 次未响应则断开。
        // 这段代码完全在连接线程里，不占用宿主 tick 线程，也不阻塞其他连接。
        if (state == ConnectionState::play) {
            std::int64_t keep_alive_id = 0;
            std::string keep_alive_why;
            const mc::net::PlayKeepAliveAction action = mc::net::play_keep_alive_tick(
                play_runtime.keep_alive, std::chrono::steady_clock::now(), keep_alive_id,
                keep_alive_why);
            if (action == mc::net::PlayKeepAliveAction::send) {
                out.clear();
                mc::net::append_play_keep_alive(out, keep_alive_id);
                if (!send_out(out)) {
                    close_reason = "keepalive send failed";
                    break;
                }
                log_net("play conn=%llu KeepAlive(0x%X) sent id=%lld outstanding=%zu",
                        static_cast<unsigned long long>(index),
                        static_cast<unsigned>(mc::net::kPlayClientboundKeepAlive),
                        static_cast<long long>(keep_alive_id),
                        play_runtime.keep_alive.outstanding.size());
            } else if (action == mc::net::PlayKeepAliveAction::timed_out) {
                close_reason = keep_alive_why;
                log_net("play conn=%llu %s -> closing connection",
                        static_cast<unsigned long long>(index), keep_alive_why.c_str());
                break;
            }
            // /setidletimeout：空闲超时踢出（原版 multiplayer.disconnect.idling）。
            // 先发 Disconnect(0x20) 再关连接；清理段照常写回玩家数据。
            const int idle_minutes = mc::net::idle_timeout_minutes();
            if (idle_minutes > 0 && play_runtime.slot) {
                const std::int64_t last_idle_ms =
                    play_runtime.slot->last_action_ms.load(std::memory_order_relaxed);
                const std::int64_t idle_now_ms = steady_millis_now();
                const std::int64_t idle_limit_ms =
                    static_cast<std::int64_t>(idle_minutes) * 60000LL;
                if (last_idle_ms > 0 && idle_now_ms - last_idle_ms > idle_limit_ms) {
                    out.clear();
                    mc::net::append_play_disconnect_plain(
                        out, "You have been idle for too long!");
                    const bool idle_sent = send_out(out);
                    close_reason = "idle timeout (player idle timeout reached)";
                    log_net("play conn=%llu player idle for %lld ms (> %d minute(s)) -> "
                            "Disconnect(0x%X) multiplayer.disconnect.idling sent=%d -> "
                            "closing connection",
                            static_cast<unsigned long long>(index),
                            static_cast<long long>(idle_now_ms - last_idle_ms), idle_minutes,
                            static_cast<unsigned>(mc::net::kPlayClientboundDisconnect),
                            idle_sent ? 1 : 0);
                    break;
                }
            }
            // B2：传送门 / /execute in 触发的维度切换（tick 或 Java 命令线程写入目标，
            // 连接线程在此完成 Respawn + Sync Position + 全量新区块）。
            if (play_runtime.slot &&
                play_runtime.slot->portal_travel_pending.exchange(false,
                                                                  std::memory_order_acq_rel)) {
                const int td = play_runtime.slot->portal_target_dim.load(
                    std::memory_order_relaxed);
                const double tx = play_runtime.slot->portal_target_x;
                const double ty = play_runtime.slot->portal_target_y;
                const double tz = play_runtime.slot->portal_target_z;
                std::string sw_err;
                if (!perform_dimension_switch(index, play_runtime, td, tx, ty, tz, sw_err)) {
                    close_reason = "dimension switch failed: " + sw_err;
                    log_net("play conn=%llu dimension switch failed: %s -> closing connection",
                            static_cast<unsigned long long>(index), sw_err.c_str());
                    break;
                }
            }
            // round 144：doImmediateRespawn —— Java 死亡处理完成后请求自动重生：连接线程
            // 每 ≤200ms 循环一次；仅当本命 0x42 死亡事件已写出（death_event_reported）后
            // 才合成 Client Command(0x0B) PERFORM_RESPAWN 走既有重生路径（0x50 → 0x46 →
            // 0x66 → 0x65 → 0x3E），客户端收到 0x50 即关闭死亡屏，无需客户端发 0x0B。
            if (play_runtime.slot &&
                play_runtime.slot->auto_respawn_pending.load(std::memory_order_acquire) &&
                play_runtime.slot->death_event_reported.load(std::memory_order_acquire) &&
                play_runtime.slot->auto_respawn_pending.exchange(false,
                                                                 std::memory_order_acq_rel)) {
                static const std::uint8_t kAutoRespawnPayload[1] = {0x00};
                mc::net::PacketView auto_respawn;
                auto_respawn.id = mc::net::kPlayServerboundClientCommand;
                auto_respawn.payload = kAutoRespawnPayload;
                auto_respawn.length = 1;
                play_runtime.auto_respawn_in_progress = true;
                std::string auto_why;
                const bool auto_ok = handle_play_client_command(
                    index, auto_respawn, play_runtime, auto_why);
                play_runtime.auto_respawn_in_progress = false;
                if (!auto_ok) {
                    close_reason = "auto respawn failed: " + auto_why;
                    log_net("play conn=%llu doImmediateRespawn auto respawn failed: %s"
                            " -> closing connection",
                            static_cast<unsigned long long>(index), auto_why.c_str());
                    break;
                }
                log_net("play conn=%llu doImmediateRespawn triggered (death_event_reported=1)"
                        " -> synthetic PERFORM_RESPAWN handled; Respawn(0x%X) sent",
                        static_cast<unsigned long long>(index),
                        static_cast<unsigned>(mc::net::kPlayClientboundRespawn));
            }
            // /fillbiome：群系覆盖变更后重发本连接已发送的全部区块（Level Chunk With
            // Light 0x2C + Chunk Batch）；客户端据此替换群系调色板。
            if (play_runtime.slot &&
                play_runtime.slot->chunk_resync_requested.exchange(false,
                                                                   std::memory_order_acq_rel)) {
                mc::net::PlayChunkDelta biome_resend;
                biome_resend.added.reserve(play_runtime.chunk_view.sent.size());
                for (const std::uint64_t chunk_key : play_runtime.chunk_view.sent) {
                    biome_resend.added.emplace_back(
                        static_cast<int>(static_cast<std::uint32_t>(chunk_key >> 32)),
                        static_cast<int>(static_cast<std::uint32_t>(chunk_key & 0xFFFFFFFFu)));
                }
                std::string resync_err;
                if (!send_play_chunk_delta(index, play_runtime, false, biome_resend,
                                           resync_err)) {
                    close_reason = "biome chunk resync failed: " + resync_err;
                    log_net("play conn=%llu biome resync failed: %s -> closing connection",
                            static_cast<unsigned long long>(index), resync_err.c_str());
                    break;
                }
                log_net("play conn=%llu biome resync: resent %zu chunk(s) "
                        "Level Chunk With Light(0x%X) after biome override change",
                        static_cast<unsigned long long>(index), biome_resend.added.size(),
                        static_cast<unsigned>(kPlayClientboundChunkData));
            }
            // P0：首屏客户端状态包补发（JVM/Bootstrap 就绪晚于 PLAY 首屏时）。
            // 内部 1 s 节流；两个包都发过之后只剩一次 bool 判断（稳态零 JNI）。
            if (!play_runtime.client_state.command_tree_sent ||
                !play_runtime.client_state.player_stats_sent) {
                std::string state_err;
                if (!maybe_send_play_client_state_retry(
                        client, index, codec.get(), mc::net::make_play_session(index),
                        status_.description, play_runtime.client_state, state_err)) {
                    close_reason = "client state send failed: " + state_err;
                    log_net("play conn=%llu %s -> closing connection",
                            static_cast<unsigned long long>(index), close_reason.c_str());
                    break;
                }
            }
        }
        if (state == ConnectionState::legacy_play) {
            out.clear();
            const bool alive = legacy_session->tick(out, legacy340::Session::Clock::now(), close_reason);
            if (out.size() != 0 && !send_out(out)) {
                close_reason = "legacy play: scheduled send failed";
                break;
            }
            if (!alive) {
                break;
            }
        }
        if (!wait_readable(client, 200)) {
            const auto now = std::chrono::steady_clock::now();
            if (now < deadline) {
                continue;  // 周期性检查 running_，仍在状态超时窗口内
            }
            if (state == ConnectionState::configuration) {
                // 客户端已收到 Select Known Packs 却一直不回：按"没有 core 包"回退，
                // 发完整 Registry Data（每项带 NBT）+ Update Tags + Finish Configuration，
                // 避免死等。
                out.clear();
                append_config_registry_data(out, false);
                append_config_update_tags(out, false);
                append_config_finish(out);
                if (!send_codec_frame(client, codec.get(), out.data(), out.size())) {
                    break;
                }
                state = ConnectionState::configuration_await_finish;
                deadline = state_deadline(state);
                const ConfigUpdateTagsStats tags = config_update_tags_stats(false);
                log_net("conn=%llu config: known packs timeout, fallback to full NBT "
                        "Registry Data (%zu registries / %zu entries) + Update Tags(0x%X) "
                        "(%zu registries / %zu tags / %zu entry ids, %zu bytes) + Finish Configuration",
                        static_cast<unsigned long long>(index),
                        config_registry_count(false), config_registry_entry_count(false),
                        static_cast<unsigned>(mc::net::kConfigClientboundUpdateTags),
                        tags.registry_count, tags.tag_count, tags.entry_ref_count,
                        tags.frame_bytes);
                continue;
            }
            if (deadline != std::chrono::steady_clock::time_point::max()) {
                log_net("conn=%llu state timeout (state=%u), closing",
                        static_cast<unsigned long long>(index), static_cast<unsigned>(state));
                break;
            }
            continue;
        }
        std::uint8_t chunk[4096];
        const int received =
            ::recv(client, reinterpret_cast<char*>(chunk), static_cast<int>(sizeof(chunk)), 0);
        if (received <= 0) {
            if (received < 0 && is_transient_error(socket_error())) {
                continue;
            }
            break;  // 对端关闭 / 致命错误
        }
        // P2-01：入站先解密（CFB8 是流密码，必须按到达顺序立即解），再走解帧/解压。
        decrypt_incoming(codec.get(), chunk, static_cast<std::size_t>(received));
        incoming.insert(incoming.end(), chunk, chunk + received);
        if (incoming.size() > kMaxIncomingBytes) {
            log_net("conn=%llu frame buffer overflow (%zu bytes), closing",
                    static_cast<unsigned long long>(index), incoming.size());
            break;
        }

        Reader reader(incoming.data(), incoming.size());
        bool abort = false;
        for (;;) {
            PacketView packet;
            CodecError code = CodecError::none;
            // P2-01：Set Compression 生效后，两个方向的帧都带 data_length 前缀；
            // 解压输出落在 codec->inflate_scratch（PacketView 在其生命周期内有效）。
            FrameStatus frame = FrameStatus::error;
            if (codec->compression_enabled()) {
                const auto inflate_start =
                    codec->profile ? std::chrono::steady_clock::now()
                                   : std::chrono::steady_clock::time_point{};
                frame = packet_next_compressed(reader, packet, codec->inflater,
                                               codec->inflate_scratch,
                                               codec->compressor.threshold(), &code);
                if (codec->profile) {
                    codec->inflate_ns += static_cast<std::uint64_t>(
                        std::chrono::duration_cast<std::chrono::nanoseconds>(
                            std::chrono::steady_clock::now() - inflate_start)
                            .count());
                }
            } else {
                frame = packet_next(reader, packet, &code);
            }
            if (frame == FrameStatus::need_more) {
                break;  // 留在缓冲里，等后续分片
            }
            if (frame == FrameStatus::error) {
                log_net("conn=%llu bad frame (%s), closing",
                        static_cast<unsigned long long>(index), codec_error_name(code));
                abort = true;
                break;
            }
            out.clear();
            std::string why;
            const ConnectionState previous_state = state;
            // PLAY 的 serverbound 包带每连接运行态（KeepAlive/Client Info），
            // 走 handle_play_packet；其余状态仍走 Acceptor::handle_packet。
            bool ok = true;
            if (state == ConnectionState::play) {
                ok = handle_play_packet(index, packet, out, play_runtime, why);
            } else if (state == ConnectionState::legacy_play) {
                close_after = !legacy_session->handle(packet, out, legacy340::Session::Clock::now(), why);
                if (close_after) close_reason = why;
            } else if (legacy_world_ && state == ConnectionState::login &&
                       offered_protocol == legacy340::kProtocolVersion) {
                const auto capacity = static_cast<std::size_t>(std::max(0, status_.max_players));
                auto occupied = legacy_players_.load(std::memory_order_relaxed);
                while (occupied < capacity &&
                       !legacy_players_.compare_exchange_weak(occupied, occupied + 1,
                                                              std::memory_order_acq_rel,
                                                              std::memory_order_relaxed)) {}
                if (occupied >= capacity) {
                    append_login_disconnect(out, "The server is full.");
                    close_after = true;
                } else {
                    legacy_slot_reserved = true;
                    legacy_session = std::make_unique<legacy340::Session>(legacy_world_);
                    if (legacy_session->login(packet, out, legacy340::Session::Clock::now(), why)) {
                        state = ConnectionState::legacy_play;
                        log_net("conn=%llu legacy 1.12.2 play ready",
                                static_cast<unsigned long long>(index));
                    } else {
                        close_after = true;
                        close_reason = why;
                    }
                }
            } else {
                ok = handle_packet(state, offered_protocol, packet, out, close_after,
                                   status_sent, why, conn_player_name, codec.get());
            }
            if (!ok) {
                log_net("conn=%llu protocol error: %s, closing",
                        static_cast<unsigned long long>(index), why.c_str());
                abort = true;
                break;
            }
            if (state != previous_state) {
                deadline = state_deadline(state);
            }
            if (out.size() > 0 && !send_out(out)) {
                abort = true;
                break;
            }
            // N3：CONFIGURATION → PLAY 的状态切换发生在本包处理里；此刻立即流式
            // 发 PLAY 首屏（Join Game → 同步位置 → 区块 → 中心区块 → Game Event）。
            // 只发一次（previous_state 不是 play），发送失败按连接错误收尾。
            if (state == ConnectionState::play &&
                previous_state != ConnectionState::play) {
                mc::net::PlaySession play_session = mc::net::make_play_session(index);
                // B2：进服维度（playerdata 在下方 apply_playerdata_start_state 里写入
                // play_session.dimension；null store 时回退 overworld）。
                mc_chunk_store* join_store = nullptr;
                int join_dim = 0;
                // 世界快照：宿主已接线（set_world_state/tick_world）时用真实
                // level.dat 的 Time/DayTime + 天气；未接线时回退到会话默认值
                // （6000/晴天），保持旧行为 —— 网络层升级不改变未接线的进服体验。
                bool world_ready = false;
                mc::net::PlayWorldSnapshot world = world_snapshot(&world_ready);
                if (!world_ready) {
                    world.game_time = play_session.world_age;
                    // 未接线回退：会话默认值（world_time 是当日相位，作为总 dayTime 的
                    // 起始值即可 —— 首个 Set Time 帧仍发"总 dayTime"格式）。
                    world.day_time = static_cast<std::int64_t>(play_session.world_time);
                    world.daylight_cycle = true;
                    world.weather_known = false;
                    world.raining = false;
                    world.thundering = false;
                }
                // fix-reconnect-state（A2/A3/A4）：进服读档已在 LOGIN 阶段建立会话
                // （mc_playerdata_session_begin）。这里取只读快照，**必须在
                // make_play_position / 首屏发包 / PlayerRegistry.onJoin 之前**：
                //   · Pos/Rotation → 0x46 首帧位置（否则发世界出生点 = 每重连丢位置）
                //   · Inventory/SelectedItemSlot → Java 真实背包（下方 apply）
                mc_player_profile pd_snapshot{};
                const bool pd_available = mc_playerdata_session_snapshot(&pd_snapshot) == 1;
                if (pd_available) {
                    (void)apply_playerdata_start_state(play_session, pd_snapshot, index);
                }
                join_dim = (play_session.dimension >= 0 && play_session.dimension <= 2)
                               ? play_session.dimension : 0;
                join_store = mc_store_dimension_store(join_dim);
                if (join_store == nullptr) {
                    join_dim = 0;
                    join_store = mc_store_current();
                }
                play_session.dimension = join_dim;
                // 连接线程 TLS store = 本玩家维度：后续块交互/容器/放块/命令桥
                // 全部自动落在该维度的权威 store。
                mc_store_set_thread_current(join_store);
                play_runtime.dimension = join_dim;
                // L-P2-04：先把"本连接的玩家身份"交给 Java 侧 PlayerRegistry
                // （每连接一个独立 McPlayer + 独立背包），**必须在首屏背包同步之前**：
                // 背包 JNI 已按 entity_id 路由，未注册时首屏读不到该玩家的真实背包。
                play_runtime.position = mc::net::make_play_position(play_session);
                play_runtime.gamemode = play_session.gamemode;
                // fix-ignored-recv：保存会话快照（重生 0x50 / 0x46 的出生点、种子、
                // 平坦位、sea level；abilities 0x27 的初始位图也从同一游戏模式算）。
                play_runtime.session = play_session;
                play_runtime.has_session = true;
                play_runtime.next_teleport_id =
                    (play_session.teleport_id >= 1) ? play_session.teleport_id + 1 : 2;
                {
                    std::uint8_t initial_flags = 0;
                    float initial_fly_speed = 0.0F;
                    float initial_walk_speed = 0.0F;
                    play_abilities_for_gamemode(play_session.gamemode, initial_flags,
                                                initial_fly_speed, initial_walk_speed);
                    play_runtime.ability_flags = initial_flags;
                    play_runtime.ability_initialized = true;
                }
                t_inventory_entity_id = play_session.entity_id;

                std::uint8_t player_uuid[16] = {};
                const bool have_player_name = !conn_player_name.empty();
                if (have_player_name) {
                    if (codec->has_auth_uuid) {
                        // 正版模式：Player Info / Add Entity 必须用 Mojang 认证的 UUID，
                        // 不能用离线推导值（否则皮肤/白名单/封禁都对不上）。
                        std::memcpy(player_uuid, codec->auth_uuid, sizeof(player_uuid));
                    } else if (mc_net_offline_uuid(conn_player_name.c_str(), player_uuid) != 0) {
                        // 不可达：名字已通过登录校验；填 0 而不是伪造 UUID。
                        log_net("play conn=%llu N4: offline uuid failed for \"%s\"",
                                static_cast<unsigned long long>(index),
                                conn_player_name.c_str());
                    }
                    play_runtime.player_java_entity_id = play_session.entity_id;
                    play_runtime.player_java_registered = player_registry_on_join(
                        play_session.entity_id, conn_player_name, player_uuid,
                        play_runtime.position.x, play_runtime.position.y, play_runtime.position.z,
                        play_session.gamemode, play_runtime.position.yaw, play_runtime.position.pitch);
                    if (play_runtime.player_java_registered) {
                        play_runtime.recipe_book_restore_ok =
                            player_registry_apply_saved_recipe_book(play_session.entity_id);
                    }
                    log_net("play conn=%llu player registry: entity_id=%d name=\"%s\" "
                            "onJoin=%s (per-connection McPlayer + isolated inventory)",
                            static_cast<unsigned long long>(index), play_session.entity_id,
                            conn_player_name.c_str(),
                            play_runtime.player_java_registered ? "registered" : "skipped");
                }
                // 性能：进入 PLAY 先把本连接线程 attach 到 JVM（首屏背包同步即走快路径）。
                inventory_thread_attach();
                inventory_thread_attached = true;
                // fix-reconnect-state（A3/A4）：把 playerdata 的背包/手持槽写进 Java 真实
                // 背包 —— **必须早于 send_play_initial** 的 0x67 Set Held Slot + 0x12
                // Container Set Content 首屏同步，否则客户端拿到的是默认创造栏。
                std::int32_t pd_inventory_applied = -1;
                if (pd_available) {
                    if (pd_snapshot.has_selected_item_slot) {
                        const int set_rc =
                            inventory_set_held_slot(pd_snapshot.selected_item_slot);
                        log_net("play conn=%llu reconnect state: SelectedItemSlot=%d -> "
                                "Java heldSlot rc=%d",
                                static_cast<unsigned long long>(index),
                                pd_snapshot.selected_item_slot, set_rc);
                    }
                    if (pd_snapshot.has_inventory) {
                        const std::string pd_entries = playerdata_inventory_entries(pd_snapshot);
                        pd_inventory_applied = player_registry_apply_saved_inventory(
                            play_session.entity_id, pd_entries);
                        log_net("play conn=%llu reconnect state: playerdata Inventory "
                                "entries=%d -> Java 背包 applied=%d (0x12 首屏将带真实物品)",
                                static_cast<unsigned long long>(index),
                                pd_snapshot.inventory_count, pd_inventory_applied);
                    }
                    // a2-dead-v2：血量/饥饿/经验也必须在首屏 Set Health(0x66)/
                    // Set Experience(0x65) 之前写进 Java（只写回不加载 = 每次进服把
                    // 存档血量/等级重置成默认值）。
                    if (pd_snapshot.has_health || pd_snapshot.has_food_level ||
                        pd_snapshot.has_xp_level) {
                        const std::string pd_stats = playerdata_stats_text(pd_snapshot);
                        const int stats_rc = player_registry_apply_saved_stats(
                            play_session.entity_id, pd_stats);
                        log_net("play conn=%llu reconnect state: playerdata stats "
                                "\"%s\" -> Java applied=%d（0x66/0x65 首屏用存档值）",
                                static_cast<unsigned long long>(index), pd_stats.c_str(),
                                stats_rc);
                    }
                }
                // Refresh weather immediately before sending the join baseline while
                // keeping the time values and fallback chosen above.
                const PlayWorldSnapshot current_weather = world_snapshot();
                world.weather_known = current_weather.weather_known;
                world.raining = current_weather.raining;
                world.thundering = current_weather.thundering;
                world.rain_level = current_weather.rain_level;
                world.thunder_level = current_weather.thunder_level;
                std::string play_error;
                if (!send_play_initial(client, index, codec.get(), play_session, world,
                                       join_store, status_.description,
                                       play_runtime.client_state, play_error)) {
                    log_net("conn=%llu play initial sequence failed: %s, closing",
                            static_cast<unsigned long long>(index),
                            play_error.c_str());
                    // L-P2-04：首屏失败 = 该连接不会进入 PLAY；已注册的 Java 玩家必须
                    // 注销，否则 PlayerRegistry/在线列表会留下一条幽灵玩家。
                    if (play_runtime.player_java_registered) {
                        player_registry_on_leave(play_session.entity_id);
                        play_runtime.player_java_registered = false;
                    }
                    abort = true;
                    break;
                }
                // Record the same footprint sent at join so crossings send only the delta.
                mc::net::play_chunk_view_reset(play_runtime.chunk_view,
                                               play_session.center_cx,
                                               play_session.center_cz,
                                               play_session.view_distance);
                log_net("play conn=%llu N4 init: spawn=(%.2f,%.2f,%.2f) chunk=(%d,%d) "
                        "view_distance=%d tracked_chunks=%zu (incremental set)",
                        static_cast<unsigned long long>(index),
                        play_runtime.position.x, play_runtime.position.y,
                        play_runtime.position.z, play_session.center_cx,
                        play_session.center_cz, play_session.view_distance,
                        play_runtime.chunk_view.sent.size());
                // N4：创建在线槽并登记到跨连接玩家列表（Player Info 双向广播）。
                // 名字缺失只可能来自异常路径；此时仍允许单人 PLAY，但不能广播。
                if (have_player_name) {
                    PlaySlotPtr slot = std::make_shared<PlaySlot>();
                    slot->socket_handle = socket_handle;
                    slot->entity_id = play_session.entity_id;
                    slot->conn_index = index;
                    slot->dimension.store(join_dim, std::memory_order_release);
                    slot->codec = codec;  // P2-01：广播写 socket 走同一压缩/加密流
                    if (codec && !codec->encrypted && codec->compression_enabled() &&
                        !codec->compressor.supporting_present()) {
                        slot->shared_compress_ok = true;
                        slot->codec_threshold = codec->compressor.threshold();
                        slot->codec_level = codec->compressor.level();
                    }
                    std::memcpy(slot->uuid, player_uuid, sizeof(slot->uuid));
                    slot->name = conn_player_name;
                    // fix-gm-reconn-give：Tab/Player Info 的 gamemode 必须与 Join Game 实际
                    // 发送值一致（重连恢复后可能不是 creative；硬编码 1 会让列表/自助
                    // 视图与真实模式冲突）。
                    slot->gamemode = play_session.gamemode;
                    // P0：Add Entity 的不变前缀（帧长/包 ID/entity_id/UUID/type）
                    // 在这里预计算一次；之后每次生成实体只填 pos/rot。
                    slot->position = play_runtime.position;
                    // 实体追踪基线：Add Entity(0x01) 携带的就是这组 spawn 坐标/朝向，
                    // 相对位移（0x33）的基准必须与客户端收到的那份逐位一致。
                    play_slot_track_init(slot, play_runtime.position);
                    if (!mc::net::play_add_entity_template_init(
                            slot->add_entity, slot->entity_id, slot->uuid)) {
                        // 不可达（entity_id>0、uuid 非空）；显式记录而不是静默。
                        log_net("play conn=%llu Add Entity template init FAILED "
                                "(entity_id=%d) — other players will not see this entity",
                                static_cast<unsigned long long>(index), slot->entity_id);
                    }
                    play_runtime.slot = slot;
                    register_play_player(index, slot, play_runtime.position,
                                         play_runtime.client_state.initial_difficulty, play_session,
                                         world, world_mutex_, world_snapshot_);
                    // L-P2-04：onJoin 若因 JVM 启动窗口被跳过，这里 JVM 已就绪（本线程
                    // 已 attach 且 PlaySlot 已登记），重试一次 —— 绝不静默丢掉玩家身份。
                    if (!play_runtime.player_java_registered) {
                        play_runtime.player_java_registered = player_registry_on_join(
                            slot->entity_id, conn_player_name, player_uuid,
                            play_runtime.position.x, play_runtime.position.y, play_runtime.position.z,
                            play_runtime.gamemode, play_runtime.position.yaw, play_runtime.position.pitch);
                        if (play_runtime.player_java_registered) {
                            play_runtime.recipe_book_restore_ok =
                                player_registry_apply_saved_recipe_book(slot->entity_id);
                        }
                        log_net("play conn=%llu player registry retry after slot "
                                "registration: entity_id=%d onJoin=%s",
                                static_cast<unsigned long long>(index), slot->entity_id,
                                play_runtime.player_java_registered ? "registered"
                                                                    : "still-skipped");
                    }
                    if (play_runtime.recipe_book_restore_ok) {
                        player_registry_on_play_ready(slot->entity_id);
                    }
                    // 仲裁真错误 #4（实测：第 2+ 个连接收不到 0x2A）：PlaySlot 已登记
                    // 且 Java 玩家身份已就绪 → 给**这个** entity_id 单发 InitializeBorder。
                    world_border_send_initial_to_player(slot->entity_id);
                    advertise_plugin_channels_to(slot);
                    // 原生玩家事件（v1.2）：真实 entity_id + 真实玩家名 + 进服首帧真实位置。
                    // join 后必须紧跟一次 move，否则宿主不会把玩家放进实体池（不编造 0,0,0）。
                    astrium_player_join(slot, play_runtime.position.x,
                                        play_runtime.position.y,
                                        play_runtime.position.z);
                    play_runtime.registered = true;
                    // fix-gm-reconn-give：首屏 0x12/0x6A 已发完 → 建立"客户端已收到"的
                    // 背包基线；之后命令改背包（/give、/clear、插件…）靠它与 Java 真实
                    // 背包做差分，只发变化槽的 0x14。失败只记录，不阻塞进服。
                    if (!inventory_baseline_capture(slot)) {
                        log_net("play conn=%llu inventory resync baseline NOT captured "
                                "(bridge not ready) — command-driven inventory changes "
                                "will be sent as a full snapshot on the next resync",
                                static_cast<unsigned long long>(index));
                    }
                    // fix-gm-reconn-give（1.7 根因补充）：Java McPlayer 的 gameMode 默认是
                    // SURVIVAL（与 Join Game/存档无关）。creative 服务器上玩家
                    // "/gamemode survival" 会被 Java 判成"没变"→ 不登记 version →
                    // native 永远拉不到权威值 → 退服 .dat 写回 creative（实测复现）。
                    // 进服时先把它对齐到本连接的 Join Game 模式（= 存档恢复值或配置默认），
                    // 之后任何 /gamemode 都是真实变化、version 递增、写档取到权威值。
                    const int gm_init_rc =
                        server_sync_apply_game_mode(slot->entity_id, play_session.gamemode);
                    log_net("play conn=%llu Java gamemode init: session.gamemode=%d -> rc=%d "
                            "(1=set/0=no java player/-1=bridge unavailable; "
                            "McPlayer default SURVIVAL aligned to Join Game)",
                            static_cast<unsigned long long>(index), play_session.gamemode,
                            gm_init_rc);
                } else {
                    log_net("play conn=%llu N4: player name missing, skip player "
                            "visibility registration (single-player PLAY only)",
                            static_cast<unsigned long long>(index));
                }
                // PLAY 首屏发完立刻启动 KeepAlive 定时（第一个包在下一次循环发出，
                // 即 ≤200ms 内）。真实客户端 15-20s 收不到 KeepAlive 会踢人。
                mc::net::play_keep_alive_start(play_runtime.keep_alive,
                                               std::chrono::steady_clock::now());
                log_net("play conn=%llu keepalive started: interval=%lldms "
                        "max_unanswered=%zu client_timeout_guard=15-20s",
                        static_cast<unsigned long long>(index),
                        static_cast<long long>(mc::net::kPlayKeepAliveInterval.count()),
                        mc::net::kPlayKeepAliveMaxOutstanding);
            }
            if (close_after) {
                break;
            }
        }
        const std::size_t consumed = reader.position();
        if (consumed > 0) {
            incoming.erase(incoming.begin(),
                           incoming.begin() + static_cast<std::ptrdiff_t>(consumed));
        }
        if (abort) {
            break;
        }
    }
    } catch (const std::exception& e) {
        close_reason = std::string("C++ exception in connection loop: ") + e.what();
        log_net("conn=%llu EXCEPTION in connection loop: %s -> closing connection, running "
                "the normal cleanup path (host and other connections stay alive)",
                static_cast<unsigned long long>(index), e.what());
    } catch (...) {
        close_reason = "C++ exception (non-std) in connection loop";
        log_net("conn=%llu EXCEPTION in connection loop: non-standard C++ exception -> "
                "closing connection, running the normal cleanup path (host and other "
                "connections stay alive)",
                static_cast<unsigned long long>(index));
    }

    if (legacy_slot_reserved) {
        legacy_players_.fetch_sub(1, std::memory_order_release);
    }
    discard_client_plugin_messages(play_runtime.slot);
    // Settle the server-owned carried item before the final player inventory snapshot.
    if (!settle_menu_items(play_runtime)) {
        log_net("disconnect: cursor settlement failed (inventory and drop pool unavailable): %s x%d",
                play_runtime.menu_cursor.id.c_str(), play_runtime.menu_cursor.count);
    }

    // L-P1-04：退服写玩家存档（进服在 Login Start 建立了会话）。写回真实服务端坐标
    // （只在实际进入 PLAY 后才有意义；未进 PLAY 保持读入值）与 vanilla 时间戳；
    // 未知标签由"定点覆写 + 写后复验"保证逐字节保留。
    if (mc_playerdata_session_active()) {
        int baseline_has_file = 0;
        int baseline_tags = 0;
        std::int64_t baseline_nbt = 0;
        (void)mc_playerdata_session_info(&baseline_has_file, &baseline_tags, &baseline_nbt);
        if (!conn_player_name.empty()) {
            (void)mc_playerdata_session_set_name(conn_player_name.c_str());
        }
        // 已进 PLAY：写回服务端权威坐标；新玩家（无旧档）：也写出生点坐标——
        // 否则新档 Pos 会是 (0,0,0)，这不是"没数据"而是错数据。
        if (play_runtime.registered || baseline_has_file == 0) {
            (void)mc_playerdata_session_set_pos(play_runtime.position.x,
                                                play_runtime.position.y,
                                                play_runtime.position.z);
            (void)mc_playerdata_session_set_rotation(play_runtime.position.yaw,
                                                      play_runtime.position.pitch);
            // B2：退服写回当前维度（重连时按该维度进服）。
            (void)mc_playerdata_session_set_dimension(play_runtime.dimension);
        }
        // fix-reconnect-state（A3/A4）：退服前把**Java 真实背包 / 手持槽**回填进存档
        // 会话（下一行的 mc_playerdata_session_end 才真正落盘）。必须在
        // player_registry_on_leave（会注销 per-player 背包）之前读取。
        // 读不到（JVM 桥不可用/该玩家未注册）时保持读档时的值不写坏档，并明确记录。
        if (play_runtime.player_java_registered && play_runtime.player_java_entity_id > 0) {
            std::string inv_text;
            const bool inv_read = player_registry_read_saved_inventory(
                play_runtime.player_java_entity_id, inv_text);
            if (inv_read) {
                const int count = capture_playerdata_inventory(inv_text);
                if (count < 0) {
                    log_net("playerdata conn=%llu rejected invalid Java inventory snapshot (rc=%d)",
                            static_cast<unsigned long long>(index), count);
                }
                const int held = inventory_held_slot();
                if (held >= 0) {
                    (void)mc_playerdata_session_set_selected_slot(held);
                }
                log_net("playerdata conn=%llu state capture: Inventory=%d 条 "
                        "heldSlot=%d（来自 Java 真实背包，退服写回 .dat）",
                        static_cast<unsigned long long>(index), count, held);
            } else {
                log_net("playerdata conn=%llu state capture: Java 背包读取不可用 "
                        "（桥未就绪/玩家未注册）→ Inventory/SelectedItemSlot 保持读档值 "
                        "（不写坏档）",
                        static_cast<unsigned long long>(index));
            }
            // a2-dead-v2：血量/饥饿/经验也回填（会话内受伤/进食/升级，退服后不能丢）。
            // 数据源 = Java 真实 McPlayer 状态（Bootstrap.networkPlayerStats，与首屏
            // Set Health/Set Experience 同一权威）。
            std::string stats_text;
            std::string stats_why;
            if (play_player_stats_via_bridge(play_runtime.player_java_entity_id, stats_text,
                                             stats_why)) {
                double health = 0.0;
                double saturation = 0.0;
                double progress = 0.0;
                int food = 0;
                int level = 0;
                int total = 0;
                if (parse_player_stats_text(stats_text, &health, &food, &saturation,
                                            &progress, &level, &total)) {
                    (void)mc_playerdata_session_set_health(health);
                    (void)mc_playerdata_session_set_food(food);
                    (void)mc_playerdata_session_set_xp(level, total, progress);
                    log_net("playerdata conn=%llu state capture: health=%.2f food=%d "
                            "saturation=%.2f xp=%d/%d %.2f（来自 Java 真实状态，"
                            "退服写回 .dat）",
                            static_cast<unsigned long long>(index), health, food,
                            saturation, level, total, progress);
                } else {
                    log_net("playerdata conn=%llu state capture: Java 状态串非法 "
                            "\"%s\" → 血量/饥饿/经验保持读档值（不猜）",
                            static_cast<unsigned long long>(index), stats_text.c_str());
                }
            } else {
                log_net("playerdata conn=%llu state capture: Java 状态读取不可用 "
                        "（%s）→ 血量/饥饿/经验保持读档值",
                        static_cast<unsigned long long>(index), stats_why.c_str());
            }
        }
        // fix-reconnect-state（A5）：playerGameType 必须 = **运行时** gamemode，否则存档
        // 里写默认模板的 0(survival) 而实际运行 creative —— 字节级不一致。
        //
        // fix-gm-reconn-give（1.7 根因 2）：写档值必须是 **Java 权威**模式。/gamemode 走
        // Java 侧 McPlayer.setGameMode（fix-command-visual 已加 pullGameModeSync/
        // noteGameModeChanged 回同步），而 native 的 play_runtime.gamemode 只在
        // 0x37 / 大跳 / 破放块等动作前才 refresh —— 玩家 "/gamemode survival" 之后直接
        // 退服时它仍是进服时的 Join Game 默认值（实测 .dat playerGameType=1 而 Java
        // 已 SURVIVAL）。这里复用它：写档前拉一次权威值（version==0 = Java 从未显式
        // 改过 → 保持 native 会话模式，不覆盖）。
        const std::int32_t authoritative_gamemode =
            refresh_runtime_gamemode(play_runtime, index);
        (void)mc_playerdata_session_set_game_type(authoritative_gamemode);
        log_net("playerdata conn=%llu game_type capture: Java authoritative gamemode=%d "
                "（version=%lld）-> playerGameType=%d（退服写回 .dat）",
                static_cast<unsigned long long>(index), authoritative_gamemode,
                static_cast<long long>(play_runtime.java_gamemode_version),
                authoritative_gamemode);
        if (play_runtime.registered && play_runtime.player_java_registered &&
            play_runtime.recipe_book_restore_ok) {
            capture_playerdata_recipe_book(play_runtime.player_java_entity_id);
        }
        mc_player_profile after{};
        const int pd_rc = mc_playerdata_session_end(&after);
        if (pd_rc == MC_PD_OK) {
            const bool preserved =
                (baseline_has_file == 0) || (after.tag_count == baseline_tags);
            log_net("playerdata conn=%llu save uuid=%s name=\"%s\" "
                    "pos=(%.2f,%.2f,%.2f) health=%.2f tags_before=%d tags_after=%d "
                    "unknown_tags_preserved=%d nbt_bytes=%lld file_bytes=%lld",
                    static_cast<unsigned long long>(index), after.uuid,
                    conn_player_name.c_str(), after.pos[0], after.pos[1], after.pos[2],
                    after.health, baseline_tags, after.tag_count, preserved ? 1 : 0,
                    static_cast<long long>(after.nbt_bytes),
                    static_cast<long long>(after.file_size));
        } else {
            log_net("playerdata conn=%llu save FAILED rc=%d err=\"%s\"",
                    static_cast<unsigned long long>(index), pd_rc,
                    mc_playerdata_last_error());
        }
    }
    // 断线注销玩家（否则同进程内同名玩家重连会被判“已在线”）。
    // 用连接局部记录的名字，避免依赖 handle_packet 的状态。
    if (!close_reason.empty()) {
        log_net("conn=%llu disconnect reason: %s", static_cast<unsigned long long>(index),
                close_reason.c_str());
    }
    // P2-01：连接级压缩/加密观测（真实客户端进服后可用它核对"压缩前后字节数/耗时"）。
    if (codec->needs_transform() || codec->compressor.stats().frames > 0) {
        const mc::net::PacketCompressor::Stats& zstats = codec->compressor.stats();
        const double ratio =
            zstats.raw_bytes > 0
                ? (100.0 * static_cast<double>(zstats.wire_bytes) /
                   static_cast<double>(zstats.raw_bytes))
                : 0.0;
        log_net("codec conn=%llu compression: frames=%llu compressed=%llu raw=%lluB "
                "wire=%lluB wire_ratio=%.2f%% zlib_ns=%llu | encryption=%s "
                "aes_enc_ns=%llu aes_dec_ns=%llu inflate_ns=%llu profile=%s",
                static_cast<unsigned long long>(index),
                static_cast<unsigned long long>(zstats.frames),
                static_cast<unsigned long long>(zstats.compressed_frames),
                static_cast<unsigned long long>(zstats.raw_bytes),
                static_cast<unsigned long long>(zstats.wire_bytes), ratio,
                static_cast<unsigned long long>(zstats.zlib_ns),
                codec->encrypted ? "aes-128-cfb8" : "off",
                static_cast<unsigned long long>(codec->aes_ns),
                static_cast<unsigned long long>(codec->aes_dec_ns),
                static_cast<unsigned long long>(codec->inflate_ns),
                codec->profile ? "on" : "off");
    }
    // N4：先让其他玩家"看到"本玩家离开（Player Info Remove + Remove Entities），
    // 再标记槽关闭；之后任何广播都不会再写这个 socket。
    if (play_runtime.registered && play_runtime.slot) {
        unregister_play_player(index, play_runtime.slot);
        play_runtime.registered = false;
        // 原生玩家事件（v1.2）：真实断开 → leave（宿主 tick 线程派发 + 回收实体池槽）。
        astrium_player_leave(play_runtime.slot);
    }
    // L-P2-04：Java 玩家生命周期注销（与 onJoin 严格配对；早退路径也覆盖 —— 只要
    // player_java_registered=true）。注销 = 从在线列表/名字/UUID 映射移除 + 背包
    // unregisterForPlayer + despawn 该玩家实体池槽（不泄漏、不留幽灵玩家）。
    if (play_runtime.player_java_registered) {
        player_registry_on_leave(play_runtime.player_java_entity_id);
        play_runtime.player_java_registered = false;
        log_net("conn=%llu player registry: entity_id=%d onLeave (online list updated)",
                static_cast<unsigned long long>(index), play_runtime.player_java_entity_id);
    }
    // 性能：PLAY 线程 attach 的配对 detach（JNI 规范：native 线程退出前必须 detach）。
    if (inventory_thread_attached) {
        inventory_thread_detach();
        inventory_thread_attached = false;
    }
    // PLAY 运行态汇总（排查 KeepAlive/客户端信息/忽略包用）。
    if (play_runtime.keep_alive.sent_total > 0 || play_runtime.got_client_information ||
        play_runtime.ignored_packets > 0 || play_runtime.move_packets > 0 ||
        play_runtime.break_packets > 0 || play_runtime.use_item_on_packets > 0 ||
        play_runtime.chat_packets > 0 || play_runtime.chat_commands > 0) {
        log_net("conn=%llu play stats: keepalive sent=%llu answered=%llu pending=%zu | "
                "client_info=%s locale=\"%s\" view_distance=%d player_loaded=%s | "
                "chunk_batch_received=%llu desired_chunks_per_tick=%.2f | "
                "move packets=%llu accepted=%llu rejected=%llu cancelled=%llu "
                "final_pos=(%.2f,%.2f,%.2f) "
                "| position broadcasts=%llu recipients=%llu | chunk sends=%llu "
                "forgets=%llu view_updates=%llu center_updates=%llu radius_updates=%llu "
                "tracked_chunks=%zu | ignored_serverbound=%llu | "
                "player_action=%llu ignored_action=%llu | break packets=%llu applied=%llu "
                "rejected=%llu | place packets=%llu applied=%llu rejected=%llu | "
                "block_updates=%llu recipients=%llu | chat messages=%llu broadcasts=%llu "
                "| commands=%llu executed=%llu unavailable=%llu rejected=%llu cancelled=%llu "
                "commands_cancelled=%llu",
                static_cast<unsigned long long>(index),
                static_cast<unsigned long long>(play_runtime.keep_alive.sent_total),
                static_cast<unsigned long long>(play_runtime.keep_alive.answered_total),
                play_runtime.keep_alive.outstanding.size(),
                play_runtime.got_client_information ? "yes" : "no",
                play_runtime.client_information.locale.c_str(),
                play_runtime.client_information.view_distance,
                play_runtime.got_player_loaded ? "yes" : "no",
                static_cast<unsigned long long>(play_runtime.chunk_batch_received),
                play_runtime.desired_chunks_per_tick,
                static_cast<unsigned long long>(play_runtime.move_packets),
                static_cast<unsigned long long>(play_runtime.move_accepted),
                static_cast<unsigned long long>(play_runtime.move_rejected),
                static_cast<unsigned long long>(play_runtime.move_cancelled),
                play_runtime.position.x, play_runtime.position.y, play_runtime.position.z,
                static_cast<unsigned long long>(play_runtime.position_broadcasts),
                static_cast<unsigned long long>(play_runtime.position_recipients),
                static_cast<unsigned long long>(play_runtime.chunk_sends),
                static_cast<unsigned long long>(play_runtime.chunk_forgets),
                static_cast<unsigned long long>(play_runtime.chunk_view_updates),
                static_cast<unsigned long long>(play_runtime.chunk_center_updates),
                static_cast<unsigned long long>(play_runtime.chunk_radius_updates),
                play_runtime.chunk_view.sent.size(),
                static_cast<unsigned long long>(play_runtime.ignored_packets),
                static_cast<unsigned long long>(play_runtime.player_action_packets),
                static_cast<unsigned long long>(play_runtime.player_action_ignored),
                static_cast<unsigned long long>(play_runtime.break_packets),
                static_cast<unsigned long long>(play_runtime.breaks_applied),
                static_cast<unsigned long long>(play_runtime.break_rejected),
                static_cast<unsigned long long>(play_runtime.use_item_on_packets),
                static_cast<unsigned long long>(play_runtime.places_applied),
                static_cast<unsigned long long>(play_runtime.place_rejected),
                static_cast<unsigned long long>(play_runtime.block_update_broadcasts),
                static_cast<unsigned long long>(play_runtime.block_update_recipients),
                static_cast<unsigned long long>(play_runtime.chat_messages),
                static_cast<unsigned long long>(play_runtime.chat_broadcasts),
                static_cast<unsigned long long>(play_runtime.chat_commands),
                static_cast<unsigned long long>(play_runtime.chat_commands_executed),
                static_cast<unsigned long long>(play_runtime.chat_commands_unavailable),
                static_cast<unsigned long long>(play_runtime.chat_commands_rejected),
                static_cast<unsigned long long>(play_runtime.chat_cancelled),
                static_cast<unsigned long long>(play_runtime.chat_commands_cancelled));
    }
    // P0（用户实测 bug）：网络命令端到端性能（只在真实执行过命令时打印；默认无网
    // 运行 0 输出）。口径：
    //   e2e      = 进命令处理 → 所有回执 System Chat 帧写完（含等待下一个 tick 边界，
    //              宿主 hold 窗口 20 TPS = 50 ms/tick，故 e2e 上限 ~1 tick + 分发 + 帧写）；
    //   jni_wait = C++ 连接线程阻塞等 Java tick 线程真实分发 + 回执回填的往返时间。
    if (play_runtime.chat_commands_executed > 0U && play_runtime.chat_command_samples > 0U) {
        const double samples = static_cast<double>(play_runtime.chat_command_samples);
        const std::uint64_t warm_samples =
            (play_runtime.chat_command_samples > 1U)
                ? (play_runtime.chat_command_samples - 1U) : 0U;
        const double warm_avg =
            (warm_samples > 0U)
                ? (static_cast<double>(play_runtime.chat_command_total_ns -
                                       play_runtime.chat_command_first_ns) /
                   static_cast<double>(warm_samples))
                : static_cast<double>(play_runtime.chat_command_total_ns);
        log_net("conn=%llu network command profile: executed=%llu unavailable=%llu | "
                "n=%llu avg_e2e_ns=%.1f warm_avg_e2e_ns=%.1f max_e2e_ns=%llu "
                "cold_first_ns=%llu avg_jni_wait_ns=%.1f (e2e = 进处理到回执帧写完，含"
                "等待下一个 tick 边界；warm 去掉首条冷启动（类加载/JIT）；jni_wait = "
                "C++ 连接线程阻塞等 tick 线程真实分发)",
                static_cast<unsigned long long>(index),
                static_cast<unsigned long long>(play_runtime.chat_commands_executed),
                static_cast<unsigned long long>(play_runtime.chat_commands_unavailable),
                static_cast<unsigned long long>(play_runtime.chat_command_samples),
                static_cast<double>(play_runtime.chat_command_total_ns) / samples,
                warm_avg,
                static_cast<unsigned long long>(play_runtime.chat_command_max_ns),
                static_cast<unsigned long long>(play_runtime.chat_command_first_ns),
                static_cast<double>(play_runtime.chat_command_channel_ns) / samples);
    }
    // 创造模式 Set Creative Mode Slot(0x37) 汇总（只在收到过该包时打印；默认无网
    // 运行 0 输出）。口径与放块剖析一致：avg/max 只统计热路径（前 10 次冷启动单列），
    // 耗时 = payload 解析 + 校验 + 1 次 JNI（不含日志/socket）。
    if (play_runtime.creative_slot_packets > 0U) {
        if (play_runtime.creative_slot_profiled > 0U) {
            const double n = static_cast<double>(play_runtime.creative_slot_profiled);
            log_net("conn=%llu creative slot profile: packets=%llu applied=%llu "
                    "cleared=%llu rejected=%llu | n=%llu avg_total_ns=%.1f "
                    "max_total_ns=%llu | avg_jni_ns=%.1f (1 JNI: 反查表+槽写) | "
                    "cold_avg_total_ns=%.1f (前 %llu 次含 JNI/JIT 预热)",
                    static_cast<unsigned long long>(index),
                    static_cast<unsigned long long>(play_runtime.creative_slot_packets),
                    static_cast<unsigned long long>(play_runtime.creative_slot_applied),
                    static_cast<unsigned long long>(play_runtime.creative_slot_cleared),
                    static_cast<unsigned long long>(play_runtime.creative_slot_rejected),
                    static_cast<unsigned long long>(play_runtime.creative_slot_profiled),
                    static_cast<double>(play_runtime.creative_slot_total_ns) / n,
                    static_cast<unsigned long long>(play_runtime.creative_slot_max_ns),
                    static_cast<double>(play_runtime.creative_slot_jni_ns) / n,
                    static_cast<double>(play_runtime.creative_slot_cold_ns) /
                        static_cast<double>(kCreativeProfileWarmup),
                    static_cast<unsigned long long>(kCreativeProfileWarmup));
        } else {
            log_net("conn=%llu creative slot stats: packets=%llu applied=%llu "
                    "cleared=%llu rejected=%llu (all samples are cold-start)",
                    static_cast<unsigned long long>(index),
                    static_cast<unsigned long long>(play_runtime.creative_slot_packets),
                    static_cast<unsigned long long>(play_runtime.creative_slot_applied),
                    static_cast<unsigned long long>(play_runtime.creative_slot_cleared),
                    static_cast<unsigned long long>(play_runtime.creative_slot_rejected));
        }
    }
    // fix-recv-more：本轮补齐的收包汇总（只在真的收到过这些包时打印；
    // 默认无网运行 0 输出，不改变既有 43 行基线）。
    if (play_runtime.signed_command_packets > 0U ||
        play_runtime.entity_action_packets > 0U ||
        play_runtime.gamemode_change_packets > 0U ||
        play_runtime.pick_item_packets > 0U ||
        play_runtime.keep_alive.out_of_order_total > 0U ||
        play_runtime.keep_alive.unmatched_total > 0U) {
        log_net("conn=%llu fix-recv-more stats: signed_commands=%llu "
                "(explicit_errors=%llu) | entity_action=%llu applied=%llu "
                "state_broadcasts=%llu recipients=%llu | gamemode_change=%llu applied=%llu "
                "broadcasts=%llu | pick_item=%llu applied=%llu rejected=%llu | "
                "keepalive out_of_order=%llu unmatched=%llu",
                static_cast<unsigned long long>(index),
                static_cast<unsigned long long>(play_runtime.signed_command_packets),
                static_cast<unsigned long long>(play_runtime.signed_command_errors),
                static_cast<unsigned long long>(play_runtime.entity_action_packets),
                static_cast<unsigned long long>(play_runtime.entity_action_applied),
                static_cast<unsigned long long>(play_runtime.state_broadcasts),
                static_cast<unsigned long long>(play_runtime.state_recipients),
                static_cast<unsigned long long>(play_runtime.gamemode_change_packets),
                static_cast<unsigned long long>(play_runtime.gamemode_changes),
                static_cast<unsigned long long>(play_runtime.gamemode_broadcasts),
                static_cast<unsigned long long>(play_runtime.pick_item_packets),
                static_cast<unsigned long long>(play_runtime.pick_items_applied),
                static_cast<unsigned long long>(play_runtime.pick_items_rejected),
                static_cast<unsigned long long>(
                    play_runtime.keep_alive.out_of_order_total),
                static_cast<unsigned long long>(play_runtime.keep_alive.unmatched_total));
    }
    // P1-14：放块耗时汇总（只在有**成功放块**的连接上打印；默认无网运行 0 输出）。
    // 口径：jni = 1 次 JNI 主手事务；store = A-7 写 + EV_BLOCK_PLACE 入环（事件派发
    // 的 C++ 侧成本）；broadcast = Ack + Block Update + 单槽同步（socket 写）。
    // 前 kPlaceProfileWarmup 次为冷启动样本（JNI/JIT 预热），不计入热路径均值。
    if (play_runtime.place_profiled > 0U) {
        const double n = static_cast<double>(play_runtime.place_profiled);
        const double cold_n = static_cast<double>(kPlaceProfileWarmup);
        log_net("conn=%llu place profile: n=%llu avg_total_ns=%.1f max_total_ns=%llu "
                "| avg_jni_ns=%.1f (1 JNI: 主手读+state解析+扣1) "
                "| avg_store_ns=%.1f (A-7 写 + EV_BLOCK_PLACE 入环) "
                "| avg_broadcast_ns=%.1f (Ack+BlockUpdate+单槽同步) "
                "| cold_avg_total_ns=%.1f (前 %llu 次含 JNI/JIT 预热)",
                static_cast<unsigned long long>(index),
                static_cast<unsigned long long>(play_runtime.place_profiled),
                static_cast<double>(play_runtime.place_total_ns) / n,
                static_cast<unsigned long long>(play_runtime.place_max_ns),
                static_cast<double>(play_runtime.place_jni_ns) / n,
                static_cast<double>(play_runtime.place_store_ns) / n,
                static_cast<double>(play_runtime.place_broadcast_ns) / n,
                static_cast<double>(play_runtime.place_cold_ns) / cold_n,
                static_cast<unsigned long long>(kPlaceProfileWarmup));
    }
    // N5b：命令 Tab 补全汇总（含真实测量的"每次请求处理耗时"：parse + JNI + Java
    // 补全 + 774 编码 + 帧打包；不含 TCP 发送/客户端 RTT）。只在有过请求时打印，
    // 默认无网运行不受影响。分段均值用 sent+failed 作分母（走过 JNI 的请求）。
    if (play_runtime.suggestion_requests > 0) {
        const std::uint64_t profiled =
            play_runtime.suggestions_sent + play_runtime.suggestions_failed;
        const double avg_ns = profiled > 0U
                                  ? static_cast<double>(play_runtime.suggestion_total_ns) /
                                        static_cast<double>(profiled)
                                  : 0.0;
        const double parse_avg_ns =
            profiled > 0U ? static_cast<double>(play_runtime.suggestion_parse_ns) /
                                static_cast<double>(profiled)
                          : 0.0;
        const double jni_avg_ns =
            profiled > 0U ? static_cast<double>(play_runtime.suggestion_jni_ns) /
                                static_cast<double>(profiled)
                          : 0.0;
        const double append_avg_ns =
            profiled > 0U ? static_cast<double>(play_runtime.suggestion_append_ns) /
                                static_cast<double>(profiled)
                          : 0.0;
        log_net("conn=%llu command suggestions stats: requests=%llu sent=%llu failed=%llu "
                "rate_limited=%llu | processing (parse+JNI+Java+encode) total=%llu ns "
                "avg=%.1f ns max=%llu ns | split avg: parse=%.1f ns "
                "jni+java+encode=%.1f ns frame=%.1f ns",
                static_cast<unsigned long long>(index),
                static_cast<unsigned long long>(play_runtime.suggestion_requests),
                static_cast<unsigned long long>(play_runtime.suggestions_sent),
                static_cast<unsigned long long>(play_runtime.suggestions_failed),
                static_cast<unsigned long long>(play_runtime.suggestions_limited),
                static_cast<unsigned long long>(play_runtime.suggestion_total_ns), avg_ns,
                static_cast<unsigned long long>(play_runtime.suggestion_max_ns),
                parse_avg_ns, jni_avg_ns, append_avg_ns);
    }
    if (!conn_player_name.empty()) {
        mc_net_player_unregister(conn_player_name.c_str());
        log_net("unregister player \"%s\"", conn_player_name.c_str());
    }
    {
        std::lock_guard<std::mutex> guard(clients_mutex_);
        clients_.erase(socket_handle);
        if (active_clients_ > 0) {
            --active_clients_;
        }
        idle_cv_.notify_all();
    }
    if (play_runtime.slot) {
        // 先把断线前已入队的帧写完再关闭 socket；超时则放弃，避免慢客户端挂死连接线程。
        (void)play_slot_drain(play_runtime.slot);
        // shutdown 先唤醒可能阻塞在 send 的 writer，再拿 write_mutex 保证 close 时
        // 没有 writer 仍在使用该句柄（句柄可能被系统复用）。
        shutdown_socket(client);
        {
            std::lock_guard<std::mutex> guard(play_runtime.slot->write_mutex);
        }
    } else {
        shutdown_socket(client);
    }
    close_socket(client);
    log_net("close conn=%llu", static_cast<unsigned long long>(index));
}

bool Acceptor::handle_packet(ConnectionState& state, std::int32_t& offered_protocol,
                             const PacketView& packet, WriteBuffer& out, bool& close_after,
                             bool& status_sent, std::string& why, std::string& out_player_name,
                             NetCodec* codec) {
    switch (state) {
        case ConnectionState::handshaking: {
            HandshakeInfo info;
            std::string error;
            if (!handshake_parse(packet, info, error)) {
                why = error;
                return false;
            }
            offered_protocol = info.protocol_version;
            state = connection_state_from_next_state(info.next_state);
            log_net("handshake protocol=%d address=\"%s\" port=%u next_state=%d",
                    info.protocol_version, info.server_address.c_str(),
                    static_cast<unsigned>(info.server_port), info.next_state);
            if (state == ConnectionState::closed) {
                why = "handshake: unsupported next_state";
                return false;
            }
            return true;
        }
        case ConnectionState::status: {
            if (packet.id == kPacketIdStatusRequest) {
                if (status_sent) {
                    return true;  // 重复请求：忽略
                }
                if (legacy_world_) {
                    StatusConfig status = status_;
                    status.online_players = static_cast<std::int32_t>(
                        legacy_players_.load(std::memory_order_relaxed));
                    append_status_response(out, status);
                } else {
                    append_status_response(out, status_);
                }
                status_sent = true;
                (void)status_requests_.fetch_add(1, std::memory_order_relaxed);
                log_net("status response: protocol=%d online=%d max=%d",
                        status_.protocol, status_.online_players, status_.max_players);
                return true;
            }
            if (packet.id == kPacketIdPing) {
                std::int64_t payload = 0;
                CodecError code = CodecError::none;
                if (!parse_ping_payload(packet, payload, code)) {
                    why = std::string("ping: invalid payload (") + codec_error_name(code) + ")";
                    return false;
                }
                append_pong(out, payload);
                (void)pongs_.fetch_add(1, std::memory_order_relaxed);
                log_net("ping 0x%llX -> pong 0x%llX",
                        static_cast<unsigned long long>(payload),
                        static_cast<unsigned long long>(payload));
                close_after = true;  // SLP 结束，服务端主动关闭
                return true;
            }
            why = "status: unexpected packet id";
            return false;
        }
        case ConnectionState::login: {
            if (offered_protocol != (legacy_world_ ? legacy340::kProtocolVersion : kProtocolVersion)) {
                append_login_disconnect(out, legacy_world_
                    ? "This AstriumCore listener requires Minecraft 1.12.2 (protocol 340)."
                    : "AstriumCore requires Minecraft 1.21.11 (protocol 774).");
                close_after = true;
                return true;
            }
            if (!login_ready_.load(std::memory_order_acquire)) {
                append_login_disconnect(out, "服务器正在启动，请稍后重试。");
                close_after = true;
                return true;
            }
            // P2-01：LOGIN 状态机（协议 774 实测流程）
            //   online-mode=true：Login Start → Encryption Request(0x01)
            //     → Encryption Response(0x01) → RSA 解密 / AES 安装 → hasJoined
            //     → Set Compression(0x03) → Login Success(0x02)
            //   online-mode=false：Login Start →（跳过加密）→ Set Compression → Login Success
            // 两条路径汇合到下面的"封禁 / 上限 / 注册 / 玩家存档 / Login Success"共享段。
            LoginStartInfo info;
            std::uint8_t uuid[16] = {};

            if (online_mode_ && codec != nullptr && codec->awaiting_encryption) {
                // ---- Encryption Response → RSA 解密 → 会话校验 ----
                if (packet.id != kPacketIdLoginEncryptionResponse) {
                    why = "login: expected Encryption Response(0x01), got " +
                          packet_id_text(packet.id);
                    return false;
                }
                if (rsa_ == nullptr || !rsa_->ready()) {
                    log_net("login rejected: online mode without RSA key pair (internal)");
                    append_login_disconnect(out, "服务器内部错误：RSA 密钥未就绪");
                    close_after = true;
                    return true;
                }
                LoginEncryptionResponse response;
                std::string parse_error;
                if (!login_encryption_response_parse(packet, response, parse_error)) {
                    log_net("login: Encryption Response parse failed: %s", parse_error.c_str());
                    append_login_disconnect(out, "Encryption Response 格式错误：" + parse_error);
                    close_after = true;
                    return true;
                }
                std::vector<std::uint8_t> challenge_plain;
                std::vector<std::uint8_t> secret_plain;
                std::string crypt_error;
                const bool challenge_ok =
                    rsa_->decrypt_pkcs1(response.encrypted_challenge.data(),
                                        response.encrypted_challenge.size(), challenge_plain,
                                        crypt_error);
                const bool secret_ok =
                    challenge_ok && rsa_->decrypt_pkcs1(response.encrypted_secret.data(),
                                                        response.encrypted_secret.size(),
                                                        secret_plain, crypt_error);
                if (!challenge_ok || !secret_ok) {
                    log_net("login rejected: RSA decrypt failed name=%s err=%s",
                            codec->pending_login_name.c_str(), crypt_error.c_str());
                    append_login_disconnect(out, "验证失败：加密握手解密错误");
                    close_after = true;
                    return true;
                }
                // verify token 常量时间比较（等价于 vanilla Arrays.equals）
                bool token_match = challenge_plain.size() == sizeof(codec->verify_token);
                std::uint8_t token_diff = 0;
                if (token_match) {
                    for (std::size_t i = 0; i < sizeof(codec->verify_token); ++i) {
                        token_diff |= static_cast<std::uint8_t>(
                            challenge_plain[i] ^ codec->verify_token[i]);
                    }
                }
                token_match = token_match && token_diff == 0;
                if (!token_match) {
                    log_net("login rejected: verify token mismatch name=%s",
                            codec->pending_login_name.c_str());
                    append_login_disconnect(out, "验证失败：verify token 不匹配");
                    close_after = true;
                    return true;
                }
                if (secret_plain.size() != 16U) {
                    log_net("login rejected: shared secret length %zu (expected AES-128 = 16)",
                            secret_plain.size());
                    append_login_disconnect(out, "验证失败：shared secret 长度非法（期望 AES-128）");
                    close_after = true;
                    return true;
                }
                // 安装 AES-128-CFB8（IV = sharedSecret 本身）；此后**所有**出站包加密。
                if (!codec->enc_cipher.init(secret_plain.data(), 16U) ||
                    !codec->dec_cipher.init(secret_plain.data(), 16U)) {
                    log_net("login rejected: AES init failed name=%s",
                            codec->pending_login_name.c_str());
                    append_login_disconnect(out, "服务器内部错误：AES 初始化失败");
                    close_after = true;
                    return true;
                }
                std::memcpy(codec->shared_secret, secret_plain.data(), 16U);
                codec->encrypted = true;
                const std::string server_hash = mc::net::minecraft_server_hash(
                    "", codec->shared_secret, 16U, codec->pending_public_key);
                mc::net::SessionProfile profile;
                std::string auth_error;
                if (!mc::net::session_has_joined(session_server_, codec->pending_login_name,
                                                 server_hash, profile, auth_error)) {
                    log_net("login rejected: session verification failed name=%s "
                            "server_hash=%s err=%s",
                            codec->pending_login_name.c_str(), server_hash.c_str(),
                            auth_error.c_str());
                    append_login_disconnect(
                        out, "验证失败：无法确认正版登录（" + auth_error + "）");
                    close_after = true;
                    return true;
                }
                codec->awaiting_encryption = false;
                codec->has_auth_uuid = true;
                std::memcpy(codec->auth_uuid, profile.uuid, sizeof(codec->auth_uuid));
                info.name = profile.name;
                info.has_client_uuid = true;
                std::memcpy(uuid, profile.uuid, sizeof(uuid));
                log_net("login encrypted: name=%s authenticated_uuid=%02x%02x%02x%02x... "
                        "server_hash=%s aes=aes-128-cfb8 session=hasJoined(200)",
                        profile.name.c_str(), profile.uuid[0], profile.uuid[1],
                        profile.uuid[2], profile.uuid[3], server_hash.c_str());
            } else {
                if (packet.id != kPacketIdLoginStart) {
                    why = "login: unexpected packet id";
                    return false;
                }
                // N2：解析 Login Start → 名字校验。
                std::string error;
                if (!login_start_parse(packet, info, error)) {
                    log_net("login start parse failed: %s", error.c_str());
                    append_login_disconnect(out, "Login Start 格式错误：" + error);
                    close_after = true;
                    return true;
                }
                if (!login_name_valid(info.name)) {
                    log_net("login rejected: illegal name (bytes=%zu)", info.name.size());
                    append_login_disconnect(out, "非法用户名：仅允许 1-16 个字符（A-Z a-z 0-9 _）");
                    close_after = true;
                    return true;
                }
                if (online_mode_) {
                    // ---- 正版模式：发 Encryption Request，等 Encryption Response ----
                    if (codec == nullptr) {
                        why = "login: internal codec missing";
                        return false;
                    }
                    if (rsa_ == nullptr || !rsa_->ready()) {
                        log_net("login rejected: online mode without RSA key pair (internal)");
                        append_login_disconnect(out, "服务器内部错误：RSA 密钥未就绪");
                        close_after = true;
                        return true;
                    }
                    if (!mc::net::random_bytes(codec->verify_token,
                                               sizeof(codec->verify_token))) {
                        log_net("login rejected: verify token generation failed");
                        append_login_disconnect(out, "服务器内部错误：随机数生成失败");
                        close_after = true;
                        return true;
                    }
                    codec->pending_login_name = info.name;
                    codec->pending_public_key = rsa_->public_der();
                    append_login_encryption_request(out, "",
                                                    codec->pending_public_key.data(),
                                                    codec->pending_public_key.size(),
                                                    codec->verify_token,
                                                    sizeof(codec->verify_token), true);
                    codec->awaiting_encryption = true;
                    log_net("login: sent Encryption Request(0x%X) serverId=\"\" pubkey=%zuB "
                            "verifyToken=4B shouldAuthenticate=1 name=%s",
                            static_cast<unsigned>(kPacketIdLoginEncryptionRequest),
                            codec->pending_public_key.size(), info.name.c_str());
                    return true;
                }
                if (mc_net_offline_uuid(info.name.c_str(), uuid) != 0) {
                    log_net("login rejected: offline uuid failed for \"%s\"", info.name.c_str());
                    append_login_disconnect(out, "服务器内部错误：离线 UUID 生成失败");
                    close_after = true;
                    return true;
                }
            }
            // L-P1-04：封禁 / IP 封禁 / 白名单登录拦截。
            // 数据源由 bans 模块一次性装载成不可变快照；这里只有一次 shared_lock + 哈希查表，
            // 零文件 IO（磁盘文件损坏时 fail-closed，绝不放行被禁玩家）。
            {
                const char* peer_ip = current_conn_ip();
                const auto check_start = std::chrono::steady_clock::now();
                const int ban_code = mc_bans_login_check(uuid, info.name.c_str(), peer_ip, 0);
                const auto check_end = std::chrono::steady_clock::now();
                const long long check_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(
                                               check_end - check_start)
                                               .count();
                if (ban_code != MC_BANS_ALLOW) {
                    char denial[MC_BANS_DENIAL_CAP] = {};
                    (void)mc_bans_describe_denial(ban_code, uuid, info.name.c_str(), peer_ip,
                                                  denial, sizeof(denial));
                    const char* kind =
                        (ban_code == MC_BANS_DENY_PLAYER_BAN)
                            ? "player-banned"
                            : ((ban_code == MC_BANS_DENY_IP_BAN)
                                   ? "ip-banned"
                                   : ((ban_code == MC_BANS_DENY_WHITELIST)
                                          ? "not-whitelisted"
                                          : "data-unavailable"));
                    log_net("login rejected: %s name=\"%s\" ip=%s check_ns=%lld denial=\"%s\"",
                            kind, info.name.c_str(), peer_ip, check_ns, denial);
                    append_login_disconnect(out, denial);
                    close_after = true;
                    return true;
                }
                log_net("login check name=\"%s\" ip=%s result=allow check_ns=%lld",
                        info.name.c_str(), peer_ip, check_ns);
            }

            const std::int32_t max_players = max_players_.load(std::memory_order_relaxed);
            const int registered = mc_net_player_register_limited(info.name.c_str(), uuid,
                                                                  max_players);
            if (registered == -4) {
                log_net("login rejected: server full (max=%d)", static_cast<int>(max_players));
                append_login_disconnect(out, "服务器已满（max-players=" +
                                                 std::to_string(max_players) + "）");
                close_after = true;
                return true;
            }
            if (registered == -1) {
                log_net("login rejected: duplicate name=\"%s\"", info.name.c_str());
                append_login_disconnect(out, "该用户名已在线，请更换用户名");
                close_after = true;
                return true;
            }
            if (registered == -2) {
                log_net("login rejected: player registry allocation failed (online=%d)",
                        mc_net_player_count());
                append_login_disconnect(out, "服务器暂时无法接收更多玩家（内存不足）");
                close_after = true;
                return true;
            }
            if (registered != 0) {
                log_net("login rejected: register rc=%d", registered);
                append_login_disconnect(out, "用户名非法");
                close_after = true;
                return true;
            }

            char uuid_hex[37] = {};
            std::snprintf(uuid_hex, sizeof(uuid_hex),
                          "%02x%02x%02x%02x-%02x%02x-%02x%02x-%02x%02x-%02x%02x%02x%02x%02x%02x",
                          uuid[0], uuid[1], uuid[2], uuid[3], uuid[4], uuid[5], uuid[6],
                          uuid[7], uuid[8], uuid[9], uuid[10], uuid[11], uuid[12], uuid[13],
                          uuid[14], uuid[15]);
            // L-P1-04：进服读玩家存档（world/playerdata/<uuid>.dat）。
            // 会话是连接线程局部状态：退服时（serve_client 清理段）把最新位置/时间戳写回，
            // 未知标签原样保留。读失败只记录并继续登录（退服不写坏档），绝不静默成功。
            {
                mc_player_profile pd_profile{};
                const int pd_rc = mc_playerdata_session_begin(uuid_hex, &pd_profile);
                if (pd_rc == MC_PD_OK) {
                    log_net("playerdata load name=\"%s\" uuid=%s pos=(%.2f,%.2f,%.2f) "
                            "health=%.2f food=%d xp=%d tags=%d nbt_bytes=%lld",
                            info.name.c_str(), uuid_hex, pd_profile.pos[0],
                            pd_profile.pos[1], pd_profile.pos[2], pd_profile.health,
                            pd_profile.food_level, pd_profile.xp_level, pd_profile.tag_count,
                            static_cast<long long>(pd_profile.nbt_bytes));
                } else if (pd_rc == 1) {
                    log_net("playerdata new player (no .dat) uuid=%s（退服时生成新档）",
                            uuid_hex);
                } else {
                    log_net("playerdata load FAILED rc=%d err=\"%s\"（登录继续；退服不写坏档）",
                            pd_rc, mc_playerdata_last_error());
                }
            }
            out_player_name = info.name;  // 断线时据此注销
            // P2-01：Set Compression（vanilla 在 Login Success 之前发；该包自身**不压缩**，
            // 从下一个包起生效 —— 由 PacketCompressor::enable_after_next_frame 保证）。
            // 正版模式此时 AES 已启用：Set Compression 帧加密但未压缩（与 vanilla 一致）。
            if (codec != nullptr && compression_threshold_ >= 0) {
                append_login_set_compression(out, compression_threshold_);
                codec->compressor.enable_after_next_frame(compression_threshold_);
                log_net("login: Set Compression(0x%X) threshold=%d (self uncompressed; "
                        "subsequent packets compressed; encryption=%s)",
                        static_cast<unsigned>(kPacketIdLoginSetCompression),
                        compression_threshold_, codec->encrypted ? "aes-128-cfb8" : "off");
            }
            append_login_success(out, uuid, info.name);
            log_net("login success name=\"%s\" uuid=%s client_uuid=%s online=%d "
                    "encrypted=%s compression_threshold=%d",
                    info.name.c_str(), uuid_hex,
                    info.has_client_uuid ? "yes(774)" : "no(legacy)", mc_net_player_count(),
                    codec != nullptr && codec->encrypted ? "aes-128-cfb8" : "off",
                    compression_threshold_);
            // 1.20.2+：Login Success 之后客户端会发 Login Acknowledged(0x03)，
            // 不能直接进 PLAY —— 必须先完成 CONFIGURATION 阶段（见 config_state.h）。
            state = ConnectionState::login_acknowledged;
            return true;
        }
        case ConnectionState::login_acknowledged: {
            // Login Success 已发；这里只接受 Serverbound Login Acknowledged(0x03)。
            if (packet.id != kPacketIdLoginAcknowledged) {
                why = "login: expected Login Acknowledged(0x03), got " + packet_id_text(packet.id);
                return false;
            }
            // 进入 CONFIGURATION：按 vanilla 顺序先发 Update Enabled Features(0x0C)
            // 和 Select Known Packs(0x0E)；等客户端回 Select Known Packs(0x07)
            // 后再发 Registry Data（顺序来自真实 1.21.11 反汇编/抓包）。
            append_config_feature_flags(out);
            append_config_select_known_packs(out);
            state = ConnectionState::configuration;
            log_net("config: Login Acknowledged -> CONFIGURATION, sent "
                    "Update Enabled Features(0x0C) + Select Known Packs(0x0E, "
                    "minecraft:core:1.21.11)");
            return true;
        }
        case ConnectionState::configuration: {
            if (packet.id == kConfigServerboundSelectKnownPacks) {
                std::vector<KnownPackInfo> packs;
                std::string error;
                if (!config_known_packs_parse(packet, packs, error)) {
                    why = "configuration: " + error;
                    return false;
                }
                const bool has_core = config_known_packs_has_core(packs);
                append_config_registry_data(out, has_core);
                // 真实客户端在 Finish Configuration 时校验 tag 绑定：Registry Data
                // 之后、Finish Configuration 之前必须发 Update Tags(0x0D)。
                append_config_update_tags(out, has_core);
                append_config_finish(out);
                state = ConnectionState::configuration_await_finish;
                const ConfigUpdateTagsStats tags = config_update_tags_stats(has_core);
                log_net("config: client Select Known Packs: %zu pack(s), core=%s -> sent "
                        "Registry Data (%zu registries / %zu entries, %s) + "
                        "Update Tags(0x%X) (%zu registries / %zu tags / %zu entry ids, "
                        "%zu bytes frame, pre-serialized; skipped required=%zu optional=%zu "
                        "missing-nested=%zu) + Finish Configuration(0x03)",
                        packs.size(), has_core ? "yes" : "no",
                        config_registry_count(has_core),
                        config_registry_entry_count(has_core),
                        has_core ? "ID-only, client core pack supplies NBT"
                                 : "full NBT registries",
                        static_cast<unsigned>(mc::net::kConfigClientboundUpdateTags),
                        tags.registry_count, tags.tag_count, tags.entry_ref_count,
                        tags.frame_bytes, tags.skipped_required, tags.skipped_optional,
                        tags.skipped_missing_nested);
                return true;
            }
            if (is_ignorable_config_packet(packet.id)) {
                // Client Information / Plugin Message / Keep Alive 等：无副作用，忽略。
                log_net("config: ignore benign packet id=%s", packet_id_text(packet.id).c_str());
                return true;
            }
            why = "configuration: unexpected packet id " + packet_id_text(packet.id);
            return false;
        }
        case ConnectionState::configuration_await_finish: {
            if (packet.id == kConfigServerboundFinishConfiguration) {
                state = ConnectionState::play;
                log_net("config: client Finish Configuration ack -> PLAY, "
                        "sending initial sequence (Join Game / position / chunks)");
                return true;
            }
            if (is_ignorable_config_packet(packet.id)) {
                log_net("config: ignore packet id=%s while waiting Finish Configuration",
                        packet_id_text(packet.id).c_str());
                return true;
            }
            why = "configuration: unexpected packet id " + packet_id_text(packet.id) +
                  " while waiting Finish Configuration";
            return false;
        }
        case ConnectionState::play: {
            // PLAY 阶段的 serverbound 包由 serve_client() 调用 handle_play_packet()
            // 处理（那里持有每连接的 KeepAlive / Client Information 运行态）。
            // handle_packet 的签名固定在 acceptor.h，无法携带这些状态，所以本分支
            // 只做防御：正常路径永远不会以 play 状态调用 handle_packet。
            why = "internal: PLAY packet must be dispatched by handle_play_packet";
            return false;
        }
        case ConnectionState::legacy_play:
        case ConnectionState::closed:
        default: {
            why = "packet received in closed state";
            return false;
        }
    }
}

}  // namespace mc::net

void mc_acceptor_set_pvp(int enabled) {
    mc::net::g_pvp_enabled.store(enabled != 0, std::memory_order_relaxed);
}

int mc_acceptor_pvp(void) {
    return mc::net::g_pvp_enabled.load(std::memory_order_relaxed) ? 1 : 0;
}

void mc_acceptor_set_do_tile_drops(int enabled) {
    mc::net::g_do_tile_drops.store(enabled != 0, std::memory_order_relaxed);
}

int mc_acceptor_do_tile_drops(void) {
    return mc::net::g_do_tile_drops.load(std::memory_order_relaxed) ? 1 : 0;
}

// round 145：Java 侧死亡规则镜像 / 关停持久化读取（level.dat game_rules）。
void mc_acceptor_set_keep_inventory(int enabled) {
    mc::net::g_keep_inventory.store(enabled != 0, std::memory_order_relaxed);
}

int mc_acceptor_keep_inventory(void) {
    return mc::net::g_keep_inventory.load(std::memory_order_relaxed) ? 1 : 0;
}

void mc_acceptor_set_immediate_respawn(int enabled) {
    mc::net::g_immediate_respawn.store(enabled != 0, std::memory_order_relaxed);
}

int mc_acceptor_immediate_respawn(void) {
    return mc::net::g_immediate_respawn.load(std::memory_order_relaxed) ? 1 : 0;
}

void mc_acceptor_set_death_rules(int keep_inventory, int immediate_respawn) {
    mc::net::g_keep_inventory.store(keep_inventory != 0, std::memory_order_relaxed);
    mc::net::g_immediate_respawn.store(immediate_respawn != 0, std::memory_order_relaxed);
}

// round 146：max_block_modifications 镜像 / 关停持久化读取（level.dat game_rules）。
void mc_acceptor_set_max_block_modifications(int limit) {
    mc::net::g_max_block_modifications.store(limit < 1 ? 1 : limit,
                                             std::memory_order_relaxed);
}

int mc_acceptor_max_block_modifications(void) {
    return mc::net::g_max_block_modifications.load(std::memory_order_relaxed);
}

// round 143：Java /tp 主动推送入口（NativeBridge.serverTeleport）。任意线程可调；
// 最近一次覆盖旧值；tick_world 开头采纳（见 adopt_java_server_teleports_tick）。
// round 144：doImmediateRespawn 请求入口（NativeBridge.requestImmediateRespawn）。
void mc_acceptor_request_immediate_respawn(int entity_id) {
    mc::net::request_immediate_respawn(static_cast<std::int32_t>(entity_id));
}

void mc_acceptor_note_server_teleport(int entity_id, double x, double y, double z,
                                      double yaw, double pitch) {
    if (entity_id <= 0 || !std::isfinite(x) || !std::isfinite(y) || !std::isfinite(z) ||
        !std::isfinite(yaw) || !std::isfinite(pitch)) {
        return;
    }
    std::lock_guard<std::mutex> guard(g_java_tp_mutex);
    AcceptorJavaServerTeleport entry;
    entry.x = x;
    entry.y = y;
    entry.z = z;
    entry.yaw = yaw;
    entry.pitch = pitch;
    g_java_tp_pending[static_cast<std::int32_t>(entity_id)] = entry;
}
