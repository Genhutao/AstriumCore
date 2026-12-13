package org.bukkit.entity;

public interface EnderSignal extends org.bukkit.entity.Entity {
    org.bukkit.Location getTargetLocation();
    void setTargetLocation(org.bukkit.Location p0);
    void setTargetLocation(org.bukkit.Location p0, boolean p1);
    boolean getDropItem();
    void setDropItem(boolean p0);
    org.bukkit.inventory.ItemStack getItem();
    void setItem(org.bukkit.inventory.ItemStack p0);
    int getDespawnTimer();
    void setDespawnTimer(int p0);
}
