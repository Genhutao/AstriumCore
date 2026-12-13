package org.bukkit.block.data.type;

public interface DriedGhast extends org.bukkit.block.data.Directional, org.bukkit.block.data.Waterlogged {
    int getHydration();
    void setHydration(int p0);
    int getMaximumHydration();
}
