// ============================================================================
//  Astrium 原生插件示例 3：bench_plugin（仅用于性能基准）
//
//  唯一目的：提供一个"真实 DLL 订阅者"，回调体只做一次自增 ——
//  这样测出来的 ns/op 是**跨模块直接 C 调用**的成本，不掺杂业务逻辑。
//  不要在生产里用它（它不做任何有用的事）。
// ============================================================================
#include <stdint.h>

#include "astrium/plugin.h"

static const AstriumHostApi* g_api  = NULL;
static AstriumHost*          g_host = NULL;
static uint64_t              g_hits = 0; // volatile 防止被优化掉

static void ASTRIUM_CALL on_tick(void* user, AstriumEventKind kind, void* event) {
    (void) user;
    (void) kind;
    (void) event;
    g_hits += 1;
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_init(const AstriumHostApi* api,
                                                           AstriumPluginInfo* info) {
    if (api == NULL || info == NULL) {
        return -1;
    }
    if (api->abi_version != ASTRIUM_ABI_VERSION) {
        return -2;
    }
    g_api  = api;
    g_host = (AstriumHost*) api->host;
    info->id          = "bench_noop";
    info->name        = "Bench No-op Subscriber";
    info->version     = "1.0.0";
    info->api_version = ASTRIUM_ABI_VERSION;
    return (api->subscribe(NULL, ASTRIUM_EV_TICK, &on_tick, NULL) == 0) ? 0 : -3;
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_enable(AstriumPlugin* self) {
    (void) self;
    (void) g_api;
    (void) g_host;
    return 0;
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_disable(AstriumPlugin* self) {
    (void) self;
    return 0;
}
