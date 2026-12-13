package org.bukkit.block;

public interface Bed extends org.bukkit.block.TileState, org.bukkit.material.Colorable {
    org.bukkit.DyeColor getColor();
    void setColor(org.bukkit.DyeColor p0);
}
