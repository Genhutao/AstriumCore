package org.bukkit.event.entity;

public class ProjectileHitEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Entity hitEntity = null;
    private final org.bukkit.block.Block hitBlock = null;
    private final org.bukkit.block.BlockFace hitFace = null;
    private boolean cancelled = false;
    public ProjectileHitEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Projectile getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getHitEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getHitBlock() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.BlockFace getHitBlockFace() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
