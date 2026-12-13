package io.papermc.paper.registry.set;

public interface RegistryValueSet<T extends java.lang.Object> extends java.lang.Iterable<T>, io.papermc.paper.registry.set.RegistrySet<T> {
    default int size() { throw new UnsupportedOperationException("stub"); }
    java.util.Collection<T> values();
    default java.util.Iterator<T> iterator() { throw new UnsupportedOperationException("stub"); }
}
