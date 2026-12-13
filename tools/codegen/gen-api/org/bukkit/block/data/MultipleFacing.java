package org.bukkit.block.data;

public interface MultipleFacing extends org.bukkit.block.data.BlockData {
    boolean hasFace(org.bukkit.block.BlockFace p0);
    void setFace(org.bukkit.block.BlockFace p0, boolean p1);
    java.util.Set<org.bukkit.block.BlockFace> getFaces();
    java.util.Set<org.bukkit.block.BlockFace> getAllowedFaces();
}
