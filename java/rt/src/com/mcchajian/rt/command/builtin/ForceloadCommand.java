package com.mcchajian.rt.command.builtin;

import java.util.List;

import com.mcchajian.rt.NativeBridge;

import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /forceload add|remove|query} —— 按区块坐标强制加载区块并记住它们。
 *
 * <p><b>真实能力边界</b>（不夸大）：底层 store 没有卸载机制（已加载区块驻留到 4096 上限），
 * 所以 vanilla 语义里的「保持加载」是天然满足的；本命令真正做的是两件事 ——
 * 按坐标把区块装进来，以及维护一份「哪些区块被 forceload」的记录供 {@code query} 读取。
 *
 * <p><b>尚未实现</b>：记录只在进程内，重启后不会恢复。vanilla 会把 forceload 列表写进
 * {@code level.dat} 的 {@code forced_chunks}，那一步没做，所以本命令的 {@code query} 输出
 * 明确标注作用域为「本进程」，不声称重启后仍生效。
 *
 * <p>区块坐标语义与 vanilla 一致：{@code add} 的坐标是方块坐标，内部右移 4 位取区块；
 * 也接受显式 {@code <cx> <cz>} 形式的区块坐标（当参数是 2 个整数时按区块坐标解释）。
 *
 * <p>权限：{@code minecraft.command.forceload}（默认 OP）。
 */
public final class ForceloadCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "forceload";
    }

    @Override
    public String permission() {
        return "minecraft.command.forceload";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/forceload add|remove <x> <z> | /forceload query [<x> <z>]";
    }

    @Override
    public String description() {
        return "强制加载区块（本进程内生效）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final String sub = args[0].toLowerCase(java.util.Locale.ROOT);
        switch (sub) {
            case "add":
                return addOrRemove(sender, args, true);
            case "remove":
                return addOrRemove(sender, args, false);
            case "query":
                return query(sender, args);
            default:
                return CommandSupport.usage(sender, this);
        }
    }

    /** {@code add}/{@code remove}：2 个整数按区块坐标，3 个按方块坐标。 */
    private boolean addOrRemove(final CommandSender sender, final String[] args,
                                final boolean add) {
        final int[] coords = parseCoords(sender, args);
        if (coords == null) {
            return false;
        }
        final int cx = coords[0];
        final int cz = coords[1];
        final int rc;
        try {
            rc = add ? NativeBridge.forceloadAdd(cx, cz) : NativeBridge.forceloadRemove(cx, cz);
        } catch (LinkageError | RuntimeException ex) {
            return CommandSupport.error(sender, "forceload data source unavailable:"
                    + " NativeBridge.forceload" + (add ? "Add" : "Remove")
                    + " is not bound (" + ex + "); not faking success.");
        }
        if (add) {
            if (rc <= 0) {
                // 装载失败最常见的原因是 flat 存档缺该区块且 worldgen 关闭 —— 如实报错。
                return CommandSupport.error(sender, "Could not force-load chunk (" + cx + ", "
                        + cz + "): the chunk is not present in the source region and world"
                        + " generation is not enabled for this world.");
            }
            CommandSupport.send(sender, "Force-loaded chunk (" + cx + ", " + cz + ")");
            return true;
        }
        if (rc <= 0) {
            CommandSupport.send(sender, "Chunk (" + cx + ", " + cz + ") was not force-loaded");
            return true;  // vanilla 对未登记坐标也是正常返回
        }
        CommandSupport.send(sender, "Removed force-load for chunk (" + cx + ", " + cz + ")");
        return true;
    }

    private boolean query(final CommandSender sender, final String[] args) {
        try {
            if (args.length >= 3) {
                final int[] coords = parseCoords(sender, args);
                if (coords == null) {
                    return false;
                }
                final boolean listed = isForced(coords[0], coords[1]);
                CommandSupport.send(sender, "Chunk (" + coords[0] + ", " + coords[1] + ") is "
                        + (listed ? "" : "not ") + "force-loaded (this process only)");
                return true;
            }
            final int count = NativeBridge.forceloadCount();
            if (count == 0) {
                CommandSupport.send(sender, "No chunks are force-loaded (this process only)");
                return true;
            }
            CommandSupport.send(sender, count + " chunk(s) force-loaded (this process only):");
            for (int i = 0; i < count; ++i) {
                final long packed = NativeBridge.forceloadAt(i);
                if (packed == Long.MIN_VALUE) {
                    break;  // 并发变化：不补编造条目
                }
                final int cx = (int) (packed >> 32);
                final int cz = (int) packed;
                CommandSupport.send(sender, "  (" + cx + ", " + cz + ")");
            }
            return true;
        } catch (LinkageError | RuntimeException ex) {
            return CommandSupport.error(sender, "forceload data source unavailable:"
                    + " NativeBridge.forceload* is not bound (" + ex + "); not faking success.");
        }
    }

    private boolean isForced(final int cx, final int cz) {
        final int count = NativeBridge.forceloadCount();
        for (int i = 0; i < count; ++i) {
            final long packed = NativeBridge.forceloadAt(i);
            if (packed == Long.MIN_VALUE) {
                return false;
            }
            if ((int) (packed >> 32) == cx && (int) packed == cz) {
                return true;
            }
        }
        return false;
    }

    /**
     * 解析坐标：2 个整数 = 区块坐标；3 个 = 方块坐标（右移 4 位，与 vanilla 一致）。
     * 无参数时用发送者所在位置（vanilla 行为）。
     *
     * @return {@code {cx, cz}}，解析失败返回 null（已向 sender 报错）
     */
    private int[] parseCoords(final CommandSender sender, final String[] args) {
        final int n = args.length - 1;  // 减掉子命令
        if (n == 0) {
            if (!(sender instanceof Player)) {
                CommandSupport.error(sender, "Console must specify coordinates");
                return null;
            }
            final Location loc = ((Player) sender).getLocation();
            return new int[] {loc.getBlockX() >> 4, loc.getBlockZ() >> 4};
        }
        if (n == 2) {
            try {
                return new int[] {Integer.parseInt(args[1]), Integer.parseInt(args[2])};
            } catch (NumberFormatException bad) {
                CommandSupport.error(sender, "Invalid chunk coordinates: '" + args[1] + " "
                        + args[2] + "'");
                return null;
            }
        }
        if (n == 3) {
            try {
                final int x = (int) Math.floor(Double.parseDouble(args[1]));
                final int z = (int) Math.floor(Double.parseDouble(args[2]));
                final int y = (int) Math.floor(Double.parseDouble(args[3]));
                if (y < -64 || y > 319) {
                    CommandSupport.error(sender, "Y must be in [-64, 319], got " + y);
                    return null;
                }
                return new int[] {x >> 4, z >> 4};
            } catch (NumberFormatException bad) {
                CommandSupport.error(sender, "Invalid block coordinates: '" + args[1] + " "
                        + args[2] + " " + args[3] + "'");
                return null;
            }
        }
        CommandSupport.usage(sender, this);
        return null;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            final java.util.List<String> out = new java.util.ArrayList<String>();
            for (final String mode : java.util.List.of("add", "remove", "query")) {
                if (mode.startsWith(args[0].toLowerCase(java.util.Locale.ROOT))) {
                    out.add(mode);
                }
            }
            return out;
        }
        return List.of();
    }
}
