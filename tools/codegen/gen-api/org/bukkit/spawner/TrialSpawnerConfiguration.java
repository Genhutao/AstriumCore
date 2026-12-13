package org.bukkit.spawner;

public interface TrialSpawnerConfiguration extends org.bukkit.spawner.BaseSpawner {
    float getBaseSpawnsBeforeCooldown();
    void setBaseSpawnsBeforeCooldown(float p0);
    float getBaseSimultaneousEntities();
    void setBaseSimultaneousEntities(float p0);
    float getAdditionalSpawnsBeforeCooldown();
    void setAdditionalSpawnsBeforeCooldown(float p0);
    float getAdditionalSimultaneousEntities();
    void setAdditionalSimultaneousEntities(float p0);
    java.util.Map<org.bukkit.loot.LootTable, java.lang.Integer> getPossibleRewards();
    void addPossibleReward(org.bukkit.loot.LootTable p0, int p1);
    void removePossibleReward(org.bukkit.loot.LootTable p0);
    void setPossibleRewards(java.util.Map<org.bukkit.loot.LootTable, java.lang.Integer> p0);
}
