package com.mcchajian.rt.bukkit;

import org.bukkit.block.Biome;

import java.util.Random;

/** Climate fields from the 1.21.11 biome registry (gen-tags/gen_biomes.py). */
final class BiomeClimate {
    private BiomeClimate() {}

    private record Values(float base, float downfall, boolean frozen) {}

    private static Values values(Biome biome) {
        final var key = biome.getKey();
        if (!"minecraft".equals(key.getNamespace())) throw new UnsupportedOperationException(key.toString());
        return switch (key.getKey()) {
            case "badlands", "basalt_deltas", "crimson_forest", "desert",
                 "eroded_badlands", "nether_wastes", "savanna", "savanna_plateau",
                 "soul_sand_valley", "warped_forest", "windswept_savanna", "wooded_badlands" -> new Values(2f, 0f, false);
            case "bamboo_jungle", "jungle" -> new Values(0.95f, 0.9f, false);
            case "beach", "deep_dark", "dripstone_caves", "plains",
                 "sunflower_plains" -> new Values(0.8f, 0.4f, false);
            case "birch_forest", "old_growth_birch_forest" -> new Values(0.6f, 0.6f, false);
            case "cherry_grove", "meadow" -> new Values(0.5f, 0.8f, false);
            case "cold_ocean", "deep_cold_ocean", "deep_lukewarm_ocean", "deep_ocean",
                 "end_barrens", "end_highlands", "end_midlands", "lukewarm_ocean",
                 "lush_caves", "ocean", "river", "small_end_islands",
                 "the_end", "the_void", "warm_ocean" -> new Values(0.5f, 0.5f, false);
            case "dark_forest", "flower_forest", "forest", "pale_garden" -> new Values(0.7f, 0.8f, false);
            case "deep_frozen_ocean" -> new Values(0.5f, 0.5f, true);
            case "frozen_ocean" -> new Values(0f, 0.5f, true);
            case "frozen_peaks", "jagged_peaks" -> new Values(-0.7f, 0.9f, false);
            case "frozen_river", "ice_spikes", "snowy_plains" -> new Values(0f, 0.5f, false);
            case "grove" -> new Values(-0.2f, 0.8f, false);
            case "mangrove_swamp", "swamp" -> new Values(0.8f, 0.9f, false);
            case "mushroom_fields" -> new Values(0.9f, 1f, false);
            case "old_growth_pine_taiga" -> new Values(0.3f, 0.8f, false);
            case "old_growth_spruce_taiga", "taiga" -> new Values(0.25f, 0.8f, false);
            case "snowy_beach" -> new Values(0.05f, 0.3f, false);
            case "snowy_slopes" -> new Values(-0.3f, 0.9f, false);
            case "snowy_taiga" -> new Values(-0.5f, 0.4f, false);
            case "sparse_jungle" -> new Values(0.95f, 0.8f, false);
            case "stony_peaks" -> new Values(1f, 0.3f, false);
            case "stony_shore", "windswept_forest", "windswept_gravelly_hills", "windswept_hills" -> new Values(0.2f, 0.3f, false);
            default -> throw new UnsupportedOperationException("No climate data for " + key);
        };
    }

    static double humidity(Biome biome) { return values(biome).downfall; }
    static double temperature(Biome biome, int x, int y, int z, int seaLevel) {
        Values settings = values(biome);
        float base = settings.base;
        if (settings.frozen) {
            double shelf = Fields.frozen(x * 0.05, z * 0.05) * 7.0 + Fields.info.at(x * 0.2, z * 0.2);
            if (shelf < 0.3 && Fields.info.at(x * 0.09, z * 0.09) < 0.8) base = 0.2f;
        }
        int threshold = seaLevel + 17;
        if (y <= threshold) return base;
        float variation = (float) (Fields.height.at(x / 8.0f, z / 8.0f) * 8.0);
        return base - (variation + y - threshold) * 0.05f / 40.0f;
    }

    private static final class Fields {
        static final Simplex height = new Simplex(new Random(1234));
        static final Simplex info = new Simplex(new Random(2345));
        static final Simplex[] ocean;
        static {
            final Random random = new Random(3456);
            ocean = new Simplex[] {new Simplex(random), new Simplex(random), new Simplex(random)};
        }
        static double frozen(double x, double z) {
            double value = 0, scale = 1.0 / 7;
            for (Simplex field : ocean) {
                value += field.at(x, z) * scale;
                x *= 0.5;
                z *= 0.5;
                scale *= 2;
            }
            return value;
        }
    }

    /** 2D simplex noise using the legacy seeded permutation and unshifted coordinates. */
    private static final class Simplex {
        private static final double SKEW = (Math.sqrt(3) - 1) * 0.5;
        private static final double UNSKEW = (3 - Math.sqrt(3)) / 6;
        private static final int[] DX = {1,-1,1,-1,1,-1,1,-1,0,0,0,0};
        private static final int[] DZ = {1,1,-1,-1,0,0,0,0,1,-1,1,-1};
        private final int[] permutation = new int[256];

        Simplex(Random random) {
            // Shared seed stream reserves three origin coordinates per octave.
            for (int n = 0; n < 3; ++n) random.nextDouble();
            for (int i = 0; i < 256; ++i) permutation[i] = i;
            for (int i = 0; i < 256; ++i) {
                int j = i + random.nextInt(256 - i);
                int old = permutation[j];
                permutation[j] = permutation[i];
                permutation[i] = old;
            }
        }

        private double corner(int i, int j, double x, double z) {
            double t = 0.5 - x * x - z * z;
            if (t <= 0) return 0;
            int gradient = permutation[(i + permutation[j & 255]) & 255] % 12;
            t *= t;
            return t * t * (DX[gradient] * x + DZ[gradient] * z);
        }

        double at(double x, double z) {
            double offset = (x + z) * SKEW;
            int i = (int) Math.floor(x + offset);
            int j = (int) Math.floor(z + offset);
            double origin = (i + j) * UNSKEW;
            double u = x - (i - origin), v = z - (j - origin);
            int a = u > v ? 1 : 0, b = 1 - a;
            return 70.0 * (corner(i, j, u, v)
                    + corner(i + a, j + b, u - a + UNSKEW, v - b + UNSKEW)
                    + corner(i + 1, j + 1, u - 1 + 2 * UNSKEW, v - 1 + 2 * UNSKEW));
        }
    }
}
