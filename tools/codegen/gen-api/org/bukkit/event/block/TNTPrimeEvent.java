package org.bukkit.event.block;

public class TNTPrimeEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.block.TNTPrimeEvent.PrimeCause igniteCause = null;
    private final org.bukkit.entity.Entity primingEntity = null;
    private final org.bukkit.block.Block primingBlock = null;
    private boolean cancelled = false;
    public TNTPrimeEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.block.TNTPrimeEvent.PrimeCause getCause() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getPrimingEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getPrimingBlock() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum PrimeCause {
        FIRE, REDSTONE, PLAYER, EXPLOSION, PROJECTILE, BLOCK_BREAK, DISPENSER;
    }
}
