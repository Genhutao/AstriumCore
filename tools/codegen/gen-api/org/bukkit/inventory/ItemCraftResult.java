package org.bukkit.inventory;

public interface ItemCraftResult {
    org.bukkit.inventory.ItemStack getResult();
    org.bukkit.inventory.ItemStack[] getResultingMatrix();
    java.util.List<org.bukkit.inventory.ItemStack> getOverflowItems();
}
