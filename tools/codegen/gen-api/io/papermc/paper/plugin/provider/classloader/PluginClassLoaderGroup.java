package io.papermc.paper.plugin.provider.classloader;

public interface PluginClassLoaderGroup {
    java.lang.Class<?> getClassByName(java.lang.String p0, boolean p1, io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader p2);
    void remove(io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader p0);
    void add(io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader p0);
    io.papermc.paper.plugin.provider.classloader.ClassLoaderAccess getAccess();
}
