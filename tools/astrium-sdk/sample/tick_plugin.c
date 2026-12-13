// ============================================================================
//  Astrium 原生插件示例 2：tick_plugin
//
//  演示：
//   - 订阅 ASTRIUM_EV_TICK（每 tick 一次，同步在宿主 tick 线程）
//   - 每 tick 调 tick_index() + 若干 block_get()，统计"每 tick 平均读取成本"
//   - world_seed() 的返回值处理（ABI v1 宿主暂无世界种子 -> 返回 0，插件必须判）
//   - 严格只导出 3 个必需函数（**没有** astrium_plugin_set_self）：
//     所有控制面调用都传 NULL，由宿主按"当前插件"解析。
//   - 每 10 tick 打一条日志（不是每 tick 打，避免拖慢宿主）
// ============================================================================
#include <stdint.h>
#include <stdio.h>

#include "astrium/plugin.h"

#define PROBE_COUNT 4

static const AstriumHostApi* g_api  = NULL;
static AstriumHost*          g_host = NULL;

static const int32_t g_probe[PROBE_COUNT][3] = {
    {5, -60, 5}, {6, -60, 6}, {7, -60, 7}, {8, -59, 8}
};

static uint64_t g_ticks       = 0;
static uint64_t g_gets        = 0;
static uint64_t g_non_air     = 0;
static uint16_t g_last_states[PROBE_COUNT];

static void ASTRIUM_CALL on_tick(void* user, AstriumEventKind kind, void* event) {
    (void) user;
    (void) kind;
    const AstriumTickEvent* tick = (const AstriumTickEvent*) event;
    char msg[192];
    int i;

    ++g_ticks;
    if (tick != NULL) {
        // 与宿主调度同源的 tick 序号；用于验证 tick 事件确实在推进。
        (void) tick->tick_index;
    }
    for (i = 0; i < PROBE_COUNT; ++i) {
        const uint16_t state = g_api->block_get(g_host, g_probe[i][0], g_probe[i][1],
                                                g_probe[i][2]);
        g_last_states[i] = state;
        ++g_gets;
        if (state != 0) {
            ++g_non_air;
        }
    }
    if ((g_ticks % 10u) == 0u && g_api->log != NULL) {
        (void) snprintf(msg, sizeof(msg),
                        "tick n=%llu host_tick=%llu gets=%llu non_air=%llu p0=%u",
                        (unsigned long long) tick->tick_index, (unsigned long long) g_ticks,
                        (unsigned long long) g_gets, (unsigned long long) g_non_air,
                        (unsigned) g_last_states[0]);
        g_api->log(g_host, ASTRIUM_LOG_TRACE, msg);
    }
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_init(const AstriumHostApi* api,
                                                           AstriumPluginInfo* info) {
    uint64_t seed = 0;
    char msg[256];

    if (api == NULL || info == NULL) {
        return -1;
    }
    if (api->abi_version != ASTRIUM_ABI_VERSION) {
        return -2;
    }
    g_api  = api;
    g_host = (AstriumHost*) api->host;

    info->id          = "tick_stats";
    info->name        = "Tick Stats (block_get probe)";
    info->version     = "1.0.0";
    info->api_version = ASTRIUM_ABI_VERSION;

    // 世界种子：ABI v1 明确可能"没有"，统一按返回值判断，不假设一定成功。
    if (api->world_seed(g_host, &seed) == 0) {
        (void) snprintf(msg, sizeof(msg), "world_seed unsupported (ABI v1 宿主未提供)");
        api->log(g_host, ASTRIUM_LOG_WARN, msg);
    }
    // 只导出 3 个函数 -> 控制面 self 传 NULL，宿主按当前插件解析。
    if (api->subscribe(NULL, ASTRIUM_EV_TICK, &on_tick, NULL) != 0) {
        return -3;
    }
    return 0;
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_enable(AstriumPlugin* self) {
    char msg[320];
    if (g_api == NULL) {
        return ASTRIUM_ERR_INVALID;
    }
    if (self == NULL) {
        return ASTRIUM_ERR_INVALID; // 宿主必须传非空句柄给 enable（ABI 约定）
    }
    (void) snprintf(msg, sizeof(msg),
                    "tick_plugin enable ok probes=%d abi_minor=%u struct_size=%u", PROBE_COUNT,
                    (unsigned) g_api->abi_minor, (unsigned) g_api->struct_size);
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);

    // 能力查询演示：SIMD 批量 API 自 v1.1 起**已实现**（历史上返回
    // ASTRIUM_ERR_NOT_IMPLEMENTED(-2)）。用真实坐标做一次 1 格批量读，验证
    // 函数表可用且返回 ASTRIUM_OK，而不是崩溃 / 静默假数据。
    if (g_api->query_capability != NULL) {
        const AstriumBatchApi* batch =
            (const AstriumBatchApi*) g_api->query_capability(g_host, ASTRIUM_CAP_SIMD_BATCH);
        if (batch == NULL) {
            g_api->log(g_host, ASTRIUM_LOG_WARN, "capability SIMD_BATCH: absent (NULL)");
        } else {
            const int32_t xyz[3] = {5, -60, 5};
            uint16_t out_state = 0;
            const int rc = batch->block_get_batch(g_host, xyz, &out_state, 1);
            (void) snprintf(msg, sizeof(msg),
                            "capability SIMD_BATCH: present=1 block_get_batch rc=%d state=%u "
                            "(0=ASTRIUM_OK 已实现；-7=宿主当前没有 store，未 --store-load/attach)",
                            rc, (unsigned) out_state);
            g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
        }
    }
    return 0;
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_disable(AstriumPlugin* self) {
    char msg[256];
    if (g_api == NULL) {
        return -1;
    }
    (void) self;
    (void) snprintf(msg, sizeof(msg),
                    "tick_plugin disable ticks=%llu block_get_calls=%llu non_air=%llu",
                    (unsigned long long) g_ticks, (unsigned long long) g_gets,
                    (unsigned long long) g_non_air);
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
    return 0;
}
