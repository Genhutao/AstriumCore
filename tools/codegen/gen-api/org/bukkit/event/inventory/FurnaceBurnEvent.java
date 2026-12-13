package org.bukkit.event.inventory;

public class FurnaceBurnEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.ItemStack fuel = null;
    private int burnTime = 0;
    private boolean burning = false;
    private boolean consumeFuel = false;
    private boolean cancelled = false;
    public FurnaceBurnEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getFuel() { throw new UnsupportedOperationException("stub"); }
    public int getBurnTime() { throw new UnsupportedOperationException("stub"); }
    public void setBurnTime(int p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isBurning() { throw new UnsupportedOperationException("stub"); }
    public void setBurning(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean willConsumeFuel() { throw new UnsupportedOperationException("stub"); }
    public void setConsumeFuel(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
