package org.bukkit.plugin;

public class RegisteredServiceProvider<T extends java.lang.Object> implements java.lang.Comparable<org.bukkit.plugin.RegisteredServiceProvider<?>> {
    private java.lang.Class<T> service = null;
    private org.bukkit.plugin.Plugin plugin = null;
    private T provider = null;
    private org.bukkit.plugin.ServicePriority priority = null;
    public RegisteredServiceProvider() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public java.lang.Class<T> getService() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.plugin.Plugin getPlugin() { throw new UnsupportedOperationException("stub"); }
    public T getProvider() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.plugin.ServicePriority getPriority() { throw new UnsupportedOperationException("stub"); }
    public int compareTo(org.bukkit.plugin.RegisteredServiceProvider<?> p0) { throw new UnsupportedOperationException("stub"); }
}
