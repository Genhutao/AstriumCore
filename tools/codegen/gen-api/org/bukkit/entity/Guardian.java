package org.bukkit.entity;

public interface Guardian extends org.bukkit.entity.Monster {
    boolean setLaser(boolean p0);
    boolean hasLaser();
    int getLaserDuration();
    void setLaserTicks(int p0);
    int getLaserTicks();
    boolean isElder();
    void setElder(boolean p0);
    boolean isMoving();
}
