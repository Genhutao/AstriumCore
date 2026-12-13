package io.papermc.paper.plugin.loader;

public interface PluginClasspathBuilder {
    io.papermc.paper.plugin.loader.PluginClasspathBuilder addLibrary(io.papermc.paper.plugin.loader.library.ClassPathLibrary p0);
    io.papermc.paper.plugin.bootstrap.PluginProviderContext getContext();
}
