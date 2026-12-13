package org.bukkit.entity;

public interface Piglin extends org.bukkit.entity.PiglinAbstract, org.bukkit.inventory.InventoryHolder, com.destroystokyo.paper.entity.RangedEntity {
    boolean isAbleToHunt();
    void setIsAbleToHunt(boolean p0);
    boolean addBarterMaterial(org.bukkit.Material p0);
    boolean removeBarterMaterial(org.bukkit.Material p0);
    boolean addMaterialOfInterest(org.bukkit.Material p0);
    boolean removeMaterialOfInterest(org.bukkit.Material p0);
    java.util.Set<org.bukkit.Material> getInterestList();
    java.util.Set<org.bukkit.Material> getBarterList();
    void setChargingCrossbow(boolean p0);
    boolean isChargingCrossbow();
    void setDancing(boolean p0);
    void setDancing(long p0);
    boolean isDancing();
}
