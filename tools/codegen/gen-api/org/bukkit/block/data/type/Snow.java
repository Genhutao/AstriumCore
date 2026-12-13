package org.bukkit.block.data.type;

public interface Snow extends org.bukkit.block.data.BlockData {
    int getLayers();
    void setLayers(int p0);
    int getMinimumLayers();
    int getMaximumLayers();
}
