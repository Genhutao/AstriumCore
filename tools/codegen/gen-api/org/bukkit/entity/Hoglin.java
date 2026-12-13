package org.bukkit.entity;

public interface Hoglin extends org.bukkit.entity.Animals, org.bukkit.entity.Enemy {
    boolean isImmuneToZombification();
    void setImmuneToZombification(boolean p0);
    boolean isAbleToBeHunted();
    void setIsAbleToBeHunted(boolean p0);
    int getConversionTime();
    void setConversionTime(int p0);
    boolean isConverting();
}
