package org.bukkit.plugin;

public class TimedRegisteredListener extends org.bukkit.plugin.RegisteredListener {
    private int count = 0;
    private long totalTime = 0L;
    private java.lang.Class<? extends org.bukkit.event.Event> eventClass = null;
    private boolean multiple = false;
    public TimedRegisteredListener() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public void callEvent(org.bukkit.event.Event p0) throws org.bukkit.event.EventException { throw new UnsupportedOperationException("stub"); }
    private static java.lang.Class<?> getCommonSuperclass(java.lang.Class<?> p0, java.lang.Class<?> p1) { throw new UnsupportedOperationException("stub"); }
    public void reset() { throw new UnsupportedOperationException("stub"); }
    public int getCount() { throw new UnsupportedOperationException("stub"); }
    public long getTotalTime() { throw new UnsupportedOperationException("stub"); }
    public java.lang.Class<? extends org.bukkit.event.Event> getEventClass() { throw new UnsupportedOperationException("stub"); }
    public boolean hasMultiple() { throw new UnsupportedOperationException("stub"); }
}
