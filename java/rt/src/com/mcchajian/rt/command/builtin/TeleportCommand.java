package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /tp} / {@code /teleport} —— 传送玩家（写真实实体池坐标）。
 *
 * <p>支持三种 vanilla 常用形态：
 * <ul>
 *   <li>{@code /tp <x> <y> <z>}（发送者自己；控制台无自己 → 明确报错）；</li>
 *   <li>{@code /tp <target>}（发送者传送到目标身边）；</li>
 *   <li>{@code /tp <target> <x> <y> <z>}（把目标传送到坐标）。</li>
 * </ul>
 *
 * <p><b>写路径</b>：{@link Player#teleport(Location)}（{@code McPlayer} 的真实实现：
 * 0-JNI 直写 C++ 实体池 48B 槽的 x/y/z，随后 {@code getX/getY/getZ/getLocation}
 * 读同一份池内存）。实体池契约（{@code entity-pool-v1}）没有导出坐标写 JNI，
 * 因此这是当前写域内唯一真实写路径。
 *
 * <p>权限：{@code minecraft.command.tp} / {@code minecraft.command.teleport}（默认 OP）。
 */
public final class TeleportCommand implements BuiltinCommand {

    private final String name;
    private final String permission;

    /**
     * @param name 命令名（{@code tp} 或 {@code teleport}）
     * @param permission 权限名（与命令名对应）
     */
    public TeleportCommand(final String name, final String permission) {
        this.name = name;
        this.permission = permission;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String permission() {
        return permission;
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/" + name + " <x> <y> <z> | /" + name + " <target> | /" + name
                + " <target> <x> <y> <z>";
    }

    @Override
    public String description() {
        return "传送玩家到坐标或目标玩家";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length == 1) {
            final Player self = CommandSupport.senderPlayer(sender);
            if (self == null) {
                return CommandSupport.error(sender,
                        "You must specify a player when running /" + name + " from the console.");
            }
            final Player destination = CommandSupport.onlinePlayer(sender, args[0]);
            if (destination == null) {
                return CommandSupport.error(sender, "Player not found: " + args[0]);
            }
            final Location location = destination.getLocation();
            if (location == null || location.getWorld() == null) {
                return CommandSupport.error(sender, "Player " + destination.getName()
                        + " has no valid location.");
            }
            if (!self.teleport(location)) {
                return CommandSupport.error(sender, "Teleport failed for " + self.getName() + ".");
            }
            CommandSupport.send(sender, "Teleported " + self.getName() + " to "
                    + destination.getName());
            return true;
        }
        if (args.length == 3) {
            final Player self = CommandSupport.senderPlayer(sender);
            if (self == null) {
                return CommandSupport.error(sender,
                        "You must specify a player when running /" + name + " from the console.");
            }
            return teleportToCoordinates(sender, self, args, 0);
        }
        if (args.length == 4) {
            final Player target = CommandSupport.onlinePlayer(sender, args[0]);
            if (target == null) {
                return CommandSupport.error(sender, "Player not found: " + args[0]);
            }
            return teleportToCoordinates(sender, target, args, 1);
        }
        return CommandSupport.usage(sender, this);
    }

    /** 把 {@code player} 传送到 {@code args[offset..offset+2]} 的坐标。 */
    private static boolean teleportToCoordinates(final CommandSender sender, final Player player,
                                                 final String[] args, final int offset) {
        final Double x = CommandSupport.parseDouble(args[offset]);
        final Double y = CommandSupport.parseDouble(args[offset + 1]);
        final Double z = CommandSupport.parseDouble(args[offset + 2]);
        if (x == null || y == null || z == null) {
            final String bad = (x == null) ? args[offset]
                    : ((y == null) ? args[offset + 1] : args[offset + 2]);
            return CommandSupport.error(sender, "Invalid coordinate: " + bad);
        }
        final World world = player.getWorld();
        if (world == null) {
            return CommandSupport.error(sender, "Player " + player.getName()
                    + " has no world to teleport in.");
        }
        if (!player.teleport(new Location(world, x.doubleValue(), y.doubleValue(),
                z.doubleValue()))) {
            return CommandSupport.error(sender, "Teleport failed for " + player.getName() + ".");
        }
        CommandSupport.send(sender, "Teleported " + player.getName() + " to "
                + format(x.doubleValue()) + ", " + format(y.doubleValue()) + ", "
                + format(z.doubleValue()));
        return true;
    }

    /** 坐标显示格式（3 位小数，去掉多余的 0，确定性输出便于对拍）。 */
    private static String format(final double value) {
        final String text = String.format(Locale.ROOT, "%.3f", value);
        if (text.indexOf('.') < 0) {
            return text;
        }
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == '0') {
            end--;
        }
        if (end > 0 && text.charAt(end - 1) == '.') {
            end--;
        }
        return text.substring(0, end);
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return CommandSupport.tabPlayers(sender);
        }
        return List.of();
    }
}
