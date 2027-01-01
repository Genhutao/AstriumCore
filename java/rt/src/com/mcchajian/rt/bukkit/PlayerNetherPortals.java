package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.player.PlayerRegistry;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.PortalCreateEvent;
import static org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.NETHER_PORTAL;

/** Native code owns the search, compare-and-set, cooldown and movement. No reentrant teleports. */
public final class PlayerNetherPortals {
    private PlayerNetherPortals() {}

    private record Route(McPlayer player, Location from, McWorld destination) {
        boolean current() {
            if (!PlayerTeleports.live(player) || player.isSleeping() || player.getWorld() != from.getWorld()) return false;
            var now = player.getLocation();
            return from.getX() == now.getX() && from.getY() == now.getY() && from.getZ() == now.getZ();
        }

        boolean accepts(Location to) {
            return PlayerTeleports.valid(to) && to.getWorld() == destination &&
                    destination.getWorldBorder().isInside(to);
        }
    }

    private static Route begin(int actor, int from, int to) {
        McWorld.requireEntityThread();
        if ((from != 0 && from != 1) || to != 1 - from) return null;
        var player = PlayerRegistry.get(actor);
        var destination = BukkitBridge.world(to);
        if (player == null || destination == null || !PlayerTeleports.live(player) ||
                PlayerTeleports.transferring(player) || player.isSleeping() ||
                player.getWorld() != BukkitBridge.world(from)) return null;
        return new Route(player, player.getLocation(), destination);
    }

    /** Include the raw scaled Y even if the other dimension must later find a different safe height. */
    public static double[] search(int actor, int from, int to, double x, double y, double z) {
        Route route = begin(actor, from, to);
        if (route == null) return null;
        Location proposal = new Location(route.destination, x, y, z, route.from.getYaw(), route.from.getPitch());
        if (!PlayerTeleports.valid(proposal)) return null;
        route.player.teleporting = true;
        try {
            var event = new PlayerPortalEvent(route.player, route.from.clone(), proposal, NETHER_PORTAL,
                    to == 1 ? 16 : 128, true, 16);
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) plugins.call(event);
            Location target = event.getTo();
            if (event.isCancelled() || !route.current() || !route.accepts(target)) return null;
            return new double[]{target.getX(), target.getY(), target.getZ(), target.getYaw(),
                    Math.clamp(target.getPitch(), -90f, 90f), Math.clamp(event.getSearchRadius(), 0, 128),
                    Math.clamp(event.getCreationRadius(), 0, 32), event.getCanCreatePortal() ? 1 : 0};
        } finally {
            route.player.teleporting = false;
        }
    }

    /** Omit unchanged floor and clearance guard cells from the event. Native CAS still verifies them. */
    public static boolean create(int actor, int from, int to, int[] rows) {
        Route route = begin(actor, from, to);
        if (route == null || rows == null || rows.length == 0 || rows.length % 5 != 0 || rows.length > 64 * 5)
            return false;
        List<BlockState> edits = new ArrayList<>(rows.length / 5);
        var world = route.destination;
        var border = world.getWorldBorder();
        int gates = 0;
        for (int i = 0; i < rows.length; i += 5) {
            if (rows[i+3] == rows[i+4]) continue;
            var type = BukkitBridge.materialOfState(rows[i+4]);
            if (type == Material.NETHER_PORTAL) ++gates;
            else if (type != Material.OBSIDIAN) return false;
            int x = rows[i], y = rows[i+1], z = rows[i+2];
            if (y < world.getMinHeight() || y >= world.getMaxHeight()) return false;
            var state = new McBlockState(world, x, y, z, rows[i+4]);
            if (!border.isInside(state.getLocation())) return false;
            edits.add(state);
        }
        if (gates != 6) return false;
        route.player.teleporting = true;
        try {
            var event = new PortalCreateEvent(edits, world, route.player, PortalCreateEvent.CreateReason.NETHER_PAIR);
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) plugins.call(event);
            if (event.isCancelled() || !route.current()) return false;
            int count = 0;
            for (int i = 0; i < rows.length; i += 5) {
                if (rows[i+3] == rows[i+4]) continue;
                if (count >= edits.size() || !(edits.get(count++) instanceof McBlockState state) ||
                        !state.isPlaced() || state.getWorld() != world || state.getX() != rows[i] ||
                        state.getY() != rows[i+1] || state.getZ() != rows[i+2] || state.getStateId() != rows[i+4] ||
                        !border.isInside(state.getLocation())) return false;
            }
            return count == edits.size();
        } finally {
            route.player.teleporting = false;
        }
    }

    public static double[] exit(int actor, int from, int to, double x, double y, double z, float yaw, float pitch) {
        Route route = begin(actor, from, to);
        if (route == null) return null;
        Location proposal = new Location(route.destination, x, y, z, yaw, pitch);
        if (!route.accepts(proposal)) return null;
        route.player.teleporting = true;
        try {
            var event = new PlayerTeleportEvent(route.player, route.from.clone(), proposal, NETHER_PORTAL);
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) plugins.call(event);
            Location target = event.getTo();
            if (event.isCancelled() || !route.current() || !route.accepts(target) ||
                    target.getY() < route.destination.getMinHeight() ||
                    target.getY() >= route.destination.getMaxHeight()) return null;
            return new double[]{target.getX(), target.getY(), target.getZ(), target.getYaw(),
                    Math.clamp(target.getPitch(), -90f, 90f)};
        } finally {
            route.player.teleporting = false;
        }
    }
}
