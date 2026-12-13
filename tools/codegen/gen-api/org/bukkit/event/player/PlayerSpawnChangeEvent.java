package org.bukkit.event.player;

public class PlayerSpawnChangeEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.player.PlayerSpawnChangeEvent.Cause cause = null;
    private org.bukkit.Location newSpawn = null;
    private boolean forced = false;
    private boolean cancelled = false;
    public PlayerSpawnChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getNewSpawn() { throw new UnsupportedOperationException("stub"); }
    public void setNewSpawn(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerSpawnChangeEvent.Cause getCause() { throw new UnsupportedOperationException("stub"); }
    public boolean isForced() { throw new UnsupportedOperationException("stub"); }
    public void setForced(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Cause {
        COMMAND, BED, RESPAWN_ANCHOR, PLUGIN, RESET, UNKNOWN;
    }
}
