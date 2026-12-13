package org.bukkit.block.data.type;

public interface Sapling extends org.bukkit.block.data.BlockData {
    int getStage();
    void setStage(int p0);
    int getMaximumStage();
}
