package io.papermc.paper.event.server;

public class WhitelistStateUpdateEvent extends org.bukkit.event.Event implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final com.destroystokyo.paper.profile.PlayerProfile playerProfile = null;
    private final io.papermc.paper.event.server.WhitelistStateUpdateEvent.WhitelistStatus status = null;
    private boolean cancelled = false;
    public WhitelistStateUpdateEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.OfflinePlayer getPlayer() { throw new UnsupportedOperationException("stub"); }
    public com.destroystokyo.paper.profile.PlayerProfile getPlayerProfile() { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.event.server.WhitelistStateUpdateEvent.WhitelistStatus getStatus() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum WhitelistStatus {
        ADDED, REMOVED;
    }
}
