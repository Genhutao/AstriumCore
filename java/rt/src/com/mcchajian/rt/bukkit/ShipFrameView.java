package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.player.PlayerRegistry;
import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import io.papermc.paper.event.player.PlayerItemFrameChangeEvent.ItemFrameChangeAction;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Rotation;
import org.bukkit.block.BlockFace;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/** One hanging frame per generated End ship. The host owns the item and
 * revalidates both the target and the attack after these listeners return. */
public final class ShipFrameView implements InvocationHandler {
    private static final int POP = 0, BREAK = 1, PHYSICS = 2, ROTATE = 3;
    private static final Rotation[] ROTATIONS = Rotation.values();
    private static ShipFrameView current;
    private static boolean supported = true;
    private final McWorld world;
    private final int wire;
    private final UUID uuid;
    private final ItemFrame handle;
    private final double x, y, z;
    private boolean mounted;
    private int rotation;

    private ShipFrameView(McWorld world, int[] row) {
        this.world = world;
        wire = row[0];
        uuid = WireEntityUuid.ITEM_FRAME.encode(wire);
        x = row[1] + .5;
        y = row[2] + .5;
        z = row[3] + .96875;
        handle = (ItemFrame) Proxy.newProxyInstance(ItemFrame.class.getClassLoader(),
                new Class<?>[]{ItemFrame.class}, this);
    }

    private static ShipFrameView find(McWorld world, int wire) {
        if (world == null || world.dimensionId() != 2 || wire < 0 || !supported) return null;
        McWorld.requireEntityThread();
        final int[] data;
        try {
            data = NativeBridge.shipFrameSnapshot(2, wire);
        } catch (UnsatisfiedLinkError oldHost) {
            supported = false;
            return null;
        }
        if (data == null || data.length != 6 || data[0] <= 0 || (wire != 0 && wire != data[0])
                || (data[4] != 0 && data[4] != 862) || data[5] < 0 || data[5] > 7
                || (data[4] == 0 && data[5] != 0)) return null;
        if (current == null || current.wire != data[0] || current.world != world)
            current = new ShipFrameView(world, data);
        current.mounted = data[4] != 0;
        current.rotation = data[5];
        return current;
    }

    static ItemFrame byId(McWorld world, int wire) {
        var frame = wire > 0 ? find(world, wire) : null;
        return frame == null ? null : frame.handle;
    }

    static void addTo(java.util.List<Entity> result, McWorld world, BoundingBox box, boolean anchors) {
        if (world.dimensionId() != 2) return;
        var frame = find(world, 0);
        if (frame == null) return;
        if (box == null || (anchors
                ? frame.x >= box.getMinX() && frame.x < box.getMaxX() && frame.z >= box.getMinZ() && frame.z < box.getMaxZ()
                : box.overlaps(frame.bounds()))) result.add(frame.handle);
    }

    private boolean live() { return find(world, wire) == this; }

    private BoundingBox bounds() {
        return new BoundingBox(x - .375, y - .375, z - .03125, x + .375, y + .375, z + .03125);
    }

    private Location position(Location target) {
        if (target == null) return null;
        target.setWorld(world);
        target.setX(x);
        target.setY(y);
        target.setZ(z);
        target.setYaw(180);
        target.setPitch(0);
        return target;
    }

    private Set<Player> trackers() {
        if (!live()) return Set.of();
        // The observer list contains both crystals and frames. Runtime IDs
        // are globally unique and a removed frame never inherits a new ID.
        var ids = NativeBridge.crystalTrackers(2, wire);
        if (ids == null || ids.length == 0) return Set.of();
        var players = new LinkedHashSet<Player>();
        for (int id : ids) {
            var player = PlayerRegistry.get(id);
            if (player != null && player.getWorld() == world) players.add(player);
        }
        return Set.copyOf(players);
    }

    private boolean present(McPlayer actor) {
        return actor != null && actor.isOnline() && !actor.isDead() && actor.getWorld() == world &&
                actor.getGameMode() != GameMode.SPECTATOR && !PlayerTeleports.transferring(actor)
                && world.getWorldBorder().isInside(new Location(world, x, y, z)) && live();
    }

    public static boolean act(int wire, int actor, int projectile, int operation, int hand) {
        if (wire <= 0 || projectile < 0 || operation < POP || operation > ROTATE) return false;
        var frame = find(BukkitBridge.world(2), wire);
        if (frame == null) return false;
        var plugins = BukkitBridge.pluginManager();
        if (operation == PHYSICS) {
            var event = new HangingBreakEvent(frame.handle, HangingBreakEvent.RemoveCause.PHYSICS);
            if (plugins != null) plugins.call(event);
            return !event.isCancelled() && frame.live();
        }
        var player = PlayerRegistry.get(actor);
        if (!frame.present(player) || frame.mounted != (operation != BREAK)) return false;
        if (operation == ROTATE) {
            if (projectile != 0 || (hand != 0 && hand != 1)) return false;
            var click = new PlayerInteractEntityEvent(player, frame.handle,
                    hand == 0 ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND);
            if (plugins != null) plugins.call(click);
            if (click.isCancelled() || !frame.present(player)) return false;
        } else {
            Entity direct = player;
            if (projectile != 0) {
                var arrow = ProjectileView.byId(projectile);
                if (arrow == null || arrow.getWorld() != frame.world || arrow.getShooter() != player) return false;
                direct = arrow;
            }
            if (operation == BREAK) {
                var event = new HangingBreakByEntityEvent(frame.handle, direct);
                if (plugins != null) plugins.call(event);
                return !event.isCancelled() && frame.present(player);
            }
            var source = DamageSource.builder(projectile > 0 ? DamageType.ARROW : DamageType.PLAYER_ATTACK)
                    .withDirectEntity(direct).withCausingEntity(player).build();
            var hit = new EntityDamageByEntityEvent(direct, frame.handle, projectile > 0
                    ? EntityDamageEvent.DamageCause.PROJECTILE : EntityDamageEvent.DamageCause.ENTITY_ATTACK, source, 1.);
            if (plugins != null) plugins.call(hit);
            if (hit.isCancelled() || !(hit.getFinalDamage() > 0) || !frame.present(player)) return false;
        }
        var elytra = new ItemStack(Material.ELYTRA);
        var change = new PlayerItemFrameChangeEvent(player, frame.handle, elytra.clone(),
                operation == POP ? ItemFrameChangeAction.REMOVE : ItemFrameChangeAction.ROTATE);
        if (plugins != null) plugins.call(change);
        // Decline unsupported item substitutions without consuming the original.
        return !change.isCancelled() && elytra.equals(change.getItemStack()) && frame.present(player);
    }

    @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        return switch (method.getName()) {
            case "getEntityId" -> wire;
            case "getUniqueId" -> uuid;
            case "getWorld" -> world;
            case "getServer" -> Bukkit.getServer();
            case "getType" -> EntityType.ITEM_FRAME;
            case "getName" -> "item_frame";
            case "getEntitySpawnReason" -> CreatureSpawnEvent.SpawnReason.CHUNK_GEN;
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> "ItemFrame[id=" + wire + ", uuid=" + uuid + "]";
            case "isValid", "isInWorld" -> live();
            case "isDead" -> !live();
            case "getItem" -> new ItemStack(live() && mounted ? Material.ELYTRA : Material.AIR);
            case "getItemDropChance" -> 1f;
            case "getRotation" -> live() ? ROTATIONS[rotation] : Rotation.NONE;
            case "getFacing" -> BlockFace.NORTH;
            case "getAttachedFace" -> BlockFace.SOUTH;
            case "getX" -> x;
            case "getY" -> y;
            case "getZ" -> z;
            case "getYaw" -> 180f;
            case "getPitch" -> 0f;
            case "getLocation" -> position(args == null ? new Location(world, 0, 0, 0) : (Location) args[0]);
            case "getHeight", "getWidth" -> .75;
            case "getBoundingBox" -> bounds();
            case "getTrackedBy", "getTrackedPlayers" -> trackers();
            case "getVelocity" -> new Vector();
            case "isOnGround", "isFixed", "isInvulnerable" -> false;
            case "isVisible", "isPersistent" -> true;
            case "getChunk" -> world.getChunkAt((int)Math.floor(x) >> 4, (int)Math.floor(z) >> 4);
            default -> {
                if (method.isDefault()) yield InvocationHandler.invokeDefault(proxy, method, args);
                throw new UnsupportedOperationException("Unsupported End-ship frame method " + method.getName());
            }
        };
    }
}
