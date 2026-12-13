package org.bukkit.block.data;

public interface Rotatable extends org.bukkit.block.data.BlockData {
    org.bukkit.block.BlockFace getRotation();
    void setRotation(org.bukkit.block.BlockFace p0);
}
