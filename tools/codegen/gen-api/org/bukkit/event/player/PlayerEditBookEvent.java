package org.bukkit.event.player;

public class PlayerEditBookEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.meta.BookMeta previousBookMeta = null;
    private final int slot = 0;
    private org.bukkit.inventory.meta.BookMeta newBookMeta = null;
    private boolean isSigning = false;
    private boolean cancelled = false;
    public PlayerEditBookEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.meta.BookMeta getPreviousBookMeta() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.meta.BookMeta getNewBookMeta() { throw new UnsupportedOperationException("stub"); }
    public int getSlot() { throw new UnsupportedOperationException("stub"); }
    public void setNewBookMeta(org.bukkit.inventory.meta.BookMeta p0) throws java.lang.IllegalArgumentException { throw new UnsupportedOperationException("stub"); }
    public boolean isSigning() { throw new UnsupportedOperationException("stub"); }
    public void setSigning(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
