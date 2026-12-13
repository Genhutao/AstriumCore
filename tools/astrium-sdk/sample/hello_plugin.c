// ============================================================================
//  Astrium 原生插件示例 1：hello_plugin
//
//  演示：
//   - 3 个必需导出 + 可选 astrium_plugin_set_self
//   - init 里用 subscribe(NULL, ...) 订阅（宿主按"当前插件"线程局部状态解析 NULL）
//   - 每 tick 之外的真实事件：BLOCK_BREAK（坐标 / 前值 / 新值）
//   - 确定性 50% 概率取消（LCG，不用 rand()，保证多次运行输出一致）
//   - api->log / plugin_data_dir / tick_index / block_get 的调用方式
//
//  编译（MSVC x64）：
//    cl /nologo /LD /W4 /WX /O2 /TC /I<repo>\native\include hello_plugin.c
//  或直接跑 SDK 里的 build.ps1。
// ============================================================================
#include <stdint.h>
#include <stdio.h>

#include "astrium/plugin.h"

// ---- 插件自身状态：全部是插件进程内的静态数据，不跨 DLL 边界 ----
static const AstriumHostApi* g_api  = NULL;
static AstriumHost*          g_host = NULL;
static AstriumPlugin*        g_self = NULL;

static uint32_t g_rng       = 0x2545F491u; // 确定性 LCG（不是安全随机，只用来做 50% 演示）
static uint64_t g_breaks    = 0;
static uint64_t g_cancelled = 0;
static uint64_t g_joins     = 0;
static uint64_t g_leaves    = 0;

static uint32_t next_rand(void) {
    g_rng = g_rng * 1664525u + 1013904223u;
    return g_rng >> 8;
}

// ---- v1.2：玩家上下线事件（宿主派发真实 player_id / name，不再是 -1 占位）----
static void ASTRIUM_CALL on_player_join(void* user, AstriumEventKind kind, void* event) {
    AstriumPlayerEvent* ev = (AstriumPlayerEvent*) event;
    char msg[160];
    (void) user;
    (void) kind;
    ++g_joins;
    (void) snprintf(msg, sizeof(msg), "player_join id=%d name=%s",
                    (int) ev->player_id, ev->name);
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
}

static void ASTRIUM_CALL on_player_leave(void* user, AstriumEventKind kind, void* event) {
    AstriumPlayerEvent* ev = (AstriumPlayerEvent*) event;
    char msg[160];
    (void) user;
    (void) kind;
    ++g_leaves;
    (void) snprintf(msg, sizeof(msg), "player_leave id=%d name=%s",
                    (int) ev->player_id, ev->name);
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
}

// ---- 可选导出：宿主在 init 成功、enable 之前调用，把稳定句柄交给插件 ----
ASTRIUM_PLUGIN_EXPORT void ASTRIUM_CALL astrium_plugin_set_self(AstriumPlugin* self) {
    g_self = self;
}

static void ASTRIUM_CALL on_block_break(void* user, AstriumEventKind kind, void* event) {
    (void) user;
    (void) kind;
    AstriumBlockEvent* ev = (AstriumBlockEvent*) event;
    char msg[192];

    ++g_breaks;
    // 50% 取消（确定性 LCG）。cancellable=0 的事件不允许取消。
    if ((next_rand() % 100u) < 50u) {
        if (ev->cancellable != 0) {
            ev->cancelled = 1;
            ++g_cancelled;
        }
    }
    (void) snprintf(msg, sizeof(msg),
                    "block_break x=%d y=%d z=%d prev=%u new=%u cancel=%d",
                    (int) ev->x, (int) ev->y, (int) ev->z, (unsigned) ev->prev_state,
                    (unsigned) ev->new_state, (int) ev->cancelled);
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
}

// ---- 必需导出 1：init ----
ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_init(const AstriumHostApi* api,
                                                           AstriumPluginInfo* info) {
    if (api == NULL || info == NULL) {
        return -1;
    }
    if (api->abi_version != ASTRIUM_ABI_VERSION) {
        return -2; // 宿主 ABI 与插件编译期期望不一致：拒绝初始化
    }
    g_api  = api;
    g_host = (AstriumHost*) api->host;

    info->id          = "hello";
    info->name        = "Hello Native Plugin";
    info->version     = "1.0.0";
    info->api_version = ASTRIUM_ABI_VERSION;

    // 此时 set_self 还没被调用，g_self 为 NULL：宿主用线程局部"当前插件"解析。
    if (api->subscribe(NULL, ASTRIUM_EV_BLOCK_BREAK, &on_block_break, NULL) != 0) {
        return -3;
    }
    // v1.2：玩家上下线（宿主在 tick 边界派发真实 player_id + name）
    if (api->subscribe(NULL, ASTRIUM_EV_PLAYER_JOIN, &on_player_join, NULL) != 0) {
        return -4;
    }
    if (api->subscribe(NULL, ASTRIUM_EV_PLAYER_LEAVE, &on_player_leave, NULL) != 0) {
        return -5;
    }
    return 0;
}

// ---- 必需导出 2：enable ----
ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_enable(AstriumPlugin* self) {
    char msg[320];
    const char* dir;
    if (g_api == NULL) {
        return -1;
    }
    g_self = (self != NULL) ? self : g_self;
    dir    = g_api->plugin_data_dir(g_self);
    (void) snprintf(msg, sizeof(msg), "hello enable ok tick=%llu data_dir=%s",
                    (unsigned long long) g_api->tick_index(g_host),
                    (dir != NULL) ? dir : "(null)");
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
    return 0;
}

// ---- 必需导出 3：disable ----
ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_disable(AstriumPlugin* self) {
    char msg[256];
    if (g_api == NULL) {
        return -1;
    }
    g_self = (self != NULL) ? self : g_self;
    (void) snprintf(msg, sizeof(msg),
                    "hello disable breaks=%llu cancelled=%llu joins=%llu leaves=%llu",
                    (unsigned long long) g_breaks, (unsigned long long) g_cancelled,
                    (unsigned long long) g_joins, (unsigned long long) g_leaves);
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
    return 0;
}
