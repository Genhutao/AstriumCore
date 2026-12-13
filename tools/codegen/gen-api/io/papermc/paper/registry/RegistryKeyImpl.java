package io.papermc.paper.registry;

record RegistryKeyImpl<T extends java.lang.Object>(net.kyori.adventure.key.Key key) implements io.papermc.paper.registry.RegistryKey<T> {
    static final java.util.Set<io.papermc.paper.registry.RegistryKey<?>> REGISTRY_KEYS = null;
    public boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    public int hashCode() { throw new UnsupportedOperationException("stub"); }
    static <T extends java.lang.Object> io.papermc.paper.registry.RegistryKey<T> create(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static <T extends java.lang.Object> io.papermc.paper.registry.RegistryKey<T> createInternal(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
}
