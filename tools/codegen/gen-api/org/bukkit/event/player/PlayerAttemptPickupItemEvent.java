package org.bukkit.event.player;

public class PlayerAttemptPickupItemEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Item item = null;
    private final int remaining = 0;
    private boolean flyAtPlayer = false;
    private boolean cancelled = false;
    public PlayerAttemptPickupItemEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Item getItem() { throw new UnsupportedOperationException("stub"); }
    public int getRemaining() { throw new UnsupportedOperationException("stub"); }
    public void setFlyAtPlayer(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean getFlyAtPlayer() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
