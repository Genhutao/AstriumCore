package org.bukkit.inventory;

public interface PlayerInventory extends org.bukkit.inventory.Inventory {
    org.bukkit.inventory.ItemStack[] getArmorContents();
    org.bukkit.inventory.ItemStack[] getExtraContents();
    org.bukkit.inventory.ItemStack getHelmet();
    org.bukkit.inventory.ItemStack getChestplate();
    org.bukkit.inventory.ItemStack getLeggings();
    org.bukkit.inventory.ItemStack getBoots();
    void setItem(int p0, org.bukkit.inventory.ItemStack p1);
    void setItem(org.bukkit.inventory.EquipmentSlot p0, org.bukkit.inventory.ItemStack p1);
    org.bukkit.inventory.ItemStack getItem(org.bukkit.inventory.EquipmentSlot p0);
    void setArmorContents(org.bukkit.inventory.ItemStack[] p0);
    void setExtraContents(org.bukkit.inventory.ItemStack[] p0);
    void setHelmet(org.bukkit.inventory.ItemStack p0);
    void setChestplate(org.bukkit.inventory.ItemStack p0);
    void setLeggings(org.bukkit.inventory.ItemStack p0);
    void setBoots(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack getItemInMainHand();
    void setItemInMainHand(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack getItemInOffHand();
    void setItemInOffHand(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack getItemInHand();
    void setItemInHand(org.bukkit.inventory.ItemStack p0);
    int getHeldItemSlot();
    void setHeldItemSlot(int p0);
    org.bukkit.entity.HumanEntity getHolder();
}
