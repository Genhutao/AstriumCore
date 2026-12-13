package org.bukkit.block;

public interface Dispenser extends org.bukkit.block.Container, org.bukkit.Nameable, com.destroystokyo.paper.loottable.LootableBlockInventory {
    org.bukkit.projectiles.BlockProjectileSource getBlockProjectileSource();
    boolean dispense();
}
