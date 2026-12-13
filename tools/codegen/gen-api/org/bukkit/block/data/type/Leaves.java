package org.bukkit.block.data.type;

public interface Leaves extends org.bukkit.block.data.Waterlogged {
    boolean isPersistent();
    void setPersistent(boolean p0);
    int getDistance();
    void setDistance(int p0);
    int getMaximumDistance();
    int getMinimumDistance();
}
