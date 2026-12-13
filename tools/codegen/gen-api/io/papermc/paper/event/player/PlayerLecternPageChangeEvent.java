package io.papermc.paper.event.player;

public class PlayerLecternPageChangeEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.block.Lectern lectern = null;
    private final org.bukkit.inventory.ItemStack book = null;
    private final io.papermc.paper.event.player.PlayerLecternPageChangeEvent.PageChangeDirection pageChangeDirection = null;
    private final int oldPage = 0;
    private int newPage = 0;
    private boolean cancelled = false;
    public PlayerLecternPageChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Lectern getLectern() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getBook() { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.event.player.PlayerLecternPageChangeEvent.PageChangeDirection getPageChangeDirection() { throw new UnsupportedOperationException("stub"); }
    public int getOldPage() { throw new UnsupportedOperationException("stub"); }
    public int getNewPage() { throw new UnsupportedOperationException("stub"); }
    public void setNewPage(int p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum PageChangeDirection {
        LEFT, RIGHT;
    }
}
