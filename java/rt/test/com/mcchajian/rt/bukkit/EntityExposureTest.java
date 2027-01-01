package com.mcchajian.rt.bukkit;

import static com.mcchajian.rt.bukkit.EntityExposure.*;

public final class EntityExposureTest {
    private static final EntityExposure.Reader NEVER = (dim, x, y, z) -> {
        throw new AssertionError("unnecessary lookup at " + dim + "/" + x + "/" + y + "/" + z);
    };
    private static final EntityExposure.Reader UNKNOWN = (dim, x, y, z) -> -1;
    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
    private static boolean sample(EntityExposure test, double x, double y, double z,
                                  EntityExposure.Reader cells, EntityExposure.Reader precipitation) {
        return test.sample(0, x, y, z, .6, 1.8, 1.62, cells, precipitation);
    }

    public static void main(String[] args) {
        int water = -1, lava = -1, wetStates = 0;
        for (int state = 0; state < BlockShapes.stateCount(); ++state) {
            int fluid = BlockShapes.fluid(state);
            if (fluid == 0) continue;
            if (fluid == 1) water = state;
            else if (fluid == 2) lava = state;
            else throw new AssertionError("unknown fluid");
            int current = state;
            double top = BlockShapes.at(state, BlockShapes.FLUID, -17, -3).surfaceY();
            check(top > 0 && top <= 1, "fluid surface at " + state);
            EntityExposure.Reader cell = (d, x, y, z) -> x == -17 && y == 0 && z == -3 ? current : 0;
            var contact = fluid == 1 ? WATER : LAVA;
            var other = fluid == 1 ? LAVA : WATER;
            check(sample(contact, -16.5, top - .002, -2.5, cell, NEVER), "missed surface " + state);
            check(!sample(contact, -16.5, top, -2.5, cell, NEVER), "above surface " + state);
            check(!sample(other, -16.5, 0, -2.5, cell, NEVER), "wrong fluid " + state);
            check(!sample(contact, -15.7, 0, -2.5, cell, NEVER), "touching face " + state);
            check(sample(contact, -15.71, 0, -2.5, cell, NEVER), "straddling chunk " + state);
            if (fluid == 1 && top < .99) {
                check(!UNDER_WATER.sample(0, -16.5, 0, -2.5, .3, 1, top, cell, NEVER), "eye at surface");
                check(UNDER_WATER.sample(0, -16.5, 0, -2.5, .3, 1, top - .001, cell, NEVER), "submerged");
                check(UNDER_WATER.sample(0, -16.5, 0, -2.5, .3, 1, .999,
                        (d, x, y, z) -> y == 0 || y == 1 ? current : 0, NEVER), "fluid continues above");
            }
            wetStates++;
        }
        check(wetStates > 1000 && water >= 0 && lava >= 0, "missing shape tables");
        int source = water, hot = lava;
        check(sample(WATER_OR_RAIN, 0, 0, 0, (d, x, y, z) -> source, NEVER), "short-circuit water");
        check(!UNDER_WATER.sample(0, .5, .0, .5, .6, 1, .999,
                (d, x, y, z) -> y == 0 ? source : hot, NEVER), "different fluid above");
        for (int code : new int[] {-1, 0, 1, 2}) {
            int[] queries = {0};
            EntityExposure.Reader overhead = (d, x, y, z) -> {
                check(x == -1 && z == -17 && d == 0, "negative rain coordinates");
                check(y == (queries[0]++ == 0 ? -2 : 0), "feet then bounding-box top");
                return y == 0 ? code : 0;
            };
            check(sample(RAIN, -.01, -1.76, -16.1, NEVER, overhead) == (code == 1), "precipitation " + code);
            check(queries[0] == 2, "missing upper probe");
            check(sample(WATER_OR_RAIN, .5, 2, 3, UNKNOWN, (d, x, y, z) -> code) == (code == 1),
                    "water-or-rain " + code);
        }
        int[] reads = {0};
        check(!RAIN.sample(0, .5, 2, .5, .25, .25, .2125, NEVER,
                (d, x, y, z) -> { reads[0]++; return 2; }), "snow != rain");
        check(reads[0] == 1, "duplicate cell read");
        for (int dim = 1; dim <= 2; ++dim) {
            check(!RAIN.sample(dim, 0, 0, 0, .6, 1.8, 1.6, NEVER, NEVER), "fixed-time dimension");
            int target = dim;
            check(WATER.sample(dim, 0, 0, 0, .6, 1.8, 1.6,
                    (d, x, y, z) -> d == target ? source : -1, NEVER), "wrong dimension");
        }
        for (EntityExposure kind : EntityExposure.values()) {
            check(!sample(kind, Double.NaN, 0, 0, NEVER, NEVER), "NaN");
            check(!sample(kind, .5, .5, Integer.MIN_VALUE, NEVER, NEVER), "overflow");
            check(!kind.sample(0, .5, -60, .5, 0, 1, 1, NEVER, NEVER), "invalid width");
            check(!sample(kind, 0, 0, 0, UNKNOWN, UNKNOWN), "unloaded");
        }
        check(!WATER.sample(0, .5, 0, .5, 256, 256, .8, NEVER, NEVER), "unbounded scan");
        check(forMethod("isInWaterOrBubbleColumn") == WATER, "bubble alias");
        check(forMethod("isInWaterOrRainOrBubbleColumn") == WATER_OR_RAIN, "rain alias");
        check(forMethod("isInWorld") == null && forMethod("isValid") == null, "unrelated method");
        System.out.println("PASS exposure: " + wetStates + " fluid shapes, bounds, submerged eye and precipitation");
    }
}
