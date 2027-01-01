package com.mcchajian.rt.inventory;

import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.player.PlayerRegistry;
import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.inventory.ItemStack;

/** Single-use copies for placements whose source cannot be reconstructed from the state id.
 * The packet reader claims a copy before releasing its JNI environment. The tick thread can
 * settle outstanding copies in any order. Plain blocks never allocate a receipt here. */
final class PlacementDebit {
    static final long FLAG = 1L << 51;
    private static final int PER_INVENTORY = 128;
    private static final AtomicLong SEQUENCE = new AtomicLong();
    private static final ThreadLocal<PlacementDebit> NEXT = new ThreadLocal<>();
    // The inventory monitor guards its own outstanding entries and the registration check.
    private static final ConcurrentHashMap<PlayerInventoryImpl, HashMap<Long, PlacementDebit>> PENDING =
            new ConcurrentHashMap<>();

    private final int entity, slot, state;
    private final PlayerInventoryImpl inventory;
    private final ItemStack one;
    private boolean settling;

    private PlacementDebit(int entity, PlayerInventoryImpl inventory, int slot, int state, ItemStack item) {
        this.entity = entity;
        this.inventory = inventory;
        this.slot = slot;
        this.state = state;
        this.one = new ItemStack(item);
        one.setAmount(1);
    }

    static void release(PlayerInventoryImpl inventory) {
        PENDING.remove(inventory);
    }

    // Called with the inventory locked, before touching the stack. Never evict an earlier debit.
    static boolean stage(int entity, PlayerInventoryImpl inventory, int slot, int state, ItemStack item) {
        var entries = PENDING.get(inventory);
        if (entries != null && entries.size() >= PER_INVENTORY) return false;
        NEXT.set(new PlacementDebit(entity, inventory, slot, state, item));
        return true;
    }

    static long take(int entity, long packed) {
        var d = NEXT.get();
        if (d == null || d.entity != entity || (packed & FLAG) == 0
                || d.state != InventoryBridge.placeState(packed) || d.slot != InventoryBridge.placeSlot(packed)) {
            return 0;
        }
        NEXT.remove();
        synchronized (d.inventory) {
            if (InventoryBridge.inventoryOf(entity) != d.inventory) return 0;
            long id = SEQUENCE.incrementAndGet();
            PENDING.computeIfAbsent(d.inventory, key -> new HashMap<>()).put(id, d);
            return id;
        }
    }

    static ItemStack source(int entity, long handle) {
        if (handle <= 0) return null;
        var inventory = InventoryBridge.inventoryOf(entity);
        if (inventory == null) return null;
        synchronized (inventory) {
            if (InventoryBridge.inventoryOf(entity) != inventory) return null;
            var entries = PENDING.get(inventory);
            var debit = entries == null ? null : entries.get(handle);
            return debit != null && debit.entity == entity && !debit.settling ? debit.one.clone() : null;
        }
    }

    /** Caller validates an ordinary stack only for handle zero. No player or world call under
     * the inventory lock. The settling flag rejects duplicate finishes during publication. */
    static int finish(int entity, int slot, int state, long handle, boolean refund, ItemStack plain) {
        var inventory = InventoryBridge.inventoryOf(entity);
        if (inventory == null || slot < 0 || slot >= InventoryLayout.SIZE || state <= 0) return 0;
        PlacementDebit debit = null;
        ItemStack one = plain;
        synchronized (inventory) {
            if (InventoryBridge.inventoryOf(entity) != inventory) return 0;
            if (handle != 0) {
                var entries = PENDING.get(inventory);
                if (entries == null) return 0;
                debit = entries.get(handle);
                if (debit == null || debit.entity != entity || debit.slot != slot
                        || debit.state != state || debit.settling) return 0;
                one = debit.one;
            }
            if (refund && (one == null || one.isEmpty() || one.getAmount() != 1)) return 0;
            int result = refund ? restore(inventory, slot, one) : 1;
            if (result > 0) {
                if (debit != null) retire(inventory, handle);
                return result;
            }
            if (debit != null) debit.settling = true;
        }
        boolean published = false;
        try {
            var owner = PlayerRegistry.get(entity);
            if (owner == null || owner.getInventory() != inventory) return -1;
            published = McWorld.dropForPlayer(owner.getWorld(), owner.getLocation(), one, owner) != null;
            return published ? 3 : -1;
        } catch (IllegalStateException | IllegalArgumentException | UnsupportedOperationException unavailable) {
            return -1;
        } finally {
            if (debit != null) {
                synchronized (inventory) {
                    if (published) retire(inventory, handle);
                    else debit.settling = false;
                }
            }
        }
    }

    private static void retire(PlayerInventoryImpl inventory, long handle) {
        var entries = PENDING.get(inventory);
        if (entries != null && entries.remove(handle) != null && entries.isEmpty()) PENDING.remove(inventory);
    }

    private static int restore(PlayerInventoryImpl inventory, int slot, ItemStack one) {
        ItemStack current = inventory.internalItem(slot);
        // A disk-only projection can look identical to an empty or plain stack.
        if ((current == null || current.getClass() == ItemStack.class)
                && (inventory.isContainerItemReliable(slot) || inventory.handSlot(slot) != null)) {
            boolean empty = current == null || current.isEmpty();
            if (empty || (one.isSimilar(current)
                    && current.getAmount() < Math.min(inventory.getMaxStackSize(), one.getMaxStackSize()))) {
                if (!empty) one.setAmount(current.getAmount() + 1);
                inventory.setInternalItem(slot, one);
                return slot == inventory.getHeldItemSlot() ? 1 : 2;
            }
        }
        return inventory.giveToStorage(one) == 0 ? 2 : 0;
    }
}
