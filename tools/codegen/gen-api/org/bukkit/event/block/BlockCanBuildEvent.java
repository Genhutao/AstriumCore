package org.bukkit.event.block;

public class BlockCanBuildEvent extends org.bukkit.event.block.BlockEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Player player = null;
    private final org.bukkit.inventory.EquipmentSlot hand = null;
    protected org.bukkit.block.data.BlockData blockData = null;
    protected boolean buildable = false;
    public BlockCanBuildEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getPlayer() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Material getMaterial() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.data.BlockData getBlockData() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.EquipmentSlot getHand() { throw new UnsupportedOperationException("stub"); }
    public boolean isBuildable() { throw new UnsupportedOperationException("stub"); }
    public void setBuildable(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
