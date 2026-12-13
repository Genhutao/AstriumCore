package org.bukkit.block.data;

public interface Orientable extends org.bukkit.block.data.BlockData {
    org.bukkit.Axis getAxis();
    void setAxis(org.bukkit.Axis p0);
    java.util.Set<org.bukkit.Axis> getAxes();
}
