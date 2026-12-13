package org.bukkit.entity;

public interface Steerable extends org.bukkit.entity.Animals {
    boolean hasSaddle();
    void setSaddle(boolean p0);
    int getBoostTicks();
    void setBoostTicks(int p0);
    int getCurrentBoostTicks();
    void setCurrentBoostTicks(int p0);
    org.bukkit.Material getSteerMaterial();
}
