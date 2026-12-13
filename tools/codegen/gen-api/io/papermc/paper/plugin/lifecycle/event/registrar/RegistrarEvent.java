package io.papermc.paper.plugin.lifecycle.event.registrar;

public interface RegistrarEvent<R extends io.papermc.paper.plugin.lifecycle.event.registrar.Registrar> extends io.papermc.paper.plugin.lifecycle.event.LifecycleEvent {
    R registrar();
}
