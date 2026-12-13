package org.bukkit.inventory;

public interface JukeboxInventory extends org.bukkit.inventory.Inventory {
    void setRecord(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack getRecord();
    org.bukkit.block.Jukebox getHolder();
}
