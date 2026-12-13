package io.papermc.paper.registry.tag;

public interface TagKey<T extends java.lang.Object> extends net.kyori.adventure.key.Keyed {
    static <T extends java.lang.Object> io.papermc.paper.registry.tag.TagKey<T> create(io.papermc.paper.registry.RegistryKey<T> p0, net.kyori.adventure.key.Key p1) { throw new UnsupportedOperationException("stub"); }
    static <T extends java.lang.Object> io.papermc.paper.registry.tag.TagKey<T> create(io.papermc.paper.registry.RegistryKey<T> p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.registry.RegistryKey<T> registryKey();
}
