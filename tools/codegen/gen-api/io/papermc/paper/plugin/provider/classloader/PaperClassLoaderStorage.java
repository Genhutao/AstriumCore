package io.papermc.paper.plugin.provider.classloader;

public interface PaperClassLoaderStorage {
    static io.papermc.paper.plugin.provider.classloader.PaperClassLoaderStorage instance() { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup registerSpigotGroup(org.bukkit.plugin.java.PluginClassLoader p0);
    io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup registerOpenGroup(io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader p0);
    io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup registerAccessBackedGroup(io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader p0, io.papermc.paper.plugin.provider.classloader.ClassLoaderAccess p1);
    void unregisterClassloader(io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader p0);
    boolean registerUnsafePlugin(io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader p0);
}
