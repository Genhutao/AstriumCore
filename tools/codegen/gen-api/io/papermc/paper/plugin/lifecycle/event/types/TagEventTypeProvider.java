package io.papermc.paper.plugin.lifecycle.event.types;

public interface TagEventTypeProvider {
    <T extends java.lang.Object> io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Prioritizable<io.papermc.paper.plugin.bootstrap.BootstrapContext, io.papermc.paper.plugin.lifecycle.event.registrar.ReloadableRegistrarEvent<io.papermc.paper.tag.PreFlattenTagRegistrar<T>>> preFlatten(io.papermc.paper.registry.RegistryKey<T> p0);
    <T extends java.lang.Object> io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Prioritizable<io.papermc.paper.plugin.bootstrap.BootstrapContext, io.papermc.paper.plugin.lifecycle.event.registrar.ReloadableRegistrarEvent<io.papermc.paper.tag.PostFlattenTagRegistrar<T>>> postFlatten(io.papermc.paper.registry.RegistryKey<T> p0);
}
