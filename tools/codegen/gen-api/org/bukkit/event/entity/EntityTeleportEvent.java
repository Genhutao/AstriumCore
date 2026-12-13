package org.bukkit.event.entity;

public class EntityTeleportEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private org.bukkit.Location from = null;
    private org.bukkit.Location to = null;
    private boolean cancelled = false;
    public EntityTeleportEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getFrom() { throw new UnsupportedOperationException("stub"); }
    public void setFrom(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getTo() { throw new UnsupportedOperationException("stub"); }
    public void setTo(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
