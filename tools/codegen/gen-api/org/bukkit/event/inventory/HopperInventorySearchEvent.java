package org.bukkit.event.inventory;

public class HopperInventorySearchEvent extends org.bukkit.event.block.BlockEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private org.bukkit.inventory.Inventory inventory = null;
    private final org.bukkit.event.inventory.HopperInventorySearchEvent.ContainerType containerType = null;
    private final org.bukkit.block.Block searchBlock = null;
    public HopperInventorySearchEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public void setInventory(org.bukkit.inventory.Inventory p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.Inventory getInventory() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.inventory.HopperInventorySearchEvent.ContainerType getContainerType() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getSearchBlock() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum ContainerType {
        SOURCE, DESTINATION;
    }
}
