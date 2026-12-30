package com.mcchajian.rt.inventory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataAdapterContext;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** NBT-backed plugin data. Mutable values never cross the API boundary by reference. */
public final class McPersistentDataContainer implements PersistentDataContainer {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_DEPTH = 64;
    private static final int MAX_TAGS = 131072;
    private static final PersistentDataAdapterContext ADAPTER =
            () -> new McPersistentDataContainer(new Nbt.CompoundTag());

    private volatile Nbt.CompoundTag root;
    private final Consumer<Nbt.CompoundTag> publish;

    public McPersistentDataContainer(final Nbt.CompoundTag root) {
        this(root, null);
    }

    /** A backed container publishes a replacement before exposing the new values to readers.
     * The owner supplies an exclusively owned initial root and treats published roots as immutable. */
    public McPersistentDataContainer(final Nbt.CompoundTag root, final Consumer<Nbt.CompoundTag> publish) {
        this.root = Objects.requireNonNull(root, "root");
        this.publish = publish;
    }

    public Nbt.CompoundTag root() {
        return publish == null ? root : snapshot();
    }

    Nbt.CompoundTag snapshot() { return Nbt.copyCompound(root); }

    private synchronized void change(final Consumer<Nbt.CompoundTag> update) {
        if (publish == null) {
            update.accept(root);
            return;
        }
        final Nbt.CompoundTag next = new Nbt.CompoundTag();
        next.entries().putAll(root.entries());
        update.accept(next);
        publish.accept(next);
        root = next;
    }

    private static String name(final NamespacedKey key) {
        if (key == null) throw new IllegalArgumentException("Missing key");
        return key.toString();
    }

    @Override
    public <P, C> void set(final NamespacedKey key, final PersistentDataType<P, C> type, final C value) {
        final String name = name(key);
        if (type == null || value == null) throw new IllegalArgumentException("Missing type or value");
        final Nbt.Tag encoded = PersistentTagCodec.encode(type, type.toPrimitive(value, ADAPTER));
        change(data -> data.put(name, encoded));
    }

    @Override
    public synchronized void remove(final NamespacedKey key) {
        final String name = name(key);
        if (root.get(name) != null) change(data -> data.entries().remove(name));
    }

    @Override
    public <P, C> boolean has(final NamespacedKey key, final PersistentDataType<P, C> type) {
        if (type == null) throw new IllegalArgumentException("Missing type");
        return PersistentTagCodec.matches(type, root.get(name(key)));
    }

    @Override
    public boolean has(final NamespacedKey key) { return root.get(name(key)) != null; }

    @Override
    public <P, C> C get(final NamespacedKey key, final PersistentDataType<P, C> type) {
        if (type == null) throw new IllegalArgumentException("Missing type");
        final Nbt.Tag tag = root.get(name(key));
        if (tag == null) return null;
        final P value = type.getPrimitiveType().cast(PersistentTagCodec.decode(type, tag));
        return type.fromPrimitive(value, ADAPTER);
    }

    @Override
    public <P, C> C getOrDefault(final NamespacedKey key, final PersistentDataType<P, C> type,
                                final C defaultValue) {
        final C value = get(key, type);
        return value == null ? defaultValue : value;
    }

    @Override
    public Set<NamespacedKey> getKeys() {
        final Set<NamespacedKey> keys = new LinkedHashSet<>();
        for (final String name : root.entries().keySet()) {
            try {
                final NamespacedKey key = NamespacedKey.fromString(name);
                if (key != null && key.toString().equals(name)) keys.add(key);
            } catch (final IllegalArgumentException ignored) {
                // Preserve non-Bukkit data on disk without exposing an unusable key.
            }
        }
        return Collections.unmodifiableSet(keys);
    }

    @Override
    public boolean isEmpty() { return root.isEmpty(); }

    @Override
    public int getSize() { return root.entries().size(); }

    @Override
    public PersistentDataAdapterContext getAdapterContext() { return ADAPTER; }

    @Override
    public void copyTo(final PersistentDataContainer other, final boolean replace) {
        if (other == null) throw new IllegalArgumentException("Missing destination");
        if (this == other || isEmpty()) return;
        final Nbt.CompoundTag copy = snapshot();
        if (other instanceof McPersistentDataContainer target) {
            target.change(data -> {
                if (replace) data.entries().putAll(copy.entries());
                else copy.entries().forEach(data.entries()::putIfAbsent);
            });
            return;
        }
        if (!replace) {
            for (final var existing : other.getKeys()) copy.entries().remove(existing.toString());
        }
        try {
            if (!copy.isEmpty()) other.readFromBytes(Nbt.toNamedBytes(copy, ""), false);
        } catch (final IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    /** Prevent a stored document that this runtime could not read on the next load. */
    public static byte[] encodeStored(final Nbt.CompoundTag data, final String name) {
        checkStructure(data, 1, MAX_TAGS);
        final byte[] bytes = Nbt.toNamedBytes(data, name);
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Persistent data exceeds 2 MiB");
        return bytes;
    }

    private static int checkStructure(final Nbt.Tag tag, final int depth, int remaining) {
        if (depth > MAX_DEPTH || --remaining < 0) {
            throw new IllegalArgumentException("Persistent data exceeds NBT limits");
        }
        if (tag instanceof Nbt.CompoundTag compound) {
            for (final var child : compound.entries().values()) {
                remaining = checkStructure(child, depth + 1, remaining);
            }
        } else if (tag instanceof Nbt.ListTag list) {
            for (final var child : list.values()) remaining = checkStructure(child, depth + 1, remaining);
        }
        return remaining;
    }

    @Override
    public byte[] serializeToBytes() throws IOException {
        try {
            return encodeStored(root, "");
        } catch (final IllegalArgumentException error) {
            throw new IOException("Cannot serialize persistent data", error);
        } catch (final UncheckedIOException error) {
            throw error.getCause();
        }
    }

    @Override
    public void readFromBytes(final byte[] bytes) throws IOException {
        readFromBytes(bytes, true);
    }

    @Override
    public void readFromBytes(final byte[] bytes, final boolean clear) throws IOException {
        final Nbt.CompoundTag decoded;
        try {
            // Older builds wrote the network form without a root name. A nonempty legacy
            // document starts with its first child type, not a two-byte name length.
            decoded = decode(bytes);
        } catch (final IllegalArgumentException error) {
            throw new IOException("Invalid persistent data", error);
        }
        change(data -> {
            if (clear) data.entries().clear();
            data.entries().putAll(decoded.entries());
        });
    }

    public static Nbt.CompoundTag decode(final byte[] bytes) {
        if (bytes == null || bytes.length < 2 || bytes[0] != Nbt.TAG_COMPOUND) {
            throw new IllegalArgumentException("Expected a compound root");
        }
        final boolean legacy = bytes.length == 2 || bytes[1] > 0 && bytes[1] <= Nbt.TAG_LONG_ARRAY;
        if (legacy) {
            try {
                return (Nbt.CompoundTag) Nbt.fromBoundedBytes(bytes, false, MAX_BYTES, MAX_DEPTH, MAX_TAGS);
            } catch (final IllegalArgumentException ignored) {
                // A named document can also have a long (>255 byte) root name.
            }
        }
        return (Nbt.CompoundTag) Nbt.fromBoundedBytes(bytes, true, MAX_BYTES, MAX_DEPTH, MAX_TAGS);
    }
}
