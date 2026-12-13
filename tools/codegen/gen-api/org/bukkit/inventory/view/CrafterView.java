package org.bukkit.inventory.view;

public interface CrafterView extends org.bukkit.inventory.InventoryView {
    org.bukkit.inventory.CrafterInventory getTopInventory();
    boolean isSlotDisabled(int p0);
    boolean isPowered();
    void setSlotDisabled(int p0, boolean p1);
}
