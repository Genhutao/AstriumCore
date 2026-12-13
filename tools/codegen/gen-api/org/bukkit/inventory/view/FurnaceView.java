package org.bukkit.inventory.view;

public interface FurnaceView extends org.bukkit.inventory.InventoryView {
    org.bukkit.inventory.FurnaceInventory getTopInventory();
    float getCookTime();
    float getBurnTime();
    boolean isBurning();
    void setCookTime(int p0, int p1);
    void setBurnTime(int p0, int p1);
}
