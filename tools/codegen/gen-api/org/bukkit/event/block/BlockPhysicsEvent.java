package org.bukkit.event.block;

public class BlockPhysicsEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.block.data.BlockData changed = null;
    private final org.bukkit.block.Block sourceBlock = null;
    private boolean cancelled = false;
    public BlockPhysicsEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getSourceBlock() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Material getChangedType() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.data.BlockData getChangedBlockData() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
