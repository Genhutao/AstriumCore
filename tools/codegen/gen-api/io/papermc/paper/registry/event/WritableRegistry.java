package io.papermc.paper.registry.event;

public interface WritableRegistry<T extends java.lang.Object, B extends io.papermc.paper.registry.RegistryBuilder<T>> {
    default void register(io.papermc.paper.registry.TypedKey<T> p0, java.util.function.Consumer<? super B> p1) { throw new UnsupportedOperationException("stub"); }
    void registerWith(io.papermc.paper.registry.TypedKey<T> p0, java.util.function.Consumer<io.papermc.paper.registry.RegistryBuilderFactory<T, B>> p1);
}
