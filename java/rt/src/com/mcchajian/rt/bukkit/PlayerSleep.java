package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.PlayerRespawnPoints.Bed;
import com.mcchajian.rt.player.PlayerRegistry;
import io.papermc.paper.block.bed.BedEnterAction;
import io.papermc.paper.block.bed.BedEnterProblem;
import io.papermc.paper.block.bed.BedRuleResult;
import io.papermc.paper.event.player.PlayerBedFailEnterEvent;
import io.papermc.paper.event.player.PlayerDeepSleepEvent;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.event.Event;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerBedEnterEvent.BedEnterResult;
import org.bukkit.event.player.PlayerBedLeaveEvent;
import org.bukkit.event.player.PlayerSpawnChangeEvent;
import org.bukkit.event.world.TimeSkipEvent;

/** One primary-thread session per occupied bed. No pooled connection owns the block state. */
public final class PlayerSleep {
    private record Action(BedRuleResult canSleep, BedRuleResult canSetSpawn, BedEnterProblem problem,
                          Component errorMessage) implements BedEnterAction {}
    private record Session(Bed bed, McWorld world, int head, int foot) {
        Location location() { return new Location(world, bed.x(), bed.y(), bed.z()); }
        boolean matches() {
            return NativeBridge.worldStateInDimension(0, bed.x(), bed.y(), bed.z()) == head &&
                    NativeBridge.worldStateInDimension(0, bed.x() - bed.dx(), bed.y(), bed.z() - bed.dz()) == foot;
        }
        void free() {
            NativeBridge.worldSetBedOccupied(bed.x(), bed.y(), bed.z(), head, foot, false);
        }
    }

    private static final ArrayList<PlayerSleep> ACTIVE = new ArrayList<>();
    private final McPlayer owner;
    private volatile Session session;
    private volatile int timer;
    private boolean changing;
    private double lastHealth;
    private Location proposal;

    PlayerSleep(McPlayer player) { owner = player; }
    boolean sleeping() { return session != null; }
    int ticks() { return timer; }
    boolean deep() { return sleeping() && timer >= 100; }

    Location position() {
        Session current = session;
        if (current == null) throw new IllegalStateException("Not sleeping");
        return current.location();
    }

    Location proposed() { return proposal == null ? null : proposal.clone(); }

    private static void call(Event event) {
        var manager = BukkitBridge.pluginManager();
        if (manager != null) manager.call(event);
    }

    private boolean current(McWorld world) {
        return owner.isOnline() && PlayerRegistry.get(owner.getNetworkEntityId()) == owner &&
                owner.getWorld() == world && owner.getHealth() > 0 &&
                owner.getGameMode() != GameMode.SPECTATOR && !PlayerTeleports.transferring(owner);
    }

    private static boolean dark(McWorld world) {
        if (world.isThundering()) return true;
        final long clock = world.getTime();
        return world.hasStorm() ? clock >= 12010 && clock <= 23991 : clock >= 12542 && clock <= 23459;
    }

    private boolean reachable(int x, int y, int z) {
        return Math.abs(owner.getX() - (x + .5)) <= 3 && Math.abs(owner.getZ() - (z + .5)) <= 3 &&
                Math.abs(owner.getY() - y) <= 2;
    }

    private static boolean blocked(int x, int y, int z) {
        int state = NativeBridge.worldStateInDimension(0, x, y + 1, z);
        return state < 0 || (!BlockShapes.air(state) && BlockShapes.collision(state, x, z)
                .overlaps(new org.bukkit.util.BoundingBox(0, 0, 0, 1, 1, 1)));
    }

    private static BedEnterProblem problem(BedEnterResult result) {
        return switch (result) {
            case TOO_FAR_AWAY -> BedEnterProblem.TOO_FAR_AWAY;
            case OBSTRUCTED -> BedEnterProblem.OBSTRUCTED;
            case NOT_SAFE -> BedEnterProblem.NOT_SAFE;
            case OTHER_PROBLEM -> BedEnterProblem.OTHER;
            default -> null;
        };
    }

    boolean apiSleep(Location at, boolean force) {
        if (at == null || at.getWorld() == null || at.getWorld() != owner.getWorld()) {
            throw new IllegalArgumentException("The bed must be in the player's world");
        }
        if (at.getWorld() != BukkitBridge.world()) return false;
        return enter(PlayerRespawnPoints.bedAt(at.getBlockX(), at.getBlockY(), at.getBlockZ()), force, false);
    }

    boolean enter(Bed bed, boolean force, boolean interaction) {
        final var world = BukkitBridge.world();
        if (bed == null || bed.occupied() || changing || sleeping() || world == null || !current(world)) return false;
        final int x = bed.x(), y = bed.y(), z = bed.z();
        final int fx = x - bed.dx(), fz = z - bed.dz();
        changing = true;
        try {
            boolean night = dark(world);
            BedEnterResult result = BedEnterResult.OK;
            if (!reachable(x, y, z) && !reachable(fx, y, fz)) result = BedEnterResult.TOO_FAR_AWAY;
            else if (blocked(x, y, z) || blocked(fx, y, fz)) result = BedEnterResult.OBSTRUCTED;
            else {
                // A valid daytime click can still set a personal spawn. A veto
                // to spawn selection does not itself decide the sleep attempt.
                PlayerRespawnPoints.change(owner, new Location(world, x, y, z), false, 0,
                        PlayerSpawnChangeEvent.Cause.BED);
                if (!current(world)) return false;
                if (!night) result = BedEnterResult.NOT_POSSIBLE_NOW;
                else if (owner.getGameMode() != GameMode.CREATIVE && !NativeBridge.worldBedSafe(x, y, z)) {
                    result = BedEnterResult.NOT_SAFE;
                }
            }
            if (force) result = BedEnterResult.OK;
            final var issue = problem(result);
            final Component error = issue != null ? issue.errorMessage()
                    : result == BedEnterResult.NOT_POSSIBLE_NOW ? Component.translatable("block.minecraft.bed.no_sleep") : null;
            Action action = new Action(night || force ? BedRuleResult.ALLOWED : BedRuleResult.TOO_MUCH_LIGHT,
                    BedRuleResult.ALLOWED, issue, error);
            var block = world.getBlockAt(x, y, z);
            var event = new PlayerBedEnterEvent(owner, block, result, action);
            proposal = new Location(world, x, y, z);
            call(event);
            if (!current(world)) return false;
            if (event.useBed() == Event.Result.DENY) return false;
            if (event.useBed() != Event.Result.ALLOW && result != BedEnterResult.OK) {
                if (interaction) {
                    var failure = new PlayerBedFailEnterEvent(owner, PlayerBedFailEnterEvent.FailReason.valueOf(result.name()),
                            block, false, error, action);
                    call(failure);
                    if (!failure.isCancelled() && failure.getMessage() != null && current(world)) {
                        owner.sendMessage(failure.getMessage());
                    }
                }
                return false;
            }
            if (!force && event.useBed() != Event.Result.ALLOW &&
                    ((!reachable(x, y, z) && !reachable(fx, y, fz)) ||
                    blocked(x, y, z) || blocked(fx, y, fz) || !dark(world))) return false;
            // Recheck both complete state ids after callbacks. A plugin changing
            // the foot, orientation or color wins over the stale proposal.
            if (owner.isInsideVehicle() || !owner.isEmpty()) return false;
            if (owner.isHandRaised()) owner.itemUse.clear(true);
            if (!current(world)) return false;
            long states = NativeBridge.worldSetBedOccupied(x, y, z, bed.headState(), bed.footState(), true);
            if (states == 0) return false;
            Session acquired = new Session(bed, world, (int) (states >>> 32), (int) states);
            boolean committed = false;
            try {
                if (owner.isSwimming()) {
                    owner.setSwimming(false);
                    if (owner.isSwimming() || !current(world) || !acquired.matches()) return false;
                }
                if (owner.isGliding()) owner.setGliding(false);
                owner.setSprinting(false);
                owner.setSneaking(false);
                owner.setFallDistance(0);
                long packed = ((x & 0x3ffffffL) << 38) | ((z & 0x3ffffffL) << 12) | (y & 4095L);
                if (!NativeBridge.publishPlayerBed(owner.getNetworkEntityId(), packed, true)) return false;
                if (!owner.commitTeleport(new Location(world, x + .5, y + .6875, z + .5,
                        owner.getYaw(), owner.getPitch()), 0)) return false;
                timer = 0;
                lastHealth = owner.getHealth();
                session = acquired;
                ACTIVE.add(this);
                committed = true;
                return true;
            } finally {
                if (!committed) {
                    acquired.free();
                    NativeBridge.publishPlayerBed(owner.getNetworkEntityId(), 0, false);
                }
            }
        } finally {
            changing = false;
            proposal = null;
        }
    }

    void wakeup(boolean setSpawn) {
        if (!sleeping()) throw new IllegalStateException("Cannot wake up an awake player");
        leave(setSpawn, true, false);
    }

    boolean beforeTeleport() { return !sleeping() || leave(false, false, false); }

    boolean leave(boolean setSpawn, boolean move, boolean mandatory) {
        final Session prior = session;
        if (prior == null || (changing && !mandatory)) return false;
        final boolean busy = changing;
        changing = true;
        try {
            var where = prior.location();
            if (!mandatory) {
                var event = new PlayerBedLeaveEvent(owner, where.getBlock(), setSpawn);
                call(event);
                if (event.isCancelled() || session != prior) return false;
                setSpawn = event.shouldSetSpawnLocation();
            }
            ACTIVE.remove(this);
            session = null;
            timer = 0;
            prior.free();
            NativeBridge.publishPlayerBed(owner.getNetworkEntityId(), 0, false);
            if (move && current(prior.world)) {
                where.setYaw(owner.getYaw());
                where.setPitch(owner.getPitch());
                var stand = PlayerRespawnPoints.exit(where, 0, prior.bed);
                if (stand != null) owner.commitTeleport(stand, 0);
                if (setSpawn && PlayerRespawnPoints.bedAt(prior.bed.x(), prior.bed.y(), prior.bed.z()) != null) {
                    var old = owner.getRespawnLocation();
                    if (old == null || old.getWorld() != where.getWorld() ||
                            old.getBlockX() != where.getBlockX() || old.getBlockY() != where.getBlockY() ||
                            old.getBlockZ() != where.getBlockZ()) {
                        PlayerRespawnPoints.change(owner, prior.location(), false, 0, PlayerSpawnChangeEvent.Cause.BED);
                    }
                }
            }
            return true;
        } finally {
            changing = busy;
        }
    }

    /** Disconnection/death cannot leave a permanent occupancy marker. */
    public static void detach(McPlayer player) {
        if (player != null && player.isSleeping()) player.sleep.leave(false, false, true);
    }

    private void update() {
        final Session live = session;
        if (live == null || changing) return;
        if (!current(live.world) || !live.matches()) {
            leave(false, true, true);
            return;
        }
        double hp = owner.getHealth();
        boolean damaged = hp < lastHealth;
        lastHealth = hp;
        if (damaged || !dark(live.world)) {
            leave(false, true, false);
            return;
        }
        if (timer < 100 && ++timer == 100) {
            var event = new PlayerDeepSleepEvent(owner);
            call(event);
            if (session == live && event.isCancelled()) timer = Integer.MIN_VALUE;
        }
    }

    public static void tick() {
        if (ACTIVE.isEmpty()) return;
        for (PlayerSleep sleeper : List.copyOf(ACTIVE)) sleeper.update();
        if (ACTIVE.isEmpty()) return;
        var world = BukkitBridge.world();
        if (world == null) return;
        int peers = 0, ready = 0;
        boolean actual = false;
        for (McPlayer player : PlayerRegistry.online()) {
            if (player.getWorld() != world || player.getGameMode() == GameMode.SPECTATOR) continue;
            ++peers;
            boolean deep = player.isDeeplySleeping();
            if (deep || player.isSleepingIgnored()) ++ready;
            actual |= deep;
        }
        if (!actual) return;
        int percent = world.getGameRuleValue(GameRules.PLAYERS_SLEEPING_PERCENTAGE);
        long required = Math.max(1L, ((long) peers * percent + 99L) / 100L);
        if (ready < required) return;
        if (NativeBridge.worldtimeAdvanceTime()) {
            long full = world.getFullTime(), shift = 24000L - Math.floorMod(full, 24000L);
            try {
                if (full > Long.MAX_VALUE - shift ||
                        !world.applyTime(full + shift, TimeSkipEvent.SkipReason.NIGHT_SKIP)) return;
            } catch (ArithmeticException oversizedPluginSkip) {
                // A listener can propose a duration beyond the representable
                // world clock. Preserve the old night without aborting the tick.
                return;
            }
        }
        for (PlayerSleep sleeper : List.copyOf(ACTIVE)) sleeper.leave(false, true, false);
        if (NativeBridge.worldtimeWeatherCycle() && world.hasStorm()) {
            world.setThundering(false);
            world.setStorm(false);
        }
    }

    public static void shutdown() {
        for (var sleeper : List.copyOf(ACTIVE)) sleeper.leave(false, false, true);
    }
}
