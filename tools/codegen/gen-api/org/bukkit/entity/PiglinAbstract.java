package org.bukkit.entity;

public interface PiglinAbstract extends org.bukkit.entity.Monster, org.bukkit.entity.Ageable {
    boolean isImmuneToZombification();
    void setImmuneToZombification(boolean p0);
    int getConversionTime();
    void setConversionTime(int p0);
    boolean isConverting();
    boolean isBaby();
    void setBaby(boolean p0);
}
