package org.bukkit.block.data;

public interface Hatchable extends org.bukkit.block.data.BlockData {
    int getHatch();
    void setHatch(int p0);
    int getMaximumHatch();
}
