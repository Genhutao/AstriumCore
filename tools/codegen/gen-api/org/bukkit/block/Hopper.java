package org.bukkit.block;

public interface Hopper extends org.bukkit.block.Container, com.destroystokyo.paper.loottable.LootableBlockInventory {
    void setTransferCooldown(int p0);
    int getTransferCooldown();
}
