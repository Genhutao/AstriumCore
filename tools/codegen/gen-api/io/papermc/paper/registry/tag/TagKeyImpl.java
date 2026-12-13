package io.papermc.paper.registry.tag;

record TagKeyImpl<T extends java.lang.Object>(io.papermc.paper.registry.RegistryKey<T> registryKey, net.kyori.adventure.key.Key key) implements io.papermc.paper.registry.tag.TagKey<T> {
    public java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    public final int hashCode() { throw new UnsupportedOperationException("stub"); }
    public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
}
