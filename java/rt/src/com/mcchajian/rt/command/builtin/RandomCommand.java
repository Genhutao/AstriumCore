package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import org.bukkit.command.CommandSender;

/**
 * {@code /random roll <range>} 与 {@code /random value <range>} —— 真实均匀随机数。
 *
 * <p>数据源：{@link ThreadLocalRandom#nextLong(long, long)}（真实 PRNG，非固定/伪造值）。
 * 范围语法对齐 vanilla {@code RangeArgument}：{@code a..b}（含端点）；单值 {@code n}
 * 表示 {@code n..n}；另接受 {@code <min> <max>} 两参数形式。返回 {@code int} 值。
 *
 * <p>权限：{@code minecraft.command.random}（默认 OP）。
 */
public final class RandomCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "random";
    }

    @Override
    public String permission() {
        return "minecraft.command.random";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/random <roll|value> <min> <max> | /random <roll|value> <min..max>";
    }

    @Override
    public String description() {
        return "生成指定闭区间内的真实随机整数";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 2 || args.length > 3) {
            return CommandSupport.usage(sender, this);
        }
        final String action = CommandSupport.lower(args[0]);
        if (!"roll".equals(action) && !"value".equals(action)) {
            return CommandSupport.error(sender, "Unknown random action: " + args[0]
                    + " (expected roll|value)");
        }
        final int min;
        final int max;
        if (args.length == 2) {
            final int[] range = parseRange(args[1]);
            if (range == null) {
                return CommandSupport.error(sender, "Invalid range: " + args[1]
                        + " (expected <min>..<max> or a single integer)");
            }
            min = range[0];
            max = range[1];
        } else {
            final Integer lo = CommandSupport.parseInt(args[1]);
            final Integer hi = CommandSupport.parseInt(args[2]);
            if (lo == null || hi == null) {
                return CommandSupport.error(sender, "Invalid range: "
                        + (lo == null ? args[1] : args[2]) + " (expected integers)");
            }
            min = lo.intValue();
            max = hi.intValue();
        }
        if (min > max) {
            return CommandSupport.error(sender, "Invalid range: minimum (" + min
                    + ") is greater than maximum (" + max + ")");
        }
        final long value = ThreadLocalRandom.current().nextLong((long) min, (long) max + 1L);
        final int result = (int) value;
        final String prefix = "value".equals(action) ? "The random value is " : "Random value is ";
        CommandSupport.send(sender, prefix + result + " (range " + min + ".." + max + ")");
        com.mcchajian.rt.command.CommandResults.report(result);
        return true;
    }

    /** 解析 {@code a..b} 或单值 {@code n}；非法返回 null。 */
    private static int[] parseRange(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        final int dots = raw.indexOf("..");
        if (dots < 0) {
            final Integer single = CommandSupport.parseInt(raw);
            return (single == null) ? null : new int[] {single.intValue(), single.intValue()};
        }
        if (raw.indexOf("..", dots + 2) >= 0) {
            return null;
        }
        final Integer lo = CommandSupport.parseInt(raw.substring(0, dots));
        final Integer hi = CommandSupport.parseInt(raw.substring(dots + 2));
        return (lo == null || hi == null) ? null : new int[] {lo.intValue(), hi.intValue()};
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return List.of("roll", "value");
        }
        if (args.length == 2) {
            return List.of("1..6", "1..100", "0..1");
        }
        return List.of();
    }
}
