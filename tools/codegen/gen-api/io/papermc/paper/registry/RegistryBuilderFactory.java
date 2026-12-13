package io.papermc.paper.registry;

public interface RegistryBuilderFactory<T extends java.lang.Object, B extends io.papermc.paper.registry.RegistryBuilder<T>> {
    B empty();
    B copyFrom(io.papermc.paper.registry.TypedKey<T> p0);
}
