package io.papermc.paper.block;

public interface MovingPiston extends org.bukkit.block.TileState {
    org.bukkit.block.data.BlockData getMovingBlock();
    org.bukkit.block.BlockFace getDirection();
    boolean isExtending();
    boolean isPistonHead();
}
