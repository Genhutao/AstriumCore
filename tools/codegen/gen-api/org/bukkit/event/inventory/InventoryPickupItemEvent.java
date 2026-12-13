package org.bukkit.event.inventory;

public class InventoryPickupItemEvent extends org.bukkit.event.Event implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.Inventory inventory = null;
    private final org.bukkit.entity.Item item = null;
    private boolean cancelled = false;
    public InventoryPickupItemEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.Inventory getInventory() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Item getItem() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
