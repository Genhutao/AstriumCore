package org.bukkit.event.block;

public class VaultDisplayItemEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private org.bukkit.inventory.ItemStack displayItem = null;
    private boolean cancelled = false;
    public VaultDisplayItemEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getDisplayItem() { throw new UnsupportedOperationException("stub"); }
    public void setDisplayItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
