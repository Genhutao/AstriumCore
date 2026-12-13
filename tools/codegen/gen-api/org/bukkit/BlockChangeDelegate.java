package org.bukkit;

public interface BlockChangeDelegate {
    boolean setBlockData(int p0, int p1, int p2, org.bukkit.block.data.BlockData p3);
    org.bukkit.block.data.BlockData getBlockData(int p0, int p1, int p2);
    int getHeight();
    boolean isEmpty(int p0, int p1, int p2);
}
