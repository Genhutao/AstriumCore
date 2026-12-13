package io.papermc.paper.registry.set;

record RegistryKeySetImpl<T extends org.bukkit.Keyed>(io.papermc.paper.registry.RegistryKey<T> registryKey, java.util.List<io.papermc.paper.registry.TypedKey<T>> values) implements io.papermc.paper.registry.set.RegistryKeySet<T> {
    static <T extends org.bukkit.Keyed> io.papermc.paper.registry.set.RegistryKeySet<T> create(io.papermc.paper.registry.RegistryKey<T> p0, java.lang.Iterable<? extends T> p1) { throw new UnsupportedOperationException("stub"); }
    public boolean contains(io.papermc.paper.registry.TypedKey<T> p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Collection<T> resolve(org.bukkit.Registry<T> p0) { throw new UnsupportedOperationException("stub"); }
    public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    public final int hashCode() { throw new UnsupportedOperationException("stub"); }
    public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
}
