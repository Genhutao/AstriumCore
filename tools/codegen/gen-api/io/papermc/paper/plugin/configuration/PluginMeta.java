package io.papermc.paper.plugin.configuration;

public interface PluginMeta extends net.kyori.adventure.key.Namespaced {
    java.lang.String getName();
    default java.lang.String getDisplayName() { throw new UnsupportedOperationException("stub"); }
    java.lang.String getMainClass();
    org.bukkit.plugin.PluginLoadOrder getLoadOrder();
    java.lang.String getVersion();
    java.lang.String getLoggerPrefix();
    java.util.List<java.lang.String> getPluginDependencies();
    java.util.List<java.lang.String> getPluginSoftDependencies();
    java.util.List<java.lang.String> getLoadBeforePlugins();
    java.util.List<java.lang.String> getProvidedPlugins();
    java.util.List<java.lang.String> getAuthors();
    java.util.List<java.lang.String> getContributors();
    java.lang.String getDescription();
    java.lang.String getWebsite();
    java.util.List<org.bukkit.permissions.Permission> getPermissions();
    org.bukkit.permissions.PermissionDefault getPermissionDefault();
    java.lang.String getAPIVersion();
    default java.lang.String namespace() { throw new UnsupportedOperationException("stub"); }
}
