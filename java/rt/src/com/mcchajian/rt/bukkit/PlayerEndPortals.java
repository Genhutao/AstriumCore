package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.player.PlayerRegistry;
import org.bukkit.Location;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import static org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.END_PORTAL;

/** The End exit is a live transfer. Do not invoke the death or anchor debit path. */
public final class PlayerEndPortals {
    private PlayerEndPortals() {}

    private static boolean current(McPlayer player, Location from) {
        if (!PlayerTeleports.live(player) || player.isSleeping() || player.getWorld() != from.getWorld()) return false;
        Location here = player.getLocation();
        return here.getX() == from.getX() && here.getY() == from.getY() && here.getZ() == from.getZ();
    }

    private static boolean valid(Location at, boolean entering) {
        if (!PlayerTeleports.valid(at)) return false;
        var world = (McWorld) at.getWorld();
        return (world.dimensionId() == 2) == entering && at.getY() >= world.getMinHeight() &&
                at.getY() + 1.8 <= world.getMaxHeight() && Math.abs(at.getX()) < 29999999 &&
                Math.abs(at.getZ()) < 29999999 && world.getWorldBorder().isInside(at);
    }

    private static boolean samePoint(Location a, Location b) {
        return a.getWorld() == b.getWorld() && a.getX() == b.getX() && a.getY() == b.getY() && a.getZ() == b.getZ();
    }

    public static double[] travel(int actor, int dimension, boolean available, double x, double y, double z) {
        McWorld.requireEntityThread();
        if (dimension != 0 && dimension != 2) return null;
        final var player = PlayerRegistry.get(actor);
        if (player == null || player.getWorld() != BukkitBridge.world(dimension) || player.isSleeping() ||
                PlayerTeleports.transferring(player) || !PlayerTeleports.live(player)) return null;
        final var from = player.getLocation();
        final boolean entering = dimension == 0;
        final var fallback = available ? new Location(BukkitBridge.world(entering ? 2 : 0),
                x, y, z, from.getYaw(), from.getPitch()) : null;
        final var plugins = BukkitBridge.pluginManager();
        player.teleporting = true;
        try {
            var chosen = fallback;
            boolean bed = false, anchor = false, missing = false;
            if (!entering && player.personalSpawn() != null) {
                var point = PlayerRespawnPoints.select(player, fallback, false);
                if (!point.missing() && valid(point.location(), false) &&
                        (point.bed() || point.anchor() != null ||
                                PlayerFooting.clearArrival(point.dimension(), point.location()))) {
                    chosen = point.location();
                    bed = point.bed();
                    anchor = point.anchor() != null;
                } else missing = true;
            }
            if (chosen == null || !current(player, from)) return null;
            var portal = new PlayerPortalEvent(player, from.clone(), chosen.clone(), END_PORTAL, 0, entering, 0);
            if (plugins != null) plugins.call(portal);
            var proposal = portal.getTo();
            if (portal.isCancelled() || !current(player, from) || !valid(proposal, entering)) return null;
            var teleport = new PlayerTeleportEvent(player, from.clone(), proposal.clone(), END_PORTAL);
            if (plugins != null) plugins.call(teleport);
            var target = teleport.getTo();
            if (teleport.isCancelled() || !current(player, from) || !valid(target, entering)) return null;
            if (!entering) {
                final boolean original = samePoint(chosen, target);
                var event = new PlayerRespawnEvent(player, target.clone(), bed && original, anchor && original,
                        missing, PlayerRespawnEvent.RespawnReason.END_PORTAL);
                if (plugins != null) plugins.call(event);
                target = event.getRespawnLocation();
                if (!current(player, from) || !valid(target, false)) return null;
                // Re-read both bed halves / the charge after synchronous listeners. A
                // concurrent player may have depleted the anchor or blocked the exit.
                if ((bed || anchor) && samePoint(target, chosen)) {
                    var check = PlayerRespawnPoints.select(player, null, false);
                    if (check.location() == null || check.bed() != bed || (check.anchor() != null) != anchor ||
                            !samePoint(check.location(), target)) return null;
                }
            }
            return new double[]{target.getX(), target.getY(), target.getZ(), target.getYaw(),
                    Math.clamp(target.getPitch(), -90f, 90f), ((McWorld) target.getWorld()).dimensionId()};
        } finally {
            player.teleporting = false;
        }
    }
}
