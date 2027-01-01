package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.player.PlayerRegistry;
import com.mcchajian.rt.store.StoreView;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LargeFireball;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/** Fireballs belong to the host. A deflection changes the owner but keeps this identity. */
final class FireballView implements InvocationHandler {
    private static final int STRIDE = 13;
    private static final WeakHashMap<UUID, WeakReference<FireballView>> VIEWS = new WeakHashMap<>();
    private static boolean supported = true;

    private final McWorld world;
    private final int wire;
    private final UUID uuid;
    private final LargeFireball handle;
    private final double[] row = new double[STRIDE];
    private long tick;
    private boolean removed;

    private FireballView(McWorld world, int wire, UUID uuid) {
        this.world = world;
        this.wire = wire;
        this.uuid = uuid;
        handle = (LargeFireball) Proxy.newProxyInstance(LargeFireball.class.getClassLoader(),
                new Class<?>[]{LargeFireball.class}, this);
    }

    private static double[] query(McWorld world, int wire) {
        McWorld.requireEntityThread();
        if (!supported || !StoreView.isAttached() || BukkitBridge.world(world.dimensionId()) != world) return null;
        try {
            return NativeBridge.worldFireballs(world.dimensionId(), wire);
        } catch (UnsatisfiedLinkError oldHost) {
            supported = false;
            return null;
        }
    }

    static boolean valid(double[] row, int i, int dimension) {
        if (row == null || i < 0 || i > row.length - STRIDE || dimension < 0 || dimension > 2 ||
                row[i+1] != dimension || row[i] != (int)row[i] || row[i] <= 0 ||
                row[i+2] != (int)row[i+2] || row[i+2] < 0 || row[i+3] != 0 && row[i+3] != 1 ||
                !Float.isFinite((float)row[i+10]) || row[i+10] < 0 ||
                row[i+11] != (int)row[i+11] || row[i+11] < 0 ||
                row[i+12] != 0 && row[i+12] != 1) return false;
        for (int j = 4; j < 10; j++) if (!Double.isFinite(row[i+j])) return false;
        return true;
    }

    private void update(double[] source, int first) {
        System.arraycopy(source, first, row, 0, STRIDE);
        tick = Bootstrap.playerTick();
    }

    private static LargeFireball restore(McWorld world, double[] source, int first) {
        int wire = (int)source[first];
        UUID uuid = WireEntityUuid.FIREBALL.encode(wire);
        var ref = VIEWS.get(uuid);
        var view = ref == null ? null : ref.get();
        if (view == null || view.world != world || view.removed) {
            view = new FireballView(world, wire, uuid);
            VIEWS.remove(uuid);
            VIEWS.put(uuid, new WeakReference<>(view));
        }
        view.update(source, first);
        return view.handle;
    }

    static LargeFireball byId(McWorld world, int wire) {
        if (wire <= 0) return null;
        var row = query(world, wire);
        return valid(row, 0, world.dimensionId()) && row.length == STRIDE && row[0] == wire
                ? restore(world, row, 0) : null;
    }

    static List<LargeFireball> snapshot(McWorld world, BoundingBox box, boolean anchors) {
        var source = query(world, 0);
        if (source == null || source.length == 0 || source.length % STRIDE != 0) return List.of();
        var result = new ArrayList<LargeFireball>();
        for (int i = 0; i < source.length; i += STRIDE) {
            if (!valid(source, i, world.dimensionId())) continue;
            if (box != null) {
                double x = source[i+4], y = source[i+5], z = source[i+6];
                if (anchors ? x < box.getMinX() || x >= box.getMaxX() || z < box.getMinZ() || z >= box.getMaxZ()
                        : x+.5 <= box.getMinX() || x-.5 >= box.getMaxX() || y+1 <= box.getMinY()
                        || y >= box.getMaxY() || z+.5 <= box.getMinZ() || z-.5 >= box.getMaxZ()) continue;
            }
            result.add(restore(world, source, i));
        }
        return result;
    }

    private boolean refresh(boolean force) {
        if (removed) return false;
        McWorld.requireEntityThread();
        if (!force && tick == Bootstrap.playerTick()) return true;
        var next = query(world, wire);
        if (!valid(next, 0, world.dimensionId()) || next.length != STRIDE || next[0] != wire) {
            removed = true;
            return false;
        }
        update(next, 0);
        return true;
    }

    private LivingEntity owner() {
        int id = (int)row[2];
        if (id <= 0) return null;
        if (row[3] == 0) return MobViews.byUuid(world, WireEntityUuid.MOB.encode(id));
        var player = PlayerRegistry.get(id);
        return player != null && player.getWorld() == world ? player : null;
    }

    private Set<Player> trackers() {
        if (!refresh(true)) return Set.of();
        int[] ids = NativeBridge.worldFireballTrackers(world.dimensionId(), wire);
        if (ids == null || ids.length == 0) return Set.of();
        var players = new LinkedHashSet<Player>();
        for (int id : ids) {
            var player = PlayerRegistry.get(id);
            if (player != null && player.getWorld() == world) players.add(player);
        }
        return Set.copyOf(players);
    }

    private float yaw() { return (float)Math.toDegrees(Math.atan2(row[7], row[9])); }
    private float pitch() { return (float)Math.toDegrees(Math.atan2(row[8], Math.hypot(row[7], row[9]))); }
    private Vector velocity() { return new Vector(row[7], row[8], row[9]); }
    private BoundingBox bounds() {
        return new BoundingBox(row[4]-.5, row[5], row[6]-.5, row[4]+.5, row[5]+1, row[6]+.5);
    }

    private Location location(Location dest) {
        if (dest == null) return null;
        dest.setWorld(world);
        dest.setX(row[4]);
        dest.setY(row[5]);
        dest.setZ(row[6]);
        dest.setYaw(yaw());
        dest.setPitch(pitch());
        return dest;
    }

    private void setVelocity(Vector v, boolean directionOnly) {
        if (v == null || !Double.isFinite(v.lengthSquared())) throw new IllegalArgumentException("Invalid velocity");
        if (!refresh(true)) throw new IllegalStateException("Fireball no longer present");
        if (directionOnly && v.lengthSquared() != 0) v = v.clone().normalize().multiply(velocity().length());
        double[] next = {v.getX(), v.getY(), v.getZ()};
        if (!NativeBridge.worldFireballAction(wire, 1, next)) throw new IllegalArgumentException("Velocity rejected");
        System.arraycopy(next, 0, row, 7, 3);
    }

    private void configure(Float radius, Boolean fire) {
        if (radius != null && (!Float.isFinite(radius) || radius < 0))
            throw new IllegalArgumentException("Invalid explosion radius");
        if (!refresh(true)) throw new IllegalStateException("Fireball no longer present");
        double[] values = {radius != null ? radius : row[10], fire == null ? row[12] : fire ? 1 : 0};
        if (!NativeBridge.worldFireballAction(wire, 2, values))
            throw new IllegalArgumentException("Fireball explosion settings rejected");
        row[10] = values[0];
        row[12] = values[1];
    }

    @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        switch (name) {
            case "getEntityId": return wire;
            case "getUniqueId": return uuid;
            case "getWorld": return world;
            case "getServer": return Bukkit.getServer();
            case "getName": return "fireball";
            case "getType": return EntityType.FIREBALL;
            case "getHeight": case "getWidth": return 1.;
            case "equals": return proxy == args[0];
            case "hashCode": return System.identityHashCode(proxy);
            case "toString": return "LargeFireball[id=" + wire + ", uuid=" + uuid + "]";
            case "isValid": case "isInWorld": return refresh(true);
            case "isDead": return !refresh(true);
            case "remove":
                if (refresh(true) && NativeBridge.worldFireballAction(wire, 0, new double[0])) removed = true;
                return null;
            case "setVelocity": case "setPower": case "setAcceleration": case "setDirection":
                setVelocity((Vector) args[0], name.equals("setDirection"));
                return null;
            case "setYield": configure((Float) args[0], null); return null;
            case "setIsIncendiary": configure(null, (Boolean) args[0]); return null;
            case "getTrackedBy": case "getTrackedPlayers": return trackers();
        }
        refresh(false);
        return switch (name) {
            case "getX" -> row[4];
            case "getY" -> row[5];
            case "getZ" -> row[6];
            case "getYaw" -> yaw();
            case "getPitch" -> pitch();
            case "getLocation" -> location(args == null ? new Location(world, 0, 0, 0) : (Location) args[0]);
            case "getBoundingBox" -> bounds();
            case "getChunk" -> world.getChunkAt((int)Math.floor(row[4]) >> 4, (int)Math.floor(row[6]) >> 4);
            case "getVelocity", "getDirection", "getAcceleration", "getPower" -> velocity();
            case "getTicksLived" -> (int)row[11];
            case "getYield" -> (float)row[10];
            case "isIncendiary" -> row[12] != 0;
            case "getDisplayItem" -> new ItemStack(Material.FIRE_CHARGE);
            case "getOwnerUniqueId" -> {
                if (row[3] == 0 && row[2] > 0) yield WireEntityUuid.MOB.encode((int)row[2]);
                var player = owner();
                yield player == null ? null : player.getUniqueId();
            }
            case "getShooter" -> owner();
            case "isOnGround", "hasGravity" -> false;
            case "canHitEntity" -> args[0] instanceof LivingEntity target && target.isValid() &&
                    target.getWorld() == world && target != owner();
            case "getNearbyEntities" -> new ArrayList<>(world.getNearbyEntities(bounds().expand(
                    (double)args[0], (double)args[1], (double)args[2]), other -> other != handle));
            default -> {
                if (method.isDefault()) yield InvocationHandler.invokeDefault(proxy, method, args);
                throw new UnsupportedOperationException("LargeFireball." + name);
            }
        };
    }
}
