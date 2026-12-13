package org.bukkit.inventory.meta;

public interface PotionMeta extends org.bukkit.inventory.meta.ItemMeta {
    void setBasePotionData(org.bukkit.potion.PotionData p0);
    org.bukkit.potion.PotionData getBasePotionData();
    void setBasePotionType(org.bukkit.potion.PotionType p0);
    org.bukkit.potion.PotionType getBasePotionType();
    boolean hasBasePotionType();
    boolean hasCustomEffects();
    java.util.List<org.bukkit.potion.PotionEffect> getCustomEffects();
    java.util.List<org.bukkit.potion.PotionEffect> getAllEffects();
    boolean addCustomEffect(org.bukkit.potion.PotionEffect p0, boolean p1);
    boolean removeCustomEffect(org.bukkit.potion.PotionEffectType p0);
    boolean hasCustomEffect(org.bukkit.potion.PotionEffectType p0);
    boolean setMainEffect(org.bukkit.potion.PotionEffectType p0);
    boolean clearCustomEffects();
    boolean hasColor();
    org.bukkit.Color getColor();
    void setColor(org.bukkit.Color p0);
    org.bukkit.Color computeEffectiveColor();
    default boolean hasCustomName() { throw new UnsupportedOperationException("stub"); }
    default java.lang.String getCustomName() { throw new UnsupportedOperationException("stub"); }
    default void setCustomName(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    boolean hasCustomPotionName();
    java.lang.String getCustomPotionName();
    void setCustomPotionName(java.lang.String p0);
    org.bukkit.inventory.meta.PotionMeta clone();
}
