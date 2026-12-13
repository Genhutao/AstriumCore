package org.bukkit.event.entity;

public class EntityCreatePortalEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final java.util.List<org.bukkit.block.BlockState> blocks = null;
    private final org.bukkit.PortalType type = null;
    private boolean cancelled = false;
    public EntityCreatePortalEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LivingEntity getEntity() { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.block.BlockState> getBlocks() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.PortalType getPortalType() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
