package io.papermc.paper.plugin.lifecycle.event.types;

public interface LifecycleEventTypeProvider {
    java.util.Optional<io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventTypeProvider> INSTANCE = null;
    static io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventTypeProvider provider() { throw new UnsupportedOperationException("stub"); }
    <O extends io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner, E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent> io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Monitorable<O, E> monitor(java.lang.String p0, java.lang.Class<? extends O> p1);
    <O extends io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner, E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent> io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType.Prioritizable<O, E> prioritized(java.lang.String p0, java.lang.Class<? extends O> p1);
    io.papermc.paper.plugin.lifecycle.event.types.TagEventTypeProvider tagProvider();
}
