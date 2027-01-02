package com.mcchajian.rt.inventory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.Locale;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;

/** A single coherent image. We never decode a player's predicted client contents. */
final class MenuImage {
    static final int CURSOR = 54;
    static final int LIMIT = 2 * 1024 * 1024 + 4096;
    final byte[] bytes;
    final long generation;
    final int window, state, x, y, z;
    final InventoryType type;
    final String recipe;
    final ItemStack[] top;
    final ItemStack cursor;
    final TileAccess access;

    MenuImage(VirtualInventory inventory) {
        this(inventory.getType(), inventory.getSize());
    }

    MenuImage(InventoryType kind, int size) {
        bytes = null;
        generation = 0;
        window = -1;
        state = -1;
        x = y = z = 0;
        top = new ItemStack[size];
        cursor = null;
        access = null;
        type = kind;
        recipe = "";
    }

    // The stock Open Screen writer represents a plain literal as TAG_String.
    // Keep styled titles and translatable components in their structured form.
    static byte[] title(net.kyori.adventure.text.Component value) {
        if (value instanceof net.kyori.adventure.text.TextComponent text &&
                text.style().isEmpty() && text.children().isEmpty())
            return Nbt.toBytes(new Nbt.StringTag(text.content()));
        return ItemComponentCodec.componentValue(value);
    }

    static MenuImage read(int entity) {
        byte[] data = InventoryBridge.readMenu(entity);
        if (data == null) throw new IllegalStateException("Inventory view is closed or in use");
        try {
            return new MenuImage(data);
        } catch (IOException problem) {
            throw new UncheckedIOException("Invalid inventory view", problem);
        }
    }

    MenuImage(byte[] bytes) throws IOException {
        this.bytes = bytes;
        var in = new DataInputStream(new ByteArrayInputStream(bytes));
        generation = in.readLong();
        window = in.readInt();
        state = in.readInt();
        in.readLong(); // Top revision(s) remain part of the native compare token.
        in.readLong();
        x = in.readInt();
        y = in.readInt();
        z = in.readInt();
        int size = in.readInt();
        if (size < 1 || size > CURSOR) throw new IOException("Invalid inventory size");
        type = InventoryType.valueOf(in.readUTF());
        recipe = in.readUTF();
        top = new ItemStack[size];
        ItemStack carried = null;
        TileAccess meta = null;
        while (in.available() > 0) {
            int slot = in.readUnsignedByte();
            if (slot == 255) {
                if (meta == null) meta = new TileAccess();
                meta.read(in);
                continue;
            }
            if (meta != null) throw new IOException("Slot after tile data");
            int count = in.readUnsignedByte();
            if (slot == CURSOR ? carried != null : slot >= size || top[slot] != null)
                throw new IOException("Unexpected inventory slot");
            ItemStack stack = readStack(in, count);
            if (slot == CURSOR) carried = stack;
            else top[slot] = stack;
        }
        cursor = carried;
        access = meta;
    }

    static ItemStack readStack(DataInputStream in, int count) throws IOException {
        String id = in.readUTF();
        int length = in.readInt();
        if (count == 0 || count > 99 || length < 0 || length > LIMIT || length > in.available())
            throw new IOException("Invalid stack length");
        return ContainerStackCodec.decodeDiskStack(id, count, in.readNBytes(length));
    }

    static void writeStack(DataOutputStream out, int slot, ItemStack item) throws IOException {
        out.writeByte(slot);
        if (StorageInventory.empty(item)) {
            out.writeByte(0);
            return;
        }
        int count = item.getAmount();
        if (count > 99 || count < 1 || (item.isModItem() && (item.hasItemMeta() || count > 64)))
            throw new IllegalArgumentException("Invalid item stack");
        String name = item.isModItem() ? item.getModItemId()
                : "minecraft:" + item.getType().name().toLowerCase(Locale.ROOT);
        byte[] patch = ContainerStackCodec.encodeDiskStack(item);
        out.writeByte(count);
        out.writeUTF(name);
        out.writeInt(patch.length);
        out.write(patch);
        if (out.size() > LIMIT) throw new IllegalArgumentException("Inventory too large");
    }

    static boolean same(ItemStack a, ItemStack b) {
        if (StorageInventory.empty(a)) return StorageInventory.empty(b);
        return !StorageInventory.empty(b) && a.getAmount() == b.getAmount() && a.isSimilar(b);
    }

    static ItemStack copy(ItemStack stack) {
        return StorageInventory.empty(stack) ? null : stack.clone();
    }

    boolean write(int entity, ItemStack[] proposed, ItemStack carried) {
        try {
            var buffer = new ByteArrayOutputStream();
            var out = new DataOutputStream(buffer);
            if (proposed != null) {
                if (proposed.length != top.length) throw new IllegalArgumentException("Wrong menu size");
                for (int i = 0; i < top.length; i++) {
                    if (!same(top[i], proposed[i])) writeStack(out, i, proposed[i]);
                }
            }
            if (!same(cursor, carried)) writeStack(out, CURSOR, carried);
            if (buffer.size() == 0) return false;
            if (!InventoryBridge.editMenu(entity, bytes, buffer.toByteArray()))
                throw new IllegalStateException("Inventory changed or edit not applicable");
            return true;
        } catch (IOException problem) {
            throw new UncheckedIOException(problem);
        }
    }

    boolean matches(MenuImage other) {
        return other != null && Arrays.equals(bytes, other.bytes);
    }
}
