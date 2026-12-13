package org.bukkit.block.data.type;

public interface PointedDripstone extends org.bukkit.block.data.Waterlogged {
    org.bukkit.block.BlockFace getVerticalDirection();
    void setVerticalDirection(org.bukkit.block.BlockFace p0);
    java.util.Set<org.bukkit.block.BlockFace> getVerticalDirections();
    org.bukkit.block.data.type.PointedDripstone.Thickness getThickness();
    void setThickness(org.bukkit.block.data.type.PointedDripstone.Thickness p0);
    enum Thickness {
        TIP_MERGE, TIP, FRUSTUM, MIDDLE, BASE;
    }
}
