// ============================================================================
//  Astrium 原生插件加载器 / 事件派发器（纯 C++ 宿主侧，Windows LoadLibrary 实现）
//
//  文件职责
//  1) 目录扫描（不递归）-> 逐插件 LoadLibrary + 解析导出 + ABI 校验 + init/enable
//  2) 按 kind 分桶的订阅表 -> astrium_host_dispatch 热路径（目标 ≤ 5 ns/订阅者）
//  3) 生命周期：disable（逆序）-> 丢弃订阅 -> FreeLibrary；热重载
//  4) 从 bridge 事件环读取 EV_BLOCK2 -> 翻译成 AstriumBlockEvent -> 派发 / 取消回滚
//
//  性能说明
//  - 宿主 Debug 预设为 /Od；派发是门禁/基准关注的热路径，本 TU 按仓库既有做法
//    （见 src/bridge/store.cpp）单独开启默认优化，不影响其他翻译单元或 ABI。
//  - 派发循环是连续内存上的直接函数指针调用，无虚函数、无字符串、无分配。
// ============================================================================
#include "host.h"
#include "batch.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <new>
#include <string>
#include <vector>

#if defined(_MSC_VER)
#pragma runtime_checks("", off)
#pragma optimize("", on)
#endif

#if defined(_WIN32)
#include <windows.h>
#else
#include <dlfcn.h>
#include <dirent.h>
#include <sys/stat.h>
#include <sys/types.h>
#endif

#include "mcchajian/bridge/abi.h"
#include "store.h"
// v1.2 玩家事件 / 实体自动绑定：
//  - 实体池（契约 docs/contracts/entity-pool-v1.md，48B/槽冻结）由 bridge 提供；
//  - 影子层绑定 API（mc_shadow_dispatch_bind_entity / 布局字节数）由 bridge 提供；
//  - 影子对象分配器（mc_shadow_obj_alloc）由 bridge 提供。
// 三者都是 bridge 的导出符号，宿主 exe 经导入库链接（方向 host -> bridge，正常）。
#include "entitypool.h"
#include "shadowdispatch.h"
#include "shadowmem.h"

// 生成的分发表表体（tools/codegen/gen-nms/out/cpp/shadow_dispatch_table.h）：
// 只需要用它按 (class, member, descriptor) 找到 Entity.getX/getY/getZ 的 (methodId,
// sigHash)，再走与 Java ShadowDispatch 完全相同的 JNI 入口做"影子层读回坐标"。
// 生成物不存在时（干净工作区）模块仍可编译：能力降级为明确失败，不伪造坐标。
// 私有构建通过 /DMC_SHADOW_DISPATCH_TABLE_OVERRIDE /I<dir> 提供生成物；此时
// __has_include 看不到相对路径，必须认 override 宏，否则宿主影子表会被编译成 0 项。
#if defined(MC_SHADOW_DISPATCH_TABLE_OVERRIDE)
#  define ASTRIUM_HAVE_SHADOW_TABLE 1
#elif defined(__has_include)
#  if __has_include("../../../tools/codegen/gen-nms/out/cpp/shadow_dispatch_table.h")
#    define ASTRIUM_HAVE_SHADOW_TABLE 1
#  endif
#endif
#ifndef ASTRIUM_HAVE_SHADOW_TABLE
#  define ASTRIUM_HAVE_SHADOW_TABLE 0
#endif
#if ASTRIUM_HAVE_SHADOW_TABLE
#  if defined(MC_SHADOW_DISPATCH_TABLE_OVERRIDE)
#    include "shadow_dispatch_table.h"
#  else
#    include "../../../tools/codegen/gen-nms/out/cpp/shadow_dispatch_table.h"
#  endif
#endif

// ---------------------------------------------------------------- ABI 布局冻结
// ABI v1 的结构体是"二进制契约"：x64 上 MSVC / GCC / Clang 布局一致，这里在**宿主
// 编译期**固化下来。任何偏移意外变化都会编译失败（而不是运行时静默错位）。
static_assert(ASTRIUM_ABI_VERSION == 1, "ABI 版本必须由版本号宏单点定义");
static_assert(sizeof(AstriumBlockEvent) == 28, "AstriumBlockEvent must stay 28 bytes");
static_assert(offsetof(AstriumBlockEvent, prev_state) == 12, "block.prev_state offset freeze");
static_assert(offsetof(AstriumBlockEvent, player_id) == 16, "block.player_id offset freeze");
static_assert(offsetof(AstriumBlockEvent, cancellable) == 20, "block.cancellable offset freeze");
static_assert(offsetof(AstriumBlockEvent, cancelled) == 24, "block.cancelled offset freeze");
static_assert(sizeof(AstriumPlayerEvent) == 68, "AstriumPlayerEvent must stay 68 bytes");
static_assert(sizeof(AstriumTickEvent) == 8, "AstriumTickEvent must stay 8 bytes");
#if UINTPTR_MAX == UINT64_MAX
static_assert(offsetof(AstriumHostApi, abi_version) == 0, "host_api.abi_version offset freeze");
static_assert(offsetof(AstriumHostApi, host) == 8, "host_api.host offset freeze");
static_assert(offsetof(AstriumHostApi, subscribe) == 56, "host_api.subscribe offset freeze");
static_assert(offsetof(AstriumHostApi, plugin_data_dir) == 64,
              "host_api.plugin_data_dir offset freeze");
// 以下为 v1.1 兼容追加段：老插件按前缀读取，偏移不得再生变化。
static_assert(offsetof(AstriumHostApi, abi_minor) == 72, "host_api.abi_minor offset freeze");
static_assert(offsetof(AstriumHostApi, struct_size) == 76, "host_api.struct_size offset freeze");
static_assert(offsetof(AstriumHostApi, query_capability) == 80,
              "host_api.query_capability offset freeze");
static_assert(offsetof(AstriumHostApi, reserved) == 88, "host_api.reserved offset freeze");
static_assert(sizeof(AstriumHostApi) == 152, "AstriumHostApi must stay 152 bytes on x64");
static_assert(sizeof(AstriumBatchApi) == 24, "AstriumBatchApi must stay 24 bytes on x64");
static_assert(sizeof(AstriumBatchStatusApi) == 24,
              "AstriumBatchStatusApi must stay 24 bytes on x64");
static_assert(sizeof(AstriumPluginInfo) == 32, "AstriumPluginInfo must stay 32 bytes on x64");
// v1.2 兼容追加（只加能力/结构体，不改 abi_version；旧插件按前缀读取，完全不受影响）。
static_assert(sizeof(AstriumEntityState) == 56, "AstriumEntityState must stay 56 bytes on x64");
static_assert(offsetof(AstriumEntityState, x) == 16, "entity_state.x offset freeze");
static_assert(offsetof(AstriumEntityState, health) == 40, "entity_state.health offset freeze");
static_assert(sizeof(AstriumPlayerState) == 112, "AstriumPlayerState must stay 112 bytes on x64");
static_assert(offsetof(AstriumPlayerState, x) == 16, "player_state.x offset freeze");
static_assert(offsetof(AstriumPlayerState, name) == 48, "player_state.name offset freeze");
static_assert(sizeof(AstriumEntityApi) == 56, "AstriumEntityApi must stay 56 bytes on x64");
#endif

// ---------------------------------------------------------------- 内部结构
// 与 plugin.h 的不透明声明同名同型：插件只拿到指针，看不到这些字段。
struct AstriumPlugin {
    using InitFn    = int (ASTRIUM_CALL *)(const AstriumHostApi*, AstriumPluginInfo*);
    using LifeFn    = int (ASTRIUM_CALL *)(AstriumPlugin*);
    using SetSelfFn = void (ASTRIUM_CALL *)(AstriumPlugin*);

    void*       module      = nullptr;
    InitFn      fn_init     = nullptr;
    LifeFn      fn_enable   = nullptr;
    LifeFn      fn_disable  = nullptr;
    SetSelfFn   fn_set_self = nullptr;

    std::string id;
    std::string name;
    std::string version;
    std::string path;
    std::string data_dir;

    bool        enabled   = false;
    std::size_t sub_count = 0;
};

// host 内 jvm_host.cpp 维护的 "网络 entity_id → Java McPlayer 实体池槽" 映射。
// 玩家槽身份统一到 Java 侧槽，避免同一玩家在实体池占两份槽。
int mc_host_player_pool_slot(int entity_id);

namespace {

constexpr std::size_t kMaxKind          = ASTRIUM_EV_KIND_COUNT; // 6
constexpr std::size_t kMaxSubsPerKind   = 4096;                  // 防御性上限（全部插件合计）
constexpr std::size_t kMaxSubsPerPlugin = 256;
constexpr std::size_t kIdMaxLen         = 63;
constexpr std::size_t kMaxEventRecords  = 4096;                  // 单次 pump 上限（防环异常）

// v1.2：玩家事件队列 / 实体池上限
//  - 实体池容量由 bridge 实体模块定义（当前 512），这里给出编译期数组上界；
//    运行期仍以 mc_entity_pool_capacity() 为准（多出来的槽只记日志、不越界访问）。
//  - 玩家名 63 字节 + NUL（与 AstriumPlayerEvent.name 一致）。
constexpr std::size_t kMaxEntitySlots   = MC_ENTITY_POOL_CAPACITY;
// 玩家注册/宿主玩家表不再设固定上限：在线数与待派发队列按需增长，实际并发由
// --max-players / server.properties max-players 控制，实体池槽位是最终资源约束。
constexpr std::size_t kPlayerNameBytes  = 64;
constexpr std::int32_t kNoPoolSlot      = -1;
constexpr std::uint32_t kNoPoolUid      = 0;
constexpr std::uint64_t kNoTick         = ~static_cast<std::uint64_t>(0);

// EV_BLOCK2：store 提交产生的方块变化（契约 store-event-v1 §3，与 bridge 侧数值一致）
constexpr std::uint64_t kEvBlock2 = 3ULL;

struct Sub {
    AstriumEventFn fn;
    void*          user;
    AstriumPlugin* owner; // 合成订阅者为 kSyntheticOwner（非解引用指针）
};

// 合成订阅者标记：只用于基准，shutdown 统一清理，永不作为 owner 解引用。
AstriumPlugin* const kSyntheticOwner = reinterpret_cast<AstriumPlugin*>(static_cast<std::uintptr_t>(1));

// ---------------------------------------------------------------- v1.2 玩家 / 实体绑定状态
// 发布给插件与实体池的坐标由 tick 线程推进。网络线程在同一互斥锁下暂存最新坐标。
struct PlayerRecord {
    std::int32_t  player_id   = 0;                 // 0 = 空闲（网络层 id 必须 > 0）
    char          name[kPlayerNameBytes] = {};     // NUL 结尾 UTF-8（与事件同源）
    double        x = 0.0, y = 0.0, z = 0.0;       // 网络层上报的真实坐标
    double        health = 20.0;                   // 玩家实体池初始血量（20 = 满血）
    bool          has_position = false;            // false：还没发布首帧位置（不进池）
    double        pending_x = 0.0, pending_y = 0.0, pending_z = 0.0;
    bool          position_pending = false;
    std::int32_t  pool_slot = kNoPoolSlot;         // 实体池槽号；-1 = 未入池
    std::uint32_t pool_uid  = kNoPoolUid;          // 入池时的槽 id（槽复用检测）
    bool          pool_slot_owned = false;         // true = 本层新建；false = 复用 Java McPlayer 槽
};

// 跨线程待派发的 join/leave 事件（网络连接线程入队，tick 线程消费）。
struct PendingPlayerEvent {
    std::int32_t player_id = 0;
    std::int32_t is_leave  = 0;
    std::int32_t has_position = 0;             // 1 = x/y/z 是 join 后紧跟上报的首帧真实位置
    double       x = 0.0, y = 0.0, z = 0.0;
    char         name[kPlayerNameBytes] = {};
};

// 实体池槽 -> 影子对象 的自动绑定记录（索引 = 槽号；tick 线程独占）。
struct ShadowSlotBinding {
    void*         shadow_obj = nullptr; // mc_shadow_obj_alloc() 的指针（宿主持有）
    std::uint32_t pool_uid   = kNoPoolUid;
    bool          bound      = false;
};

struct PlayerTable {
    std::mutex          mutex;                     // 保护下面全部字段（网络线程 / tick 线程）
    std::vector<PlayerRecord>       online;        // 按需增长，无固定上限
    std::vector<PendingPlayerEvent> pending;       // join/leave 待派发队列（按需增长）
    std::uint64_t       dropped = 0;               // 内存不足等异常丢弃数（不静默）
    std::uint64_t       joins = 0;
    std::uint64_t       leaves = 0;
    bool                warned_no_position = false;
};

// 实体池槽的冻结视图（与 native/src/bridge/entitypool.cpp 的 EntitySlot 逐字段一致）。
// 宿主 tick 线程是玩家槽的唯一写者（网络层的 join/move 只入队，不直接写池；Java 的
// mc_entity_spawn/despawn 也发生在宿主 tick 线程的 jvm.tick 内），因此这里用普通读写。
struct EntityPoolSlotView {
    std::uint32_t id;
    std::uint32_t type;
    double        x;
    double        y;
    double        z;
    double        health;
    std::uint32_t dead;
    std::uint32_t reserved;
};
static_assert(sizeof(EntityPoolSlotView) == 48, "实体池槽必须 48B（entity-pool-v1 冻结）");
static_assert(offsetof(EntityPoolSlotView, id) == 0, "实体池 id 必须在 +0");
static_assert(offsetof(EntityPoolSlotView, type) == 4, "实体池 type 必须在 +4");
static_assert(offsetof(EntityPoolSlotView, x) == 8, "实体池 x 必须在 +8");
static_assert(offsetof(EntityPoolSlotView, y) == 16, "实体池 y 必须在 +16");
static_assert(offsetof(EntityPoolSlotView, z) == 24, "实体池 z 必须在 +24");
static_assert(offsetof(EntityPoolSlotView, health) == 32, "实体池 health 必须在 +32");
static_assert(offsetof(EntityPoolSlotView, dead) == 40, "实体池 dead 必须在 +40");

struct HostState {
    bool        initialized = false;
    bool        verbose     = true;
    mc_bridge*  bridge      = nullptr;
    mc_chunk_store* store   = nullptr;
    std::string plugins_dir;
    std::string last_error;
    std::uint64_t tick_index = 0;
    bool          pump_cursor_valid = false;
    std::uint64_t pump_cursor       = 0;
    AstriumHostApi api{};                       // 交给插件的宿主函数表（稳定地址）
    std::vector<AstriumPlugin*> plugins;        // 堆对象：句柄在 unload 前稳定
    std::vector<Sub> subs[kMaxKind];

    // ---- v1.2 玩家事件 / 实体自动绑定 ----
    PlayerTable        players;
    ShadowSlotBinding  shadow_slots[kMaxEntitySlots];
    std::uint64_t      player_sync_tick = kNoTick; // 上次 player_sync 的 tick（幂等闸门）
    std::uint64_t      entity_sync_tick = kNoTick; // 上次 entity_sync 的 tick（幂等闸门）
    std::uint32_t      shadow_bound_slots = 0;     // 已绑定槽数（日志去重用）
    std::uint32_t      shadow_layout_bytes = 0;    // Entity 影子对象字节数（0 = 影子层缺失）
    bool               shadow_layout_checked  = false;
    bool               shadow_layout_missing  = false;
    bool               shadow_bind_failed     = false;
    int                selftest_dispatched = 0;    // 仅 ASTRIUM_SELFTEST_PLAYER 自测使用
};

HostState g_state;
thread_local AstriumPlugin* g_tls_current = nullptr; // "当前正在被宿主调用"的插件

// ---------------------------------------------------------------- 小工具
void set_last_error(const std::string& msg) {
    g_state.last_error = msg;
}

void log_line(const std::string& text) {
    if (!g_state.verbose) {
        return;
    }
    std::printf("[astrium-plugin] %s\n", text.c_str());
    std::fflush(stdout);
}

void log_reject(const std::string& file, const std::string& reason) {
    set_last_error(file + ": " + reason);
    if (!g_state.verbose) {
        return;
    }
    std::printf("[astrium-plugin] reject file=%s reason=%s\n", file.c_str(), reason.c_str());
    std::fflush(stdout);
}

std::string path_join(const std::string& dir, const std::string& leaf) {
    if (dir.empty()) {
        return leaf;
    }
    const char last = dir[dir.size() - 1];
    if (last == '\\' || last == '/') {
        return dir + leaf;
    }
#if defined(_WIN32)
    return dir + "\\" + leaf;
#else
    return dir + "/" + leaf;
#endif
}

bool id_is_safe(const std::string& id) {
    if (id.empty() || id.size() > kIdMaxLen) {
        return false;
    }
    for (const char ch : id) {
        const bool ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') ||
                        (ch >= '0' && ch <= '9') || ch == '.' || ch == '_' || ch == '-';
        if (!ok) {
            return false;
        }
    }
    return true;
}

std::string module_error_text() {
#if defined(_WIN32)
    const DWORD code = ::GetLastError();
    // 用 W 版 + 显式转 UTF-8：系统消息在中文 Windows 上是 CP936，直接 A 版会乱码。
    wchar_t* wide = nullptr;
    const DWORD len = ::FormatMessageW(
        FORMAT_MESSAGE_ALLOCATE_BUFFER | FORMAT_MESSAGE_FROM_SYSTEM | FORMAT_MESSAGE_IGNORE_INSERTS,
        nullptr, code, MAKELANGID(LANG_NEUTRAL, SUBLANG_DEFAULT),
        reinterpret_cast<wchar_t*>(&wide), 0, nullptr);
    std::string text;
    if (len != 0 && wide != nullptr) {
        const int bytes = ::WideCharToMultiByte(CP_UTF8, 0, wide, static_cast<int>(len),
                                                nullptr, 0, nullptr, nullptr);
        if (bytes > 0) {
            text.resize(static_cast<std::size_t>(bytes));
            (void)::WideCharToMultiByte(CP_UTF8, 0, wide, static_cast<int>(len),
                                        text.data(), bytes, nullptr, nullptr);
        }
        while (!text.empty() && (text.back() == '\r' || text.back() == '\n' || text.back() == ' ')) {
            text.pop_back();
        }
    }
    if (wide != nullptr) {
        ::LocalFree(wide);
    }
    char codebuf[32];
    std::snprintf(codebuf, sizeof(codebuf), " (GetLastError=%lu)", static_cast<unsigned long>(code));
    if (text.empty()) {
        text = "unknown";
    }
    return text + codebuf;
#else
    const char* err = ::dlerror();
    return err != nullptr ? std::string(err) : std::string("unknown");
#endif
}

void* module_open(const std::string& path) {
#if defined(_WIN32)
    return static_cast<void*>(::LoadLibraryA(path.c_str()));
#else
    return ::dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
#endif
}

// 返回 true = 模块引用计数归零并卸载成功（FreeLibrary 成功），false = 失败。
bool module_close(void* module) {
    if (module == nullptr) {
        return true;
    }
#if defined(_WIN32)
    return ::FreeLibrary(static_cast<HMODULE>(module)) != 0;
#else
    return ::dlclose(module) == 0;
#endif
}

void* module_symbol(void* module, const char* name) {
    if (module == nullptr) {
        return nullptr;
    }
#if defined(_WIN32)
    return reinterpret_cast<void*>(::GetProcAddress(static_cast<HMODULE>(module), name));
#else
    return ::dlsym(module, name);
#endif
}

bool dir_exists(const std::string& path) {
#if defined(_WIN32)
    const DWORD attr = ::GetFileAttributesA(path.c_str());
    return attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_DIRECTORY) != 0;
#else
    struct stat st {};
    return ::stat(path.c_str(), &st) == 0 && S_ISDIR(st.st_mode);
#endif
}

bool make_dir(const std::string& path) {
    if (dir_exists(path)) {
        return true;
    }
#if defined(_WIN32)
    if (::CreateDirectoryA(path.c_str(), nullptr) != 0) {
        return true;
    }
    return ::GetLastError() == ERROR_ALREADY_EXISTS;
#else
    return ::mkdir(path.c_str(), 0755) == 0;
#endif
}

// 非递归扫描 *.dll（Windows 文件名大小写不敏感，*.dll 已覆盖 .DLL）。
std::vector<std::string> scan_plugin_files(const std::string& dir) {
    std::vector<std::string> names;
#if defined(_WIN32)
    const std::string pattern = path_join(dir, "*.dll");
    WIN32_FIND_DATAA fd{};
    HANDLE handle = ::FindFirstFileA(pattern.c_str(), &fd);
    if (handle == INVALID_HANDLE_VALUE) {
        return names;
    }
    do {
        if ((fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0) {
            continue;
        }
        names.emplace_back(fd.cFileName);
    } while (::FindNextFileA(handle, &fd) != 0);
    ::FindClose(handle);
#else
    DIR* dh = ::opendir(dir.c_str());
    if (dh == nullptr) {
        return names;
    }
    while (dirent* entry = ::readdir(dh)) {
        const std::string name = entry->d_name;
        // POSIX 使用本机共享库后缀，同时兼容历史上命名为 .dll 的 ELF 插件。
        if (name.ends_with(".so") || (name.size() > 4 && name.ends_with(".dll"))) {
            names.push_back(name);
        }
    }
    ::closedir(dh);
#endif
    // 确定性：按文件名排序（与目录枚举顺序无关，门禁可逐字节比对）
    std::sort(names.begin(), names.end());
    return names;
}

// 删除某插件的全部订阅（不改变顺序）。
void drop_plugin_subscriptions(AstriumPlugin* plugin) {
    for (std::size_t k = 0; k < kMaxKind; ++k) {
        auto& vec = g_state.subs[k];
        vec.erase(std::remove_if(vec.begin(), vec.end(),
                                 [plugin](const Sub& s) { return s.owner == plugin; }),
                  vec.end());
    }
    if (plugin != nullptr) {
        plugin->sub_count = 0;
    }
}

bool plugin_is_known(const AstriumPlugin* plugin) {
    if (plugin == nullptr || plugin == kSyntheticOwner) {
        return false;
    }
    return std::find(g_state.plugins.begin(), g_state.plugins.end(), plugin) !=
           g_state.plugins.end();
}

// 解析控制面 API 的 self 参数：显式句柄优先，其次线程局部当前插件。
// 注意：init/enable 期间插件还**没有**进 g_state.plugins（push_back 发生在 enable 之后），
// 因此线程局部指针必须受信任；显式句柄只接受"已登记"或"当前正在被调用"的插件。
AstriumPlugin* resolve_self(AstriumPlugin* self) {
    if (self != nullptr) {
        if (self == g_tls_current) {
            return self;
        }
        return plugin_is_known(self) ? self : nullptr;
    }
    return g_tls_current;
}

const char* level_name(AstriumLogLevel level) {
    switch (level) {
        case ASTRIUM_LOG_TRACE: return "TRACE";
        case ASTRIUM_LOG_INFO:  return "INFO";
        case ASTRIUM_LOG_WARN:  return "WARN";
        case ASTRIUM_LOG_ERROR: return "ERROR";
        default:                return "LVL?";
    }
}

// ============================================================================
//  v1.2：玩家 JOIN/LEAVE 派发 + 实体池 -> 影子 Entity 自动绑定
//
//  线程模型（与 ABI v1 的"回调只在 tick 线程"约定一致）：
//   - astrium_host_player_join/leave/move 由网络连接线程调用：只做参数校验 + 入队
//     （PlayerTable.mutex 保护），**不在网络线程派发插件回调、也不写实体池**；
//   - astrium_host_player_sync / astrium_host_entity_sync 只在宿主 tick 线程执行
//     （由 astrium_host_set_tick_index 每 tick 驱动一次，也可由 main.cpp 显式调用）；
//   - 实体池的玩家槽写入者 = tick 线程（Java 的 entitySpawn/despawn 同样发生在宿主
//     tick 线程的 jvm.tick 内），因此池字段用普通读写而不是"跨线程 CAS"。
//
//  不伪造：
//   - 没有收到网络层首帧位置（has_position=false）的玩家**不进实体池**，
//     Entity.getX 对它明确报 "not bound"，而不是返回 0,0,0；
//   - 影子层布局缺失 / 绑定失败时只记日志 + last_error，不假装绑定成功；
//   - 影子层坐标读回走与 Java ShadowDispatch 相同的 JNI 入口 + 同一 curated handler。
// ============================================================================

// 玩家名拷贝：NUL 结尾、最多 63 字节 + NUL（与 AstriumPlayerEvent.name 约定一致）。
void copy_player_name(char out[kPlayerNameBytes], const char* name) {
    std::size_t n = 0;
    if (name != nullptr && out != nullptr) {
        while (n + 1 < kPlayerNameBytes && name[n] != '\0') {
            out[n] = name[n];
            ++n;
        }
    }
    if (out != nullptr) {
        out[n] = '\0';
    }
}

bool env_flag(const char* name) {
    const char* value = std::getenv(name);
    if (value == nullptr || value[0] == '\0') {
        return false;
    }
    return std::strcmp(value, "0") != 0 && std::strcmp(value, "false") != 0 &&
           std::strcmp(value, "off") != 0;
}

// 实体池冻结视图（capacity 以运行期为准；超过 kMaxEntitySlots 的槽不访问）。
EntityPoolSlotView* entity_pool_slots(std::uint32_t* capacity_out) {
    void* pool = mc_entity_pool();
    const std::uint32_t capacity = mc_entity_pool_capacity();
    if (pool == nullptr || capacity == 0) {
        if (capacity_out != nullptr) {
            *capacity_out = 0;
        }
        return nullptr;
    }
    const std::uint32_t usable = capacity < kMaxEntitySlots ? capacity
                                                           : static_cast<std::uint32_t>(kMaxEntitySlots);
    if (capacity_out != nullptr) {
        *capacity_out = usable;
    }
    return static_cast<EntityPoolSlotView*>(pool);
}

std::size_t find_player_locked(const PlayerTable& table, std::int32_t player_id) {
    for (std::size_t i = 0; i < table.online.size(); ++i) {
        if (table.online[i].player_id == player_id) {
            return i;
        }
    }
    return table.online.size(); // 不存在
}

void erase_player_locked(PlayerTable& table, std::size_t index) {
    if (index >= table.online.size()) {
        return;
    }
    table.online.erase(table.online.begin() + static_cast<std::ptrdiff_t>(index));
}

// ---- 影子层坐标读回（Entity.getX/getY/getZ 同一 JNI 入口 + 同一 curated handler）----
struct EntityGetIds {
    bool          found[3] = {false, false, false};
    std::uint32_t method_id[3] = {0, 0, 0};
    std::uint32_t sig_hash[3] = {0, 0, 0};
};

const EntityGetIds& entity_get_ids() {
    static const EntityGetIds ids = [] {
        EntityGetIds out{};
#if ASTRIUM_HAVE_SHADOW_TABLE
        static const char* const kClass = "net/minecraft/world/entity/Entity";
        static const char* const kMembers[3] = {"getX", "getY", "getZ"};
        for (unsigned component = 0; component < 3; ++component) {
            for (unsigned i = 0; i < MC_SHADOW_TABLE_COUNT; ++i) {
                const mc_shadow_method_entry& entry = mc_shadow_dispatch_table[i];
                if (entry.fn != nullptr && std::strcmp(entry.cls, kClass) == 0 &&
                    std::strcmp(entry.name, kMembers[component]) == 0 &&
                    std::strcmp(entry.desc, "()D") == 0) {
                    out.found[component] = true;
                    out.method_id[component] = entry.id;
                    out.sig_hash[component] = entry.sig_hash;
                    break;
                }
            }
        }
#endif
        return out;
    }();
    return ids;
}

// Java ShadowDispatch.nF64 的导出符号（bridge DLL 导出）；签名使用 ABI 兼容的指针/整数，
// 避免在此 TU 引入 jni.h。x64 上 JNIEXPORT/JNICALL 都是默认调用约定。
using ShadowNf64Fn = double (*)(void*, void*, std::int32_t, std::int32_t, std::int64_t,
                                std::int64_t, std::int64_t);

ShadowNf64Fn shadow_nf64_entry() {
    static ShadowNf64Fn cached = nullptr;
    static bool resolved = false;
    if (!resolved) {
        resolved = true;
#if defined(_WIN32)
        HMODULE bridge = ::GetModuleHandleA("mcchajian_bridge.dll");
        if (bridge == nullptr) {
            bridge = ::GetModuleHandleA(nullptr);
        }
        if (bridge != nullptr) {
            cached = reinterpret_cast<ShadowNf64Fn>(
                reinterpret_cast<void*>(::GetProcAddress(
                    bridge, "Java_gen_1nms_shadow_ShadowDispatch_nF64")));
        }
#endif
    }
    return cached;
}

int shadow_read_component(void* shadow_obj, unsigned component, double* out) {
    if (shadow_obj == nullptr || out == nullptr || component > 2) {
        return 0;
    }
    const EntityGetIds& ids = entity_get_ids();
    if (!ids.found[component]) {
        set_last_error("shadow layer: Entity.getX/getY/getZ 不在生成的分发表里"
                       "（缺少 tools/codegen/gen-nms/out/cpp 生成物）");
        return 0;
    }
    ShadowNf64Fn entry = shadow_nf64_entry();
    if (entry == nullptr) {
        set_last_error("shadow layer: bridge 未导出 Java_gen_1nms_shadow_ShadowDispatch_nF64");
        return 0;
    }
    const double value = entry(
        nullptr, nullptr, static_cast<std::int32_t>(ids.method_id[component]),
        static_cast<std::int32_t>(ids.sig_hash[component]),
        static_cast<std::int64_t>(reinterpret_cast<std::uintptr_t>(shadow_obj)), 0, 0);
    const char* reason = mc_shadow_dispatch_last_error();
    if (reason != nullptr && reason[0] != '\0') {
        set_last_error(std::string("shadow layer: ") + reason);
        return 0;
    }
    *out = value;
    return 1;
}

// ---- 实体池 -> 影子 Entity 自动绑定 --------------------------------------
void entity_sync_impl() {
    std::uint32_t capacity = 0;
    EntityPoolSlotView* pool = entity_pool_slots(&capacity);
    if (pool == nullptr) {
        return;
    }
    if (!g_state.shadow_layout_checked) {
        g_state.shadow_layout_checked = true;
        // 生成器的 shadow_layout.h 用**斜杠**类名（"net/minecraft/world/entity/Entity"，
        // 1216 B/实例）。用斜杠名查字节数；点号名只作兼容回退。
        g_state.shadow_layout_bytes =
            mc_shadow_layout_object_bytes("net/minecraft/world/entity/Entity");
        if (g_state.shadow_layout_bytes == 0) {
            g_state.shadow_layout_bytes =
                mc_shadow_layout_object_bytes("net.minecraft.world.entity.Entity");
        }
        g_state.shadow_layout_missing = (g_state.shadow_layout_bytes == 0);
        if (g_state.shadow_layout_missing) {
            log_line("entity_sync: 影子层布局缺失（tools/codegen/gen-nms/out/cpp 未生成），"
                     "自动绑定不可用（不伪造绑定成功）");
        }
    }
    std::uint32_t bound = 0;
    for (std::uint32_t slot = 0; slot < capacity; ++slot) {
        ShadowSlotBinding& binding = g_state.shadow_slots[slot];
        const std::uint32_t uid = pool[slot].id;
        if (uid == kNoPoolUid) {
            if (binding.bound && binding.shadow_obj != nullptr) {
                (void) mc_shadow_dispatch_unbind_entity(binding.shadow_obj);
            }
            binding.bound    = false;
            binding.pool_uid = kNoPoolUid;
            continue;
        }
        if (binding.shadow_obj == nullptr && g_state.shadow_layout_bytes != 0) {
            binding.shadow_obj = mc_shadow_obj_alloc(g_state.shadow_layout_bytes);
            if (binding.shadow_obj == nullptr && !g_state.shadow_bind_failed) {
                g_state.shadow_bind_failed = true;
                set_last_error("entity_sync: 影子对象分配失败（mc_shadow_obj_alloc 返回 NULL）");
            }
        }
        if (binding.shadow_obj == nullptr) {
            continue; // 布局缺失 / 分配失败：本槽不绑定（明确失败，不伪造）
        }
        if (!binding.bound || binding.pool_uid != uid) {
            if (binding.bound) {
                (void) mc_shadow_dispatch_unbind_entity(binding.shadow_obj);
            }
            if (mc_shadow_dispatch_bind_entity(binding.shadow_obj, slot) != 0) {
                binding.bound    = true;
                binding.pool_uid = uid;
                g_state.shadow_bind_failed = false;
            } else {
                binding.bound    = false;
                binding.pool_uid = kNoPoolUid;
                if (!g_state.shadow_bind_failed) {
                    g_state.shadow_bind_failed = true;
                    const char* reason = mc_shadow_dispatch_last_error();
                    set_last_error(std::string("entity_sync: 绑定失败 slot=") +
                                   std::to_string(slot) + ": " +
                                   (reason != nullptr ? reason : "unknown"));
                }
            }
        }
        if (binding.bound) {
            ++bound;
        }
    }
    if (bound != g_state.shadow_bound_slots) {
        g_state.shadow_bound_slots = bound;
        log_line("entity_sync bound=" + std::to_string(bound) + "/" +
                 std::to_string(capacity) + " layout_bytes=" +
                 std::to_string(g_state.shadow_layout_bytes));
    }
}

// ---- 玩家事件：生产者侧（网络连接线程调用） ------------------------------
void push_pending(bool leave, std::int32_t entity_id, const char* name) {
    std::lock_guard<std::mutex> guard(g_state.players.mutex);
    PlayerTable& table = g_state.players;
    try {
        PendingPlayerEvent pending{};
        pending.player_id = entity_id;
        pending.is_leave  = leave ? 1 : 0;
        copy_player_name(pending.name, name);
        table.pending.push_back(pending);
    } catch (...) {
        // 仅内存分配失败才会到这里；计数并明确报错，不静默丢。
        ++table.dropped;
        set_last_error("player event queue allocation failed; dropped=" +
                       std::to_string(table.dropped));
    }
}

// ---- 玩家事件：消费者侧（tick 线程） --------------------------------------
void player_sync_impl() {
    std::vector<AstriumPlayerEvent> join_events;
    std::vector<AstriumPlayerEvent> leave_events;

    {
        std::lock_guard<std::mutex> guard(g_state.players.mutex);
        PlayerTable& table = g_state.players;
        join_events.reserve(table.pending.size());
        leave_events.reserve(table.pending.size());

        // 1) 应用 join/leave 队列（顺序 = 网络层调用顺序）
        for (std::size_t i = 0; i < table.pending.size(); ++i) {
            const PendingPlayerEvent pending = table.pending[i];
            const std::size_t existing = find_player_locked(table, pending.player_id);
            if (pending.is_leave != 0) {
                if (existing < table.online.size()) {
                    const PlayerRecord& record = table.online[existing];
                    AstriumPlayerEvent event{};
                    event.player_id = record.player_id;
                    copy_player_name(event.name, record.name);
                    leave_events.push_back(event);
                    if (record.pool_slot >= 0 && record.pool_slot_owned) {
                        mc_entity_despawn(record.pool_slot);
                    }
                    erase_player_locked(table, existing);
                    ++table.leaves;
                }
                continue;
            }
            // join：同 id 已在线的（重连/重复上报）先按 leave 处理，再重新登记。
            if (existing < table.online.size()) {
                const PlayerRecord& record = table.online[existing];
                AstriumPlayerEvent event{};
                event.player_id = record.player_id;
                copy_player_name(event.name, record.name);
                leave_events.push_back(event);
                if (record.pool_slot >= 0 && record.pool_slot_owned) {
                    mc_entity_despawn(record.pool_slot);
                }
                erase_player_locked(table, existing);
            }
            PlayerRecord record{};
            record.player_id = pending.player_id;
            copy_player_name(record.name, pending.name);
            if (pending.has_position != 0) {
                record.x = pending.x;
                record.y = pending.y;
                record.z = pending.z;
                record.has_position = true;
            }
            try {
                table.online.push_back(record);
            } catch (...) {
                ++table.dropped;
                set_last_error("player table allocation failed; dropped=" +
                               std::to_string(table.dropped));
                continue;
            }
            ++table.joins;
            AstriumPlayerEvent event{};
            event.player_id = record.player_id;
            copy_player_name(event.name, record.name);
            join_events.push_back(event);
        }
        table.pending.clear();

        // 2) 在线玩家 -> 实体池（仅已收到真实位置的玩家；不编造 0,0,0）
        for (std::size_t i = 0; i < table.online.size(); ++i) {
            PlayerRecord& record = table.online[i];
            if (record.position_pending) {
                record.x = record.pending_x;
                record.y = record.pending_y;
                record.z = record.pending_z;
                record.has_position = true;
                record.position_pending = false;
            }
            if (!record.has_position) {
                if (!table.warned_no_position) {
                    table.warned_no_position = true;
                    log_line("player sync: 有玩家还没有首帧位置（不写入实体池）：id=" +
                             std::to_string(record.player_id) + " name=\"" + record.name +
                             "\"（网络层 join 后应紧跟 astrium_host_player_move）");
                }
                continue;
            }
            // 优先复用 Java McPlayer 已登记的槽；只有绑定尚未就绪时才临时新建。
            const int java_slot = mc_host_player_pool_slot(record.player_id);
            if (java_slot >= 0) {
                if (record.pool_slot >= 0 && record.pool_slot_owned &&
                    record.pool_slot != java_slot) {
                    mc_entity_despawn(record.pool_slot);
                }
                record.pool_slot = java_slot;
                record.pool_slot_owned = false;
            } else if (record.pool_slot < 0) {
                const int slot = mc_entity_spawn(0U /* type PLAYER */, record.x, record.y,
                                                 record.z, record.health);
                if (slot < 0) {
                    continue; // 池满：明确失败，不伪造坐标（下一 tick 再试）
                }
                record.pool_slot = slot;
                record.pool_slot_owned = true;
            }
            std::uint32_t capacity = 0;
            EntityPoolSlotView* pool = entity_pool_slots(&capacity);
            if (pool == nullptr || static_cast<std::uint32_t>(record.pool_slot) >= capacity) {
                record.pool_slot = kNoPoolSlot;
                continue;
            }
            EntityPoolSlotView& view = pool[record.pool_slot];
            if (view.id == kNoPoolUid) {
                // 槽被回收（异常路径）：重新入池
                record.pool_slot = kNoPoolSlot;
                continue;
            }
            record.pool_uid = view.id;
            if (record.pool_slot_owned) {
                // 仅本层创建的槽由本层写；复用 Java 槽时位置/血量由 player_registry
                // onMove / 战斗结算写入，这里不重复写、避免覆盖回滚或伤害结果。
                view.type   = 0U; // PLAYER（契约冻结）
                view.x      = record.x;
                view.y      = record.y;
                view.z      = record.z;
                view.health = record.health;
                view.dead   = (record.health > 0.0) ? 0U : 1U;
            }
        }
    }

    // 3) 解锁后派发（插件回调里可以安全地再调 player_count/player_at 等查询 API）
    for (std::size_t i = 0; i < leave_events.size(); ++i) {
        const int subs = astrium_host_dispatch(ASTRIUM_EV_PLAYER_LEAVE, &leave_events[i]);
        if (subs > 0 && g_state.verbose) {
            std::printf("[astrium-plugin] player ev kind=leave id=%d name=\"%s\" subs=%d\n",
                        static_cast<int>(leave_events[i].player_id), leave_events[i].name, subs);
            std::fflush(stdout);
        }
    }
    for (std::size_t i = 0; i < join_events.size(); ++i) {
        const int subs = astrium_host_dispatch(ASTRIUM_EV_PLAYER_JOIN, &join_events[i]);
        if (subs > 0 && g_state.verbose) {
            std::printf("[astrium-plugin] player ev kind=join id=%d name=\"%s\" subs=%d\n",
                        static_cast<int>(join_events[i].player_id), join_events[i].name, subs);
            std::fflush(stdout);
        }
    }
}

// 自测驱动（env ASTRIUM_SELFTEST_PLAYER=1）：用公开 API 注入一条**标注为自测**的
// join/move/leave 序列，用来在没有网络客户端时验证"入队 -> tick 派发 -> 实体绑定"全链路。
// 默认关闭：未设置环境变量时一个分支都不进入、零输出。
void player_selftest_drive() {
    static int enabled = -1;
    if (enabled < 0) {
        enabled = env_flag("ASTRIUM_SELFTEST_PLAYER") ? 1 : 0;
        if (enabled != 0) {
            log_line("selftest: ASTRIUM_SELFTEST_PLAYER=1（合成玩家序列，非真实客户端）");
        }
    }
    if (enabled == 0) {
        return;
    }
    const std::uint64_t tick = g_state.tick_index;
    if (tick == 2) {
        astrium_host_player_join(1001, "SelftestPlayer");
        astrium_host_player_move(1001, 12.5, 64.0, 7.25);
        g_state.selftest_dispatched += 1;
        log_line("selftest: queued join id=1001 name=\"SelftestPlayer\" pos=(12.5,64.0,7.25)");
    } else if (tick == 3) {
        astrium_host_player_move(1001, 13.5, 64.25, 8.75);
        log_line("selftest: queued move id=1001 pos=(13.5,64.25,8.75)");
    } else if (tick == 5) {
        astrium_host_player_leave(1001, "SelftestPlayer");
        g_state.selftest_dispatched += 1;
        log_line("selftest: queued leave id=1001");
    }
}

// ---------------------------------------------------------------- 能力：批量方块 API
// v1.1：ASTRIUM_CAP_SIMD_BATCH 已实现（分组 + AVX2 读向量化 + 标量回退），
// 只填实现、未改 ABI 版本（abi_version=1、AstriumBatchApi 仍 24 字节）。
// 实现见 native/src/astrium/batch.cpp；这里只做"插件函数表 -> 内核"的转发。
// host 参数按 ABI 惯例忽略（与 api_block_get 一致，宿主状态在 g_state 里）。
int ASTRIUM_CALL batch_block_get(AstriumHost*, const int32_t* xyz, uint16_t* out,
                                 uint32_t count) {
    return astrium_batch_get(g_state.store, xyz, out, count);
}

int ASTRIUM_CALL batch_block_set(AstriumHost*, const int32_t* xyz, const uint16_t* states,
                                 uint32_t count) {
    return astrium_batch_set(g_state.store, xyz, states, count);
}

int ASTRIUM_CALL batch_block_get_status(AstriumHost*, const int32_t* xyz, uint16_t* out,
                                        int8_t* status, uint32_t count) {
    return astrium_batch_get_ex(g_state.store, xyz, out, status, count);
}

int ASTRIUM_CALL batch_block_set_status(AstriumHost*, const int32_t* xyz,
                                        const uint16_t* states, int8_t* status,
                                        uint32_t count) {
    return astrium_batch_set_ex(g_state.store, xyz, states, status, count);
}

AstriumBatchApi g_batch_api = {
    ASTRIUM_ABI_VERSION,
    static_cast<uint32_t>(sizeof(AstriumBatchApi)),
    &batch_block_get,
    &batch_block_set,
};

// v1.1 追加能力（id=2）：同批量读写 + 逐元素状态输出（追加能力 id，不改 ABI 版本）。
AstriumBatchStatusApi g_batch_status_api = {
    ASTRIUM_ABI_VERSION,
    static_cast<uint32_t>(sizeof(AstriumBatchStatusApi)),
    &batch_block_get_status,
    &batch_block_set_status,
};

// 玩家/影子层状态复位（shutdown / init 共用）：先把玩家槽归还实体池，再解绑+释放宿主
// 持有的影子对象（宿主自己分配的对象，生命周期归宿主）。
void reset_players_and_shadow() {
    {
        std::lock_guard<std::mutex> guard(g_state.players.mutex);
        PlayerTable& table = g_state.players;
        for (std::size_t i = 0; i < table.online.size(); ++i) {
            if (table.online[i].pool_slot >= 0) {
                if (table.online[i].pool_slot_owned) {
                    mc_entity_despawn(table.online[i].pool_slot);
                }
            }
        }
        table.online.clear();
        table.pending.clear();
        table.dropped = 0;
        table.joins = 0;
        table.leaves = 0;
        table.warned_no_position = false;
    }
    for (ShadowSlotBinding& binding : g_state.shadow_slots) {
        if (binding.shadow_obj != nullptr) {
            if (binding.bound) {
                (void) mc_shadow_dispatch_unbind_entity(binding.shadow_obj);
            }
            mc_shadow_obj_free(binding.shadow_obj); // 宿主分配、宿主释放（不跨模块）
        }
        binding = ShadowSlotBinding{};
    }
    g_state.player_sync_tick     = kNoTick;
    g_state.entity_sync_tick     = kNoTick;
    g_state.shadow_bound_slots   = 0;
    g_state.shadow_layout_bytes  = 0;
    g_state.shadow_layout_checked = false;
    g_state.shadow_layout_missing = false;
    g_state.shadow_bind_failed    = false;
    g_state.selftest_dispatched   = 0;
}


// 追加能力 id ASTRIUM_CAP_ENTITY_POOL：只读实体池槽 + 在线玩家快照 + 影子层坐标读回。
// 不改 ABI 版本（abi_version 仍为 1，AstriumHostApi 布局不变）。
// ---------------------------------------------------------------- 能力：实体池 / 玩家查询（v1.2）
// 追加能力 id ASTRIUM_CAP_ENTITY_POOL：只读实体池槽 + 在线玩家快照 + 影子层坐标读回。
// 不改 ABI 版本（abi_version 仍为 1，AstriumHostApi 布局不变）。
uint32_t ASTRIUM_CALL entity_capacity(AstriumHost*) {
    return mc_entity_pool_capacity();
}

int ASTRIUM_CALL entity_state_at(AstriumHost*, uint32_t slot, AstriumEntityState* out) {
    if (out == nullptr) {
        return 0;
    }
    std::uint32_t capacity = 0;
    EntityPoolSlotView* pool = entity_pool_slots(&capacity);
    if (pool == nullptr || slot >= capacity) {
        return 0;
    }
    const EntityPoolSlotView& view = pool[slot];
    if (view.id == kNoPoolUid) {
        return 0; // 空槽：不填 out（调用方据返回值判断）
    }
    out->slot   = slot;
    out->uid    = view.id;
    out->type   = static_cast<std::int32_t>(view.type);
    out->dead   = static_cast<std::int32_t>(view.dead);
    out->x      = view.x;
    out->y      = view.y;
    out->z      = view.z;
    out->health = view.health;
    out->bound  = (slot < kMaxEntitySlots && g_state.shadow_slots[slot].bound) ? 1 : 0;
    out->reserved = 0;
    return 1;
}

void* ASTRIUM_CALL entity_shadow_of(AstriumHost*, uint32_t slot) {
    if (slot >= kMaxEntitySlots) {
        return nullptr;
    }
    const ShadowSlotBinding& binding = g_state.shadow_slots[slot];
    return binding.bound ? binding.shadow_obj : nullptr;
}

int ASTRIUM_CALL entity_shadow_position_of(AstriumHost*, uint32_t slot, double* x, double* y,
                                           double* z) {
    if (slot > static_cast<uint32_t>(INT32_MAX)) {
        return 0;
    }
    return astrium_host_entity_shadow_position(static_cast<int>(slot), x, y, z);
}

uint32_t ASTRIUM_CALL entity_player_count_num(AstriumHost*) {
    std::lock_guard<std::mutex> guard(g_state.players.mutex);
    return static_cast<uint32_t>(g_state.players.online.size());
}

int ASTRIUM_CALL entity_player_at_index(AstriumHost*, uint32_t index, AstriumPlayerState* out) {
    if (out == nullptr) {
        return 0;
    }
    std::lock_guard<std::mutex> guard(g_state.players.mutex);
    if (index >= g_state.players.online.size()) {
        return 0;
    }
    const PlayerRecord& record = g_state.players.online[index];
    out->player_id    = record.player_id;
    out->slot         = (record.pool_slot >= 0)
                            ? static_cast<uint32_t>(record.pool_slot)
                            : 0xFFFFFFFFu;
    out->has_position = record.has_position ? 1u : 0u;
    out->bound        = (record.pool_slot >= 0 &&
                         static_cast<std::size_t>(record.pool_slot) < kMaxEntitySlots &&
                         g_state.shadow_slots[record.pool_slot].bound)
                            ? 1u
                            : 0u;
    out->x      = record.x;
    out->y      = record.y;
    out->z      = record.z;
    out->health = record.health;
    copy_player_name(out->name, record.name);
    return 1;
}

AstriumEntityApi g_entity_api = {
    ASTRIUM_ABI_VERSION,
    static_cast<uint32_t>(sizeof(AstriumEntityApi)),
    &entity_capacity,
    &entity_state_at,
    &entity_shadow_of,
    &entity_shadow_position_of,
    &entity_player_count_num,
    &entity_player_at_index,
};

const void* ASTRIUM_CALL api_query_capability(AstriumHost*, uint32_t capability_id) {
    switch (capability_id) {
        case ASTRIUM_CAP_SIMD_BATCH:
            return &g_batch_api;
        case ASTRIUM_CAP_BATCH_STATUS:
            return &g_batch_status_api;
        case ASTRIUM_CAP_ENTITY_POOL:
            return &g_entity_api;
        default:
            return nullptr; // 未知能力：没有就是没有，不伪造
    }
}

// ---------------------------------------------------------------- 宿主 API 实现
// 全部函数遵守 plugin.h 的约定：不抛异常、不阻塞、不跨模块释放内存。
uint64_t ASTRIUM_CALL api_tick_index(AstriumHost*) {
    return g_state.tick_index;
}

uint16_t ASTRIUM_CALL api_block_get(AstriumHost*, int32_t x, int32_t y, int32_t z) {
    if (g_state.store == nullptr) {
        return 0;
    }
    // stateId -> u16 是 ABI v1 的约定（世界块/事件载荷同为 u16）。
    return static_cast<uint16_t>(mc_store_get(g_state.store, x, y, z));
}

int ASTRIUM_CALL api_block_set(AstriumHost*, int32_t x, int32_t y, int32_t z, uint16_t state) {
    if (g_state.store == nullptr) {
        return 0;
    }
    const int ok = mc_store_set(g_state.store, x, y, z, state);
    if (ok != 0) {
        // 立即提交：下一次 pump 会看到这条变化（与宿主 tick 边界的提交语义一致）。
        (void) mc_store_commit(g_state.store);
    }
    return ok;
}

int ASTRIUM_CALL api_world_seed(AstriumHost*, uint64_t* out) {
    // ABI v1 预留：当前世界块是"从 region 装载的快照"，没有种子来源。
    // 明确返回 0（未提供），插件必须判返回值 —— 不要伪造一个假种子。
    (void) out;
    return 0;
}

void ASTRIUM_CALL api_log(AstriumHost*, AstriumLogLevel level, const char* msg) {
    const char* id = "-";
    if (g_tls_current != nullptr && !g_tls_current->id.empty()) {
        // init 阶段 id 可能还没填：只信任非空 id（指针本身由宿主设置，可信）。
        id = g_tls_current->id.c_str();
    }
    std::printf("[astrium-plugin] %s %s %s\n", id, level_name(level), msg != nullptr ? msg : "(null)");
    std::fflush(stdout);
}

int ASTRIUM_CALL api_subscribe(AstriumPlugin* self, AstriumEventKind kind,
                               AstriumEventFn fn, void* user) {
    if (fn == nullptr) {
        set_last_error("subscribe: 回调函数不能为空");
        return ASTRIUM_ERR_INVALID;
    }
    AstriumPlugin* owner = resolve_self(self);
    if (owner == nullptr) {
        set_last_error("subscribe: self 无法解析（传 NULL 时只能在宿主回调内调用）");
        return ASTRIUM_ERR_NO_PLUGIN;
    }
    const std::size_t k = static_cast<std::size_t>(kind);
    if (k < 1 || k >= kMaxKind) {
        set_last_error("subscribe: 非法 event kind");
        return ASTRIUM_ERR_INVALID;
    }
    if (owner->sub_count >= kMaxSubsPerPlugin) {
        set_last_error("subscribe: 单插件订阅数超过上限");
        return ASTRIUM_ERR_LIMIT;
    }
    if (g_state.subs[k].size() >= kMaxSubsPerKind) {
        set_last_error("subscribe: 全局订阅数超过上限");
        return ASTRIUM_ERR_LIMIT;
    }
    g_state.subs[k].push_back(Sub{fn, user, owner});
    ++owner->sub_count;
    return 0;
}

const char* ASTRIUM_CALL api_plugin_data_dir(AstriumPlugin* self) {
    AstriumPlugin* owner = resolve_self(self);
    if (owner == nullptr) {
        return nullptr;
    }
    return owner->data_dir.c_str();
}

// ---------------------------------------------------------------- 加载辅助
void fill_api_table() {
    g_state.api.abi_version    = ASTRIUM_ABI_VERSION;
    g_state.api.host           = &g_state;
    g_state.api.tick_index     = &api_tick_index;
    g_state.api.block_get      = &api_block_get;
    g_state.api.block_set      = &api_block_set;
    g_state.api.world_seed     = &api_world_seed;
    g_state.api.log            = &api_log;
    g_state.api.subscribe      = &api_subscribe;
    g_state.api.plugin_data_dir = &api_plugin_data_dir;
    // ---- v1.1 兼容追加段 ----
    g_state.api.abi_minor        = ASTRIUM_ABI_MINOR_VERSION;
    g_state.api.struct_size      = static_cast<uint32_t>(sizeof(AstriumHostApi));
    g_state.api.query_capability = &api_query_capability;
    for (void*& slot : g_state.api.reserved) {
        slot = nullptr; // v1 预留槽恒为 NULL
    }
}

// 拒绝并卸载：清订阅 -> FreeLibrary -> 删除记录。返回 -1 便于调用点直接 return。
int reject_plugin(AstriumPlugin* plugin, const std::string& file, const std::string& reason) {
    log_reject(file, reason);
    if (plugin != nullptr) {
        drop_plugin_subscriptions(plugin);
        module_close(plugin->module);
        delete plugin;
    }
    return -1;
}

bool copy_info_strings(AstriumPlugin* plugin, const AstriumPluginInfo& info, std::string& reason) {
    if (info.id == nullptr || info.id[0] == '\0') {
        reason = "AstriumPluginInfo.id 为空";
        return false;
    }
    if (info.name == nullptr || info.name[0] == '\0') {
        reason = "AstriumPluginInfo.name 为空";
        return false;
    }
    if (info.version == nullptr || info.version[0] == '\0') {
        reason = "AstriumPluginInfo.version 为空";
        return false;
    }
    plugin->id.assign(info.id);
    plugin->name.assign(info.name);
    plugin->version.assign(info.version);
    if (!id_is_safe(plugin->id)) {
        reason = "id 非法（要求 [A-Za-z0-9._-]{1,63}）: " + plugin->id;
        return false;
    }
    for (const AstriumPlugin* other : g_state.plugins) {
        if (other->id == plugin->id) {
            reason = "id 重复: " + plugin->id;
            return false;
        }
    }
    return true;
}

// 加载单个 DLL。成功返回 0；失败返回 -1（已记录原因，模块已卸载）。
int load_one_plugin(const std::string& file_name, std::string& reason,
                    std::string& loaded_id) {
    const std::string path = path_join(g_state.plugins_dir, file_name);
    void* module = module_open(path);
    if (module == nullptr) {
        reason = "LoadLibrary 失败: " + module_error_text();
        log_reject(file_name, reason);
        return -1;
    }

    AstriumPlugin* plugin = new (std::nothrow) AstriumPlugin();
    if (plugin == nullptr) {
        module_close(module);
        reason = "宿主内存不足";
        log_reject(file_name, reason);
        return -1;
    }
    plugin->module = module;
    plugin->path   = path;

    plugin->fn_init = reinterpret_cast<AstriumPlugin::InitFn>(
        module_symbol(module, "astrium_plugin_init"));
    plugin->fn_enable = reinterpret_cast<AstriumPlugin::LifeFn>(
        module_symbol(module, "astrium_plugin_enable"));
    plugin->fn_disable = reinterpret_cast<AstriumPlugin::LifeFn>(
        module_symbol(module, "astrium_plugin_disable"));
    plugin->fn_set_self = reinterpret_cast<AstriumPlugin::SetSelfFn>(
        module_symbol(module, "astrium_plugin_set_self")); // 可选导出

    if (plugin->fn_init == nullptr || plugin->fn_enable == nullptr ||
        plugin->fn_disable == nullptr) {
        const char* missing = plugin->fn_init == nullptr      ? "astrium_plugin_init"
                              : plugin->fn_enable == nullptr  ? "astrium_plugin_enable"
                                                              : "astrium_plugin_disable";
        return reject_plugin(plugin, file_name,
                             std::string("缺少必需导出符号 ") + missing +
                                 "（不是 Astrium 插件 DLL？）");
    }

    AstriumPluginInfo info{};
    g_tls_current = plugin;
    const int init_rc = plugin->fn_init(&g_state.api, &info);
    g_tls_current = nullptr;
    if (init_rc != 0) {
        return reject_plugin(plugin, file_name,
                             "astrium_plugin_init 返回 " + std::to_string(init_rc) +
                                 "（插件拒绝初始化）");
    }

    // ---- ABI 版本校验（必须在 init 之后：版本号只能由插件填写）----
    if (info.api_version != ASTRIUM_ABI_VERSION) {
        return reject_plugin(
            plugin, file_name,
            "ABI 版本不匹配: 插件期望 api_version=" + std::to_string(info.api_version) +
                ", 宿主提供 " + std::to_string(ASTRIUM_ABI_VERSION) +
                "（拒绝加载；请用与 ABI v" + std::to_string(ASTRIUM_ABI_VERSION) +
                " 兼容的 SDK 重新编译）");
    }

    std::string copy_reason;
    if (!copy_info_strings(plugin, info, copy_reason)) {
        return reject_plugin(plugin, file_name, copy_reason);
    }

    // ---- 可选 set_self（在 init 成功之后、enable 之前）----
    if (plugin->fn_set_self != nullptr) {
        g_tls_current = plugin;
        plugin->fn_set_self(plugin);
        g_tls_current = nullptr;
    }

    // ---- 数据目录：<plugins_dir>/<id>/data ----
    {
        const std::string plugin_root = path_join(g_state.plugins_dir, plugin->id);
        (void) make_dir(plugin_root);
        const std::string data_dir = path_join(plugin_root, "data");
        if (!make_dir(data_dir)) {
            return reject_plugin(plugin, file_name,
                                 "无法创建数据目录: " + data_dir + " " + module_error_text());
        }
        plugin->data_dir = data_dir;
    }

    // ---- enable ----
    g_tls_current = plugin;
    const int enable_rc = plugin->fn_enable(plugin);
    g_tls_current = nullptr;
    if (enable_rc != 0) {
        return reject_plugin(plugin, file_name,
                             "astrium_plugin_enable 返回 " + std::to_string(enable_rc));
    }
    plugin->enabled = true;

    loaded_id = plugin->id;
    g_state.plugins.push_back(plugin);
    log_line("load id=" + plugin->id + " name=\"" + plugin->name + "\" version=" +
             plugin->version + " abi=" + std::to_string(info.api_version) + " file=" + file_name);
    log_line("enable id=" + plugin->id + " ok=1 subs=" + std::to_string(plugin->sub_count));
    return 0;
}

} // namespace

// ============================================================================
//  C 接口
// ============================================================================
extern "C" {

int astrium_host_init(mc_bridge* bridge, mc_chunk_store* store, const char* plugins_dir) {
    if (g_state.initialized) {
        astrium_host_shutdown();
    }
    if (plugins_dir == nullptr || plugins_dir[0] == '\0') {
        set_last_error("astrium_host_init: plugins_dir 不能为空");
        return -1;
    }
    const std::string dir(plugins_dir);
    if (!dir_exists(dir)) {
        set_last_error("astrium_host_init: 插件目录不存在或不是目录: " + dir);
        return -2;
    }
    g_state.initialized = true;
    g_state.verbose     = true;
    g_state.bridge      = bridge;
    g_state.store       = store;
    g_state.plugins_dir = dir;
    g_state.last_error.clear();
    g_state.tick_index      = 0;
    g_state.pump_cursor     = 0;
    g_state.pump_cursor_valid = false;
    reset_players_and_shadow(); // v1.2：干净起点（玩家表 / 影子绑定 / 每 tick 闸门）
    fill_api_table();
    log_line("abi=" + std::to_string(ASTRIUM_ABI_VERSION) + " dir=" + dir);
    return 0;
}

int astrium_host_load_all(void) {
    if (!g_state.initialized) {
        set_last_error("astrium_host_load_all: 加载器未初始化");
        return -1;
    }
    const std::vector<std::string> files = scan_plugin_files(g_state.plugins_dir);
    log_line("scan files=" + std::to_string(files.size()));

    int loaded = 0;
    int failed = 0;
    for (const std::string& file : files) {
        std::string reason;
        std::string id;
        if (load_one_plugin(file, reason, id) == 0) {
            ++loaded;
        } else {
            ++failed;
        }
    }
    log_line("loaded=" + std::to_string(loaded) + " failed=" + std::to_string(failed) +
             " total=" + std::to_string(g_state.plugins.size()));
    return loaded;
}

int astrium_host_dispatch(AstriumEventKind kind, void* event) {
    if (!g_state.initialized) {
        return -1;
    }
    const std::size_t k = static_cast<std::size_t>(kind);
    if (k < 1 || k >= kMaxKind) {
        return -1;
    }
    // 热路径：连续数组 + 直接函数指针调用（无虚调用 / 无分配 / 无字符串）。
    std::vector<Sub>& bucket = g_state.subs[k];
    const std::size_t n = bucket.size();
    if (n == 0) {
        return 0;
    }
    // 回调期间把"当前插件"设为该订阅者的属主：插件在回调里调 subscribe(NULL, ...)
    // / plugin_data_dir(NULL) / log 时才能解析到自己。合成订阅者（基准）用哨兵，跳过。
    AstriumPlugin* const previous = g_tls_current;
    Sub* const first = bucket.data();
    for (std::size_t i = 0; i < n; ++i) {
        AstriumPlugin* const owner = first[i].owner;
        if (owner != kSyntheticOwner) {
            g_tls_current = owner;
        }
        first[i].fn(first[i].user, kind, event);
    }
    g_tls_current = previous;
    return static_cast<int>(n);
}

void astrium_host_shutdown(void) {
    if (!g_state.initialized) {
        return;
    }
    // 逆序关停（后加载的先关），与加载顺序对称。
    for (auto it = g_state.plugins.rbegin(); it != g_state.plugins.rend(); ++it) {
        AstriumPlugin* plugin = *it;
        if (plugin == nullptr) {
            continue;
        }
        if (plugin->enabled && plugin->fn_disable != nullptr) {
            g_tls_current = plugin;
            const int rc = plugin->fn_disable(plugin);
            g_tls_current = nullptr;
            log_line("disable id=" + plugin->id + " rc=" + std::to_string(rc));
        }
        plugin->enabled = false;
        drop_plugin_subscriptions(plugin);
        const bool freed = module_close(plugin->module);
        log_line("unload id=" + plugin->id + " file=" + plugin->path +
                 " freed=" + (freed ? "1" : "0"));
        delete plugin;
    }
    const std::size_t total = g_state.plugins.size();
    g_state.plugins.clear();
    for (std::size_t k = 0; k < kMaxKind; ++k) {
        g_state.subs[k].clear();
    }
    // v1.2：玩家/影子层状态复位（玩家槽归还实体池、解绑并释放宿主影子对象）。
    reset_players_and_shadow();
    g_state.initialized = false;
    g_state.bridge      = nullptr;
    g_state.store       = nullptr;
    g_state.pump_cursor_valid = false;
    if (total != 0) {
        log_line("shutdown plugins=" + std::to_string(total));
    }
}

std::size_t astrium_host_plugin_count(void) {
    std::size_t count = 0;
    for (const AstriumPlugin* plugin : g_state.plugins) {
        if (plugin != nullptr && plugin->enabled) {
            ++count;
        }
    }
    return count;
}

const char* astrium_host_last_error(void) {
    return g_state.last_error.c_str();
}

int astrium_host_reload(const char* plugin_id) {
    if (!g_state.initialized) {
        set_last_error("astrium_host_reload: 加载器未初始化");
        return -1;
    }
    if (plugin_id == nullptr || plugin_id[0] == '\0') {
        set_last_error("astrium_host_reload: plugin_id 为空");
        return -2;
    }
    const std::string id(plugin_id);
    auto it = std::find_if(g_state.plugins.begin(), g_state.plugins.end(),
                           [&id](const AstriumPlugin* p) {
                               return p != nullptr && p->id == id;
                           });
    if (it == g_state.plugins.end()) {
        set_last_error("astrium_host_reload: 未找到插件 id=" + id);
        return -3;
    }
    AstriumPlugin* plugin = *it;
    const std::string path = plugin->path;
    const std::string file = path.substr(path.find_last_of("\\/") == std::string::npos
                                             ? 0
                                             : path.find_last_of("\\/") + 1);

    // 1) disable + 丢弃订阅 + FreeLibrary
    if (plugin->enabled && plugin->fn_disable != nullptr) {
        g_tls_current = plugin;
        const int rc = plugin->fn_disable(plugin);
        g_tls_current = nullptr;
        log_line("reload disable id=" + id + " rc=" + std::to_string(rc));
    }
    plugin->enabled = false;
    drop_plugin_subscriptions(plugin);
    module_close(plugin->module);
    delete plugin;
    g_state.plugins.erase(it);
    log_line("reload unloaded id=" + id);

    // 2) 重新加载（LoadLibrary -> init -> enable）
    std::string reason;
    std::string loaded_id;
    if (load_one_plugin(file, reason, loaded_id) != 0) {
        set_last_error("astrium_host_reload 失败（插件已被卸载）: " + reason);
        return -4;
    }
    log_line("reload ok id=" + loaded_id);
    return 0;
}

// ---------------------------------------------------------------- 事件泵
int astrium_host_pump_block_events(void) {
    if (!g_state.initialized) {
        return -1;
    }
    if (g_state.bridge == nullptr || g_state.store == nullptr) {
        return 0;
    }
    auto* header = static_cast<mc_bridge_header*>(mc_bridge_base(g_state.bridge));
    if (header == nullptr) {
        return 0;
    }
    const std::uint64_t pushed = header->events_pushed;
    const std::uint64_t capacity = header->event_capacity;
    if (capacity == 0) {
        return 0;
    }
    if (!g_state.pump_cursor_valid) {
        // 首次调用：从当前尾部开始（不回放历史事件，避免误派发装载期写入）。
        g_state.pump_cursor = pushed;
        g_state.pump_cursor_valid = true;
        return 0;
    }
    std::uint64_t cursor = g_state.pump_cursor;
    if (pushed < cursor) {
        cursor = pushed; // 环被重置（理论不会发生）：重新对齐
    }
    std::uint64_t available = pushed - cursor;
    if (available > capacity) {
        cursor = pushed - capacity; // 落后超过容量：旧记录已被覆盖，只能丢弃
        available = capacity;
    }
    if (available == 0) {
        return 0;
    }
    if (available > kMaxEventRecords) {
        cursor = pushed - kMaxEventRecords;
        available = kMaxEventRecords;
    }

    auto* base = static_cast<std::uint8_t*>(mc_bridge_base(g_state.bridge));
    int dispatched = 0;
    for (std::uint64_t seq = cursor; seq < pushed; ++seq) {
        const auto* record = reinterpret_cast<const mc_event*>(
            base + header->event_offset + (seq & (capacity - 1ULL)) * sizeof(mc_event));
        if (record->type != kEvBlock2) {
            continue;
        }
        AstriumBlockEvent block{};
        block.x = static_cast<int32_t>(record->a & 63ULL);
        block.z = static_cast<int32_t>((record->a >> 6) & 63ULL);
        block.y = static_cast<int32_t>(((record->a >> 12) & 0xFFULL) - 64ULL);
        block.prev_state  = static_cast<uint16_t>(record->reserved);
        block.new_state   = static_cast<uint16_t>(record->b);
        block.player_id   = -1; // store 事件不带玩家信息（v1：无法归属到玩家）
        block.cancellable = 1;
        block.cancelled   = 0;

        const AstriumEventKind kind = (block.new_state == 0) ? ASTRIUM_EV_BLOCK_BREAK
                                                             : ASTRIUM_EV_BLOCK_PLACE;
        const int subs = astrium_host_dispatch(kind, &block);
        if (subs > 0) {
            if (g_state.verbose) {
                std::printf("[astrium-plugin] block ev kind=%s x=%d y=%d z=%d prev=%u new=%u"
                            " subs=%d cancelled=%d\n",
                            kind == ASTRIUM_EV_BLOCK_BREAK ? "break" : "place",
                            static_cast<int>(block.x), static_cast<int>(block.y),
                            static_cast<int>(block.z), static_cast<unsigned>(block.prev_state),
                            static_cast<unsigned>(block.new_state), subs,
                            static_cast<int>(block.cancelled));
                std::fflush(stdout);
            }
        }
        if (block.cancellable != 0 && block.cancelled != 0) {
            // 取消：静默回滚（不产生新事件，避免递归派发）。
            (void) mc_store_apply_silent(g_state.store, block.x, block.y, block.z,
                                         block.prev_state);
            if (g_state.verbose) {
                std::printf("[astrium-plugin] cancel revert x=%d y=%d z=%d state=%u\n",
                            static_cast<int>(block.x), static_cast<int>(block.y),
                            static_cast<int>(block.z),
                            static_cast<unsigned>(block.prev_state));
                std::fflush(stdout);
            }
        }
        ++dispatched;
    }
    g_state.pump_cursor = pushed;
    return dispatched;
}

std::size_t astrium_host_subscriber_count(AstriumEventKind kind) {
    const std::size_t k = static_cast<std::size_t>(kind);
    if (k < 1 || k >= kMaxKind) {
        return 0;
    }
    return g_state.subs[k].size();
}

const char* astrium_host_plugins_dir(void) {
    return g_state.plugins_dir.c_str();
}

void astrium_host_set_verbose(int enabled) {
    g_state.verbose = (enabled != 0);
}

void astrium_host_set_tick_index(uint64_t tick) {
    g_state.tick_index = tick;
    // v1.2 tick 边界钩子：玩家事件泵（join/leave 入队 -> 实体池 -> 派发）+ 实体自动绑定。
    // 每 tick 幂等（player_sync_tick/entity_sync_tick 闸门）；未初始化时零副作用。
    if (g_state.initialized) {
        astrium_host_player_sync();
        astrium_host_entity_sync();
        // Exercise a network update arriving after this tick's publication.
        if (tick == 3 && g_state.selftest_dispatched == 1) {
            astrium_host_player_move(1001, 14.5, 64.5, 9.75);
        }
    }
}

// ---------------------------------------------------------------- v1.2 玩家事件 C 接口
// 宿主 exe 需要把这三个入口导出给 mcchajian_bridge.dll（网络层）动态解析。
// 用链接器 /EXPORT 指令而不是 __declspec(dllexport)：函数在 host.h 里已有普通
// extern "C" 声明，再补 dllexport 声明在 MSVC 下会触发"不同链接性"的重定义诊断；
// /EXPORT 只加导出表项，不改变函数类型，也不会污染 bridge 侧包含 host.h 的编译单元。
#if defined(_WIN32) && (defined(_MSC_VER))
#  pragma comment(linker, "/EXPORT:astrium_host_player_join")
#  pragma comment(linker, "/EXPORT:astrium_host_player_leave")
#  pragma comment(linker, "/EXPORT:astrium_host_player_move")
#endif

void astrium_host_player_join(int32_t entity_id, const char* name) {
    if (!g_state.initialized || entity_id <= 0) {
        // entity_id <= 0 不是真实实体 id：明确拒绝，不构造假事件。
        return;
    }
    push_pending(false, entity_id, name);
}

void astrium_host_player_leave(int32_t entity_id, const char* name) {
    if (!g_state.initialized || entity_id <= 0) {
        return;
    }
    push_pending(true, entity_id, name);
}

void astrium_host_player_move(int32_t entity_id, double x, double y, double z) {
    if (!g_state.initialized || entity_id <= 0) {
        return;
    }
    if (!(std::isfinite(x) && std::isfinite(y) && std::isfinite(z))) {
        set_last_error("astrium_host_player_move: 非有限坐标（NaN/Inf）被拒绝");
        return; // 不把 NaN/Inf 写进实体池
    }
    std::lock_guard<std::mutex> guard(g_state.players.mutex);
    const std::size_t index = find_player_locked(g_state.players, entity_id);
    if (index >= g_state.players.online.size()) {
        // join 还没被 tick 线程消费（同连接线程按 join -> move 顺序调用）：
        // 把位置挂到待派发 join 上，由 player_sync 在登记玩家时取用。
        for (std::size_t i = 0; i < g_state.players.pending.size(); ++i) {
            PendingPlayerEvent& pending = g_state.players.pending[i];
            if (pending.player_id == entity_id && pending.is_leave == 0) {
                pending.has_position = 1;
                pending.x = x;
                pending.y = y;
                pending.z = z;
                return;
            }
        }
        return; // 未知玩家：忽略（不凭空创造玩家）
    }
    PlayerRecord& record = g_state.players.online[index];
    record.pending_x = x;
    record.pending_y = y;
    record.pending_z = z;
    record.position_pending = true;
}

void astrium_host_player_sync(void) {
    if (!g_state.initialized) {
        return;
    }
    if (g_state.player_sync_tick == g_state.tick_index) {
        return; // 本 tick 已经同步过（set_tick_index 与显式调用是幂等的）
    }
    g_state.player_sync_tick = g_state.tick_index;
    player_selftest_drive(); // 仅 ASTRIUM_SELFTEST_PLAYER=1 时有效，默认零副作用
    player_sync_impl();
}

void astrium_host_entity_sync(void) {
    if (!g_state.initialized) {
        return;
    }
    if (g_state.entity_sync_tick == g_state.tick_index) {
        return;
    }
    g_state.entity_sync_tick = g_state.tick_index;
    entity_sync_impl();
}

int astrium_host_entity_shadow_position(int slot, double* x, double* y, double* z) {
    if (!g_state.initialized || slot < 0 || static_cast<std::size_t>(slot) >= kMaxEntitySlots) {
        return 0;
    }
    const ShadowSlotBinding& binding = g_state.shadow_slots[slot];
    if (!binding.bound || binding.shadow_obj == nullptr) {
        set_last_error("astrium_host_entity_shadow_position: slot=" + std::to_string(slot) +
                       " 未绑定影子 Entity（先调用 astrium_host_entity_sync）");
        return 0;
    }
    double px = 0.0;
    double py = 0.0;
    double pz = 0.0;
    if (shadow_read_component(binding.shadow_obj, 0, &px) == 0 ||
        shadow_read_component(binding.shadow_obj, 1, &py) == 0 ||
        shadow_read_component(binding.shadow_obj, 2, &pz) == 0) {
        return 0;
    }
    if (x != nullptr) {
        *x = px;
    }
    if (y != nullptr) {
        *y = py;
    }
    if (z != nullptr) {
        *z = pz;
    }
    return 1;
}

void* astrium_host_entity_shadow(int slot) {
    if (!g_state.initialized || slot < 0 || static_cast<std::size_t>(slot) >= kMaxEntitySlots) {
        return nullptr;
    }
    const ShadowSlotBinding& binding = g_state.shadow_slots[slot];
    return binding.bound ? binding.shadow_obj : nullptr;
}

int astrium_host_player_selftest(void) {
    return g_state.selftest_dispatched;
}

// ---------------------------------------------------------------- 基准钩子
void ASTRIUM_CALL astrium_bench_synthetic_fn(void* user, AstriumEventKind, void* event) {
    (void) event;
    if (user != nullptr) {
        auto* counter = static_cast<std::uint64_t*>(user);
        *counter += 1;
    }
}

int astrium_host_bench_add_synthetic(AstriumEventKind kind, int count) {
    if (!g_state.initialized) {
        return -1;
    }
    const std::size_t k = static_cast<std::size_t>(kind);
    if (k < 1 || k >= kMaxKind || count <= 0) {
        return -2;
    }
    int added = 0;
    for (int i = 0; i < count; ++i) {
        if (g_state.subs[k].size() >= kMaxSubsPerKind) {
            break;
        }
        g_state.subs[k].push_back(Sub{&astrium_bench_synthetic_fn, nullptr, kSyntheticOwner});
        ++added;
    }
    return added;
}

void astrium_host_bench_clear_synthetic(void) {
    for (std::size_t k = 0; k < kMaxKind; ++k) {
        auto& vec = g_state.subs[k];
        vec.erase(std::remove_if(vec.begin(), vec.end(),
                                 [](const Sub& s) { return s.owner == kSyntheticOwner; }),
                  vec.end());
    }
}

uint16_t astrium_host_bench_block_get(int32_t x, int32_t y, int32_t z) {
    // 与插件完全相同的调用路径：经 API 表函数指针 -> api_block_get -> mc_store_get。
    return g_state.api.block_get(reinterpret_cast<AstriumHost*>(&g_state), x, y, z);
}

// ---------------------------------------------------------------- 基准钩子：批量 API
// 与插件完全同路径：query_capability(ASTRIUM_CAP_SIMD_BATCH) 拿到的函数表指针。
const AstriumBatchApi* astrium_host_batch_api(void) {
    return &g_batch_api;
}

const AstriumBatchStatusApi* astrium_host_batch_status_api(void) {
    return &g_batch_status_api;
}

AstriumHost* astrium_host_handle(void) {
    return reinterpret_cast<AstriumHost*>(&g_state);
}

mc_chunk_store* astrium_host_store(void) {
    return g_state.store;
}

} // extern "C"
