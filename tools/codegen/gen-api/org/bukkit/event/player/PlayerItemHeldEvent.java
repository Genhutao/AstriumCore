package org.bukkit.event.player;

public class PlayerItemHeldEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final int previous = 0;
    private final int current = 0;
    private boolean cancelled = false;
    public PlayerItemHeldEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public int getPreviousSlot() { throw new UnsupportedOperationException("stub"); }
    public int getNewSlot() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
