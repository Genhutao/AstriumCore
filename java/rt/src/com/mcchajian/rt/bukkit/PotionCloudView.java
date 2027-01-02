package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.inventory.PotionMetaImpl;
import com.mcchajian.rt.player.PlayerRegistry;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.potion.PotionType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/** One finite, native-persisted lingering cloud. Reapplication history is session-local. */
@SuppressWarnings("deprecation")
public final class PotionCloudView implements InvocationHandler, AutoCloseable {
    static final int LINGERING = 1, CLOUD = 2;
    private static final int STRIDE = 22, MAX_AGE = 72_000;
    private static final int STEP = 9, ON_USE = 10, SCALE = 11, RADIUS = 12, AGE = 15,
            DURATION = 16, WAIT = 17, REAPPLY = 18, DURATION_ON_USE = 19;
    private static final Map<Integer, PotionCloudView> ACTIVE = new HashMap<>();

    private final long[] row = new long[STRIDE];
    private final int wire;
    private final UUID uuid;
    private final McWorld world;
    final AreaEffectCloud handle;
    private final Map<UUID, Integer> affected = new HashMap<>();
    private boolean reserved, removed;

    private PotionCloudView(int wire, UUID uuid, McWorld world) {
        this.wire = wire;
        this.uuid = uuid;
        this.world = world;
        handle = (AreaEffectCloud) Proxy.newProxyInstance(AreaEffectCloud.class.getClassLoader(),
                new Class<?>[]{AreaEffectCloud.class}, this);
    }

    static boolean matches(long[] rows, int first) {
        return (rows[first+13] & ProjectileView.POTION) != 0 && rows[first+14] == CLOUD;
    }

    static AreaEffectCloud view(long[] rows, int first) {
        int wire = (int) rows[first];
        var instance = ACTIVE.get(wire);
        if (instance == null || !instance.same(rows, first)) {
            var uuid = new UUID(rows[first+2], rows[first+3]);
            instance = new PotionCloudView(wire, uuid, BukkitBridge.world((int) rows[first+1]));
            ACTIVE.put(wire, instance);
        }
        System.arraycopy(rows, first, instance.row, 0, STRIDE);
        return instance.handle;
    }

    static PotionCloudView propose(org.bukkit.entity.ThrownPotion potion) {
        var world = (McWorld) potion.getWorld();
        int id = NativeBridge.reserveArrow();
        if (id <= 0) return null;
        boolean prepared = false;
        try {
            var cloud = new PotionCloudView(id, UUID.randomUUID(), world);
            cloud.reserved = true;
            long[] row = cloud.row;
            row[0] = id;
            row[1] = world.dimensionId();
            row[2] = cloud.uuid.getMostSignificantBits();
            row[3] = cloud.uuid.getLeastSignificantBits();
            cloud.owner(potion.getOwnerUniqueId());
            var at = potion.getLocation();
            cloud.number(6, at.getX());
            cloud.number(7, at.getY());
            cloud.number(8, at.getZ());
            cloud.number(STEP, -3f / 600f);
            cloud.number(ON_USE, -.5f);
            cloud.number(SCALE, .25f);
            cloud.number(RADIUS, 3f);
            cloud.packed(PotionMetaImpl.encode(potion.getItem()));
            row[14] = CLOUD;
            row[DURATION] = 600;
            row[WAIT] = 10;
            row[REAPPLY] = 20;
            prepared = true;
            return cloud;
        } finally {
            if (!prepared) NativeBridge.writeArrow(id, true, null);
        }
    }

    boolean publish(boolean allowEmpty) {
        if (!reserved || removed || (!allowEmpty && effects().isEmpty())) return false;
        if (!NativeBridge.writeArrow(wire, true, row)) return false;
        reserved = false;
        ACTIVE.put(wire, this);
        return true;
    }

    @Override public void close() {
        if (!reserved) return;
        NativeBridge.writeArrow(wire, true, null);
        removed = true;
        reserved = false;
    }

    private boolean same(long[] source, int first) {
        return source[first] == wire && source[first+1] == world.dimensionId()
                && source[first+2] == uuid.getMostSignificantBits() && source[first+3] == uuid.getLeastSignificantBits();
    }

    /** One revision for all fields read by a data command, including the
     * duration scale which is persisted but not exposed by AreaEffectCloud. */
    public record Snapshot(int age, int duration, int waitTime, int reapplicationDelay, int durationOnUse,
                           float radius, float radiusOnUse, float radiusPerTick, float durationScale,
                           UUID owner, PotionType potion) {}

    public static Snapshot snapshot(AreaEffectCloud cloud) {
        McWorld.requireEntityThread();
        if (!Proxy.isProxyClass(cloud.getClass()) ||
                !(Proxy.getInvocationHandler(cloud) instanceof PotionCloudView view) ||
                view.reserved || !view.refresh()) return null;
        return new Snapshot((int)view.row[AGE], (int)view.row[DURATION], (int)view.row[WAIT],
                (int)view.row[REAPPLY], (int)view.row[DURATION_ON_USE], (float)view.number(RADIUS),
                (float)view.number(ON_USE), (float)view.number(STEP), (float)view.number(SCALE),
                view.owner(), view.base());
    }

    private boolean refresh() {
        if (removed) return false;
        if (reserved) return true;
        var now = NativeBridge.arrowSnapshot(world.dimensionId(), wire);
        if (now == null || now.length != STRIDE || !same(now, 0) || !matches(now, 0)) return false;
        System.arraycopy(now, 0, row, 0, STRIDE);
        return true;
    }

    private void save() {
        if (!reserved && !NativeBridge.writeArrow(wire, false, row)) {
            refresh();
            throw new IllegalStateException("Cloud was replaced");
        }
    }

    private void remove() {
        if (removed || !refresh()) return;
        if (reserved || NativeBridge.writeArrow(wire, false, null)) {
            removed = true;
            ACTIVE.remove(wire, this);
        }
    }

    static void reset() {
        for (var instance : ACTIVE.values()) instance.removed = true;
        ACTIVE.clear();
    }

    static void tick(int wire) {
        McWorld.requireEntityThread();
        if (wire < 0) {
            var gone = ACTIVE.remove(-wire);
            if (gone != null) gone.removed = true;
            return;
        }
        var now = NativeBridge.arrowSnapshot(-1, wire);
        if (now == null || now.length != STRIDE || !matches(now, 0)) return;
        view(now, 0);
        ACTIVE.get(wire).apply();
    }

    private void apply() {
        var effects = effects();
        if (effects.isEmpty()) return;
        int age = (int) row[AGE];
        affected.values().removeIf(until -> age >= until);
        double radius = number(RADIUS);
        var at = location(new Location(world, 0, 0, 0));
        var targets = new ArrayList<LivingEntity>();
        for (var target : world.getNearbyLivingEntities(at.clone().add(0, .25, 0), radius, .25, radius)) {
            if (!PotionImpacts.eligible(target, world) || affected.containsKey(target.getUniqueId())) continue;
            var point = target.getLocation();
            double dx = at.getX() - point.getX(), dz = at.getZ() - point.getZ();
            if (dx * dx + dz * dz <= radius * radius) targets.add(target);
        }
        if (targets.isEmpty()) return;
        var event = new AreaEffectCloudApplyEvent(handle, targets);
        var manager = BukkitBridge.pluginManager();
        if (manager != null) manager.call(event);
        if (event.isCancelled() || !refresh()) return;
        var seen = new HashSet<UUID>();
        // Each recipient is accepted once even if a listener adds the same entity twice.
        for (var target : new ArrayList<>(event.getAffectedEntities())) {
            if (!PotionImpacts.eligible(target, world) || !seen.add(target.getUniqueId())) continue;
            affected.put(target.getUniqueId(), age + (int) row[REAPPLY]);
            for (var effect : effects) {
                PotionImpacts.apply(handle, source(), target, effect, number(SCALE), .5,
                        EntityPotionEffectEvent.Cause.AREA_EFFECT_CLOUD);
                if (!refresh()) return;
            }
            if (number(ON_USE) == 0 && row[DURATION_ON_USE] == 0) continue;
            double next = Math.min(32, number(RADIUS) + number(ON_USE));
            long duration = Math.min(MAX_AGE, row[DURATION] + row[DURATION_ON_USE]);
            if (next < .5 || duration <= 0) {
                remove();
                return;
            }
            number(RADIUS, (float) next);
            row[DURATION] = duration;
            save();
        }
    }

    private UUID owner() { return (row[4] | row[5]) == 0 ? null : new UUID(row[4], row[5]); }
    private void owner(UUID id) {
        row[4] = id == null ? 0 : id.getMostSignificantBits();
        row[5] = id == null ? 0 : id.getLeastSignificantBits();
    }
    private McPlayer source() { return owner() == null ? null : PlayerRegistry.byUuid(owner()); }
    private double number(int index) { return Double.longBitsToDouble(row[index]); }
    private void number(int index, double value) { row[index] = Double.doubleToLongBits(value); }
    private int packed() { return (int) (row[13] >>> 32); }
    private void packed(int data) { row[13] = ProjectileView.POTION | (long) data << 32; }
    private PotionType base() { return PotionMetaImpl.decode(packed()); }
    private List<org.bukkit.potion.PotionEffect> effects() {
        var type = base();
        return type == null ? List.of() : type.getPotionEffects();
    }
    private Location location(Location into) {
        if (into == null) return null;
        into.setWorld(world);
        into.setX(number(6)); into.setY(number(7)); into.setZ(number(8));
        into.setYaw(0); into.setPitch(0);
        return into;
    }
    private BoundingBox bounds() {
        double x = number(6), y = number(7), z = number(8), r = number(RADIUS);
        return new BoundingBox(x-r, y, z-r, x+r, y+.5, z+r);
    }
    private Set<Player> viewers() {
        if (reserved || !refresh()) return Set.of();
        var result = new LinkedHashSet<Player>();
        var ids = NativeBridge.arrowTrackers(world.dimensionId(), wire);
        if (ids != null) for (int id : ids) {
            var observer = PlayerRegistry.get(id);
            if (observer != null && observer.getWorld() == world) result.add(observer);
        }
        return Set.copyOf(result);
    }
    private static int ticks(Object value, boolean negative) {
        int time = (Integer) value;
        if (time < (negative ? -MAX_AGE : 0) || time > MAX_AGE)
            throw new IllegalArgumentException("Cloud time is out of range");
        return time;
    }
    private static float distance(Object value, boolean negative) {
        float n = (Float) value;
        if (!Float.isFinite(n) || n < (negative ? -32 : 0) || n > 32)
            throw new IllegalArgumentException("Cloud radius is out of range");
        return n;
    }
    private void color(Color color) {
        packed((packed() & ~(0xffffff << 6)) | color.asRGB() << 6);
    }

    private void mutate(String name, Object[] args) {
        if (!refresh()) throw new IllegalStateException("Cloud is no longer present");
        Object value = args[0];
        switch (name) {
            case "setDuration" -> row[DURATION] = ticks(value, false);
            case "setWaitTime" -> row[WAIT] = ticks(value, false);
            case "setReapplicationDelay" -> row[REAPPLY] = ticks(value, false);
            case "setDurationOnUse" -> row[DURATION_ON_USE] = ticks(value, true);
            case "setRadius" -> number(RADIUS, distance(value, false));
            case "setRadiusOnUse" -> number(ON_USE, distance(value, true));
            case "setRadiusPerTick" -> number(STEP, distance(value, true));
            case "setBasePotionType" -> packed(PotionMetaImpl.encode((PotionType) value));
            case "setBasePotionData" -> packed(PotionMetaImpl.encode(PotionMetaImpl.modern((org.bukkit.potion.PotionData) value)));
            case "setColor" -> color((Color) value);
            case "setParticle" -> {
                if (value != Particle.ENTITY_EFFECT) throw new UnsupportedOperationException("Cloud particle " + value);
                if (args.length > 1 && args[1] != null) color((Color) args[1]);
            }
            case "setOwnerUniqueId" -> owner((UUID) value);
            case "setSource" -> {
                if (value != null && !(value instanceof McPlayer)) throw new IllegalArgumentException("Expected player");
                owner(value == null ? null : ((McPlayer) value).getUniqueId());
            }
            default -> throw new UnsupportedOperationException("AreaEffectCloud." + name);
        }
        save();
    }

    @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        switch (name) {
            case "equals": return proxy == args[0];
            case "hashCode": return System.identityHashCode(this);
            case "toString": return "AreaEffectCloud[" + wire + "]";
            case "getEntityId": return wire;
            case "getUniqueId": return uuid;
            case "getWorld": return world;
            case "getType": return EntityType.AREA_EFFECT_CLOUD;
            case "getName": return "area_effect_cloud";
            case "getServer": return Bukkit.getServer();
        }
        McWorld.requireEntityThread();
        if (name.startsWith("set")) { mutate(name, args); return null; }
        if ("remove".equals(name)) { remove(); return null; }
        boolean live = refresh();
        return switch (name) {
            case "isValid", "isInWorld" -> !reserved && live;
            case "isDead" -> !live;
            case "getSource" -> source();
            case "getOwnerUniqueId" -> owner();
            case "getDuration" -> (int) row[DURATION];
            case "getWaitTime" -> (int) row[WAIT];
            case "getReapplicationDelay" -> (int) row[REAPPLY];
            case "getDurationOnUse" -> (int) row[DURATION_ON_USE];
            case "getTicksLived" -> (int) row[AGE];
            case "getRadius" -> (float) number(RADIUS);
            case "getRadiusOnUse" -> (float) number(ON_USE);
            case "getRadiusPerTick" -> (float) number(STEP);
            case "getBasePotionType" -> base();
            case "getBasePotionData" -> PotionMetaImpl.legacy(base());
            case "getColor" -> Color.fromRGB((packed() >>> 6) & 0xffffff);
            case "getParticle" -> Particle.ENTITY_EFFECT;
            case "getCustomEffects" -> List.of();
            case "hasCustomEffects", "hasCustomEffect", "removeCustomEffect" -> false;
            case "clearCustomEffects" -> null;
            case "getHeight" -> .5;
            case "getWidth" -> 2 * number(RADIUS);
            case "getLocation" -> location(args == null ? new Location(world,0,0,0) : (Location) args[0]);
            case "getX" -> number(6);
            case "getY" -> number(7);
            case "getZ" -> number(8);
            case "getYaw", "getPitch" -> 0f;
            case "getVelocity" -> new Vector();
            case "getBoundingBox" -> bounds();
            case "hasGravity", "isOnGround" -> false;
            case "getTrackedBy", "getTrackedPlayers" -> viewers();
            case "isTrackedBy" -> viewers().contains(args[0]);
            case "getChunk" -> world.getChunkAt((int)Math.floor(number(6)) >> 4, (int)Math.floor(number(8)) >> 4);
            case "getNearbyEntities" -> new ArrayList<>(world.getNearbyEntities(bounds().expand((double)args[0],
                    (double)args[1], (double)args[2]), entity -> entity != proxy));
            default -> {
                var exposure = EntityExposure.forMethod(name);
                if (exposure != null) yield live && exposure.test(world, number(6), number(7), number(8), 2*number(RADIUS), .5, .425);
                if (method.isDefault()) yield InvocationHandler.invokeDefault(proxy, method, args);
                throw new UnsupportedOperationException("AreaEffectCloud." + name);
            }
        };
    }
}
