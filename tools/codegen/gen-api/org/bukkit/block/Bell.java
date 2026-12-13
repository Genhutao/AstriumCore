package org.bukkit.block;

public interface Bell extends org.bukkit.block.TileState {
    boolean ring(org.bukkit.entity.Entity p0, org.bukkit.block.BlockFace p1);
    default boolean ring(org.bukkit.entity.Entity p0) { throw new UnsupportedOperationException("stub"); }
    default boolean ring(org.bukkit.block.BlockFace p0) { throw new UnsupportedOperationException("stub"); }
    default boolean ring() { throw new UnsupportedOperationException("stub"); }
    boolean isShaking();
    int getShakingTicks();
    boolean isResonating();
    int getResonatingTicks();
}
