package org.bukkit.plugin;

public interface ServicesManager {
    <T extends java.lang.Object> void register(java.lang.Class<T> p0, T p1, org.bukkit.plugin.Plugin p2, org.bukkit.plugin.ServicePriority p3);
    void unregisterAll(org.bukkit.plugin.Plugin p0);
    void unregister(java.lang.Class<?> p0, java.lang.Object p1);
    void unregister(java.lang.Object p0);
    <T extends java.lang.Object> T load(java.lang.Class<T> p0);
    <T extends java.lang.Object> org.bukkit.plugin.RegisteredServiceProvider<T> getRegistration(java.lang.Class<T> p0);
    java.util.List<org.bukkit.plugin.RegisteredServiceProvider<?>> getRegistrations(org.bukkit.plugin.Plugin p0);
    <T extends java.lang.Object> java.util.Collection<org.bukkit.plugin.RegisteredServiceProvider<T>> getRegistrations(java.lang.Class<T> p0);
    java.util.Collection<java.lang.Class<?>> getKnownServices();
    <T extends java.lang.Object> boolean isProvidedFor(java.lang.Class<T> p0);
}
