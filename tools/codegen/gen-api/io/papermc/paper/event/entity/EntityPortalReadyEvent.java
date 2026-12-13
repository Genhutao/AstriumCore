package io.papermc.paper.event.entity;

public class EntityPortalReadyEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.PortalType portalType = null;
    private org.bukkit.World targetWorld = null;
    private boolean cancelled = false;
    public EntityPortalReadyEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.World getTargetWorld() { throw new UnsupportedOperationException("stub"); }
    public void setTargetWorld(org.bukkit.World p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.PortalType getPortalType() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
