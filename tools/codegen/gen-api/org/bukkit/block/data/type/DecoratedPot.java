package org.bukkit.block.data.type;

public interface DecoratedPot extends org.bukkit.block.data.Directional, org.bukkit.block.data.Waterlogged {
    boolean isCracked();
    void setCracked(boolean p0);
}
