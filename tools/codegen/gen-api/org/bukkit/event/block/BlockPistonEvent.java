package org.bukkit.event.block;

public abstract class BlockPistonEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private final org.bukkit.block.BlockFace direction = null;
    private boolean cancelled = false;
    public BlockPistonEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public boolean isSticky() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.BlockFace getDirection() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
}
