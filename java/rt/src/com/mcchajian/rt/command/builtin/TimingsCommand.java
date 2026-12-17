package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.command.TickTimings;

/**
 * {@code /timings [report|reset]} —— 真实 tick 墙钟间隔统计报告。
 *
 * <p><b>数据源</b>：{@link TickTimings}（{@code Bootstrap.onTick} 每 tick 入口采样）。
 * 输出 TPS、窗口秒数、平均/p50/p95/max 墙钟 tick 间隔与窗口 tick 范围；同时如实说明
 * 这是墙钟间隔（含 native 世界 tick + Java 回调 + 宿主节拍等待），不是 native-only
 * CPU 直方图，也不是 Bukkit/Paper 的 timings 采样器。
 *
 * <p>权限：{@code bukkit.command.timings}（Bukkit 专属命令；默认 OP）。
 */
public final class TimingsCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "timings";
    }

    @Override
    public String permission() {
        return "bukkit.command.timings";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/timings [report|reset]";
    }

    @Override
    public String description() {
        return "显示真实 tick 墙钟间隔统计（TPS / 平均 / p50 / p95 / max）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args != null && args.length > 1) {
            return CommandSupport.usage(sender, this);
        }
        final String action = (args == null || args.length == 0) ? "report"
                : args[0].toLowerCase(Locale.ROOT);
        if ("reset".equals(action)) {
            TickTimings.reset();
            CommandSupport.send(sender, "Tick timing samples reset.");
            return true;
        }
        if (!"report".equals(action)) {
            return CommandSupport.error(sender, "Unknown timings action: " + args[0]
                    + " (expected report or reset).");
        }
        final TickTimings.Snapshot snap = TickTimings.snapshot();
        if (snap.samples() == 0) {
            CommandSupport.send(sender, "No tick timing samples yet (server has not ticked);"
                    + " run /timings after at least one tick.");
            return true;
        }
        CommandSupport.send(sender, "Timings report (wall-clock tick intervals from"
                + " Bootstrap.onTick)");
        CommandSupport.send(sender, String.format(Locale.ROOT,
                "Ticks: %d in %.3fs window, TPS: %.2f, current tick: %d",
                snap.ticks(), snap.seconds(), snap.tps(), snap.currentTick()));
        CommandSupport.send(sender, String.format(Locale.ROOT,
                "Tick interval ms: avg=%.2f p50=%.2f p95=%.2f max=%.2f (samples=%d, ticks %d..%d)",
                snap.avgMs(), snap.p50Ms(), snap.p95Ms(), snap.maxMs(), snap.samples(),
                snap.fromTick(), snap.toTick()));
        CommandSupport.send(sender, "Source: wall-clock inter-tick interval (includes the native"
                + " world tick, Java onTick/plugins/mod callbacks and host pacing); not a"
                + " native-only CPU histogram and not the Bukkit/Paper timings profiler.");
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length != 1) {
            return List.of();
        }
        return List.of("report", "reset");
    }
}
