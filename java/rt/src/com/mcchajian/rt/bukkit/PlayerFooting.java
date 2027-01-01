package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.BlockStateCatalog;
import com.mcchajian.rt.NativeBridge;
import org.bukkit.Location;
import org.bukkit.util.BoundingBox;

/** Collision queries for the normal player footprint. Reads never load or generate chunks. */
final class PlayerFooting {
    private PlayerFooting() {}

    private static final double HALF = 0.3, HEIGHT = 1.8, EPSILON = 1.0e-6;

    private static boolean known(int state) {
        return state >= 0 && state < BlockRegistry.STATE_COUNT;
    }

    /** A claimed airborne position can still rest on a neighbouring slab or a tall fence. */
    static boolean clearFeet(int dimension, double x, double y, double z, boolean rejectWater) {
        final int by = (int) Math.floor(y);
        final int bx = (int) Math.floor(x);
        final int bz = (int) Math.floor(z);
        final int x0 = (int) Math.floor(x - HALF), x1 = (int) Math.floor(Math.nextDown(x + HALF));
        final int z0 = (int) Math.floor(z - HALF), z1 = (int) Math.floor(Math.nextDown(z + HALF));
        for (int cx = x0; cx <= x1; cx++) for (int cz = z0; cz <= z1; cz++) {
            for (int cy = by; cy >= by - 1; cy--) {
                int state = NativeBridge.worldStateInDimension(dimension, cx, cy, cz);
                if (!known(state)) return false;
                if (BlockShapes.air(state)) continue;
                if (rejectWater && cy == by && cx == bx && cz == bz && BlockMining.water(state) &&
                        BlockMining.eyeInWater(state, NativeBridge.worldStateInDimension(dimension, cx, cy + 1, cz), y)) {
                    return false;
                }
                if (BlockShapes.collision(state, cx, cz).overlaps(new BoundingBox(
                        x - cx - HALF, y - cy - EPSILON, z - cz - HALF,
                        x - cx + HALF, y - cy + EPSILON, z - cz + HALF))) return false;
            }
        }
        return true;
    }

    private static boolean hazardous(int state) {
        return switch (BlockRegistry.materialOfState(state)) {
            case CACTUS, CAMPFIRE, SOUL_CAMPFIRE, FIRE, SOUL_FIRE, LAVA, MAGMA_BLOCK,
                    POWDER_SNOW, POINTED_DRIPSTONE, SWEET_BERRY_BUSH, WITHER_ROSE,
                    END_GATEWAY, END_PORTAL, NETHER_PORTAL -> true;
            default -> false;
        };
    }

    /** Keep the exact coordinates of a forced spawn, including fractional
     * positions. Reject an obstructed target before offering it to plugins. */
    static boolean clearArrival(int dimension, Location at) {
        final double x = at.getX(), y = at.getY(), z = at.getZ();
        for (int bx = (int) Math.floor(x - HALF); bx <= (int) Math.floor(Math.nextDown(x + HALF)); bx++) {
            for (int bz = (int) Math.floor(z - HALF); bz <= (int) Math.floor(Math.nextDown(z + HALF)); bz++) {
                if (!NativeBridge.worldChunkLoadedInDimension(dimension, bx >> 4, bz >> 4) &&
                        !NativeBridge.worldLoadChunk(dimension, bx >> 4, bz >> 4, true)) return false;
                for (int by = at.getBlockY() - 1; by < y + HEIGHT; by++) {
                    if (by < at.getWorld().getMinHeight()) continue;
                    int state = NativeBridge.worldStateInDimension(dimension, bx, by, bz);
                    if (!known(state) || hazardous(state)) return false;
                    if (BlockShapes.air(state)) continue;
                    if (by >= at.getBlockY() && BlockShapes.fluid(state) != 0) return false;
                    if (BlockShapes.collision(state, bx, bz).overlaps(new BoundingBox(
                            x - bx - HALF, y - by, z - bz - HALF,
                            x - bx + HALF, y - by + HEIGHT, z - bz + HALF))) return false;
                }
            }
        }
        return true;
    }

    // Climbable blocks and open trapdoors are obstacles but cannot serve as the floor.
    private static double floor(int state, int x, int z) {
        if (BlockShapes.air(state)) return 0;
        var material = BlockRegistry.materialOfState(state);
        return switch (material) {
            case LADDER, VINE, SCAFFOLDING, WEEPING_VINES, WEEPING_VINES_PLANT, TWISTING_VINES,
                    TWISTING_VINES_PLANT, CAVE_VINES, CAVE_VINES_PLANT -> 0;
            default -> material.name().endsWith("_TRAPDOOR") && BlockStateCatalog.canonical(state).contains("open=true")
                    ? 0 : BlockShapes.at(state, BlockShapes.COLLISION, x, z).surfaceY();
        };
    }

    /**
     * At a block centre the normal standing box lies in one column. The feet
     * can be raised within this cell, or rest on a taller shape from below.
     * The raised head can extend into a third cell, even above an air block.
     */
    static Location stand(Location source, int dimension, int x, int y, int z) {
        final int feet = NativeBridge.worldStateInDimension(dimension, x, y, z);
        if (!known(feet) || hazardous(feet) || BlockShapes.fluid(feet) != 0) return null;
        double offset = floor(feet, x, z);
        if (offset >= 1) return null;
        final int below = NativeBridge.worldStateInDimension(dimension, x, y - 1, z);
        if (!known(below)) return null;
        if (offset <= 0) {
            if (hazardous(below)) return null;
            offset = floor(below, x, z) - 1;
            if (offset < 0 || offset >= 1) return null;
        }
        final double top = offset + HEIGHT;
        for (int dy = -1; dy < top; ++dy) {
            int state = dy < 0 ? below : dy == 0 ? feet : NativeBridge.worldStateInDimension(dimension, x, y + dy, z);
            if (!known(state)) return null;
            if (BlockShapes.air(state)) continue;
            if (dy > 0 && (hazardous(state) || BlockShapes.fluid(state) != 0)) return null;
            if (BlockShapes.collision(state, x, z).overlaps(new BoundingBox(
                    .5 - HALF, offset - dy, .5 - HALF, .5 + HALF, top - dy, .5 + HALF))) return null;
        }
        final var target = new Location(source.getWorld(), x + .5, y + offset, z + .5, source.getYaw(), source.getPitch());
        final var border = source.getWorld().getWorldBorder();
        final double halfSize = border.getSize() / 2;
        final Location centre = border.getCenter();
        return Math.abs(target.getX() - centre.getX()) + HALF <= halfSize &&
                Math.abs(target.getZ() - centre.getZ()) + HALF <= halfSize ? target : null;
    }
}
