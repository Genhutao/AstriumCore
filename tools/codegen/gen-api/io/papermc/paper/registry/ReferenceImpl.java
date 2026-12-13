package io.papermc.paper.registry;

record ReferenceImpl<T extends org.bukkit.Keyed>(org.bukkit.Registry<T> registry, org.bukkit.NamespacedKey key) implements io.papermc.paper.registry.Reference<T> {
    public T value() { throw new UnsupportedOperationException("stub"); }
    public T valueOrNull() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.NamespacedKey getKey() { throw new UnsupportedOperationException("stub"); }
    public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    public final int hashCode() { throw new UnsupportedOperationException("stub"); }
    public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
}
