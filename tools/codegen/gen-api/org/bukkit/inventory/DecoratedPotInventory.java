package org.bukkit.inventory;

public interface DecoratedPotInventory extends org.bukkit.inventory.Inventory {
    void setItem(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack getItem();
    org.bukkit.block.DecoratedPot getHolder();
}
