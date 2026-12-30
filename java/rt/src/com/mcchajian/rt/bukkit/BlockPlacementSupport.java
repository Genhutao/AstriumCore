package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.BlockStateCatalog;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockBehavior.NeighborStates;

import static com.mcchajian.rt.bukkit.BlockSupportProfiles.*;

/** Read-only survival checks for the candidate state. The target need not be replaceable. */
public final class BlockPlacementSupport {
    private BlockPlacementSupport() {}

    private static final int[] X = {0, 0, 0, 0, -1, 1};
    private static final int[] Y = {-1, 1, 0, 0, 0, 0};
    private static final int[] Z = {0, 0, -1, 1, 0, 0};
    private static final String[] FACES = {"down", "up", "north", "south", "west", "east"};
    private static final int[] FIRE = {FIRE_DOWN, FIRE_UP, FIRE_NORTH, FIRE_SOUTH, FIRE_WEST, FIRE_EAST};
    private static final int[] LICHEN = {ATTACH_DOWN, ATTACH_UP, ATTACH_NORTH, ATTACH_SOUTH, ATTACH_WEST, ATTACH_EAST};
    private static final int[] VINE = {0, VINE_UP, VINE_NORTH, VINE_SOUTH, VINE_WEST, VINE_EAST};
    private static final int[] HANGING = {0, 0, VINE_FROM_NORTH, VINE_FROM_SOUTH, VINE_FROM_WEST, VINE_FROM_EAST};

    /** Called while resolving a held item. Only the tick thread may inspect the destination. */
    public static boolean requiresCheck(int state) {
        return state >= 0 && state < BlockRegistry.STATE_COUNT && rule(state) != ALWAYS;
    }

    /** A missing neighboring chunk is not evidence that a candidate has clear space. */
    public static boolean mayPlace(int state, McWorld world, int x, int y, int z) {
        if (state <= 0 || state >= BlockRegistry.STATE_COUNT || world == null
                || y < world.getMinHeight() || y >= world.getMaxHeight()) return false;
        int code = rule(state);
        if (code == ALWAYS) return true;
        if (code == NEVER) return false;
        if (code != CONTEXT) {
            int side = offset(code);
            int neighbor = loaded(world, x + X[side], y + Y[side], z + Z[side]);
            return neighbor >= 0 && accepts(code, neighbor);
        }
        final class Surroundings implements NeighborStates {
            boolean complete = true;
            @Override public int stateAt(int dx, int dy, int dz) {
                int value = loaded(world, x + dx, y + dy, z + dz);
                if (value >= 0) return value;
                complete = false;
                return 0;
            }
        }
        var cells = new Surroundings();
        return context(state, cells, world.getBlockAt(x, y, z)) && cells.complete;
    }

    private static int loaded(McWorld world, int x, int y, int z) {
        if (y < world.getMinHeight() || y >= world.getMaxHeight()) return 0;
        int state = com.mcchajian.rt.NativeBridge.worldStateInDimension(world.dimensionId(), x, y, z);
        return state < BlockRegistry.STATE_COUNT ? state : -1;
    }

    static boolean supported(int state, Object target) {
        if (target instanceof Location location) {
            if (location.getWorld() == null) throw new IllegalArgumentException("Location must have a world");
            target = location.getWorld().getBlockAt(location.getBlockX(), location.getBlockY(), location.getBlockZ());
        }
        if (!(target instanceof Block block)) throw new IllegalArgumentException("Expected a block or location");
        int code = rule(state);
        if (code == ALWAYS) return true;
        if (code == NEVER) return false;
        NeighborStates cells = block instanceof NeighborStates known ? known
                : (x, y, z) -> RegistryBlockData.stateOf(block.getRelative(x, y, z).getBlockData());
        if (code == CONTEXT) return context(state, cells, block);
        return accepts(code, at(cells, offset(code)));
    }

    private static int at(NeighborStates cells, int side) {
        return cells.stateAt(X[side], Y[side], Z[side]);
    }

    private static boolean adjacent(NeighborStates cells, int dy, int profile, boolean want) {
        for (int i = 2; i < 6; ++i) {
            if (accepts(profile, cells.stateAt(X[i], dy, Z[i])) == want) return true;
        }
        return false;
    }

    private static boolean context(int state, NeighborStates cells, Block block) {
        return switch (BlockRegistry.materialOfState(state)) {
            case WHEAT, CARROTS, POTATOES, TORCHFLOWER_CROP, BEETROOTS, PITCHER_CROP ->
                    accepts(CROPS, cells.stateAt(0, -1, 0)) && block.getLightLevel() >= 8;
            case RED_MUSHROOM, BROWN_MUSHROOM -> {
                int floor = cells.stateAt(0, -1, 0);
                yield accepts(MUSHROOM_BRIGHT, floor) || (accepts(MUSHROOM_DARK, floor) && block.getLightLevel() < 13);
            }
            case CACTUS -> accepts(CACTUS_FLOOR, cells.stateAt(0, -1, 0))
                    && accepts(CACTUS_ABOVE, cells.stateAt(0, 1, 0)) && !adjacent(cells, 0, CACTUS_SIDE, false);
            case SUGAR_CANE -> {
                int floor = cells.stateAt(0, -1, 0);
                yield accepts(CANE_DRY, floor) || (accepts(CANE_SOIL, floor) && adjacent(cells, -1, CANE_WATER, true));
            }
            case SCAFFOLDING -> accepts(SCAFFOLD_FLOOR, cells.stateAt(0, -1, 0))
                    || adjacent(cells, 0, SCAFFOLD_SIDE, true);
            case LILY_PAD -> accepts(LILY_FLOOR, cells.stateAt(0, -1, 0)) && accepts(LILY_HERE, cells.stateAt(0, 0, 0));
            case FROGSPAWN -> accepts(FROG_FLOOR, cells.stateAt(0, -1, 0)) && accepts(FROG_HERE, cells.stateAt(0, 0, 0));
            case SPORE_BLOSSOM -> accepts(BLOSSOM_CEILING, cells.stateAt(0, 1, 0))
                    && accepts(BLOSSOM_HERE, cells.stateAt(0, 0, 0));
            case BIG_DRIPLEAF_STEM -> accepts(LEAF_FLOOR, cells.stateAt(0, -1, 0))
                    && accepts(LEAF_ABOVE, cells.stateAt(0, 1, 0));
            case SMALL_DRIPLEAF -> accepts(accepts(SMALL_LEAF_HERE, cells.stateAt(0, 0, 0))
                    ? SMALL_LEAF_WET : SMALL_LEAF_DRY, cells.stateAt(0, -1, 0));
            case TALL_SEAGRASS -> accepts(GRASS_FLOOR, cells.stateAt(0, -1, 0))
                    && accepts(GRASS_HERE, cells.stateAt(0, 0, 0));
            case PALE_HANGING_MOSS -> accepts(MOSS_CEILING, cells.stateAt(0, 1, 0));
            case FIRE -> {
                boolean supported = false;
                for (int i = 0; i < 6 && !supported; ++i) supported = accepts(FIRE[i], at(cells, i));
                yield supported;
            }
            case GLOW_LICHEN, RESIN_CLUMP, SCULK_VEIN -> attached(state, cells);
            case VINE -> vine(state, cells);
            case CHORUS_FLOWER -> chorusFlower(cells);
            case CHORUS_PLANT -> chorusPlant(cells);
            default -> throw new IllegalStateException("Missing support context for state " + state);
        };
    }

    private static boolean attached(int state, NeighborStates cells) {
        var flags = BlockStateCatalog.definition(BlockRegistry.blockOfState(state)).properties(state);
        boolean present = false;
        for (int i = 0; i < 6; ++i) {
            if (!"true".equals(flags.get(FACES[i]))) continue;
            if (!accepts(LICHEN[i], at(cells, i))) return false;
            present = true;
        }
        return present;
    }

    private static boolean vine(int state, NeighborStates cells) {
        var flags = BlockStateCatalog.definition(BlockRegistry.blockOfState(state)).properties(state);
        int above = -1;
        for (int i = 1; i < 6; ++i) {
            if (!"true".equals(flags.get(FACES[i]))) continue;
            if (accepts(VINE[i], at(cells, i))) return true;
            if (i >= 2) {
                if (above < 0) above = cells.stateAt(0, 1, 0);
                if (accepts(HANGING[i], above)) return true;
            }
        }
        return false;
    }

    private static boolean stemBase(int state) {
        Material block = BlockRegistry.materialOfState(state);
        return block == Material.CHORUS_PLANT || block == Material.END_STONE;
    }

    private static boolean chorusFlower(NeighborStates cells) {
        int floor = cells.stateAt(0, -1, 0);
        if (stemBase(floor)) return true;
        if (!BlockRegistry.materialOfState(floor).isAir()) return false;
        int stems = 0;
        for (int i = 2; i < 6; ++i) {
            Material side = BlockRegistry.materialOfState(at(cells, i));
            if (side == Material.CHORUS_PLANT) ++stems;
            else if (!side.isAir()) return false;
        }
        return stems == 1;
    }

    private static boolean chorusPlant(NeighborStates cells) {
        int floor = cells.stateAt(0, -1, 0);
        boolean vertical = !BlockRegistry.materialOfState(floor).isAir()
                && !BlockRegistry.materialOfState(cells.stateAt(0, 1, 0)).isAir();
        for (int i = 2; i < 6; ++i) {
            if (BlockRegistry.materialOfState(at(cells, i)) != Material.CHORUS_PLANT) continue;
            if (vertical) return false;
            if (stemBase(cells.stateAt(X[i], -1, Z[i]))) return true;
        }
        return stemBase(floor);
    }
}
