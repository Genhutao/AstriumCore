package org.bukkit.block.data;

public interface Powerable extends org.bukkit.block.data.BlockData {
    boolean isPowered();
    void setPowered(boolean p0);
}
