package org.bukkit.plugin;

public interface PluginLoader {
    org.bukkit.plugin.Plugin loadPlugin(java.io.File p0) throws org.bukkit.plugin.InvalidPluginException, org.bukkit.plugin.UnknownDependencyException;
    org.bukkit.plugin.PluginDescriptionFile getPluginDescription(java.io.File p0) throws org.bukkit.plugin.InvalidDescriptionException;
    java.util.regex.Pattern[] getPluginFileFilters();
    java.util.Map<java.lang.Class<? extends org.bukkit.event.Event>, java.util.Set<org.bukkit.plugin.RegisteredListener>> createRegisteredListeners(org.bukkit.event.Listener p0, org.bukkit.plugin.Plugin p1);
    void enablePlugin(org.bukkit.plugin.Plugin p0);
    void disablePlugin(org.bukkit.plugin.Plugin p0);
}
