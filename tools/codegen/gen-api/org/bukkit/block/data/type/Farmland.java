package org.bukkit.block.data.type;

public interface Farmland extends org.bukkit.block.data.BlockData {
    int getMoisture();
    void setMoisture(int p0);
    int getMaximumMoisture();
}
