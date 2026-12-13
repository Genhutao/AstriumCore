package org.bukkit.event.block;

public class BlockDamageEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.block.BlockFace blockFace = null;
    private final org.bukkit.inventory.ItemStack itemInHand = null;
    private final org.bukkit.entity.Player player = null;
    private boolean instaBreak = false;
    private boolean cancelled = false;
    public BlockDamageEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getPlayer() { throw new UnsupportedOperationException("stub"); }
    public boolean getInstaBreak() { throw new UnsupportedOperationException("stub"); }
    public void setInstaBreak(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItemInHand() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.BlockFace getBlockFace() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
