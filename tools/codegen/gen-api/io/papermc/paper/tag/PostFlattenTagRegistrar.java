package io.papermc.paper.tag;

public interface PostFlattenTagRegistrar<T extends java.lang.Object> extends io.papermc.paper.plugin.lifecycle.event.registrar.Registrar {
    io.papermc.paper.registry.RegistryKey<T> registryKey();
    java.util.Map<io.papermc.paper.registry.tag.TagKey<T>, java.util.Collection<io.papermc.paper.registry.TypedKey<T>>> getAllTags();
    boolean hasTag(io.papermc.paper.registry.tag.TagKey<T> p0);
    java.util.Collection<io.papermc.paper.registry.TypedKey<T>> getTag(io.papermc.paper.registry.tag.TagKey<T> p0);
    void addToTag(io.papermc.paper.registry.tag.TagKey<T> p0, java.util.Collection<io.papermc.paper.registry.TypedKey<T>> p1);
    void setTag(io.papermc.paper.registry.tag.TagKey<T> p0, java.util.Collection<io.papermc.paper.registry.TypedKey<T>> p1);
}
