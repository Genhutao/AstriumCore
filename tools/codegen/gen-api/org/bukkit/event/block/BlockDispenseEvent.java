package org.bukkit.event.block;

public class BlockDispenseEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private org.bukkit.inventory.ItemStack item = null;
    private org.bukkit.util.Vector velocity = null;
    private boolean cancelled = false;
    public BlockDispenseEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItem() { throw new UnsupportedOperationException("stub"); }
    public void setItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.util.Vector getVelocity() { throw new UnsupportedOperationException("stub"); }
    public void setVelocity(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
