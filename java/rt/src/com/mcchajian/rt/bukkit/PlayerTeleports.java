package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.player.PlayerRegistry;
import io.papermc.paper.entity.TeleportFlag;
import io.papermc.paper.entity.TeleportFlag.Relative;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;

/** A teleport is proposed on the host thread. Across worlds, the connection
 * publishes the new world and sent chunks before the completion event. */
public final class PlayerTeleports {
    private PlayerTeleports() {}

    private record Arrival(McPlayer player, int from, int to) {}
    private record Transfer(int dimension, long expires, CompletableFuture<Boolean> future) {}

    private static final ConcurrentLinkedQueue<Arrival> ARRIVALS = new ConcurrentLinkedQueue<>();
    private record Ready(CompletableFuture<Boolean> future, Runnable task) {}
    // Completion may race attachment of whenComplete on a worker. The gate and
    // queue share a lock to prevent a late callback surviving a server reset.
    private static final java.util.ArrayDeque<Ready> READY = new java.util.ArrayDeque<>();
    private static volatile long generation;
    private static final Map<McPlayer, Transfer> TRANSFERS = new IdentityHashMap<>();

    /** Host-thread guard for callbacks that must not commit into a departing level. */
    public static boolean transferring(McPlayer player) {
        return player.teleporting || TRANSFERS.containsKey(player);
    }

    public static void reset() {
        shutdown();
        synchronized (READY) { generation++; }
    }

    static boolean live(McPlayer player) {
        return player.isOnline() && (player.getNetworkEntityId() == 0 ||
                (PlayerRegistry.get(player.getNetworkEntityId()) == player && player.getHealth() > 0));
    }

    private static Location target(Location location) {
        if (location == null || location.getWorld() == null) {
            throw new IllegalArgumentException("Teleport requires a location and a world");
        }
        var result = location.clone();
        result.checkFinite();
        if (!Float.isFinite(result.getYaw()) || !Float.isFinite(result.getPitch())) {
            throw new IllegalArgumentException("Invalid teleport rotation");
        }
        return result;
    }

    static boolean valid(Location to) {
        return to != null && to.getWorld() instanceof McWorld world &&
                BukkitBridge.world(world.dimensionId()) == world &&
                Math.abs(to.getX()) <= 30000000 && Math.abs(to.getZ()) <= 30000000 &&
                to.getY() >= -100 && to.getY() <= 400 &&
                Float.isFinite(to.getYaw()) && Float.isFinite(to.getPitch());
    }

    /** Approve the host's movement, never issue a second teleport or a pearl damage callback. */
    public static double[] gateway(int actor, int dimension, int x, int y, int z,
                                   double toX, double toY, double toZ) {
        McWorld.requireEntityThread();
        McPlayer player = PlayerRegistry.get(actor);
        if (player == null || !live(player) || transferring(player) || player.isSleeping() ||
                !(player.getWorld() instanceof McWorld world) || world.dimensionId() != dimension ||
                !world.isChunkLoaded(x >> 4, z >> 4)) return null;
        var from = player.getLocation();
        var proposed = new Location(world, toX, toY, toZ, from.getYaw(), from.getPitch());
        if (!valid(proposed)) return null;
        var block = world.getBlockAt(x, y, z);
        if (!(block.getState() instanceof org.bukkit.block.EndGateway gateway)) return null;

        player.teleporting = true;
        try {
            var event = new com.destroystokyo.paper.event.player.PlayerTeleportEndGatewayEvent(
                    player, from.clone(), proposed, gateway);
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) plugins.call(event);
            Location to = event.getTo();
            if (event.isCancelled() || !valid(to) || to.getWorld() != world ||
                    !live(player) || player.getWorld() != world || player.isSleeping() ||
                    !world.isChunkLoaded(x >> 4, z >> 4) || block.getType() != org.bukkit.Material.END_GATEWAY ||
                    !world.getWorldBorder().isInside(to)) return null;
            var here = player.getLocation();
            if (from.getX() != here.getX() || from.getY() != here.getY() || from.getZ() != here.getZ())
                return null;
            return new double[]{to.getX(), to.getY(), to.getZ(), to.getYaw(),
                    Math.clamp(to.getPitch(), -90f, 90f)};
        } finally {
            player.teleporting = false;
        }
    }

    private static Set<Relative> relative(TeleportFlag[] flags) {
        if (flags == null || flags.length == 0) return Set.of();
        final var result = EnumSet.noneOf(Relative.class);
        for (var flag : flags) if (flag instanceof Relative option) result.add(option);
        return result;
    }

    private static int mask(Set<Relative> flags) {
        int result = 0;
        for (var flag : flags) result |= switch (flag) {
            case VELOCITY_X -> 32;
            case VELOCITY_Y -> 64;
            case VELOCITY_Z -> 128;
            case VELOCITY_ROTATION -> 256;
        };
        return result;
    }

    static boolean move(McPlayer player, Location location, TeleportCause cause, TeleportFlag[] flags) {
        return move(player, target(location), cause, relative(flags), null);
    }

    private static boolean move(McPlayer player, Location proposed, TeleportCause cause,
                                Set<Relative> relative, CompletableFuture<Boolean> completion) {
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null && !Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Use teleportAsync outside the primary thread");
        }
        if (cause == null) throw new IllegalArgumentException("Missing teleport cause");
        if (!live(player) || player.teleporting || TRANSFERS.containsKey(player) || !valid(proposed)) return false;
        final var from = player.getLocation();
        final var origin = from.getWorld();
        if (origin != proposed.getWorld() && cause != TeleportCause.COMMAND && !player.isEmpty()) return false;
        player.teleporting = true;
        try {
            final var event = new PlayerTeleportEvent(player, from, proposed, cause, relative);
            if (plugins != null) plugins.call(event);
            if (event.isCancelled() || !valid(event.getTo()) || !live(player) ||
                    player.getWorld() != origin || (completion != null && completion.isDone())) return false;
            final Location to = event.getTo().clone();
            to.setPitch(Math.clamp(to.getPitch(), -90f, 90f));
            if (!player.sleep.beforeTeleport() || !live(player) || player.getWorld() != origin) return false;
            if (origin == to.getWorld()) {
                return player.commitTeleport(to, mask(relative));
            }
            if (player.getNetworkEntityId() <= 0 || (cause != TeleportCause.COMMAND && !player.isEmpty())) return false;
            final int destination = ((McWorld) to.getWorld()).dimensionId();
            if (relative.isEmpty()) {
                if (!NativeBridge.dimensionTeleportFacing(player.getNetworkEntityId(), destination,
                        to.getX(), to.getY(), to.getZ(), to.getYaw(), to.getPitch())) return false;
            } else {
                // Do not silently discard requested velocity retention on an older host.
                try {
                    if (!NativeBridge.dimensionTeleportRelative(player.getNetworkEntityId(), destination,
                            to.getX(), to.getY(), to.getZ(), to.getYaw(), to.getPitch(), mask(relative))) return false;
                } catch (UnsatisfiedLinkError unavailable) {
                    return false;
                }
            }
            TRANSFERS.put(player, new Transfer(destination, Bootstrap.playerTick() + 600, completion));
            return true;
        } finally {
            player.teleporting = false;
        }
    }

    /** Complete an impact only after the destination world is visible to this same player. */
    static void pearl(McPlayer player, Location destination, Runnable onArrival) {
        var completion = new CompletableFuture<Boolean>();
        if (!move(player, target(destination), TeleportCause.ENDER_PEARL, Set.of(), completion)) return;
        if (!TRANSFERS.containsKey(player)) {
            onArrival.run();
            return;
        }
        completion.thenAccept(success -> {
            if (success) onArrival.run();
        }).exceptionally(error -> {
            System.err.println("[play] ender pearl arrival failed for " + player.getName() + " " + error);
            return null;
        });
    }

    static CompletableFuture<Boolean> async(McPlayer player, Location location,
                                             TeleportCause cause, TeleportFlag[] flags) {
        final var requested = target(location);
        final var relative = relative(flags);
        if (!valid(requested)) return CompletableFuture.completedFuture(false);
        var result = new CompletableFuture<Boolean>();
        final long session = generation;
        if ((session & 1) == 0) return CompletableFuture.completedFuture(false);
        var world = (McWorld) requested.getWorld();
        try {
            ChunkRequests.submit(world, requested.getBlockX() >> 4, requested.getBlockZ() >> 4, true, true)
                    .whenComplete((chunk, failure) -> {
                        if (failure != null) result.completeExceptionally(failure);
                        else if (chunk == null) result.complete(false);
                        else {
                            Runnable run = () -> {
                                if (result.isDone()) return;
                                if (session != generation) { result.complete(false); return; }
                                try {
                                    boolean accepted = move(player, requested, cause, relative, result);
                                    if (!accepted || !TRANSFERS.containsKey(player)) result.complete(accepted);
                                } catch (RuntimeException | LinkageError error) {
                                    result.completeExceptionally(error);
                                }
                            };
                            // If the tick completed the chunk between submit and
                            // attaching this callback, it may run on the caller thread.
                            if (Bukkit.isPrimaryThread()) run.run();
                            else {
                                synchronized (READY) {
                                    if (session == generation && READY.size() < 4096) {
                                        READY.addLast(new Ready(result, run));
                                        return;
                                    }
                                }
                                result.complete(false);
                            }
                        }
                    });
        } catch (RuntimeException error) {
            result.completeExceptionally(error);
        }
        return result;
    }

    public static void arrived(McPlayer player, int from, int to) {
        if (player != null && from != to) ARRIVALS.add(new Arrival(player, from, to));
    }

    /**
     * The connection publishes its arrival before processing the first input
     * packet in the new dimension. Drain after polling that input on the host,
     * even if the regular teleport tick has not run yet. Do not run new
     * teleport jobs or advance timeouts as a side effect of a packet.
     */
    public static void drainArrivals() {
        Arrival arrived;
        while ((arrived = ARRIVALS.poll()) != null) {
            var player = arrived.player;
            var before = BukkitBridge.world(arrived.from);
            var transfer = TRANSFERS.remove(player);
            boolean current = player.isOnline() && PlayerRegistry.get(player.getNetworkEntityId()) == player &&
                    before != null && player.getWorld() == BukkitBridge.world(arrived.to);
            var plugins = BukkitBridge.pluginManager();
            if (current && plugins != null) plugins.call(new PlayerChangedWorldEvent(player, before));
            if (transfer != null && transfer.future != null) {
                transfer.future.complete(current && transfer.dimension == arrived.to);
            }
        }
    }

    /** Host-thread drain. Do not retain references or complete futures across a disconnect. */
    public static void tick() {
        drainArrivals();
        if (!TRANSFERS.isEmpty()) {
            long now = Bootstrap.playerTick();
            ArrayList<CompletableFuture<Boolean>> failed = null;
            var it = TRANSFERS.entrySet().iterator();
            while (it.hasNext()) {
                var entry = it.next();
                var transfer = entry.getValue();
                if (entry.getKey().isOnline() && transfer.expires > now) continue;
                it.remove();
                if (transfer.future != null) {
                    if (failed == null) failed = new ArrayList<>();
                    failed.add(transfer.future);
                }
            }
            if (failed != null) for (var pending : failed) pending.complete(false);
        }
        for (int i = 0; i < 64; i++) {
            final Ready job;
            synchronized (READY) { job = READY.pollFirst(); }
            if (job == null) break;
            job.task.run();
        }
    }

    public static void shutdown() {
        final ArrayList<Ready> queued;
        synchronized (READY) {
            if ((generation & 1) != 0) generation++;
            queued = new ArrayList<>(READY);
            READY.clear();
        }
        for (var job : queued) job.future.complete(false);
        ARRIVALS.clear();
        var pending = new ArrayList<>(TRANSFERS.values());
        TRANSFERS.clear();
        for (var transfer : pending) if (transfer.future != null) transfer.future.complete(false);
    }
}
