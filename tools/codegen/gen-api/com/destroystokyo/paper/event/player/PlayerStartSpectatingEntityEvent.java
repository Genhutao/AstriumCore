package com.destroystokyo.paper.event.player;

public class PlayerStartSpectatingEntityEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Entity currentSpectatorTarget = null;
    private final org.bukkit.entity.Entity newSpectatorTarget = null;
    private boolean cancelled = false;
    public PlayerStartSpectatingEntityEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getCurrentSpectatorTarget() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getNewSpectatorTarget() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
