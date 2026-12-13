package org.bukkit.entity;

public interface OminousItemSpawner extends org.bukkit.entity.Entity {
    org.bukkit.inventory.ItemStack getItem();
    void setItem(org.bukkit.inventory.ItemStack p0);
    long getSpawnItemAfterTicks();
    void setSpawnItemAfterTicks(long p0);
}
