package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.store.StoreView;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.WeakHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.EntityType;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/** World queries and placement events share one handle for each committed crystal. */
final class CrystalView implements InvocationHandler {
    static final int BOTTOM = 1, BEAM = 2, INVULNERABLE = 4, RESPAWN = 8, HEALING = 16;
    private static final int MUTABLE = BOTTOM | BEAM | INVULNERABLE;
    private static final int STRIDE = 9;
    private static final WeakHashMap<UUID, WeakReference<CrystalView>> VIEWS = new WeakHashMap<>();
    private static boolean supported = true;

    private final McWorld world;
    private final int wire, x, y, z;
    private final UUID uuid;
    private final EnderCrystal handle;
    private int flags, beamX, beamY, beamZ;
    private boolean pending, removed;

    private CrystalView(McWorld world, int wire, int x, int y, int z, UUID uuid) {
        this.world = world;
        this.wire = wire;
        this.x = x;
        this.y = y;
        this.z = z;
        this.uuid = uuid;
        handle = (EnderCrystal) Proxy.newProxyInstance(EnderCrystal.class.getClassLoader(),
                new Class<?>[]{EnderCrystal.class}, this);
    }

    /** No UUID entry until the inventory transaction has published the crystal. */
    static CrystalView pending(McWorld world, int wire, int x, int y, int z) {
        if (wire <= 0) throw new IllegalArgumentException("Invalid end crystal wire");
        var view = new CrystalView(world, wire, x, y, z, WireEntityUuid.END_CRYSTAL.encode(wire));
        view.pending = true;
        return view;
    }

    EnderCrystal handle() { return handle; }

    boolean publish(int actor, int expected) {
        if (removed || !pending) return false;
        if (NativeBridge.placeCrystal(1, actor, world.dimensionId(), x, y, z, expected, wire,
                flags & MUTABLE, beamX, beamY, beamZ) <= 0) return false;
        pending = false;
        return true;
    }

    void finish(boolean committed) {
        pending = false;
        removed = !committed;
        if (committed) remember();
    }

    private void remember() {
        // An equal, older key in a WeakHashMap must not own the new handle's lifetime.
        VIEWS.remove(uuid);
        VIEWS.put(uuid, new WeakReference<>(this));
    }

    private static int[] query(McWorld world, int wire) {
        McWorld.requireEntityThread();
        if (!supported || !StoreView.isAttached() || BukkitBridge.world(world.dimensionId()) != world) return null;
        try {
            return NativeBridge.crystalSnapshots(world.dimensionId(), wire);
        } catch (UnsatisfiedLinkError olderHost) {
            supported = false;
            return null;
        }
    }

    static boolean valid(int[] row, int i) {
        return row != null && i >= 0 && i <= row.length - STRIDE && row[i] > 0
                && row[i+1] >= -30_000_000 && row[i+1] < 30_000_000
                && row[i+3] >= -30_000_000 && row[i+3] < 30_000_000
                && row[i+2] >= -2048 && row[i+2] <= 2047
                && (row[i+4] & ~(MUTABLE | RESPAWN | HEALING)) == 0
                && (row[i+4] & (RESPAWN | HEALING)) != (RESPAWN | HEALING)
                && row[i+8] >= 0 && row[i+8] <= 2
                && ((row[i+4] & BEAM) == 0 ? row[i+5] == 0 && row[i+6] == 0 && row[i+7] == 0
                : validBeam(row[i+5], row[i+6], row[i+7]));
    }

    private static boolean validBeam(int x, int y, int z) {
        return x >= -30_000_000 && x <= 30_000_000 && z >= -30_000_000 && z <= 30_000_000
                && y >= -2048 && y <= 2047;
    }

    private boolean same(int[] row, int i) {
        return row[i] == wire && row[i+1] == x && row[i+2] == y && row[i+3] == z;
    }

    private void update(int[] row, int i) {
        flags = row[i+4];
        beamX = row[i+5];
        beamY = row[i+6];
        beamZ = row[i+7];
    }

    private static EnderCrystal restore(McWorld world, int[] row, int i) {
        var uuid = WireEntityUuid.END_CRYSTAL.encode(row[i]);
        var ref = VIEWS.get(uuid);
        CrystalView view = ref == null ? null : ref.get();
        if (view == null || view.removed || view.world != world || !view.same(row, i)) {
            view = new CrystalView(world, row[i], row[i+1], row[i+2], row[i+3], uuid);
            view.remember();
        }
        view.update(row, i);
        return view.handle;
    }

    static EnderCrystal byId(McWorld world, int wire) {
        if (wire <= 0) return null;
        int[] row = query(world, wire);
        return valid(row, 0) && row.length == STRIDE && row[0] == wire ? restore(world, row, 0) : null;
    }

    static List<EnderCrystal> snapshot(McWorld world, BoundingBox box, boolean anchors, int mask) {
        int[] rows = query(world, 0);
        if (rows == null || rows.length == 0 || rows.length % STRIDE != 0) return List.of();
        var result = new ArrayList<EnderCrystal>();
        for (int i = 0; i < rows.length; i += STRIDE) {
            if (!valid(rows, i) || (rows[i+4] & mask) != mask) continue;
            if (box != null) {
                double x = rows[i+1] + .5, y = rows[i+2] + 1., z = rows[i+3] + .5;
                if (anchors ? x < box.getMinX() || x >= box.getMaxX() || z < box.getMinZ() || z >= box.getMaxZ()
                        : x+1 <= box.getMinX() || x-1 >= box.getMaxX() || y+2 <= box.getMinY()
                        || y >= box.getMaxY() || z+1 <= box.getMinZ() || z-1 >= box.getMaxZ()) continue;
            }
            result.add(restore(world, rows, i));
        }
        return result;
    }

    private boolean refresh() {
        if (removed || pending) return !removed;
        var row = query(world, wire);
        if (!valid(row, 0) || row.length != STRIDE || !same(row, 0)) return false;
        update(row, 0);
        return true;
    }

    private void mutate(int bit, boolean value, Location beam) {
        McWorld.requireEntityThread();
        if (!refresh()) throw new IllegalStateException("End crystal is no longer in this world");
        int next = value ? flags | bit : flags & ~bit;
        int bx = beamX, by = beamY, bz = beamZ;
        if (bit == BEAM) {
            if (beam != null) {
                if (beam.getWorld() != world) throw new IllegalArgumentException("Beam target is in another world");
                beam.checkFinite();
            }
            bx = value ? beam.getBlockX() : 0;
            by = value ? beam.getBlockY() : 0;
            bz = value ? beam.getBlockZ() : 0;
            if (!validBeam(bx, by, bz)) throw new IllegalArgumentException("Beam target outside protocol bounds");
        }
        if (next == flags && bx == beamX && by == beamY && bz == beamZ) return;
        if (!pending && !NativeBridge.endAction(7, new int[]{world.dimensionId(), wire, next & MUTABLE, bx, by, bz})) {
            throw new IllegalStateException("Native end crystal update rejected");
        }
        flags = next;
        beamX = bx;
        beamY = by;
        beamZ = bz;
    }

    private java.util.Set<org.bukkit.entity.Player> trackers() {
        McWorld.requireEntityThread();
        if (pending || removed) return java.util.Set.of();
        int[] ids;
        try {
            ids = NativeBridge.crystalTrackers(world.dimensionId(), wire);
        } catch (UnsatisfiedLinkError olderHost) {
            return java.util.Set.of();
        }
        var viewers = new java.util.LinkedHashSet<org.bukkit.entity.Player>();
        if (ids != null) for (int id : ids) {
            var player = com.mcchajian.rt.player.PlayerRegistry.get(id);
            if (player != null && player.getWorld() == world) viewers.add(player);
        }
        return java.util.Set.copyOf(viewers);
    }

    private Location location(Location into) {
        if (into != null) {
            into.setWorld(world);
            into.setX(x + .5);
            into.setY(y + 1.);
            into.setZ(z + .5);
            into.setYaw(0);
            into.setPitch(0);
        }
        return into;
    }

    private BoundingBox bounds() {
        return new BoundingBox(x - .5, y + 1., z - .5, x + 1.5, y + 3., z + 1.5);
    }

    @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        var exposure = EntityExposure.forMethod(name);
        if (exposure != null) return refresh() && exposure.test(world, x + .5, y + 1., z + .5, 2., 2.,
                com.mcchajian.rt.entity.EntityDefaults.forType(EntityType.END_CRYSTAL).eyeHeight());
        return switch (name) {
            case "getEntityId" -> wire;
            case "getUniqueId" -> uuid;
            case "getWorld" -> world;
            case "getServer" -> Bukkit.getServer();
            case "getType" -> EntityType.END_CRYSTAL;
            case "getName" -> "end_crystal";
            case "getEntitySpawnReason" -> SpawnReason.DEFAULT;
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> "EnderCrystal[id=" + wire + ", uuid=" + uuid + "]";
            case "isValid", "isInWorld" -> !pending && refresh();
            case "isDead" -> !refresh();
            case "getX" -> x + .5;
            case "getY" -> y + 1.;
            case "getZ" -> z + .5;
            case "getYaw", "getPitch" -> 0f;
            case "getLocation" -> location(args == null ? new Location(world, 0, 0, 0) : (Location) args[0]);
            case "getHeight", "getWidth" -> 2.;
            case "getVelocity" -> new Vector();
            case "isOnGround" -> false;
            case "getBoundingBox" -> bounds();
            case "getTrackedBy", "getTrackedPlayers" -> trackers();
            case "getChunk" -> {
                if (!refresh()) throw new IllegalStateException("End crystal is no longer in this world");
                yield world.getChunkAt(x >> 4, z >> 4);
            }
            case "getNearbyEntities" -> new ArrayList<>(world.getNearbyEntities(
                    bounds().expand((double)args[0], (double)args[1], (double)args[2]), other -> other != handle));
            case "isShowingBottom" -> { refresh(); yield (flags & BOTTOM) != 0; }
            case "isInvulnerable" -> { refresh(); yield (flags & INVULNERABLE) != 0; }
            case "getBeamTarget" -> {
                refresh();
                yield (flags & BEAM) == 0 ? null : new Location(world, beamX, beamY, beamZ);
            }
            case "setShowingBottom" -> { mutate(BOTTOM, (boolean)args[0], null); yield null; }
            case "setInvulnerable" -> { mutate(INVULNERABLE, (boolean)args[0], null); yield null; }
            case "setBeamTarget" -> { mutate(BEAM, args[0] != null, (Location)args[0]); yield null; }
            case "remove" -> {
                McWorld.requireEntityThread();
                if (!removed && (pending || (refresh() && NativeBridge.endAction(8, new int[]{world.dimensionId(), wire})))) {
                    removed = true;
                }
                yield null;
            }
            default -> {
                if (method.isDefault()) yield InvocationHandler.invokeDefault(proxy, method, args);
                throw new UnsupportedOperationException("EnderCrystal." + name);
            }
        };
    }
}
