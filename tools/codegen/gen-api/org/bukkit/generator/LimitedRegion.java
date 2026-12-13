package org.bukkit.generator;

public interface LimitedRegion extends org.bukkit.RegionAccessor {
    int getBuffer();
    boolean isInRegion(org.bukkit.Location p0);
    boolean isInRegion(int p0, int p1, int p2);
    java.util.List<org.bukkit.block.BlockState> getTileEntities();
    default void setBlockData(org.bukkit.util.Vector p0, org.bukkit.block.data.BlockData p1) { throw new UnsupportedOperationException("stub"); }
    void setBlockState(int p0, int p1, int p2, org.bukkit.block.BlockState p3);
    default void setBlockState(org.bukkit.util.Vector p0, org.bukkit.block.BlockState p1) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.block.BlockState getBlockState(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    void scheduleBlockUpdate(int p0, int p1, int p2);
    default void scheduleBlockUpdate(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    void scheduleFluidUpdate(int p0, int p1, int p2);
    default void scheduleFluidUpdate(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.World getWorld();
    default org.bukkit.block.data.BlockData getBlockData(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    int getCenterChunkX();
    default int getCenterBlockX() { throw new UnsupportedOperationException("stub"); }
    int getCenterChunkZ();
    default int getCenterBlockZ() { throw new UnsupportedOperationException("stub"); }
}
