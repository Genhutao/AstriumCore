package io.papermc.paper.registry;

public interface TypedKey<T extends java.lang.Object> extends net.kyori.adventure.key.Key {
    net.kyori.adventure.key.Key key();
    io.papermc.paper.registry.RegistryKey<T> registryKey();
    static <T extends java.lang.Object> io.papermc.paper.registry.TypedKey<T> create(io.papermc.paper.registry.RegistryKey<T> p0, net.kyori.adventure.key.Key p1) { throw new UnsupportedOperationException("stub"); }
    static <T extends java.lang.Object> io.papermc.paper.registry.TypedKey<T> create(io.papermc.paper.registry.RegistryKey<T> p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
}
