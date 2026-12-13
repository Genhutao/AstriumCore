package org.bukkit.block.data.type;

public interface RespawnAnchor extends org.bukkit.block.data.BlockData {
    int getCharges();
    void setCharges(int p0);
    int getMaximumCharges();
}
