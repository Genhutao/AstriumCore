package com.mcchajian.rt.command;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * {@code /debug start|stop} 的真实 tick 分析器（原版 {@code MinecraftServer.TimeProfiler} 对应物）。
 *
 * <p>激活期间由 {@code Bootstrap.onTick(tick)} 逐 tick 采样墙钟间隔（相邻两次 onTick 的
 * {@code System.nanoTime()} 差）；停止时计算真实 seconds/ticks/TPS，并把逐 tick 采样写入
 * {@code debug/profile-results-<时间戳>.txt}（含 started/ended tick、seconds/ticks/tps 与每 tick 毫秒数；
 * 路径与 JFR 共用 {@link JfrRecordings#debugDir()}，可用 {@code mcchajian.debug.dir} 覆盖）。
 *
 * <p>语义对齐：`/debug start` 已运行 → 拒绝；`/debug stop` 未运行 → 拒绝；停止回复
 * {@code Stopped tick profiling after %.2f second(s) and %d tick(s) (%.2f tick(s) per second)}
 * （原版 en_us）。`/debug function <name>` 的命令级 trace 未实现（见 {@code DebugCommand}）。
 * 不伪造采样：未收到任何 tick 时 ticks=0、TPS=0.00。
 */
public final class DebugProfiler {

    /** 一次分析的汇总结果。 */
    public static final class Result {
        public final double seconds;
        public final int ticks;
        public final double tps;
        public final Path file;
        public final long firstTick;
        public final long lastTick;

        Result(final double seconds, final int ticks, final double tps, final Path file,
               final long firstTick, final long lastTick) {
            this.seconds = seconds;
            this.ticks = ticks;
            this.tps = tps;
            this.file = file;
            this.firstTick = firstTick;
            this.lastTick = lastTick;
        }
    }

    private static final List<long[]> SAMPLES = new ArrayList<long[]>(); // {tick, intervalNanos}
    private static boolean running;
    private static long startNanos;
    private static long lastSampleNanos;
    private static long firstTick = -1L;
    private static long lastTick = -1L;

    private DebugProfiler() {
    }

    /** 开始分析；已在运行返回 false（不重置已有采样）。 */
    public static synchronized boolean start() {
        if (running) {
            return false;
        }
        running = true;
        startNanos = System.nanoTime();
        lastSampleNanos = startNanos;
        firstTick = -1L;
        lastTick = -1L;
        SAMPLES.clear();
        return true;
    }

    public static synchronized boolean isRunning() {
        return running;
    }

    /** 宿主 tick 回调：激活期间记录一帧（tick 号 + 与上一帧的墙钟间隔）。 */
    public static synchronized void onTick(final long tick) {
        if (!running) {
            return;
        }
        final long now = System.nanoTime();
        if (firstTick < 0L) {
            firstTick = tick;
        }
        lastTick = tick;
        SAMPLES.add(new long[] {tick, Math.max(0L, now - lastSampleNanos)});
        lastSampleNanos = now;
    }

    /**
     * 停止分析并写入真实结果文件。
     *
     * @return 结果；未在运行返回 null
     */
    public static synchronized Result stop() {
        if (!running) {
            return null;
        }
        running = false;
        final long endNanos = System.nanoTime();
        final double seconds = Math.max(0.0d, (endNanos - startNanos) / 1_000_000_000.0d);
        final int ticks = SAMPLES.size();
        final double tps = seconds > 0.0d ? ticks / seconds : 0.0d;
        final Path file = writeReport(seconds, ticks, tps);
        return new Result(seconds, ticks, tps, file, firstTick, lastTick);
    }

    private static Path writeReport(final double seconds, final int ticks, final double tps) {
        final Path dir = JfrRecordings.debugDir();
        final String stamp = LocalDateTime.now().format(
                DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"));
        final Path file = dir.resolve("profile-results-" + stamp + ".txt");
        final StringBuilder sb = new StringBuilder(256 + SAMPLES.size() * 32);
        sb.append("AstriumCore tick profile results (wall-clock between Bootstrap.onTick calls)\n");
        sb.append("started_tick=").append(firstTick).append(" ended_tick=").append(lastTick)
                .append('\n');
        sb.append("seconds=").append(String.format(Locale.ROOT, "%.3f", seconds))
                .append(" ticks=").append(ticks)
                .append(" tps=").append(String.format(Locale.ROOT, "%.2f", tps)).append('\n');
        sb.append("# tick interval_ms\n");
        for (final long[] sample : SAMPLES) {
            sb.append(sample[0]).append(' ')
                    .append(String.format(Locale.ROOT, "%.3f", sample[1] / 1_000_000.0d))
                    .append('\n');
        }
        try {
            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
            System.out.println("[debug] tick profile results saved to " + file);
            return file;
        } catch (final IOException ex) {
            System.out.println("[debug] failed to write tick profile results to " + file + ": "
                    + ex);
            return null;
        }
    }

    /** 关闭路径：若仍在运行则停止并落盘，然后清空状态。 */
    public static synchronized void shutdown() {
        if (running) {
            stop();
        }
        reset();
    }

    /** 清空状态（自测/关闭用）。 */
    public static synchronized void reset() {
        running = false;
        SAMPLES.clear();
        firstTick = -1L;
        lastTick = -1L;
    }
}
