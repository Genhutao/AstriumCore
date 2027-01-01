package com.mcchajian.rt.inventory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Randomly distribute loot into empty storage slots without borrowing live stacks. */
public final class LootInventory {
    private LootInventory() {}

    private static final int MAX_STACKS = 4096;

    private static List<Integer> available(Inventory target) {
        List<Integer> free = new ArrayList<>();
        synchronized (target) {
            if (target instanceof PlayerInventoryImpl player) {
                for (int i = 0; i < InventoryLayout.STORAGE_SIZE; i++) {
                    if (player.commandItem(i) == null) free.add(i);
                }
            } else {
                ItemStack[] contents;
                if (target instanceof StorageInventory storage) {
                    storage.readable();
                    contents = storage.slots;
                } else {
                    contents = target.getStorageContents();
                }
                for (int i = 0; i < contents.length; i++) {
                    if (StorageInventory.empty(contents[i])) free.add(i);
                }
            }
        }
        return free;
    }

    private static void keep(ItemStack item, List<ItemStack> fixed, List<ItemStack> split, Random rng) {
        (item.getAmount() > 1 && rng.nextBoolean() ? split : fixed).add(item);
    }

    private static List<ItemStack> distribute(List<ItemStack> generated, Random rng, int capacity, int stackLimit) {
        if (generated.size() > MAX_STACKS || stackLimit < 1 || capacity > MAX_STACKS) {
            throw new IllegalArgumentException("Loot inventory limits exceeded");
        }
        List<ItemStack> fixed = new ArrayList<>(), split = new ArrayList<>();
        for (ItemStack item : generated) {
            if (StorageInventory.empty(item)) continue;
            int limit = Math.min(stackLimit, item.getMaxStackSize());
            if (limit <= 0) throw new IllegalArgumentException("Invalid loot stack limit");
            for (int left = item.getAmount(); left > 0; ) {
                if (fixed.size() + split.size() == MAX_STACKS) {
                    throw new IllegalArgumentException("Too many loot stacks");
                }
                ItemStack copy = item.clone();
                int n = Math.min(left, limit);
                copy.setAmount(n);
                (n > 1 ? split : fixed).add(copy);
                left -= n;
            }
        }
        while (fixed.size() + split.size() < capacity && !split.isEmpty()) {
            ItemStack stack = split.remove(rng.nextInt(split.size()));
            int n = 1 + rng.nextInt(stack.getAmount() / 2);
            ItemStack piece = stack.clone();
            piece.setAmount(n);
            stack.setAmount(stack.getAmount() - n);
            keep(stack, fixed, split, rng);
            keep(piece, fixed, split, rng);
        }
        fixed.addAll(split);
        Collections.shuffle(fixed, rng);
        return fixed;
    }

    public static void fill(Inventory target, List<ItemStack> generated, Random rng) {
        if (generated.isEmpty()) return;
        List<Integer> free = available(target);
        if (free.isEmpty()) return;
        // Random is supplied by the plugin. Never call it under an inventory lock.
        Collections.shuffle(free, rng);
        List<ItemStack> stacks = distribute(generated, rng, free.size(), target.getMaxStackSize());
        int count = Math.min(free.size(), stacks.size());
        if (count == 0) return;
        int[] slots = new int[count];
        ItemStack[] additions = new ItemStack[count];
        for (int i = 0; i < count; ++i) {
            slots[i] = free.get(free.size() - i - 1);
            additions[i] = stacks.get(i);
        }
        if (target instanceof EnderChestInventory chest && chest.getHolder() != null) {
            synchronized (chest.getHolder().getInventory()) {
                publish(target, slots, additions);
            }
        } else {
            publish(target, slots, additions);
        }
    }

    private static void publish(Inventory target, int[] slots, ItemStack[] additions) {
        synchronized (target) {
            if (target instanceof PlayerInventoryImpl player) {
                player.publishLoot(slots, additions);
                return;
            }
            ItemStack[] next;
            if (target instanceof StorageInventory storage) {
                storage.readable();
                next = storage.slots.clone();
            } else {
                next = target.getStorageContents().clone();
            }
            for (int i = 0; i < slots.length; ++i) {
                int slot = slots[i];
                if (slot >= next.length || !StorageInventory.empty(next[slot])) {
                    throw new IllegalStateException("Inventory changed while filling loot");
                }
                next[slot] = additions[i];
            }
            if (target instanceof StorageInventory storage) storage.replace(next);
            else target.setStorageContents(next);
        }
    }
}
