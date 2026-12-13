package org.bukkit.entity;

public interface Zombie extends org.bukkit.entity.Monster, org.bukkit.entity.Ageable {
    boolean isBaby();
    void setBaby(boolean p0);
    boolean isVillager();
    void setVillager(boolean p0);
    void setVillagerProfession(org.bukkit.entity.Villager.Profession p0);
    org.bukkit.entity.Villager.Profession getVillagerProfession();
    boolean isConverting();
    int getConversionTime();
    void setConversionTime(int p0);
    boolean canBreakDoors();
    void setCanBreakDoors(boolean p0);
    boolean isDrowning();
    void startDrowning(int p0);
    void stopDrowning();
    void setArmsRaised(boolean p0);
    boolean isArmsRaised();
    boolean shouldBurnInDay();
    void setShouldBurnInDay(boolean p0);
    boolean supportsBreakingDoors();
}
