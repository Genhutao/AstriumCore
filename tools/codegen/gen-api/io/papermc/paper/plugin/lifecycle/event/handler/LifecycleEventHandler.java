package io.papermc.paper.plugin.lifecycle.event.handler;

public interface LifecycleEventHandler<E extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent> {
    void run(E p0);
}
