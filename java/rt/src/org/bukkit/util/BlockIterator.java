package org.bukkit.util;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.NoSuchElementException;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.LivingEntity;

/**
 * Lazy block-column traversal for Bukkit's material-based line of sight.
 * Progress is quantized on the two minor axes. This API includes the origin
 * block and measures distance in steps along the dominant axis.
 */
public class BlockIterator implements Iterator<Block> {
    private static final int UNIT = 1 << 24;
    private final ArrayDeque<Block> pending = new ArrayDeque<>(3);
    private final BlockFace primary;
    private final Side first, second;
    private final int limit;
    private int steps;
    private Block cursor;

    private record Axis(double delta, double position, int block, BlockFace positive) {
        double speed() { return Math.abs(delta); }
        BlockFace face() { return delta > 0 ? positive : positive.getOppositeFace(); }
        double progress() { return delta > 0 ? position - block : block + 1 - position; }
    }

    private static final class Side {
        final BlockFace face;
        final int step;
        int error;

        Side(Axis side, Axis primary) {
            face = side.face();
            step = NumberConversions.round(side.speed() / primary.speed() * UNIT);
            double start = side.progress() - side.speed() * (primary.progress() / primary.speed());
            error = Math.max(1 - step, NumberConversions.floor(start * UNIT));
        }

        Block project(Block cursor) {
            if (error >= 0) {
                error -= UNIT;
                return cursor;
            }
            return cursor.getRelative(face.getOppositeFace());
        }

        boolean advance() {
            error += step;
            return error > 0;
        }
    }

    public BlockIterator(World world, Vector start, Vector direction, double yOffset, int maxDistance) {
        if (world == null || start == null || direction == null || direction.isZero()) {
            throw new IllegalArgumentException("World, start and a nonzero direction are required");
        }
        double x = start.getX(), y = start.getY() + yOffset, z = start.getZ();
        Block origin = world.getBlockAt(NumberConversions.floor(x), NumberConversions.floor(y),
                NumberConversions.floor(z));
        Axis[] axes = {
                new Axis(direction.getX(), x, origin.getX(), BlockFace.EAST),
                new Axis(direction.getY(), y, origin.getY(), BlockFace.UP),
                new Axis(direction.getZ(), z, origin.getZ(), BlockFace.SOUTH)
        };
        int major = 0;
        for (int i = 1; i < axes.length; i++) if (axes[i].speed() > axes[major].speed()) major = i;
        Axis main = axes[major], u = axes[(major + 1) % 3], v = axes[(major + 2) % 3];
        primary = main.face();
        first = new Side(u, main);
        second = new Side(v, main);
        double span = Math.sqrt(main.speed() * main.speed() + u.speed() * u.speed() + v.speed() * v.speed());
        limit = maxDistance == 0 ? Integer.MAX_VALUE : NumberConversions.round(maxDistance / (span / main.speed()));
        cursor = second.project(first.project(origin.getRelative(primary.getOppositeFace())));
        // The initial column may start before the origin. Keep its remaining cells.
        fill();
        while (!pending.isEmpty()) {
            Block current = pending.getFirst();
            if (current.getX() == origin.getX() && current.getY() == origin.getY()
                    && current.getZ() == origin.getZ()) return;
            pending.removeFirst();
        }
        throw new IllegalStateException("Start block missed in BlockIterator");
    }

    public BlockIterator(Location location, double yOffset, int maxDistance) {
        this(location.getWorld(), location.toVector(), location.getDirection(), yOffset, maxDistance);
    }

    public BlockIterator(Location location, double yOffset) { this(location, yOffset, 0); }
    public BlockIterator(Location location) { this(location, 0, 0); }
    public BlockIterator(LivingEntity entity, int maxDistance) {
        this(entity.getLocation(), entity.getEyeHeight(), maxDistance);
    }
    public BlockIterator(LivingEntity entity) { this(entity, 0); }

    private void move(BlockFace face) {
        cursor = cursor.getRelative(face);
        pending.addLast(cursor);
    }

    private void cross(Side side) {
        side.error -= UNIT;
        move(side.face);
    }

    private void fill() {
        if (!pending.isEmpty() || (steps > 0 && steps > limit)) return;
        steps++;
        move(primary);
        boolean a = first.advance(), b = second.advance();
        if (a && b && (long) first.step * second.error >= (long) second.step * first.error) {
            cross(second);
            cross(first);
        } else {
            if (a) cross(first);
            if (b) cross(second);
        }
    }

    @Override public boolean hasNext() {
        fill();
        return !pending.isEmpty();
    }

    @Override public Block next() throws NoSuchElementException {
        fill();
        return pending.removeFirst();
    }

    @Override public void remove() {
        throw new UnsupportedOperationException("BlockIterator does not support block removal");
    }
}
