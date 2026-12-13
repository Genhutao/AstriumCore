package org.bukkit.block.data.type;

public interface BrewingStand extends org.bukkit.block.data.BlockData {
    boolean hasBottle(int p0);
    void setBottle(int p0, boolean p1);
    java.util.Set<java.lang.Integer> getBottles();
    int getMaximumBottles();
}
