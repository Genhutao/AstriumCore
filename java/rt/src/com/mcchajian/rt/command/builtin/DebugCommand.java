package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.command.DebugProfiler;

/**
 * {@code /debug <start|stop|function <name>>} —— 调试命令（原版 1.21.11 {@code DebugCommand} 对齐）。
 *
 * <p><b>真实实现</b>：
 * <ul>
 *   <li>{@code /debug start}：启动真实 tick 分析器（{@link DebugProfiler}：激活期间
 *       {@code Bootstrap.onTick} 逐 tick 采样墙钟间隔）；已运行时明确报
 *       {@code The tick profiler is already started}；成功回复 {@code Started tick profiling}。</li>
 *   <li>{@code /debug stop}：停止分析，计算真实 seconds/ticks/TPS 并把逐 tick 采样写入
 *       {@code debug/profile-results-<时间戳>.txt}；未运行时明确报
 *       {@code The tick profiler hasn't started}；成功回复原版文案
 *       {@code Stopped tick profiling after %.2f second(s) and %d tick(s) (%.2f tick(s) per second)}。</li>
 *   <li>{@code /debug function <name>}：命令级 trace（原版把函数内每条命令追踪写入文件）本运行时
 *       <b>未实现</b>——明确报错并说明不产生 trace 文件（不伪造 Traced ... 回复）。</li>
 * </ul>
 *
 * <p>权限：{@code minecraft.command.debug}（默认 OP；vanilla 权限等级 3）。与既有真实执行器
 * {@code /perf}（JFR + tick 报告）、{@code /timings}、{@code /jfr} 互补：`/debug` 对齐原版 tick
 * 分析器的 start/stop 语义与产物命名。
 */
public final class DebugCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "debug";
    }

    @Override
    public String permission() {
        return "minecraft.command.debug";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/debug <start|stop|function <name>>";
    }

    @Override
    public String description() {
        return "调试命令：真实 tick 分析器（start/stop 写 debug/profile-results-*.txt）；function trace 未实现";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final String action = args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "start":
                if (args.length != 1) {
                    return CommandSupport.usage(sender, this);
                }
                if (!DebugProfiler.start()) {
                    return CommandSupport.error(sender, "The tick profiler is already started");
                }
                CommandSupport.send(sender, "Started tick profiling");
                return true;
            case "stop": {
                if (args.length != 1) {
                    return CommandSupport.usage(sender, this);
                }
                final DebugProfiler.Result result = DebugProfiler.stop();
                if (result == null) {
                    return CommandSupport.error(sender, "The tick profiler hasn't started");
                }
                CommandSupport.send(sender, String.format(Locale.ROOT,
                        "Stopped tick profiling after %.2f second(s) and %d tick(s)"
                                + " (%.2f tick(s) per second)",
                        result.seconds, result.ticks, result.tps));
                return true;
            }
            case "function":
                if (args.length != 2) {
                    return CommandSupport.usage(sender, this);
                }
                return CommandSupport.error(sender, "Debug function tracing is not implemented:"
                        + " this runtime has no command-trace file writer for functions; nothing"
                        + " was traced. Use /debug start|stop for tick profiling, or /perf, /jfr,"
                        + " /timings for performance data.");
            default:
                return CommandSupport.error(sender, "Unknown debug action: " + args[0]
                        + " (expected start, stop, or function).");
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0 || args.length == 1) {
            return List.of("start", "stop", "function");
        }
        return List.of();
    }
}
