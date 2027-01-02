package com.mcchajian.rt.bukkit;

import com.destroystokyo.paper.event.player.PlayerElytraBoostEvent;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.CombatItem;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.FireworkExplodeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/**
 * Plain, owner-attached rockets. The native host owns IDs and observer sets.
 * The player's accepted movement is authoritative for the attached entity.
 */
public final class RocketBoost implements InvocationHandler {
    private static final ConcurrentHashMap<Integer, RocketBoost> ACTIVE = new ConcurrentHashMap<>();
    private static final Set<Integer> LAUNCHING = new HashSet<>();
    private static final int RESERVE = 0, PUBLISH = 1, DISCARD = 2, BURST = 3;

    private final McPlayer owner;
    private final McWorld world;
    private final int source, wire;
    private final UUID uuid;
    private final Firework handle;
    private final Location origin;
    private volatile Location pos;
    private volatile Vector velocity = new Vector();
    private volatile ItemStack item;
    private volatile int life, maxLife;
    private int component;
    private volatile boolean angled, published, removed;
    private boolean expiring;

    private RocketBoost(McPlayer owner, McWorld world, int wire, ItemStack item, int component) {
        this.owner = owner;
        this.world = world;
        this.source = owner.getNetworkEntityId();
        this.wire = wire;
        this.uuid = WireEntityUuid.FIREWORK_ROCKET.encode(wire);
        this.pos = this.origin = owner.getLocation();
        this.item = item;
        this.component = component;
        this.maxLife = duration(component);
        this.handle = (Firework) Proxy.newProxyInstance(Firework.class.getClassLoader(),
                new Class<?>[]{Firework.class}, this);
    }

    private static void requireHost() {
        if (BukkitBridge.pluginManager() != null && !Bukkit.isPrimaryThread())
            throw new IllegalStateException("Rocket updates must run on the server thread");
    }

    private static int duration(int component) {
        var random = ThreadLocalRandom.current();
        return 10 * (component == 0 ? 2 : component) + random.nextInt(6) + random.nextInt(7);
    }

    // Only publish a stack we can reproduce byte-for-byte in the metadata.
    // Never strip damage effects or custom data from an unhandled rocket.
    private static int component(ItemStack item) {
        if (item == null || item.isEmpty() || item.getType() != Material.FIREWORK_ROCKET || item.isModItem())
            return -1;
        byte[] patch = item.componentPatchBytes();
        if (patch.length == 2 && patch[0] == 0 && patch[1] == 0) return 0;
        if (patch.length < 5 || patch[0] != 1 || patch[1] != 0 || patch[2] != 67) return -1;
        int power = patch[3] & 255;
        if (power < 128) return patch.length == 5 && patch[4] == 0 ? power + 1 : -1;
        return patch.length == 6 && patch[4] == 1 && patch[5] == 0 ? power + 1 : -1;
    }

    static boolean use(McPlayer player, CombatItem current, EquipmentSlot hand) {
        try {
            return launch(player, current.before(), current, hand) != null;
        } finally {
            if (player.isOnline()) player.updateInventory();
        }
    }

    static Firework api(McPlayer player, ItemStack item) {
        requireHost();
        if (item == null || item.getType() != Material.FIREWORK_ROCKET || item.isEmpty())
            throw new IllegalArgumentException("Expected a firework rocket");
        return launch(player, item, null, null);
    }

    private static Firework launch(McPlayer player, ItemStack source, CombatItem current, EquipmentSlot hand) {
        int component = component(source);
        GameMode mode = player.getGameMode();
        if (component < 0 || !(player.getWorld() instanceof McWorld world) ||
                !PlayerArrows.ready(player, world, mode)) return null;
        var inventory = PlayerProtection.inventory(player);
        if (current != null && (!player.isGliding() || inventory.gliderSlot(false) < 0)) return null;
        int ownerId = player.getNetworkEntityId();
        if (!LAUNCHING.add(ownerId)) return null;
        int id = 0;
        RocketBoost rocket = null;
        try {
            id = NativeBridge.fireworkBoost(ownerId, 0, world.dimensionId(), RESERVE, component);
            if (id <= 0) return null;
            var display = source.clone();
            display.setAmount(1);
            rocket = new RocketBoost(player, world, id, display, component);
            boolean consume = false;
            if (current != null) {
                var event = new PlayerElytraBoostEvent(player, source.clone(), rocket.handle, hand);
                var plugins = BukkitBridge.pluginManager();
                if (plugins != null) plugins.call(event);
                if (event.isCancelled() || rocket.removed || !PlayerArrows.ready(player, world, mode)
                        || !player.isGliding() || inventory.gliderSlot(false) < 0 ||
                        !inventory.matchesEquipment(current)) return null;
                consume = mode != GameMode.CREATIVE && event.shouldConsume();
            }
            if (!PlayerArrows.launchAllowed(rocket.handle) || !PlayerArrows.ready(player, world, mode)) return null;
            if (current != null) {
                if (!player.isGliding() || inventory.gliderSlot(false) < 0 || player.hasCooldown(Material.FIREWORK_ROCKET)
                        || !inventory.commitThrow(current, consume, rocket::publish)) return null;
            } else if (!rocket.publish()) return null;
            rocket.published = true;
            ACTIVE.put(id, rocket);
            return rocket.handle;
        } finally {
            LAUNCHING.remove(ownerId);
            if (id > 0 && (rocket == null || !rocket.published)) {
                if (rocket != null) rocket.removed = true;
                NativeBridge.fireworkBoost(ownerId, id, world.dimensionId(), DISCARD, 0);
            }
        }
    }

    private boolean publish() {
        return !removed && NativeBridge.fireworkBoost(source, wire, world.dimensionId(), PUBLISH,
                component | (angled ? 512 : 0)) == wire;
    }

    private void finish(boolean burst) {
        if (removed) return;
        removed = true;
        if (published) {
            ACTIVE.remove(wire, this);
            NativeBridge.fireworkBoost(source, wire, world.dimensionId(), burst ? BURST : DISCARD, 0);
        }
    }

    public static void reset() {
        for (var boost : ACTIVE.values()) boost.removed = true;
        ACTIVE.clear();
        LAUNCHING.clear();
    }

    public static void tick() {
        if (ACTIVE.isEmpty()) return;
        for (var boost : ACTIVE.values()) {
            if (boost.removed || boost.expiring) continue;
            if (!PlayerArrows.ready(boost.owner, boost.world, boost.owner.getGameMode())) {
                boost.finish(false);
                continue;
            }
            var here = boost.owner.getLocation();
            var last = boost.pos;
            boost.velocity = new Vector(here.getX()-last.getX(), here.getY()-last.getY(), here.getZ()-last.getZ());
            boost.pos = here;
            if (boost.life < Integer.MAX_VALUE) ++boost.life;
            if (boost.life <= boost.maxLife) continue;
            boost.expiring = true;
            var event = new FireworkExplodeEvent(boost.handle);
            try {
                var plugins = BukkitBridge.pluginManager();
                if (plugins != null) plugins.call(event);
            } finally {
                boost.finish(!event.isCancelled());
            }
        }
    }

    static Firework byId(McWorld world, int wire) {
        var rocket = ACTIVE.get(wire);
        return rocket != null && rocket.world == world && !rocket.removed ? rocket.handle : null;
    }

    static void addTo(List<Entity> out, McWorld world, BoundingBox box, boolean anchors) {
        if (ACTIVE.isEmpty()) return;
        for (var rocket : ACTIVE.values()) {
            if (rocket.world != world || rocket.removed) continue;
            var p = rocket.pos;
            if (box != null && (anchors ? (p.getX() < box.getMinX() || p.getX() >= box.getMaxX() ||
                    p.getZ() < box.getMinZ() || p.getZ() >= box.getMaxZ()) : !box.overlaps(bounds(p)))) continue;
            out.add(rocket.handle);
        }
    }

    private static BoundingBox bounds(Location position) {
        double x=position.getX(), y=position.getY(), z=position.getZ();
        return new BoundingBox(x-.125, y, z-.125, x+.125, y+.25, z+.125);
    }

    private Set<Player> viewers() {
        if (!published || removed) return Set.of();
        var result = new LinkedHashSet<Player>();
        result.add(owner);
        var p = pos;
        for (Player player : owner.getTrackedBy())
            if (player instanceof McPlayer viewer && viewer.seesChunk(world, p.getBlockX() >> 4, p.getBlockZ() >> 4))
                result.add(player);
        return Collections.unmodifiableSet(result);
    }

    private void updateItem(ItemStack updated) {
        int value = component(updated);
        if (value < 0) throw new IllegalArgumentException("Expected a plain flight rocket");
        item = updated.clone();
        item.setAmount(1);
        component = value;
        maxLife = duration(value);
        if (published && !publish()) finish(false);
    }

    private boolean setLife(int ticks, boolean limit) {
        if (ticks < (limit ? 1 : 0)) throw new IllegalArgumentException("Invalid rocket lifetime");
        if (removed || life > maxLife) return false;
        if (limit) maxLife = ticks;
        else life = ticks;
        return true;
    }

    @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        var name = method.getName();
        if (name.startsWith("set") || name.equals("remove") || name.equals("detonate")) requireHost();
        var p = pos;
        switch (name) {
            case "remove": finish(false); return null;
            case "detonate": if (maxLife < Integer.MAX_VALUE) setLife(maxLife + 1, false); return null;
            case "setLife": return setLife((int)args[0],false);
            case "setMaxLife": return setLife((int)args[0],true);
            case "setTicksFlown": life = (int)args[0]; return null;
            case "setTicksToDetonate": maxLife = (int)args[0]; return null;
            case "setItem": updateItem((ItemStack)args[0]); return null;
            case "setFireworkMeta":
                var updated = item.clone();
                if (!updated.setItemMeta((FireworkMeta)args[0])) throw new IllegalArgumentException("Invalid rocket meta");
                updateItem(updated); return null;
            case "setShotAtAngle":
                angled = (boolean)args[0];
                if (published && !publish()) finish(false);
                return null;
            case "setAttachedTo": return !removed && args[0] == owner;
            case "getLocation":
                if (args == null) return p.clone();
                var result = (Location)args[0];
                if (result != null) {
                    result.setWorld(world);
                    result.setX(p.getX()); result.setY(p.getY()); result.setZ(p.getZ());
                    result.setYaw(p.getYaw()); result.setPitch(p.getPitch());
                }
                return result;
        }
        return switch (name) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "Firework[" + wire + "]";
            case "getEntityId" -> wire;
            case "getUniqueId" -> uuid;
            case "getType" -> EntityType.FIREWORK_ROCKET;
            case "getName" -> "firework_rocket";
            case "getWorld" -> world;
            case "getServer" -> Bukkit.getServer();
            case "getHeight", "getWidth" -> .25;
            case "getOrigin" -> origin.clone();
            case "getX" -> p.getX();
            case "getY" -> p.getY();
            case "getZ" -> p.getZ();
            case "getYaw" -> p.getYaw();
            case "getPitch" -> p.getPitch();
            case "getVelocity" -> velocity.clone();
            case "getBoundingBox" -> bounds(p);
            case "getChunk" -> world.getChunkAt(p.getBlockX() >> 4, p.getBlockZ() >> 4);
            case "isOnGround", "hasGravity", "hasLeftShooter", "canHitEntity" -> false;
            case "isValid", "isInWorld" -> published && !removed;
            case "isDead" -> removed;
            case "getTicksLived", "getTicksFlown", "getLife" -> life;
            case "getMaxLife", "getTicksToDetonate" -> maxLife;
            case "getAttachedTo", "getBoostedEntity", "getShooter" -> owner;
            case "getOwnerUniqueId", "getSpawningEntity" -> owner.getUniqueId();
            case "hasBeenShot" -> published;
            case "getItem" -> item.clone();
            case "getFireworkMeta" -> item.getItemMeta();
            case "isDetonated" -> life > maxLife;
            case "isShotAtAngle" -> angled;
            case "getTrackedBy", "getTrackedPlayers" -> viewers();
            case "isTrackedBy" -> viewers().contains(args[0]);
            case "getNearbyEntities" -> new ArrayList<>(world.getNearbyEntities(bounds(p).expand(
                    (double)args[0], (double)args[1], (double)args[2]), other -> other != proxy));
            default -> {
                if (method.isDefault()) yield InvocationHandler.invokeDefault(proxy,method,args);
                throw new UnsupportedOperationException("Attached rocket does not support " + name);
            }
        };
    }
}
