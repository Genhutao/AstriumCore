package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.chat.MessageBridge;
import com.mcchajian.rt.inventory.InventoryLayout;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.CombatItem;
import com.mcchajian.rt.player.PlayerRegistry;
import io.papermc.paper.event.player.PlayerItemCooldownEvent;
import io.papermc.paper.event.player.PlayerItemGroupCooldownEvent;
import io.papermc.paper.event.player.PlayerShieldDisableEvent;
import io.papermc.paper.event.player.PlayerStopUsingItemEvent;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import net.kyori.adventure.key.Key;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Host-thread use of either hand, including shields, food, drinks and cooldown groups. */
final class PlayerItemUse {
    static final int DURATION = 72000;
    private final McPlayer owner;
    private volatile Active active;
    private volatile boolean handReset;
    private boolean completing;
    private PlayerArrows.Aim drawAim;
    private int crossbowTicks;
    private int inventoryFeedback;
    private volatile int delay = 5;
    private final HashMap<NamespacedKey, Long> cooldowns = new HashMap<>();
    private volatile long nextExpiry = Long.MAX_VALUE;
    // The native scope epoch changes only on join, leave or completed chunk
    // publication. A stale viewer needs the current byte when it returns.
    private final HashMap<Integer, Integer> handViews = new HashMap<>();

    PlayerItemUse(McPlayer owner) { this.owner = owner; }

    private record Active(CombatItem item, EquipmentSlot hand, long until, World world,
                          int duration, GameMode mode) {
        int remaining() { return (int) Math.clamp(until - Bootstrap.playerTick(), 0, duration); }
        int held() { return duration - remaining(); }
        boolean shield() { return item.before().getType() == Material.SHIELD; }
    }

    private static void requireHost() {
        if (BukkitBridge.pluginManager() != null && !org.bukkit.Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Player item use must run on the primary thread");
        }
    }

    private static NamespacedKey key(Key name) {
        if (name == null) throw new IllegalArgumentException("Missing cooldown group");
        return name instanceof NamespacedKey value ? value : new NamespacedKey(name.namespace(), name.value());
    }

    static NamespacedKey group(Material type) {
        if (type == null || type.isAir() || !type.isItem()) throw new IllegalArgumentException("Expected an item");
        return type.getKey();
    }

    static NamespacedKey group(ItemStack stack) {
        if (stack == null) throw new IllegalArgumentException("Missing item");
        return group(stack.getType());
    }

    int cooldown(Key group) {
        final var id = key(group);
        if (nextExpiry == Long.MAX_VALUE) return 0;
        synchronized (cooldowns) {
            final var end = cooldowns.get(id);
            return end == null ? 0 : (int) Math.max(0, end - Bootstrap.playerTick());
        }
    }

    void setCooldown(Material type, Key group, int ticks) {
        requireHost();
        if (ticks < 0) throw new IllegalArgumentException("Negative cooldown");
        final var id = key(group);
        if (id.toString().length() > 32767) throw new IllegalArgumentException("Cooldown group too long");
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) {
            var event = type == null ? new PlayerItemGroupCooldownEvent(owner, id, ticks)
                                     : new PlayerItemCooldownEvent(owner, type, id, ticks);
            plugins.call(event);
            if (event.isCancelled()) return;
            ticks = event.getCooldown();
        }
        synchronized (cooldowns) {
            if (ticks == 0) {
                cooldowns.remove(id);
                if (cooldowns.isEmpty()) nextExpiry = Long.MAX_VALUE;
            } else {
                long until = Bootstrap.playerTick() + ticks;
                cooldowns.put(id, until);
                nextExpiry = Math.min(until, nextExpiry);
            }
        }
        publishCooldown(id, ticks);
    }

    private void publishCooldown(NamespacedKey id, int ticks) {
        if (owner.getEntityId() <= 0 || PlayerRegistry.get(owner.getEntityId()) != owner) return;
        var payload = new ByteArrayOutputStream(32);
        var group = id.toString().getBytes(StandardCharsets.UTF_8);
        McPlayer.writeVarInt(payload, group.length);
        payload.writeBytes(group);
        McPlayer.writeVarInt(payload, ticks);
        MessageBridge.sendTo(owner.getEntityId(), 0x16, payload.toByteArray());
    }

    private void expireCooldowns(long now) {
        java.util.ArrayList<NamespacedKey> expired = null;
        synchronized (cooldowns) {
            long next = Long.MAX_VALUE;
            var cursor = cooldowns.entrySet().iterator();
            while (cursor.hasNext()) {
                var row = cursor.next();
                if (row.getValue() <= now) {
                    if (expired == null) expired = new java.util.ArrayList<>();
                    expired.add(row.getKey());
                    cursor.remove();
                } else next = Math.min(next, row.getValue());
            }
            nextExpiry = next;
        }
        if (expired != null) for (var id : expired) publishCooldown(id, 0);
    }

    // Connection-side transition. Invalidate the snapshot immediately. The
    // host owns handViews and will publish the cleared state on its next tick.
    void invalidate() {
        active = null;
        handReset = true;
    }

    int tick(double health, boolean viewsChanged) {
        final boolean reset = handReset;
        if (reset) {
            handReset = false;
            viewsChanged = true;
        }
        // Ordinary players incur no inventory lookup or extra JNI call.
        if (nextExpiry != Long.MAX_VALUE) {
            long now = Bootstrap.playerTick();
            if (now >= nextExpiry) expireCooldowns(now);
        }
        final var state = active;
        if (state != null && (health <= 0 || owner.getGameMode() != state.mode ||
                (viewsChanged && owner.getWorld() != state.world) ||
                !PlayerProtection.inventory(owner).matchesEquipment(state.item))) {
            clear(false);
        } else if (state != null && crossbowTicks != 0) {
            if (state.held() >= crossbowTicks) finishLoading(state);
            else PlayerCrossbows.sound(owner, state.item, state.held(), crossbowTicks);
            if (viewsChanged && active != null) publishHand(state.hand == EquipmentSlot.OFF_HAND ? 3 : 1);
        } else if (state != null && state.remaining() == 0) {
            complete();
        } else if (viewsChanged && (reset || state != null || !handViews.isEmpty())) {
            publishHand(state == null ? 0 : state.hand == EquipmentSlot.OFF_HAND ? 3 : 1);
        }
        int result = inventoryFeedback;
        inventoryFeedback = 0;
        return result;
    }

    int delay() { return delay; }
    void delay(int ticks) {
        if (ticks < 0) throw new IllegalArgumentException("Negative shield delay");
        delay = ticks;
    }

    /** An air click has no block to use. Its item decision is independent. */
    private boolean usingTargetedItem;

    String beginNetwork(EquipmentSlot hand) {
        return beginNetwork(hand, Float.NaN, Float.NaN);
    }

    String beginNetwork(EquipmentSlot hand, float yaw, float pitch) {
        requireHost();
        owner.books.close();
        if (usingTargetedItem || active != null || PlayerTeleports.transferring(owner) || owner.getHealth() <= 0) {
            return "UNAVAILABLE";
        }
        var inventory = PlayerProtection.inventory(owner);
        var held = inventory.targetedUseInHand(hand);
        if (held != null) {
            if (cooldown(group(held.before())) > 0) return "COOLDOWN";
            usingTargetedItem = true;
            try {
                if (held.before().getType() == Material.ENDER_EYE)
                    return PlayerEnderEyes.use(owner, inventory, held, hand, yaw, pitch);
                return PlayerBuckets.use(owner, inventory, held, hand, yaw, pitch);
            } finally {
                usingTargetedItem = false;
            }
        }
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null && org.bukkit.event.player.PlayerInteractEvent.getHandlerList()
                .getRegisteredListeners().length > 0) {
            var world = owner.getWorld();
            var mode = owner.getGameMode();
            var source = inventory.handSlot(hand);
            if (source == null) return "UNAVAILABLE";
            var event = new org.bukkit.event.player.PlayerInteractEvent(owner,
                    org.bukkit.event.block.Action.RIGHT_CLICK_AIR,
                    source.before() == null ? null : source.proposal(), null,
                    org.bukkit.block.BlockFace.SELF, hand);
            plugins.call(event);
            if (event.useItemInHand() == org.bukkit.event.Event.Result.DENY || active != null
                    || !owner.isOnline() || owner.getWorld() != world || owner.getGameMode() != mode
                    || PlayerTeleports.transferring(owner)
                    || PlayerRegistry.get(owner.getNetworkEntityId()) != owner
                    || !inventory.currentHandSlot(source)) {
                owner.updateInventory();
                return "UNAVAILABLE";
            }
        }
        String result = begin(hand, yaw, pitch);
        if ("DRAWING".equals(result)) {
            var eye = owner.getEyeLocation();
            drawAim = new PlayerArrows.Aim(yaw, pitch, eye.getYaw(), eye.getPitch());
        }
        return result;
    }

    String begin(EquipmentSlot hand) { return begin(hand, Float.NaN, Float.NaN); }

    private String begin(EquipmentSlot hand, float yaw, float pitch) {
        requireHost();
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) {
            throw new IllegalArgumentException("Expected a hand slot");
        }
        final var mode = owner.getGameMode();
        if (completing || mode == GameMode.SPECTATOR || owner.getHealth() <= 0) return "UNAVAILABLE";
        var inv = PlayerProtection.inventory(owner);
        if (active != null) {
            if (inv.matchesEquipment(active.item)) return "BUSY";
            clear(false);
        }
        var item = inv.combatItem(hand == EquipmentSlot.HAND ? -1 : InventoryLayout.SLOT_OFFHAND);
        if (item == null) return "EMPTY";
        if (cooldown(group(item.before())) > 0) return "COOLDOWN";
        if (item.before().getType() == Material.WRITABLE_BOOK || item.before().getType() == Material.WRITTEN_BOOK)
            return owner.books.begin(hand);
        if (item.before().getType() == Material.FIREWORK_ROCKET) {
            completing = true;
            try {
                return RocketBoost.use(owner, item, hand) ? "THROWN" : "UNAVAILABLE";
            } finally {
                completing = false;
            }
        }
        if (item.before().getType() == Material.FISHING_ROD) {
            completing = true;
            try {
                return Fishing.use(owner, item, hand, yaw, pitch) ? "THROWN" : "UNAVAILABLE";
            } finally {
                completing = false;
            }
        }
        var thrown = PlayerThrowables.forItem(item.before().getType());
        if (thrown != null) {
            completing = true;
            try {
                return thrown.use(owner, item, yaw, pitch) ? "THROWN" : "UNAVAILABLE";
            } finally {
                completing = false;
            }
        }
        final boolean shield = item.before().getType() == Material.SHIELD;
        final boolean crossbow = item.before().getType() == Material.CROSSBOW;
        if (crossbow) {
            var charges = PlayerCrossbows.loaded(item);
            if (!charges.isEmpty()) {
                completing = true;
                try {
                    return PlayerCrossbows.fire(owner, item, hand, mode, charges, yaw, pitch) ? "THROWN" : "UNAVAILABLE";
                } finally {
                    completing = false;
                    if (owner.isOnline()) owner.updateInventory();
                }
            }
        }
        final boolean bow = crossbow || item.before().getType() == Material.BOW;
        if (bow && mode != GameMode.CREATIVE && inv.plainArrows(item).isEmpty()) return "UNAVAILABLE";
        final int duration = shield || bow ? DURATION : PlayerConsumables.duration(owner, item.before());
        if (duration < 0) return "FULL";
        if (duration == 0) return "UNSUPPORTED:" + item.before().getType().name();
        crossbowTicks = crossbow ? PlayerCrossbows.chargeTicks(item) : 0;
        active = new Active(item, hand, Bootstrap.playerTick() + duration, owner.getWorld(), duration, mode);
        publishHand(hand == EquipmentSlot.OFF_HAND ? 3 : 1);
        return shield ? "SHIELD" : bow ? "DRAWING" : "CONSUMING";
    }

    private void finishLoading(Active state) {
        if (completing || state != active || crossbowTicks == 0) return;
        completing = true;
        try {
            var loaded = state.world instanceof McWorld world ? PlayerCrossbows.load(owner, state.item,
                    state.hand, state.mode, world, () -> current(state)) : null;
            if (active == state && loaded != null) {
                // Keep the hand raised until the real release packet. The replacement
                // snapshot prevents the usual slot-change cancellation on the next tick.
                active = new Active(loaded, state.hand, state.until, state.world, state.duration, state.mode);
                crossbowTicks = 0;
            }
        } finally {
            completing = false;
            if (active == state) clear(false);
            if (owner.isOnline()) owner.updateInventory();
        }
    }

    private boolean current(Active state) {
        return active == state && owner.getGameMode() == state.mode && owner.getWorld() == state.world &&
                PlayerRegistry.get(owner.getEntityId()) == owner && owner.getHealth() > 0 &&
                PlayerProtection.inventory(owner).matchesEquipment(state.item);
    }

    void complete() {
        final var state = active;
        if (state == null || completing) return;
        requireHost();
        if (state.item.before().getType() == Material.CROSSBOW) {
            finishLoading(state);
            clear(false);
            return;
        }
        if (state.shield() || state.item.before().getType() == Material.BOW) {
            clear(false);
            return;
        }
        completing = true;
        try {
            int action = current(state) ? PlayerConsumables.complete(owner, state.item, state.hand,
                    () -> current(state)) : 0;
            final int entityId = owner.getEntityId();
            if (entityId <= 0 || PlayerRegistry.get(entityId) != owner) return;
            owner.sendHealthUpdate();
            if (action == 0) {
                owner.updateInventory();
                return;
            }
            // An explicit plugin completion can happen outside the survival tick.
            // Send event 9 exactly once and queue the exact local slot for native sync.
            if (inventoryFeedback != 0) owner.updateInventory();
            inventoryFeedback = action | (state.item.index() << 9);
            MessageBridge.sendTo(entityId, 0x22, java.nio.ByteBuffer.allocate(5)
                    .putInt(entityId).put((byte) 9).array());
        } catch (RuntimeException failure) {
            owner.updateInventory();
            owner.sendHealthUpdate();
            System.err.println("[play] complete item use failed for " + owner.getName() + ": " + failure);
        } finally {
            completing = false;
            if (active == state) clear(false);
        }
    }

    void release() {
        var state = active;
        if (state == null || completing) return;
        if (state.item.before().getType() != Material.BOW) {
            if (crossbowTicks != 0 && state.held() >= crossbowTicks) finishLoading(state);
            clear(true);
            return;
        }
        requireHost();
        completing = true;
        try {
            boolean fire = current(state);
            var aim = drawAim;
            int ticks = state.held();
            clear(true);
            if (fire && state.world instanceof McWorld world && active == null) {
                PlayerArrows.release(owner, state.item, state.hand, state.mode, world, ticks, aim);
            }
        } finally {
            completing = false;
            if (owner.isOnline()) owner.updateInventory();
        }
    }

    void clear(boolean release) {
        final var state = active;
        if (state == null) return;
        requireHost();
        active = null;
        drawAim = null;
        crossbowTicks = 0;
        publishHand(0);
        final var plugins = BukkitBridge.pluginManager();
        if (release && plugins != null && PlayerProtection.inventory(owner).matchesEquipment(state.item)) {
            plugins.call(new PlayerStopUsingItemEvent(owner, state.item.before().clone(), state.held()));
        }
    }

    private void publishHand(int flags) {
        int entityId = owner.getEntityId();
        if (entityId <= 0 || PlayerRegistry.get(entityId) != owner || !(owner.getWorld() instanceof McWorld world)) {
            handViews.clear();
            return;
        }
        try {
            if (com.mcchajian.rt.NativeBridge.publishActiveHand(entityId, flags)) return;
        } catch (UnsatisfiedLinkError olderHost) {
            // Older hosts expose only the per-viewer message bridge.
        }
        int cx = (int) Math.floor(owner.getX()) >> 4, cz = (int) Math.floor(owner.getZ()) >> 4;
        byte[] bytes = null;
        for (var viewer : PlayerRegistry.online()) {
            int peer = viewer.getEntityId();
            if (peer <= 0) continue;
            Integer last = handViews.get(peer);
            if (viewer != owner && (!viewer.canSee(owner) || !viewer.seesChunk(world, cx, cz))) {
                if (last != null && last != -1) handViews.put(peer, -1);
                continue;
            }
            if (last == null ? flags == 0 : last == flags) continue;
            if (bytes == null) {
                var payload = new ByteArrayOutputStream(10);
                McPlayer.writeVarInt(payload, entityId);
                payload.write(8); // LivingEntity.DATA_LIVING_ENTITY_FLAGS
                payload.write(0); // EntityDataSerializers.BYTE
                payload.write(flags);
                payload.write(255);
                bytes = payload.toByteArray();
            }
            MessageBridge.sendTo(peer, 0x61, bytes);
            if (flags != 0) handViews.put(peer, flags);
            else handViews.remove(peer);
        }
        handViews.keySet().removeIf(id -> PlayerRegistry.get(id) == null);
    }

    boolean raised() { return active != null; }
    int elapsed() { var state = active; return state == null ? 0 : state.held(); }
    int remaining() { var state = active; return state == null ? 0 : state.remaining(); }
    EquipmentSlot hand() { var state = active; return state == null ? EquipmentSlot.HAND : state.hand; }
    ItemStack item() {
        var state = active;
        return state == null ? null : state.item.before().clone();
    }

    void remaining(int ticks) {
        var state = active;
        requireHost();
        if (ticks < 0 || ticks > (state == null ? 0 : state.duration)) {
            throw new IllegalArgumentException("Remaining time outside item duration");
        }
        if (state != null && !completing) active = new Active(state.item, state.hand,
                Bootstrap.playerTick() + ticks, state.world, state.duration, state.mode);
    }

    boolean blocking() {
        var state = active;
        return state != null && state.shield() && state.held() >= delay && state.remaining() > 0 &&
                PlayerProtection.inventory(owner).matchesEquipment(state.item);
    }

    /** Snapshot both hands before dispatch so a plugin cannot redirect wear onto a replacement. */
    record Block(Active state, Entity damager, boolean disable) {}

    Block block(DamageSource source, String type, boolean projectile) {
        if (active == null || switch (type) {
            case "cactus", "campfire", "dry_out", "falling_anvil", "falling_stalactite", "hot_floor",
                 "in_fire", "lava", "lightning_bolt", "sweet_berry_bush" -> true;
            default -> false;
        } || !blocking()) return null;
        var location = source.getDamageLocation();
        final var actor = source.getDirectEntity();
        if (projectile && actor instanceof org.bukkit.entity.AbstractArrow arrow && arrow.getPierceLevel() > 0)
            return null;
        if (location == null && actor != null) location = actor.getLocation();
        if (location == null) location = source.getSourceLocation();
        if (location == null || location.getWorld() != owner.getWorld()) return null;
        double dx = location.getX() - owner.getX(), dz = location.getZ() - owner.getZ();
        double yaw = Math.toRadians(owner.getYaw());
        // The default 1.21.11 shield covers the forward horizontal hemisphere.
        if (!(Math.cos(yaw) * dz - Math.sin(yaw) * dx >= -1e-7)) return null;
        boolean disable = false;
        if (!projectile && actor instanceof McPlayer attacker) {
            var weapon = PlayerProtection.inventory(attacker).combatItem(-1);
            disable = weapon != null && weapon.before().getType().name().endsWith("_AXE");
        }
        return new Block(active, actor, disable);
    }

    // Return bit 0 for equipment sync and bit 5 for the shield break sound.
    int apply(Block block, double blocked) {
        final var state = block.state;
        if (active != state) return 0;
        var inventory = PlayerProtection.inventory(owner);
        if (!inventory.matchesEquipment(state.item)) {
            clear(false);
            return 1;
        }
        int result = 0;
        int wear = blocked < 3 ? 0 : PlayerProtection.wearOutcome(owner, state.item, (int) (1.0 + blocked), false);
        if (wear != 0) {
            result |= 1;
            if (active != state) return result;
            if (wear != 1) {
                clear(false);
                return wear == 2 ? result | 0x20 : result;
            }
            var item = inventory.combatItem(state.hand == EquipmentSlot.HAND ? -1 : InventoryLayout.SLOT_OFFHAND);
            if (item == null || item.index() != state.item.index() || item.before().getType() != Material.SHIELD) {
                clear(false);
                return result;
            }
            active = new Active(item, state.hand, state.until, state.world, state.duration, state.mode);
        }
        if (!block.disable) return result;
        var guard = active;
        var event = new PlayerShieldDisableEvent(owner, block.damager, 100);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        if (event.isCancelled() || active != guard || !inventory.matchesEquipment(guard.item)) return result;
        clear(false);
        setCooldown(Material.SHIELD, group(guard.item.before()), event.getCooldown());
        return result | 0x20;
    }
}
