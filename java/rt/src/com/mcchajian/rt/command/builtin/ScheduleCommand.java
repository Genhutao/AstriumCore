package com.mcchajian.rt.command.builtin;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.command.CommandFunctions;
import com.mcchajian.rt.command.CommandResults;

/**
 * {@code /schedule <function <name> <time> [append|replace]|clear <name>>} —— 定时执行函数。
 *
 * <p>真实实现：{@link CommandFunctions#schedule} 把（函数 id, 目标 tick）登记进待执行表；
 * {@code Bootstrap.onTick} 每 tick 调用 {@link CommandFunctions#onTick} 并在到期时以控制台
 * （服务器）身份真实执行 {@code function <name>}。时间单位：{@code t}=tick、{@code s}=秒
 * （×20）、{@code d}=天（×24000）；函数必须在世界数据包或已加载模组 jar 中存在（否则明确报错，
 * 不登记不存在的函数）。默认 replace；{@code append} 保留已有调度。
 *
 * <p>权限：{@code minecraft.command.schedule}（默认 OP）。
 */
public final class ScheduleCommand implements BuiltinCommand {

    private static final Pattern TIME = Pattern.compile("([0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)([tsd]?)");

    @Override
    public String name() {
        return "schedule";
    }

    @Override
    public String permission() {
        return "minecraft.command.schedule";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/schedule <function <name> <time> [append|replace]|clear <name>>";
    }

    @Override
    public String description() {
        return "定时执行数据包/模组函数（t=刻 s=秒 d=天）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 2) {
            return CommandSupport.usage(sender, this);
        }
        try {
            return schedule(sender, args);
        } catch (final IllegalArgumentException | IllegalStateException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
    }

    private boolean schedule(final CommandSender sender, final String[] args) {
        final String action = args[0].toLowerCase(Locale.ROOT);
        if ("function".equals(action)) {
            if (args.length < 3 || args.length > 4) {
                return CommandSupport.usage(sender, this);
            }
            final String rawName = args[1];
            final String id = CommandFunctions.functionKey(rawName);
            if (id == null) {
                return CommandSupport.error(sender, "Invalid function id: " + rawName);
            }
            final long delayTicks = parseTicks(args[2]);
            if (delayTicks < 0L) {
                return CommandSupport.error(sender, "Invalid time: " + args[2]
                        + " (expected <number>t|s|d, e.g. 20t, 3s, 1d).");
            }
            if (delayTicks == 0) {
                return CommandSupport.error(sender, "Cannot schedule a function for the same tick");
            }
            String mode = "replace";
            if (args.length == 4) {
                mode = args[3].toLowerCase(Locale.ROOT);
            }
            if (!"append".equals(mode) && !"replace".equals(mode)) {
                return CommandSupport.error(sender, "Invalid schedule mode: " + args[3]
                        + " (expected append or replace).");
            }
            final boolean append = "append".equals(mode);
            final long atTick = CommandFunctions.schedule(id, delayTicks, append);
            CommandResults.report((int) (atTick % Integer.MAX_VALUE));
            CommandSupport.send(sender, "Scheduled function " + id + " to run in " + delayTicks
                    + " ticks (" + mode + "; at tick " + atTick + ")");
            return true;
        }
        if ("clear".equals(action)) {
            if (args.length != 2) {
                return CommandSupport.usage(sender, this);
            }
            final String rawName = args[1];
            final String id = CommandFunctions.functionKey(rawName);
            if (id == null) {
                return CommandSupport.error(sender, "Invalid function id: " + rawName);
            }
            final int removed = CommandFunctions.clearSchedule(id);
            if (removed == 0) return CommandSupport.error(sender, "No scheduled function for " + id);
            CommandResults.report(removed);
            CommandSupport.send(sender, "Cleared " + removed + " scheduled function(s) for " + id);
            return true;
        }
        return CommandSupport.error(sender, "Unknown schedule action: " + args[0]
                + " (expected function or clear).");
    }

    /** Decimal delays round to the nearest tick. A missing unit denotes ticks. */
    static long parseTicks(final String raw) {
        if (raw == null || raw.length() > 32) return -1;
        final Matcher matcher = TIME.matcher(raw.trim().toLowerCase(Locale.ROOT));
        if (!matcher.matches()) return -1;
        final int multiplier = switch (matcher.group(2)) {
            case "d" -> 24000;
            case "s" -> 20;
            default -> 1;
        };
        try {
            return new BigDecimal(matcher.group(1)).multiply(BigDecimal.valueOf(multiplier))
                    .setScale(0, RoundingMode.HALF_UP).intValueExact();
        } catch (NumberFormatException | ArithmeticException invalid) {
            return -1;
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) return List.of();
        if (args.length == 1) return List.of("function", "clear");
        if (args.length == 2 && "clear".equalsIgnoreCase(args[0])) return CommandFunctions.scheduledNames();
        if (!"function".equalsIgnoreCase(args[0])) return List.of();
        return switch (args.length) {
            case 2 -> CommandFunctions.listDatapackFunctions(args[1]);
            case 3 -> List.of("1t", "1s", "1d");
            case 4 -> List.of("append", "replace");
            default -> List.of();
        };
    }
}
