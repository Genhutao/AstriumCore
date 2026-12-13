package org.bukkit.block.data;

public interface SideChaining extends org.bukkit.block.data.BlockData {
    org.bukkit.block.data.SideChaining.ChainPart getSideChain();
    void setSideChain(org.bukkit.block.data.SideChaining.ChainPart p0);
    enum ChainPart {
        UNCONNECTED, RIGHT, CENTER, LEFT;
    }
}
