package org.bukkit.event.player;

public class PlayerBedLeaveEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.block.Block bed = null;
    private boolean setBedSpawn = false;
    private boolean cancelled = false;
    public PlayerBedLeaveEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getBed() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldSetSpawnLocation() { throw new UnsupportedOperationException("stub"); }
    public void setSpawnLocation(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
