package org.bukkit.loot;

public interface LootTable extends org.bukkit.Keyed {
    java.util.Collection<org.bukkit.inventory.ItemStack> populateLoot(java.util.Random p0, org.bukkit.loot.LootContext p1);
    void fillInventory(org.bukkit.inventory.Inventory p0, java.util.Random p1, org.bukkit.loot.LootContext p2);
}
