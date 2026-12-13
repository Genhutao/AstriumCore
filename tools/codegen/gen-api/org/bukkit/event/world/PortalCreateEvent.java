package org.bukkit.event.world;

public class PortalCreateEvent extends org.bukkit.event.world.WorldEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final java.util.List<org.bukkit.block.BlockState> blocks = null;
    private final org.bukkit.entity.Entity entity = null;
    private final org.bukkit.event.world.PortalCreateEvent.CreateReason reason = null;
    private boolean cancelled = false;
    public PortalCreateEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.block.BlockState> getBlocks() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.world.PortalCreateEvent.CreateReason getReason() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum CreateReason {
        FIRE, NETHER_PAIR, END_PLATFORM;
    }
}
