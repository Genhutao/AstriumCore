package io.papermc.paper.registry.set;

public interface RegistryKeySet<T extends org.bukkit.Keyed> extends java.lang.Iterable<io.papermc.paper.registry.TypedKey<T>>, io.papermc.paper.registry.set.RegistrySet<T> {
    default int size() { throw new UnsupportedOperationException("stub"); }
    java.util.Collection<io.papermc.paper.registry.TypedKey<T>> values();
    java.util.Collection<T> resolve(org.bukkit.Registry<T> p0);
    boolean contains(io.papermc.paper.registry.TypedKey<T> p0);
    default java.util.Iterator<io.papermc.paper.registry.TypedKey<T>> iterator() { throw new UnsupportedOperationException("stub"); }
}
