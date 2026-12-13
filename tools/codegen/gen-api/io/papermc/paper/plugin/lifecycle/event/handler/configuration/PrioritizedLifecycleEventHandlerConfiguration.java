package io.papermc.paper.plugin.lifecycle.event.handler.configuration;

public interface PrioritizedLifecycleEventHandlerConfiguration<O extends io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner> extends io.papermc.paper.plugin.lifecycle.event.handler.configuration.LifecycleEventHandlerConfiguration<O> {
    io.papermc.paper.plugin.lifecycle.event.handler.configuration.PrioritizedLifecycleEventHandlerConfiguration<O> priority(int p0);
    io.papermc.paper.plugin.lifecycle.event.handler.configuration.PrioritizedLifecycleEventHandlerConfiguration<O> monitor();
}
