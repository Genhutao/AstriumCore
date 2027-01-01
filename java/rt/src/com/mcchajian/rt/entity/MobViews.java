package com.mcchajian.rt.entity;

import com.mcchajian.rt.Layout;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.player.PlayerRegistry;
import com.mcchajian.rt.store.StoreView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReferenceArray;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

/** Host-thread view of native living mobs. No Java work is scheduled for idle worlds. */
public final class MobViews {
    private MobViews() {}

    // A retained handle keeps its identity. A discarded event must not pin its
    // listeners, former world or killer for the life of the server.
    private static final AtomicReferenceArray<WeakReference<CombatMob>> SLOTS =
            new AtomicReferenceArray<>(Layout.ENTITY_POOL_CAPACITY);
    private static final int STRIDE = 7;
    private static final HashMap<Integer, Type> TYPES = new HashMap<>();
    private static boolean supported = true;

    record Type(String name, EntityType entity, double width, double height, double maxHealth) {
        boolean living() {
            // /summon can also mirror non-living registry entries. A raw slot
            // must never become a Player, Item or ExperienceOrb through this path.
            return entity == EntityType.UNKNOWN || (entity != EntityType.PLAYER && entity.isAlive());
        }
    }

    private static Type describe(int networkType) {
        float[] size = new float[3];
        String name = NativeBridge.mobType(networkType, size);
        if (name == null || name.isEmpty()) throw new IllegalStateException("Unregistered mob " + networkType);
        EntityType type = EntityType.fromName(name);
        return new Type(name, type == null ? EntityType.UNKNOWN : type, size[0], size[1], size[2]);
    }

    static CombatMob cached(int slot, int id, org.bukkit.World world) {
        if (slot < 0 || slot >= SLOTS.length() || id <= 0) return null;
        var reference = SLOTS.get(slot);
        CombatMob value = reference == null ? null : reference.get();
        return value != null && value.matches(world, id) ? value : null;
    }

    static void remember(int slot, CombatMob mob) {
        SLOTS.set(slot, new WeakReference<>(mob));
    }

    static void requirePrimary() {
        if (BukkitBridge.pluginManager() != null && !org.bukkit.Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Mob queries require the primary thread");
        }
    }

    private static boolean available(McWorld world) {
        requirePrimary();
        return supported && StoreView.isAttached() && BukkitBridge.world(world.dimensionId()) == world;
    }

    public static List<LivingEntity> snapshotInWorld(McWorld world) {
        return snapshot(world, 0);
    }

    public static LivingEntity byUuid(McWorld world, UUID uuid) {
        int wire = WireEntityUuid.MOB.decode(uuid);
        if (wire == 0) return null;
        var result = snapshot(world, wire);
        return result.isEmpty() ? null : result.getFirst();
    }

    private static long[] query(McWorld world, int wire) {
        if (!available(world)) return null;
        try {
            return NativeBridge.mobSnapshot(world.dimensionId(), wire);
        } catch (UnsatisfiedLinkError olderHost) {
            supported = false;
            return null;
        }
    }

    private static List<LivingEntity> snapshot(McWorld world, int wanted) {
        long[] rows = query(world, wanted);
        if (rows == null || rows.length == 0) return List.of();
        if (rows.length % STRIDE != 0) throw new IllegalStateException("Incomplete native mob snapshot");
        var entities = new ArrayList<LivingEntity>(rows.length / STRIDE);
        long tick = NativeBridge.unsafeTicks();
        for (int i = 0; i < rows.length; i += STRIDE) {
            if (((int) rows[i + 2] & 0xfffc0000) == 0x80040000) continue; // not yet published
            int id = (int) (rows[i] >>> 32), slot = (int) rows[i];
            int networkType = (int) (rows[i + 1] >>> 32);
            var type = TYPES.computeIfAbsent(networkType, MobViews::describe);
            if (!type.living() || (wanted != 0 && wanted != id)) continue;
            CombatMob mob = CombatMob.resolve(world, id, slot, type.name, type.maxHealth);
            if (mob != null) entities.add(mob.update(rows, i, tick, type));
        }
        return entities;
    }

    /** The native host releases a rejected slot without ever exposing it to observers. */
    public static boolean approveHatch(int dimension, int wire) {
        var world = BukkitBridge.world(dimension);
        if (world == null || wire <= 0) return false;
        long[] row = query(world, wire);
        if (row == null || row.length != STRIDE || (int)(row[0] >>> 32) != wire ||
                ((int)row[2] & 0xfffc0000) != 0x80040000) return false;
        var type = TYPES.computeIfAbsent((int)(row[1] >>> 32), MobViews::describe);
        if (!type.living()) return false;
        CombatMob mob = CombatMob.resolve(world,wire,(int)row[0],type.name,type.maxHealth);
        if (mob == null) return false;
        var entity = mob.update(row,0,NativeBridge.unsafeTicks(),type);
        var event = new org.bukkit.event.entity.CreatureSpawnEvent(entity,
                org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.EGG);
        try {
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) plugins.call(event);
            return !event.isCancelled();
        } finally {
            mob.invalidateHatch();
        }
    }

    // Retained handles refresh on demand. A world/nearby query already
    // refreshed every returned handle in one native call for this tick.
    static boolean refresh(CombatMob mob, McWorld world, int id, int slot, long tick) {
        long[] row = query(world, id);
        if (row == null) return true;  // Legacy hosts expose the entity pool only.
        if (row.length != STRIDE || (int) row[0] != slot || (int) (row[0] >>> 32) != id) return false;
        var type = TYPES.computeIfAbsent((int) (row[1] >>> 32), MobViews::describe);
        mob.update(row, 0, tick, type);
        return true;
    }

    static Set<Player> trackers(McWorld world, int id) {
        if (!available(world)) return Set.of();
        int[] ids = NativeBridge.mobTrackers(world.dimensionId(), id);
        if (ids == null || ids.length == 0) return Set.of();
        var result = new LinkedHashSet<Player>();
        for (int player : ids) {
            var p = PlayerRegistry.get(player);
            if (p != null && p.isOnline() && p.getWorld() == world) result.add(p);
        }
        return Collections.unmodifiableSet(result);
    }
}
