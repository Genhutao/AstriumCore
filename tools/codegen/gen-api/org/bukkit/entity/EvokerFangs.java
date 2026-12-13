package org.bukkit.entity;

public interface EvokerFangs extends org.bukkit.entity.Entity {
    org.bukkit.entity.LivingEntity getOwner();
    void setOwner(org.bukkit.entity.LivingEntity p0);
    int getAttackDelay();
    void setAttackDelay(int p0);
}
