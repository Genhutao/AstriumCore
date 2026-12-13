package io.papermc.paper.math;

public interface FinePosition extends io.papermc.paper.math.Position {
    default int blockX() { throw new UnsupportedOperationException("stub"); }
    default int blockY() { throw new UnsupportedOperationException("stub"); }
    default int blockZ() { throw new UnsupportedOperationException("stub"); }
    default boolean isBlock() { throw new UnsupportedOperationException("stub"); }
    default boolean isFine() { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.math.BlockPosition toBlock() { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.math.FinePosition offset(int p0, int p1, int p2) { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.math.FinePosition offset(double p0, double p1, double p2) { throw new UnsupportedOperationException("stub"); }
}
