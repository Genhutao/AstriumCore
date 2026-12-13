package org.bukkit.inventory;

public interface EnchantingInventory extends org.bukkit.inventory.Inventory {
    void setItem(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack getItem();
    void setSecondary(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack getSecondary();
}
