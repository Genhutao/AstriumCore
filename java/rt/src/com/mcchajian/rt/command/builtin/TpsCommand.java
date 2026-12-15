package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.Server;
import org.bukkit.command.CommandSender;

import com.mcchajian.rt.NativeBridge;

/**
 * {@code /tps} —— 基于真实 tick 计数的 TPS 采样，不是硬编码的 20.0。
 *
 * <p><b>数据源</b>：
 * <ul>
 *   <li>tick 号：{@code NativeBridge.readTicks()}（宿主 header.tick_index）；</li>
 *   <li>墙钟时间：{@code System.nanoTime()}。</li>
 * </ul>
 *
 * <p><b>测量方式</b>：每次调用记录 (tick, nanoTime) 基线；下一次调用用两次采样的
 * 增量计算 {@code TPS = Δtick / Δ秒} 与平均墙钟 {@code ms/tick = Δ纳秒 / Δtick / 1e6}。
 * 首次调用只建立基线并明确告知"尚无历史样本"，不编造 20.0。宿主没有 tick 耗时
 * 直方图（{@code McServer.getTickTimes} 未实现），所以这里只能给墙钟均值，
 * 不能给分位/各 tick 耗时；窗口内若命令自身耗时也会被计入墙钟（如实说明）。
 *
 * <p>权限：{@code bukkit.command.tps}（默认 OP；真实权限表里 tps 为 Bukkit 专属命令）。
 */
public final class TpsCommand implements BuiltinCommand {

    private static final Object LOCK = new Object();
    private static boolean sampled;
    private static long lastTick;
    private static long lastNanos;

    @Override
    public String name() {
        return "tps";
    }

    @Override
    public String permission() {
        return "bukkit.command.tps";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/tps";
    }

    @Override
    public String description() {
        return "显示基于真实 tick 计数采样的 TPS（两次 /tps 调用之间）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args != null && args.length > 0) {
            return CommandSupport.usage(sender, this);
        }
        final long tick;
        try {
            tick = NativeBridge.readTicks();
        } catch (LinkageError | RuntimeException ex) {
            return CommandSupport.error(sender, "TPS data source unavailable: NativeBridge.readTicks"
                    + " is not bound (" + ex + "); not faking a TPS value.");
        }
        final long now = System.nanoTime();
        final Server server = CommandSupport.server(sender);
        final String serverName = (server == null) ? "" : server.getName();
        synchronized (LOCK) {
            if (!sampled) {
                sampled = true;
                lastTick = tick;
                lastNanos = now;
                CommandSupport.send(sender, "TPS sampling started at tick " + tick
                        + " (no historical tick-time data; run /tps again after at least one tick"
                        + " to measure).");
                CommandSupport.send(sender, "Current tick: " + tick);
                return true;
            }
            final long deltaTicks = tick - lastTick;
            final long deltaNanos = now - lastNanos;
            if (deltaTicks <= 0 || deltaNanos <= 0) {
                CommandSupport.send(sender, "TPS sampling in progress: baseline at tick "
                        + lastTick + ", current tick " + tick
                        + " (no tick elapsed yet; run /tps again later).");
                return true;
            }
            final double seconds = deltaNanos / 1_000_000_000.0d;
            final double tps = deltaTicks / seconds;
            final double mspt = (deltaNanos / 1_000_000.0d) / deltaTicks;
            lastTick = tick;
            lastNanos = now;
            CommandSupport.send(sender, String.format(Locale.ROOT,
                    "TPS from last %d ticks / %.3fs: %.2f (%.2f ms/tick wall clock)",
                    deltaTicks, seconds, tps, mspt));
            CommandSupport.send(sender, "Current tick: " + tick
                    + " (wall-clock sampling only; native tick-time histogram unavailable:"
                    + " McServer.getTickTimes not implemented)");
            if (!serverName.isEmpty()) {
                CommandSupport.send(sender, "Server: " + serverName);
            }
        }
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        return List.of();
    }
}
