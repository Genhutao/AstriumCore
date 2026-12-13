package org.bukkit.entity;

public interface Goat extends org.bukkit.entity.Animals {
    boolean hasLeftHorn();
    void setLeftHorn(boolean p0);
    boolean hasRightHorn();
    void setRightHorn(boolean p0);
    boolean isScreaming();
    void setScreaming(boolean p0);
    void ram(org.bukkit.entity.LivingEntity p0);
}
