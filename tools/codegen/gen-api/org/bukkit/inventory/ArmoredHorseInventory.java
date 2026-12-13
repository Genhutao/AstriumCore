package org.bukkit.inventory;

public interface ArmoredHorseInventory extends org.bukkit.inventory.AbstractHorseInventory, org.bukkit.inventory.ArmoredSaddledMountInventory {
    org.bukkit.inventory.ItemStack getArmor();
    void setArmor(org.bukkit.inventory.ItemStack p0);
}
