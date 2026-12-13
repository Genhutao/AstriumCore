// ============================================================================
//  宿主侧原生插件加载器 —— 内部 C++ 接口（native/src/astrium/host.cpp 实现）
//
//  只被宿主可执行文件（native/src/host/main.cpp）与基准/自检使用；
//  插件**不**包含本头（插件只用 astrium/plugin.h）。
//
//  接口设计要点
//  - 全部 extern "C"，参数/返回值只有 POD，方便宿主任何模块调用。
//  - `astrium_host_init` 只记录 bridge/store/插件目录，不碰磁盘。
//  - `astrium_host_load_all` 扫目录（**不递归**）、逐插件独立加载；单个失败只记日志
//    并继续，绝不抛异常 / 崩溃。
//  - `astrium_host_dispatch` 是热路径：按 kind 分桶的连续数组 + 直接函数指针调用。
//  - `astrium_host_shutdown` 幂等：disable（逆序）-> 丢弃订阅 -> FreeLibrary。
//  - 热重载 `astrium_host_reload`：disable -> FreeLibrary -> LoadLibrary -> init ->
//    enable。**仅当宿主不处于派发中**时调用（tick 边界）。
// ============================================================================
#ifndef ASTRIUM_HOST_H
#define ASTRIUM_HOST_H

#include <stddef.h>
#include <stdint.h>

#include "astrium/plugin.h"

// P3-03：宿主 exe 需要导出 `astrium_host_player_join/leave/move` 供 bridge
// （网络层，链接方向 bridge -> exe）运行期解析。两套平台的导出方式不同：
//   Windows：链接器 /EXPORT 指令（见 host.cpp；不能用 __declspec(dllexport)，
//            那会与 host.h 的普通 extern "C" 声明冲突成"不同链接性"诊断）。
//   POSIX  ：默认可见性属性 + 链接期 -rdynamic（CMake target ENABLE_EXPORTS），
//            把符号放进 exe 的动态符号表，否则 dlsym(RTLD_DEFAULT) 找不到。
#if defined(_WIN32)
#define ASTRIUM_HOST_EXPORT
#elif defined(__GNUC__) || defined(__clang__)
#define ASTRIUM_HOST_EXPORT __attribute__((visibility("default")))
#else
#define ASTRIUM_HOST_EXPORT
#endif

#ifdef __cplusplus
extern "C" {
#endif

// 前置声明（真实定义在 mcchajian/bridge/abi.h 与 src/bridge/store.h）。
// 这里刻意不包含它们：加载器源码自己包含，调用方也可只拿到指针。
typedef struct mc_bridge mc_bridge;
typedef struct mc_chunk_store mc_chunk_store;

// ---------------------------------------------------------------- 生命周期
// 初始化加载器状态。bridge / store 可以为 NULL（纯派发 / 基准模式）。
// plugins_dir 必须存在且是目录，否则返回 <0（错误见 astrium_host_last_error）。
// 返回值：0 = 成功；-1 = 参数非法；-2 = 目录不可用。
int astrium_host_init(mc_bridge* bridge, mc_chunk_store* store, const char* plugins_dir);

// 扫 plugins_dir 下（**不递归**）全部 *.dll，按文件名排序后逐个：
//   LoadLibrary -> 解析 3 个必需导出 -> 取 Info -> ABI 校验 -> set_self(可选)
//   -> init -> 建数据目录 -> enable
// 返回：成功加载并 enable 的插件数（>=0）；<0 = 加载器未初始化。
// 单个插件失败不终止扫描；失败原因见 astrium_host_last_error 与 stderr。
int astrium_host_load_all(void);

// 派发一个事件到该 kind 的全部订阅者（同步、单线程）。
// 返回：实际调用的订阅者数量；-1 = kind 非法 / 加载器未初始化。
// 取消语义由调用方检查事件结构（AstriumBlockEvent.cancelled）。
int astrium_host_dispatch(AstriumEventKind kind, void* event);

// 逆序 disable 全部插件 -> 丢弃订阅 -> FreeLibrary；幂等。
void astrium_host_shutdown(void);

// 已成功加载（且当前 enabled）的插件数。
size_t astrium_host_plugin_count(void);

// 最近一次错误/拒绝原因（UTF-8，NUL 结尾，宿主静态缓冲）。没有错误时返回 ""。
const char* astrium_host_last_error(void);

// 热重载单个插件（按 id 查找）。成功返回 0；失败返回 <0（原因见 last_error）。
// 约束：只能在 tick 边界调用，不能在事件派发中调用。
int astrium_host_reload(const char* plugin_id);

// ---------------------------------------------------------------- 事件泵
// 从 bridge 事件环尾部（上次 pump 之后）读取 EV_BLOCK2（store 提交产生的方块变化），
// 翻译成 AstriumBlockEvent 并派发；被插件取消的写入立即用 mc_store_apply_silent 回滚
// （静默：不再产生事件，避免递归）。
// 返回：本次派发的事件条数（>=0）；<0 = 未初始化 / 无 bridge。
// 非阻塞、无分配（每 tick 调一次，O(新增事件数)）。
int astrium_host_pump_block_events(void);

// 当前已订阅某 kind 的订阅者数量（基准 / 诊断用）。
size_t astrium_host_subscriber_count(AstriumEventKind kind);

// ---------------------------------------------------------------- 宿主 tick 接线
// 宿主 tick 循环每 tick 调用一次，供插件经 api->tick_index() 读取当前 tick。
void astrium_host_set_tick_index(uint64_t tick);

// ---------------------------------------------------------------- 基准钩子（仅基准使用）
// 合成订阅者：直接放进该 kind 的派发桶（owner 为哨兵，不影响真实插件），
// 用来测量"纯派发地板"（1/8 订阅者的宿主内联回调）。
int  astrium_host_bench_add_synthetic(AstriumEventKind kind, int count);
void astrium_host_bench_clear_synthetic(void);
// 与插件完全同路径的 block_get：API 表函数指针 -> api_block_get -> mc_store_get。
uint16_t astrium_host_bench_block_get(int32_t x, int32_t y, int32_t z);

// ---------------------------------------------------------------- 基准钩子：批量 API
// 返回宿主能力表（与 query_capability 返回的是同一份，插件拿到的就是它），
// 供基准/自检用"插件视角"的函数指针调用路径测量与交叉验证。
const AstriumBatchApi*       astrium_host_batch_api(void);
const AstriumBatchStatusApi* astrium_host_batch_status_api(void);
// 宿主不透明句柄（= AstriumHostApi.host）与当前 store（基准/自检用；可能为 NULL）。
AstriumHost*   astrium_host_handle(void);
mc_chunk_store* astrium_host_store(void);
// 合成订阅者回调本身（导出供基准计数；不适合生产使用）。
void ASTRIUM_CALL astrium_bench_synthetic_fn(void* user, AstriumEventKind kind, void* event);

// ---------------------------------------------------------------- 数据 / 诊断
// 插件目录（init 传入的路径副本；未初始化返回 ""）。
const char* astrium_host_plugins_dir(void);

// 打开/关闭"加载器日志"总开关（默认开）。关掉后只保留 last_error，不打印。
void astrium_host_set_verbose(int enabled);

// ---------------------------------------------------------------- 玩家事件（v1.2）
// 网络层（native/src/net/acceptor.cpp，由 inventory-system 接线）在玩家**进入 PLAY**
// 与**连接断开**时调用；本组函数线程安全，可从任意网络连接线程调用。真正的插件回调
// 派发在宿主 tick 线程完成（ABI v1 线程模型：回调只从 tick 线程发出）：
//   join/move/leave 只入队（固定大小，满则丢并记 drop 计数，不阻塞网络线程）；
//   astrium_host_player_sync() 在 tick 边界应用队列 -> 更新实体池 -> 派发事件。
//
// 实体绑定（v1.2）：
//   astrium_host_entity_sync() 遍历实体池活跃槽，为每个槽分配/复用影子 Entity 对象
//   并调用 mc_shadow_dispatch_bind_entity() 自动绑定（不再需要 Java 侧手动 bindEntity）。
//
// 调用位置（宿主 tick 线程，main.cpp tick 循环）：
//   astrium_host_set_tick_index() 已在每个 tick 被调用；它会以"每 tick 一次"的幂等方式
//   调用 player_sync + entity_sync（见 host.cpp），因此 main.cpp **零改动**即可工作。
//   需要显式调用时（更直观）直接调下面两个函数即可，重复调用幂等。
// 玩家进入 PLAY：entity_id = 网络层真实实体 id（协议 Join Game 的 entity_id，> 0），
// name = 真实玩家名（NUL 结尾 UTF-8，超长截断到 63 字节 + NUL）。
// 调用后紧接一次 astrium_host_player_move() 提供首帧真实位置（否则该玩家暂无位置，
// 不会被塞进实体池 —— 不编造 0,0,0）。
ASTRIUM_HOST_EXPORT void astrium_host_player_join(int32_t entity_id, const char* name);

// 玩家断开：entity_id/name 与 join 相同。派发 ASTRIUM_EV_PLAYER_LEAVE 并回收实体池槽。
ASTRIUM_HOST_EXPORT void astrium_host_player_leave(int32_t entity_id, const char* name);

// 玩家位置上报（网络层每收到一次被接受的移动 / 进服首帧位置后调用）。
// 只更新宿主内的玩家位置缓存；实体池写入发生在下一次 player_sync（tick 线程）。
ASTRIUM_HOST_EXPORT void astrium_host_player_move(int32_t entity_id, double x, double y,
                                                 double z);
// tick 边界：应用 join/leave 队列 -> 更新玩家位置 -> 把在线玩家同步进实体池
// -> 派发 ASTRIUM_EV_PLAYER_JOIN / ASTRIUM_EV_PLAYER_LEAVE。
// 每个 tick 至多真正执行一次（set_tick_index 已调用它；显式重复调用幂等）。
void astrium_host_player_sync(void);

// tick 边界：实体池活跃槽 -> 影子 Entity 自动绑定 / 解绑（幂等）。
// 影子层不可用（未编译进 bridge）时明确记日志并跳过，不伪造绑定成功。
void astrium_host_entity_sync(void);

// ---------------------------------------------------------------- 诊断 / 自测（v1.2）
// 影子层读回实体池槽坐标（与 Entity.getX/getY/getZ 同一 curated handler + 绑定）。
// 返回 1 = 成功（out 真实值）；0 = 槽无效/未绑定/影子层不可用（原因写入 last_error）。
int astrium_host_entity_shadow_position(int slot, double* x, double* y, double* z);
// 已自动绑定的影子对象指针（诊断用；0 = 无）。
void* astrium_host_entity_shadow(int slot);
// 玩家位置自测（env ASTRIUM_SELFTEST_PLAYER=1 时由 tick 钩子驱动；见 host.cpp）。
// 返回已派发的合成 join/leave 事件数（仅自测；默认关闭，零输出）。
int astrium_host_player_selftest(void);

// ---------------------------------------------------------------- 跨模块接线辅助（v1.2）
// astrium 加载器编译进宿主 exe（mcchajian_host.exe），网络层编译进 mcchajian_bridge.dll。
// 方向是 bridge → exe，**不能**静态链接（会引入链接方向问题），所以宿主 exe 用
// __declspec(dllexport) 导出 astrium_host_player_join/leave/move，网络层用下面的
// 运行期解析器取函数指针（每个网络连接线程解析一次即可；返回 NULL = 宿主没导出）。
// 注意：这段在 extern "C" 之外（windows.h 里有 C++ 模板，不能在 extern "C" 里 include）。
#ifdef __cplusplus
} // extern "C"
#endif

#if defined(_WIN32) && defined(__cplusplus)
#include <windows.h>
typedef void (ASTRIUM_CALL *AstriumHostPlayerEventFn)(int32_t entity_id, const char* name);
typedef void (ASTRIUM_CALL *AstriumHostPlayerMoveFn)(int32_t entity_id, double x, double y,
                                                     double z);

inline void* astrium_host_resolve(const char* symbol) {
    const HMODULE exe = ::GetModuleHandleA(nullptr);
    if (exe == nullptr) {
        return nullptr;
    }
    return reinterpret_cast<void*>(::GetProcAddress(exe, symbol));
}
inline AstriumHostPlayerEventFn astrium_host_lookup_player_join(void) {
    return reinterpret_cast<AstriumHostPlayerEventFn>(
        astrium_host_resolve("astrium_host_player_join"));
}
inline AstriumHostPlayerEventFn astrium_host_lookup_player_leave(void) {
    return reinterpret_cast<AstriumHostPlayerEventFn>(
        astrium_host_resolve("astrium_host_player_leave"));
}
inline AstriumHostPlayerMoveFn astrium_host_lookup_player_move(void) {
    return reinterpret_cast<AstriumHostPlayerMoveFn>(
        astrium_host_resolve("astrium_host_player_move"));
}
#elif (defined(__linux__) || defined(__APPLE__) || defined(__FreeBSD__) || \
       defined(__unix__)) && defined(__cplusplus)
// P3-03：Linux/macOS 下的等价实现（与 Windows 版本同签名、同语义）。
//   dlsym(RTLD_DEFAULT, ...) 在"全局作用域"里查符号，包含主程序（宿主 exe）的
//   动态符号表 —— 前提是宿主链接时加了 -rdynamic（native/CMakeLists.txt 已对
//   mcchajian_host 打开 ENABLE_EXPORTS），且入口函数有默认可见性
//   （ASTRIUM_HOST_EXPORT）。
//   解析失败返回 nullptr：网络层据此记一次日志并停止上报，绝不伪造"已派发"。
#include <dlfcn.h>
typedef void (ASTRIUM_CALL *AstriumHostPlayerEventFn)(int32_t entity_id, const char* name);
typedef void (ASTRIUM_CALL *AstriumHostPlayerMoveFn)(int32_t entity_id, double x, double y,
                                                     double z);

inline void* astrium_host_resolve(const char* symbol) {
    if (symbol == nullptr) {
        return nullptr;
    }
    void* found = ::dlsym(RTLD_DEFAULT, symbol);
    if (found != nullptr) {
        return found;
    }
    // 兜底：个别构建把主程序排除在全局作用域外。dlopen(nullptr) 拿的是主程序句柄，
    // 查完立即 dlclose（只借句柄用，不改变任何模块的生命周期）。
    void* self = ::dlopen(nullptr, RTLD_LAZY);
    if (self == nullptr) {
        return nullptr;
    }
    found = ::dlsym(self, symbol);
    ::dlclose(self);
    return found;
}
inline AstriumHostPlayerEventFn astrium_host_lookup_player_join(void) {
    return reinterpret_cast<AstriumHostPlayerEventFn>(
        astrium_host_resolve("astrium_host_player_join"));
}
inline AstriumHostPlayerEventFn astrium_host_lookup_player_leave(void) {
    return reinterpret_cast<AstriumHostPlayerEventFn>(
        astrium_host_resolve("astrium_host_player_leave"));
}
inline AstriumHostPlayerMoveFn astrium_host_lookup_player_move(void) {
    return reinterpret_cast<AstriumHostPlayerMoveFn>(
        astrium_host_resolve("astrium_host_player_move"));
}
#endif

#endif // ASTRIUM_HOST_H

