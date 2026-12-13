package org.bukkit.entity;

public interface Dolphin extends org.bukkit.entity.Ageable, org.bukkit.entity.WaterMob {
    int getMoistness();
    void setMoistness(int p0);
    void setHasFish(boolean p0);
    boolean hasFish();
    org.bukkit.Location getTreasureLocation();
    void setTreasureLocation(org.bukkit.Location p0);
}
