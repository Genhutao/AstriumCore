package com.destroystokyo.paper.event.entity;

public class EndermanEscapeEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final com.destroystokyo.paper.event.entity.EndermanEscapeEvent.Reason reason = null;
    private boolean cancelled = false;
    public EndermanEscapeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Enderman getEntity() { throw new UnsupportedOperationException("stub"); }
    public com.destroystokyo.paper.event.entity.EndermanEscapeEvent.Reason getReason() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Reason {
        RUNAWAY, INDIRECT, CRITICAL_HIT, STARE, DROWN;
    }
}
