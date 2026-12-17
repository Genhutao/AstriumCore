package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.TickTimings;

/**
 * {@code /tick <query|rate <rate>|freeze|unfreeze|step [ticks]|sprint [time]>} —— 世界 tick 控制。
 *
 * <p><b>真实实现</b>：状态与节拍由 native {@code tick_control} 持有并驱动宿主 hold tick 循环
 * （见 {@code native/src/host/tick_control.h}）：
 * <ul>
 *   <li>{@code freeze}：暂停世界/游戏 tick（方块刻、光照 flush、begin_tick/时间/实体/网络世界
 *       同步、tick 号推进）；JVM tick 与网络命令仍被服务，因此 {@code /tick unfreeze}、
 *       {@code /tick step}、聊天与 {@code /stop} 照常响应。启动阶段固定 {@code --ticks} 的
 *       初始化 tick 不归 /tick 管。</li>
 *   <li>{@code step [ticks]}：仅在冻结时有效，继续执行 N 个真实世界 tick 后自动回到冻结。</li>
 *   <li>{@code sprint [time]}：未冻结时有效，连续 T 个世界 tick 不等待节拍（尽快执行），
 *       结束后从当前时刻重新对齐节拍；time 单位 {@code t}=tick / {@code s}=秒 / {@code d}=天，
 *       缺省 1s。</li>
 *   <li>{@code rate <rate>}：目标 tick 速率 1..10000（默认 20），决定 hold 循环节拍周期。</li>
 *   <li>{@code query}：真实读数（tick 号来自宿主 header、状态来自 native tick 控制、
 *       TPS 来自 {@link TickTimings} 墙钟采样；无样本时明确说明）。</li>
 * </ul>
 *
 * <p>权限：{@code minecraft.command.tick}（默认 OP）。
 */
public final class TickCommand implements BuiltinCommand {

    private static final Pattern TIME = Pattern.compile("([0-9]{1,12})([tsd])");
    private static final int MIN_RATE = 1;
    private static final int MAX_RATE = 10000;
    private static final int MAX_STEP = 1000000;
    private static final int MAX_SPRINT = 1000000;

    @Override
    public String name() {
        return "tick";
    }

    @Override
    public String permission() {
        return "minecraft.command.tick";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/tick <query|rate <rate>|freeze|unfreeze|step [ticks]|sprint [time]>";
    }

    @Override
    public String description() {
        return "世界 tick 控制（冻结/单步/冲刺/目标速率/查询）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final String action = args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "query":
                if (args.length != 1) {
                    return CommandSupport.usage(sender, this);
                }
                return query(sender);
            case "freeze":
                if (args.length != 1) {
                    return CommandSupport.usage(sender, this);
                }
                return freeze(sender);
            case "unfreeze":
                if (args.length != 1) {
                    return CommandSupport.usage(sender, this);
                }
                return unfreeze(sender);
            case "step":
                return step(sender, args);
            case "sprint":
                return sprint(sender, args);
            case "rate":
                return rate(sender, args);
            default:
                return CommandSupport.error(sender, "Unknown tick action: " + args[0]
                        + " (expected query, rate, freeze, unfreeze, step, or sprint).");
        }
    }

    private static boolean unavailable(final CommandSender sender, final Throwable ex) {
        return CommandSupport.error(sender, "Tick control is unavailable: NativeBridge.worldTick*"
                + " is not bound (" + ex + "); not faking tick control.");
    }

    private static String msPerTick(final int rate) {
        return String.format(Locale.ROOT, "%.2f", 1000.0d / Math.max(1, rate));
    }

    private boolean query(final CommandSender sender) {
        final long tick;
        final int frozen;
        final int rate;
        final int sprintRemaining;
        final int pendingSteps;
        try {
            tick = NativeBridge.readTicks();
            frozen = NativeBridge.worldTickFrozen();
            rate = NativeBridge.worldTickRate();
            sprintRemaining = NativeBridge.worldTickSprintRemaining();
            pendingSteps = NativeBridge.worldTickPendingSteps();
        } catch (LinkageError | RuntimeException ex) {
            return unavailable(sender, ex);
        }
        CommandSupport.send(sender, "Tick query: current tick " + tick + ", target rate " + rate
                + " per second (" + msPerTick(rate) + " ms/tick)");
        final StringBuilder state = new StringBuilder("Frozen: ")
                .append(frozen != 0 ? "yes" : "no");
        if (pendingSteps > 0) {
            state.append(" (pending single steps: ").append(pendingSteps).append(')');
        }
        if (sprintRemaining > 0) {
            state.append(", sprinting: ").append(sprintRemaining).append(" tick(s) remaining");
        }
        CommandSupport.send(sender, state.toString());
        final TickTimings.Snapshot snap = TickTimings.snapshot();
        if (snap.samples() > 0) {
            CommandSupport.send(sender, String.format(Locale.ROOT,
                    "TPS (last window): %.2f over %d ticks (%.3fs, avg %.2f ms/tick; wall-clock"
                            + " from Bootstrap.onTick)",
                    snap.tps(), snap.ticks(), snap.seconds(), snap.avgMs()));
        } else {
            CommandSupport.send(sender, "TPS: no tick samples yet (wall-clock sampler empty)");
        }
        return true;
    }

    private boolean freeze(final CommandSender sender) {
        try {
            if (NativeBridge.worldTickFrozen() != 0) {
                return CommandSupport.error(sender, "The game is already frozen.");
            }
            NativeBridge.worldTickFreeze(1);
        } catch (LinkageError | RuntimeException ex) {
            return unavailable(sender, ex);
        }
        CommandSupport.send(sender, "Froze the game (world tick paused; commands and network"
                + " keep being served; use /tick step <n> or /tick unfreeze)");
        return true;
    }

    private boolean unfreeze(final CommandSender sender) {
        try {
            if (NativeBridge.worldTickFrozen() == 0) {
                return CommandSupport.error(sender, "The game is not frozen.");
            }
            NativeBridge.worldTickFreeze(0);
        } catch (LinkageError | RuntimeException ex) {
            return unavailable(sender, ex);
        }
        CommandSupport.send(sender, "Unfroze the game (world tick resumed)");
        return true;
    }

    private boolean step(final CommandSender sender, final String[] args) {
        if (args.length > 2) {
            return CommandSupport.usage(sender, this);
        }
        int ticks = 1;
        if (args.length == 2) {
            final Integer parsed = CommandSupport.parseInt(args[1]);
            if (parsed == null || parsed.intValue() < 1 || parsed.intValue() > MAX_STEP) {
                return CommandSupport.error(sender, "Invalid step count: " + args[1]
                        + " (expected 1.." + MAX_STEP + ")");
            }
            ticks = parsed.intValue();
        }
        final int pending;
        try {
            if (NativeBridge.worldTickFrozen() == 0) {
                return CommandSupport.error(sender,
                        "The game is not frozen; use /tick freeze first.");
            }
            NativeBridge.worldTickStep(ticks);
            pending = NativeBridge.worldTickPendingSteps();
        } catch (LinkageError | RuntimeException ex) {
            return unavailable(sender, ex);
        }
        CommandSupport.send(sender, "Stepping " + ticks + " tick(s) while frozen"
                + (pending > ticks ? " (pending single steps: " + pending + ")" : ""));
        return true;
    }

    private boolean sprint(final CommandSender sender, final String[] args) {
        if (args.length > 2) {
            return CommandSupport.usage(sender, this);
        }
        final long ticks;
        if (args.length == 1) {
            ticks = 20L; // 缺省 1s
        } else {
            ticks = parseTicks(args[1]);
            if (ticks < 0L) {
                return CommandSupport.error(sender, "Invalid sprint time: " + args[1]
                        + " (expected <number>t|s|d, e.g. 20t, 3s, 1d)");
            }
        }
        if (ticks <= 0L || ticks > MAX_SPRINT) {
            return CommandSupport.error(sender, "Invalid sprint time: " + args[1]
                    + " (must be 1.." + MAX_SPRINT + " ticks)");
        }
        try {
            if (NativeBridge.worldTickFrozen() != 0) {
                return CommandSupport.error(sender,
                        "Cannot sprint while the game is frozen; use /tick unfreeze first.");
            }
            NativeBridge.worldTickSprint((int) ticks);
        } catch (LinkageError | RuntimeException ex) {
            return unavailable(sender, ex);
        }
        CommandSupport.send(sender, "Sprinting for " + ticks + " tick(s) (as fast as possible;"
                + " world tick pacing temporarily skipped)");
        return true;
    }

    private boolean rate(final CommandSender sender, final String[] args) {
        if (args.length != 2) {
            return CommandSupport.usage(sender, this);
        }
        final Integer parsed = CommandSupport.parseInt(args[1]);
        if (parsed == null || parsed.intValue() < MIN_RATE || parsed.intValue() > MAX_RATE) {
            return CommandSupport.error(sender, "Invalid tick rate: " + args[1]
                    + " (expected " + MIN_RATE + ".." + MAX_RATE + ")");
        }
        final int applied;
        try {
            applied = NativeBridge.worldTickSetRate(parsed.intValue());
        } catch (LinkageError | RuntimeException ex) {
            return unavailable(sender, ex);
        }
        CommandSupport.send(sender, "Set target tick rate to " + applied + " per second ("
                + msPerTick(applied) + " ms/tick)");
        return true;
    }

    /** 解析冲刺时间：{@code Nt}/{@code Ns}/{@code Nd} → tick 数；非法返回 -1。 */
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
        if (amount > (Long.MAX_VALUE / multiplier)) {
            return -1L;
        }
        return amount * multiplier;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length != 1) {
            return List.of();
        }
        return List.of("query", "rate", "freeze", "unfreeze", "step", "sprint");
    }
}
