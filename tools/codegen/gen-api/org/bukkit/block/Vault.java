package org.bukkit.block;

public interface Vault extends org.bukkit.block.TileState {
    double getActivationRange();
    void setActivationRange(double p0);
    double getDeactivationRange();
    void setDeactivationRange(double p0);
    org.bukkit.inventory.ItemStack getKeyItem();
    void setKeyItem(org.bukkit.inventory.ItemStack p0);
    org.bukkit.loot.LootTable getLootTable();
    void setLootTable(org.bukkit.loot.LootTable p0);
    org.bukkit.loot.LootTable getDisplayedLootTable();
    void setDisplayedLootTable(org.bukkit.loot.LootTable p0);
    long getNextStateUpdateTime();
    void setNextStateUpdateTime(long p0);
    java.util.Collection<java.util.UUID> getRewardedPlayers();
    boolean addRewardedPlayer(java.util.UUID p0);
    boolean removeRewardedPlayer(java.util.UUID p0);
    boolean hasRewardedPlayer(java.util.UUID p0);
    java.util.Set<java.util.UUID> getConnectedPlayers();
    boolean hasConnectedPlayer(java.util.UUID p0);
    org.bukkit.inventory.ItemStack getDisplayedItem();
    void setDisplayedItem(org.bukkit.inventory.ItemStack p0);
}
