package com.mcchajian.rt.inventory;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Atomic Java -> native wire image. The caller holds the inventory monitor.
 * Bukkit exports live ItemStack references, so writes are NOT the only source
 * of changes. Recheck visible values on every poll, even with the same slots.
 *
 * Big endian: i64 revision, u8 selected, i64 occupied local slots, then
 * (i32 registry id, i32 count, i32 component length, bytes) per occupied bit.
 * A single-slot request has revision 0 and never replaces the full image.
 */
final class InventoryFrame {
    static final int ALL = -1, SELECTED = -2;
    private static final int HEADER = 17, ENTRY = 12;
    private static final int MAX_BYTES = 2_097_151 + HEADER + ENTRY * InventoryLayout.SIZE;
    private static final AtomicLong SEQUENCE = new AtomicLong();
    private static final byte[] UNCHANGED = new byte[0];

    private final int[] counts = new int[InventoryLayout.SIZE];
    private final int[] ids = new int[InventoryLayout.SIZE];
    private final byte[][] patches = new byte[InventoryLayout.SIZE][];
    private long revision;
    private int selected = -1;
    private byte[] frame;

    private static int size(int offset, byte[] patch) {
        if (patch == null || patch.length < 2 || patch.length > MAX_BYTES - offset - ENTRY) {
            throw new IllegalArgumentException("Invalid or oversized player inventory patch");
        }
        return offset + ENTRY + patch.length;
    }

    private static ByteBuffer header(int length, long revision, int held, long mask) {
        return ByteBuffer.allocate(length).putLong(revision).put((byte) held).putLong(mask);
    }

    private static void write(ByteBuffer target, int id, int count, byte[] patch) {
        target.putInt(id).putInt(count).putInt(patch.length).put(patch);
    }

    static byte[] one(PlayerInventoryImpl inventory, int held, int request) {
        int slot = request == SELECTED ? held : request;
        if (slot < 0 || slot >= InventoryLayout.SIZE) return null;
        var item = inventory.internalItem(slot);
        int id = InventoryBridge.itemWireId(item);
        if (id <= 0) return header(HEADER, 0, held, 0).array();
        var patch = item.componentPatchBytes();
        var target = header(size(HEADER, patch), 0, held, 1L << slot);
        write(target, id, item.getAmount(), patch);
        return target.array();
    }

    byte[] poll(PlayerInventoryImpl inventory, int held, long acknowledged) {
        if (selected != held) {
            revision = 0;
            selected = held;
        }
        int length = HEADER;
        long occupied = 0;
        for (int slot = 0; slot < InventoryLayout.SIZE; ++slot) {
            var item = inventory.internalItem(slot);
            int id = InventoryBridge.itemWireId(item);
            int count = id > 0 ? item.getAmount() : 0;
            byte[] patch = count > 0 ? item.componentPatchBytes() : null;
            if (count > 0) {
                occupied |= 1L << slot;
                length = size(length, patch);
            }
            if (ids[slot] == id && counts[slot] == count && Arrays.equals(patches[slot], patch)) continue;
            revision = 0;
            ids[slot] = id;
            counts[slot] = count;
            // Do not retain a plugin-owned item, mutable component buffer, or inventory.
            patches[slot] = patch == null ? null : patch.clone();
        }
        if (revision == 0) {
            long next = SEQUENCE.incrementAndGet();
            var target = header(length, next, selected, occupied);
            for (long mask = occupied; mask != 0; mask &= mask - 1) {
                int slot = Long.numberOfTrailingZeros(mask);
                write(target, ids[slot], counts[slot], patches[slot]);
            }
            frame = target.array();
            revision = next;
        }
        return acknowledged == revision ? UNCHANGED : frame;
    }
}
