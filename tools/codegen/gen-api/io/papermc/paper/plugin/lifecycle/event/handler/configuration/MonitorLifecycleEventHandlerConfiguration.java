package io.papermc.paper.plugin.lifecycle.event.handler.configuration;

public interface MonitorLifecycleEventHandlerConfiguration<O extends io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner> extends io.papermc.paper.plugin.lifecycle.event.handler.configuration.LifecycleEventHandlerConfiguration<O> {
    io.papermc.paper.plugin.lifecycle.event.handler.configuration.MonitorLifecycleEventHandlerConfiguration<O> monitor();
}
