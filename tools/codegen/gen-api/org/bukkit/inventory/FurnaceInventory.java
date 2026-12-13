package org.bukkit.inventory;

public interface FurnaceInventory extends org.bukkit.inventory.Inventory {
    org.bukkit.inventory.ItemStack getResult();
    org.bukkit.inventory.ItemStack getFuel();
    org.bukkit.inventory.ItemStack getSmelting();
    void setFuel(org.bukkit.inventory.ItemStack p0);
    void setResult(org.bukkit.inventory.ItemStack p0);
    void setSmelting(org.bukkit.inventory.ItemStack p0);
    boolean isFuel(org.bukkit.inventory.ItemStack p0);
    boolean canSmelt(org.bukkit.inventory.ItemStack p0);
    org.bukkit.block.Furnace getHolder();
}
