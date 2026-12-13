package io.papermc.paper.registry;

record TypedKeyImpl<T extends java.lang.Object>(net.kyori.adventure.key.Key key, io.papermc.paper.registry.RegistryKey<T> registryKey) implements io.papermc.paper.registry.TypedKey<T> {
    public java.lang.String namespace() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String value() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String asString() { throw new UnsupportedOperationException("stub"); }
    public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    public final int hashCode() { throw new UnsupportedOperationException("stub"); }
    public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
}
