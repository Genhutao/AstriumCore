package org.bukkit.entity;

public interface Trident extends org.bukkit.entity.AbstractArrow, org.bukkit.entity.ThrowableProjectile {
    boolean hasGlint();
    void setGlint(boolean p0);
    int getLoyaltyLevel();
    void setLoyaltyLevel(int p0);
    boolean hasDealtDamage();
    void setHasDealtDamage(boolean p0);
    void setDamage(double p0);
    double getDamage();
}
