package org.bukkit.entity;

public interface Shulker extends org.bukkit.entity.Golem, org.bukkit.material.Colorable, org.bukkit.entity.Enemy {
    float getPeek();
    void setPeek(float p0);
    org.bukkit.block.BlockFace getAttachedFace();
    void setAttachedFace(org.bukkit.block.BlockFace p0);
}
