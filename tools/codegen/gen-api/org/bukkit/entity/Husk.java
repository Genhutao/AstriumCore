package org.bukkit.entity;

public interface Husk extends org.bukkit.entity.Zombie {
    boolean isConverting();
    int getConversionTime();
    void setConversionTime(int p0);
}
