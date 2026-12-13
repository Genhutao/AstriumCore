package org.bukkit.event.entity;

public class EntityChangeBlockEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.block.Block block = null;
    private final org.bukkit.block.data.BlockData to = null;
    private boolean cancelled = false;
    public EntityChangeBlockEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getBlock() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Material getTo() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.data.BlockData getBlockData() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
