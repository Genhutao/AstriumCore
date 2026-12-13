package com.destroystokyo.paper.event.player;

public class PlayerSetSpawnEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final com.destroystokyo.paper.event.player.PlayerSetSpawnEvent.Cause cause = null;
    private org.bukkit.Location location = null;
    private boolean forced = false;
    private boolean notifyPlayer = false;
    private net.kyori.adventure.text.Component notification = null;
    private boolean cancelled = false;
    public PlayerSetSpawnEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public com.destroystokyo.paper.event.player.PlayerSetSpawnEvent.Cause getCause() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getLocation() { throw new UnsupportedOperationException("stub"); }
    public void setLocation(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isForced() { throw new UnsupportedOperationException("stub"); }
    public void setForced(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean willNotifyPlayer() { throw new UnsupportedOperationException("stub"); }
    public void setNotifyPlayer(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component getNotification() { throw new UnsupportedOperationException("stub"); }
    public void setNotification(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Cause {
        BED, RESPAWN_ANCHOR, PLAYER_RESPAWN, COMMAND, PLUGIN, UNKNOWN;
    }
}
