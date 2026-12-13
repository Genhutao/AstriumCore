package io.papermc.paper.entity;

public interface Bucketable extends org.bukkit.entity.Entity {
    boolean isFromBucket();
    void setFromBucket(boolean p0);
    org.bukkit.inventory.ItemStack getBaseBucketItem();
    org.bukkit.Sound getPickupSound();
}
