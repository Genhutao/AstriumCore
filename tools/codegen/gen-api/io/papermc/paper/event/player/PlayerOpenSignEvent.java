package io.papermc.paper.event.player;

public class PlayerOpenSignEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.block.Sign sign = null;
    private final org.bukkit.block.sign.Side side = null;
    private final io.papermc.paper.event.player.PlayerOpenSignEvent.Cause cause = null;
    private boolean cancelled = false;
    public PlayerOpenSignEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Sign getSign() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.sign.Side getSide() { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.event.player.PlayerOpenSignEvent.Cause getCause() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Cause {
        PLACE, INTERACT, PLUGIN, UNKNOWN;
    }
}
