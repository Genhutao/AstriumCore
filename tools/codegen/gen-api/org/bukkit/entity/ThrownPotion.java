package org.bukkit.entity;

public interface ThrownPotion extends org.bukkit.entity.ThrowableProjectile {
    java.util.Collection<org.bukkit.potion.PotionEffect> getEffects();
    org.bukkit.inventory.ItemStack getItem();
    void setItem(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.meta.PotionMeta getPotionMeta();
    void setPotionMeta(org.bukkit.inventory.meta.PotionMeta p0);
    void splash();
}
