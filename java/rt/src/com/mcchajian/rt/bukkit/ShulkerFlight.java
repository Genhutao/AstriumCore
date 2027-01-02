package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.player.PlayerRegistry;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Shulker;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.entity.LivingEntity;
import org.bukkit.util.Vector;

/** Live control of a host bullet. A removed projectile cannot edit its former target. */
public final class ShulkerFlight {
    private static final BlockFace[] DIRECTIONS = {BlockFace.DOWN, BlockFace.UP,
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.WEST, BlockFace.EAST};

    private ShulkerFlight() {}

    private static boolean usable(Location location, McWorld world) {
        return location != null && location.getWorld() == world &&
                EndermanActions.validCoordinates(location.getX(), location.getY(), location.getZ()) &&
                location.getY() >= world.getMinHeight() && location.getY() < world.getMaxHeight() &&
                world.isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4) &&
                world.getWorldBorder().isInside(location);
    }

    /** A listener can cancel or pick another block. Native code rechecks
     * the support, occupancy, loaded chunks and range after this callback. */
    public static int[] teleport(int dimension, int wire, int x, int y, int z) {
        McWorld.requireEntityThread();
        var world = BukkitBridge.world(dimension);
        if (world == null || !(MobViews.byWire(world, wire) instanceof Shulker mob)
                || !mob.isValid() || mob.isDead()) return null;
        var from = mob.getLocation();
        var to = new Location(world, x + .5, y, z + .5, from.getYaw(), from.getPitch());
        if (!usable(to, world)) return null;
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) {
            var move = new EntityTeleportEvent(mob, from.clone(), to);
            plugins.call(move);
            if (move.isCancelled() || !mob.isValid() || mob.isDead()) return null;
            to = move.getTo();
        }
        if (!usable(to, world) || mob.getWorld() != world) return null;
        var now = mob.getLocation();
        if (from.getX() != now.getX() || from.getY() != now.getY() || from.getZ() != now.getZ()) return null;
        int tx = to.getBlockX(), ty = to.getBlockY(), tz = to.getBlockZ();
        return usable(new Location(world, tx + .5, ty, tz + .5), world) ? new int[]{tx, ty, tz} : null;
    }

    static boolean accepts(String method) {
        return switch (method) {
            case "getTarget", "setTarget", "getTargetDelta", "setTargetDelta", "getFlightSteps",
                    "setFlightSteps", "getCurrentMovementDirection", "setCurrentMovementDirection" -> true;
            default -> false;
        };
    }

    private static LivingEntity lookup(McWorld world, int id) {
        if (id <= 0) return null;
        LivingEntity target = PlayerRegistry.get(id);
        if (target == null) target = MobViews.byWire(world, id);
        return target != null && target.getWorld() == world && target.isValid() && !target.isDead() ? target : null;
    }

    private static void edit(int wire, int operation, double... values) {
        if (!NativeBridge.worldFireballAction(wire, operation, values))
            throw new IllegalArgumentException("Invalid shulker bullet target or flight parameters");
    }

    static Object invoke(McWorld world, int wire, String name, Object[] args) {
        McWorld.requireEntityThread();
        var data = NativeBridge.worldShulkerFlight(wire);
        if (data == null || data.length != 6) throw new IllegalStateException("Shulker bullet has expired");
        switch (name) {
            case "getTarget": return lookup(world, (int)data[0]);
            case "setTarget":
                if (args[0] == null) edit(wire, 5, 0);
                else if (args[0] instanceof LivingEntity mob && lookup(world, mob.getEntityId()) == mob)
                    edit(wire, 5, mob.getEntityId());
                else throw new IllegalArgumentException("Expected a live target in the same world");
                return null;
            case "getTargetDelta": return new Vector(data[1], data[2], data[3]);
            case "setTargetDelta":
                if (!(args[0] instanceof Vector delta)) throw new IllegalArgumentException("Missing target delta");
                edit(wire, 6, delta.getX(), delta.getY(), delta.getZ());
                return null;
            case "getCurrentMovementDirection": return data[4] < 0 ? null : DIRECTIONS[(int)data[4]];
            case "setCurrentMovementDirection":
                if (args[0] == null) edit(wire, 7, -1);
                else {
                    int direction = java.util.Arrays.asList(DIRECTIONS).indexOf(args[0]);
                    if (direction < 0) throw new IllegalArgumentException("A cardinal direction is required");
                    edit(wire, 7, direction);
                }
                return null;
            case "getFlightSteps": return (int)data[5];
            case "setFlightSteps": edit(wire, 8, (Integer)args[0]); return null;
            default: throw new UnsupportedOperationException(name);
        }
    }
}
