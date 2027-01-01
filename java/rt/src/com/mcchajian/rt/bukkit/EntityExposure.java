package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;

/** Queries the loaded world at the live pose. No chunks are created and no world data is cached. */
public enum EntityExposure {
    WATER, UNDER_WATER, LAVA, RAIN, BUBBLE_COLUMN, POWDER_SNOW, WATER_OR_RAIN;

    @FunctionalInterface
    interface Reader { int at(int dimension, int x, int y, int z); }
    private static final Reader STATES = NativeBridge::worldStateInDimension;
    private static final Reader WEATHER = NativeBridge::worldPrecipitation;
    private static final double EPSILON = .001;
    private static final int MIN_BATCH = 64;
    private static final ThreadLocal<long[]> SCRATCH = new ThreadLocal<>();

    /** The Paper aliases include bubble columns through their water fluid state. */
    public static EntityExposure forMethod(String name) {
        if (name.charAt(0) != 'i') return null;
        return switch (name) {
            case "isInWater", "isInWaterOrBubbleColumn" -> WATER;
            case "isUnderWater" -> UNDER_WATER;
            case "isInLava" -> LAVA;
            case "isInRain" -> RAIN;
            case "isInBubbleColumn" -> BUBBLE_COLUMN;
            case "isInPowderedSnow" -> POWDER_SNOW;
            case "isInWaterOrRain", "isInWaterOrRainOrBubbleColumn" -> WATER_OR_RAIN;
            default -> null;
        };
    }

    /** Concrete entities provide live getters, including the player's scaled eye and hitbox. */
    public boolean test(Entity subject, double defaultEye) {
        if (!(subject.getWorld() instanceof McWorld world) || !subject.isValid()) return false;
        double eye = this == UNDER_WATER && subject instanceof LivingEntity living
                ? living.getEyeHeight() : defaultEye;
        return test(world, subject.getX(), subject.getY(), subject.getZ(),
                subject.getWidth(), subject.getHeight(), eye);
    }

    /** Proxies pass their current snapshot once, avoiding per-coordinate native refreshes. */
    public boolean test(World world, double x, double y, double z, double width, double height, double eye) {
        return world instanceof McWorld level && sample(level.dimensionId(), x, y, z, width, height, eye, STATES, WEATHER);
    }

    boolean sample(int dimension, double x, double y, double z, double width, double height, double eye,
                   Reader states, Reader weather) {
        // Reject stale/corrupt poses before casting or iterating. AABB dimensions are otherwise
        // derived directly from the runtime snapshot, including baby and sleeping poses.
        if (dimension < 0 || dimension > 2 || !(Math.abs(x) < 31_000_000 && Math.abs(z) < 31_000_000
                && Math.abs(y) < 31_000_000 && width > 0 && width <= 256 && height > 0 && height <= 256)) {
            return false;
        }
        int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
        return switch (this) {
            case RAIN -> rain(dimension, bx, by, bz, y + height, weather);
            case BUBBLE_COLUMN -> material(states.at(dimension, bx, by, bz), Material.BUBBLE_COLUMN);
            case UNDER_WATER -> {
                if (!(eye >= 0 && eye <= 256)) yield false;
                int ey = (int) Math.floor(y + eye);
                yield touches(dimension, states.at(dimension, bx, ey, bz), bx, ey, bz, y + eye, 1, states);
            }
            case WATER, WATER_OR_RAIN, LAVA, POWDER_SNOW -> intersects(dimension, x, y, z, width, height, states)
                    || this == WATER_OR_RAIN && rain(dimension, bx, by, bz, y + height, weather);
        };
    }

    private static boolean rain(int dim, int x, int y, int z, double top, Reader weather) {
        int head = (int) Math.floor(top);
        return dim == 0 && (weather.at(dim, x, y, z) == 1
                || head != y && weather.at(dim, x, head, z) == 1);
    }

    private static boolean known(int state) {
        return state >= 0 && state < BlockShapes.stateCount();
    }

    private static boolean material(int state, Material material) {
        return known(state) && BlockRegistry.hasTable() && BlockRegistry.materialOfState(state) == material;
    }

    static boolean touches(int dim, int state, int x, int y, int z, double base, int fluid) {
        return touches(dim, state, x, y, z, base, fluid, STATES);
    }

    /** A matching fluid in the next cell fills the remainder above a static fluid surface. */
    private static boolean touches(int dim, int state, int x, int y, int z, double base, int fluid, Reader states) {
        if (!known(state) || BlockShapes.fluid(state) != fluid) return false;
        if (y + BlockShapes.at(state, BlockShapes.FLUID, x, z).surfaceY() > base) return true;
        int above = states.at(dim, x, y + 1, z);
        return known(above) && BlockShapes.fluid(above) == fluid;
    }

    /**
     * Large hitboxes would otherwise acquire the store lock once per cell. The native bulk
     * reader takes it once for a Y-Z-X array of (state, revision) pairs and refuses unloaded
     * chunks. Never interpret stale bytes as air or load a chunk for a plugin query.
     */
    private static long[] readBox(int dim, int x, int y, int z, int nx, int ny, int nz, int cells) {
        int words = 2 * cells;
        long[] rows = SCRATCH.get();
        if (rows == null || rows.length < words || rows.length > words * 4) {
            rows = new long[words];
            if (cells <= 4096) SCRATCH.set(rows);
        }
        int read = NativeBridge.worldReadCommandBlocks(dim, x, y, z, nx, ny, nz, rows);
        return read == cells ? rows : null;
    }

    private boolean intersects(int dim, double x, double y, double z, double width, double height, Reader states) {
        double radius = Math.max(0.0, width * .5 - EPSILON);
        double base = y + EPSILON, top = y + height - EPSILON;
        int minX = (int) Math.floor(x - radius), endX = (int) Math.ceil(x + radius);
        int minY = (int) Math.floor(base), endY = (int) Math.ceil(top);
        int minZ = (int) Math.floor(z - radius), endZ = (int) Math.ceil(z + radius);
        // sample() bounds each axis to at most 257 cells.
        int nx = endX - minX, ny = endY - minY, nz = endZ - minZ;
        int count = nx * ny * nz;
        if (top <= base || count <= 0 || count > 32_768) return false;
        long[] rows = states == STATES && count >= MIN_BATCH
                ? readBox(dim, minX, minY, minZ, nx, ny, nz, count) : null;
        int fluid = this == LAVA ? 2 : 1;
        int index = 0;
        for (int by = minY; by < endY; by++) for (int bz = minZ; bz < endZ; bz++) {
            for (int bx = minX; bx < endX; bx++, index += 2) {
                int state = rows == null ? states.at(dim, bx, by, bz) : (int) rows[index];
                if (this == POWDER_SNOW ? material(state, Material.POWDER_SNOW)
                        : touches(dim, state, bx, by, bz, base, fluid, states)) return true;
            }
        }
        return false;
    }
}
