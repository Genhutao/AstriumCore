package org.bukkit.inventory.meta;

public interface SpawnEggMeta extends org.bukkit.inventory.meta.ItemMeta {
    org.bukkit.entity.EntityType getSpawnedType();
    void setSpawnedType(org.bukkit.entity.EntityType p0);
    org.bukkit.entity.EntitySnapshot getSpawnedEntity();
    void setSpawnedEntity(org.bukkit.entity.EntitySnapshot p0);
    org.bukkit.entity.EntityType getCustomSpawnedType();
    void setCustomSpawnedType(org.bukkit.entity.EntityType p0);
    org.bukkit.inventory.meta.SpawnEggMeta clone();
}
