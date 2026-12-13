package org.bukkit.event.entity;

public class EntityExplodeEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.Location location = null;
    private final java.util.List<org.bukkit.block.Block> blocks = null;
    private float yield = 0f;
    private final org.bukkit.ExplosionResult result = null;
    private boolean cancelled = false;
    public EntityExplodeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.ExplosionResult getExplosionResult() { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.block.Block> blockList() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getLocation() { throw new UnsupportedOperationException("stub"); }
    public float getYield() { throw new UnsupportedOperationException("stub"); }
    public void setYield(float p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
