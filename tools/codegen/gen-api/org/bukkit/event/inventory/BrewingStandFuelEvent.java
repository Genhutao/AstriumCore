package org.bukkit.event.inventory;

public class BrewingStandFuelEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.ItemStack fuel = null;
    private int fuelPower = 0;
    private boolean consuming = false;
    private boolean cancelled = false;
    public BrewingStandFuelEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getFuel() { throw new UnsupportedOperationException("stub"); }
    public int getFuelPower() { throw new UnsupportedOperationException("stub"); }
    public void setFuelPower(int p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isConsuming() { throw new UnsupportedOperationException("stub"); }
    public void setConsuming(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
