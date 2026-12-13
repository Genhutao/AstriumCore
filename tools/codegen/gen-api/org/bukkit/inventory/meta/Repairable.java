package org.bukkit.inventory.meta;

public interface Repairable extends org.bukkit.inventory.meta.ItemMeta {
    boolean hasRepairCost();
    int getRepairCost();
    void setRepairCost(int p0);
    org.bukkit.inventory.meta.Repairable clone();
}
