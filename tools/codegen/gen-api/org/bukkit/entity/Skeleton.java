package org.bukkit.entity;

public interface Skeleton extends org.bukkit.entity.AbstractSkeleton {
    boolean isConverting();
    int getConversionTime();
    void setConversionTime(int p0);
    int inPowderedSnowTime();
    enum SkeletonType {
        NORMAL, WITHER, STRAY, BOGGED, PARCHED;
    }
}
