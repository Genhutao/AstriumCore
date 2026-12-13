package org.bukkit.block.data.type;

public interface FlowerBed extends org.bukkit.block.data.Directional {
    int getFlowerAmount();
    void setFlowerAmount(int p0);
    int getMinimumFlowerAmount();
    int getMaximumFlowerAmount();
}
