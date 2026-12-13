package org.bukkit.entity;

public interface ZombieVillager extends org.bukkit.entity.Zombie {
    void setVillagerProfession(org.bukkit.entity.Villager.Profession p0);
    org.bukkit.entity.Villager.Profession getVillagerProfession();
    org.bukkit.entity.Villager.Type getVillagerType();
    void setVillagerType(org.bukkit.entity.Villager.Type p0);
    boolean isConverting();
    int getConversionTime();
    void setConversionTime(int p0);
    org.bukkit.OfflinePlayer getConversionPlayer();
    void setConversionPlayer(org.bukkit.OfflinePlayer p0);
    void setConversionTime(int p0, boolean p1);
}
