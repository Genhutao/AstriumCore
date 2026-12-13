package org.bukkit.inventory.meta;

public interface CompassMeta extends org.bukkit.inventory.meta.ItemMeta {
    boolean hasLodestone();
    org.bukkit.Location getLodestone();
    void setLodestone(org.bukkit.Location p0);
    boolean isLodestoneTracked();
    void setLodestoneTracked(boolean p0);
    boolean isLodestoneCompass();
    void clearLodestone();
    org.bukkit.inventory.meta.CompassMeta clone();
}
