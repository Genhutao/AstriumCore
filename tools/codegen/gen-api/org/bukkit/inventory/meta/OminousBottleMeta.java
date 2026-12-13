package org.bukkit.inventory.meta;

public interface OminousBottleMeta extends org.bukkit.inventory.meta.ItemMeta {
    boolean hasAmplifier();
    int getAmplifier();
    void setAmplifier(int p0);
    org.bukkit.inventory.meta.OminousBottleMeta clone();
}
