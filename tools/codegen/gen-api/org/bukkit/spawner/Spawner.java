package org.bukkit.spawner;

public interface Spawner extends org.bukkit.spawner.BaseSpawner {
    void setDelay(int p0);
    int getMinSpawnDelay();
    void setMinSpawnDelay(int p0);
    int getMaxSpawnDelay();
    void setMaxSpawnDelay(int p0);
    int getSpawnCount();
    void setSpawnCount(int p0);
    int getMaxNearbyEntities();
    void setMaxNearbyEntities(int p0);
    boolean isActivated();
    void resetTimer();
    void setSpawnedItem(org.bukkit.inventory.ItemStack p0);
}
