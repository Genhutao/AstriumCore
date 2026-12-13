package org.bukkit.entity.minecart;

public interface HopperMinecart extends org.bukkit.entity.Minecart, org.bukkit.inventory.InventoryHolder, com.destroystokyo.paper.loottable.LootableEntityInventory {
    boolean isEnabled();
    void setEnabled(boolean p0);
    int getPickupCooldown();
    void setPickupCooldown(int p0);
}
