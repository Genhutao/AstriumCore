package org.bukkit.entity;

public interface EntitySnapshot {
    org.bukkit.entity.Entity createEntity(org.bukkit.World p0);
    org.bukkit.entity.Entity createEntity(org.bukkit.Location p0);
    org.bukkit.entity.EntityType getEntityType();
    java.lang.String getAsString();
}
