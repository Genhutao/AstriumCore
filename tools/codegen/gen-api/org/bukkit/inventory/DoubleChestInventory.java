package org.bukkit.inventory;

public interface DoubleChestInventory extends org.bukkit.inventory.Inventory {
    org.bukkit.inventory.Inventory getLeftSide();
    org.bukkit.inventory.Inventory getRightSide();
    org.bukkit.block.DoubleChest getHolder();
}
