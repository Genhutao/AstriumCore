package org.bukkit.block.data;

public interface Levelled extends org.bukkit.block.data.BlockData {
    int getLevel();
    void setLevel(int p0);
    int getMaximumLevel();
    int getMinimumLevel();
}
