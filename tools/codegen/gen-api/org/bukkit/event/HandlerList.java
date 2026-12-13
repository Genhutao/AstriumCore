package org.bukkit.event;

public class HandlerList {
    private volatile org.bukkit.plugin.RegisteredListener[] handlers = null;
    private final java.util.EnumMap<org.bukkit.event.EventPriority, java.util.ArrayList<org.bukkit.plugin.RegisteredListener>> handlerslots = null;
    private static final java.util.ArrayList<org.bukkit.event.HandlerList> allLists = null;
    private static final java.util.Set<java.lang.String> EVENT_TYPES = null;
    public HandlerList() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public static void bakeAll() { throw new UnsupportedOperationException("stub"); }
    public static void unregisterAll() { throw new UnsupportedOperationException("stub"); }
    public static void unregisterAll(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public static void unregisterAll(org.bukkit.event.Listener p0) { throw new UnsupportedOperationException("stub"); }
    public synchronized void register(org.bukkit.plugin.RegisteredListener p0) { throw new UnsupportedOperationException("stub"); }
    public void registerAll(java.util.Collection<org.bukkit.plugin.RegisteredListener> p0) { throw new UnsupportedOperationException("stub"); }
    public synchronized void unregister(org.bukkit.plugin.RegisteredListener p0) { throw new UnsupportedOperationException("stub"); }
    public synchronized void unregister(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public synchronized void unregister(org.bukkit.event.Listener p0) { throw new UnsupportedOperationException("stub"); }
    public synchronized void bake() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.plugin.RegisteredListener[] getRegisteredListeners() { throw new UnsupportedOperationException("stub"); }
    public static java.util.ArrayList<org.bukkit.plugin.RegisteredListener> getRegisteredListeners(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public static java.util.ArrayList<org.bukkit.event.HandlerList> getHandlerLists() { throw new UnsupportedOperationException("stub"); }
}
