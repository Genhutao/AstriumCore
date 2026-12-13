package org.bukkit.block.data.type;

public interface Wall extends org.bukkit.block.data.Waterlogged {
    boolean isUp();
    void setUp(boolean p0);
    org.bukkit.block.data.type.Wall.Height getHeight(org.bukkit.block.BlockFace p0);
    void setHeight(org.bukkit.block.BlockFace p0, org.bukkit.block.data.type.Wall.Height p1);
    enum Height {
        NONE, LOW, TALL;
    }
}
