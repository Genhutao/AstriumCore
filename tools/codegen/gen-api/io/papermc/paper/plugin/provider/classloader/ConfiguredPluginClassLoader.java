package io.papermc.paper.plugin.provider.classloader;

public interface ConfiguredPluginClassLoader extends java.io.Closeable {
    io.papermc.paper.plugin.configuration.PluginMeta getConfiguration();
    java.lang.Class<?> loadClass(java.lang.String p0, boolean p1, boolean p2, boolean p3) throws java.lang.ClassNotFoundException;
    void init(org.bukkit.plugin.java.JavaPlugin p0);
    org.bukkit.plugin.java.JavaPlugin getPlugin();
    io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup getGroup();
}
