package org.bukkit.entity;

public interface ItemFrame extends org.bukkit.entity.Hanging {
    org.bukkit.inventory.ItemStack getItem();
    void setItem(org.bukkit.inventory.ItemStack p0);
    void setItem(org.bukkit.inventory.ItemStack p0, boolean p1);
    float getItemDropChance();
    void setItemDropChance(float p0);
    org.bukkit.Rotation getRotation();
    void setRotation(org.bukkit.Rotation p0) throws java.lang.IllegalArgumentException;
    boolean isVisible();
    void setVisible(boolean p0);
    boolean isFixed();
    void setFixed(boolean p0);
}
