package org.bukkit.entity;

public interface Mob extends org.bukkit.entity.LivingEntity, org.bukkit.loot.Lootable, io.papermc.paper.entity.Leashable {
    boolean shouldDespawnInPeaceful();
    void setDespawnInPeacefulOverride(net.kyori.adventure.util.TriState p0);
    net.kyori.adventure.util.TriState getDespawnInPeacefulOverride();
    org.bukkit.inventory.EntityEquipment getEquipment();
    com.destroystokyo.paper.entity.Pathfinder getPathfinder();
    boolean isInDaylight();
    void lookAt(org.bukkit.Location p0);
    void lookAt(org.bukkit.Location p0, float p1, float p2);
    void lookAt(org.bukkit.entity.Entity p0);
    void lookAt(org.bukkit.entity.Entity p0, float p1, float p2);
    void lookAt(double p0, double p1, double p2);
    void lookAt(double p0, double p1, double p2, float p3, float p4);
    int getHeadRotationSpeed();
    int getMaxHeadPitch();
    void setTarget(org.bukkit.entity.LivingEntity p0);
    org.bukkit.entity.LivingEntity getTarget();
    void setAware(boolean p0);
    boolean isAware();
    org.bukkit.Sound getAmbientSound();
    default void setLootTable(org.bukkit.loot.LootTable p0, long p1) { throw new UnsupportedOperationException("stub"); }
    boolean isAggressive();
    void setAggressive(boolean p0);
    boolean isLeftHanded();
    void setLeftHanded(boolean p0);
    int getPossibleExperienceReward();
}
