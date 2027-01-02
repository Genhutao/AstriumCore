package com.mcchajian.rt.entity;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.boss.BossRegistry;
import com.mcchajian.rt.boss.McBossBar;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.player.PlayerRegistry;
import java.util.HashMap;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Wither;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;

/** Per-boss state stays in the native mob pool. Bars own no native handles. */
public final class WitherActions {
    private WitherActions() {}
    private static final Map<Integer, Entry> BARS = new HashMap<>();
    private static long epoch;

    private static final class Entry {
        final McBossBar bar = (McBossBar)BossRegistry.instance().create("Wither", BarColor.PURPLE,
                BarStyle.SOLID, BarFlag.DARKEN_SKY);
        long seen;
        Entry() { bar.title(Component.translatable("entity.minecraft.wither")); }
        void update(double health, int ticks) {
            float progress = (float)Math.clamp(ticks > 0 ? 1.0 - ticks / 220.0 : health / 300.0, 0.0, 1.0);
            if (progress != bar.getProgress()) bar.setProgress(progress);
        }
    }

    static boolean handles(String name) {
        return switch (name) {
            case "getBossBar", "getInvulnerableTicks", "getInvulnerabilityTicks", "isCharged",
                 "setInvulnerableTicks", "setInvulnerabilityTicks", "canTravelThroughPortals",
                 "setCanTravelThroughPortals", "enterInvulnerabilityPhase", "getTarget", "setTarget" -> true;
            default -> false;
        };
    }

    private static int head(Object value) {
        if (!(value instanceof Wither.Head head)) throw new IllegalArgumentException("Expected a Wither head");
        return head.ordinal();
    }

    private static void set(McWorld world, int wire, int op, int value) {
        if (value < 0) throw new IllegalArgumentException("Value must be non-negative");
        if (!NativeBridge.witherAction(world.dimensionId(), wire, op, value))
            throw new IllegalStateException("Wither is no longer in the world");
    }

    static Object invoke(Wither boss, String operation, Object[] args) {
        MobViews.requirePrimary();
        int wire = boss.getEntityId();
        McWorld world = (McWorld)boss.getWorld();
        switch (operation) {
            case "setInvulnerabilityTicks", "setInvulnerableTicks" -> set(world, wire, 0, (int)args[0]);
            case "setCanTravelThroughPortals" -> set(world, wire, 1, (boolean)args[0] ? 1 : 0);
            case "enterInvulnerabilityPhase" -> set(world, wire, 2, 0);
            case "setTarget" -> {
                var target = (LivingEntity)args[args.length - 1];
                if (target != null && (target == boss || target.getWorld() != world || !target.isValid()))
                    throw new IllegalArgumentException("Target must be another living entity in the same world");
                set(world, wire, args.length == 1 ? 3 : 3 + head(args[0]), target == null ? 0 : target.getEntityId());
            }
            case "isCharged" -> { return boss.getHealth() <= 150; }
            default -> {
                int[] row = NativeBridge.witherState(world.dimensionId(), wire);
                if (row == null || row.length != 5)
                    return switch (operation) {
                        case "getTarget", "getBossBar" -> null;
                        case "canTravelThroughPortals" -> false;
                        default -> 0;
                    };
                if (operation.equals("canTravelThroughPortals")) return row[1] != 0;
                if (operation.equals("getBossBar")) {
                    var entry = BARS.get(wire);
                    if (entry == null) {
                        entry = new Entry();
                        entry.update(boss.getHealth(), row[0]);
                        BARS.put(wire, entry);
                    }
                    return entry.bar;
                }
                if (operation.equals("getTarget")) {
                    int id = row[args == null || args.length == 0 ? 2 : 2 + head(args[0])];
                    if (id <= 0) return null;
                    var player = PlayerRegistry.get(id);
                    return player == null ? MobViews.byWire(world, id)
                            : player.isOnline() && player.getWorld() == world ? player : null;
                }
                return row[0];
            }
        }
        return null;
    }

    /** One [dimension, wire, health bits, charge] entry per live tracked boss. */
    public static void bars(int[] rows) {
        MobViews.requirePrimary();
        if (rows == null || rows.length % 4 != 0) return;
        ++epoch;
        for (int i = 0; i < rows.length; i += 4) {
            var world = BukkitBridge.world(rows[i]);
            var wire = rows[i + 1];
            if (world == null || wire <= 0) continue;
            var entry = BARS.computeIfAbsent(wire, ignored -> new Entry());
            entry.seen = epoch;
            var viewers = MobViews.trackers(world, wire);
            for (var present : entry.bar.getPlayers()) if (!viewers.contains(present)) entry.bar.removePlayer(present);
            entry.update(Float.intBitsToFloat(rows[i + 2]), rows[i + 3]);
            for (var viewer : viewers) entry.bar.addPlayer(viewer);
        }
        BARS.values().removeIf(entry -> {
            if (entry.seen == epoch) return false;
            entry.bar.removeAll();
            return true;
        });
    }

    private static Wither boss(int dimension, int wire) {
        if (dimension < 0 || dimension > 2 || wire <= 0) return null;
        return MobViews.byWire(BukkitBridge.world(dimension), wire) instanceof Wither value ? value : null;
    }

    public static int target(int dimension, int wire, int target, boolean retaliation) {
        var boss = boss(dimension, wire);
        if (boss == null || target <= 0) return 0;
        var world = (McWorld)boss.getWorld();
        LivingEntity next = PlayerRegistry.get(target);
        if (next == null) next = MobViews.byWire(world, target);
        if (next == null || next.getWorld() != world || !next.isValid()) return 0;
        var reason = retaliation ? org.bukkit.event.entity.EntityTargetEvent.TargetReason.TARGET_ATTACKED_ENTITY :
                next instanceof org.bukkit.entity.Player ? org.bukkit.event.entity.EntityTargetEvent.TargetReason.CLOSEST_PLAYER :
                        org.bukkit.event.entity.EntityTargetEvent.TargetReason.CLOSEST_ENTITY;
        var event = new org.bukkit.event.entity.EntityTargetLivingEntityEvent(boss, next, reason);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        var resolved = event.getTarget();
        return !event.isCancelled() && boss.isValid() && resolved != null && resolved != boss &&
                resolved.getWorld() == world && resolved.isValid() ? resolved.getEntityId() : 0;
    }

    public static boolean block(int dimension, int wire, int x, int y, int z) {
        if (org.bukkit.event.entity.EntityChangeBlockEvent.getHandlerList().getRegisteredListeners().length == 0)
            return true;
        var boss = boss(dimension, wire);
        if (boss == null || !boss.getWorld().isChunkLoaded(x >> 4, z >> 4)) return false;
        var hit = boss.getWorld().getBlockAt(x, y, z);
        var event = new org.bukkit.event.entity.EntityChangeBlockEvent(boss, hit,
                org.bukkit.Bukkit.createBlockData(org.bukkit.Material.AIR));
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        return !event.isCancelled() && boss.isValid();
    }

    public static long prime(int dimension, int wire) {
        var boss = boss(dimension, wire);
        if (boss == null) return -1;
        var event = new ExplosionPrimeEvent(boss, 7f, false);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        float radius = event.getRadius();
        if (event.isCancelled() || !boss.isValid() || boss.getInvulnerabilityTicks() != 0 ||
                !Float.isFinite(radius) || radius < 0 || radius > 32) return -1;
        return Integer.toUnsignedLong(Float.floatToRawIntBits(radius)) | (event.getFire() ? 1L << 32 : 0);
    }

    public static double regain(int dimension, int wire, int reason, double amount) {
        var boss = boss(dimension, wire);
        if (boss == null || !(amount > 0) || !Double.isFinite(amount)) return 0;
        var cause = switch (reason) {
            case 0 -> EntityRegainHealthEvent.RegainReason.WITHER_SPAWN;
            case 1 -> EntityRegainHealthEvent.RegainReason.REGEN;
            case 2 -> EntityRegainHealthEvent.RegainReason.WITHER;
            default -> null;
        };
        if (cause == null) return 0;
        var event = new EntityRegainHealthEvent(boss, amount, cause);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        return !event.isCancelled() && boss.isValid() && Double.isFinite(event.getAmount()) ? event.getAmount() : 0;
    }
}
