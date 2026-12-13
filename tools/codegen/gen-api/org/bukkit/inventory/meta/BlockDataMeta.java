package org.bukkit.inventory.meta;

public interface BlockDataMeta extends org.bukkit.inventory.meta.ItemMeta {
    boolean hasBlockData();
    org.bukkit.block.data.BlockData getBlockData(org.bukkit.Material p0);
    void setBlockData(org.bukkit.block.data.BlockData p0);
}
