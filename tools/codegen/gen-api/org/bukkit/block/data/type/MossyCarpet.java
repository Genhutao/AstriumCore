package org.bukkit.block.data.type;

public interface MossyCarpet extends org.bukkit.block.data.BlockData {
    boolean isBottom();
    void setBottom(boolean p0);
    org.bukkit.block.data.type.Wall.Height getHeight(org.bukkit.block.BlockFace p0);
    void setHeight(org.bukkit.block.BlockFace p0, org.bukkit.block.data.type.Wall.Height p1);
    enum Height {
        NONE, LOW, TALL;
    }
}
