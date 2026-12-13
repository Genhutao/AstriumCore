package org.bukkit.block.data;

public interface Brushable extends org.bukkit.block.data.BlockData {
    int getDusted();
    void setDusted(int p0);
    int getMaximumDusted();
}
