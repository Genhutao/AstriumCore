package io.papermc.paper.math;

import org.bukkit.Axis;
import org.bukkit.block.BlockFace;

public interface BlockPosition extends Position {
    @Override default double x() { return blockX(); }
    @Override default double y() { return blockY(); }
    @Override default double z() { return blockZ(); }
    @Override default boolean isBlock() { return true; }
    @Override default boolean isFine() { return false; }
    @Override default BlockPosition toBlock() { return this; }
    @Override default BlockPosition offset(int x, int y, int z) {
        return (x | y | z) == 0 ? this : Position.block(blockX() + x, blockY() + y, blockZ() + z);
    }
    @Override default FinePosition offset(double x, double y, double z) {
        return Position.fine(blockX() + x, blockY() + y, blockZ() + z);
    }
    default BlockPosition offset(BlockFace face) { return offset(face, 1); }
    default BlockPosition offset(BlockFace face, int count) {
        return offset(face.getModX() * count, face.getModY() * count, face.getModZ() * count);
    }
    default BlockPosition offset(Axis axis, int count) {
        return switch (axis) {
            case X -> offset(count, 0, 0);
            case Y -> offset(0, count, 0);
            case Z -> offset(0, 0, count);
        };
    }
}

record BlockPositionImpl(int blockX, int blockY, int blockZ) implements BlockPosition {}
