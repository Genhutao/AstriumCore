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
 * <p>读写语义：读委托给 meta 的 {@link McPersistentDataContainer}（= {@code custom_data}
 * 组件根 compound）；{@link #copyTo} 允许把内容复制到别的可写容器。
 */
public final class PdcView implements PersistentDataContainerView {

    private final PersistentDataContainer delegate;

    public PdcView(final PersistentDataContainer delegate) {
        this.delegate = delegate;
    }

    @Override
    public <P, C> boolean has(final NamespacedKey key, final PersistentDataType<P, C> type) {
        return delegate.has(key, type);
    }

    @Override
    public boolean has(final NamespacedKey key) {
        return delegate.has(key);
    }

    @Override
    public <P, C> C get(final NamespacedKey key, final PersistentDataType<P, C> type) {
        return delegate.get(key, type);
    }

    @Override
    public <P, C> C getOrDefault(final NamespacedKey key, final PersistentDataType<P, C> type,
            final C defaultValue) {
        return delegate.getOrDefault(key, type, defaultValue);
    }

    @Override
    public Set<NamespacedKey> getKeys() {
        return delegate.getKeys();
    }

    @Override
    public boolean isEmpty() {
        return delegate.isEmpty();
    }

    @Override
    public void copyTo(final PersistentDataContainer destination, final boolean replace) {
        delegate.copyTo(destination, replace);
    }

    @Override
    public PersistentDataAdapterContext getAdapterContext() {
        return delegate.getAdapterContext();
    }

    @Override
    public byte[] serializeToBytes() throws IOException {
        return delegate.serializeToBytes();
    }

    @Override
    public int getSize() {
        return delegate.getSize();
    }
}
