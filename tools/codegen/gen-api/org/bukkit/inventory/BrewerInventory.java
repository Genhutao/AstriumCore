package org.bukkit.inventory;

public interface BrewerInventory extends org.bukkit.inventory.Inventory {
    org.bukkit.inventory.ItemStack getIngredient();
    void setIngredient(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack getFuel();
    void setFuel(org.bukkit.inventory.ItemStack p0);
    org.bukkit.block.BrewingStand getHolder();
}
