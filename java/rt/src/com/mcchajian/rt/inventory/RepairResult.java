package com.mcchajian.rt.inventory;

import java.util.Locale;
import org.bukkit.inventory.ItemStack;

/** Shared, side-effect-free repair evaluation format. The 13-byte header is read by the host. */
final class RepairResult {
    private RepairResult() {}
    static final int ONLY_RENAME = 1;
    static final int TWO_ITEMS = 2;

    static int increasedCost(final int previous) {
        return (int) Math.min(Integer.MAX_VALUE, 2L * previous + 1);
    }

    static byte[] none() {
        return pack(0, -1, 0, 0, null);
    }

    static ItemStack decode(final int itemId, final byte[] payload, final int count) {
        if (itemId <= 0 || count <= 0) {
            return null;
        }
        final String name = ItemRegistryIds.nameOf(itemId);
        if (name == null || name.isEmpty()) {
            return null;
        }
        try {
            return ContainerStackCodec.decodeDiskStack(name.toLowerCase(Locale.ROOT), count,
                    payload == null ? new byte[0] : payload);
        } catch (final RuntimeException invalid) {
            return null;
        }
    }

    static byte[] pack(final int resultId, final int cost, final int consumeRight,
                               final int flags, final byte[] payload) {
        final byte[] body = payload == null ? new byte[0] : payload;
        final byte[] out = new byte[13 + body.length];
        out[0] = (byte) (resultId >>> 24);
        out[1] = (byte) (resultId >>> 16);
        out[2] = (byte) (resultId >>> 8);
        out[3] = (byte) resultId;
        out[4] = (byte) (cost >>> 24);
        out[5] = (byte) (cost >>> 16);
        out[6] = (byte) (cost >>> 8);
        out[7] = (byte) cost;
        out[8] = (byte) (consumeRight >>> 24);
        out[9] = (byte) (consumeRight >>> 16);
        out[10] = (byte) (consumeRight >>> 8);
        out[11] = (byte) consumeRight;
        out[12] = (byte) flags;
        System.arraycopy(body, 0, out, 13, body.length);
        return out;
    }
}
