package io.papermc.paper.plugin.lifecycle.event.types;

public final class LifecycleEvents {
    public static final io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Prioritizable<io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner, io.papermc.paper.plugin.lifecycle.event.registrar.ReloadableRegistrarEvent<io.papermc.paper.command.brigadier.Commands>> COMMANDS = null;
    public static final io.papermc.paper.plugin.lifecycle.event.types.TagEventTypeProvider TAGS = null;
    public static final io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Prioritizable<io.papermc.paper.plugin.bootstrap.BootstrapContext, io.papermc.paper.plugin.lifecycle.event.registrar.RegistrarEvent<io.papermc.paper.datapack.DatapackRegistrar>> DATAPACK_DISCOVERY = null;
    public LifecycleEvents() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    static <E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent> io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Monitorable<org.bukkit.plugin.Plugin, E> plugin(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static <E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent> io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Prioritizable<org.bukkit.plugin.Plugin, E> pluginPrioritized(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static <E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent> io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Monitorable<io.papermc.paper.plugin.bootstrap.BootstrapContext, E> bootstrap(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static <E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent> io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Prioritizable<io.papermc.paper.plugin.bootstrap.BootstrapContext, E> bootstrapPrioritized(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static <O extends io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner, E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent, O2 extends O> io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Monitorable<O, E> monitor(java.lang.String p0, java.lang.Class<O2> p1) { throw new UnsupportedOperationException("stub"); }
    static <O extends io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner, E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent> io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Prioritizable<O, E> prioritized(java.lang.String p0, java.lang.Class<? extends O> p1) { throw new UnsupportedOperationException("stub"); }
}
