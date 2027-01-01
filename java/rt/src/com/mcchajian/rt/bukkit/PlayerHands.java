package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.entity.McItem;
import com.mcchajian.rt.inventory.InventoryLayout;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.HandSlot;
import com.mcchajian.rt.player.PlayerRegistry;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Item;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/** Host-thread transactions for a single player's hotbar, hand swap and item drops. */
final class PlayerHands {
    // Keep these values aligned with HandAction in the PLAY handler.
    private static final int SWAP = 9, DROP_ONE = 10, DROP_ALL = 11;
    private final McPlayer player;
    private boolean busy;
    private long deadline;

    PlayerHands(McPlayer player) { this.player = player; }

    private boolean live(McWorld world, GameMode mode) {
        int id = player.getNetworkEntityId();
        return (deadline == 0 || System.nanoTime() - deadline < 0)
                && player.isOnline() && id > 0 && PlayerRegistry.get(id) == player
                && player.getHealth() > 0 && !PlayerTeleports.transferring(player)
                && player.getWorld() == world && player.getGameMode() == mode;
    }

    private static void primary() {
        if (BukkitBridge.pluginManager() != null && !Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Player inventory transactions require the primary thread");
        }
    }

    String network(int action, long expires) {
        primary();
        if (busy || !(player.getWorld() instanceof McWorld world)) return "UNAVAILABLE";
        var mode = player.getGameMode();
        busy = true;
        deadline = expires;
        try {
            if (!live(world, mode)) return "UNAVAILABLE";
            var inventory = PlayerProtection.inventory(player);
            if (action >= 0 && action < InventoryLayout.HOTBAR_SIZE) {
                return select(world, mode, inventory, action) ? "APPLIED" : "REJECTED";
            }
            if (mode == GameMode.SPECTATOR) return "SPECTATOR";
            if (action == SWAP) return swap(world, mode, inventory) ? "APPLIED" : "REJECTED";
            if (action != DROP_ONE && action != DROP_ALL) return "INVALID";
            var source = inventory.handSlot(-1);
            if (source == null || source.before() == null) return "EMPTY";
            var drop = drop(world, mode, inventory, source, source.before(),
                    action == DROP_ONE ? 1 : Integer.MAX_VALUE, false, null);
            return drop != null ? "APPLIED" : "REJECTED";
        } finally {
            deadline = 0;
            busy = false;
        }
    }

    private boolean select(McWorld world, GameMode mode, PlayerInventoryImpl inventory, int next) {
        int previous = inventory.getHeldItemSlot();
        if (previous == next) return true;
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null && PlayerItemHeldEvent.getHandlerList().getRegisteredListeners().length > 0) {
            var event = new PlayerItemHeldEvent(player, previous, next);
            plugins.call(event);
            if (event.isCancelled()) return false;
        }
        if (!live(world, mode) || !inventory.selectIfCurrent(previous, next)) return false;
        if (player.itemUse.hand() == EquipmentSlot.HAND) player.itemUse.clear(false);
        return true;
    }

    private boolean swap(McWorld world, GameMode mode, PlayerInventoryImpl inventory) {
        final HandSlot main, off;
        synchronized (inventory) {
            main = inventory.handSlot(-1);
            off = inventory.handSlot(InventoryLayout.SLOT_OFFHAND);
        }
        if (main == null || off == null) return false;
        var event = new PlayerSwapHandItemsEvent(player, off.proposal(), main.proposal());
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        if (event.isCancelled() || !live(world, mode)
                || !inventory.swapIfCurrent(main, off, event.getMainHandItem(), event.getOffHandItem())) {
            return false;
        }
        player.itemUse.clear(false);
        return true;
    }

    Item fromSlot(int index, EquipmentSlot equipment, int amount, boolean around, Consumer<Item> before) {
        primary();
        if (index != -1 && (index < 0 || index >= InventoryLayout.SIZE)) {
            throw new IllegalArgumentException("Invalid inventory slot " + index);
        }
        var inventory = PlayerProtection.inventory(player);
        var source = equipment == null ? inventory.handSlot(index) : inventory.handSlot(equipment);
        if (source == null || source.before() == null) return null;
        return apiDrop(inventory, source, source.before(), amount, around, before);
    }

    Item stack(ItemStack input, boolean around, Consumer<Item> before) {
        primary();
        if (input == null) throw new IllegalArgumentException("Cannot drop a null item stack");
        if (input.isEmpty()) return null;
        return apiDrop(PlayerProtection.inventory(player), null, input, input.getAmount(), around, before);
    }

    private Item apiDrop(PlayerInventoryImpl inventory, HandSlot source, ItemStack stack, int amount,
                         boolean around, Consumer<Item> before) {
        if (busy || !(player.getWorld() instanceof McWorld world)) return null;
        var mode = player.getGameMode();
        if (!live(world, mode) || mode == GameMode.SPECTATOR) return null;
        busy = true;
        try {
            return drop(world, mode, inventory, source, stack, amount, around, before);
        } finally {
            if (source != null) player.updateInventory();
            busy = false;
        }
    }

    private Item drop(McWorld world, GameMode mode, PlayerInventoryImpl inventory,
                      HandSlot source, ItemStack input, int requested, boolean around, Consumer<Item> before) {
        return drop(world, mode, inventory, source, input, requested, around, before, null);
    }

    boolean menuDrop(int local, ItemStack expected, int amount, java.util.function.BooleanSupplier debit) {
        primary();
        if (busy || !(player.getWorld() instanceof McWorld world)) return false;
        var mode = player.getGameMode();
        if (!live(world, mode) || mode == GameMode.SPECTATOR) return false;
        var inventory = PlayerProtection.inventory(player);
        var source = local >= 0 ? inventory.handSlot(local) : null;
        if (local >= 0 && (source == null || !expected.equals(source.before()))) return false;
        busy = true;
        try {
            return drop(world, mode, inventory, source, expected, amount, false, null, debit) != null;
        } finally { busy = false; }
    }

    private Item drop(McWorld world, GameMode mode, PlayerInventoryImpl inventory,
                      HandSlot source, ItemStack input, int requested, boolean around, Consumer<Item> before,
                      java.util.function.BooleanSupplier debit) {
        if (requested <= 0) return null;
        final int amount = Math.min(input.getAmount(), requested);
        var stack = input.clone();
        stack.setAmount(amount);
        var origin = player.getEyeLocation().subtract(0, 0.3, 0);
        var velocity = velocity(origin.getYaw(), origin.getPitch(), around);
        var item = McItem.spawnPrepared(stack, origin, world, 40, world.dimensionId(), null, pending -> {
            pending.setThrower(player.getUniqueId());
            pending.setVelocity(velocity);
            if (before != null) before.accept(pending);
            if (!pending.isValid() || !live(world, mode)) return false;
            var event = new PlayerDropItemEvent(player, pending);
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) plugins.call(event);
            return !event.isCancelled() && pending.isValid() && live(world, mode);
        }, () -> live(world, mode) && (debit == null || debit.getAsBoolean()) &&
                (source == null || inventory.dropIfCurrent(source, amount)));
        if (item != null && source != null && player.itemUse.raised()
                && source.index() == (player.itemUse.hand() == EquipmentSlot.HAND
                        ? source.selected() : InventoryLayout.SLOT_OFFHAND)) player.itemUse.clear(false);
        return item;
    }

    private static Vector velocity(float yaw, float pitch, boolean around) {
        if (around) {
            var random = ThreadLocalRandom.current();
            double speed = random.nextDouble() * 0.5, angle = random.nextDouble() * Math.PI * 2;
            return new Vector(-Math.sin(angle) * speed, 0.2, Math.cos(angle) * speed);
        }
        double theta = Math.toRadians(yaw), phi = Math.toRadians(pitch);
        return new Vector(-Math.sin(theta) * Math.cos(phi) * 0.3,
                0.1 - Math.sin(phi) * 0.3, Math.cos(theta) * Math.cos(phi) * 0.3);
    }
}
