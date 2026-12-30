package com.mcchajian.rt.inventory;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.inventory.ItemStack;

/** Native-owned stacks outside the player's 41 slots. Never supplied by a client. */
public final class MenuItems {
    private MenuItems() {}

    /** Decode every entry or fail. The result preview is never an owned stack. */
    public static List<ItemStack> decode(byte[] data) {
        if (data == null || data.length == 0) return List.of();
        try (var in = new DataInputStream(new ByteArrayInputStream(data))) {
            var result = new ArrayList<ItemStack>();
            while (in.available() != 0) {
                int count = in.readUnsignedByte();
                String id = in.readUTF();
                int length = in.readInt();
                if (result.size() >= 10 || count < 1 || count > 99 || length < 0 ||
                        length > 2 * 1024 * 1024 || length > in.available()) {
                    throw new IOException("invalid menu record");
                }
                result.add(ContainerStackCodec.decodeDiskStack(id, count, in.readNBytes(length)));
            }
            return result;
        } catch (IOException malformed) {
            throw new IllegalArgumentException("Malformed menu snapshot", malformed);
        }
    }
}
