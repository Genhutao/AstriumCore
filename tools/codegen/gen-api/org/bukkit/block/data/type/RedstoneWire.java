package org.bukkit.block.data.type;

public interface RedstoneWire extends org.bukkit.block.data.AnaloguePowerable {
    org.bukkit.block.data.type.RedstoneWire.Connection getFace(org.bukkit.block.BlockFace p0);
    void setFace(org.bukkit.block.BlockFace p0, org.bukkit.block.data.type.RedstoneWire.Connection p1);
    java.util.Set<org.bukkit.block.BlockFace> getAllowedFaces();
    enum Connection {
        UP, SIDE, NONE;
    }
}
