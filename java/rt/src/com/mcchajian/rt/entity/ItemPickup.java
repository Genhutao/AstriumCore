package com.mcchajian.rt.entity;

import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.bukkit.PlayerTeleports;
import com.mcchajian.rt.inventory.InventoryBridge;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.player.PlayerRegistry;
import org.bukkit.GameMode;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerAttemptPickupItemEvent;
import org.bukkit.event.player.PlayerPickupItemEvent;
import org.bukkit.inventory.ItemStack;

/** Paper pickup order. No inventory, publication or sidecar lock spans a plugin call. */
@SuppressWarnings("deprecation")
final class ItemPickup {
    private final McItem item;
    private final McPlayer player;
    private final PlayerInventoryImpl inventory;
    private final int picker;
    private final double rangeSquared;
    ItemStack view;
    private boolean explicit;

    ItemPickup(McItem item, McPlayer player, PlayerInventoryImpl inventory, int picker, double rangeSquared) {
        this.item = item;
        this.player = player;
        this.inventory = inventory;
        this.picker = picker;
        this.rangeSquared = rangeSquared;
    }

    static boolean listening() {
        return PlayerAttemptPickupItemEvent.getHandlerList().getRegisteredListeners().length != 0
                || PlayerPickupItemEvent.getHandlerList().getRegisteredListeners().length != 0
                || EntityPickupItemEvent.getHandlerList().getRegisteredListeners().length != 0;
    }

    static long result(int added, int animation) {
        return Integer.toUnsignedLong(added) | ((long) animation << 32);
    }

    void replaced(ItemStack stack) {
        view = stack.clone();
        explicit = true;
    }

    private boolean valid() {
        if (!item.isValid() || item.getPickupDelay() > 0 || !item.canPlayerPickup()
                || !player.isOnline() || player.getHealth() <= 0 || player.getGameMode() == GameMode.SPECTATOR
                || player.getWorld() != item.getWorld() || PlayerTeleports.transferring(player)
                || PlayerRegistry.get(picker) != player || InventoryBridge.inventoryOf(picker) != inventory) {
            return false;
        }
        var owner = item.getOwner();
        if (owner != null && !owner.equals(player.getUniqueId())) return false;
        double x = player.getX() - item.getX();
        double y = player.getY() - item.getY();
        double z = player.getZ() - item.getZ();
        return x * x + y * y + z * z <= rangeSquared;
    }

    private long cancelled(boolean fly, int count) {
        return result(0, fly && item.isValid() ? count : 0);
    }

    long transfer() {
        if (!valid()) return 0;
        var plugins = BukkitBridge.pluginManager();
        var original = item.getItemStack();
        if (original.isEmpty()) return 0;
        int fits = inventory.storageCapacityFor(original);
        int remaining = original.getAmount() - fits;

        // The attempt sees the full stack and fires even when all 36 slots are full.
        view = original.clone();
        var attempt = new PlayerAttemptPickupItemEvent(player, item, remaining);
        plugins.call(attempt);
        if (attempt.isCancelled()) return cancelled(attempt.getFlyAtPlayer(), original.getAmount());
        if (!valid() || view.isEmpty()) return 0;
        if (explicit || !view.equals(original)) {
            item.setItemStack(view);
            original = view.clone();
        }
        fits = inventory.storageCapacityFor(original);
        if (fits == 0) return 0;
        remaining = original.getAmount() - fits;

        // These two events see only the portion that fits. setItemStack is a
        // replacement of the entire drop and must survive the end of the preview.
        explicit = false;
        view = original.clone();
        view.setAmount(fits);
        var legacy = new PlayerPickupItemEvent(player, item, remaining);
        legacy.setCancelled(!player.getCanPickupItems());
        plugins.call(legacy);
        if (legacy.isCancelled()) return cancelled(legacy.getFlyAtPlayer(), original.getAmount());
        if (!valid() || view.isEmpty()) return 0;
        var modern = new EntityPickupItemEvent(player, item, remaining);
        modern.setCancelled(!player.getCanPickupItems());
        plugins.call(modern);
        if (modern.isCancelled() || !valid() || view.isEmpty()) return 0;

        var offered = view.clone();
        if (!explicit) offered.setAmount(original.getAmount());
        // Preserve edits to the preview's components without publishing its
        // temporary amount. Read the canonical stack back before the commit.
        view = null;
        if (!offered.equals(explicit ? item.getItemStack() : original)) item.setItemStack(offered);
        view = null;
        var stack = item.getItemStack();
        if (!valid()) return 0;
        int accepted = stack.getAmount() - inventory.giveToStorage(stack);
        return result(accepted, legacy.getFlyAtPlayer() ? accepted : 0);
    }
}
