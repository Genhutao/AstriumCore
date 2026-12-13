package io.papermc.paper.registry.event.type;

public interface RegistryEntryAddConfiguration<T extends java.lang.Object> extends io.papermc.paper.plugin.lifecycle.event.handler.configuration.PrioritizedLifecycleEventHandlerConfiguration<io.papermc.paper.plugin.bootstrap.BootstrapContext> {
    default io.papermc.paper.registry.event.type.RegistryEntryAddConfiguration<T> filter(io.papermc.paper.registry.TypedKey<T> p0) { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.registry.event.type.RegistryEntryAddConfiguration<T> filter(java.util.function.Predicate<io.papermc.paper.registry.TypedKey<T>> p0);
    io.papermc.paper.registry.event.type.RegistryEntryAddConfiguration<T> priority(int p0);
    io.papermc.paper.registry.event.type.RegistryEntryAddConfiguration<T> monitor();
}
