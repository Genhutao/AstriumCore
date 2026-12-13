package org.bukkit.entity;

public interface Explosive extends org.bukkit.entity.Entity {
    void setYield(float p0);
    float getYield();
    void setIsIncendiary(boolean p0);
    boolean isIncendiary();
}
