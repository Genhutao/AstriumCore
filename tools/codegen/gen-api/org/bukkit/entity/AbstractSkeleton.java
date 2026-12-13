package org.bukkit.entity;

public interface AbstractSkeleton extends org.bukkit.entity.Monster, com.destroystokyo.paper.entity.RangedEntity {
    org.bukkit.entity.Skeleton.SkeletonType getSkeletonType();
    void setSkeletonType(org.bukkit.entity.Skeleton.SkeletonType p0);
    boolean shouldBurnInDay();
    void setShouldBurnInDay(boolean p0);
}
