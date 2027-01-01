package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import org.bukkit.Material;

/** Read only loaded cells. Rows contain state / revision pairs, ordered Y, Z, X. */
final class FishingWater {
    private FishingWater() {}
    private static final ThreadLocal<long[]> AREA = ThreadLocal.withInitial(() -> new long[2 * 5 * 5 * 4]);

    static boolean open(int dimension, int x, int y, int z) {
        var rows = AREA.get();
        return NativeBridge.worldReadCommandBlocks(dimension, x - 2, y - 1, z - 2, 5, 4, 5, rows) == 100
                && open(rows);
    }

    static boolean water(int state) {
        return state >= 0 && state < BlockShapes.stateCount() && BlockShapes.fluid(state) == 1;
    }

    /** Each layer is uniform. Once air begins, no layer of water may appear above it. */
    static boolean open(long[] area) {
        boolean above = false;
        for (int level = 0, i = 0; level < 4; level++) {
            boolean air = false;
            for (int n = 0; n < 25; n++, i += 2) {
                int state = (int) area[i];
                if (state < 0 || state >= BlockShapes.stateCount()) return false;
                boolean space = BlockShapes.air(state);
                if (!space && !water(state)) {
                    if (!BlockRegistry.hasTable() || BlockRegistry.materialOfState(state) != Material.LILY_PAD)
                        return false;
                    space = true;
                }
                if (n == 0) air = space;
                if (air != space || (!space && (!BlockShapes.source(state) || BlockShapes.hasCollision(state))))
                    return false;
            }
            if (level == 0 && air || above && !air) return false;
            above = air;
        }
        return true;
    }
}
