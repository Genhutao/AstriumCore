package com.mcchajian.rt.command.builtin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.command.JfrRecordings;
import com.mcchajian.rt.command.TickTimings;

/**
 * {@code /perf start|stop|status} —— 真实性能采样会话：JFR 录制 + tick 墙钟间隔统计。
 *
 * <p><b>start</b>：启动 JFR 录制（内部名 {@code perf-<stamp>}）并清空 {@link TickTimings} 窗口；
 * <b>stop</b>：停止 JFR 并落盘 {@code debug/perf-<stamp>.jfr}，同时把真实 tick 统计
 * （TPS、平均/p50/p95/max 墙钟 tick 间隔、窗口 tick 范围）写成
 * {@code debug/perf-<stamp>.txt}。报告会如实写明数据来源（{@code Bootstrap.onTick}
 * 墙钟间隔，包含 native 世界 tick + Java 回调 + 宿主节拍等待；不是 native-only CPU 直方图）。
 *
 * <p>权限：{@code minecraft.command.perf}（默认 OP）。
 */
public final class PerfCommand implements BuiltinCommand {

    private static final Object LOCK = new Object();
    private static final DateTimeFormatter STAMP = DateTimeFormatter
            .ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT).withZone(ZoneId.systemDefault());

    private static boolean active;
    private static String sessionStamp;
    private static String jfrName;

    @Override
    public String name() {
        return "perf";
    }

    @Override
    public String permission() {
        return "minecraft.command.perf";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/perf <start|stop|status>";
    }

    @Override
    public String description() {
        return "性能采样：JFR 录制 + 真实 tick 间隔统计，输出到 debug/perf-*";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length != 1) {
            return CommandSupport.usage(sender, this);
        }
        final String action = args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "start":
                return start(sender);
            case "stop":
                return stop(sender);
            case "status":
                return status(sender);
            default:
                return CommandSupport.error(sender, "Unknown perf action: " + args[0]
                        + " (expected start, stop, or status).");
        }
    }

    private static boolean start(final CommandSender sender) {
        synchronized (LOCK) {
            if (active) {
                return CommandSupport.error(sender, "Profiling is already running (session "
                        + sessionStamp + "); run /perf stop first.");
            }
            final String stamp = STAMP.format(Instant.now());
            final String name = "perf-" + stamp;
            try {
                JfrRecordings.start(name, null);
            } catch (IOException | RuntimeException | LinkageError ex) {
                return CommandSupport.error(sender,
                        "Failed to start profiling (JFR): " + describe(ex));
            }
            TickTimings.reset();
            sessionStamp = stamp;
            jfrName = name;
            active = true;
            CommandSupport.send(sender, "Profiling started (session " + stamp
                    + "): JFR recording + tick timing sampler; run /perf stop to write"
                    + " debug/perf-" + stamp + ".jfr/.txt");
            return true;
        }
    }

    private static boolean stop(final CommandSender sender) {
        synchronized (LOCK) {
            if (!active) {
                return CommandSupport.error(sender, "No profiling session is running.");
            }
            final String stamp = sessionStamp;
            final String name = jfrName;
            final TickTimings.Snapshot snapshot = TickTimings.snapshot();
            active = false;
            sessionStamp = null;
            jfrName = null;

            final Path jfrFile = JfrRecordings.resolveFile("perf-" + stamp + ".jfr");
            long jfrBytes = -1L;
            String jfrError = null;
            try {
                final JfrRecordings.Written written = JfrRecordings.stop(name,
                        jfrFile.getFileName().toString());
                jfrBytes = written.bytes();
            } catch (IOException | RuntimeException | LinkageError ex) {
                jfrError = describe(ex);
            }
            final Path reportFile = JfrRecordings.resolveFile("perf-" + stamp + ".txt");
            final String report = buildReport(stamp, snapshot, jfrFile, jfrBytes, jfrError);
            try {
                final Path parent = reportFile.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(reportFile, report, StandardCharsets.UTF_8);
            } catch (IOException | RuntimeException ex) {
                return CommandSupport.error(sender, "Profiling stopped (session " + stamp
                        + ") but writing the report failed: " + describe(ex));
            }
            final String tickPart = snapshot.samples() > 0
                    ? String.format(Locale.ROOT, "%d ticks, TPS %.2f, avg %.2f ms/tick",
                            snapshot.ticks(), snapshot.tps(), snapshot.avgMs())
                    : "no tick samples recorded (session shorter than one tick)";
            CommandSupport.send(sender, "Profiling stopped (session " + stamp + "): " + tickPart
                    + "; wrote " + reportFile.toAbsolutePath()
                    + (jfrError == null
                            ? " and " + jfrFile.toAbsolutePath() + " (" + jfrBytes + " bytes)"
                            : " (JFR save failed: " + jfrError + ")"));
            return true;
        }
    }

    private static boolean status(final CommandSender sender) {
        synchronized (LOCK) {
            if (active) {
                CommandSupport.send(sender, "Profiling is running (session " + sessionStamp
                        + ", JFR recording " + jfrName + ").");
            } else {
                CommandSupport.send(sender, "Profiling is not running.");
            }
            return true;
        }
    }

    /** 真实报告文本：只用采样得到的数值；样本为空时明确说明，不编造数字。 */
    private static String buildReport(final String stamp, final TickTimings.Snapshot snap,
                                      final Path jfrFile, final long jfrBytes,
                                      final String jfrError) {
        final StringBuilder out = new StringBuilder(512);
        out.append("AstriumCore perf report\n");
        out.append("session: ").append(stamp).append('\n');
        if (snap.samples() > 0) {
            out.append(String.format(Locale.ROOT, "window: %d ticks, %.3f s, TPS %.2f%n",
                    snap.ticks(), snap.seconds(), snap.tps()));
            out.append(String.format(Locale.ROOT,
                    "tick wall-clock interval ms: avg=%.2f p50=%.2f p95=%.2f max=%.2f"
                            + " (samples=%d)%n",
                    snap.avgMs(), snap.p50Ms(), snap.p95Ms(), snap.maxMs(), snap.samples()));
            out.append("window ticks: from ").append(snap.fromTick()).append(" to ")
                    .append(snap.toTick()).append(" (current tick ").append(snap.currentTick())
                    .append(")\n");
        } else {
            out.append("window: no tick interval samples were recorded during this session"
                    + " (session shorter than one tick or server not ticking)\n");
        }
        out.append("data source: Bootstrap.onTick wall-clock inter-tick interval (includes the"
                + " native world tick, Java onTick/plugins/mod callbacks and host pacing);"
                + " this is not a native-only CPU histogram and McServer.getTickTimes is not"
                + " implemented.\n");
        out.append("jfr: ").append(jfrFile.toAbsolutePath());
        if (jfrError != null) {
            out.append(" (save failed: ").append(jfrError).append(')');
        } else {
            out.append(" (").append(jfrBytes).append(" bytes)");
        }
        out.append('\n');
        return out.toString();
    }

    private static String describe(final Throwable t) {
        if (t == null) {
            return "unknown error";
        }
        final String message = t.getMessage();
        return t.getClass().getSimpleName() + (message == null || message.isEmpty()
                ? "" : ": " + message);
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length != 1) {
            return List.of();
        }
        return List.of("start", "stop", "status");
    }
}
