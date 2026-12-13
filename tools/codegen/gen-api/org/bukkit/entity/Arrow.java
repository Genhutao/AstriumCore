package org.bukkit.entity;

public interface Arrow extends org.bukkit.entity.AbstractArrow {
    void setBasePotionData(org.bukkit.potion.PotionData p0);
    org.bukkit.potion.PotionData getBasePotionData();
    void setBasePotionType(org.bukkit.potion.PotionType p0);
    org.bukkit.potion.PotionType getBasePotionType();
    org.bukkit.Color getColor();
    void setColor(org.bukkit.Color p0);
    boolean hasCustomEffects();
    java.util.List<org.bukkit.potion.PotionEffect> getCustomEffects();
    boolean addCustomEffect(org.bukkit.potion.PotionEffect p0, boolean p1);
    boolean removeCustomEffect(org.bukkit.potion.PotionEffectType p0);
    boolean hasCustomEffect(org.bukkit.potion.PotionEffectType p0);
    void clearCustomEffects();
}
