package org.bukkit.util;

public interface VoxelShape {
    java.util.Collection<org.bukkit.util.BoundingBox> getBoundingBoxes();
    boolean overlaps(org.bukkit.util.BoundingBox p0);
}
