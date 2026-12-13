package org.bukkit.plugin;

public interface EventExecutor {
    void execute(org.bukkit.event.Listener p0, org.bukkit.event.Event p1) throws org.bukkit.event.EventException;
    static org.bukkit.plugin.EventExecutor create(java.lang.reflect.Method p0, java.lang.Class<? extends org.bukkit.event.Event> p1) { throw new UnsupportedOperationException("stub"); }
}
