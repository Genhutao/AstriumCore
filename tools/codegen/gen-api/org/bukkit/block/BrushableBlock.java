package org.bukkit.block;

public interface BrushableBlock extends org.bukkit.loot.Lootable, org.bukkit.block.TileState {
    org.bukkit.inventory.ItemStack getItem();
    void setItem(org.bukkit.inventory.ItemStack p0);
}
