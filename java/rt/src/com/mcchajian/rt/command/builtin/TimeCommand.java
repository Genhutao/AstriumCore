package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.World;
import org.bukkit.command.CommandSender;

/**
 * {@code /time <set|add|query> <value>} —— 世界时间读写。
 *
 * <p>{@code set} 和 {@code add} 修改总昼夜时间（{@link World#setFullTime(long)}）。
 * {@code set} 字面量：{@code day}=1000、{@code noon}=6000、{@code night}=13000、
 * {@code midnight}=18000；也可给整数。
 * {@code query}：{@code day}（第几天）、{@code daytime}（当日 0..23999）、
 * {@code gametime}（世界总 tick）。
 *
 * <p>权限：{@code minecraft.command.time}（默认 OP）。
 */
public final class TimeCommand implements BuiltinCommand {

    /** 一日 tick 数（vanilla 常量）。 */
    private static final long DAY_TICKS = 24000L;

    private static final List<String> ACTIONS = List.of("set", "add", "query");
    private static final List<String> SET_VALUES = List.of("day", "midnight", "night", "noon");
    private static final List<String> QUERY_VALUES = List.of("day", "daytime", "gametime");

    @Override
    public String name() {
        return "time";
    }

    @Override
    public String permission() {
        return "minecraft.command.time";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/time <set|add|query> <value>";
    }

    @Override
    public String description() {
        return "读取或修改世界时间";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length != 2) {
            return CommandSupport.usage(sender, this);
        }
        // 先做纯参数校验（不依赖世界），参数错误优先于"无世界"报告。
        final String action = CommandSupport.lower(args[0]);
        if (!"set".equals(action) && !"add".equals(action) && !"query".equals(action)) {
            return CommandSupport.error(sender, "Unknown time action: " + args[0]
                    + " (expected set|add|query)");
        }
        final String rawValue = args[1];
        if ("query".equals(action) && !isQueryValue(rawValue)) {
            return CommandSupport.error(sender, "Unknown time query: " + rawValue
                    + " (expected day|daytime|gametime)");
        }
        final Long ticks;
        if ("set".equals(action)) {
            ticks = parseTimeValue(rawValue);
            if (ticks == null) {
                return CommandSupport.error(sender, "Invalid time value: " + rawValue);
            }
        } else if ("add".equals(action)) {
            ticks = CommandSupport.parseLong(rawValue);
            if (ticks == null) {
                return CommandSupport.error(sender, "Invalid time value: " + rawValue);
            }
        } else {
            ticks = null;
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        try {
            if ("query".equals(action)) {
                return query(sender, world, rawValue);
            }
            if ("set".equals(action)) {
                if (!applyTime(world, ticks.longValue())) return CommandSupport.error(sender, "Time change cancelled.");
                CommandSupport.send(sender, "Set the time to " + world.getTime());
                return true;
            }
            final Long delta = ticks;
            final long next = Math.addExact(world.getFullTime(), delta.longValue());
            if (!applyTime(world, next)) return CommandSupport.error(sender, "Time change cancelled.");
            CommandSupport.send(sender, "Added " + delta + " to the time; the time is now "
                    + world.getTime());
            return true;
        } catch (ArithmeticException ex) {
            return CommandSupport.error(sender, "World time exceeds the supported range.");
        } catch (UnsupportedOperationException ex) {
            // 真实数据源不可用（未配置 level.dat 且命令尚未写过时间）→ 明确报错，不返回假时间。
            return CommandSupport.error(sender, "World time is unavailable: " + ex.getMessage());
        }
    }

    private static boolean applyTime(World world, long target) {
        if (world instanceof com.mcchajian.rt.bukkit.McWorld runtime) {
            return runtime.applyTime(target, org.bukkit.event.world.TimeSkipEvent.SkipReason.COMMAND);
        }
        world.setFullTime(target);
        return true;
    }

    /** 是否是合法 {@code /time query} 取值。 */
    private static boolean isQueryValue(final String raw) {
        final String value = CommandSupport.lower(raw);
        return "day".equals(value) || "daytime".equals(value) || "gametime".equals(value);
    }

    /** {@code /time query}：读真实世界时间（day = 总 tick / 24000）。 */
    private static boolean query(final CommandSender sender, final World world,
                                 final String rawValue) {
        final String value = CommandSupport.lower(rawValue);
        switch (value) {
            case "day":
                CommandSupport.send(sender, "The time is " + Math.floorDiv(world.getFullTime(),
                        DAY_TICKS));
                return true;
            case "daytime":
                CommandSupport.send(sender, "The time is " + world.getTime());
                return true;
            default:
                CommandSupport.send(sender, "The time is " + (world.getGameTime() % Integer.MAX_VALUE));
                return true;
        }
    }

    /**
     * {@code /time set} 取值：4 个 vanilla 字面量，或任意整数。
     *
     * @return tick 值；非法返回 null
     */
    private static Long parseTimeValue(final String raw) {
        final String value = CommandSupport.lower(raw);
        switch (value) {
            case "day":
                return Long.valueOf(1000L);
            case "noon":
                return Long.valueOf(6000L);
            case "night":
                return Long.valueOf(13000L);
            case "midnight":
                return Long.valueOf(18000L);
            default:
                return CommandSupport.parseLong(value);
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return ACTIONS;
        }
        if (args.length == 2) {
            final String action = CommandSupport.lower(args[0]);
            if ("set".equals(action)) {
                return SET_VALUES;
            }
            if ("query".equals(action)) {
                return QUERY_VALUES;
            }
        }
        return List.of();
    }
}
