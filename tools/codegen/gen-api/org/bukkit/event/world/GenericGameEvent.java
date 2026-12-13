package org.bukkit.event.world;

public class GenericGameEvent extends org.bukkit.event.world.WorldEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.GameEvent event = null;
    private final org.bukkit.Location location = null;
    private final org.bukkit.entity.Entity entity = null;
    private int radius = 0;
    private boolean cancelled = false;
    public GenericGameEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.GameEvent getEvent() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getLocation() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getEntity() { throw new UnsupportedOperationException("stub"); }
    public int getRadius() { throw new UnsupportedOperationException("stub"); }
    public void setRadius(int p0) { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
