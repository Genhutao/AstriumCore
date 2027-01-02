package com.mcchajian.rt.entity;

import com.mcchajian.rt.Layout;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.inventory.InventoryBridge;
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
import org.bukkit.entity.Animals;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityEnterLoveModeEvent;
import org.bukkit.inventory.ItemStack;

/** Host-thread view of native living mobs. No Java work is scheduled for idle worlds. */
public final class MobViews {
    private MobViews() {}

    // A retained handle keeps its identity. A discarded event must not pin its
    // listeners, former world or killer for the life of the server.
    private static final AtomicReferenceArray<WeakReference<CombatMob>> SLOTS =
            new AtomicReferenceArray<>(Layout.ENTITY_POOL_CAPACITY);
    private static final int STRIDE = 8, LEGACY = 7;
    private static final int PENDING = 1 << 18;
    private static boolean traits = true;
    private static int spawnDepth;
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
        if (wire == 0 && uuid != null && uuid.getMostSignificantBits() ==
                (0x4d4356494c4c4000L | world.dimensionId()) && available(world)) {
            try {
                wire = NativeBridge.villagerWire(world.dimensionId(),uuid.getMostSignificantBits(),
                        uuid.getLeastSignificantBits());
            } catch (UnsatisfiedLinkError oldHost) {
                return null;
            }
        }
        if (wire <= 0) return null;
        var result = snapshot(world,wire);
        return result.isEmpty() || !result.getFirst().getUniqueId().equals(uuid) ? null : result.getFirst();
    }

    public static org.bukkit.entity.Villager villager(int dimension, int wire) {
        if (wire <= 0 || dimension < 0 || dimension > 2) return null;
        var world = BukkitBridge.world(dimension);
        if (world == null) return null;
        var result = snapshot(world,wire);
        if (!result.isEmpty() && result.getFirst() instanceof org.bukkit.entity.Villager villager)
            return villager;
        return null;
    }

    private static long[] query(McWorld world, int wire) {
        if (!available(world)) return null;
        try {
            if (traits) {
                try {
                    return NativeBridge.mobSnapshotWithTraits(world.dimensionId(),wire);
                } catch (UnsatisfiedLinkError legacy) {
                    traits = false;
                }
            }
            long[] rows = NativeBridge.mobSnapshot(world.dimensionId(),wire);
            if (rows == null || rows.length == 0) return rows;
            if (rows.length % LEGACY != 0) throw new IllegalStateException("Incomplete legacy mob snapshot");
            long[] expanded = new long[rows.length / LEGACY * STRIDE];
            for (int i = 0, j = 0; i < rows.length; i += LEGACY, j += STRIDE) {
                System.arraycopy(rows,i,expanded,j,LEGACY);
                int tag = (int)rows[i + 2];
                if ((tag & 0xfff80000) == 0x80000000) {
                    expanded[j + 7] = (tag & 0x7ffff) | (3 << 19);
                    expanded[j + 2] &= ~0xffffffffL;
                }
            }
            return expanded;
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
            if ((rows[i + 7] & PENDING) != 0) continue; // not yet published
            int id = (int) (rows[i] >>> 32), slot = (int) rows[i];
            int networkType = (int) (rows[i + 1] >>> 32);
            var type = TYPES.computeIfAbsent(networkType, MobViews::describe);
            if (!type.living() || (wanted != 0 && wanted != id)) continue;
            CombatMob mob = CombatMob.resolve(world, id, slot, type.name, type.maxHealth);
            if (mob != null) entities.add(mob.update(rows, i, tick, type));
        }
        return entities;
    }

    static int originCode(long traits) {
        return (int)(traits >>> 19) & 7 | (int)(traits >>> 54) & 8;
    }

    public static LivingEntity byWire(McWorld world, int wire) {
        if (wire <= 0 || world == null) return null;
        var row = snapshot(world, wire);
        return row.isEmpty() ? null : row.getFirst();
    }

    static org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason origin(int code) {
        return switch (code) {
            case 1 -> org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.NATURAL;
            case 2 -> org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.COMMAND;
            case 3 -> org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.EGG;
            case 4 -> org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.BREEDING;
            case 5 -> org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.DEFAULT; // initial End dragon
            case 6 -> org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.SPAWNER;
            case 7 -> org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.POTION_EFFECT;
            case 8, 10 -> org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CHUNK_GEN;
            case 9 -> org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.BUILD_WITHER;
            default -> org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.DEFAULT;
        };
    }

    private record Animal(CombatMob mob, Animals api) {}

    /** Only an event may resolve the unpublished calf. Normal world queries filter it out. */
    private static Animal animal(McWorld world, int wire, boolean child) {
        long[] row = query(world, wire);
        if (row == null || row.length != STRIDE || (int)(row[0] >>> 32) != wire ||
                ((row[7] & PENDING) != 0) != child || (child && ((row[7] >>> 19) & 7) != 4)) return null;
        var type = TYPES.computeIfAbsent((int)(row[1] >>> 32), MobViews::describe);
        if (!type.living()) return null;
        CombatMob mob = CombatMob.resolve(world, wire, (int)row[0], type.name, type.maxHealth);
        if (mob == null) return null;
        var entity = mob.update(row, 0, NativeBridge.unsafeTicks(), type);
        return entity instanceof Animals animal ? new Animal(mob, animal) : null;
    }

    /** Negative means veto. The host revalidates the animal and the held stack before consuming. */
    public static int approveLove(int dimension, int wire, int feeder, int ticks) {
        requirePrimary();
        if (wire <= 0 || feeder <= 0 || ticks <= 0 || spawnDepth >= 32) return -1;
        var plugins = BukkitBridge.pluginManager();
        if (plugins == null || EntityEnterLoveModeEvent.getHandlerList().getRegisteredListeners().length == 0)
            return Math.min(600, ticks);
        var world = BukkitBridge.world(dimension);
        var player = PlayerRegistry.get(feeder);
        if (world == null || player == null || !player.isOnline() || player.getWorld() != world) return -1;
        var target = animal(world, wire, false);
        if (target == null) return -1;
        var event = new EntityEnterLoveModeEvent(target.api, player, ticks);
        ++spawnDepth;
        try {
            plugins.call(event);
            return event.isCancelled() || event.getTicksInLove() <= 0 ? -1 : Math.min(600, event.getTicksInLove());
        } finally {
            --spawnDepth;
            target.mob.invalidateSpawn();
        }
    }

    /** The host issues CreatureSpawnEvent separately, after this event approves the pending child. */
    public static int approveBreed(int dimension, int father, int mother, int child,
                                   long breederMost, long breederLeast, int item, int experience) {
        requirePrimary();
        if (father <= 0 || mother <= 0 || child <= 0 || father == mother || child == father ||
                child == mother || experience < 0 || spawnDepth >= 32) return -1;
        var plugins = BukkitBridge.pluginManager();
        if (plugins == null || EntityBreedEvent.getHandlerList().getRegisteredListeners().length == 0)
            return experience;
        var world = BukkitBridge.world(dimension);
        if (world == null) return -1;
        var first = animal(world, father, false);
        var second = animal(world, mother, false);
        var offspring = animal(world, child, true);
        if (first == null || second == null || offspring == null) return -1;
        var food = InventoryBridge.placementMaterial(item);
        if (!AnimalFoods.matches(first.api.getType(), food)) return -1;
        Player breeder = PlayerRegistry.byUuid(new UUID(breederMost, breederLeast));
        if (breeder != null && !breeder.isOnline()) breeder = null;
        var event = new EntityBreedEvent(offspring.api, second.api, first.api, breeder,
                new ItemStack(food, 1), experience);
        ++spawnDepth;
        try {
            plugins.call(event);
            return event.isCancelled() ? -1 : event.getExperience();
        } finally {
            --spawnDepth;
            first.mob.invalidateSpawn();
            second.mob.invalidateSpawn();
            offspring.mob.invalidateSpawn();
        }
    }

    /** The native host releases a rejected slot without ever exposing it to observers. */
    public static boolean approveSpawnerSpawn(int dimension, int wire, int x, int y, int z) {
        requirePrimary();
        if (BukkitBridge.pluginManager() == null || org.bukkit.event.entity.EntitySpawnEvent.getHandlerList()
                .getRegisteredListeners().length == 0) return true;
        var world = BukkitBridge.world(dimension);
        if (world == null) return false;
        var block = world.getBlockAt(x, y, z);
        if (block.getState() instanceof org.bukkit.block.CreatureSpawner state)
            return approveSpawn(dimension, wire, 6, state);
        // A transitional host can supply source coordinates but lacks tile NBT.
        // Keep its generic spawn event. Never approve a malformed or replaced tile.
        if (block.getType() != org.bukkit.Material.SPAWNER) return false;
        try {
            NativeBridge.worldSpawner(dimension, x, y, z);
            return false;
        } catch (UnsatisfiedLinkError oldHost) {
            return approveSpawn(dimension, wire, 6);
        }
    }

    public static boolean approveSpawn(int dimension, int wire, int reason) {
        return approveSpawn(dimension, wire, reason, null);
    }

    private static boolean approveSpawn(int dimension, int wire, int reason,
                                        org.bukkit.block.CreatureSpawner spawner) {
        requirePrimary();
        var plugins = BukkitBridge.pluginManager();
        if (plugins == null || org.bukkit.event.entity.EntitySpawnEvent.getHandlerList()
                .getRegisteredListeners().length == 0) return true;
        var world = BukkitBridge.world(dimension);
        if (world == null || wire <= 0 || spawnDepth >= 32) return false;
        long[] row = query(world, wire);
        if (row == null || row.length != STRIDE || (int)(row[0] >>> 32) != wire ||
                (row[7] & PENDING) == 0 || originCode(row[7]) != reason) return false;
        var type = TYPES.computeIfAbsent((int)(row[1] >>> 32), MobViews::describe);
        if (!type.living()) return reason == 2; // preserve non-living /summon entries
        if (reason == 5 && (dimension != 2 || type.entity != EntityType.ENDER_DRAGON)) return false;
        if (reason == 7 && type.entity != EntityType.SILVERFISH && type.entity != EntityType.SLIME) return false;
        if (reason == 8 && (dimension != 0 || type.entity != EntityType.VILLAGER)) return false;
        if (reason == 9 && type.entity != EntityType.WITHER) return false;
        if (reason == 10 && (dimension != 2 || type.entity != EntityType.SHULKER)) return false;
        CombatMob mob = CombatMob.resolve(world,wire,(int)row[0],type.name,type.maxHealth);
        if (mob == null) return false;
        var entity = mob.update(row,0,NativeBridge.unsafeTicks(),type);
        ++spawnDepth;
        try {
            if (spawner != null) {
                if (spawner.getSpawnedType() != type.entity) return false;
                var source = new org.bukkit.event.entity.SpawnerSpawnEvent(entity, spawner);
                plugins.call(source);
                if (source.isCancelled() || spawner.getBlock().getType() != org.bukkit.Material.SPAWNER) return false;
            }
            var event = new org.bukkit.event.entity.CreatureSpawnEvent(entity,origin(reason));
            plugins.call(event);
            return !event.isCancelled();
        } finally {
            --spawnDepth;
            mob.invalidateSpawn();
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
