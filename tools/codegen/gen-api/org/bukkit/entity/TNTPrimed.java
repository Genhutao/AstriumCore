package org.bukkit.entity;

public interface TNTPrimed extends org.bukkit.entity.Explosive {
    void setFuseTicks(int p0);
    int getFuseTicks();
    org.bukkit.entity.Entity getSource();
    void setSource(org.bukkit.entity.Entity p0);
    default org.bukkit.Location getSourceLoc() { throw new UnsupportedOperationException("stub"); }
    void setBlockData(org.bukkit.block.data.BlockData p0);
    org.bukkit.block.data.BlockData getBlockData();
}
