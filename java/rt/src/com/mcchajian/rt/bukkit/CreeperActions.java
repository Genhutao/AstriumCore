package com.mcchajian.rt.bukkit;

import com.destroystokyo.paper.event.entity.CreeperIgniteEvent;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.CombatItem;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.HandSlot;
import com.mcchajian.rt.player.PlayerRegistry;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.event.Event;
import org.bukkit.event.entity.CreeperPowerEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** The mob pool owns the fuse. All writes carry the revision observed before calling a listener. */
public final class CreeperActions {
    private CreeperActions() {}

    // All access is on the host thread. Guard only re-entry into the same callback for the same mob.
    private static final Set<Integer> LIGHTING = new HashSet<>(), POWERING = new HashSet<>();
    private static boolean supported = true;
    private static final int POWER = 0, MAX_FUSE = 1, FUSE = 2, RADIUS = 3, IGNITE = 4, EXPLODE = 5;

    public record State(boolean powered, int maxFuse, int fuse, int radius, boolean ignited,
                        int igniter, int swell, int revision) {
        static State parse(int[] row) {
            if (row == null || row.length != 8 || (row[0] & ~1) != 0 || row[1] < 1 || row[1] > 32767 ||
                    row[2] < 0 || row[2] > row[1] || row[3] < 0 || row[3] > 32 || (row[4] & ~1) != 0 ||
                    row[5] < 0 || row[4] == 0 && row[5] != 0 || row[6] != -1 && row[6] != 1 ||
                    row[7] <= 0) return null;
            return new State(row[0] != 0, row[1], row[2], row[3], row[4] != 0, row[5], row[6], row[7]);
        }
    }

    private static State read(int dim, int wire) {
        if (!supported) return null;
        try {
            return State.parse(NativeBridge.creeperState(dim, wire));
        } catch (UnsatisfiedLinkError legacy) {
            supported = false;
            return null;
        }
    }

    public static State snapshot(Creeper creeper) {
        McWorld.requireEntityThread();
        if (!(creeper.getWorld() instanceof McWorld world) ||
                WireEntityUuid.MOB.decode(creeper.getUniqueId()) != creeper.getEntityId()) return null;
        return read(world.dimensionId(), creeper.getEntityId());
    }

    static Creeper source(McWorld world, int wire) {
        return world != null && wire > 0 && MobViews.byUuid(world, WireEntityUuid.MOB.encode(wire)) instanceof Creeper c
                ? c : null;
    }

    private static Entity owner(McWorld world, int wire) {
        if (wire <= 0) return null;
        Entity actor = PlayerRegistry.get(wire);
        if (actor == null) actor = MobViews.byUuid(world, WireEntityUuid.MOB.encode(wire));
        return actor != null && actor.getWorld() == world && actor.isValid() && !actor.isDead() ? actor : null;
    }

    private static void dispatch(Event event) {
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
    }

    private static boolean change(int dim, int wire, int op, int value, State state) {
        return NativeBridge.creeperAction(dim, wire, op, value, state.revision);
    }

    private static boolean approve(Creeper creeper, boolean ignite) {
        var event = new CreeperIgniteEvent(creeper, ignite);
        dispatch(event);
        return !event.isCancelled() && event.isIgnited() == ignite;
    }

    static int checked(int number, int min, int max) {
        if (number < min || number > max) throw new IllegalArgumentException("Expected " + min + ".." + max);
        return number;
    }

    /** Called only for Creeper-specific methods on an existing CombatMob proxy. */
    public static Object invoke(Creeper creeper, String method, Object[] args) {
        var state = snapshot(creeper);
        if (state == null) throw new IllegalStateException("Creeper is no longer available");
        var world = (McWorld)creeper.getWorld();
        int dim = world.dimensionId(), wire = creeper.getEntityId();
        switch (method) {
            case "isPowered": return state.powered;
            case "getMaxFuseTicks": return state.maxFuse;
            case "getFuseTicks": return state.fuse;
            case "getExplosionRadius": return state.radius;
            case "isIgnited": return state.ignited;
            case "getIgniter": return owner(world, state.igniter);
            case "setPowered": {
                if (!POWERING.add(wire)) return null;
                try {
                    boolean value = (boolean)args[0];
                    var event = new CreeperPowerEvent(creeper, value ? CreeperPowerEvent.PowerCause.SET_ON
                            : CreeperPowerEvent.PowerCause.SET_OFF);
                    dispatch(event);
                    if (!event.isCancelled()) change(dim, wire, POWER, value ? 1 : 0, state);
                } finally {
                    POWERING.remove(wire);
                }
                return null;
            }
            case "ignite":
            case "setIgnited": {
                boolean ignite = method.equals("ignite") || (boolean)args[0];
                if (ignite == state.ignited || !LIGHTING.add(wire)) return null;
                try {
                    Entity cause = method.equals("ignite") && args != null && args.length > 0 ? (Entity)args[0] : null;
                    int id = cause != null ? cause.getEntityId() : 0;
                    if (cause != null && owner(world, id) != cause)
                        throw new IllegalArgumentException("Expected a live igniter in the same world");
                    if (approve(creeper, ignite)) change(dim, wire, IGNITE, ignite ? id : -1, state);
                } finally {
                    LIGHTING.remove(wire);
                }
                return null;
            }
            case "setMaxFuseTicks": change(dim, wire, MAX_FUSE, checked((int)args[0], 1, 32767), state); break;
            case "setFuseTicks": change(dim, wire, FUSE, checked((int)args[0], 0, state.maxFuse), state); break;
            case "setExplosionRadius": change(dim, wire, RADIUS, checked((int)args[0], 0, 32), state); break;
            case "explode": change(dim, wire, EXPLODE, 0, state); break;
            default: throw new UnsupportedOperationException("Creeper." + method);
        }
        return null;
    }

    private static boolean current(McPlayer player, PlayerInventoryImpl inventory, HandSlot slot,
                                   McWorld world, GameMode mode, Location eye, BooleanSupplier sameItem) {
        return sameItem.getAsBoolean() && !player.isSleeping() && !player.hasCooldown(slot.before()) &&
                PlayerBuckets.current(player, inventory, slot, world, mode, eye);
    }

    /** The host already checked reach, line of sight and entity visibility for this interaction. */
    public static int use(int dimension, int wire, int actor, int hand) {
        McWorld.requireEntityThread();
        if (hand < 0 || hand > 1 || dimension < 0 || dimension > 2 || actor <= 0 || wire <= 0) return 0;
        var player = PlayerRegistry.get(actor);
        if (player == null || !(player.getWorld() instanceof McWorld world) || world.dimensionId() != dimension)
            return 0;
        var inventory = PlayerProtection.inventory(player);
        var equipment = hand == 0 ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND;
        var slot = inventory.handSlot(equipment);
        if (slot == null || slot.before() == null || slot.before().isModItem()) return 0;
        boolean tool = slot.before().getType() == Material.FLINT_AND_STEEL;
        if (!tool && slot.before().getType() != Material.FIRE_CHARGE) return 0;
        var creeper = source(world, wire);
        var state = creeper == null ? null : read(dimension, wire);
        if (state == null) return 0;
        var mode = player.getGameMode();
        var eye = player.getEyeLocation();
        var sameItem = inventory.watchHand(slot);
        if (mode == GameMode.SPECTATOR || !LIGHTING.add(wire)) return 1;
        boolean success = false;
        try {
            if (!current(player, inventory, slot, world, mode, eye, sameItem)) return 1;
            var click = new PlayerInteractEntityEvent(player, creeper, equipment);
            dispatch(click);
            if (click.isCancelled() || state.ignited || !current(player, inventory, slot, world, mode, eye, sameItem) ||
                    !state.equals(read(dimension, wire)) || !approve(creeper, true) ||
                    !current(player, inventory, slot, world, mode, eye, sameItem) ||
                    !state.equals(read(dimension, wire))) return 1;
            CombatItem wear = tool ? new CombatItem(slot.index(), slot.before()) : null;
            ItemStack next;
            if (tool) next = PlayerProtection.preparedWear(player, wear, 1, false);
            else {
                next = slot.proposal();
                if (mode != GameMode.CREATIVE) next.setAmount(next.getAmount() - 1);
            }
            if (!current(player, inventory, slot, world, mode, eye, sameItem)) return 1;
            success = inventory.commitBucket(slot, next, null,
                    () -> sameItem.getAsBoolean() && change(dimension, wire, IGNITE, actor, state)) == 1;
            if (success && tool && next == null) PlayerProtection.broken(player, wear);
            return success ? (tool ? 2 : 3) : 1;
        } finally {
            LIGHTING.remove(wire);
            if (!success && player.isOnline() && player.getWorld() == world && !PlayerTeleports.transferring(player))
                player.updateInventory();
        }
    }

    public static long prime(int dimension, int wire, float radius) {
        McWorld.requireEntityThread();
        if (dimension < 0 || dimension > 2 || !Float.isFinite(radius) || radius < 0 || radius > 32) return -1;
        var creeper = source(BukkitBridge.world(dimension), wire);
        if (creeper == null) return -1;
        var event = new ExplosionPrimeEvent(creeper, radius, false);
        dispatch(event);
        if (event.isCancelled() || !creeper.isValid() || event.getRadius() > 32) return -1;
        return DragonEvents.explosion(event.getRadius(), event.getFire());
    }
}
