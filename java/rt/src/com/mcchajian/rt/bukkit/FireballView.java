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
import org.bukkit.entity.Projectile;
import org.bukkit.entity.ShulkerBullet;
import org.bukkit.entity.WitherSkull;
import org.bukkit.entity.SmallFireball;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/** Fireballs belong to the host. A deflection changes the owner but keeps this identity. */
final class FireballView implements InvocationHandler {
    private static final int LEGACY = 13, STRIDE = 14, LARGE = 52, SMALL = 118, SKULL = 147, BULLET = 113;
    private static final double SMALL_SIZE = .3125;
    private static final WeakHashMap<UUID, WeakReference<FireballView>> VIEWS = new WeakHashMap<>();
    private static boolean supported = true;

    private final McWorld world;
    private final int wire;
    private final UUID uuid;
    private final Projectile handle;
    private final EntityType type;
    private final double size;
    private final double[] row = new double[LEGACY];
    private long tick;
    private boolean removed;

    private FireballView(McWorld world, int wire, UUID uuid, int kind) {
        this.world = world;
        this.wire = wire;
        this.uuid = uuid;
        type = switch (kind) {
            case SMALL -> EntityType.SMALL_FIREBALL;
            case SKULL -> EntityType.WITHER_SKULL;
            case BULLET -> EntityType.SHULKER_BULLET;
            default -> EntityType.FIREBALL;
        };
        size = kind == LARGE ? 1 : SMALL_SIZE;
        Class<? extends Projectile> api = switch (kind) {
            case SMALL -> SmallFireball.class;
            case SKULL -> WitherSkull.class;
            case BULLET -> ShulkerBullet.class;
            default -> LargeFireball.class;
        };
        handle = (Projectile) Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api}, this);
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

    /** Hosts predating blazes return 13 fields. Resolve a 182-field ambiguity once per snapshot. */
    static int stride(double[] data, int dimension) {
        if (data == null || data.length == 0) return 0;
        if (data.length % STRIDE != 0) return data.length % LEGACY == 0 ? LEGACY : 0;
        if (data.length % LEGACY != 0) return STRIDE;
        for (int off = 0; off < data.length; off += STRIDE) {
            if (!valid(data, off, dimension, STRIDE)) {
                for (int old = 0; old < data.length; old += LEGACY)
                    if (!valid(data, old, dimension, LEGACY)) return 0;
                return LEGACY;
            }
        }
        return STRIDE;
    }

    static boolean valid(double[] row, int i, int dimension) {
        return valid(row, i, dimension, stride(row, dimension));
    }

    private static boolean valid(double[] row, int i, int dimension, int stride) {
        if (stride == 0 || i < 0 || i > row.length - stride || i % stride != 0 ||
                (stride == STRIDE && row[i+13] != LARGE && row[i+13] != SMALL && row[i+13] != SKULL && row[i+13] != BULLET) ||
                (stride == STRIDE && row[i+13] == BULLET && (row[i+10] != 0 || row[i+12] != 0)) ||
                dimension < 0 || dimension > 2 ||
                row[i+1] != dimension || row[i] != (int)row[i] || row[i] <= 0 ||
                row[i+2] != (int)row[i+2] || row[i+2] < 0 || row[i+3] != 0 && row[i+3] != 1 ||
                !Float.isFinite((float)row[i+10]) || row[i+10] < 0 ||
                row[i+11] != (int)row[i+11] || row[i+11] < 0 ||
                row[i+12] != (int)row[i+12] || row[i+12] < 0 ||
                row[i+12] > (stride == STRIDE && row[i+13] == SKULL ? 3 : 1)) return false;
        for (int j = 4; j < 10; j++) if (!Double.isFinite(row[i+j])) return false;
        return true;
    }

    private void update(double[] source, int first) {
        System.arraycopy(source, first, row, 0, LEGACY);
        tick = Bootstrap.playerTick();
    }

    private int kind() {
        if (type == EntityType.SHULKER_BULLET) return BULLET;
        return type == EntityType.WITHER_SKULL ? SKULL : type == EntityType.SMALL_FIREBALL ? SMALL : LARGE;
    }

    private static Projectile restore(McWorld world, double[] source, int first, int stride) {
        int wire = (int)source[first];
        int kind = stride == STRIDE ? (int)source[first+13] : LARGE;
        UUID uuid = WireEntityUuid.FIREBALL.encode(wire);
        var ref = VIEWS.get(uuid);
        var view = ref == null ? null : ref.get();
        if (view == null || view.world != world || view.removed || view.kind() != kind) {
            view = new FireballView(world, wire, uuid, kind);
            VIEWS.remove(uuid);
            VIEWS.put(uuid, new WeakReference<>(view));
        }
        view.update(source, first);
        return view.handle;
    }

    static Projectile byId(McWorld world, int wire) {
        if (wire <= 0) return null;
        var row = query(world, wire);
        return valid(row, 0, world.dimensionId()) && row.length <= STRIDE && row[0] == wire
                ? restore(world, row, 0, row.length) : null;
    }

    static List<Projectile> snapshot(McWorld world, BoundingBox box, boolean anchors) {
        var source = query(world, 0);
        int width = stride(source, world.dimensionId());
        if (width == 0) return List.of();
        var result = new ArrayList<Projectile>();
        for (int i = 0; i < source.length; i += width) {
            if (!valid(source, i, world.dimensionId(), width)) continue;
            if (box != null) {
                double x = source[i+4], y = source[i+5], z = source[i+6];
                double size = width == STRIDE && source[i+13] != LARGE ? SMALL_SIZE : 1.;
                double half = size / 2;
                if (anchors ? x < box.getMinX() || x >= box.getMaxX() || z < box.getMinZ() || z >= box.getMaxZ()
                        : x+half <= box.getMinX() || x-half >= box.getMaxX() || y+size <= box.getMinY()
                        || y >= box.getMaxY() || z+half <= box.getMinZ() || z-half >= box.getMaxZ()) continue;
            }
            result.add(restore(world, source, i, width));
        }
        return result;
    }

    private boolean refresh(boolean force) {
        if (removed) return false;
        McWorld.requireEntityThread();
        if (!force && tick == Bootstrap.playerTick()) return true;
        var next = query(world, wire);
        if (!valid(next, 0, world.dimensionId()) || next.length > STRIDE || next[0] != wire ||
                (next.length == STRIDE ? next[13] : LARGE) != kind()) {
            removed = true;
            return false;
        }
        update(next, 0);
        return true;
    }

    private LivingEntity owner() {
        int id = (int)row[2];
        if (id <= 0) return null;
        if (row[3] == 0) return MobViews.byWire(world, id);
        var player = PlayerRegistry.get(id);
        return player != null && player.getWorld() == world ? player : null;
    }

    private void setShooter(Object shooter) {
        if (!refresh(true)) throw new IllegalStateException("Fireball no longer present");
        int id = 0;
        boolean player = shooter instanceof Player;
        if (shooter != null) {
            if (!(shooter instanceof LivingEntity entity) || entity.getWorld() != world || entity.isDead() ||
                    !entity.isValid() || (id = entity.getEntityId()) <= 0 ||
                    (player ? PlayerRegistry.get(id) != shooter :
                            MobViews.byWire(world, id) != shooter)) {
                throw new IllegalArgumentException("Expected a live shooter in the same world");
            }
        }
        double[] values = {id, player ? 1 : 0};
        if (!NativeBridge.worldFireballAction(wire, 3, values))
            throw new IllegalArgumentException("Shooter rejected");
        row[2] = values[0];
        row[3] = values[1];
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
        double half = size / 2;
        return new BoundingBox(row[4]-half, row[5], row[6]-half, row[4]+half, row[5]+size, row[6]+half);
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
        double[] values = {radius != null ? radius : row[10], fire == null ? (int)row[12] & 1 : fire ? 1 : 0};
        if (!NativeBridge.worldFireballAction(wire, 2, values))
            throw new IllegalArgumentException("Fireball explosion settings rejected");
        row[10] = values[0];
        row[12] = ((int)row[12] & 2) | (int)values[1];
    }

    private void setCharged(boolean charged) {
        if (type != EntityType.WITHER_SKULL || !refresh(true) ||
                !NativeBridge.worldFireballAction(wire, 4, new double[]{charged ? 1 : 0}))
            throw new IllegalStateException("Wither skull no longer present");
        row[12] = ((int)row[12] & 1) | (charged ? 2 : 0);
    }

    @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        var exposure = EntityExposure.forMethod(name);
        if (exposure != null) {
            return refresh(false) && exposure.test(world, row[4], row[5], row[6],
                    size, size, com.mcchajian.rt.entity.EntityDefaults.forType(type).eyeHeight());
        }
        if (type == EntityType.SHULKER_BULLET && ShulkerFlight.accepts(name)) {
            if (!refresh(true)) throw new IllegalStateException("Shulker bullet has expired");
            return ShulkerFlight.invoke(world, wire, name, args);
        }
        switch (name) {
            case "getEntityId": return wire;
            case "getUniqueId": return uuid;
            case "getWorld": return world;
            case "getServer": return Bukkit.getServer();
            case "getName": return type.getKey().getKey();
            case "getType": return type;
            case "getHeight": case "getWidth": return size;
            case "equals": return proxy == args[0];
            case "hashCode": return System.identityHashCode(proxy);
            case "toString": return type.name() + "[id=" + wire + ", uuid=" + uuid + "]";
            case "isValid": case "isInWorld": return refresh(true);
            case "isDead": return !refresh(true);
            case "remove":
                if (refresh(true) && NativeBridge.worldFireballAction(wire, 0, new double[0])) removed = true;
                return null;
            case "setVelocity": case "setPower": case "setAcceleration": case "setDirection":
                setVelocity((Vector) args[0], name.equals("setDirection"));
                return null;
            case "setShooter": setShooter(args[0]); return null;
            case "setCharged": setCharged((Boolean)args[0]); return null;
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
            case "isIncendiary" -> ((int)row[12] & 1) != 0;
            case "isCharged" -> ((int)row[12] & 2) != 0;
            case "getDisplayItem" -> new ItemStack(Material.FIRE_CHARGE);
            case "getOwnerUniqueId" -> {
                if (row[3] == 0 && row[2] > 0) {
                    var live = owner();
                    yield live == null ? WireEntityUuid.MOB.encode((int)row[2]) : live.getUniqueId();
                }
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
                throw new UnsupportedOperationException(type.name() + "." + name);
            }
        };
    }
}
