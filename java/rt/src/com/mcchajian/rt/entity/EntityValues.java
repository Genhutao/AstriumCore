package com.mcchajian.rt.entity;

import com.mcchajian.rt.inventory.McPersistentDataContainer;
import com.mcchajian.rt.inventory.Nbt;

/**
 * The network thread owns the player file. Plugins share a lazy container and
 * publish a single immutable NBT document for each completed mutation.
 */
public final class EntityValues {
    private static final byte[] ABSENT = new byte[0];
    private byte[] initial = ABSENT;
    private volatile byte[] changed;
    private volatile McPersistentDataContainer container;

    public EntityValues() {}

    public EntityValues(byte[] initial) {
        this.initial = initial == null ? null : initial.length == 0 ? ABSENT : initial.clone();
    }

    public McPersistentDataContainer data() {
        var cached = container;
        if (cached != null) return cached;
        synchronized (this) {
            if (container != null) return container;
            if (initial == null) throw new IllegalStateException("Unavailable BukkitValues");
            Nbt.CompoundTag root;
            try {
                root = initial.length == 0 ? new Nbt.CompoundTag() : McPersistentDataContainer.decode(initial);
            } catch (IllegalArgumentException invalid) {
                throw new IllegalStateException("Invalid BukkitValues", invalid);
            }
            container = new McPersistentDataContainer(root, next ->
                    changed = next.isEmpty() ? ABSENT : McPersistentDataContainer.encodeStored(next, "BukkitValues"));
            initial = null;
            return container;
        }
    }

    /** Null retains an untouched tag, including an unreadable one. */
    /** Reload without invalidating a plugin's earlier getPersistentDataContainer() reference. */
    public synchronized void reload(Nbt.CompoundTag document) {
        if (container == null) {
            initial = document.isEmpty() ? ABSENT : McPersistentDataContainer.encodeStored(document, "BukkitValues");
            changed = null;
            return;
        }
        synchronized (container) {
            try {
                container.readFromBytes(McPersistentDataContainer.encodeStored(document, "BukkitValues"));
                changed = null;
            } catch (java.io.IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        }
    }

    public byte[] changes() {
        byte[] snapshot = changed;
        return snapshot == null ? null : snapshot.clone();
    }
}
