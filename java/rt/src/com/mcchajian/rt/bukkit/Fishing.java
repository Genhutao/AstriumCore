package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.builtin.BukkitLootTable;
import com.mcchajian.rt.entity.McItem;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.inventory.InventoryLayout;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.CombatItem;
import io.papermc.paper.event.entity.FishHookStateChangeEvent;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.attribute.Attribute;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.FishHook.HookState;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerFishEvent.State;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/** Host-tick fishing simulation. Native owns line publication, motion impulses and awarded orbs. */
public final class Fishing {
    private static final ConcurrentHashMap<Integer, Fishing> LINES = new ConcurrentHashMap<>();
    private static final int MAX_CATCH_STACKS = 32;
    final McPlayer owner;
    final McWorld world;
    final int wire, actor, dimension;
    final UUID id;
    final Location position, origin;
    final FishingTimers timers;
    final FishHook handle;
    private final int luckBonus;
    private final PlayerInventoryImpl inventory;
    Vector velocity;
    HookState state = HookState.UNHOOKED;
    Entity target;
    int age;
    boolean grounded, removed, published, gravity = true, leftOwner;
    private boolean busy, pulled;
    private int dryTicks, groundTicks, groundX, groundY, groundZ, groundState;

    private Fishing(McPlayer owner, McWorld world, CombatItem rod, int wire, Location start, Vector speed) {
        this.owner = owner;
        this.world = world;
        this.wire = wire;
        this.actor = owner.getNetworkEntityId();
        this.dimension = world.dimensionId();
        this.id = WireEntityUuid.FISHING_BOBBER.encode(wire);
        this.position = start;
        this.origin = start.clone();
        this.velocity = speed;
        this.timers = new FishingTimers(PlayerProtection.level(rod, Enchantment.LURE));
        this.luckBonus = PlayerProtection.level(rod, Enchantment.LUCK_OF_THE_SEA);
        this.inventory = PlayerProtection.inventory(owner);
        this.handle = FishingView.create(this);
    }

    static FishHook active(McPlayer owner) {
        var line = LINES.get(owner.getNetworkEntityId());
        return line != null && line.owner == owner && !line.removed ? line.handle : null;
    }

    static FishHook byId(McWorld world, int wire) {
        if (!LINES.isEmpty()) for (var line : LINES.values()) {
            if (line.world == world && line.wire == wire && line.visible()) return line.handle;
        }
        return null;
    }

    static void addTo(List<Entity> out, McWorld world, BoundingBox box, boolean anchors) {
        if (LINES.isEmpty()) return;
        for (var line : LINES.values()) {
            if (line.world != world || !line.visible()) continue;
            if (box != null && !anchors && !box.overlaps(line.bounds())) continue;
            if (box != null && anchors && (line.position.getX() < box.getMinX() || line.position.getX() >= box.getMaxX()
                    || line.position.getZ() < box.getMinZ() || line.position.getZ() >= box.getMaxZ())) continue;
            out.add(line.handle);
        }
    }

    BoundingBox bounds() {
        double x = position.getX(), y = position.getY(), z = position.getZ();
        return new BoundingBox(x - .125, y, z - .125, x + .125, y + .25, z + .125);
    }

    boolean visible() { return published && !removed; }

    private static double spread(ThreadLocalRandom random) {
        return (random.nextDouble() - random.nextDouble()) * .0103365;
    }

    static Vector cast(Location eye, ThreadLocalRandom random) {
        double yaw = Math.toRadians(eye.getYaw()), pitch = Math.toRadians(eye.getPitch());
        double x = -Math.sin(yaw), z = Math.cos(yaw);
        double y = Math.clamp(-Math.tan(pitch), -5, 5);
        eye.add(x * .3, 0, z * .3);
        double scale = .5 + .6 / Math.sqrt(1 + y * y);
        return new Vector(x * (scale + spread(random)), y * (scale + spread(random)), z * (scale + spread(random)));
    }

    static boolean use(McPlayer owner, CombatItem rod, EquipmentSlot hand, float yaw, float pitch) {
        GameMode mode = owner.getGameMode();
        if (!(owner.getWorld() instanceof McWorld world) || !PlayerArrows.ready(owner, world, mode)
                || owner.isSleeping()) return false;
        int actor = owner.getNetworkEntityId();
        var existing = LINES.get(actor);
        if (existing != null) {
            if (existing.owner == owner && existing.world == world) return existing.retrieve(rod, hand, true) >= 0;
            existing.remove();
        }
        var eye = owner.getEyeLocation();
        if (Float.isFinite(yaw) && Float.isFinite(pitch)) {
            eye.setYaw(yaw);
            eye.setPitch(Math.clamp(pitch, -90f, 90f));
        }
        var speed = cast(eye, ThreadLocalRandom.current());
        int dimension = world.dimensionId();
        int wire = NativeBridge.fishHookPublish(actor, 0, dimension, eye.getX(), eye.getY(), eye.getZ(),
                speed.getX(), speed.getY(), speed.getZ(), -2, false);
        if (wire <= 0) return false;
        Fishing line = null;
        try {
            line = new Fishing(owner, world, rod, wire, eye, speed);
            if (LINES.putIfAbsent(actor, line) != null) return false;
            if (!line.allowed(State.FISHING, null, hand) || !line.ready(mode, rod)
                    || !PlayerArrows.launchAllowed(line.handle) || !line.ready(mode, rod)
                    || !line.publish()) return false;
            line.published = true;
            line.sound(Sound.ENTITY_FISHING_BOBBER_THROW);
            return true;
        } finally {
            if (line == null) unpublish(actor, wire, dimension);
            else if (!line.published) line.remove();
        }
    }

    private boolean ready(GameMode mode, CombatItem rod) {
        return !removed && PlayerArrows.ready(owner, world, mode) && !owner.isSleeping()
                && inventory.matchesEquipment(rod) && position.distanceSquared(owner.getLocation()) <= 1024;
    }

    private boolean allowed(State state, Entity caught, EquipmentSlot hand) {
        var manager = BukkitBridge.pluginManager();
        if (manager == null) return !removed;
        var event = new PlayerFishEvent(owner, caught, handle, hand, state);
        manager.call(event);
        return !removed && !event.isCancelled();
    }

    private void sound(Sound sound) {
        float pitch = .4f / (.8f + ThreadLocalRandom.current().nextFloat() * .4f);
        world.playSound(owner.getLocation(), sound, SoundCategory.NEUTRAL, .5f, pitch);
    }

    boolean publish() {
        return !removed && NativeBridge.fishHookPublish(actor, wire, dimension,
                position.getX(), position.getY(), position.getZ(), velocity.getX(), velocity.getY(), velocity.getZ(),
                target == null ? 0 : target.getEntityId(), timers.bite > 0) == wire;
    }

    private static void unpublish(int actor, int wire, int dimension) {
        NativeBridge.fishHookPublish(actor, wire, dimension, 0, 0, 0, 0, 0, 0, -1, false);
    }

    void remove() {
        if (removed) return;
        removed = true;
        LINES.remove(actor, this);
        unpublish(actor, wire, dimension);
    }

    public static void reset() {
        for (var line : LINES.values()) line.remove();
    }

    public static void tick() {
        if (LINES.isEmpty()) return;
        for (var line : LINES.values()) {
            if (!line.visible() || line.busy) continue;
            try {
                if (!line.live()) {
                    line.remove();
                    continue;
                }
                line.step();
                if (!line.removed && (!line.live() || !line.publish())) line.remove();
            } catch (RuntimeException | LinkageError failure) {
                line.remove();
                System.err.println("[fishing] removed invalid hook " + line.wire + ": " + failure);
            }
        }
    }

    private boolean live() {
        return PlayerArrows.ready(owner, world, owner.getGameMode()) && inventory.hasFishingRod()
                && position.distanceSquared(owner.getLocation()) <= 1024;
    }

    boolean canHook(Entity entity) {
        if (entity == null || entity == owner || entity.getWorld() != world || !entity.isValid() || entity.isDead())
            return false;
        if (entity instanceof Player player) return player.getGameMode() != GameMode.SPECTATOR && owner.canSee(player);
        return entity instanceof LivingEntity || entity instanceof Item;
    }

    private void change(HookState next) {
        if (removed || state == next) return;
        var manager = BukkitBridge.pluginManager();
        if (manager != null) manager.call(new FishHookStateChangeEvent(handle, next));
        if (!removed) state = next;
    }

    void attach(Entity entity) {
        if (entity != null && !canHook(entity)) throw new IllegalArgumentException("Target must be a live item or living entity in this world");
        if (entity != target) pulled = false;
        target = entity;
        grounded = false;
        if (entity != null) {
            timers.approach = timers.bite = timers.wait = 0;
            velocity.zero();
        }
        if (visible() && !publish()) remove();
    }

    boolean pull() {
        if (!visible() || pulled || !canHook(target)) return false;
        Vector impulse = owner.getLocation().toVector().subtract(position.toVector()).multiply(.1);
        pulled = NativeBridge.fishHookPull(actor, target.getEntityId(),
                impulse.getX(), impulse.getY(), impulse.getZ());
        return pulled;
    }

    private int cell(int x, int y, int z) {
        return NativeBridge.worldStateInDimension(dimension, x, y, z);
    }

    private void step() {
        ++age;
        if (target != null) {
            if (canHook(target)) {
                change(HookState.HOOKED_ENTITY);
                if (target != null && !removed) {
                    target.getLocation(position);
                    position.add(0, target.getHeight() * .8, 0);
                }
                return;
            }
            target = null;
            pulled = false;
        }
        if (state == HookState.HOOKED_ENTITY) change(HookState.UNHOOKED);
        if (removed || target != null) return;
        if (grounded) {
            if (cell(groundX, groundY, groundZ) == groundState) {
                if (++groundTicks >= 1200) remove();
                return;
            }
            groundTicks = 0;
            grounded = false;
        }
        int x = position.getBlockX(), y = position.getBlockY(), z = position.getBlockZ();
        int block = cell(x, y, z);
        if (block < 0) {
            remove();
            return;
        }
        if (FishingWater.water(block)) {
            double surface = BlockShapes.at(block, BlockShapes.FLUID, x, z).surfaceY();
            if (position.getY() - y <= surface + .015 || FishingWater.water(cell(x, y + 1, z))) {
                bob(x, y, z, surface);
                return;
            }
        }
        if (state == HookState.BOBBING) {
            ++dryTicks;
            if (dryTicks >= 10) timers.open = false;
        }
        if (gravity) velocity.setY(velocity.getY() - .03);
        double length = velocity.length();
        if (length < 1.0e-8) return;
        var hit = world.rayTrace(position, velocity, length, FluidCollisionMode.ALWAYS, true, .15, this::canHook);
        if (hit != null) {
            var point = hit.getHitPosition();
            var blockHit = hit.getHitBlock();
            if (blockHit != null) {
                int bx = blockHit.getX(), by = blockHit.getY(), bz = blockHit.getZ();
                int state = cell(bx, by, bz);
                if (FishingWater.water(state) && !BlockShapes.hasCollision(state)) {
                    position.setX(point.getX());
                    position.setY(point.getY() - .001);
                    position.setZ(point.getZ());
                    bob(bx, by, bz, BlockShapes.at(state, BlockShapes.FLUID, bx, bz).surfaceY());
                    return;
                }
            }
            var event = new ProjectileHitEvent(handle, hit.getHitEntity(), blockHit, hit.getHitBlockFace());
            var manager = BukkitBridge.pluginManager();
            if (manager != null) manager.call(event);
            if (removed || target != null) return;
            if (!event.isCancelled()) {
                if (hit.getHitEntity() != null) {
                    if (canHook(hit.getHitEntity())) {
                        attach(hit.getHitEntity());
                        change(HookState.HOOKED_ENTITY);
                        return;
                    }
                } else if (blockHit != null) {
                    groundX = blockHit.getX();
                    groundY = blockHit.getY();
                    groundZ = blockHit.getZ();
                    groundState = cell(groundX, groundY, groundZ);
                    if (groundState >= 0 && BlockShapes.hasCollision(groundState)) {
                        var stop = point.subtract(velocity.clone().normalize().multiply(.001));
                        position.setX(stop.getX());
                        position.setY(stop.getY());
                        position.setZ(stop.getZ());
                        grounded = true;
                        velocity.zero();
                        return;
                    }
                }
            }
        }
        position.add(velocity);
        velocity.multiply(.92);
        if (!leftOwner) leftOwner = !owner.getBoundingBox().overlaps(bounds());
    }

    boolean openWater() {
        return dryTicks < 10 && !removed && FishingWater.open(dimension,
                position.getBlockX(), position.getBlockY(), position.getBlockZ());
    }

    boolean raining() {
        return !removed && NativeBridge.worldPrecipitation(dimension,
                position.getBlockX(), position.getBlockY() + 1, position.getBlockZ()) == 1;
    }

    private void bob(int x, int y, int z, double surface) {
        if (state != HookState.BOBBING) {
            change(HookState.BOBBING);
            if (removed || target != null) return;
            velocity.setX(velocity.getX() * .3).setZ(velocity.getZ() * .3).setY(velocity.getY() * .2);
        }
        if (dryTicks > 0) --dryTicks;
        var random = ThreadLocalRandom.current();
        double top = y + (FishingWater.water(cell(x, y + 1, z)) ? 1.08 : surface);
        double offset = top - (timers.bite > 0 ? .29 : .055) - position.getY();
        double vertical = .68 * velocity.getY() + offset * .25;
        if (timers.bite > 0) vertical -= random.nextDouble() * .032;
        velocity.setX(velocity.getX() * .81).setZ(velocity.getZ() * .81).setY(vertical);
        double nextX = position.getX() + velocity.getX(), nextZ = position.getZ() + velocity.getZ();
        if (((int)Math.floor(nextX) != x || (int)Math.floor(nextZ) != z) &&
                !FishingWater.water(cell((int)Math.floor(nextX), y, (int)Math.floor(nextZ)))) {
            velocity.setX(0).setZ(0);
        }
        position.add(velocity);
        if (timers.approach > 0 || timers.bite > 0) timers.open = timers.open && openWater();
        else timers.open = true;
        boolean wet = timers.bite == 0 && timers.rain && random.nextFloat() < .25f && raining();
        boolean dark = timers.bite == 0 && timers.sky && random.nextFloat() < .5f
                && world.getSkyLightAt(x, y + 1, z) < 15;
        State next = timers.advance(FishingTimers.progress(wet, dark), random);
        if (next == State.LURED) {
            if (!allowed(next, null, null)) timers.approach = 0;
        } else if (next == State.BITE) {
            if (allowed(next, null, null) && target == null && timers.approach == 0) {
                timers.bite = random.nextInt(20, 41);
                velocity.setY(-.18);
                world.playSound(position, Sound.ENTITY_FISHING_BOBBER_SPLASH, SoundCategory.NEUTRAL,
                        .25f, 1f + (random.nextFloat() - random.nextFloat()) * .4f);
                world.spawnParticle(Particle.SPLASH, position.getX(), top, position.getZ(), 6, .14, .04, .14, .2);
                world.spawnParticle(Particle.FISHING, position.getX(), top, position.getZ(), 6, .14, .04, .14, .2);
            }
        } else if (next == State.FAILED_ATTEMPT) {
            allowed(next, null, null);
        } else if (timers.approach > 0 && timers.approach < 100) {
            timers.angle += (random.nextFloat() - random.nextFloat()) * 9.188f;
            double angle = Math.toRadians(timers.angle), distance = timers.approach * .1;
            double px = position.getX() + Math.sin(angle) * distance, pz = position.getZ() + Math.cos(angle) * distance;
            if (FishingWater.water(cell((int)Math.floor(px), y, (int)Math.floor(pz)))) {
                world.spawnParticle(Particle.FISHING, px, top, pz, 1, .04, 0, .04, .01);
            }
        }
    }

    int apiRetrieve(EquipmentSlot hand) {
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND)
            throw new IllegalArgumentException("Expected HAND or OFF_HAND");
        if (!visible() || busy) return 0;
        CombatItem rod = inventory.combatItem(hand == EquipmentSlot.HAND ? -1 : InventoryLayout.SLOT_OFFHAND);
        if (rod == null || rod.before().getType() != Material.FISHING_ROD)
            throw new IllegalStateException("No fishing rod in " + hand);
        // Paper exposes the wear amount to the caller. Only a network use applies it.
        return Math.max(0, retrieve(rod, hand, false));
    }

    /** A negative result means a veto, invalidated hand or failed native operation. */
    private int retrieve(CombatItem rod, EquipmentSlot hand, boolean useItem) {
        if (!visible() || busy) return -1;
        GameMode mode = owner.getGameMode();
        if (!ready(mode, rod)) return -1;
        busy = true;
        try {
            var action = new Reel(rod, hand, mode, useItem);
            int wear;
            Entity hooked = target;
            if (hooked != null) {
                wear = hooked instanceof Item ? 3 : 5;
                if (!canHook(hooked) || !allowed(State.CAUGHT_ENTITY, hooked, hand) || target != hooked
                        || !action.finish(wear, hooked)) return -1;
            } else if (timers.bite > 0) {
                var luck = owner.getAttribute(Attribute.LUCK);
                float bonus = luckBonus + (luck == null ? 0 : (float) luck.getValue());
                var stacks = BukkitLootTable.fishing(position.clone(), rod.before(), bonus, timers.open && openWater());
                if (stacks.size() > MAX_CATCH_STACKS)
                    throw new IllegalStateException("Fishing table produced more than " + MAX_CATCH_STACKS + " stacks");
                if (!action.catchAll(stacks, 0)) return -1;
                wear = 1;
            } else {
                wear = grounded ? 2 : 0;
                if (!allowed(grounded ? State.IN_GROUND : State.REEL_IN, null, hand)
                        || !action.finish(wear, null)) return -1;
            }
            try {
                if (action.experience > 0 && !NativeBridge.fishHookXp(actor, action.experience)) {
                    System.err.println("[fishing] failed to award experience to " + actor);
                }
            } finally {
                remove();
            }
            if (action.broken) PlayerProtection.broken(owner, rod);
            if (useItem) sound(Sound.ENTITY_FISHING_BOBBER_RETRIEVE);
            return wear;
        } finally {
            busy = false;
            if (useItem && owner.isOnline()) owner.updateInventory();
        }
    }

    private final class Reel {
        final CombatItem rod;
        final EquipmentSlot hand;
        final GameMode mode;
        final boolean applyWear;
        // Re-entrant listeners can remove a previously offered item, even
        // while another drop or the rod damage event is being evaluated.
        final java.util.ArrayList<McItem> rewards = new java.util.ArrayList<>();
        int experience;
        boolean broken;

        Reel(CombatItem rod, EquipmentSlot hand, GameMode mode, boolean applyWear) {
            this.rod = rod;
            this.hand = hand;
            this.mode = mode;
            this.applyWear = applyWear;
        }

        /** Reserve private rows outwards-in, publish only after the last event and the single debit. */
        boolean catchAll(List<ItemStack> stacks, int i) {
            if (i == stacks.size()) return finish(1, null);
            if (!ready(mode, rod) || target != null) return false;
            return McItem.spawnPrepared(stacks.get(i), position.clone(), world, 10, dimension, null,
                    item -> {
                        Vector towards = owner.getLocation().toVector().subtract(position.toVector());
                        double lift = Math.sqrt(towards.length()) * .08;
                        item.setVelocity(towards.multiply(.1).add(new Vector(0, lift, 0)));
                        rewards.add(item);
                        var event = new PlayerFishEvent(owner, item, handle, hand, State.CAUGHT_FISH);
                        event.setExpToDrop(ThreadLocalRandom.current().nextInt(1, 7));
                        var manager = BukkitBridge.pluginManager();
                        if (manager != null) manager.call(event);
                        if (event.isCancelled() || !ready(mode, rod) || target != null) return false;
                        experience = (int) Math.min(Integer.MAX_VALUE, (long) experience + Math.max(0, event.getExpToDrop()));
                        return true;
                    }, () -> catchAll(stacks, i + 1)) != null;
        }

        boolean finish(int wear, Entity expected) {
            if (!ready(mode, rod) || target != expected) return false;
            var next = applyWear ? PlayerProtection.preparedWear(owner, rod, wear, false) : rod.before();
            if (!ready(mode, rod) || target != expected) return false;
            for (McItem item : rewards) if (!item.isValid()) return false;
            synchronized (inventory) {
                if (!inventory.matchesEquipment(rod)) return false;
                if (expected != null && !pulled && !pull()) return false;
                if (next != rod.before() && !inventory.publishCombatWear(rod, next)) return false;
                broken = next == null;
                return true;
            }
        }
    }
}
