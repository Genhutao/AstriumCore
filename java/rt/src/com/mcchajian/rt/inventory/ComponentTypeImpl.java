package com.mcchajian.rt.inventory;

import org.bukkit.NamespacedKey;

import io.papermc.paper.datacomponent.DataComponentType;

/**
 * 真实 {@link DataComponentType} 实现（带真实线缆 id）。
 *
 * <p>用于 {@code io.papermc.paper.datacomponent.DataComponentTypes} 的已支持常量
 * （见该类头注释）；未支持组件类型的常量保持 {@code null}（插件访问时明确失败，
 * 绝不编造）。{@link #networkId()} 是真实 1.21.11
 * {@code BuiltInRegistries.DATA_COMPONENT_TYPE} id（服务端 Bootstrap 导出）。
 */
public final class ComponentTypeImpl<T> {

    private ComponentTypeImpl() {
    }

    /** 有值组件类型。 */
    public static final class Valued<T> implements DataComponentType.Valued<T> {
        private final NamespacedKey key;
        private final int networkId;
        private final boolean persistent;

        public Valued(final String keyPath, final int networkId) {
            this(keyPath, networkId, true);
        }

        public Valued(final String keyPath, final int networkId, final boolean persistent) {
            this.key = NamespacedKey.minecraft(keyPath);
            this.networkId = networkId;
            this.persistent = persistent;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        @Override
        public net.kyori.adventure.key.Key key() {
            return key;
        }

        @Override
        public boolean isPersistent() {
            return persistent;
        }

        /** 真实线缆 id（{@code BuiltInRegistries.DATA_COMPONENT_TYPE}）。 */
        public int networkId() {
            return networkId;
        }
    }

    /** 无值组件类型（如 {@code unbreakable}）。 */
    public static final class NonValued implements DataComponentType.NonValued {
        private final NamespacedKey key;
        private final int networkId;
        private final boolean persistent;

        public NonValued(final String keyPath, final int networkId) {
            this(keyPath, networkId, true);
        }

        public NonValued(final String keyPath, final int networkId, final boolean persistent) {
            this.key = NamespacedKey.minecraft(keyPath);
            this.networkId = networkId;
            this.persistent = persistent;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        @Override
        public net.kyori.adventure.key.Key key() {
            return key;
        }

        @Override
        public boolean isPersistent() {
            return persistent;
        }

        /** 真实线缆 id。 */
        public int networkId() {
            return networkId;
        }
    }
}
