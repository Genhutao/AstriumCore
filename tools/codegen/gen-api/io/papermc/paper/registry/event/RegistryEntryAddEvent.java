package io.papermc.paper.registry.event;

public interface RegistryEntryAddEvent<T extends java.lang.Object, B extends io.papermc.paper.registry.RegistryBuilder<T>> extends io.papermc.paper.registry.event.RegistryEvent<T> {
    B builder();
    io.papermc.paper.registry.TypedKey<T> key();
    <V extends org.bukkit.Keyed> io.papermc.paper.registry.tag.Tag<V> getOrCreateTag(io.papermc.paper.registry.tag.TagKey<V> p0);
}
