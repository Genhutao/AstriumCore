package com.mcchajian.rt.bukkit;

import com.destroystokyo.paper.event.player.PlayerSetSpawnEvent;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.event.player.PlayerSpawnChangeEvent;
import org.bukkit.event.player.PlayerSpawnChangeEvent.Cause;

/** Player-specific respawn selection. All plugin-facing operations run on the primary thread. */
public final class PlayerRespawnPoints {
    private PlayerRespawnPoints() {}

    // Only runtime-owned handles name live stores. A detached unit player may still
    // have a single local world when no Bukkit runtime has been installed.
    static org.bukkit.World worldFor(McPlayer player, int dimension) {
        final var attached = BukkitBridge.world(dimension);
        if (attached != null) return attached;
        if (dimension == 0 && BukkitBridge.world() == null) return player.getWorld();
        throw new IllegalArgumentException("Spawn dimension is not attached");
    }

    static int dimensionOf(McPlayer player, Location at) {
        if (at == null) return 0;
        final var world = at.getWorld();
        if (world instanceof McWorld runtime && BukkitBridge.world(runtime.dimensionId()) == runtime) {
            return runtime.dimensionId();
        }
        if (world != null && BukkitBridge.world() == null && world == player.getWorld()) return 0;
        throw new IllegalArgumentException("Spawn world is not attached");
    }

    public static boolean change(McPlayer player, Location location, boolean forced, int dimension,
                                 Cause cause) {
        final var plugins = BukkitBridge.pluginManager();
        if (plugins != null && !org.bukkit.Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Player spawn changes must run on the primary thread");
        }
        final var proposed = location == null ? null : location.clone();
        if (proposed != null) {
            // The command's execution cursor need not share the player's world.
            if (cause == Cause.COMMAND) proposed.setWorld(worldFor(player, dimension));
            if (dimensionOf(player, proposed) != dimension) {
                throw new IllegalArgumentException("Spawn dimension does not match location");
            }
        }
        final var event = new PlayerSpawnChangeEvent(player, proposed, forced, cause);
        if (plugins != null) plugins.call(event);
        if (event.isCancelled()) return false;
        final boolean notify = cause == Cause.BED || cause == Cause.RESPAWN_ANCHOR;
        final var paperCause = cause == Cause.RESET ? PlayerSetSpawnEvent.Cause.PLAYER_RESPAWN
                : PlayerSetSpawnEvent.Cause.valueOf(cause.name());
        final var paper = new PlayerSetSpawnEvent(player, paperCause, event.getNewSpawn(),
                event.isForced(), notify, notify ? Component.text("Respawn point set") : null);
        if (plugins != null) plugins.call(paper);
        if (paper.isCancelled()) return false;
        final var target = paper.getLocation();
        final int targetDimension;
        try {
            targetDimension = dimensionOf(player, target);
        } catch (IllegalArgumentException detached) {
            return false;
        }
        player.applyPersonalRespawn(target, paper.isForced(), targetDimension);
        if (paper.willNotifyPlayer() && paper.getNotification() != null) {
            player.sendMessage(paper.getNotification());
        }
        return true;
    }

    private record Block(int state, String name, String raw) {
        String prop(String key) {
            final int start = raw.indexOf(key + "=");
            if (start < 0) return "";
            final int value = start + key.length() + 1;
            int end = raw.indexOf(',', value);
            if (end < 0) end = raw.indexOf(']', value);
            return end > value ? raw.substring(value, end) : "";
        }

        boolean charged() {
            return switch (prop("charges")) {
                case "1", "2", "3", "4" -> true;
                default -> false;
            };
        }
    }

    private static Block block(int state) {
        if (state < 0 || state >= com.mcchajian.rt.BlockRegistry.STATE_COUNT) return null;
        final String raw = com.mcchajian.rt.BlockStateCatalog.canonical(state);
        if (raw == null || raw.isEmpty()) return null;
        final int end = raw.indexOf('[');
        String name = end < 0 ? raw : raw.substring(0, end);
        if (name.startsWith("minecraft:")) name = name.substring(10);
        return new Block(state, name, raw);
    }

    private static Block read(int dim, int x, int y, int z) {
        return block(NativeBridge.worldStateInDimension(dim, x, y, z));
    }

    record Bed(int x, int y, int z, int dx, int dz, boolean occupied, int headState, int footState) {}

    private record BedCheck(Bed bed, boolean unavailable) {
        static final BedCheck MISSING = new BedCheck(null, false);
        static final BedCheck UNLOADED = new BedCheck(null, true);
    }

    static Bed bedAt(int x, int y, int z) {
        return bed(read(0, x, y, z), x, y, z).bed;
    }

    /** Accept a click on either half. Both parts must agree on color, facing and position. */
    private static BedCheck bed(Block part, int x, int y, int z) {
        if (part == null || !part.name.endsWith("_bed")) return BedCheck.MISSING;
        final String facing = part.prop("facing");
        final int dx = facing.equals("east") ? 1 : facing.equals("west") ? -1 : 0;
        final int dz = facing.equals("south") ? 1 : facing.equals("north") ? -1 : 0;
        if (dx == 0 && dz == 0) return BedCheck.MISSING;
        final boolean head = part.prop("part").equals("head");
        if (!head && !part.prop("part").equals("foot")) return BedCheck.MISSING;
        int otherState = NativeBridge.worldStateInDimension(0, head ? x - dx : x + dx, y, head ? z - dz : z + dz);
        if (otherState < 0) return BedCheck.UNLOADED;
        final var other = block(otherState);
        if (other == null || !part.name.equals(other.name) || !facing.equals(other.prop("facing"))
                || !other.prop("part").equals(head ? "foot" : "head")) return BedCheck.MISSING;
        return new BedCheck(new Bed(head ? x : x + dx, y, head ? z : z + dz, dx, dz,
                "true".equals(part.prop("occupied")) || "true".equals(other.prop("occupied")),
                head ? part.state : other.state, head ? other.state : part.state), false);
    }

    /** 0 continues regular item placement, 1 consumes the action, 2 also resends inventory. */
    public static int use(McPlayer player, int dim, int x, int y, int z,
                          int hand, int state, boolean sneaking) {
        if (player.getHealth() <= 0 || player.getGameMode() == GameMode.SPECTATOR ||
                (hand != 0 && hand != 1) || NativeBridge.playerDimension(player.getEntityId()) != dim ||
                NativeBridge.worldStateInDimension(dim, x, y, z) != state) return 1;
        final var hit = block(state);
        if (hit == null) return 1;
        final var inventory = (PlayerInventoryImpl) player.getInventory();
        if (hit.name.equals("respawn_anchor")) {
            if (!hit.prop("charges").equals("4")) {
                final int result = inventory.tryChargeRespawnAnchor(hand,
                        player.getGameMode() == GameMode.CREATIVE, sneaking, dim, x, y, z, state);
                if (result >= 0) return result;
            } else if (sneaking) return 0;
            if (dim != 1 || !hit.charged()) return 1;
            change(player, new Location(worldFor(player, dim), x, y, z), false, dim, Cause.RESPAWN_ANCHOR);
        } else if (dim == 0) {
            if (sneaking) return 0;
            final var bed = bed(hit, x, y, z).bed;
            if (bed == null || bed.occupied) return 1;
            player.sleep.enter(bed, false, true);
        }
        return 1;
    }

    static Location stand(Location source, int dimension, int x, int y, int z) {
        return PlayerFooting.stand(source, dimension, x, y, z);
    }

    private static final int[][] ANCHOR_RING = {
            {0, -1}, {-1, 0}, {0, 1}, {1, 0}, {-1, -1}, {1, -1}, {-1, 1}, {1, 1}
    };
    private static final int[] HEIGHTS = {0, -1, 1};
    // In bed-local coordinates the head is (0,0), foot (-1,0).
    // Follow the ten positions around the perimeter before trying either mattress.
    private static final int[][] BED_RING = {
            {0, 1}, {-1, 1}, {-2, 1}, {-2, 0}, {-2, -1},
            {-1, -1}, {0, -1}, {1, -1}, {1, 0}, {1, 1}
    };

    static Location exit(Location source, int dim, Bed bed) {
        int y = source.getBlockY();
        if (bed == null) {
            int x = source.getBlockX(), z = source.getBlockZ();
            for (int height : HEIGHTS) for (int[] delta : ANCHOR_RING) {
                var result = stand(source, dim, x + delta[0], y + height, z + delta[1]);
                if (result != null) return result;
            }
            return stand(source, dim, x, y + 1, z);
        }
        int sx = -bed.dz, sz = bed.dx;
        double yaw = Math.toRadians(source.getYaw());
        if (-Math.sin(yaw) * sx + Math.cos(yaw) * sz > 1e-7) {
            sx = -sx;
            sz = -sz;
        }
        for (int layer = 0; layer <= 1; ++layer) {
            if (layer == 1) {
                final var below = read(dim, bed.x, y - 1, bed.z);
                if (below == null || !below.name.endsWith("_bed")) break;
            }
            for (int[] offset : BED_RING) {
                var result = stand(source, dim, bed.x + offset[0] * bed.dx + offset[1] * sx, y - layer,
                        bed.z + offset[0] * bed.dz + offset[1] * sz);
                if (result != null) return result;
            }
        }
        var head = stand(source, dim, bed.x, y, bed.z);
        return head != null ? head : stand(source, dim, bed.x - bed.dx, y, bed.z - bed.dz);
    }

    /** Respawns face the chosen block. Forced locations and plugin edits keep their requested angles. */
    private static void facePoint(Location target, Location point) {
        double dx = point.getBlockX() + .5 - target.getX();
        double dz = point.getBlockZ() + .5 - target.getZ();
        double yaw = Math.toDegrees(Math.atan2(dz, dx)) - 90;
        target.setYaw((float) (yaw < -180 ? yaw + 360 : yaw));
    }

    public record Selection(Location location, int dimension, boolean bed, boolean missing,
                            Location anchor, int anchorState) {
        /** Charge only the actual destination after listeners have finished. */
        public boolean commit(Location target) {
            if (anchor == null || target.getWorld() != location.getWorld()
                    || target.getX() != location.getX() || target.getY() != location.getY()
                    || target.getZ() != location.getZ()) return true;
            return NativeBridge.worldAdjustRespawnAnchor(dimension, anchor.getBlockX(), anchor.getBlockY(),
                    anchor.getBlockZ(), anchorState, -1) >= 0;
        }
    }

    /** A negative exit search can only invalidate a spawn after seeing its entire perimeter. */
    private static boolean perimeterLoaded(int dimension, int x, int z, Bed bed) {
        final int headX = bed == null ? x : bed.x, headZ = bed == null ? z : bed.z;
        final int footX = bed == null ? x : headX - bed.dx, footZ = bed == null ? z : headZ - bed.dz;
        int minX = (Math.min(headX, footX) - 1) >> 4, maxX = (Math.max(headX, footX) + 1) >> 4;
        int minZ = (Math.min(headZ, footZ) - 1) >> 4, maxZ = (Math.max(headZ, footZ) + 1) >> 4;
        for (int cx = minX; cx <= maxX; ++cx) for (int cz = minZ; cz <= maxZ; ++cz) {
            if (!NativeBridge.worldChunkLoadedInDimension(dimension, cx, cz)) return false;
        }
        return true;
    }

    public static Selection select(McPlayer player, Location worldSpawn) {
        return select(player, worldSpawn, true);
    }

    /** Only look up existing terrain around a saved bed or anchor. A cold store
     * after a restart must not turn a valid personal spawn into a missing one. */
    private static void restoreArea(int dim, int x, int z) {
        for (int cx = (x - 2) >> 4; cx <= (x + 2) >> 4; ++cx) {
            for (int cz = (z - 2) >> 4; cz <= (z + 2) >> 4; ++cz) {
                if (cx < -1875000 || cx >= 1875000 || cz < -1875000 || cz >= 1875000) continue;
                if (!NativeBridge.worldChunkLoadedInDimension(dim, cx, cz)) {
                    NativeBridge.worldLoadChunk(dim, cx, cz, false);
                }
            }
        }
    }

    /** An End transfer is only a proposal. Cancellation or a rejected route
     * must not erase the stored spawn or spend an anchor charge. */
    static Selection select(McPlayer player, Location worldSpawn, boolean resetMissing) {
        final var saved = player.personalSpawn();
        if (saved == null) return new Selection(worldSpawn, 0, false, false, null, -1);
        final Location source = saved.location();
        final int dim = saved.dimension();
        if (saved.forced()) {
            return new Selection(source, dim, false, false, null, -1);
        }
        final int x = source.getBlockX(), y = source.getBlockY(), z = source.getBlockZ();
        // Normal death intentionally probes only resident terrain. On an
        // End return the player can have spent a full restart in another world.
        if (!resetMissing) restoreArea(dim, x, z);
        final int state = NativeBridge.worldStateInDimension(dim, x, y, z);
        if (state < 0) {
            // No evidence of breakage. Keep the point if the world is not currently loaded.
            return new Selection(worldSpawn, 0, false, true, null, -1);
        }
        final var hit = block(state);
        final var check = dim == 0 ? bed(hit, x, y, z) : BedCheck.MISSING;
        if (check.unavailable) return new Selection(worldSpawn, 0, false, true, null, -1);
        final var bed = check.bed;
        final boolean anchor = dim == 1 && hit != null && hit.name.equals("respawn_anchor") && hit.charged();
        if (anchor || bed != null) {
            final var target = exit(source, dim, bed);
            if (target != null) {
                facePoint(target, source);
                return new Selection(target, dim, bed != null, false, anchor ? source : null, anchor ? state : -1);
            }
            if (!perimeterLoaded(dim, x, z, bed)) {
                return new Selection(worldSpawn, 0, false, true, null, -1);
            }
        }
        if (resetMissing) change(player, null, false, 0, Cause.RESET);
        return new Selection(worldSpawn, 0, false, true, null, -1);
    }
}
