package com.mcchajian.rt.inventory;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.inventory.ItemStack;

/**
 * One coherent, immutable-on-return equipment snapshot for the native tracker.
 * Only the owning inventory monitor may access the cache. Read exposed stacks
 * on every poll: plugins can mutate a retrieved ItemStack without calling a
 * setter, including replacing the patch while leaving type and amount alone.
 */
final class EquipmentFrame {
    static final byte[] UNCHANGED = new byte[0];
    private static final AtomicLong SEQUENCE = new AtomicLong();
    private static final int[] SLOTS = {-1, InventoryLayout.SLOT_OFFHAND, InventoryLayout.SLOT_BOOTS,
            InventoryLayout.SLOT_LEGGINGS, InventoryLayout.SLOT_CHESTPLATE, InventoryLayout.SLOT_HELMET};
    private final int[] counts = new int[SLOTS.length];
    private final int[] ids = new int[SLOTS.length];
    private final byte[][] patches = new byte[SLOTS.length][];
    private final byte[][] encoded = new byte[SLOTS.length][];
    private long revision;

    // Big-endian positive revision, then six (i32 length, raw stack) pairs.
    // A zero length means unequipped; the 0x64 encoder writes its single zero.
    byte[] poll(PlayerInventoryImpl inventory, int selected, long acknowledged) {
        for (int i = 0; i < SLOTS.length; ++i) {
            final int local = i == 0 ? selected : SLOTS[i];
            final ItemStack item = inventory.internalItem(local);
            final int id = InventoryBridge.itemWireId(item);
            final int count = id > 0 ? item.getAmount() : 0;
            final byte[] patch = count > 0 ? item.componentPatchBytes() : null;
            if (count == counts[i] && ids[i] == id && Arrays.equals(patches[i], patch)) continue;

            // A failed later encode must cause a full retry and cannot publish
            // just the preceding slots with an otherwise valid old revision.
            revision = 0;
            byte[] wire = count > 0 ? item.serializeToWireBytes(id) : null;
            patches[i] = patch == null ? null : patch.clone();
            counts[i] = count;
            ids[i] = id;
            encoded[i] = wire;
        }
        if (revision != 0 && revision == acknowledged) return UNCHANGED;
        int length = Long.BYTES + Integer.BYTES * SLOTS.length;
        for (byte[] value : encoded) if (value != null) length = Math.addExact(length, value.length);
        if (length > 2_097_151) throw new IllegalArgumentException("Equipment exceeds the PLAY frame limit");
        if (revision == 0) revision = SEQUENCE.incrementAndGet();
        ByteBuffer result = ByteBuffer.allocate(length).putLong(revision);
        for (byte[] value : encoded) {
            if (value == null) result.putInt(0);
            else result.putInt(value.length).put(value);
        }
        return result.array();
    }
}
