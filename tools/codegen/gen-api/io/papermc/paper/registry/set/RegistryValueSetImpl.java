package io.papermc.paper.registry.set;

record RegistryValueSetImpl<T extends java.lang.Object>(io.papermc.paper.registry.RegistryKey<T> registryKey, java.util.List<T> values) implements io.papermc.paper.registry.set.RegistryValueSet<T> {
    static <T extends java.lang.Object> io.papermc.paper.registry.set.RegistryValueSet<T> create(io.papermc.paper.registry.RegistryKey<T> p0, java.lang.Iterable<? extends T> p1) { throw new UnsupportedOperationException("stub"); }
    public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    public final int hashCode() { throw new UnsupportedOperationException("stub"); }
    public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
}
