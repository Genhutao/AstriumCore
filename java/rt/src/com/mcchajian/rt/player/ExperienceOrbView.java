package com.mcchajian.rt.player;

import com.mcchajian.rt.bukkit.EntityExposure;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.entity.EntityDefaults;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.store.StoreView;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/**
 * A physical XP orb keeps the same identity in world queries and pickup events.
 * A listener can edit it only inside the host's pickup transaction. Data for a
 * cancelled pickup is also returned to the native row by PlayerExperience.
 */
public final class ExperienceOrbView implements InvocationHandler {
    private static final int STRIDE = 13;
    // The proxy retains its handler and therefore the exact UUID key. Neither
    // cache edge should keep an unreferenced proxy or its world alive.
    private static final WeakHashMap<UUID, WeakReference<ExperienceOrbView>> VIEWS = new WeakHashMap<>();
    private static boolean supported = true;
    private static boolean bounded = true;

    final int id;
    int value, count;
    boolean mended;
    private final World world;
    private final UUID uuid;
    private ExperienceOrb handle;
    private Thread callback;
    private long motionTick = Long.MIN_VALUE;
    private int hint = -1, age;
    private boolean grounded, loaded;
    private double x, y, z, vx, vy, vz;
    private long most, least, triggerMost, triggerLeast;
    private ExperienceOrb.SpawnReason reason;

    private ExperienceOrbView(World world, int id, UUID uuid) {
        this.world = world;
        this.id = id;
        this.uuid = uuid;
    }

    private static void requirePrimary() {
        if (BukkitBridge.pluginManager() != null && !Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Experience orb queries require the primary thread");
        }
    }

    private static ExperienceOrbView resolve(World world, int id, UUID key) {
        var ref = VIEWS.get(key);
        var current = ref == null ? null : ref.get();
        if (current != null && current.world == world) return current;
        // WeakHashMap.put on an equal key would otherwise retain the old key.
        if (ref != null) VIEWS.remove(key);
        var view = new ExperienceOrbView(world, id, key);
        VIEWS.put(key, new WeakReference<>(view));
        return view;
    }

    private static ExperienceOrb.SpawnReason reason(int source) {
        return switch (source) {
            case 0 -> ExperienceOrb.SpawnReason.PLAYER_DEATH;
            case 1 -> ExperienceOrb.SpawnReason.ENTITY_DEATH;
            case 2 -> ExperienceOrb.SpawnReason.GRINDSTONE;
            case 3 -> ExperienceOrb.SpawnReason.EXP_BOTTLE;
            case 4 -> ExperienceOrb.SpawnReason.FURNACE;
            case 5 -> ExperienceOrb.SpawnReason.BREED;
            case 6 -> ExperienceOrb.SpawnReason.FISHING;
            case 7 -> ExperienceOrb.SpawnReason.BLOCK_BREAK;
            case 8 -> ExperienceOrb.SpawnReason.VILLAGER_TRADE;
            default -> ExperienceOrb.SpawnReason.UNKNOWN;
        };
    }

    static ExperienceOrbView begin(McPlayer player, int id, int amount, int count,
                                   double x, double y, double z, long most, long least,
                                   long triggerMost, long triggerLeast, int source) {
        requirePrimary();
        var orb = resolve(player.getWorld(), id, WireEntityUuid.EXPERIENCE_ORB.encode(id));
        if (orb.callback != null) throw new IllegalStateException("Recursive experience pickup");
        orb.callback = Thread.currentThread();
        orb.motionTick = Long.MIN_VALUE;
        orb.loaded = true;
        orb.mended = false;
        orb.value = amount;
        orb.count = count;
        orb.x = x;
        orb.y = y;
        orb.z = z;
        orb.most = most;
        orb.least = least;
        orb.triggerMost = triggerMost;
        orb.triggerLeast = triggerLeast;
        orb.reason = reason(source);
        return orb;
    }

    static ExperienceOrbView synthetic(McPlayer player, int amount) {
        // applyMending has no physical orb. It must never enter the world cache.
        var location = player.getLocation();
        var orb = new ExperienceOrbView(location.getWorld(), 0, WireEntityUuid.EXPERIENCE_ORB.encode(0));
        orb.callback = Thread.currentThread();
        orb.value = amount;
        orb.count = 1;
        orb.x = location.getX();
        orb.y = location.getY();
        orb.z = location.getZ();
        orb.reason = ExperienceOrb.SpawnReason.CUSTOM;
        return orb;
    }

    ExperienceOrb handle() {
        if (handle == null) {
            handle = (ExperienceOrb) Proxy.newProxyInstance(ExperienceOrb.class.getClassLoader(),
                    new Class<?>[]{ExperienceOrb.class}, this);
        }
        return handle;
    }

    long result(boolean picked) {
        return (picked ? 0L : Long.MIN_VALUE) | ((long) count << 32) |
                (mended ? 0x80000000L : 0L) | value;
    }

    void end() {
        callback = null;
        motionTick = Long.MIN_VALUE;
        loaded = id > 0 && count > 0 && value > 0;
    }

    private static long[] query(McWorld world, int id, int hint) {
        requirePrimary();
        if (!supported || !StoreView.isAttached() || BukkitBridge.world(world.dimensionId()) != world) return null;
        try {
            return NativeBridge.orbSnapshot(world.dimensionId(), id, hint);
        } catch (UnsatisfiedLinkError olderHost) {
            supported = false;
            return null;
        }
    }

    private boolean live() {
        return loaded && count > 0 && value > 0;
    }

    private void update(long[] row, int i, long tick) {
        // Reentrant world queries from a listener still see its tentative
        // value, count and removal, even before native commits the callback.
        if (callback == null) {
            value = (int) row[i + 1];
            count = (int) (row[i + 1] >>> 32);
            reason = reason((int) row[i] & 0xff);
            most = row[i + 3];
            least = row[i + 4];
            triggerMost = row[i + 5];
            triggerLeast = row[i + 6];
            x = Double.longBitsToDouble(row[i + 7]);
            y = Double.longBitsToDouble(row[i + 8]);
            z = Double.longBitsToDouble(row[i + 9]);
        }
        grounded = (row[i] & 0x100) != 0;
        age = (int) (row[i + 2] >>> 32);
        hint = (int) row[i + 2];
        vx = Double.longBitsToDouble(row[i + 10]);
        vy = Double.longBitsToDouble(row[i + 11]);
        vz = Double.longBitsToDouble(row[i + 12]);
        loaded = true;
        motionTick = tick;
    }

    public static List<ExperienceOrb> snapshotInWorld(McWorld world) {
        return decode(world, query(world, 0, -1));
    }

    /** Native prefilter only. Callers recheck exact Bukkit bounds and chunk
     * ownership, including when attached to a host without bounded snapshots. */
    public static List<ExperienceOrb> candidates(McWorld world, BoundingBox box, boolean anchors) {
        if (box == null || !bounded) return snapshotInWorld(world);
        requirePrimary();
        if (!supported || !StoreView.isAttached() || BukkitBridge.world(world.dimensionId()) != world) return List.of();
        try {
            long[] rows = NativeBridge.orbsInBox(world.dimensionId(), box.getMinX(), box.getMinY(), box.getMinZ(),
                    box.getMaxX(), box.getMaxY(), box.getMaxZ(), anchors ? 0 : dimensions().width() * .5,
                    anchors ? 0 : dimensions().height());
            return decode(world, rows);
        } catch (UnsatisfiedLinkError olderHost) {
            bounded = false;
            return snapshotInWorld(world);
        }
    }

    private static List<ExperienceOrb> decode(McWorld world, long[] rows) {
        if (rows == null || rows.length == 0) return List.of();
        if (rows.length % STRIDE != 0) throw new IllegalStateException("Incomplete experience orb snapshot");
        var result = new ArrayList<ExperienceOrb>(rows.length / STRIDE);
        long tick = NativeBridge.unsafeTicks();
        for (int i = 0; i < rows.length; i += STRIDE) {
            int wire = (int) (rows[i] >>> 32);
            var orb = resolve(world, wire, WireEntityUuid.EXPERIENCE_ORB.encode(wire));
            orb.update(rows, i, tick);
            if (orb.live()) result.add(orb.handle());
        }
        return result;
    }

    public static ExperienceOrb byUuid(McWorld world, UUID uuid) {
        int wire = WireEntityUuid.EXPERIENCE_ORB.decode(uuid);
        if (wire == 0) return null;
        requirePrimary();
        var ref = VIEWS.get(uuid);
        var cached = ref == null ? null : ref.get();
        long[] row = query(world, wire, cached == null ? -1 : cached.hint);
        if (row == null || row.length != STRIDE || (int) (row[0] >>> 32) != wire) return null;
        var orb = resolve(world, wire, uuid);
        orb.update(row, 0, NativeBridge.unsafeTicks());
        return orb.live() ? orb.handle() : null;
    }

    // A bulk query already populated every handle this tick. Retained handles
    // verify the wire ID on the next tick, even after native row compaction.
    private boolean refresh(boolean motion) {
        requirePrimary();
        if (id == 0) return false;
        if (callback != null && !motion) return live();
        if (!(world instanceof McWorld level) || !StoreView.isAttached()) return callback != null && live();
        long tick = NativeBridge.unsafeTicks();
        if (motionTick != tick) {
            long[] row = query(level, id, hint);
            if (row != null && row.length == STRIDE && (int) (row[0] >>> 32) == id) update(row, 0, tick);
            else {
                motionTick = tick;
                loaded = callback != null;
            }
        }
        return live();
    }

    private Set<Player> trackers() {
        if (!refresh(false) || !supported || !(world instanceof McWorld level)) return Set.of();
        int[] ids;
        try {
            ids = NativeBridge.orbTrackers(level.dimensionId(), id);
        } catch (UnsatisfiedLinkError olderHost) {
            supported = false;
            return Set.of();
        }
        if (ids == null || ids.length == 0) return Set.of();
        var result = new LinkedHashSet<Player>();
        for (int net : ids) {
            var player = PlayerRegistry.get(net);
            if (player != null && player.isOnline() && player.getWorld() == world) result.add(player);
        }
        return Collections.unmodifiableSet(result);
    }

    private static EntityDefaults.Entry dimensions() {
        return EntityDefaults.forType(EntityType.EXPERIENCE_ORB);
    }

    private BoundingBox bounds() {
        double r = dimensions().width() * .5;
        return new BoundingBox(x - r, y, z - r, x + r, y + dimensions().height(), z + r);
    }

    @Override public Object invoke(Object proxy, Method method, Object[] args) {
        String name = method.getName();
        var exposure = EntityExposure.forMethod(name);
        if (exposure != null) return refresh(false) && exposure.test(world, x, y, z,
                dimensions().width(), dimensions().height(), dimensions().eyeHeight());
        if ((name.startsWith("set") || name.equals("remove")) && callback != Thread.currentThread()) {
            throw new IllegalStateException("Experience orb changes require the active pickup callback");
        }
        return switch (name) {
            case "getExperience" -> { refresh(false); yield value; }
            case "setExperience" -> { value = Math.max(0, (int) args[0]); yield null; }
            case "getCount" -> { refresh(false); yield count; }
            case "setCount" -> { count = Math.max(0, (int) args[0]); yield null; }
            case "remove" -> { count = 0; yield null; }
            case "isDead" -> id == 0 ? count == 0 : !refresh(false);
            case "isValid", "isInWorld" -> refresh(false);
            case "getType" -> EntityType.EXPERIENCE_ORB;
            case "getName" -> "experience_orb";
            case "getSourceEntityId" -> id == 0 || (most | least) == 0 ? null : new UUID(most, least);
            case "getTriggerEntityId" -> (triggerMost | triggerLeast) == 0
                    ? null : new UUID(triggerMost, triggerLeast);
            case "isFromBottle" -> false;
            case "getSpawnReason" -> reason;
            case "getEntityId" -> id;
            case "getUniqueId" -> uuid;
            case "getWorld" -> world;
            case "getLocation" -> {
                refresh(false);
                if (args == null || args.length == 0) yield new Location(world, x, y, z);
                Location target = (Location) args[0];
                if (target != null) {
                    target.setWorld(world);
                    target.setX(x);
                    target.setY(y);
                    target.setZ(z);
                    target.setPitch(0);
                    target.setYaw(0);
                }
                yield target;
            }
            case "getX" -> { refresh(false); yield x; }
            case "getY" -> { refresh(false); yield y; }
            case "getZ" -> { refresh(false); yield z; }
            case "getYaw", "getPitch" -> 0f;
            case "getTicksLived" -> { refresh(true); yield age; }
            case "getVelocity" -> { refresh(true); yield new Vector(vx, vy, vz); }
            case "isOnGround" -> refresh(true) && grounded;
            case "getWidth" -> (double) dimensions().width();
            case "getHeight" -> (double) dimensions().height();
            case "getBoundingBox" -> { refresh(false); yield bounds(); }
            case "getChunk" -> {
                if (!refresh(false)) throw new IllegalStateException("Orb is no longer in a loaded chunk");
                int cx = (int) Math.floor(x) >> 4, cz = (int) Math.floor(z) >> 4;
                if (!world.isChunkLoaded(cx, cz)) throw new IllegalStateException("Orb chunk unloaded");
                yield world.getChunkAt(cx, cz);
            }
            case "getNearbyEntities" -> {
                if (!refresh(false)) yield new ArrayList<>();
                var area = bounds().expand((double) args[0], (double) args[1], (double) args[2]);
                yield new ArrayList<>(world.getNearbyEntities(area, other -> other != handle));
            }
            case "getTrackedBy", "getTrackedPlayers" -> trackers();
            case "getServer" -> Bukkit.getServer();
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> "ExperienceOrb[id=" + id + ", value=" + value + ", count=" + count + "]";
            default -> throw new UnsupportedOperationException("ExperienceOrb: " + name);
        };
    }
}
