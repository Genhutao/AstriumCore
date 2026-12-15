package com.mcchajian.rt.command.builtin;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.command.CommandRegistry;

/**
 * {@code /execute} 子集 —— 真实递归分发已注册命令。
 *
 * <p>支持链：{@code [as <targets>] [at <targets>] [positioned <x> <y> <z>] run <command...>}，
 * 子命令按出现顺序依次应用：
 * <ul>
 *   <li>{@code as <targets>}：把执行者换成目标玩家（权限/身份取目标玩家；非 OP 目标
 *       执行 OP 命令会被真实权限门禁拒绝）；</li>
 *   <li>{@code at <targets>}：把命令位置/维度换成目标玩家位置（用委托 {@link Player}
 *       代理覆盖 {@code getLocation/getWorld/getX/Y/Z}，其余方法转发真实玩家）；</li>
 *   <li>{@code positioned <x> <y> <z>}：把命令位置设为指定坐标（支持 {@code ~} /
 *       {@code ~n} 相对当前命令位置）；</li>
 *   <li>{@code run <command...>}：把剩余文本经 {@link CommandRegistry#dispatch} 递归分发；
 *       多目标时逐个执行。</li>
 * </ul>
 *
 * <p><b>诚实边界</b>：{@code at}/{@code positioned} 需要一个 Player 执行者（控制台没有
 * 位置）；控制台可用 {@code execute as <player> at ...}。未支持 {@code if/unless/
 * store/align/anchored/rotated/facing/in} 等条件/存储子命令，遇到时明确报
 * "Unsupported execute subcommand"，不静默忽略。
 *
 * <p>权限：{@code minecraft.command.execute}（默认 OP）。
 */
public final class ExecuteCommand implements BuiltinCommand {

    private static final List<String> KEYWORDS = List.of("as", "at", "positioned", "run");

    @Override
    public String name() {
        return "execute";
    }

    @Override
    public String permission() {
        return "minecraft.command.execute";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/execute [as <targets>] [at <targets>] [positioned <x> <y> <z>] run <command...>";
    }

    @Override
    public String description() {
        return "按 as/at/positioned 修改执行上下文后递归执行命令";
    }

    /** 一次执行的上下文：执行者玩家 + 可选覆盖位置。 */
    private static final class Ctx {
        final Player base;
        final Location location;

        Ctx(final Player base, final Location location) {
            this.base = base;
            this.location = location;
        }
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        List<Ctx> contexts = null; // null = 原始 sender
        int i = 0;
        while (i < args.length) {
            final String sub = CommandSupport.lower(args[i]);
            switch (sub) {
                case "run": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "Missing command after 'run' in /execute");
                    }
                    return dispatchAll(sender, contexts, join(args, i + 1));
                }
                case "as": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "Missing target after 'as' in /execute");
                    }
                    final String token = args[i + 1];
                    final List<Ctx> next = new ArrayList<>();
                    if (contexts == null) {
                        final List<Player> targets = resolve(sender, sender, token);
                        if (targets == null) {
                            return false;
                        }
                        for (final Player target : targets) {
                            next.add(new Ctx(target, null));
                        }
                    } else {
                        for (final Ctx ctx : contexts) {
                            final List<Player> targets = resolve(sender, ctx.base, token);
                            if (targets == null) {
                                return false;
                            }
                            for (final Player target : targets) {
                                next.add(new Ctx(target, ctx.location));
                            }
                        }
                    }
                    if (next.isEmpty()) {
                        return CommandSupport.error(sender,
                                "No player was found matching " + token);
                    }
                    contexts = next;
                    i += 2;
                    break;
                }
                case "at": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "Missing target after 'at' in /execute");
                    }
                    final String token = args[i + 1];
                    if (contexts == null) {
                        final Player self = CommandSupport.senderPlayer(sender);
                        if (self == null) {
                            return CommandSupport.error(sender,
                                    "execute at requires a player executor (console has no"
                                            + " position); use: execute as <player> at ...");
                        }
                        contexts = new ArrayList<>();
                        contexts.add(new Ctx(self, self.getLocation()));
                    }
                    final List<Ctx> next = new ArrayList<>();
                    for (final Ctx ctx : contexts) {
                        if (ctx.base == null) {
                            return CommandSupport.error(sender,
                                    "execute at requires a player executor");
                        }
                        final List<Player> targets = resolve(sender, ctx.base, token);
                        if (targets == null) {
                            return false;
                        }
                        for (final Player target : targets) {
                            final Location loc = target.getLocation();
                            if (loc == null || loc.getWorld() == null) {
                                CommandSupport.error(sender, "Player " + target.getName()
                                        + " has no valid location.");
                                continue;
                            }
                            next.add(new Ctx(ctx.base, loc.clone()));
                        }
                    }
                    if (next.isEmpty()) {
                        return CommandSupport.error(sender,
                                "No player was found matching " + token);
                    }
                    contexts = next;
                    i += 2;
                    break;
                }
                case "positioned": {
                    if (i + 3 >= args.length) {
                        return CommandSupport.error(sender,
                                "positioned requires <x> <y> <z>");
                    }
                    if (contexts == null) {
                        final Player self = CommandSupport.senderPlayer(sender);
                        if (self == null) {
                            return CommandSupport.error(sender,
                                    "execute positioned requires a player executor (console has"
                                            + " no position); use: execute as <player> positioned"
                                            + " <x> <y> <z> run ...");
                        }
                        contexts = new ArrayList<>();
                        contexts.add(new Ctx(self, self.getLocation()));
                    }
                    final List<Ctx> next = new ArrayList<>();
                    for (final Ctx ctx : contexts) {
                        final Location start = (ctx.location != null)
                                ? ctx.location : ctx.base.getLocation();
                        if (start == null || start.getWorld() == null) {
                            return CommandSupport.error(sender,
                                    "Cannot resolve positioned coordinates without a source world.");
                        }
                        final Double nx = parseCoord(args[i + 1], start.getX());
                        final Double ny = parseCoord(args[i + 2], start.getY());
                        final Double nz = parseCoord(args[i + 3], start.getZ());
                        if (nx == null || ny == null || nz == null) {
                            final String bad = (nx == null) ? args[i + 1]
                                    : ((ny == null) ? args[i + 2] : args[i + 3]);
                            return CommandSupport.error(sender, "Invalid coordinate: " + bad);
                        }
                        next.add(new Ctx(ctx.base, new Location(start.getWorld(),
                                nx.doubleValue(), ny.doubleValue(), nz.doubleValue(),
                                start.getYaw(), start.getPitch())));
                    }
                    contexts = next;
                    i += 4;
                    break;
                }
                default:
                    return CommandSupport.error(sender, "Unsupported execute subcommand: "
                            + args[i] + " (supported: as, at, positioned, run)");
            }
        }
        return CommandSupport.error(sender, "Missing 'run <command>' in /execute");
    }

    private static List<Player> resolve(final CommandSender reporter, final CommandSender resolver,
                                        final String token) {
        try {
            return CommandSupport.playerTargets(resolver, token);
        } catch (IllegalArgumentException ex) {
            CommandSupport.error(reporter, ex.getMessage());
            return null;
        }
    }

    /** 实际递归分发（每个上下文一次）。 */
    private static boolean dispatchAll(final CommandSender sender, final List<Ctx> contexts,
                                       final String commandLine) {
        if (contexts == null) {
            try {
                return CommandRegistry.dispatch(sender, commandLine);
            } catch (RuntimeException ex) {
                return CommandSupport.error(sender, "Command failed: " + ex.getMessage());
            }
        }
        boolean handled = false;
        boolean failed = false;
        for (final Ctx ctx : contexts) {
            if (ctx.base == null) {
                failed = true;
                continue;
            }
            final CommandSender effective = (ctx.location == null)
                    ? ctx.base : positionedPlayer(ctx.base, ctx.location);
            try {
                handled |= CommandRegistry.dispatch(effective, commandLine);
            } catch (RuntimeException ex) {
                CommandSupport.error(sender, "Command failed for " + ctx.base.getName() + ": "
                        + ex.getMessage());
                failed = true;
            }
        }
        return handled && !failed;
    }

    /**
     * 以 {@code base} 的全部真实行为为底，覆盖位置/维度读取的 Player 代理。
     * 这样 {@code CommandSupport.senderPlayer(sender)} 仍是真实 Player，内层命令的
     * {@code getLocation()/getWorld()/getX/Y/Z} 读到的就是 {@code at/positioned} 的位置。
     */
    private static Player positionedPlayer(final Player base, final Location location) {
        final InvocationHandler handler = (proxy, method, methodArgs) -> {
            final String name = method.getName();
            if (method.getDeclaringClass() == Object.class) {
                switch (name) {
                    case "equals":
                        return Boolean.valueOf(proxy == (methodArgs == null ? null : methodArgs[0]));
                    case "hashCode":
                        return Integer.valueOf(System.identityHashCode(proxy));
                    case "toString":
                        return "ExecuteContext(" + base.getName() + " @ "
                                + location.getBlockX() + "," + location.getBlockY() + ","
                                + location.getBlockZ() + ")";
                    default:
                        break;
                }
            }
            final boolean noArgs = methodArgs == null || methodArgs.length == 0;
            if (noArgs) {
                switch (name) {
                    case "getLocation":
                        return location.clone();
                    case "getWorld":
                        return location.getWorld();
                    case "getX":
                        return Double.valueOf(location.getX());
                    case "getY":
                        return Double.valueOf(location.getY());
                    case "getZ":
                        return Double.valueOf(location.getZ());
                    case "getBlockX":
                        return Integer.valueOf(location.getBlockX());
                    case "getBlockY":
                        return Integer.valueOf(location.getBlockY());
                    case "getBlockZ":
                        return Integer.valueOf(location.getBlockZ());
                    case "getEyeLocation":
                        return location.clone().add(0.0d, base.getEyeHeight(), 0.0d);
                    default:
                        break;
                }
            }
            try {
                return method.invoke(base, methodArgs);
            } catch (InvocationTargetException ex) {
                final Throwable cause = ex.getCause();
                if (cause instanceof RuntimeException) {
                    throw (RuntimeException) cause;
                }
                if (cause instanceof Error) {
                    throw (Error) cause;
                }
                throw new RuntimeException(cause);
            }
        };
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(),
                new Class<?>[] {Player.class}, handler);
    }

    /** 坐标解析：支持绝对小数与 {@code ~}/{@code ~n} 相对当前命令位置。 */
    private static Double parseCoord(final String token, final double base) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        if (token.charAt(0) == '~') {
            if (token.length() == 1) {
                return Double.valueOf(base);
            }
            final Double offset = CommandSupport.parseDouble(token.substring(1));
            return (offset == null) ? null : Double.valueOf(base + offset.doubleValue());
        }
        return CommandSupport.parseDouble(token);
    }

    private static String join(final String[] args, final int from) {
        final StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (i > from) {
                sb.append(' ');
            }
            sb.append(args[i] == null ? "" : args[i]);
        }
        return sb.toString();
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return KEYWORDS;
        }
        final String previous = CommandSupport.lower(args[args.length - 2]);
        if ("as".equals(previous) || "at".equals(previous)) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if ("positioned".equals(previous)) {
            return List.of("~", "~0");
        }
        final String first = CommandSupport.lower(args[0]);
        if (!"run".equals(first) && args.length >= 2 && !"positioned".equals(previous)) {
            return List.of("as", "at", "positioned", "run");
        }
        return List.of();
    }
}
