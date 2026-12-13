package org.bukkit.inventory;

public interface AnvilInventory extends org.bukkit.inventory.Inventory {
    java.lang.String getRenameText();
    int getRepairCostAmount();
    void setRepairCostAmount(int p0);
    int getRepairCost();
    void setRepairCost(int p0);
    int getMaximumRepairCost();
    void setMaximumRepairCost(int p0);
    default org.bukkit.inventory.ItemStack getFirstItem() { throw new UnsupportedOperationException("stub"); }
    default void setFirstItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.inventory.ItemStack getSecondItem() { throw new UnsupportedOperationException("stub"); }
    default void setSecondItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.inventory.ItemStack getResult() { throw new UnsupportedOperationException("stub"); }
    default void setResult(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
}
