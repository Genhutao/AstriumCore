package org.bukkit.entity;

public interface Firework extends org.bukkit.entity.Projectile {
    org.bukkit.inventory.meta.FireworkMeta getFireworkMeta();
    void setFireworkMeta(org.bukkit.inventory.meta.FireworkMeta p0);
    boolean setAttachedTo(org.bukkit.entity.LivingEntity p0);
    org.bukkit.entity.LivingEntity getAttachedTo();
    boolean setLife(int p0);
    int getLife();
    boolean setMaxLife(int p0);
    int getMaxLife();
    void detonate();
    boolean isDetonated();
    boolean isShotAtAngle();
    void setShotAtAngle(boolean p0);
    java.util.UUID getSpawningEntity();
    default org.bukkit.entity.LivingEntity getBoostedEntity() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.inventory.ItemStack getItem();
    void setItem(org.bukkit.inventory.ItemStack p0);
    int getTicksFlown();
    void setTicksFlown(int p0);
    int getTicksToDetonate();
    void setTicksToDetonate(int p0);
}
