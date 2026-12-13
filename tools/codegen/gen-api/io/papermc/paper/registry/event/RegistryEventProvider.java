package io.papermc.paper.registry.event;

public interface RegistryEventProvider<T extends java.lang.Object, B extends io.papermc.paper.registry.RegistryBuilder<T>> {
    io.papermc.paper.registry.event.type.RegistryEntryAddEventType<T, B> entryAdd();
    io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Prioritizable<io.papermc.paper.plugin.bootstrap.BootstrapContext, io.papermc.paper.registry.event.RegistryComposeEvent<T, B>> compose();
    io.papermc.paper.registry.RegistryKey<T> registryKey();
}
