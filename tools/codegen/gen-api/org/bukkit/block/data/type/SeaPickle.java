package org.bukkit.block.data.type;

public interface SeaPickle extends org.bukkit.block.data.Waterlogged {
    int getPickles();
    void setPickles(int p0);
    int getMinimumPickles();
    int getMaximumPickles();
}
