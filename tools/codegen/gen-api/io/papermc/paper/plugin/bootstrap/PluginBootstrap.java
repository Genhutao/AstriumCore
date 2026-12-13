package io.papermc.paper.plugin.bootstrap;

public interface PluginBootstrap {
    void bootstrap(io.papermc.paper.plugin.bootstrap.BootstrapContext p0);
    default org.bukkit.plugin.java.JavaPlugin createPlugin(io.papermc.paper.plugin.bootstrap.PluginProviderContext p0) { throw new UnsupportedOperationException("stub"); }
}
