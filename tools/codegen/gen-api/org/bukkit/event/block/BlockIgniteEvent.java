package org.bukkit.event.block;

public class BlockIgniteEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.block.BlockIgniteEvent.IgniteCause cause = null;
    private final org.bukkit.entity.Entity ignitingEntity = null;
    private final org.bukkit.block.Block ignitingBlock = null;
    private boolean cancelled = false;
    public BlockIgniteEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.block.BlockIgniteEvent.IgniteCause getCause() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getPlayer() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getIgnitingEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getIgnitingBlock() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum IgniteCause {
        LAVA, FLINT_AND_STEEL, SPREAD, LIGHTNING, FIREBALL, ENDER_CRYSTAL, EXPLOSION, ARROW;
    }
}
