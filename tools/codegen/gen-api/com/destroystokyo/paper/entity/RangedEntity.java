package com.destroystokyo.paper.entity;

public interface RangedEntity extends org.bukkit.entity.Mob {
    void rangedAttack(org.bukkit.entity.LivingEntity p0, float p1);
    void setChargingAttack(boolean p0);
    default boolean isChargingAttack() { throw new UnsupportedOperationException("stub"); }
}
