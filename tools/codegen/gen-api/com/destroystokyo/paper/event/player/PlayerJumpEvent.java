package com.destroystokyo.paper.event.player;

public class PlayerJumpEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.Location to = null;
    private org.bukkit.Location from = null;
    private boolean cancelled = false;
    public PlayerJumpEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getFrom() { throw new UnsupportedOperationException("stub"); }
    public void setFrom(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getTo() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
