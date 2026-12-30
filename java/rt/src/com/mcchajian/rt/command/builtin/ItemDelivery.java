package com.mcchajian.rt.command.builtin;

import org.bukkit.Location;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;

/** Commands deliver to storage first. Only confirmed native owner drops count as delivered. */
final class ItemDelivery {
    record Receipt(int stored, int dropped, int remaining, String error) {
        int delivered() { return stored + dropped; }

        String failure(Player target) {
            return "Could not finish delivery to " + target.getName() + ": " + stored
                    + " stored, " + dropped + " dropped for owner, " + remaining + " undelivered (" + error + ")";
        }
    }

    private ItemDelivery() {}

    static Receipt give(Player target, ItemStack input) {
        Player player = CommandSupport.targetPlayer(target);
        int amount = input.getAmount();
        int remaining = amount;
        int stored = 0;
        try {
            requireOnline(player);
            var inventory = player.getInventory();
            if (inventory instanceof PlayerInventoryImpl runtime) {
                remaining = runtime.giveToStorage(input);
            } else {
                var rest = inventory.addItem(new ItemStack[]{input.clone()});
                remaining = rest.values().stream().mapToInt(ItemStack::getAmount).sum();
            }
            stored = amount - remaining;
            if (remaining != 0) {
                int size = Math.min(input.getMaxStackSize(), 64);
                if (size < 1) throw new IllegalArgumentException("Invalid maximum stack size");
                while (remaining > 0) {
                    requireOnline(player);
                    Location location = player.getLocation();
                    if (location == null || !(location.getWorld() instanceof McWorld world)) {
                        throw new IllegalStateException("Inventory is full and no world is available");
                    }
                    int count = Math.min(size, remaining);
                    ItemStack stack = input.clone();
                    stack.setAmount(count);
                    Item drop = McWorld.dropForPlayer(world, location, stack, player);
                    if (drop == null || !drop.isValid()) throw new IllegalStateException("Owner drop was not published");
                    remaining -= count;
                }
            }
            return new Receipt(stored, amount - stored, 0, null);
        } catch (RuntimeException | LinkageError error) {
            String reason = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            return new Receipt(stored, amount - stored - remaining, remaining, reason);
        }
    }

    private static void requireOnline(Player player) {
        if (player instanceof McPlayer && !player.isOnline()) {
            throw new IllegalStateException("Player disconnected");
        }
    }
}
