package org.bukkit.event.player;

public class PlayerSignOpenEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.block.Sign sign = null;
    private final org.bukkit.block.sign.Side side = null;
    private final org.bukkit.event.player.PlayerSignOpenEvent.Cause cause = null;
    private boolean cancelled = false;
    public PlayerSignOpenEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Sign getSign() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.sign.Side getSide() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerSignOpenEvent.Cause getCause() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Cause {
        INTERACT, PLACE, PLUGIN, UNKNOWN;
    }
}
