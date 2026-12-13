package io.papermc.paper.event.player;

public class PlayerFailMoveEvent extends org.bukkit.event.player.PlayerEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final io.papermc.paper.event.player.PlayerFailMoveEvent.FailReason failReason = null;
    private final org.bukkit.Location from = null;
    private final org.bukkit.Location to = null;
    private boolean allowed = false;
    private boolean logWarning = false;
    public PlayerFailMoveEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.event.player.PlayerFailMoveEvent.FailReason getFailReason() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getFrom() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getTo() { throw new UnsupportedOperationException("stub"); }
    public boolean isAllowed() { throw new UnsupportedOperationException("stub"); }
    public void setAllowed(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean getLogWarning() { throw new UnsupportedOperationException("stub"); }
    public void setLogWarning(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum FailReason {
        MOVED_INTO_UNLOADED_CHUNK, MOVED_TOO_QUICKLY, MOVED_WRONGLY, CLIPPED_INTO_BLOCK;
    }
}
