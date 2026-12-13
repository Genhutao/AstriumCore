package io.papermc.paper.registry.event;

public interface RegistryEventTypeProvider {
    java.util.Optional<io.papermc.paper.registry.event.RegistryEventTypeProvider> PROVIDER = null;
    static io.papermc.paper.registry.event.RegistryEventTypeProvider provider() { throw new UnsupportedOperationException("stub"); }
    <T extends java.lang.Object, B extends io.papermc.paper.registry.RegistryBuilder<T>> io.papermc.paper.registry.event.type.RegistryEntryAddEventType<T, B> registryEntryAdd(io.papermc.paper.registry.event.RegistryEventProvider<T, B> p0);
    <T extends java.lang.Object, B extends io.papermc.paper.registry.RegistryBuilder<T>> io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Prioritizable<io.papermc.paper.plugin.bootstrap.BootstrapContext, io.papermc.paper.registry.event.RegistryComposeEvent<T, B>> registryCompose(io.papermc.paper.registry.event.RegistryEventProvider<T, B> p0);
}
