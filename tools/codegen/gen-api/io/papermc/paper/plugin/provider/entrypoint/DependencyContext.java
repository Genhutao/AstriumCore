package io.papermc.paper.plugin.provider.entrypoint;

public interface DependencyContext {
    boolean isTransitiveDependency(io.papermc.paper.plugin.configuration.PluginMeta p0, io.papermc.paper.plugin.configuration.PluginMeta p1);
    boolean hasDependency(java.lang.String p0);
}
