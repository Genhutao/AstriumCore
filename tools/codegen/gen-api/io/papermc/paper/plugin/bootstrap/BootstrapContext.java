package io.papermc.paper.plugin.bootstrap;

public interface BootstrapContext extends io.papermc.paper.plugin.bootstrap.PluginProviderContext, io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner {
    io.papermc.paper.plugin.lifecycle.event.LifecycleEventManager<io.papermc.paper.plugin.bootstrap.BootstrapContext> getLifecycleManager();
}
