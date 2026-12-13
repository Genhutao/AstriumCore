package org.bukkit.entity;

public interface Ghast extends org.bukkit.entity.Flying, org.bukkit.entity.Enemy {
    boolean isCharging();
    void setCharging(boolean p0);
    int getExplosionPower();
    void setExplosionPower(int p0);
}
