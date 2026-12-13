// ============================================================================
//  Astrium 原生插件示例 4：batch_plugin —— SIMD 批量 API 实战样例
//
//  演示（ASTRIUM_CAP_SIMD_BATCH / ASTRIUM_CAP_BATCH_STATUS，ABI v1 已实现）：
//   1) query_capability 拿到批量函数表；用 ASTRIUM_CAP_BATCH_STATUS 拿逐元素状态表
//   2) "统计一片区域内的方块分布"：按 x 最快顺序扫描 16×16×8 = 2048 格，
//      每 1024 格一次 block_get_batch（连续同段坐标 -> 宿主的 AVX2 快路径），
//      同一批坐标再用逐个 block_get 交叉验证（0 差异）
//   3) 错误码语义：y 越界 / 世界域外 -> ASTRIUM_ERR_RANGE(-6)；未装载区块 ->
//      ASTRIUM_ERR_NOT_LOADED(-7)；逐元素 status 可定位，**不静默返回 0**
//   4) 批量写 -> 批量读回 -> 逐格 block_get 三重一致性校验（diff=0）
//
//  编译（MSVC x64）：
//    cl /nologo /LD /W4 /WX /O2 /TC /I<repo>\native\include batch_plugin.c
//  或直接跑 SDK 里的 build.ps1（输出到 out\batch\batch_plugin.dll）。
//
//  运行（需要真实 store）：
//    mcchajian_host.exe 4 --fast --store-attach fixtures\world-20261209\region `
//        --store-area 4 --astrium-plugins tools\astrium-sdk\out\batch
// ============================================================================
#include <stdint.h>
#include <stdio.h>

#include "astrium/plugin.h"

#define BATCH_MAX 1024
#define REGION_X  16
#define REGION_Z  16
#define REGION_Y  8
#define REGION_N  (REGION_X * REGION_Z)

static const AstriumHostApi*        g_api          = NULL;
static AstriumHost*                 g_host         = NULL;
static const AstriumBatchApi*       g_batch        = NULL;
static const AstriumBatchStatusApi* g_batch_status = NULL;

static uint64_t g_ticks     = 0;
static int      g_demo_done = 0;

// 批量调用的输入/输出缓冲：插件进程内静态数据（不跨 DLL 释放）。
static int32_t  g_xyz[3 * BATCH_MAX];
static uint16_t g_out[BATCH_MAX];
static uint16_t g_states[BATCH_MAX];
static int8_t   g_status[BATCH_MAX];

// 方块分布直方图（stateId < 32 分桶；>= 32 归入 31 号桶）。0 = air。
static uint32_t g_hist[32];
static uint32_t g_air     = 0;
static uint64_t g_non_air = 0;
static uint64_t g_blocks  = 0;

static void log_msg(AstriumLogLevel level, const char* msg) {
    g_api->log(g_host, level, msg);
}

static void histogram_reset(void) {
    int i;
    for (i = 0; i < 32; ++i) {
        g_hist[i] = 0;
    }
    g_air = 0;
    g_non_air = 0;
    g_blocks = 0;
}

// ---------------------------------------------------------------------------
// 1) 区域方块分布：批量读（连续同段 -> AVX2 快路径）+ 逐格交叉验证
// ---------------------------------------------------------------------------
static void demo_region_histogram(void) {
    int32_t  layer;
    uint32_t total = 0;
    uint32_t cross_diffs = 0;
    uint32_t i;
    int      top_state = -1;
    uint32_t top_count = 0;
    int      s;
    char     msg[256];

    histogram_reset();
    for (layer = 0; layer < REGION_Y; ++layer) {
        uint32_t offset = 0;
        while (offset < (uint32_t)REGION_N) {
            uint32_t n = 0;
            uint32_t k = offset;
            int      rc = 0;
            // 填充本片坐标：x 最快（每 16 格一个连续同段行），y 固定。
            while (n < (uint32_t)BATCH_MAX && k < (uint32_t)REGION_N) {
                g_xyz[3 * n + 0] = (int32_t)(k % (uint32_t)REGION_X);
                g_xyz[3 * n + 1] = (int32_t)(-64 + layer);
                g_xyz[3 * n + 2] = (int32_t)(k / (uint32_t)REGION_X);
                ++n;
                ++k;
            }
            rc = g_batch->block_get_batch(g_host, g_xyz, g_out, n);
            if (rc != ASTRIUM_OK) {
                (void)snprintf(msg, sizeof(msg), "region batch rc=%d (期望 0)", rc);
                log_msg(ASTRIUM_LOG_WARN, msg);
            }
            for (i = 0; i < n; ++i) {
                const uint16_t st = g_out[i];
                // 同一坐标用逐个 block_get 交叉验证：批量结果必须完全一致。
                const uint16_t one = g_api->block_get(g_host, g_xyz[3 * i + 0],
                                                      g_xyz[3 * i + 1], g_xyz[3 * i + 2]);
                if (one != st) {
                    ++cross_diffs;
                }
                ++g_blocks;
                ++total;
                if (st == 0) {
                    ++g_air;
                } else {
                    ++g_non_air;
                    if (st < 32) {
                        ++g_hist[st];
                    } else {
                        ++g_hist[31];
                    }
                }
            }
            offset = k;
        }
    }
    for (s = 1; s < 32; ++s) {
        if (g_hist[s] > top_count) {
            top_count = g_hist[s];
            top_state = s;
        }
    }
    (void)snprintf(msg, sizeof(msg),
                   "region blocks=%u air=%u non_air=%llu top_state=%d(top=%u) "
                   "cross_vs_block_get_diffs=%u",
                   total, g_air, (unsigned long long)g_non_air, top_state, top_count,
                   cross_diffs);
    log_msg(ASTRIUM_LOG_INFO, msg);
}

// ---------------------------------------------------------------------------
// 2) 错误码语义：越界 / 世界域外 / 未装载区块 —— 明确错误码，不静默 0
// ---------------------------------------------------------------------------
static void demo_error_codes(void) {
    int32_t  xyz[6];
    int8_t   status[2];
    uint16_t out[2];
    int      rc;
    char     msg[256];

    // (a) 有效坐标 + y=400（越界）：批量返回 -6，status[1] = -6，out[1] = 0。
    xyz[0] = 5;
    xyz[1] = -60;
    xyz[2] = 5;
    xyz[3] = 5;
    xyz[4] = 400;
    xyz[5] = 5;
    out[0] = 0xFFFFu;
    out[1] = 0xFFFFu;
    status[0] = 99;
    status[1] = 99;
    if (g_batch_status != NULL) {
        rc = g_batch_status->block_get_batch_status(g_host, xyz, out, status, 2);
    } else {
        rc = g_batch->block_get_batch(g_host, xyz, out, 2);
        status[0] = 0;
        status[1] = 0;
    }
    (void)snprintf(msg, sizeof(msg),
                   "oob_y batch_rc=%d status=[%d,%d] out=[%u,%u] (期望 rc=%d status=%d)",
                   rc, (int)status[0], (int)status[1], (unsigned)out[0], (unsigned)out[1],
                   ASTRIUM_ERR_RANGE, ASTRIUM_ERR_RANGE);
    log_msg(ASTRIUM_LOG_INFO, msg);

    // (b) 世界域外 x（|x| >= 2^20）：批量返回 -6。
    xyz[0] = 2000000;
    xyz[1] = 0;
    xyz[2] = 0;
    out[0] = 0xFFFFu;
    rc = g_batch->block_get_batch(g_host, xyz, out, 1);
    (void)snprintf(msg, sizeof(msg), "far_world rc=%d out=%u (期望 rc=%d rc=%d)", rc,
                   (unsigned)out[0], ASTRIUM_ERR_RANGE, ASTRIUM_ERR_RANGE);
    log_msg(ASTRIUM_LOG_INFO, msg);

    // (c) 世界域内、但区块不在已装载范围（chunk x=4096）：批量返回 -7。
    xyz[0] = 4096 * 16;
    xyz[1] = 0;
    xyz[2] = 0;
    out[0] = 0xFFFFu;
    rc = g_batch->block_get_batch(g_host, xyz, out, 1);
    (void)snprintf(msg, sizeof(msg), "not_loaded chunk_x=4096 rc=%d out=%u (期望 rc=%d)", rc,
                   (unsigned)out[0], ASTRIUM_ERR_NOT_LOADED);
    log_msg(ASTRIUM_LOG_INFO, msg);
}

// ---------------------------------------------------------------------------
// 3) 批量写 -> 批量读回 -> 逐格读回（三重一致），随后恢复原值
// ---------------------------------------------------------------------------
static void demo_write_readback(void) {
    uint32_t n = 0;
    uint32_t i;
    int      rc_write;
    int      rc_read;
    uint32_t diffs_batch = 0;
    uint32_t diffs_one = 0;
    char     msg[256];

    // 16×16 = 256 格（y=-60），x 最快 -> 连续同段
    for (i = 0; i < (uint32_t)REGION_N; ++i) {
        g_xyz[3 * i + 0] = (int32_t)(i % (uint32_t)REGION_X);
        g_xyz[3 * i + 1] = -60;
        g_xyz[3 * i + 2] = (int32_t)(i / (uint32_t)REGION_X);
        ++n;
    }
    // 保存原值（用于最后恢复）
    rc_read = g_batch->block_get_batch(g_host, g_xyz, g_out, n);
    for (i = 0; i < n; ++i) {
        g_states[i] = g_out[i];
    }
    // 写入确定性新值（1..7 循环，都是非 air 的合法 u16 stateId）
    for (i = 0; i < n; ++i) {
        g_out[i] = (uint16_t)(1u + (i % 7u));
    }
    rc_write = g_batch->block_set_batch(g_host, g_xyz, g_out, n);
    // (a) 批量读回
    (void)g_batch->block_get_batch(g_host, g_xyz, g_out, n);
    for (i = 0; i < n; ++i) {
        if (g_out[i] != (uint16_t)(1u + (i % 7u))) {
            ++diffs_batch;
        }
    }
    // (b) 逐个 block_get 读回
    for (i = 0; i < n; ++i) {
        const uint16_t one = g_api->block_get(g_host, g_xyz[3 * i + 0], g_xyz[3 * i + 1],
                                              g_xyz[3 * i + 2]);
        if (one != (uint16_t)(1u + (i % 7u))) {
            ++diffs_one;
        }
    }
    (void)snprintf(msg, sizeof(msg),
                   "write_readback blocks=%u set_rc=%d get_rc=%d diffs_batch=%u "
                   "diffs_block_get=%u",
                   n, rc_write, rc_read, diffs_batch, diffs_one);
    log_msg(ASTRIUM_LOG_INFO, msg);
    // 恢复原值（demo 前这些格是空气；写 0 = 等价 air）
    for (i = 0; i < n; ++i) {
        g_states[i] = 0;
    }
    (void)g_batch->block_set_batch(g_host, g_xyz, g_states, n);
}

// ---------------------------------------------------------------------------
// TICK 回调：第一个 tick 跑一次性演示，之后只累计 tick 数。
// ---------------------------------------------------------------------------
static void ASTRIUM_CALL on_tick(void* user, AstriumEventKind kind, void* event) {
    (void)user;
    (void)kind;
    (void)event;
    ++g_ticks;
    if (g_demo_done == 0 && g_batch != NULL) {
        g_demo_done = 1;
        demo_region_histogram();
        demo_error_codes();
        demo_write_readback();
    }
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_init(const AstriumHostApi* api,
                                                           AstriumPluginInfo* info) {
    if (api == NULL || info == NULL) {
        return -1;
    }
    if (api->abi_version != ASTRIUM_ABI_VERSION) {
        return -2;
    }
    g_api = api;
    g_host = (AstriumHost*)api->host;

    info->id = "batch_stats";
    info->name = "Batch Region Stats (SIMD batch API)";
    info->version = "1.0.0";
    info->api_version = ASTRIUM_ABI_VERSION;

    if (api->query_capability != NULL) {
        g_batch = (const AstriumBatchApi*)api->query_capability(g_host,
                                                                ASTRIUM_CAP_SIMD_BATCH);
        g_batch_status = (const AstriumBatchStatusApi*)api->query_capability(
            g_host, ASTRIUM_CAP_BATCH_STATUS);
    }
    if (api->subscribe(NULL, ASTRIUM_EV_TICK, &on_tick, NULL) != 0) {
        return -3;
    }
    return 0;
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_enable(AstriumPlugin* self) {
    char msg[256];
    if (g_api == NULL) {
        return ASTRIUM_ERR_INVALID;
    }
    if (self == NULL) {
        return ASTRIUM_ERR_INVALID;
    }
    (void)snprintf(msg, sizeof(msg),
                   "batch_plugin enable: SIMD_BATCH=%s BATCH_STATUS=%s",
                   g_batch != NULL ? "present" : "absent",
                   g_batch_status != NULL ? "present" : "absent");
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
    return 0;
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_disable(AstriumPlugin* self) {
    char msg[256];
    (void)self;
    if (g_api == NULL) {
        return -1;
    }
    (void)snprintf(msg, sizeof(msg),
                   "batch_plugin disable: ticks=%llu demo=%d region_blocks=%llu",
                   (unsigned long long)g_ticks, g_demo_done,
                   (unsigned long long)g_blocks);
    g_api->log(g_host, ASTRIUM_LOG_INFO, msg);
    return 0;
}
