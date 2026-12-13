package org.bukkit.block.data.type;

public interface Stairs extends org.bukkit.block.data.Bisected, org.bukkit.block.data.Directional, org.bukkit.block.data.Waterlogged {
    org.bukkit.block.data.type.Stairs.Shape getShape();
    void setShape(org.bukkit.block.data.type.Stairs.Shape p0);
    enum Shape {
        STRAIGHT, INNER_LEFT, INNER_RIGHT, OUTER_LEFT, OUTER_RIGHT;
    }
}
