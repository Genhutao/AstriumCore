package io.papermc.paper.math;

public interface BlockPosition extends io.papermc.paper.math.Position {
    default double x() { throw new UnsupportedOperationException("stub"); }
    default double y() { throw new UnsupportedOperationException("stub"); }
    default double z() { throw new UnsupportedOperationException("stub"); }
    default boolean isBlock() { throw new UnsupportedOperationException("stub"); }
    default boolean isFine() { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.math.BlockPosition toBlock() { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.math.BlockPosition offset(int p0, int p1, int p2) { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.math.FinePosition offset(double p0, double p1, double p2) { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.math.BlockPosition offset(org.bukkit.block.BlockFace p0) { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.math.BlockPosition offset(org.bukkit.block.BlockFace p0, int p1) { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.math.BlockPosition offset(org.bukkit.Axis p0, int p1) { throw new UnsupportedOperationException("stub"); }
}
