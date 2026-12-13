package org.bukkit.inventory.view;

public interface AnvilView extends org.bukkit.inventory.InventoryView {
    org.bukkit.inventory.AnvilInventory getTopInventory();
    java.lang.String getRenameText();
    int getRepairItemCountCost();
    int getRepairCost();
    int getMaximumRepairCost();
    void setRepairItemCountCost(int p0);
    void setRepairCost(int p0);
    void setMaximumRepairCost(int p0);
    boolean bypassesEnchantmentLevelRestriction();
    void bypassEnchantmentLevelRestriction(boolean p0);
}
