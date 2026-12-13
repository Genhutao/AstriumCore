package io.papermc.paper.registry.set;

public interface RegistryValueSetBuilder<API extends java.lang.Object, ENTRY_BUILDER extends io.papermc.paper.registry.RegistryBuilder<API>> {
    io.papermc.paper.registry.set.RegistryValueSetBuilder<API, ENTRY_BUILDER> add(java.util.function.Consumer<io.papermc.paper.registry.RegistryBuilderFactory<API, ? extends ENTRY_BUILDER>> p0);
    io.papermc.paper.registry.set.RegistryValueSet<API> build();
}
