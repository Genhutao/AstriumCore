package org.bukkit.entity;

public interface Witch extends org.bukkit.entity.Raider, com.destroystokyo.paper.entity.RangedEntity {
    boolean isDrinkingPotion();
    int getPotionUseTimeLeft();
    void setPotionUseTimeLeft(int p0);
    org.bukkit.inventory.ItemStack getDrinkingPotion();
    void setDrinkingPotion(org.bukkit.inventory.ItemStack p0);
}
