package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /spawnpoint [player] [x y z]} —— 设置玩家重生点（{@code McPlayer} 的
 * Java 侧真实字段 {@code respawnLocation}，{@link Player#getRespawnLocation()} 读同一份）。
 *
 * <p>形态：{@code /spawnpoint}（自己在当前位置）、{@code /spawnpoint <player>}、
 * {@code /spawnpoint <x> <y> <z>}（自己在坐标）、{@code /spawnpoint <player> <x> <y> <z>}。
 *
 * <p>权限：{@code minecraft.command.spawnpoint}（默认 OP）。
 */
public final class SpawnPointCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "spawnpoint";
    }

    @Override
    public String permission() {
        return "minecraft.command.spawnpoint";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/spawnpoint [player] [x y z]";
    }

    @Override
    public String description() {
        return "设置玩家重生点";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        final Player self = CommandSupport.senderPlayer(sender);
        Player target;
        int coordinateOffset;
        if (args.length == 0) {
            if (self == null) {
                return CommandSupport.error(sender,
                        "You must specify a player when running /" + name() + " from the console.");
            }
            target = self;
            coordinateOffset = -1;
        } else if (args.length == 1) {
            target = CommandSupport.onlinePlayer(sender, args[0]);
            if (target == null) {
                return CommandSupport.error(sender, "Player not found: " + args[0]);
            }
            coordinateOffset = -1;
        } else if (args.length == 3) {
            if (self == null) {
                return CommandSupport.error(sender,
                        "You must specify a player when running /" + name() + " from the console.");
            }
            target = self;
            coordinateOffset = 0;
        } else if (args.length == 4) {
            target = CommandSupport.onlinePlayer(sender, args[0]);
            if (target == null) {
                return CommandSupport.error(sender, "Player not found: " + args[0]);
            }
            coordinateOffset = 1;
        } else {
            return CommandSupport.usage(sender, this);
        }

        final Location location;
        if (coordinateOffset < 0) {
            location = target.getLocation();
            if (location == null) {
                return CommandSupport.error(sender, "Player " + target.getName()
                        + " has no valid location.");
            }
        } else {
            final Double x = CommandSupport.parseDouble(args[coordinateOffset]);
            final Double y = CommandSupport.parseDouble(args[coordinateOffset + 1]);
            final Double z = CommandSupport.parseDouble(args[coordinateOffset + 2]);
            if (x == null || y == null || z == null) {
                final String bad = (x == null) ? args[coordinateOffset]
                        : ((y == null) ? args[coordinateOffset + 1] : args[coordinateOffset + 2]);
                return CommandSupport.error(sender, "Invalid coordinate: " + bad);
            }
            location = new Location(target.getWorld(), x.doubleValue(), y.doubleValue(),
                    z.doubleValue());
        }
        target.setRespawnLocation(location);
        CommandSupport.send(sender, "Set spawn point for " + target.getName() + " to "
                + location.getBlockX() + ", " + location.getBlockY() + ", "
                + location.getBlockZ());
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return CommandSupport.tabPlayers(sender);
        }
        return List.of();
    }
}
