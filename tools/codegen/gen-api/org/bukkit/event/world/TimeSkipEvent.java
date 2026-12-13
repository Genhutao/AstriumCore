package org.bukkit.event.world;

public class TimeSkipEvent extends org.bukkit.event.world.WorldEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.world.TimeSkipEvent.SkipReason skipReason = null;
    private long skipAmount = 0L;
    private boolean cancelled = false;
    public TimeSkipEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.world.TimeSkipEvent.SkipReason getSkipReason() { throw new UnsupportedOperationException("stub"); }
    public long getSkipAmount() { throw new UnsupportedOperationException("stub"); }
    public void setSkipAmount(long p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum SkipReason {
        COMMAND, CUSTOM, NIGHT_SKIP;
    }
}
