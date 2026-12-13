package org.bukkit.entity;

public interface ExperienceOrb extends org.bukkit.entity.Entity {
    int getExperience();
    void setExperience(int p0);
    int getCount();
    void setCount(int p0);
    default boolean isFromBottle() { throw new UnsupportedOperationException("stub"); }
    java.util.UUID getTriggerEntityId();
    java.util.UUID getSourceEntityId();
    org.bukkit.entity.ExperienceOrb.SpawnReason getSpawnReason();
    enum SpawnReason {
        PLAYER_DEATH, ENTITY_DEATH, FURNACE, BREED, VILLAGER_TRADE, FISHING, BLOCK_BREAK, CUSTOM, EXP_BOTTLE, GRINDSTONE, UNKNOWN;
    }
}
