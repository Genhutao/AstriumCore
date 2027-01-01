package com.mcchajian.rt.bukkit;

import com.destroystokyo.paper.event.entity.EndermanAttackPlayerEvent;
import com.destroystokyo.paper.event.entity.EndermanEscapeEvent;
import com.destroystokyo.paper.event.entity.EndermanEscapeEvent.Reason;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.player.PlayerRegistry;
import java.util.HashSet;
import java.util.Set;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Tag;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.event.entity.EntityTargetEvent.TargetReason;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.EntityTeleportEvent;

/** The host owns sight tests, attack state and collision checks. Listeners only edit a proposed action. */
public final class EndermanActions {
    private EndermanActions() {}

    private static final Set<Integer> TELEPORTING = new HashSet<>();
    private static final Set<Integer> TARGETING = new HashSet<>();

    private static Enderman lookup(int dimension, int wire) {
        if (dimension < 0 || dimension > 2 || wire <= 0) return null;
        var world = BukkitBridge.world(dimension);
        return MobViews.byUuid(world, WireEntityUuid.MOB.encode(wire)) instanceof Enderman mob &&
                mob.isValid() && !mob.isDead() ? mob : null;
    }

    private static boolean player(McPlayer actor, McWorld world) {
        return actor != null && actor.getWorld() == world && actor.isOnline() && !actor.isDead() &&
                actor.getHealth() > 0 && !actor.isInvulnerable() && !PlayerTeleports.transferring(actor) &&
                actor.getGameMode() != GameMode.CREATIVE && actor.getGameMode() != GameMode.SPECTATOR &&
                PlayerRegistry.get(actor.getNetworkEntityId()) == actor;
    }

    /** The geometric gaze and occlusion check has already passed when entering this method. */
    public static int stare(int dimension, int wire, int playerWire) {
        McWorld.requireEntityThread();
        var mob = lookup(dimension, wire);
        if (mob == null || !(mob.getWorld() instanceof McWorld world)) return 0;
        var viewer = PlayerRegistry.get(playerWire);
        if (!player(viewer, world) || !TARGETING.add(wire)) return 0;
        try {
            var helmet = viewer.getInventory().getHelmet();
            boolean disguised = helmet != null && Tag.ITEMS_GAZE_DISGUISE_EQUIPMENT.isTagged(helmet.getType());
            var plugins = BukkitBridge.pluginManager();
            if (plugins == null) return disguised ? 0 : playerWire;
            // Paper exposes the initial veto to listeners so they may explicitly lift a disguise.
            var stare = new EndermanAttackPlayerEvent(mob, viewer);
            stare.setCancelled(disguised);
            plugins.call(stare);
            if (stare.isCancelled() || !mob.isValid() || !player(viewer, world)) return 0;
            var target = new EntityTargetLivingEntityEvent(mob, viewer, TargetReason.CLOSEST_PLAYER);
            plugins.call(target);
            return !target.isCancelled() && mob.isValid() && player(viewer, world) &&
                    target.getTarget() instanceof McPlayer next && player(next, world) ? next.getNetworkEntityId() : 0;
        } finally {
            TARGETING.remove(wire);
        }
    }

    static Reason reason(int code) {
        return switch (code) {
            case 0 -> Reason.INDIRECT;
            case 1 -> Reason.STARE;
            case 2 -> null; // Approach and direct Bukkit teleport do not constitute an escape.
            case 3 -> Reason.DROWN;
            case 4 -> Reason.RUNAWAY;
            case 5 -> Reason.CRITICAL_HIT;
            default -> throw new IllegalArgumentException("Unsupported Enderman escape " + code);
        };
    }

    static boolean validCoordinates(double x, double y, double z) {
        return Math.abs(x) <= 30_000_000 && Math.abs(z) <= 30_000_000 && Double.isFinite(y);
    }

    private static boolean usable(Location to, McWorld world) {
        return to != null && to.getWorld() == world && validCoordinates(to.getX(), to.getY(), to.getZ()) &&
                to.getY() >= world.getMinHeight() && to.getY() < world.getMaxHeight() &&
                world.isChunkLoaded(to.getBlockX() >> 4, to.getBlockZ() >> 4) && world.getWorldBorder().isInside(to);
    }

    public static double[] teleport(int dimension, int wire, int code, double x, double y, double z) {
        McWorld.requireEntityThread();
        if (code < 0 || code > 5 || !validCoordinates(x, y, z)) return null;
        var mob = lookup(dimension, wire);
        if (mob == null || !(mob.getWorld() instanceof McWorld world) || !TELEPORTING.add(wire)) return null;
        try {
            var from = mob.getLocation();
            var to = new Location(world, x, y, z, from.getYaw(), from.getPitch());
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) {
                var reason = reason(code);
                if (reason != null) {
                    var escape = new EndermanEscapeEvent(mob, reason);
                    plugins.call(escape);
                    if (escape.isCancelled() || !mob.isValid()) return null;
                }
                var move = new EntityTeleportEvent(mob, from.clone(), to);
                plugins.call(move);
                if (move.isCancelled() || !mob.isValid()) return null;
                to = move.getTo();
            }
            if (!usable(to, world) || !mob.isValid() || mob.isDead() || mob.getWorld() != world) return null;
            var now = mob.getLocation();
            if (from.getX() != now.getX() || from.getY() != now.getY() || from.getZ() != now.getZ()) return null;
            return new double[]{to.getX(), to.getY(), to.getZ()};
        } finally {
            TELEPORTING.remove(wire);
        }
    }

    public static boolean perform(Enderman mob, int op, Object value) {
        McWorld.requireEntityThread();
        if (!mob.isValid() || mob.isDead() || !(mob.getWorld() instanceof McWorld world)) return false;
        int wire = mob.getEntityId();
        if (op >= 2 && TELEPORTING.contains(wire)) return false;
        int argument = 0;
        if (op < 2) argument = Boolean.TRUE.equals(value) ? 1 : 0;
        if (op == 3) {
            if (!(value instanceof Entity target)) throw new IllegalArgumentException("Expected teleport target");
            if (target.getWorld() != world || target == mob || !target.isValid() || target.isDead()) return false;
            if (target instanceof McPlayer player) {
                if (PlayerRegistry.get(player.getNetworkEntityId()) != player ||
                        !player.isOnline() || PlayerTeleports.transferring(player)) return false;
                argument = player.getNetworkEntityId();
            } else {
                argument = WireEntityUuid.MOB.decode(target.getUniqueId());
                if (argument <= 0 || MobViews.byUuid(world, target.getUniqueId()) != target) return false;
            }
        }
        try {
            return NativeBridge.endermanAction(wire, op, argument);
        } catch (UnsatisfiedLinkError olderHost) {
            return false;
        }
    }
}
