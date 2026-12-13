package org.bukkit.event.player;

public class PlayerResourcePackStatusEvent extends org.bukkit.event.player.PlayerEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final java.util.UUID id = null;
    private final org.bukkit.event.player.PlayerResourcePackStatusEvent.Status status = null;
    public PlayerResourcePackStatusEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public java.util.UUID getID() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerResourcePackStatusEvent.Status getStatus() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getHash() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Status {
        SUCCESSFULLY_LOADED, DECLINED, FAILED_DOWNLOAD, ACCEPTED, DOWNLOADED, INVALID_URL, FAILED_RELOAD, DISCARDED;
    }
}
