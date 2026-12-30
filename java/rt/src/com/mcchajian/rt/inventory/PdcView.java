package com.mcchajian.rt.inventory;

import java.io.IOException;
import java.util.Set;

import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataAdapterContext;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import io.papermc.paper.persistence.PersistentDataContainerView;

/**
 * {@link PersistentDataContainerView} 的真实只读视图（{@code ItemStack} 的 PDC 视图）。
 *
 * <p>Each read resolves the current item meta, including edits made after the view was obtained.
 */
public final class PdcView implements PersistentDataContainerView {

    private final java.util.function.Supplier<PersistentDataContainer> delegate;

    public PdcView(final PersistentDataContainer delegate) {
        this(() -> delegate);
    }

    public PdcView(final java.util.function.Supplier<PersistentDataContainer> delegate) {
        this.delegate = delegate;
    }

    @Override
    public <P, C> boolean has(final NamespacedKey key, final PersistentDataType<P, C> type) {
        return delegate.get().has(key, type);
    }

    @Override
    public boolean has(final NamespacedKey key) {
        return delegate.get().has(key);
    }

    @Override
    public <P, C> C get(final NamespacedKey key, final PersistentDataType<P, C> type) {
        return delegate.get().get(key, type);
    }

    @Override
    public <P, C> C getOrDefault(final NamespacedKey key, final PersistentDataType<P, C> type,
            final C defaultValue) {
        return delegate.get().getOrDefault(key, type, defaultValue);
    }

    @Override
    public Set<NamespacedKey> getKeys() {
        return delegate.get().getKeys();
    }

    @Override
    public boolean isEmpty() {
        return delegate.get().isEmpty();
    }

    @Override
    public void copyTo(final PersistentDataContainer destination, final boolean replace) {
        delegate.get().copyTo(destination, replace);
    }

    @Override
    public PersistentDataAdapterContext getAdapterContext() {
        return delegate.get().getAdapterContext();
    }

    @Override
    public byte[] serializeToBytes() throws IOException {
        return delegate.get().serializeToBytes();
    }

    @Override
    public int getSize() {
        return delegate.get().getSize();
    }
}
