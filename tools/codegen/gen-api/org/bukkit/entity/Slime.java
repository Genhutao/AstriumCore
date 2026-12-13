package org.bukkit.entity;

public interface Slime extends org.bukkit.entity.Mob, org.bukkit.entity.Enemy {
    int getSize();
    void setSize(int p0);
    boolean canWander();
    void setWander(boolean p0);
}
