package io.papermc.paper.event.world.border;

public class WorldBorderBoundsChangeEvent extends io.papermc.paper.event.world.border.WorldBorderEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private io.papermc.paper.event.world.border.WorldBorderBoundsChangeEvent.Type type = null;
    private final double oldSize = 0d;
    private double newSize = 0d;
    private long duration = 0L;
    private boolean cancelled = false;
    public WorldBorderBoundsChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.event.world.border.WorldBorderBoundsChangeEvent.Type getType() { throw new UnsupportedOperationException("stub"); }
    public double getOldSize() { throw new UnsupportedOperationException("stub"); }
    public double getNewSize() { throw new UnsupportedOperationException("stub"); }
    public void setNewSize(double p0) { throw new UnsupportedOperationException("stub"); }
    public long getDurationTicks() { throw new UnsupportedOperationException("stub"); }
    public void setDurationTicks(long p0) { throw new UnsupportedOperationException("stub"); }
    public long getDuration() { throw new UnsupportedOperationException("stub"); }
    public void setDuration(long p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Type {
        STARTED_MOVE, INSTANT_MOVE;
    }
}
