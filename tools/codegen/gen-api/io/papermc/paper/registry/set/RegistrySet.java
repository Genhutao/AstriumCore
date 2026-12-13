package io.papermc.paper.registry.set;

public interface RegistrySet<T extends java.lang.Object> {
    static <T extends java.lang.Object> io.papermc.paper.registry.set.RegistryValueSet<T> valueSet(io.papermc.paper.registry.RegistryKey<T> p0, java.lang.Iterable<? extends T> p1) { throw new UnsupportedOperationException("stub"); }
    static <T extends org.bukkit.Keyed> io.papermc.paper.registry.set.RegistryKeySet<T> keySetFromValues(io.papermc.paper.registry.RegistryKey<T> p0, java.lang.Iterable<? extends T> p1) { throw new UnsupportedOperationException("stub"); }
    static <T extends org.bukkit.Keyed> io.papermc.paper.registry.set.RegistryKeySet<T> keySet(io.papermc.paper.registry.RegistryKey<T> p0, io.papermc.paper.registry.TypedKey<T>[] p1) { throw new UnsupportedOperationException("stub"); }
    static <T extends org.bukkit.Keyed> io.papermc.paper.registry.set.RegistryKeySet<T> keySet(io.papermc.paper.registry.RegistryKey<T> p0, java.lang.Iterable<io.papermc.paper.registry.TypedKey<T>> p1) { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.registry.RegistryKey<T> registryKey();
    int size();
    default boolean isEmpty() { throw new UnsupportedOperationException("stub"); }
}
