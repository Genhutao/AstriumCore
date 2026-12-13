package org.bukkit.event.inventory;

public class InventoryClickEvent extends org.bukkit.event.inventory.InventoryInteractEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.inventory.ClickType click = null;
    private final org.bukkit.event.inventory.InventoryAction action = null;
    private final org.bukkit.event.inventory.InventoryType.SlotType slotType = null;
    private final int whichSlot = 0;
    private final int rawSlot = 0;
    private org.bukkit.inventory.ItemStack current = null;
    private int hotbarKey = 0;
    public InventoryClickEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.inventory.InventoryType.SlotType getSlotType() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getCursor() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getCurrentItem() { throw new UnsupportedOperationException("stub"); }
    public boolean isRightClick() { throw new UnsupportedOperationException("stub"); }
    public boolean isLeftClick() { throw new UnsupportedOperationException("stub"); }
    public boolean isShiftClick() { throw new UnsupportedOperationException("stub"); }
    public void setCursor(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public void setCurrentItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.Inventory getClickedInventory() { throw new UnsupportedOperationException("stub"); }
    public int getSlot() { throw new UnsupportedOperationException("stub"); }
    public int getRawSlot() { throw new UnsupportedOperationException("stub"); }
    public int getHotbarButton() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.inventory.InventoryAction getAction() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.inventory.ClickType getClick() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
