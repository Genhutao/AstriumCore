package org.bukkit.event.inventory;

public class InventoryDragEvent extends org.bukkit.event.inventory.InventoryInteractEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.inventory.DragType type = null;
    private final java.util.Map<java.lang.Integer, org.bukkit.inventory.ItemStack> addedItems = null;
    private final java.util.Set<java.lang.Integer> containerSlots = null;
    private final org.bukkit.inventory.ItemStack oldCursor = null;
    private org.bukkit.inventory.ItemStack newCursor = null;
    public InventoryDragEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.inventory.DragType getType() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getCursor() { throw new UnsupportedOperationException("stub"); }
    public void setCursor(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getOldCursor() { throw new UnsupportedOperationException("stub"); }
    public java.util.Map<java.lang.Integer, org.bukkit.inventory.ItemStack> getNewItems() { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<java.lang.Integer> getRawSlots() { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<java.lang.Integer> getInventorySlots() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
