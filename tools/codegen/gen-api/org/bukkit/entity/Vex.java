package org.bukkit.entity;

public interface Vex extends org.bukkit.entity.Monster {
    boolean isCharging();
    void setCharging(boolean p0);
    org.bukkit.Location getBound();
    void setBound(org.bukkit.Location p0);
    int getLifeTicks();
    void setLifeTicks(int p0);
    boolean hasLimitedLife();
    org.bukkit.entity.Mob getSummoner();
    void setSummoner(org.bukkit.entity.Mob p0);
    boolean hasLimitedLifetime();
    void setLimitedLifetime(boolean p0);
    int getLimitedLifetimeTicks();
    void setLimitedLifetimeTicks(int p0);
}
