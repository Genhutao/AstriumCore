package io.papermc.paper.event.world.border;

public class WorldBorderCenterChangeEvent extends io.papermc.paper.event.world.border.WorldBorderEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.Location oldCenter = null;
    private org.bukkit.Location newCenter = null;
    private boolean cancelled = false;
    public WorldBorderCenterChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getOldCenter() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getNewCenter() { throw new UnsupportedOperationException("stub"); }
    public void setNewCenter(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
