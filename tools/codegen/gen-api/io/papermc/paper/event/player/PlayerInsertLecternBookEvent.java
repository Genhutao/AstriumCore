package io.papermc.paper.event.player;

public class PlayerInsertLecternBookEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.block.Block block = null;
    private org.bukkit.inventory.ItemStack book = null;
    private boolean cancelled = false;
    public PlayerInsertLecternBookEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getBlock() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Lectern getLectern() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getBook() { throw new UnsupportedOperationException("stub"); }
    public void setBook(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
