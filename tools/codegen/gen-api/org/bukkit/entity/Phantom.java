package org.bukkit.entity;

public interface Phantom extends org.bukkit.entity.Flying, org.bukkit.entity.Enemy {
    int getSize();
    void setSize(int p0);
    java.util.UUID getSpawningEntity();
    boolean shouldBurnInDay();
    void setShouldBurnInDay(boolean p0);
    org.bukkit.Location getAnchorLocation();
    void setAnchorLocation(org.bukkit.Location p0);
}
