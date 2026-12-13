// ============================================================================
//  Astrium 原生插件示例：player_plugin（v1.2 玩家事件 + 实体自动绑定）
//
//  演示：
//   - 订阅 ASTRIUM_EV_PLAYER_JOIN / ASTRIUM_EV_PLAYER_LEAVE：打印**真实** player_id/name
//     （v1.2 起宿主在 tick 边界派发；此前枚举已存在但从不发出）；
//   - 订阅 ASTRIUM_EV_TICK：每个 tick 用 ASTRIUM_CAP_ENTITY_POOL 查询在线玩家快照
//     （position/health 来自宿主实体池真实值）与"影子 Entity 坐标读回"
//     （AstriumEntityApi.shadow_position 走影子层分发表里 Entity.getX/getY/getZ 的
//      curated handler，与 Java ShadowDispatch 同一 handler + 同一实体池绑定）；
//   - 不伪造：查询失败（能力缺失 / 未绑定 / 影子层缺失）只打印失败原因，不打印假坐标。
//
//  编译（MSVC x64，纯 C）：
//    cl /nologo /LD /W4 /WX /O2 /TC /utf-8 /I<repo>\native\include player_plugin.c
//  或直接跑 SDK 里的 build.ps1（输出到 out\players\player_plugin.dll）。
// ============================================================================
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <windows.h>
#endif

#include "astrium/plugin.h"

static const AstriumHostApi*    g_api  = NULL;
static AstriumHost*             g_host = NULL;
static const AstriumEntityApi*  g_ent  = NULL;
static uint64_t                 g_joins   = 0;
static uint64_t                 g_leaves  = 0;
static uint64_t                 g_ticks   = 0;
static uint64_t                 g_queries = 0;
static uint64_t                 g_snapshot_errors = 0;
static int                      g_query_only = 0;

// 插件侧的 player_id -> name 缓存（实体池不存名字；名字只来自 join 事件）。
#define MAX_TRACKED 64
static int32_t g_ids[MAX_TRACKED];
static char    g_names[MAX_TRACKED][64];
static uint64_t g_samples[MAX_TRACKED];
static unsigned g_crossings[MAX_TRACKED];
static int g_last_negative_z[MAX_TRACKED];

static void track_player(int32_t player_id, const char* name) {
    int i;
    for (i = 0; i < MAX_TRACKED; ++i) {
        if (g_ids[i] == player_id) {
            break;
        }
    }
    if (i == MAX_TRACKED) {
        for (i = 0; i < MAX_TRACKED; ++i) {
            if (g_ids[i] == 0) {
                break;
            }
        }
    }
    if (i == MAX_TRACKED) {
        return;
    }
    {
        int n = 0;
        g_ids[i] = player_id;
        g_samples[i] = 0;
        g_crossings[i] = 0;
        if (name != NULL) {
            while (n + 1 < 64 && name[n] != '\0') {
                g_names[i][n] = name[n];
                ++n;
            }
        }
        g_names[i][n] = '\0';
    }
}

static int tracked_index(int32_t player_id) {
    int i;
    for (i = 0; i < MAX_TRACKED; ++i) {
        if (g_ids[i] == player_id) {
            return i;
        }
    }
    return -1;
}

static void forget_player(int32_t player_id) {
    int i;
    for (i = 0; i < MAX_TRACKED; ++i) {
        if (g_ids[i] == player_id) {
            g_ids[i] = 0;
            g_names[i][0] = '\0';
            return;
        }
    }
}

static void ASTRIUM_CALL on_player_join(void* user, AstriumEventKind kind, void* event) {
    AstriumPlayerEvent* ev = (AstriumPlayerEvent*) event;
    char msg[192];
    (void) user;
    (void) kind;
    ++g_joins;
    track_player(ev->player_id, ev->name);
    (void) snprintf(msg, sizeof(msg), "[player] join id=%d name=%s",
                    (int) ev->player_id, ev->name);
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
}

static void ASTRIUM_CALL on_player_leave(void* user, AstriumEventKind kind, void* event) {
    AstriumPlayerEvent* ev = (AstriumPlayerEvent*) event;
    char msg[192];
    (void) user;
    (void) kind;
    ++g_leaves;
    (void) snprintf(msg, sizeof(msg), "[player] leave id=%d name=%s",
                    (int) ev->player_id, ev->name);
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
    const int index = tracked_index(ev->player_id);
    if (index >= 0) {
        (void) snprintf(msg, sizeof(msg), "[player] samples id=%d count=%llu z0_crossings=%u",
                        (int) ev->player_id, (unsigned long long) g_samples[index], g_crossings[index]);
        g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
    }
    forget_player(ev->player_id);
}

static void ASTRIUM_CALL on_tick(void* user, AstriumEventKind kind, void* event) {
    const AstriumTickEvent* tick = (const AstriumTickEvent*) event;
    uint32_t count;
    uint32_t i;
    (void) user;
    (void) kind;
    ++g_ticks;
    if (g_ent == NULL) {
        return;
    }
    count = g_ent->player_count(g_host);
    if (count == 0) {
        return;
    }
    for (i = 0; i < count; ++i) {
        AstriumPlayerState player;
        AstriumEntityState slot = {0};
        double sx = 0.0;
        double sy = 0.0;
        double sz = 0.0;
        char msg[320];
        int shadow_ok = 0;
        int state_ok = 0;
        int index;
        if (g_ent->player_at(g_host, i, &player) == 0) {
            ++g_snapshot_errors;
            continue;
        }
        ++g_queries;
        if (player.slot != 0xFFFFFFFFu) {
            state_ok = g_ent->state(g_host, player.slot, &slot);
        }
        if (player.bound != 0) {
            shadow_ok = g_ent->shadow_position(g_host, player.slot, &sx, &sy, &sz);
        }
        index = tracked_index(player.player_id);
        if (index < 0 || !player.has_position || !state_ok || !slot.bound || shadow_ok != 1 ||
            slot.x != player.x || slot.y != player.y || slot.z != player.z || slot.health != player.health ||
            sx != player.x || sy != player.y || sz != player.z) {
            ++g_snapshot_errors;
        }
        if (index >= 0) {
            const int negative_z = player.z < 0.0;
            if (g_samples[index] != 0 && player.has_position && negative_z != g_last_negative_z[index]) {
                ++g_crossings[index];
            }
            g_last_negative_z[index] = negative_z;
            ++g_samples[index];
        }
        if (g_query_only) {
            continue;
        }
        if (shadow_ok == 1) {
            (void) snprintf(msg, sizeof(msg),
                            "[player] sync tick=%llu id=%d name=%s slot=%u pos=(%.2f,%.2f,%.2f) "
                            "health=%.2f bound=1 shadow_get_xyz=(%.2f,%.2f,%.2f) "
                            "shadow_ok=1",
                            (unsigned long long) tick->tick_index, (int) player.player_id,
                            index >= 0 ? g_names[index] : "?", (unsigned) player.slot, player.x,
                            player.y, player.z, player.health, sx, sy, sz);
        } else {
            (void) snprintf(msg, sizeof(msg),
                            "[player] sync tick=%llu id=%d name=%s slot=%u pos=(%.2f,%.2f,%.2f) "
                            "health=%.2f bound=%u shadow_get_xyz=(unavailable) shadow_ok=0",
                            (unsigned long long) tick->tick_index, (int) player.player_id,
                            index >= 0 ? g_names[index] : "?", (unsigned) player.slot, player.x,
                            player.y, player.z, player.health, (unsigned) player.bound);
        }
        g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
    }
}

ASTRIUM_PLUGIN_EXPORT void ASTRIUM_CALL astrium_plugin_set_self(AstriumPlugin* self) {
    (void) self;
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
    info->id          = "player";
    info->name        = "Player Event Native Plugin";
    info->version     = "1.0.0";
    info->api_version = ASTRIUM_ABI_VERSION;

    // v1.2 追加能力（id=3）：实体池 / 在线玩家查询。旧宿主会返回 NULL —— 此时本插件
    // 仍然工作（join/leave 事件不需要能力表），只是不打印 sync 行。
    if (api->query_capability != NULL) {
        const AstriumEntityApi* ent = (const AstriumEntityApi*) api->query_capability(
            g_host, ASTRIUM_CAP_ENTITY_POOL);
        if (ent != NULL && ent->abi_version == ASTRIUM_ABI_VERSION &&
            ent->struct_size >= (uint32_t) sizeof(AstriumEntityApi) &&
            ent->player_count != NULL && ent->player_at != NULL && ent->state != NULL) {
            g_ent = ent;
        }
    }
    if (api->subscribe(NULL, ASTRIUM_EV_PLAYER_JOIN, &on_player_join, NULL) != 0) {
        return -3;
    }
    if (api->subscribe(NULL, ASTRIUM_EV_PLAYER_LEAVE, &on_player_leave, NULL) != 0) {
        return -4;
    }
    if (api->subscribe(NULL, ASTRIUM_EV_TICK, &on_tick, NULL) != 0) {
        return -5;
    }
    return 0;
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_enable(AstriumPlugin* self) {
    char msg[320];
    if (g_api == NULL) {
        return -1;
    }
    (void) self;
#ifdef _WIN32
    char query_only[2];
    g_query_only = GetEnvironmentVariableA("ASTRIUM_PLAYER_PROBE_QUERY_ONLY", query_only, sizeof(query_only)) == 1 &&
                   query_only[0] == '1';
#else
    const char* query_only = getenv("ASTRIUM_PLAYER_PROBE_QUERY_ONLY");
    g_query_only = query_only != NULL && strcmp(query_only, "1") == 0;
#endif
    (void) snprintf(msg, sizeof(msg),
                    "[player] enable entity_api=%s minor=%u struct_size=%u",
                    (g_ent != NULL) ? "yes" : "no",
                    (unsigned) g_api->abi_minor, (unsigned) g_api->struct_size);
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
    g_api->log(g_host, ASTRIUM_LOG_INFO, g_query_only ? "[player] mode=query-only" : "[player] mode=verbose");
    return 0;
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_disable(AstriumPlugin* self) {
    char msg[256];
    if (g_api == NULL) {
        return -1;
    }
    (void) self;
    (void) snprintf(msg, sizeof(msg), "[player] snapshot_errors=%llu",
                    (unsigned long long) g_snapshot_errors);
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
    (void) snprintf(msg, sizeof(msg),
                    "[player] disable joins=%llu leaves=%llu ticks=%llu player_queries=%llu",
                    (unsigned long long) g_joins, (unsigned long long) g_leaves,
                    (unsigned long long) g_ticks, (unsigned long long) g_queries);
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
    return 0;
}
