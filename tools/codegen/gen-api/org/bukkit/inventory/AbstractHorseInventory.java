package org.bukkit.inventory;

public interface AbstractHorseInventory extends org.bukkit.inventory.SaddledMountInventory {
    org.bukkit.inventory.ItemStack getSaddle();
    void setSaddle(org.bukkit.inventory.ItemStack p0);
}
