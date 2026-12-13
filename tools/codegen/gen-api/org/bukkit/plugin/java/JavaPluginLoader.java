package org.bukkit.plugin.java;

public final class JavaPluginLoader implements org.bukkit.plugin.PluginLoader {
    final org.bukkit.Server server = null;
    private final java.util.regex.Pattern[] fileFilters = null;
    private final java.util.List<org.bukkit.plugin.java.PluginClassLoader> loaders = null;
    private final org.bukkit.plugin.java.LibraryLoader libraryLoader = null;
    public JavaPluginLoader() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.plugin.Plugin loadPlugin(java.io.File p0) throws org.bukkit.plugin.InvalidPluginException { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.plugin.PluginDescriptionFile getPluginDescription(java.io.File p0) throws org.bukkit.plugin.InvalidDescriptionException { throw new UnsupportedOperationException("stub"); }
    public java.util.regex.Pattern[] getPluginFileFilters() { throw new UnsupportedOperationException("stub"); }
    java.lang.Class<?> getClassByName(java.lang.String p0, boolean p1, org.bukkit.plugin.PluginDescriptionFile p2) { throw new UnsupportedOperationException("stub"); }
    void setClass(java.lang.String p0, java.lang.Class<?> p1) { throw new UnsupportedOperationException("stub"); }
    private void removeClass(java.lang.Class<?> p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Map<java.lang.Class<? extends org.bukkit.event.Event>, java.util.Set<org.bukkit.plugin.RegisteredListener>> createRegisteredListeners(org.bukkit.event.Listener p0, org.bukkit.plugin.Plugin p1) { throw new UnsupportedOperationException("stub"); }
    public void enablePlugin(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public void disablePlugin(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
}
