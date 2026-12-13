package org.bukkit.spawner;

public interface BaseSpawner {
    org.bukkit.entity.EntityType getSpawnedType();
    void setSpawnedType(org.bukkit.entity.EntityType p0);
    int getDelay();
    void setDelay(int p0);
    int getRequiredPlayerRange();
    void setRequiredPlayerRange(int p0);
    int getSpawnRange();
    void setSpawnRange(int p0);
    org.bukkit.entity.EntitySnapshot getSpawnedEntity();
    void setSpawnedEntity(org.bukkit.entity.EntitySnapshot p0);
    void setSpawnedEntity(org.bukkit.block.spawner.SpawnerEntry p0);
    void addPotentialSpawn(org.bukkit.entity.EntitySnapshot p0, int p1, org.bukkit.block.spawner.SpawnRule p2);
    void addPotentialSpawn(org.bukkit.block.spawner.SpawnerEntry p0);
    void setPotentialSpawns(java.util.Collection<org.bukkit.block.spawner.SpawnerEntry> p0);
    java.util.List<org.bukkit.block.spawner.SpawnerEntry> getPotentialSpawns();
}
