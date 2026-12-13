package io.papermc.paper.plugin.lifecycle.event.registrar;

public interface ReloadableRegistrarEvent<R extends io.papermc.paper.plugin.lifecycle.event.registrar.Registrar> extends io.papermc.paper.plugin.lifecycle.event.registrar.RegistrarEvent<R> {
    io.papermc.paper.plugin.lifecycle.event.registrar.ReloadableRegistrarEvent.Cause cause();
    enum Cause {
        INITIAL, RELOAD;
    }
}
