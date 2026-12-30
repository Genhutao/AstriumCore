package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/**
 * Player mount transactions share the Bukkit relationship graph and the network
 * passenger table. Other vehicle types have no network publisher yet.
 */
public final class RideCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "ride";
    }

    @Override
    public String permission() {
        return "minecraft.command.ride";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/ride <target> mount <vehicle> | /ride <target> dismount";
    }

    @Override
    public String description() {
        return "让玩家骑上/离开载体（真实乘客状态 + 0x69 Set Passengers）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 2 || args.length > 3) {
            return CommandSupport.usage(sender, this);
        }
        final String action = CommandSupport.lower(args[1]);
        if ("mount".equals(action)) {
            if (args.length != 3) {
                return CommandSupport.usage(sender, this);
            }
            final Player target = resolvePlayer(sender, args[0], "target");
            if (target == null) {
                return false;
            }
            final Player vehicle = resolvePlayer(sender, args[2], "vehicle");
            if (vehicle == null) {
                return false;
            }
            return mount(sender, target, vehicle);
        }
        if ("dismount".equals(action)) {
            if (args.length != 2) {
                return CommandSupport.usage(sender, this);
            }
            final Player target = resolvePlayer(sender, args[0], "target");
            if (target == null) {
                return false;
            }
            return dismount(sender, target);
        }
        return CommandSupport.error(sender, "Unknown ride action: " + args[1]
                + " (expected mount|dismount)");
    }

    private static boolean mount(final CommandSender sender, final Player target,
                                 final Player vehicle) {
        if (CommandSupport.samePlayer(target, vehicle)) {
            return CommandSupport.error(sender, "A player cannot ride themselves: " + target.getName());
        }
        if (target.getWorld() != vehicle.getWorld()) {
            return CommandSupport.error(sender, "Cannot mount players in different worlds");
        }
        if (target.getVehicle() == vehicle) {
            return CommandSupport.error(sender, target.getName() + " is already riding " + vehicle.getName());
        }
        // The carrier validates capacity and cycles before detaching an existing ride.
        if (!vehicle.addPassenger(target)) {
            return CommandSupport.error(sender, "Unable to mount " + target.getName()
                    + " on " + vehicle.getName());
        }
        CommandSupport.send(sender, "Mounted " + target.getName() + " on " + vehicle.getName());
        return true;
    }

    private static boolean dismount(final CommandSender sender, final Player target) {
        if (!target.leaveVehicle()) {
            return CommandSupport.error(sender, target.getName() + " is not riding anything");
        }
        CommandSupport.send(sender, "Dismounted " + target.getName());
        return true;
    }

    static List<Player> related(final Player source, final boolean vehicle) {
        if (source == null) return List.of();
        final Player actor = CommandSupport.targetPlayer(source);
        if (!actor.isOnline()) return List.of();
        if (vehicle) {
            final Player target = relatedPlayer(actor, actor.getVehicle());
            return target == null ? List.of() : List.of(target);
        }
        final List<Player> targets = new ArrayList<>();
        for (final Entity entity : actor.getPassengers()) {
            final Player target = relatedPlayer(actor, entity);
            if (target != null) targets.add(target);
        }
        return targets;
    }

    private static Player relatedPlayer(final Player actor, final Entity entity) {
        if (!(entity instanceof Player player)) return null;
        final Player target = CommandSupport.targetPlayer(player);
        return target != actor && target.isOnline() && target.getWorld() == actor.getWorld() ? target : null;
    }

    private static Player resolvePlayer(final CommandSender sender, final String token, final String role) {
        try {
            final List<Player> targets = CommandSupport.playerTargets(sender, token);
            if (targets.size() > 1) {
                CommandSupport.error(sender, "Selector " + token + " matched " + targets.size()
                        + " players; /ride " + role + " requires exactly one");
            } else if (targets.isEmpty() || !targets.get(0).isOnline()) {
                CommandSupport.error(sender, token.startsWith("@")
                        ? "No player was found matching " + token
                        : "Player not found: " + token + " (only online players can be ride " + role + ")");
            } else {
                return CommandSupport.targetPlayer(targets.get(0));
            }
        } catch (IllegalArgumentException ex) {
            CommandSupport.error(sender, ex.getMessage());
        }
        return null;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 2) {
            final Player self = CommandSupport.senderPlayer(sender);
            if (self != null && self.getVehicle() != null) {
                return List.of("dismount", "mount");
            }
            return List.of("mount", "dismount");
        }
        if (args.length == 3 && "mount".equalsIgnoreCase(args[1])) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        return List.of();
    }
}
