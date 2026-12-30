package com.mcchajian.rt.inventory;

import java.util.AbstractList;
import java.util.HashMap;
import java.util.ListIterator;
import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/** Fixed-size storage with no equipment, result, fuel or crafting slots. */
abstract class StorageInventory implements Inventory {
    final ItemStack[] slots;
    private int maxStack = 64;

    StorageInventory(int size) {
        slots = new ItemStack[size];
    }

    abstract void readable();
    abstract void replace(ItemStack[] proposed);
    abstract void borrowed(int slot);
    abstract void changed();

    static boolean empty(ItemStack item) { return item == null || item.isEmpty(); }
    private static ItemStack copy(ItemStack item) { return empty(item) ? null : item.clone(); }

    @Override public final int getSize() { return slots.length; }
    @Override public synchronized int getMaxStackSize() { return maxStack; }

    @Override public synchronized void setMaxStackSize(int max) {
        if (max <= 0) throw new IllegalArgumentException("Stack size must be positive");
        maxStack = max;
        changed();
    }

    @Override public synchronized ItemStack getItem(int slot) {
        readable();
        if (empty(slots[slot])) return null;
        borrowed(slot);
        return slots[slot];
    }

    @Override public synchronized void setItem(int slot, ItemStack item) {
        readable();
        var next = slots.clone();
        next[slot] = copy(item);
        replace(next);
    }

    @Override public synchronized ItemStack[] getContents() {
        var result = new ItemStack[getSize()];
        for (int i = 0; i < result.length; ++i) result[i] = getItem(i);
        return result;
    }

    @Override public synchronized void setContents(ItemStack[] items) {
        readable();
        if (items.length > getSize()) throw new IllegalArgumentException("Too many slots");
        var next = new ItemStack[getSize()];
        for (int i = 0; i < items.length; ++i) next[i] = copy(items[i]);
        replace(next);
    }

    @Override public final ItemStack[] getStorageContents() { return getContents(); }
    @Override public final void setStorageContents(ItemStack[] items) { setContents(items); }
    @Override public final void clear(int index) { setItem(index, null); }
    @Override public final void clear() { setContents(new ItemStack[0]); }
    @Override public final InventoryHolder getHolder(boolean snapshot) { return getHolder(); }

    @Override public synchronized HashMap<Integer, ItemStack> addItem(ItemStack... items) {
        readable();
        var next = slots.clone();
        var left = new HashMap<Integer, ItemStack>();
        for (int k = 0; k < items.length; ++k) {
            ItemStack item = items[k];
            if (item == null) throw new IllegalArgumentException("Null stack");
            if (item.isEmpty()) continue;
            int count = item.getAmount();
            int max = Math.min(maxStack, item.getMaxStackSize());
            for (int i = 0; i < next.length && count > 0; ++i) {
                ItemStack slot = next[i];
                if (empty(slot) || !slot.isSimilar(item)) continue;
                int moved = Math.min(max - slot.getAmount(), count);
                if (moved <= 0) continue;
                next[i] = slot.asQuantity(slot.getAmount() + moved);
                count -= moved;
            }
            for (int i = 0; i < next.length && count > 0; ++i) {
                if (!empty(next[i])) continue;
                int moved = Math.min(max, count);
                next[i] = item.asQuantity(moved);
                count -= moved;
            }
            if (count > 0) left.put(k, item.asQuantity(count));
        }
        replace(next);
        return left;
    }

    @Override public synchronized HashMap<Integer, ItemStack> removeItem(ItemStack... items) {
        readable();
        var next = slots.clone();
        var left = new HashMap<Integer, ItemStack>();
        for (int k = 0; k < items.length; ++k) {
            ItemStack item = items[k];
            if (item == null) throw new IllegalArgumentException("Null stack");
            int count = item.getAmount();
            for (int i = 0; i < next.length && count > 0; ++i) {
                ItemStack slot = next[i];
                if (empty(slot) || !slot.isSimilar(item)) continue;
                int moved = Math.min(slot.getAmount(), count);
                next[i] = moved == slot.getAmount() ? null : slot.asQuantity(slot.getAmount() - moved);
                count -= moved;
            }
            if (count > 0) left.put(k, item.asQuantity(count));
        }
        replace(next);
        return left;
    }

    @Override public final HashMap<Integer, ItemStack> removeItemAnySlot(ItemStack... items) {
        return removeItem(items);
    }

    private static Material require(Material type) {
        if (type == null) throw new IllegalArgumentException("Null material");
        return type;
    }

    @Override public final boolean contains(Material type) { return first(type) >= 0; }
    @Override public final boolean contains(ItemStack item) { return first(item) >= 0; }

    @Override public synchronized boolean contains(Material type, int amount) {
        readable();
        require(type);
        if (amount <= 0) return true;
        for (var value : slots) if (!empty(value) && value.getType() == type &&
                (amount -= value.getAmount()) <= 0) return true;
        return false;
    }

    @Override public synchronized boolean contains(ItemStack item, int stacks) {
        readable();
        if (item == null) return false;
        if (stacks <= 0) return true;
        for (var value : slots) if (item.equals(value) && --stacks <= 0) return true;
        return false;
    }

    @Override public synchronized boolean containsAtLeast(ItemStack item, int amount) {
        readable();
        if (item == null) return false;
        if (amount <= 0) return true;
        for (var value : slots) if (!empty(value) && item.isSimilar(value) &&
                (amount -= value.getAmount()) <= 0) return true;
        return false;
    }

    private static boolean matches(ItemStack value, Object key) {
        return !empty(value) && (key instanceof Material type ? value.getType() == type : value.equals(key));
    }

    private synchronized HashMap<Integer, ItemStack> matching(Object key) {
        readable();
        var found = new HashMap<Integer, ItemStack>();
        for (int i = 0; i < slots.length; ++i) if (matches(slots[i], key)) found.put(i, getItem(i));
        return found;
    }

    @Override public HashMap<Integer, ItemStack> all(Material type) { return matching(require(type)); }
    @Override public HashMap<Integer, ItemStack> all(ItemStack item) { return matching(item); }

    private synchronized int find(Object key) {
        readable();
        for (int i = 0; i < slots.length; ++i) if (matches(slots[i], key)) return i;
        return -1;
    }

    @Override public int first(Material type) { return find(require(type)); }
    @Override public int first(ItemStack item) { return find(item); }

    @Override public synchronized int firstEmpty() {
        readable();
        for (int i = 0; i < slots.length; ++i) if (empty(slots[i])) return i;
        return -1;
    }

    @Override public synchronized boolean isEmpty() {
        readable();
        for (var item : slots) if (!empty(item)) return false;
        return true;
    }

    private synchronized void removeMatching(Object key) {
        readable();
        var next = slots.clone();
        for (int i = 0; i < slots.length; ++i) if (matches(slots[i], key)) next[i] = null;
        replace(next);
    }

    @Override public void remove(Material type) { removeMatching(require(type)); }
    @Override public void remove(ItemStack item) { removeMatching(item); }
    @Override public ListIterator<ItemStack> iterator() { return iterator(0); }

    @Override public ListIterator<ItemStack> iterator(int index) {
        int start = index >= 0 ? index : getSize() + index + 1;
        Objects.checkIndex(start, getSize() + 1);
        return new AbstractList<ItemStack>() {
            @Override public int size() { return getSize(); }
            @Override public ItemStack get(int i) { return getItem(i); }
            @Override public ItemStack set(int i, ItemStack item) {
                ItemStack old = getItem(i);
                setItem(i, item);
                return old;
            }
        }.listIterator(start);
    }
}
