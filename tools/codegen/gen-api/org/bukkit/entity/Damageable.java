package org.bukkit.entity;

public interface Damageable extends org.bukkit.entity.Entity {
    void damage(double p0);
    void damage(double p0, org.bukkit.entity.Entity p1);
    void damage(double p0, org.bukkit.damage.DamageSource p1);
    double getHealth();
    void setHealth(double p0);
    default void heal(double p0) { throw new UnsupportedOperationException("stub"); }
    void heal(double p0, org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason p1);
    double getAbsorptionAmount();
    void setAbsorptionAmount(double p0);
    double getMaxHealth();
    void setMaxHealth(double p0);
    void resetMaxHealth();
}
