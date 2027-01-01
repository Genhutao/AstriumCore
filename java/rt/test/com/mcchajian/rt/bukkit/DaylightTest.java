package com.mcchajian.rt.bukkit;

/** Standalone JVM checks, without a running host, chunks or a local world. */
public final class DaylightTest {
    // Reference using integer distances to noon rather than the floating point timeline sampler.
    private static int expected(int tick, int scale) {
        int distance = Math.abs(tick - 6000);
        int daylight = Math.clamp(7670 - Math.min(distance, 24000 - distance), 0, 1803);
        int denominator = 1803 * 256;
        return 11 * (denominator - daylight * scale) / denominator;
    }

    public static void main(String[] args) {
        int cases = 0;
        for (int weather = 0; weather < 4; ++weather) {
            boolean rain = (weather & 1) != 0, thunder = (weather & 2) != 0;
            int scale = rain ? (thunder ? 121 : 176) : 256;
            for (int tick = 0; tick < 24000; ++tick) {
                int want = expected(tick, scale);
                for (int day = -1; day <= 1; ++day) {
                    int got = McWorld.fallbackSkyDarken(tick + day * 24000L, rain, thunder);
                    if (got != want) {
                        throw new AssertionError("tick=" + tick + " weather=" + weather +
                                " day=" + day + " expected=" + want + " actual=" + got);
                    }
                    ++cases;
                }
            }
        }
        for (int dim = 0; dim < 3; ++dim) {
            McWorld world = new McWorld(dim);
            if (world.isFixedTime() != (dim != 0) || world.hasSkyLight() != (dim != 1)
                    || dim != 0 && world.isDayTime()) {
                throw new AssertionError("wrong time or sky for dimension " + dim);
            }
        }
        System.out.println("DaylightTest PASS all " + cases + " samples and three dimensions");
    }
}
