package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;

import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.command.CommandResults;

/**
 * {@code /tp} / {@code /teleport} —— 传送玩家（写真实实体池坐标）。
 *
 * <p>支持单个或多个玩家、指定目标玩家、绝对/相对/局部坐标、双角度与 facing。
 * 先向 Bukkit 提交完整目的地与 COMMAND 原因，插件可取消或重定向同维度及跨维度传送。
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
        return "/" + name + " [targets] <destination> | /" + name
                + " [targets] <x> <y> <z> [<yaw> <pitch>|facing <x y z>|facing entity <target> [eyes|feet]]";
    }

    @Override
    public String description() {
        return "传送玩家到坐标或目标玩家";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        return executeInDimension(sender, args, -1);
    }

    boolean executeInDimension(final CommandSender sender, final String[] args, final int explicitDimension) {
        if (args.length == 0 || args.length > 8) return CommandSupport.usage(sender, this);
        final Player source = CommandSupport.senderPlayer(sender);
        final boolean byEntity = args.length <= 2;
        final boolean implicit = args.length == 1 || args.length == 3 || args.length == 5
                || (args.length >= 6 && "facing".equalsIgnoreCase(args[3]));
        final int offset = implicit ? 0 : 1;
        if (implicit && source == null) {
            return CommandSupport.error(sender, "You must specify a player when running /"
                    + name + " from the console.");
        }
        try {
            final List<Player> targets = implicit ? List.of(source) : CommandSupport.playerTargets(sender, args[0]);
            if (targets.isEmpty()) return CommandSupport.error(sender, "Player not found: " + args[0]);
            final Location origin = ExecuteCommand.commandOrigin(sender);
            final Location destination;
            final int dimension;
            final boolean rotate;
            final String description;
            if (byEntity) {
                final Player reference = one(sender, args[offset]);
                destination = reference.getLocation();
                if (destination == null || destination.getWorld() == null) {
                    return CommandSupport.error(sender, "Player " + reference.getName() + " has no valid location.");
                }
                dimension = ExecuteCommand.sourceDimension(reference);
                rotate = true;
                description = reference.getName();
            } else {
                destination = ExecuteCommand.commandPosition(source, origin, args, offset);
                dimension = explicitDimension >= 0 ? explicitDimension : ExecuteCommand.sourceDimension(source);
                final int tail = offset + 3;
                rotate = tail != args.length;
                if (rotate) {
                    if ("facing".equalsIgnoreCase(args[tail])) {
                        final float[] angles = facing(sender, source, origin, destination, args, tail + 1);
                        destination.setYaw(angles[0]);
                        destination.setPitch(angles[1]);
                    } else if (tail + 2 == args.length) {
                        destination.setYaw(angle(args[tail], origin, false));
                        destination.setPitch(angle(args[tail + 1], origin, true));
                    } else {
                        return CommandSupport.usage(sender, this);
                    }
                }
                description = format(destination.getX()) + ", " + format(destination.getY()) + ", "
                        + format(destination.getZ());
            }
            final double x = destination.getX(), y = destination.getY(), z = destination.getZ();
            if (!(x >= -30000000 && x < 30000000 && z >= -30000000 && z < 30000000
                    && y >= -100 && y <= 400) || !Float.isFinite(destination.getYaw())
                    || !Float.isFinite(destination.getPitch())) {
                return CommandSupport.error(sender, "Invalid position for teleport");
            }
            if (dimension < 0 || dimension > 2) return CommandSupport.error(sender, "Player dimension unavailable");

            int moved = 0;
            for (final Player selected : targets) {
                final Player target = CommandSupport.targetPlayer(selected);
                if (move(target, destination, dimension, rotate)) {
                    ++moved;
                } else {
                    CommandSupport.send(sender, "Teleport failed for " + target.getName() + ".");
                }
            }
            CommandResults.report(moved);
            if (moved == 0) return false;
            if (explicitDimension >= 0 && !byEntity) {
                CommandSupport.send(sender, "Teleported " + moved + " player(s) to "
                        + ExecuteCommand.dimensionName(dimension) + " at " + x + ", " + y + ", " + z);
            } else {
                final String who = targets.size() == 1 ? targets.getFirst().getName() : moved + " player(s)";
                CommandSupport.send(sender, "Teleported " + who + " to " + description);
            }
            return true;
        } catch (final IllegalArgumentException | IllegalStateException invalid) {
            return CommandSupport.error(sender, invalid.getMessage());
        }
    }

    private static Player one(final CommandSender sender, final String token) {
        final List<Player> candidates = CommandSupport.playerTargets(sender, token);
        if (candidates.isEmpty()) throw new IllegalArgumentException("Player not found: " + token);
        if (candidates.size() != 1) throw new IllegalArgumentException("Only one destination player is allowed");
        return CommandSupport.targetPlayer(candidates.getFirst());
    }

    private static float angle(final String token, final Location origin, final boolean pitch) {
        final boolean relative = token.startsWith("~");
        if (relative && origin == null) throw new IllegalArgumentException("Relative rotation requires a position source.");
        final Double amount = "~".equals(token) ? Double.valueOf(0)
                : CommandSupport.parseDouble(relative ? token.substring(1) : token);
        if (amount == null) throw new IllegalArgumentException("Invalid rotation: " + token);
        final double value = amount + (relative ? (pitch ? origin.getPitch() : origin.getYaw()) : 0.0);
        if (pitch) return (float) Math.max(-90.0, Math.min(90.0, value));
        double yaw = value % 360.0;
        return (float) (yaw >= 180 ? yaw - 360 : yaw < -180 ? yaw + 360 : yaw);
    }

    private static float[] facing(final CommandSender sender, final Player source, final Location origin,
                                  final Location destination, final String[] args, final int index) {
        final Location focus;
        if (index < args.length && "entity".equalsIgnoreCase(args[index])) {
            if (args.length < index + 2 || args.length > index + 3) {
                throw new IllegalArgumentException("Expected facing entity <target> [eyes|feet]");
            }
            final Player target = one(sender, args[index + 1]);
            focus = target.getLocation().clone();
            if (index + 2 < args.length) {
                final String anchor = args[index + 2];
                if ("eyes".equalsIgnoreCase(anchor)) focus.add(0, target.getEyeHeight(), 0);
                else if (!"feet".equalsIgnoreCase(anchor)) throw new IllegalArgumentException("Unknown anchor: " + anchor);
            }
        } else {
            if (args.length != index + 3) throw new IllegalArgumentException("Expected facing <x> <y> <z>");
            focus = ExecuteCommand.commandPosition(source, origin, args, index);
        }
        return ExecuteCommand.lookAngles(destination, ExecuteCommand.anchoredEyes(source) ? source.getEyeHeight() : 0,
                focus.getX(), focus.getY(), focus.getZ());
    }

    static boolean move(final Player target, final Location destination, final int dimension,
                        final boolean rotate) {
        if (target instanceof McPlayer player) {
            if (!player.isOnline()) return false;
            final World world = BukkitBridge.world(dimension);
            if (world == null) return false;
            // No pre-event rotation mutation. Cancellation must leave both the old
            // location and the old yaw/pitch intact, including for cross-world moves.
            final Location to = new Location(world, destination.getX(), destination.getY(), destination.getZ(),
                    rotate ? destination.getYaw() : player.getYaw(),
                    rotate ? destination.getPitch() : player.getPitch());
            return player.teleport(to, TeleportCause.COMMAND);
        }
        if (ExecuteCommand.sourceDimension(target) != dimension) return false;
        final Location pos = destination.clone();
        if (pos.getWorld() == null) pos.setWorld(target.getWorld());
        if (pos.getWorld() == null) return false;
        if (!rotate) {
            pos.setYaw(target.getYaw());
            pos.setPitch(target.getPitch());
        }
        return target.teleport(pos);
    }

    /** 坐标显示格式（3 位小数，去掉多余的 0，确定性输出便于对拍）。 */
    static String format(final double value) {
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
        if (args.length == 1 || args.length == 2) return CommandSupport.tabPlayerTargets(sender);
        int last = args.length - 2;
        if (last >= 0 && "facing".equalsIgnoreCase(args[last])) return List.of("entity");
        if (last >= 0 && "entity".equalsIgnoreCase(args[last])) return CommandSupport.tabPlayerTargets(sender);
        if (last >= 1 && "entity".equalsIgnoreCase(args[last - 1])) return List.of("eyes", "feet");
        if (args.length == 4 || args.length == 5) return List.of("facing");
        return List.of();
    }
}
