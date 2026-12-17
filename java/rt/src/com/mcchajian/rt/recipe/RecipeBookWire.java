package com.mcchajian.rt.recipe;

import java.io.ByteArrayOutputStream;
import java.util.Collection;

/**
 * Protocol 774 recipe-book wire packets for the real vanilla display set.
 *
 * <p>Entries are replayed from the authoritative Paper 1.21.11 capture
 * ({@link RecipeBookDisplays}): each entry's display payload/group/category/requirements/flags
 * bytes are kept verbatim, only the highlight/notification flags byte is adjusted for the
 * initial replacement packet. {@code 0x48} = RecipeBookAdd (entries + replace bool),
 * {@code 0x49} = RecipeBookRemove (display ids).
 */
final class RecipeBookWire {
    static final int ADD_PACKET_ID = 0x48;
    static final int REMOVE_PACKET_ID = 0x49;

    private RecipeBookWire() {}

    /** Payload of ClientboundRecipeBookAddPacket: count + raw entry bytes + replace bool. */
    static byte[] addRaw(final Collection<byte[]> rawEntries, final boolean replace) {
        final ByteArrayOutputStream payload = new ByteArrayOutputStream(64 + rawEntries.size() * 96);
        writeVarInt(payload, rawEntries.size());
        for (final byte[] raw : rawEntries) {
            payload.write(raw, 0, raw.length);
        }
        payload.write(replace ? 1 : 0);
        return payload.toByteArray();
    }

    /** Payload of ClientboundRecipeBookRemovePacket: count + display ids. */
    static byte[] remove(final Collection<Integer> displayIds) {
        final ByteArrayOutputStream payload = new ByteArrayOutputStream(8 + displayIds.size() * 2);
        writeVarInt(payload, displayIds.size());
        for (final Integer id : displayIds) {
            writeVarInt(payload, id == null ? 0 : id.intValue());
        }
        return payload.toByteArray();
    }

    static void writeVarInt(final ByteArrayOutputStream out, int value) {
        while ((value & ~0x7F) != 0) {
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.write(value & 0x7F);
    }
}
