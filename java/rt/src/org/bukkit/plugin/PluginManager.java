package org.bukkit.plugin;

import org.bukkit.event.Listener;

/** 插件管理器最小接口（v1）：注册监听器。 */
public interface PluginManager {

    void registerEvents(Listener listener, Plugin plugin);









    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    void registerInterface(java.lang.Class<? extends org.bukkit.plugin.PluginLoader> p0) throws java.lang.IllegalArgumentException;
    org.bukkit.plugin.Plugin getPlugin(java.lang.String p0);
    org.bukkit.plugin.Plugin[] getPlugins();
    boolean isPluginEnabled(java.lang.String p0);
    boolean isPluginEnabled(org.bukkit.plugin.Plugin p0);
    org.bukkit.plugin.Plugin loadPlugin(java.io.File p0) throws org.bukkit.plugin.InvalidPluginException, org.bukkit.plugin.InvalidDescriptionException, org.bukkit.plugin.UnknownDependencyException;
    org.bukkit.plugin.Plugin[] loadPlugins(java.io.File p0);
    org.bukkit.plugin.Plugin[] loadPlugins(java.io.File[] p0);
    void disablePlugins();
    void clearPlugins();
    void callEvent(org.bukkit.event.Event p0) throws java.lang.IllegalStateException;
    void registerEvent(java.lang.Class<? extends org.bukkit.event.Event> p0, org.bukkit.event.Listener p1, org.bukkit.event.EventPriority p2, org.bukkit.plugin.EventExecutor p3, org.bukkit.plugin.Plugin p4);
    void registerEvent(java.lang.Class<? extends org.bukkit.event.Event> p0, org.bukkit.event.Listener p1, org.bukkit.event.EventPriority p2, org.bukkit.plugin.EventExecutor p3, org.bukkit.plugin.Plugin p4, boolean p5);
    void enablePlugin(org.bukkit.plugin.Plugin p0);
    void disablePlugin(org.bukkit.plugin.Plugin p0);
    org.bukkit.permissions.Permission getPermission(java.lang.String p0);
    void addPermission(org.bukkit.permissions.Permission p0);
    void removePermission(org.bukkit.permissions.Permission p0);
    void removePermission(java.lang.String p0);
    java.util.Set<org.bukkit.permissions.Permission> getDefaultPermissions(boolean p0);
    void recalculatePermissionDefaults(org.bukkit.permissions.Permission p0);
    void subscribeToPermission(java.lang.String p0, org.bukkit.permissions.Permissible p1);
    void unsubscribeFromPermission(java.lang.String p0, org.bukkit.permissions.Permissible p1);
    java.util.Set<org.bukkit.permissions.Permissible> getPermissionSubscriptions(java.lang.String p0);
    void subscribeToDefaultPerms(boolean p0, org.bukkit.permissions.Permissible p1);
    void unsubscribeFromDefaultPerms(boolean p0, org.bukkit.permissions.Permissible p1);
    java.util.Set<org.bukkit.permissions.Permissible> getDefaultPermSubscriptions(boolean p0);
    java.util.Set<org.bukkit.permissions.Permission> getPermissions();
    boolean useTimings();
    boolean isTransitiveDependency(io.papermc.paper.plugin.configuration.PluginMeta p0, io.papermc.paper.plugin.configuration.PluginMeta p1);
    void overridePermissionManager(org.bukkit.plugin.Plugin p0, io.papermc.paper.plugin.PermissionManager p1);

}
