package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Detached copy, including the biome palette. No mutable arrays, live chunk
 * references, or thread-affine world queries escape into a plugin worker.
 */
final class McChunkSnapshot implements ChunkSnapshot {
    private static final int BIOME = 1, LIGHT = 2;
    private final String name;
    private final int cx, cz, minY, maxY, seaLevel;
    private final long fullTime;
    private final boolean sky, light, empty;
    private final short[] cells;
    private final BitSet present = new BitSet();
    private final int populated;
    private final short[] heights;
    private final Biome[] palette;
    private final int biomeOffset, lightOffset;

    static McChunkSnapshot capture(McChunk chunk, boolean height, boolean biomes, boolean light) {
        return new McChunkSnapshot(chunk.getWorld(), chunk.getX(), chunk.getZ(), height, biomes, light, false);
    }

    static ChunkSnapshot empty(McWorld world, int x, int z, boolean biomes) {
        return new McChunkSnapshot(world, x, z, true, biomes, true, true);
    }

    private static final class Height {
        static final byte[] FLAGS = NativeBridge.worldHeightFlags();
    }

    private McChunkSnapshot(McWorld world, int x, int z, boolean height,
                            boolean biomes, boolean light, boolean empty) {
        name = world.getName();
        cx = x;
        cz = z;
        minY = world.getMinHeight();
        maxY = world.getMaxHeight();
        seaLevel = world.getSeaLevel();
        fullTime = world.getFullTime();
        sky = world.dimensionId() == 0;
        this.light = light;
        this.empty = empty;
        final int blocks = (maxY - minY) * 256;
        biomeOffset = blocks;
        lightOffset = blocks + (biomes ? blocks / 64 : 0);
        if (!empty || biomes) {
            if (!world.isChunkLoaded(cx, cz)) world.loadChunk(cx, cz);
            final int options = (biomes ? BIOME : 0) | (light && !empty ? LIGHT : 0);
            cells = NativeBridge.worldChunkSnapshot(world.dimensionId(), x, z, options);
            final int expected = lightOffset + (light && !empty ? blocks / 4 * (sky ? 2 : 1) : 0);
            if (cells == null || cells.length != expected) {
                throw new IllegalStateException("Incomplete snapshot of " + name + " chunk " + cx + "," + cz);
            }
        } else {
            cells = new short[0];
        }

        if (biomes) {
            palette = new Biome[256];
            for (int i = biomeOffset; i < lightOffset; ++i) {
                final int id = cells[i];
                if (id < 0 || id >= palette.length || palette[id] != null) continue;
                final String key = NativeBridge.worldBiomeWireKey(id);
                if (key != null && !key.isEmpty()) palette[id] = McBiome.byKey(key);
            }
        } else {
            palette = null;
        }
        heights = height ? new short[256] : null;
        if (height) Arrays.fill(heights, (short) (minY - 1));
        int sections = 0;
        if (empty) {
            present.set(0);
        } else {
            final byte[] flags = Height.FLAGS;
            for (int i = 0; i < blocks; ++i) {
                final int state = cells[i] & 65535;
                present.set(state);
                if ((flags[state] & 1) == 0) continue;
                sections |= 1 << (i >>> 12);
                if (height && (flags[state] & 2) != 0) heights[i & 255] = (short) (minY + (i >>> 8));
            }
        }
        populated = sections;
    }

    @Override public int getX() { return cx; }
    @Override public int getZ() { return cz; }
    @Override public String getWorldName() { return name; }
    @Override public long getCaptureFullTime() { return fullTime; }

    static void checkPosition(int x, int y, int z, int min, int max) {
        if ((x | z) < 0 || (x | z) >= 16 || y < min || y >= max) {
            throw new IllegalArgumentException("Invalid chunk coordinate " + x + "," + y + "," + z);
        }
    }
    private int index(int x, int y, int z) {
        checkPosition(x, y, z, minY, maxY);
        return (y - minY) * 256 + z * 16 + x;
    }
    private int stateAt(int x, int y, int z) {
        int i = index(x, y, z);
        return empty ? 0 : cells[i] & 65535;
    }
    @Override public Material getBlockType(int x, int y, int z) {
        return BukkitBridge.materialOfState(stateAt(x, y, z));
    }
    @Override public BlockData getBlockData(int x, int y, int z) {
        return BukkitBridge.blockDataOf(stateAt(x, y, z));
    }
    @Override public int getData(int x, int y, int z) {
        throw new UnsupportedOperationException("Legacy numerical block data is unavailable");
    }

    private int nibble(int i, int base) {
        return (cells[base + (i >>> 2)] >>> ((i & 3) * 4)) & 15;
    }
    @Override public int getBlockSkyLight(int x, int y, int z) {
        if (!light) throw new IllegalStateException("Snapshot excludes light");
        int i = index(x, y, z);
        if (!sky) return 0;
        return empty ? 15 : nibble(i, lightOffset + biomeOffset / 4);
    }
    @Override public int getBlockEmittedLight(int x, int y, int z) {
        if (!light) throw new IllegalStateException("Snapshot excludes light");
        int i = index(x, y, z);
        return empty ? 0 : nibble(i, lightOffset);
    }

    @Override public int getHighestBlockYAt(int x, int z) {
        if (heights == null) throw new IllegalStateException("Snapshot excludes heightmap");
        return heights[index(x, minY, z)];
    }
    @Override public boolean isSectionEmpty(int section) {
        Objects.checkIndex(section, (maxY - minY) / 16);
        return (populated & (1 << section)) == 0;
    }
    @Override public Biome getBiome(int x, int z) { return getBiome(x, 0, z); }
    @Override public Biome getBiome(int x, int y, int z) {
        if (palette == null) throw new IllegalStateException("Snapshot excludes biomes");
        checkPosition(x, y, z, minY, maxY);
        final int id = cells[biomeOffset + ((y - minY) >>> 2) * 16 + (z & 12) + (x >>> 2)];
        if (id < 0 || id >= palette.length || palette[id] == null) {
            throw new IllegalStateException("No stored biome at " + x + "," + y + "," + z);
        }
        return palette[id];
    }
    @Override public double getRawBiomeTemperature(int x, int z) { return getRawBiomeTemperature(x, 0, z); }
    @Override public double getRawBiomeTemperature(int x, int y, int z) {
        return BiomeClimate.temperature(getBiome(x, y, z), cx * 16 + x, y, cz * 16 + z, seaLevel);
    }

    @Override public boolean contains(BlockData data) {
        return present.get(BukkitBridge.stateOfData(data));
    }
    @Override public boolean contains(Biome biome) {
        Objects.requireNonNull(biome, "biome");
        if (palette == null) throw new IllegalStateException("Snapshot excludes biomes");
        for (Biome entry : palette) if (biome.equals(entry)) return true;
        return false;
    }

    Collection<BlockState> tiles(McChunk chunk, Predicate<? super Block> filter, boolean snapshot) {
        final var values = new ArrayList<BlockState>();
        final BitSet states = new BitSet();
        for (int id = present.nextSetBit(1); id >= 0; id = present.nextSetBit(id + 1)) {
            if (hasTile(BukkitBridge.materialOfState(id).name())) states.set(id);
        }
        if (states.isEmpty()) return values;
        for (int i = 0; i < biomeOffset; ++i) {
            int id = cells[i] & 65535;
            if (!states.get(id)) continue;
            Block block = chunk.getBlock(i & 15, minY + (i >>> 8), (i >>> 4) & 15);
            if (!filter.test(block)) continue;
            var kind = BukkitBridge.materialOfState(id);
            if (!snapshot || kind == org.bukkit.Material.END_GATEWAY || kind == org.bukkit.Material.SPAWNER) {
                values.add(block.getState(snapshot));
            } else {
                values.add(new McBlockState(chunk.getWorld(), block.getX(), block.getY(), block.getZ(), id));
            }
        }
        return values;
    }

    // Registry families supporting block entities. Detect from captured states
    // so a new or removed tile is visible before the next region save.
    private static boolean hasTile(String name) {
        return switch (name) {
            case "BARREL", "BEACON", "BEEHIVE", "BEE_NEST", "BELL", "BLAST_FURNACE", "BREWING_STAND",
                 "CALIBRATED_SCULK_SENSOR", "CAMPFIRE", "CHAIN_COMMAND_BLOCK", "CHEST", "CHISELED_BOOKSHELF",
                 "COMMAND_BLOCK", "COMPARATOR", "CONDUIT", "CRAFTER", "CREAKING_HEART", "DAYLIGHT_DETECTOR",
                 "DECORATED_POT", "DISPENSER", "DROPPER", "ENCHANTING_TABLE", "END_GATEWAY", "END_PORTAL",
                 "FURNACE", "HOPPER", "JIGSAW", "JUKEBOX", "LECTERN", "MOVING_PISTON", "REPEATING_COMMAND_BLOCK",
                 "SCULK_CATALYST", "SCULK_SENSOR", "SCULK_SHRIEKER", "SHULKER_BOX", "SMOKER", "SOUL_CAMPFIRE",
                 "SPAWNER", "STRUCTURE_BLOCK", "SUSPICIOUS_GRAVEL", "SUSPICIOUS_SAND", "TEST_BLOCK",
                 "TEST_INSTANCE_BLOCK", "TRIAL_SPAWNER", "VAULT" -> true;
            default -> name.endsWith("_SIGN") || name.endsWith("_BANNER") || name.endsWith("_BED")
                    || name.endsWith("_SHELF") || name.endsWith("_SHULKER_BOX") || name.endsWith("_CHEST")
                    || name.endsWith("_SKULL") || (name.endsWith("_HEAD") && !name.equals("PISTON_HEAD"))
                    || name.endsWith("_GOLEM_STATUE");
        };
    }
}
