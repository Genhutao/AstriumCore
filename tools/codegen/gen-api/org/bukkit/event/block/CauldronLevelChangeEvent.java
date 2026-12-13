package org.bukkit.event.block;

public class CauldronLevelChangeEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Entity entity = null;
    private final org.bukkit.event.block.CauldronLevelChangeEvent.ChangeReason reason = null;
    private final org.bukkit.block.BlockState newState = null;
    private boolean cancelled = false;
    public CauldronLevelChangeEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.block.CauldronLevelChangeEvent.ChangeReason getReason() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.BlockState getNewState() { throw new UnsupportedOperationException("stub"); }
    public int getOldLevel() { throw new UnsupportedOperationException("stub"); }
    public int getNewLevel() { throw new UnsupportedOperationException("stub"); }
    public void setNewLevel(int p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum ChangeReason {
        BUCKET_FILL, BUCKET_EMPTY, BOTTLE_FILL, BOTTLE_EMPTY, BANNER_WASH, ARMOR_WASH, SHULKER_WASH, EXTINGUISH, EVAPORATE, NATURAL_FILL, UNKNOWN;
    }
}
