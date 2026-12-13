package org.bukkit.entity;

public interface AreaEffectCloud extends org.bukkit.entity.Entity {
    int getDuration();
    void setDuration(int p0);
    int getWaitTime();
    void setWaitTime(int p0);
    int getReapplicationDelay();
    void setReapplicationDelay(int p0);
    int getDurationOnUse();
    void setDurationOnUse(int p0);
    float getRadius();
    void setRadius(float p0);
    float getRadiusOnUse();
    void setRadiusOnUse(float p0);
    float getRadiusPerTick();
    void setRadiusPerTick(float p0);
    org.bukkit.Particle getParticle();
    void setParticle(org.bukkit.Particle p0);
    <T extends java.lang.Object> void setParticle(org.bukkit.Particle p0, T p1);
    void setBasePotionData(org.bukkit.potion.PotionData p0);
    org.bukkit.potion.PotionData getBasePotionData();
    void setBasePotionType(org.bukkit.potion.PotionType p0);
    org.bukkit.potion.PotionType getBasePotionType();
    boolean hasCustomEffects();
    java.util.List<org.bukkit.potion.PotionEffect> getCustomEffects();
    boolean addCustomEffect(org.bukkit.potion.PotionEffect p0, boolean p1);
    boolean removeCustomEffect(org.bukkit.potion.PotionEffectType p0);
    boolean hasCustomEffect(org.bukkit.potion.PotionEffectType p0);
    void clearCustomEffects();
    org.bukkit.Color getColor();
    void setColor(org.bukkit.Color p0);
    org.bukkit.projectiles.ProjectileSource getSource();
    void setSource(org.bukkit.projectiles.ProjectileSource p0);
    java.util.UUID getOwnerUniqueId();
    void setOwnerUniqueId(java.util.UUID p0);
}
