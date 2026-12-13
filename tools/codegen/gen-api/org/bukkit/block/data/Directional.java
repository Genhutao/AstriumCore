package org.bukkit.block.data;

public interface Directional extends org.bukkit.block.data.BlockData {
    org.bukkit.block.BlockFace getFacing();
    void setFacing(org.bukkit.block.BlockFace p0);
    java.util.Set<org.bukkit.block.BlockFace> getFaces();
}
