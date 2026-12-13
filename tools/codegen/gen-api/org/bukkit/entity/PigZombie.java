package org.bukkit.entity;

public interface PigZombie extends org.bukkit.entity.Zombie {
    int getAnger();
    void setAnger(int p0);
    void setAngry(boolean p0);
    boolean isAngry();
    boolean isConverting();
    int getConversionTime();
    void setConversionTime(int p0);
}
