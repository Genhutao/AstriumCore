package com.mcchajian.rt.inventory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Collection;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.bukkit.inventory.ItemStack;

/** Bukkit item export. One gzip-compressed named NBT compound per nonempty slot.
 * Reuses the container codec so unsupported component patches cannot silently lose data. */
public final class ItemStackBytes {
    private ItemStackBytes() {}

    private static final int DATA_VERSION = 4671;
    private static final int FORMAT = 1;
    private static final int MAX_ITEM = 2 * 1024 * 1024;
    private static final int MAX_COMPRESSED = MAX_ITEM + 4096;
    private static final int MAX_BATCH = 16 * 1024 * 1024;
    private static final int MAX_SLOTS = 16_384;
    private static final int MAX_TAGS = 131_072;

    private static final class Budget {
        final Nbt.BoundedReader reader = new Nbt.BoundedReader(MAX_ITEM, 128, MAX_TAGS, 4 * MAX_TAGS);
        int remaining = MAX_BATCH;

        void consume(final int bytes) {
            if (bytes > MAX_ITEM || bytes > remaining) throw invalid("Uncompressed item data too large");
            remaining -= bytes;
        }
    }

    private static IllegalArgumentException invalid(final String message) {
        return new IllegalArgumentException(message);
    }

    public static byte[] encode(final ItemStack stack) {
        return encode(stack, new Budget());
    }

    private static byte[] encode(final ItemStack stack, final Budget budget) {
        if (stack == null || stack.isEmpty()) throw invalid("Cannot serialize an empty stack");
        if (stack.isModItem() && stack.hasItemMeta()) throw invalid("Unsupported mod item components");
        final String id = stack.isModItem() ? stack.getModItemId()
                : "minecraft:" + stack.getType().name().toLowerCase(Locale.ROOT);
        final byte[] patch = ContainerStackCodec.encodeDiskStack(stack);
        final Nbt.CompoundTag root = new Nbt.CompoundTag().putString("id", id).putInt("count", stack.getAmount());
        if (patch.length != 0) root.put("components", budget.reader.read(patch, true).child("components"));
        root.putInt("DataVersion", DATA_VERSION);
        final byte[] document = Nbt.toNamedBytes(root, "");
        budget.consume(document.length);
        try {
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (var gzip = new GZIPOutputStream(bytes)) {
                gzip.write(document);
            }
            return bytes.toByteArray();
        } catch (final IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    public static ItemStack decode(final byte[] data) {
        if (data == null) throw invalid("Missing item bytes");
        return decode(data, 0, data.length, new Budget());
    }

    private static ItemStack decode(final byte[] bytes, final int offset, final int length, final Budget budget) {
        if (length <= 0 || length > MAX_COMPRESSED) throw invalid("Invalid item length");
        final byte[] document;
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(bytes, offset, length))) {
            document = gzip.readNBytes(Math.min(MAX_ITEM, budget.remaining) + 1);
            budget.consume(document.length);
        } catch (final IOException error) {
            throw new IllegalArgumentException("Malformed gzip item", error);
        }
        if (!(budget.reader.read(document, true) instanceof Nbt.CompoundTag root)) {
            throw invalid("Expected an item compound");
        }
        final var fields = root.entries();
        final var version = fields.remove("DataVersion");
        if (version != null && (!(version instanceof Nbt.IntTag v) || v.value() > DATA_VERSION || v.value() < 0)) {
            throw invalid("Unsupported item data version");
        }
        if (!(fields.remove("id") instanceof Nbt.StringTag name)) throw invalid("Missing item id");
        final Nbt.Tag count = fields.remove("count");
        final int amount;
        if (count == null) amount = 1;
        else if (count instanceof Nbt.IntTag number) amount = number.value();
        else throw invalid("Invalid item count");
        if (fields.size() > 1 || !fields.isEmpty() && !(root.get("components") instanceof Nbt.CompoundTag)) {
            throw invalid("Unsupported item fields");
        }
        if ("minecraft:air".equals(name.value()) && fields.isEmpty()) return ItemStack.empty();
        final byte[] patch = fields.isEmpty() ? new byte[0] : Nbt.toNamedBytes(root, "");
        return ContainerStackCodec.decodeDiskStack(name.value(), amount, patch);
    }

    public static byte[] encodeAll(final Collection<ItemStack> slots) {
        if (slots == null || slots.size() > MAX_SLOTS) throw invalid("Invalid item array");
        final int count = slots.size();
        final Budget budget = new Budget();
        final var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeByte(FORMAT);
            out.writeInt(count);
            int written = 0;
            for (final ItemStack stack : slots) {
                if (++written > count) throw invalid("Item collection changed");
                if (stack == null || stack.isEmpty()) {
                    out.writeInt(0);
                } else {
                    final byte[] data = encode(stack, budget);
                    out.writeInt(data.length);
                    out.write(data);
                }
                if (bytes.size() > MAX_BATCH) throw invalid("Item array too large");
            }
            if (written != count) throw invalid("Item collection changed");
        } catch (final IOException error) {
            throw new UncheckedIOException(error);
        }
        return bytes.toByteArray();
    }

    public static ItemStack[] decodeAll(final byte[] bytes) {
        if (bytes == null || bytes.length > MAX_BATCH) throw invalid("Invalid item array");
        final Budget budget = new Budget();
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readUnsignedByte() != FORMAT) throw invalid("Unsupported item array format");
            final int count = in.readInt();
            if (count < 0 || count > MAX_SLOTS || count > in.available() / 4) throw invalid("Invalid slot count");
            final ItemStack[] result = new ItemStack[count];
            for (int i = 0; i < count; ++i) {
                final int length = in.readInt();
                if (length < 0 || length > in.available()) throw invalid("Invalid item length");
                result[i] = length == 0 ? ItemStack.empty()
                        : decode(bytes, bytes.length - in.available(), length, budget);
                in.skipNBytes(length);
            }
            if (in.available() != 0) throw invalid("Trailing item data");
            return result;
        } catch (final IOException error) {
            throw new IllegalArgumentException("Malformed item array", error);
        }
    }
}
