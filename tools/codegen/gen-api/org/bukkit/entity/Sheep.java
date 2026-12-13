package org.bukkit.entity;

public interface Sheep extends org.bukkit.entity.Animals, org.bukkit.material.Colorable, org.bukkit.entity.Shearable, io.papermc.paper.entity.Shearable {
    boolean isSheared();
    void setSheared(boolean p0);
}
