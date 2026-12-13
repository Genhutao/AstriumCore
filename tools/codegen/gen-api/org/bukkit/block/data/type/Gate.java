package org.bukkit.block.data.type;

public interface Gate extends org.bukkit.block.data.Directional, org.bukkit.block.data.Openable, org.bukkit.block.data.Powerable {
    boolean isInWall();
    void setInWall(boolean p0);
}
