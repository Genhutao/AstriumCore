package org.bukkit.plugin.java;

public final class PluginClassLoader extends java.net.URLClassLoader implements io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader {
    private final org.bukkit.plugin.java.JavaPluginLoader loader = null;
    private final java.util.Map<java.lang.String, java.lang.Class<?>> classes = null;
    private final org.bukkit.plugin.PluginDescriptionFile description = null;
    private final java.io.File dataFolder = null;
    private final java.io.File file = null;
    private final java.util.jar.JarFile jar = null;
    private final java.util.jar.Manifest manifest = null;
    private final java.net.URL url = null;
    private final java.lang.ClassLoader libraryLoader = null;
    final org.bukkit.plugin.java.JavaPlugin plugin = null;
    private org.bukkit.plugin.java.JavaPlugin pluginInit = null;
    private java.lang.IllegalStateException pluginState = null;
    private final java.util.Set<java.lang.String> seenIllegalAccess = null;
    private java.util.logging.Logger logger = null;
    private io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup classLoaderGroup = null;
    public io.papermc.paper.plugin.provider.entrypoint.DependencyContext dependencyContext = null;
    public PluginClassLoader() throws java.lang.Throwable { super((java.net.URL[]) null); throw new UnsupportedOperationException("stub"); }
    public java.net.URL getResource(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Enumeration<java.net.URL> getResources(java.lang.String p0) throws java.io.IOException { throw new UnsupportedOperationException("stub"); }
    private <T extends java.lang.Object> void addEnumeration(java.util.ArrayList<T> p0, java.util.Enumeration<T> p1) { throw new UnsupportedOperationException("stub"); }
    public java.lang.Class<?> loadClass(java.lang.String p0, boolean p1, boolean p2, boolean p3) throws java.lang.ClassNotFoundException { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.plugin.configuration.PluginMeta getConfiguration() { throw new UnsupportedOperationException("stub"); }
    public void init(org.bukkit.plugin.java.JavaPlugin p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.plugin.java.JavaPlugin getPlugin() { throw new UnsupportedOperationException("stub"); }
    protected java.lang.Class<?> loadClass(java.lang.String p0, boolean p1) throws java.lang.ClassNotFoundException { throw new UnsupportedOperationException("stub"); }
    java.lang.Class<?> loadClass0(java.lang.String p0, boolean p1, boolean p2, boolean p3) throws java.lang.ClassNotFoundException { throw new UnsupportedOperationException("stub"); }
    protected java.lang.Class<?> findClass(java.lang.String p0) throws java.lang.ClassNotFoundException { throw new UnsupportedOperationException("stub"); }
    public void close() throws java.io.IOException { throw new UnsupportedOperationException("stub"); }
    java.util.Collection<java.lang.Class<?>> getClasses() { throw new UnsupportedOperationException("stub"); }
    public synchronized void initialize(org.bukkit.plugin.java.JavaPlugin p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    void setClass(java.lang.String p0, java.lang.Class<?> p1) { throw new UnsupportedOperationException("stub"); }
    private void removeClass(java.lang.Class<?> p0) { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup getGroup() { throw new UnsupportedOperationException("stub"); }
}
