package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.command.CommandFunctions;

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

    private static final Pattern TIME = Pattern.compile("([0-9]{1,12})([tsd])");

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
        final String action = args[0].toLowerCase(Locale.ROOT);
        if ("function".equals(action)) {
            if (args.length < 3 || args.length > 5) {
                return CommandSupport.usage(sender, this);
            }
            final String rawName = args[1];
            final String id = CommandFunctions.normalizeId(rawName);
            if (id == null) {
                return CommandSupport.error(sender, "Invalid function id: " + rawName);
            }
            if (!CommandFunctions.functionExists(id)) {
                return CommandSupport.error(sender, "Unknown function: " + rawName);
            }
            final long delayTicks = parseTicks(args[2]);
            if (delayTicks < 0L) {
                return CommandSupport.error(sender, "Invalid time: " + args[2]
                        + " (expected <number>t|s|d, e.g. 20t, 3s, 1d).");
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
            CommandSupport.send(sender, "Scheduled function " + id + " to run in " + delayTicks
                    + " ticks (" + mode + "; at tick " + atTick + ")");
            return true;
        }
        if ("clear".equals(action)) {
            if (args.length != 2) {
                return CommandSupport.usage(sender, this);
            }
            final String rawName = args[1];
            final String id = CommandFunctions.normalizeId(rawName);
            if (id == null) {
                return CommandSupport.error(sender, "Invalid function id: " + rawName);
            }
            final int removed = CommandFunctions.clearSchedule(id);
            if (removed == 0) {
                CommandSupport.send(sender, "No scheduled function for " + id);
            } else {
                CommandSupport.send(sender, "Cleared " + removed + " scheduled function(s) for "
                        + id);
            }
            return true;
        }
        return CommandSupport.error(sender, "Unknown schedule action: " + args[0]
                + " (expected function or clear).");
    }

    /** 解析时间：{@code Nt}/{@code Ns}/{@code Nd} → tick 数；非法返回 -1。 */
    static long parseTicks(final String raw) {
        if (raw == null) {
            return -1L;
        }
        final Matcher matcher = TIME.matcher(raw.trim().toLowerCase(Locale.ROOT));
        if (!matcher.matches()) {
            return -1L;
        }
        final long amount;
        try {
            amount = Long.parseLong(matcher.group(1));
        } catch (NumberFormatException ex) {
            return -1L;
        }
        final long multiplier;
        switch (matcher.group(2)) {
            case "t":
                multiplier = 1L;
                break;
            case "s":
                multiplier = 20L;
                break;
            case "d":
                multiplier = 24000L;
                break;
            default:
                return -1L;
        }
        if (amount > (Integer.MAX_VALUE / multiplier)) {
            return -1L;
        }
        return amount * multiplier;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length != 1) {
            return List.of();
        }
        return List.of("function", "clear");
    }
}
