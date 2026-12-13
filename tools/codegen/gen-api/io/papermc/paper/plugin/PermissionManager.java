package io.papermc.paper.plugin;

public interface PermissionManager {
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
    void addPermissions(java.util.List<org.bukkit.permissions.Permission> p0);
    void clearPermissions();
}
