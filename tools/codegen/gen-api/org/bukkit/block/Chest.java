package org.bukkit.block;

public interface Chest extends org.bukkit.block.Container, com.destroystokyo.paper.loottable.LootableBlockInventory, org.bukkit.block.Lidded {
    org.bukkit.inventory.Inventory getBlockInventory();
    boolean isBlocked();
}
