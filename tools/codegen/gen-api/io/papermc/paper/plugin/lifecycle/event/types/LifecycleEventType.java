package io.papermc.paper.plugin.lifecycle.event.types;

public interface LifecycleEventType<O extends io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner, E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent, C extends io.papermc.paper.plugin.lifecycle.event.handler.configuration.LifecycleEventHandlerConfiguration<O>> {
    java.lang.String name();
    C newHandler(io.papermc.paper.plugin.lifecycle.event.handler.LifecycleEventHandler<? super E> p0);
    public interface Prioritizable<O extends io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner, E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent> extends io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType<O, E, io.papermc.paper.plugin.lifecycle.event.handler.configuration.PrioritizedLifecycleEventHandlerConfiguration<O>> {
    }
    public interface Monitorable<O extends io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner, E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent> extends io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType<O, E, io.papermc.paper.plugin.lifecycle.event.handler.configuration.MonitorLifecycleEventHandlerConfiguration<O>> {
    }
}
