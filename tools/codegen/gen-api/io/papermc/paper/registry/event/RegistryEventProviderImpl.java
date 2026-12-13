package io.papermc.paper.registry.event;

record RegistryEventProviderImpl<T extends java.lang.Object, B extends io.papermc.paper.registry.RegistryBuilder<T>>(io.papermc.paper.registry.RegistryKey<T> registryKey) implements io.papermc.paper.registry.event.RegistryEventProvider<T, B> {
    static <T extends java.lang.Object, B extends io.papermc.paper.registry.RegistryBuilder<T>> io.papermc.paper.registry.event.RegistryEventProvider<T, B> create(io.papermc.paper.registry.RegistryKey<T> p0) { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.registry.event.type.RegistryEntryAddEventType<T, B> entryAdd() { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Prioritizable<io.papermc.paper.plugin.bootstrap.BootstrapContext, io.papermc.paper.registry.event.RegistryComposeEvent<T, B>> compose() { throw new UnsupportedOperationException("stub"); }
    public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    public final int hashCode() { throw new UnsupportedOperationException("stub"); }
    public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
}
