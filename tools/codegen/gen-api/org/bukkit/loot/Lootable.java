package org.bukkit.loot;

public interface Lootable {
    void setLootTable(org.bukkit.loot.LootTable p0);
    org.bukkit.loot.LootTable getLootTable();
    void setLootTable(org.bukkit.loot.LootTable p0, long p1);
    default boolean hasLootTable() { throw new UnsupportedOperationException("stub"); }
    default void clearLootTable() { throw new UnsupportedOperationException("stub"); }
    void setSeed(long p0);
    long getSeed();
}
