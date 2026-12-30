package io.papermc.paper.math;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.util.Vector;

public interface Position {
    FinePosition FINE_ZERO = fine(0, 0, 0);
    BlockPosition BLOCK_ZERO = block(0, 0, 0);

    int blockX();
    int blockY();
    int blockZ();
    double x();
    double y();
    double z();
    boolean isBlock();
    boolean isFine();
    Position offset(int x, int y, int z);
    FinePosition offset(double x, double y, double z);
    BlockPosition toBlock();

    default boolean isFinite() {
        return Double.isFinite(x()) && Double.isFinite(y()) && Double.isFinite(z());
    }
    default FinePosition toCenter() { return fine(blockX() + 0.5, blockY() + 0.5, blockZ() + 0.5); }
    default Vector toVector() { return new Vector(x(), y(), z()); }
    default Location toLocation(World world) { return new Location(world, x(), y(), z()); }

    static BlockPosition block(int x, int y, int z) { return new BlockPositionImpl(x, y, z); }
    static BlockPosition block(Location pos) { return block(pos.getBlockX(), pos.getBlockY(), pos.getBlockZ()); }
    static FinePosition fine(double x, double y, double z) { return new FinePositionImpl(x, y, z); }
    static FinePosition fine(Location pos) { return fine(pos.getX(), pos.getY(), pos.getZ()); }
}
