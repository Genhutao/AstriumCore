// ============================================================================
//  Astrium 原生插件基准实现。见 bench.h 的测量项说明。
//
//  诚实性约定
//  - 所有 ns/op 都是**本进程实测**（steady_clock + 预热 + 防优化 sink）。
//  - 每个测量点都同时报告"绝对 ns/op"与"相对地板（0 订阅者）的边际成本"：
//    绝对 ns/op 含一次宿主函数调用与循环开销，边际成本才是"每订阅者/每次读取"。
//  - JNI / 影子分发表是外部基线（任务给定 90 ns / 75 ns），只用于算比值，
//    不在本工具里重新测量（需要 Java 侧配合，属于另一条链路的基准）。
//  - 机器负载会带来抖动，因此打印 ops 与总耗时，读者可自行判断。
// ============================================================================
#include "bench.h"

#include <chrono>
#include <cstdint>
#include <cstdio>

#include "batch.h"
#include "host.h"
#include "store.h"

#if defined(_MSC_VER)
#pragma runtime_checks("", off)
#pragma optimize("", on)
#endif

namespace {

constexpr unsigned kDefaultIterations = 2000000u;
constexpr double   kJniBaselineNs     = 90.0; // 外部基线：Java 插件（JNI 往返）
constexpr double   kShadowBaselineNs  = 75.0; // 外部基线：影子类 + 分发表

// 防优化：把结果写进 volatile 全局，避免整段测量被消掉。
volatile std::uint64_t g_sink = 0;

using Clock = std::chrono::steady_clock;

// 返回 ns/op；测量前先跑 warmup 段预热缓存 / 分支预测。
template <typename Fn>
double measure_ns_per_op(unsigned iterations, unsigned warmup, Fn&& body) {
    for (unsigned i = 0; i < warmup; ++i) {
        body();
    }
    const auto begin = Clock::now();
    for (unsigned i = 0; i < iterations; ++i) {
        body();
    }
    const auto end = Clock::now();
    const double total_ns =
        std::chrono::duration_cast<std::chrono::duration<double, std::nano>>(end - begin).count();
    return total_ns / static_cast<double>(iterations);
}

void print_line(const char* label, double ns_per_op, unsigned iterations, const char* note) {
    std::printf("[astrium-bench] %s ns_per_op=%.2f ops=%u total_ns=%.1f %s\n", label,
                ns_per_op, iterations, ns_per_op * static_cast<double>(iterations),
                note != nullptr ? note : "");
    std::fflush(stdout);
}

void print_marginal(const char* label, double marginal_ns, const char* note) {
    std::printf("[astrium-bench] %s marginal=%.2fns %s\n", label, marginal_ns,
                note != nullptr ? note : "");
    std::fflush(stdout);
}

// 派发一个 kind（无订阅者）的地板：宿主函数调用 + 分支检查。
double measure_dispatch_floor(unsigned iterations, unsigned warmup) {
    std::uint64_t sum = 0;
    const double ns = measure_ns_per_op(iterations, warmup, [&] {
        sum += static_cast<std::uint64_t>(
            astrium_host_dispatch(ASTRIUM_EV_PLAYER_LEAVE, nullptr));
    });
    g_sink = sum;
    return ns;
}

// ---------------------------------------------------------------- 批量 API 基准
// 与插件完全同路径：query_capability(ASTRIUM_CAP_SIMD_BATCH) 返回的函数表指针。
// 全部 ns/block 都是本进程实测（steady_clock + 预热 + 防优化 sink），每次打印
// 3 个采样值与其中的最小值（机器负载抖动由读者自行判断）。
namespace {

constexpr unsigned kBatchCount = 1000; // 判据口径：count=1000
constexpr unsigned kCrossCount = 10000; // 判据口径：10000 个随机坐标交叉验证

std::int32_t  g_batch_xyz[3 * kCrossCount];
std::uint16_t g_batch_out[kCrossCount];
std::uint16_t g_batch_states[kCrossCount];
std::int8_t   g_batch_status[kCrossCount];

unsigned g_batch_seed = 0x51ED2026u;

unsigned batch_rnd() {
    g_batch_seed = g_batch_seed * 1664525u + 1013904223u;
    return g_batch_seed >> 8;
}

// 生成坐标：pattern = 0 同区块（同一 cx/cz，y 全段随机）
//             pattern = 1 连续同段扫描（x 最快、16 对齐的行优先 -> AVX2 快路径）
void fill_coords(unsigned count, int pattern, int base_cx, int base_cz) {
    if (pattern == 0) {
        const int bx = base_cx * 16;
        const int bz = base_cz * 16;
        for (unsigned i = 0; i < count; ++i) {
            g_batch_xyz[3u * i + 0u] = bx + static_cast<int>(batch_rnd() & 15u);
            g_batch_xyz[3u * i + 1u] = static_cast<int>(batch_rnd() % 384u) - 64;
            g_batch_xyz[3u * i + 2u] = bz + static_cast<int>(batch_rnd() & 15u);
        }
        return;
    }
    // 连续扫描：x 0..15（每行 16 格，x 从 0 对齐），再 z++，再 y++
    const int bx = base_cx * 16;
    const int bz = base_cz * 16;
    unsigned i = 0;
    int y = -64;
    while (i < count) {
        for (int z = 0; z < 16 && i < count; ++z) {
            for (int x = 0; x < 16 && i < count; ++x) {
                g_batch_xyz[3u * i + 0u] = bx + x;
                g_batch_xyz[3u * i + 1u] = y;
                g_batch_xyz[3u * i + 2u] = bz + z;
                ++i;
            }
        }
        ++y;
        if (y > 319) {
            y = -64;
        }
    }
}

// 一次"批量读"计时：返回 ns/格（batches 次批量的平均）。
template <typename Body>
double time_batches(unsigned batches, unsigned warmup_batches, unsigned count, Body&& body) {
    for (unsigned k = 0; k < warmup_batches; ++k) {
        body();
    }
    const auto begin = Clock::now();
    for (unsigned k = 0; k < batches; ++k) {
        body();
    }
    const auto end = Clock::now();
    const double total_ns =
        std::chrono::duration_cast<std::chrono::duration<double, std::nano>>(end - begin).count();
    return total_ns / (static_cast<double>(batches) * static_cast<double>(count));
}

void print_batch_triple(const char* what, const char* pattern, const char* simd,
                        const double samples[3], unsigned batches, unsigned count) {
    double best = samples[0];
    for (int i = 1; i < 3; ++i) {
        if (samples[i] < best) {
            best = samples[i];
        }
    }
    std::printf("[astrium-bench] batch %s pattern=%s simd=%s ns_per_block=%.3f "
                "(samples=%.3f/%.3f/%.3f) count=%u batches=%u\n",
                what, pattern, simd, best, samples[0], samples[1], samples[2], count, batches);
    std::fflush(stdout);
}

// 批量 API 全量基准 + 正确性交叉验证。返回 0 = 全部断言通过。
int run_batch_bench(unsigned iterations) {
    const AstriumBatchApi* batch = astrium_host_batch_api();
    const AstriumBatchStatusApi* batch_status = astrium_host_batch_status_api();
    AstriumHost* const host = astrium_host_handle();
    mc_chunk_store* const store = astrium_host_store();
    int failures = 0;

    const int detected = astrium_batch_simd_detected();
    const int level_auto = astrium_batch_simd_level();
    const int level_restore = level_auto; // 环境变量强制 scalar 时这里就是 0
    std::printf("[astrium-bench] batch simd detected=%d enabled=%s level=%d "
                "(检测：Windows IsProcessorFeaturePresent(PF_AVX2=40) / GCC __builtin_cpu_supports；"
                "不支持则标量回退)\n",
                detected, astrium_batch_simd_name(level_auto), level_auto);
    std::fflush(stdout);

    if (batch == nullptr || batch_status == nullptr) {
        std::printf("[astrium-bench] batch skipped: 能力表不可用\n");
        std::fflush(stdout);
        return 1;
    }
    if (store == nullptr) {
        std::printf("[astrium-bench] batch skipped: 需要 --store-load 提供 store\n");
        std::fflush(stdout);
        return 0;
    }
    int cx0 = 0;
    int cz0 = 0;
    int cx1 = 0;
    int cz1 = 0;
    if (mc_store_chunk_bounds(store, &cx0, &cz0, &cx1, &cz1) == 0) {
        std::printf("[astrium-bench] batch skipped: store 未装载\n");
        std::fflush(stdout);
        return 0;
    }
    const unsigned batches = iterations / 4000u + 64u;
    const unsigned warmup = batches / 8u + 8u;

    // ---------------- 1) 正确性：10000 个随机坐标 batch_get vs 逐个 block_get ----
    {
        const int bx = cx0;
        const int bz = cz0;
        const int wx = cx1 - cx0;
        const int wz = cz1 - cz0;
        for (unsigned i = 0; i < kCrossCount; ++i) {
            const int cx = bx + static_cast<int>(batch_rnd() % static_cast<unsigned>(wx));
            const int cz = bz + static_cast<int>(batch_rnd() % static_cast<unsigned>(wz));
            g_batch_xyz[3u * i + 0u] = cx * 16 + static_cast<int>(batch_rnd() & 15u);
            g_batch_xyz[3u * i + 1u] = static_cast<int>(batch_rnd() % 384u) - 64;
            g_batch_xyz[3u * i + 2u] = cz * 16 + static_cast<int>(batch_rnd() & 15u);
        }
        const int rc = batch->block_get_batch(host, g_batch_xyz, g_batch_out, kCrossCount);
        unsigned diffs = 0;
        for (unsigned i = 0; i < kCrossCount; ++i) {
            const uint16_t expect = astrium_host_bench_block_get(
                g_batch_xyz[3u * i + 0u], g_batch_xyz[3u * i + 1u], g_batch_xyz[3u * i + 2u]);
            if (g_batch_out[i] != expect) {
                ++diffs;
            }
        }
        // 逐元素状态：全部应为 0（聚合 rc 也应为 0）
        const int rc2 = batch_status->block_get_batch_status(host, g_batch_xyz, g_batch_out,
                                                             g_batch_status, kCrossCount);
        unsigned status_bad = 0;
        for (unsigned i = 0; i < kCrossCount; ++i) {
            if (g_batch_status[i] != 0) {
                ++status_bad;
            }
        }
        std::printf("[astrium-bench] batch crosscheck coords=%u batch_vs_block_get_diffs=%u "
                    "rc=%d status_rc=%d status_nonzero=%u\n",
                    kCrossCount, diffs, rc, rc2, status_bad);
        std::fflush(stdout);
        if (diffs != 0 || rc != ASTRIUM_OK || rc2 != ASTRIUM_OK || status_bad != 0) {
            ++failures;
        }
    }

    // ---------------- 2) 错误码：越界 / 未装载 / 逐元素状态 ---------------------
    {
        const std::int32_t oob_xyz[3] = {0, 320, 0};            // y 越界 -> RANGE
        const std::int32_t far_xyz[3] = {4000000, 0, 0};        // x 超世界域 -> RANGE
        const int not_loaded_cx = cx1 + 1;                      // 已装载矩形外 -> NOT_LOADED
        const std::int32_t nl_xyz[3] = {not_loaded_cx * 16, 0, 0};

        uint16_t out1 = 0xFFFF;
        int8_t st1 = 99;
        const int rc_y = batch->block_get_batch(host, oob_xyz, &out1, 1);
        const int rc_y_st = batch_status->block_get_batch_status(host, oob_xyz, &out1, &st1, 1);
        uint16_t out2 = 0xFFFF;
        int8_t st2 = 99;
        const int rc_far = batch->block_get_batch(host, far_xyz, &out2, 1);
        const int rc_far_st = batch_status->block_get_batch_status(host, far_xyz, &out2, &st2, 1);
        uint16_t out3 = 0xFFFF;
        int8_t st3 = 99;
        const int rc_nl = batch->block_get_batch(host, nl_xyz, &out3, 1);
        const int rc_nl_st = batch_status->block_get_batch_status(host, nl_xyz, &out3, &st3, 1);

        const bool ok = (rc_y == ASTRIUM_ERR_RANGE) && (rc_y_st == ASTRIUM_ERR_RANGE) &&
                        (st1 == static_cast<int8_t>(ASTRIUM_ERR_RANGE)) && (out1 == 0) &&
                        (rc_far == ASTRIUM_ERR_RANGE) && (rc_far_st == ASTRIUM_ERR_RANGE) &&
                        (st2 == static_cast<int8_t>(ASTRIUM_ERR_RANGE)) && (out2 == 0) &&
                        (rc_nl == ASTRIUM_ERR_NOT_LOADED) &&
                        (rc_nl_st == ASTRIUM_ERR_NOT_LOADED) &&
                        (st3 == static_cast<int8_t>(ASTRIUM_ERR_NOT_LOADED)) && (out3 == 0);
        std::printf("[astrium-bench] batch errors oob_y rc=%d status=%d out=%u | far_world rc=%d "
                    "status=%d | not_loaded cx=%d rc=%d status=%d out=%u | ok=%d\n",
                    rc_y, static_cast<int>(st1), static_cast<unsigned>(out1), rc_far,
                    static_cast<int>(st2), not_loaded_cx, rc_nl, static_cast<int>(st3),
                    static_cast<unsigned>(out3), ok ? 1 : 0);
        std::fflush(stdout);
        if (!ok) {
            ++failures;
        }
    }

    // ---------------- 3) 读性能：count=1000（AVX2 与强制标量各测） --------------
    {
        const int base_cx = cx0;
        const int base_cz = cz0;

        for (int pattern = 0; pattern < 2; ++pattern) {
            fill_coords(kBatchCount, pattern, base_cx, base_cz);
            const char* const pat_name = (pattern == 0) ? "random-same-chunk" : "contiguous-16run";
            for (int forced = 0; forced < 2; ++forced) {
                // forced=0：本进程启动时决定的级别（尊重 ASTRIUM_BATCH_SIMD）；forced=1：强制标量
                astrium_batch_set_simd_override(forced == 0 ? level_restore : 0);
                const int now_level = astrium_batch_simd_level();
                double samples[3] = {0.0, 0.0, 0.0};
                for (int t = 0; t < 3; ++t) {
                    std::uint64_t sum = 0;
                    samples[t] = time_batches(batches, warmup, kBatchCount, [&] {
                        sum += static_cast<std::uint64_t>(batch->block_get_batch(
                            host, g_batch_xyz, g_batch_out, kBatchCount));
                        sum += g_batch_out[batches & 1023u];
                    });
                    g_sink = sum;
                }
                print_batch_triple("get", pat_name, astrium_batch_simd_name(now_level), samples,
                                   batches, kBatchCount);
            }
        }
        astrium_batch_set_simd_override(level_restore);
    }

    // ---------------- 4) 写性能 + 批量写后逐格读回一致性 -------------------------
    {
        fill_coords(kBatchCount, 0, cx0, cz0);
        for (unsigned i = 0; i < kBatchCount; ++i) {
            g_batch_states[i] = static_cast<uint16_t>(1u + (batch_rnd() % 7u));
        }
        // 直写快路径（默认）
        astrium_batch_set_mode_override(0);
        double samples[3] = {0.0, 0.0, 0.0};
        for (int t = 0; t < 3; ++t) {
            std::uint64_t sum = 0;
            samples[t] = time_batches(batches, warmup, kBatchCount, [&] {
                sum += static_cast<std::uint64_t>(
                    batch->block_set_batch(host, g_batch_xyz, g_batch_states, kBatchCount));
            });
            g_sink = sum;
        }
        print_batch_triple("set", "random-same-chunk", "direct", samples, batches, kBatchCount);

        // 写后逐格读回：batch_get 与 block_get 都必须等于写入值
        const int rc_set = batch->block_set_batch(host, g_batch_xyz, g_batch_states, kBatchCount);
        const int rc_get = batch->block_get_batch(host, g_batch_xyz, g_batch_out, kBatchCount);
        unsigned diffs = 0;
        for (unsigned i = 0; i < kBatchCount; ++i) {
            const uint16_t expect = astrium_host_bench_block_get(
                g_batch_xyz[3u * i + 0u], g_batch_xyz[3u * i + 1u], g_batch_xyz[3u * i + 2u]);
            if (g_batch_out[i] != expect || expect != g_batch_states[i]) {
                ++diffs;
            }
        }
        std::printf("[astrium-bench] batch set readback coords=%u set_rc=%d get_rc=%d diffs=%u "
                    "(batch_get == block_get == 写入值)\n",
                    kBatchCount, rc_set, rc_get, diffs);
        std::fflush(stdout);
        if (diffs != 0 || rc_set != ASTRIUM_OK || rc_get != ASTRIUM_OK) {
            ++failures;
        }

        // commit 模式（与 block_set 相同的事件语义路径）性能对照
        astrium_batch_set_mode_override(1);
        for (int t = 0; t < 3; ++t) {
            std::uint64_t sum = 0;
            samples[t] = time_batches(batches / 4u, warmup / 4u + 2u, kBatchCount, [&] {
                sum += static_cast<std::uint64_t>(
                    batch->block_set_batch(host, g_batch_xyz, g_batch_states, kBatchCount));
            });
            g_sink = sum;
        }
        print_batch_triple("set", "random-same-chunk", "commit(events)", samples, batches / 4u,
                           kBatchCount);
        astrium_batch_set_mode_override(0);
        std::printf("[astrium-bench] batch set mode=direct (默认，读己之写；不产生 EV_BLOCK2) / "
                    "mode=commit (事件语义，走覆盖层 + 单次 commit)\n");
        std::fflush(stdout);
    }

    return failures;
}

} // namespace

} // namespace

extern "C" int astrium_bench_run(unsigned iterations) {
    if (astrium_host_plugins_dir()[0] == '\0') {
        std::fprintf(stderr, "[astrium-bench] 加载器未初始化（先 --astrium-plugins <dir>）\n");
        return -1;
    }
    if (iterations == 0) {
        iterations = kDefaultIterations;
    }
    const unsigned warmup = iterations / 10u + 1024u;

    std::printf("[astrium-bench] iterations=%u warmup=%u\n", iterations, warmup);
    std::fflush(stdout);

    // ---------------- 1) 派发地板：该 kind 无订阅者 ----------------
    const double floor_ns = measure_dispatch_floor(iterations, warmup);
    print_line("dispatch subs=0", floor_ns, iterations, "(空桶地板：一次宿主调用+分支)");

    // ---------------- 2) 合成订阅者 1 / 8（宿主内联回调） ----------------
    double marginal_one = 0.0;
    double marginal_eight = 0.0;
    {
        const int sub_counts[2] = {1, 8};
        for (int index = 0; index < 2; ++index) {
            const int subs = sub_counts[index];
            const int added = astrium_host_bench_add_synthetic(ASTRIUM_EV_PLAYER_LEAVE, subs);
            if (added != subs) {
                std::fprintf(stderr, "[astrium-bench] 合成订阅者添加失败 added=%d\n", added);
                astrium_host_bench_clear_synthetic();
                return -2;
            }
            std::uint64_t sum = 0;
            const double ns = measure_ns_per_op(iterations, warmup, [&] {
                sum += static_cast<std::uint64_t>(
                    astrium_host_dispatch(ASTRIUM_EV_PLAYER_LEAVE, nullptr));
            });
            g_sink = sum;
            astrium_host_bench_clear_synthetic();
            char label[64];
            std::snprintf(label, sizeof(label), "dispatch subs=%d synthetic", added);
            print_line(label, ns, iterations, "(宿主内联回调)");
            if (subs == 8) {
                marginal_eight = (ns - floor_ns) / 7.0; // 第 2..8 个订阅者的边际成本
            } else {
                marginal_one = ns - floor_ns;
            }
        }
    }
    {
        char note[160];
        std::snprintf(note, sizeof(note),
                      "(每订阅者边际成本；1sub=%.2fns/sub, 8sub=%.2fns/sub)", marginal_one,
                      marginal_eight);
        print_marginal("dispatch marginal", marginal_eight, note);
    }

    // ---------------- 3) 真实 DLL 插件订阅者（跨模块直接 C 调用） ----------------
    double dll_ns = 0.0;
    const std::size_t dll_subs = astrium_host_subscriber_count(ASTRIUM_EV_TICK);
    if (dll_subs > 0) {
        AstriumTickEvent tick{};
        std::uint64_t sum = 0;
        dll_ns = measure_ns_per_op(iterations, warmup, [&] {
            sum += static_cast<std::uint64_t>(astrium_host_dispatch(ASTRIUM_EV_TICK, &tick));
        });
        g_sink = sum;
        char label[64];
        std::snprintf(label, sizeof(label), "dispatch subs=%zu dll", dll_subs);
        print_line(label, dll_ns, iterations, "(真实 bench_plugin.dll 回调，跨模块)");
        char note[128];
        std::snprintf(note, sizeof(note), "(跨模块边际 %.2fns/call)", dll_ns - floor_ns);
        print_marginal("dispatch dll marginal", dll_ns - floor_ns, note);
    } else {
        std::fprintf(stderr,
                     "[astrium-bench] 提示：未加载订阅 EV_TICK 的 DLL 插件，跳过跨模块测量\n");
    }

    // ---------------- 4) block_get（经宿主 API 表，与插件同路径） ----------------
    {
        // 预生成 4096 个伪随机坐标（混合命中/未命中），循环里只做索引推进，
        // 避免把 LCG 的乘法成本算进 block_get 的 ns/op。
        constexpr unsigned kCoordCount = 4096;
        static std::int32_t coords[kCoordCount][3];
        std::uint32_t lcg = 0x1234ABCDu;
        for (unsigned i = 0; i < kCoordCount; ++i) {
            lcg = lcg * 1664525u + 1013904223u;
            coords[i][0] = static_cast<std::int32_t>((lcg >> 8) & 63u);
            lcg = lcg * 1664525u + 1013904223u;
            coords[i][2] = static_cast<std::int32_t>((lcg >> 8) & 63u);
            lcg = lcg * 1664525u + 1013904223u;
            coords[i][1] = static_cast<std::int32_t>((lcg >> 8) & 127u) - 64;
        }
        unsigned cursor = 0;
        std::uint64_t sum = 0;
        const double ns = measure_ns_per_op(iterations, warmup, [&] {
            const std::int32_t* const c = coords[cursor & (kCoordCount - 1)];
            ++cursor;
            sum += static_cast<std::uint64_t>(astrium_host_bench_block_get(c[0], c[1], c[2]));
        });
        g_sink = sum;
        print_line("block_get", ns, iterations,
                   "(API 表指针 -> mc_store_get，混合命中/未命中)");
    }

    // ---------------- 5) 批量 API（ASTRIUM_CAP_SIMD_BATCH）：正确性 + 基准 -------
    const int batch_failures = run_batch_bench(iterations);

    // ---------------- 6) 与外部基线对比 ----------------
    {
        const double per_sub = marginal_eight;
        std::printf(
            "[astrium-bench] vs jni=%.2fns speedup=%.1fx | shadow=%.2fns speedup=%.1fx "
            "(per-subscriber native=%.2fns, dll_call=%.2fns; 外部基线来自任务给定)\n",
            kJniBaselineNs, kJniBaselineNs / per_sub, kShadowBaselineNs, kShadowBaselineNs / per_sub,
            per_sub, (dll_ns > 0.0) ? (dll_ns - floor_ns) : 0.0);
        std::fflush(stdout);
    }

    return batch_failures == 0 ? 0 : 3; // 3 = 批量 API 自检失败
}
