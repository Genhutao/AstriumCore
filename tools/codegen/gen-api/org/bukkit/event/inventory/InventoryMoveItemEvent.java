package org.bukkit.event.inventory;

public class InventoryMoveItemEvent extends org.bukkit.event.Event implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.Inventory sourceInventory = null;
    private final org.bukkit.inventory.Inventory destinationInventory = null;
    private org.bukkit.inventory.ItemStack itemStack = null;
    private final boolean didSourceInitiate = false;
    private boolean cancelled = false;
    public InventoryMoveItemEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.Inventory getSource() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItem() { throw new UnsupportedOperationException("stub"); }
    public void setItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.Inventory getDestination() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.Inventory getInitiator() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
