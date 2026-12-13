package org.bukkit.plugin;

public class SimpleServicesManager implements org.bukkit.plugin.ServicesManager {
    private final java.util.Map<java.lang.Class<?>, java.util.List<org.bukkit.plugin.RegisteredServiceProvider<?>>> providers = null;
    public SimpleServicesManager() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public <T extends java.lang.Object> void register(java.lang.Class<T> p0, T p1, org.bukkit.plugin.Plugin p2, org.bukkit.plugin.ServicePriority p3) { throw new UnsupportedOperationException("stub"); }
    public void unregisterAll(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public void unregister(java.lang.Class<?> p0, java.lang.Object p1) { throw new UnsupportedOperationException("stub"); }
    public void unregister(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    public <T extends java.lang.Object> T load(java.lang.Class<T> p0) { throw new UnsupportedOperationException("stub"); }
    public <T extends java.lang.Object> org.bukkit.plugin.RegisteredServiceProvider<T> getRegistration(java.lang.Class<T> p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.plugin.RegisteredServiceProvider<?>> getRegistrations(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public <T extends java.lang.Object> java.util.List<org.bukkit.plugin.RegisteredServiceProvider<T>> getRegistrations(java.lang.Class<T> p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<java.lang.Class<?>> getKnownServices() { throw new UnsupportedOperationException("stub"); }
    public <T extends java.lang.Object> boolean isProvidedFor(java.lang.Class<T> p0) { throw new UnsupportedOperationException("stub"); }
}
