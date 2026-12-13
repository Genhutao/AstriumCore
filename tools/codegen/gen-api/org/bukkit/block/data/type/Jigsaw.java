package org.bukkit.block.data.type;

public interface Jigsaw extends org.bukkit.block.data.BlockData {
    org.bukkit.block.Orientation getOrientation();
    void setOrientation(org.bukkit.block.Orientation p0);
    enum Orientation {
        DOWN_EAST, DOWN_NORTH, DOWN_SOUTH, DOWN_WEST, UP_EAST, UP_NORTH, UP_SOUTH, UP_WEST, WEST_UP, EAST_UP, NORTH_UP, SOUTH_UP;
    }
}
