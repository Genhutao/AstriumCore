package io.papermc.paper.registry.event;

public interface RegistryEvent<T extends java.lang.Object> extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent {
    io.papermc.paper.registry.RegistryKey<T> registryKey();
}
