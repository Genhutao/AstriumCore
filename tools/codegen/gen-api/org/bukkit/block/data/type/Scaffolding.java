package org.bukkit.block.data.type;

public interface Scaffolding extends org.bukkit.block.data.Waterlogged {
    boolean isBottom();
    void setBottom(boolean p0);
    int getDistance();
    void setDistance(int p0);
    int getMaximumDistance();
}
