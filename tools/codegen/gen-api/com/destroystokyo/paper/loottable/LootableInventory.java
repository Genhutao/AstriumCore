package com.destroystokyo.paper.loottable;

public interface LootableInventory extends org.bukkit.loot.Lootable {
    boolean isRefillEnabled();
    boolean hasBeenFilled();
    default boolean hasPlayerLooted(org.bukkit.entity.Player p0) { throw new UnsupportedOperationException("stub"); }
    boolean canPlayerLoot(java.util.UUID p0);
    boolean hasPlayerLooted(java.util.UUID p0);
    default java.lang.Long getLastLooted(org.bukkit.entity.Player p0) { throw new UnsupportedOperationException("stub"); }
    java.lang.Long getLastLooted(java.util.UUID p0);
    default boolean setHasPlayerLooted(org.bukkit.entity.Player p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    boolean setHasPlayerLooted(java.util.UUID p0, boolean p1);
    boolean hasPendingRefill();
    long getLastFilled();
    long getNextRefill();
    long setNextRefill(long p0);
}
