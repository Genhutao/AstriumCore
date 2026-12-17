package com.mcchajian.rt.command;

import java.util.Arrays;
import java.util.Locale;

/**
 * 墙钟 tick 间隔采样器：{@code Bootstrap.onTick} 每 tick 入口记录一次时间戳，
 * 供 {@code /timings}、{@code /perf} 给出基于真实 tick 的统计（不伪造 20.0）。
 *
 * <p><b>测的是什么（诚实声明）</b>：相邻两次 {@code onTick} 入口的墙钟间隔。它包含
 * 上一 tick 的 native 世界 tick（{@code mc_bridge_begin_tick}）、Java {@code onTick}
 * 及插件/模组回调、以及宿主节拍等待（健康时约 50ms）。它不是"纯 native CPU 直方图"，
 * 也不是 {@code McServer.getTickTimes}（未实现）；命令自身耗时同样会被计入窗口。
 *
 * <p><b>生命周期</b>：环形缓冲容量 {@value #CAPACITY} 个间隔（20 TPS 下约 120 秒），
 * 满了覆盖最旧样本；{@link #reset()} 清空（{@code /perf start} 与 {@code /timings reset} 用）。
 */
public final class TickTimings {

    /** 环形缓冲容量（间隔数；20 TPS 下约 120 秒）。 */
    public static final int CAPACITY = 2400;

    private static final long[] INTERVAL_NANOS = new long[CAPACITY];
    private static final long[] PREV_TICKS = new long[CAPACITY];
    private static final long[] SAMPLE_TICKS = new long[CAPACITY];
    private static int count;
    private static int next;
    private static long lastTick = Long.MIN_VALUE;
    private static long lastNanos;
    private static long currentTick;

    private TickTimings() {
    }

    /** 一个 tick 窗口的统计快照（全部来自真实记录；空窗口 samples=0）。 */
    public record Snapshot(int samples, long ticks, double seconds, double tps, double avgMs,
                           double p50Ms, double p95Ms, double maxMs, long fromTick, long toTick,
                           long currentTick) {
        /** 单行摘要（日志/回复用）。 */
        public String summary() {
            return String.format(Locale.ROOT,
                    "samples=%d ticks=%d window=%.2fs TPS=%.2f interval_ms[avg=%.2f p50=%.2f"
                            + " p95=%.2f max=%.2f] ticks=%d..%d current=%d",
                    samples, ticks, seconds, tps, avgMs, p50Ms, p95Ms, maxMs, fromTick, toTick,
                    currentTick);
        }
    }

    /** {@code Bootstrap.onTick} 入口调用：记录本 tick 的墙钟时间。 */
    public static void onTick(final long tick) {
        record(tick, System.nanoTime());
    }

    /**
     * 记录一次 tick 入口（{@code nanos} 为单调时钟，单位纳秒）。
     *
     * <p>只有 {@code tick} 严格递增且 {@code nanos} 严格递增时才产生一个间隔样本；
     * 首个样本只建立基线。
     */
    public static synchronized void record(final long tick, final long nanos) {
        currentTick = tick;
        if (lastTick != Long.MIN_VALUE && tick > lastTick && nanos > lastNanos) {
            INTERVAL_NANOS[next] = nanos - lastNanos;
            PREV_TICKS[next] = lastTick;
            SAMPLE_TICKS[next] = tick;
            next = (next + 1) % CAPACITY;
            if (count < CAPACITY) {
                count++;
            }
        }
        lastTick = tick;
        lastNanos = nanos;
    }

    /** 最近一次记录的 tick 号（尚无记录返回 0）。 */
    public static synchronized long currentTick() {
        return currentTick;
    }

    /** 清空全部样本（不改变当前 tick 号基线）。 */
    public static synchronized void reset() {
        count = 0;
        next = 0;
        lastTick = Long.MIN_VALUE;
        lastNanos = 0L;
    }

    /** 当前窗口快照（不修改样本）。 */
    public static synchronized Snapshot snapshot() {
        final long current = currentTick;
        final int n = count;
        if (n == 0) {
            return new Snapshot(0, 0L, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0L, 0L, current);
        }
        final int start = (next - n + CAPACITY) % CAPACITY;
        final long[] intervals = new long[n];
        long totalNanos = 0L;
        final long fromTick = PREV_TICKS[start];
        long toTick = SAMPLE_TICKS[start];
        for (int i = 0; i < n; i++) {
            final int idx = (start + i) % CAPACITY;
            intervals[i] = INTERVAL_NANOS[idx];
            totalNanos += intervals[i];
            toTick = SAMPLE_TICKS[idx];
        }
        final long totalTicks = toTick - fromTick > 0 ? toTick - fromTick : n;
        final double seconds = totalNanos / 1_000_000_000.0d;
        final double tps = seconds > 0.0d ? (totalTicks / seconds) : 0.0d;
        final double avgMs = n > 0 ? (totalNanos / 1_000_000.0d) / n : 0.0d;
        Arrays.sort(intervals);
        final double p50Ms = intervals[(int) Math.floor((n - 1) * 0.50d)] / 1_000_000.0d;
        final int p95Index = Math.min(n - 1, Math.max(0, (int) Math.ceil(0.95d * n) - 1));
        final double p95Ms = intervals[p95Index] / 1_000_000.0d;
        final double maxMs = intervals[n - 1] / 1_000_000.0d;
        return new Snapshot(n, totalTicks, seconds, tps, avgMs, p50Ms, p95Ms, maxMs,
                fromTick, toTick, current);
    }
}
