package org.bukkit.entity;

public interface Bogged extends org.bukkit.entity.AbstractSkeleton, org.bukkit.entity.Shearable, io.papermc.paper.entity.Shearable {
    boolean isSheared();
    void setSheared(boolean p0);
}
