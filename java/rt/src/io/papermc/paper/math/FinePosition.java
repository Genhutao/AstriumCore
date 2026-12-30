package io.papermc.paper.math;

public interface FinePosition extends Position {
    @Override default int blockX() { return (int) Math.floor(x()); }
    @Override default int blockY() { return (int) Math.floor(y()); }
    @Override default int blockZ() { return (int) Math.floor(z()); }
    @Override default boolean isBlock() { return false; }
    @Override default boolean isFine() { return true; }
    @Override default BlockPosition toBlock() { return Position.block(blockX(), blockY(), blockZ()); }
    @Override default FinePosition offset(int x, int y, int z) { return offset((double) x, y, z); }
    @Override default FinePosition offset(double x, double y, double z) {
        return x == 0 && y == 0 && z == 0 ? this : Position.fine(x() + x, y() + y, z() + z);
    }
}

record FinePositionImpl(double x, double y, double z) implements FinePosition {}
