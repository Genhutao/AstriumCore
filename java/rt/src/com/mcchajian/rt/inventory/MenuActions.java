package com.mcchajian.rt.inventory;

import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.player.PlayerRegistry;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.LinkedHashMap;
import org.bukkit.GameMode;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

/** Event-bound actions that must settle on the primary thread. */
final class MenuActions {
    private MenuActions() {}

    static boolean needsDrop(int raw, int mode) {
        return mode == 4 || mode == 0 && raw == InventoryView.OUTSIDE;
    }

    static boolean unchanged(int entity, long revision) {
        byte[] current = InventoryBridge.inventorySnapshot(entity, InventoryFrame.ALL, revision);
        return current != null && current.length == 0;
    }

    static boolean drop(PlayerMenu view, int raw, int button, long revision) {
        var player = view.player;
        if (view.closed || player.getGameMode() == GameMode.SPECTATOR ||
                !unchanged(view.entity, revision)) return false;
        boolean outside = raw == InventoryView.OUTSIDE;
        if (!outside && (raw < 0 || view.getSlotType(raw) == InventoryType.SlotType.RESULT ||
                !StorageInventory.empty(view.getCursor()))) return false;
        ItemStack source = outside ? view.getCursor() : view.getItem(raw);
        if (StorageInventory.empty(source)) return false;
        if (!outside && view.getSlotType(raw) == InventoryType.SlotType.ARMOR &&
                player.getGameMode() != GameMode.CREATIVE &&
                source.containsEnchantment(Enchantment.BINDING_CURSE)) return false;
        ItemStack original = source.clone();
        int amount = (outside ? button == 0 : button == 1) ? original.getAmount() : 1;
        int local = !outside && view.getInventory(raw) == player.getInventory() ? view.convertSlot(raw) : -1;
        var image = view.image;
        return player.dropMenuStack(local, original, amount, () -> {
            // Executed after PlayerDropItemEvent and native spawn reservation.
            // A closed, replaced or listener-edited source can never be debited twice.
            view.flush();
            if (view.closed || !image.matches(MenuImage.read(view.entity)) ||
                    !unchanged(view.entity, revision)) return false;
            if (local >= 0) return true;
            var rest = original.getAmount() == amount ? null : original.asQuantity(original.getAmount() - amount);
            if (outside) view.setCursor(rest);
            else view.setItem(raw, rest);
            return true;
        });
    }

    static byte[] drag(int entity, int window, int state, int kind, int remaining, int[] changes,
                       long revision) {
        byte[][] response = new byte[1][];
        String status = Bootstrap.runMenuAction(entity, () -> {
            var player = PlayerRegistry.get(entity);
            if (player == null || player.getGameMode() == GameMode.SPECTATOR ||
                    !unchanged(entity, revision)) return "DENY";
            var view = (PlayerMenu) player.getOpenInventory();
            var before = view.image;
            if (before.window != window || before.state != state || before.cursor == null)
                return "DENY";
            var old = before.cursor;
            var moved = new LinkedHashMap<Integer, ItemStack>();
            for (int i = 0; i < changes.length; i += 2)
                moved.put(changes[i], old.asQuantity(changes[i + 1]));
            var event = new InventoryDragEvent(view, remaining == 0 ? null : old.asQuantity(remaining),
                    old, kind == 1, moved);
            ++view.callbacks;
            try {
                BukkitBridge.pluginManager().call(event);
                view.flush();
                if (event.isCancelled() || view.closed || PlayerRegistry.get(entity) != player ||
                        !before.matches(MenuImage.read(entity))) return "DENY";
                var bytes = new ByteArrayOutputStream();
                if (!MenuImage.same(event.getCursor(), remaining == 0 ? null : old.asQuantity(remaining)))
                    MenuImage.writeStack(new DataOutputStream(bytes), MenuImage.CURSOR, event.getCursor());
                response[0] = bytes.toByteArray();
                return "OK";
            } finally { --view.callbacks; }
        });
        return "OK".equals(status) ? response[0] : null;
    }

    static boolean observesCreative() {
        return InventoryClickEvent.getHandlerList().getRegisteredListeners().length != 0;
    }

    static int creative(int entity, int raw, ItemStack stack) {
        String status = Bootstrap.runMenuAction(entity, () -> {
            var player = PlayerRegistry.get(entity);
            if (player == null || player.getGameMode() != GameMode.CREATIVE) return "DENY";
            var view = (PlayerMenu) player.getOpenInventory();
            if (view.image.window != 0) return "DENY";
            var inventory = InventoryBridge.inventoryOf(entity);
            int slot = InventoryLayout.localSlotOf(raw);
            var previous = inventory.handSlot(slot);
            if (previous == null) return "DENY";
            var event = new InventoryCreativeEvent(view, view.getSlotType(raw), raw,
                    stack == null ? ItemStack.empty() : stack);
            view.callbacks++;
            try {
                BukkitBridge.pluginManager().call(event);
                view.flush();
                if (event.isCancelled() || view.closed || player.getGameMode() != GameMode.CREATIVE ||
                        PlayerRegistry.get(entity) != player) return "DENY";
                var proposed = MenuImage.copy(event.getCursor());
                if (proposed != null && (proposed.getAmount() > proposed.getMaxStackSize() ||
                        InventoryBridge.itemWireId(proposed) <= 0)) return "DENY";
                synchronized (inventory) {
                    if (!inventory.currentHandSlot(previous) || InventoryBridge.inventoryOf(entity) != inventory)
                        return "DENY";
                    inventory.setInternalItem(slot, proposed);
                }
                return proposed == null ? "CLEAR" : "SET";
            } finally { --view.callbacks; }
        });
        return "SET".equals(status) ? InventoryBridge.CREATIVE_SET_APPLIED :
                "CLEAR".equals(status) ? InventoryBridge.CREATIVE_SET_CLEARED : -5;
    }
}
