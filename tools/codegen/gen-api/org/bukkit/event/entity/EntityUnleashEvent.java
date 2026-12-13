package org.bukkit.event.entity;

public class EntityUnleashEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.entity.EntityUnleashEvent.UnleashReason reason = null;
    private boolean dropLeash = false;
    private boolean cancelled = false;
    public EntityUnleashEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.entity.EntityUnleashEvent.UnleashReason getReason() { throw new UnsupportedOperationException("stub"); }
    public boolean isDropLeash() { throw new UnsupportedOperationException("stub"); }
    public void setDropLeash(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum UnleashReason {
        HOLDER_GONE, PLAYER_UNLEASH, DISTANCE, UNKNOWN;
    }
}
