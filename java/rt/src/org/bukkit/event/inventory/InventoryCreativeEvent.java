package org.bukkit.event.inventory;

import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

public class InventoryCreativeEvent extends InventoryClickEvent {
    private ItemStack item;

    public InventoryCreativeEvent(InventoryView view, InventoryType.SlotType type, int slot, ItemStack item) {
        super(view, type, slot, ClickType.CREATIVE, InventoryAction.PLACE_ALL);
        this.item = item;
    }

    @Override public ItemStack getCursor() { return item; }
    @Override public void setCursor(ItemStack item) { this.item = item; }
}
