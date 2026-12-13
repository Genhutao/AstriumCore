package io.papermc.paper.event.block;

public class BlockPreDispenseEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.ItemStack itemStack = null;
    private final int slot = 0;
    private boolean cancelled = false;
    public BlockPreDispenseEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItemStack() { throw new UnsupportedOperationException("stub"); }
    public int getSlot() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
