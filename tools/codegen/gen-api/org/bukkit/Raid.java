package org.bukkit;

public interface Raid extends org.bukkit.persistence.PersistentDataHolder {
    boolean isStarted();
    long getActiveTicks();
    int getBadOmenLevel();
    void setBadOmenLevel(int p0);
    org.bukkit.Location getLocation();
    org.bukkit.Raid.RaidStatus getStatus();
    int getSpawnedGroups();
    int getTotalGroups();
    int getTotalWaves();
    void setTotalWaves(int p0);
    float getTotalHealth();
    java.util.Set<java.util.UUID> getHeroes();
    java.util.List<org.bukkit.entity.Raider> getRaiders();
    int getId();
    org.bukkit.boss.BossBar getBossBar();
    enum RaidStatus {
        ONGOING, VICTORY, LOSS, STOPPED;
    }
}
