package org.bukkit.entity;

public interface BlockDisplay extends org.bukkit.entity.Display {
    org.bukkit.block.data.BlockData getBlock();
    void setBlock(org.bukkit.block.data.BlockData p0);
}
