package org.bukkit.inventory;

public interface CraftingInventory extends org.bukkit.inventory.Inventory {
    org.bukkit.inventory.ItemStack getResult();
    org.bukkit.inventory.ItemStack[] getMatrix();
    void setResult(org.bukkit.inventory.ItemStack p0);
    void setMatrix(org.bukkit.inventory.ItemStack[] p0);
    org.bukkit.inventory.Recipe getRecipe();
}
