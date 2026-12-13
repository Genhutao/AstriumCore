package io.papermc.paper.math;

public interface Position {
    io.papermc.paper.math.FinePosition FINE_ZERO = null;
    io.papermc.paper.math.BlockPosition BLOCK_ZERO = null;
    int blockX();
    int blockY();
    int blockZ();
    double x();
    double y();
    double z();
    boolean isBlock();
    boolean isFine();
    default boolean isFinite() { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.math.Position offset(int p0, int p1, int p2);
    io.papermc.paper.math.FinePosition offset(double p0, double p1, double p2);
    default io.papermc.paper.math.FinePosition toCenter() { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.math.BlockPosition toBlock();
    default org.bukkit.util.Vector toVector() { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.Location toLocation(org.bukkit.World p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.math.BlockPosition block(int p0, int p1, int p2) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.math.BlockPosition block(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.math.FinePosition fine(double p0, double p1, double p2) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.math.FinePosition fine(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
}
