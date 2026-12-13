package org.bukkit.block;

public interface SculkShrieker extends org.bukkit.block.TileState {
    int getWarningLevel();
    void setWarningLevel(int p0);
    void tryShriek(org.bukkit.entity.Player p0);
}
