package io.papermc.paper.plugin.lifecycle.event;

public interface LifecycleEventManager<O extends io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner> {
    default <E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent> void registerEventHandler(io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType<? super O, ? extends E, ?> p0, io.papermc.paper.plugin.lifecycle.event.handler.LifecycleEventHandler<? super E> p1) { throw new UnsupportedOperationException("stub"); }
    void registerEventHandler(io.papermc.paper.plugin.lifecycle.event.handler.configuration.LifecycleEventHandlerConfiguration<? super O> p0);
}
