package io.papermc.paper.configuration;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.craftbukkit.block.data.CraftBlockData;

/**
 * Offline survival oracle. Run against an installed 1.21.11 Paper server in a separate JVM.
 * No server code, data packs, worlds or assets are read by the runtime to answer a query.
 */
public final class BlockSupportApiFixture {
    private static final int UNREAD = -2, CONTEXT = -1;
    private static final int DOWN = 0, UP = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5;
    private static final int HERE = 6, HIGH = 7, NORTH_LOW = 8, SOUTH_LOW = 9, WEST_LOW = 10, EAST_LOW = 11;
    private static final BlockPos ORIGIN = new BlockPos(0, 0, 0);

    // Bootstrap before creating instances. A profile is a position and the bit set of accepted states.
    private final BlockState[] palette = new BlockState[Block.BLOCK_STATE_REGISTRY.size()];
    private final BlockState[] cells = new BlockState[16];
    private final BlockState air = Blocks.AIR.defaultBlockState();
    private final Map<Profile, Integer> profiles = new LinkedHashMap<>();
    private final TreeSet<String> dynamic = new TreeSet<>();
    private final byte[] rules = new byte[palette.length];
    private final byte[] mask = new byte[(palette.length + 7) / 8];
    private int observed, light;
    private boolean scanning;

    private record Profile(int offset, String states) {}

    private static int offset(BlockPos pos) {
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        if (x == 0 && z == 0) {
            return switch (y) {
                case -1 -> DOWN;
                case 0 -> HERE;
                case 1 -> UP;
                case 2 -> HIGH;
                default -> throw new IllegalArgumentException(pos.toString());
            };
        }
        if (Math.abs(x) + Math.abs(z) != 1 || y < -1 || y > 1) throw new IllegalArgumentException(pos.toString());
        return (x < 0 ? WEST : x > 0 ? EAST : z < 0 ? NORTH : SOUTH) + (y == -1 ? 6 : y == 1 ? 10 : 0);
    }

    private BlockState read(BlockPos pos) {
        int slot = offset(pos);
        if (scanning && slot < HERE && (observed == UNREAD || observed == slot)) {
            observed = slot;
        } else if (scanning) {
            observed = CONTEXT;
        }
        return scanning ? sample : cells[slot];
    }

    private BlockState sample;
    private final LevelReader level = (LevelReader) Proxy.newProxyInstance(LevelReader.class.getClassLoader(),
            new Class<?>[] {LevelReader.class}, (proxy, method, args) -> switch (method.getName()) {
                case "getBlockState" -> read((BlockPos) args[0]);
                case "getFluidState" -> read((BlockPos) args[0]).getFluidState();
                case "isEmptyBlock" -> read((BlockPos) args[0]).isAir();
                case "isWaterAt" -> read((BlockPos) args[0]).getFluidState().is(FluidTags.WATER);
                case "getBlockEntity" -> null; // no transient moving-piston tile in a static palette
                case "getRawBrightness" -> {
                    if (scanning) observed = CONTEXT;
                    yield light;
                }
                default -> throw new UnsupportedOperationException(method.toString());
            });

    private BlockSupportApiFixture() {
        if (palette.length != 29671) throw new IllegalStateException("Unexpected palette size " + palette.length);
        for (var state : Block.BLOCK_STATE_REGISTRY) palette[Block.getId(state)] = state;
    }

    private void classify() {
        scanning = true;
        light = 15;
        for (int id = 0; id < palette.length; ++id) {
            var candidate = palette[id];
            observed = UNREAD;
            Arrays.fill(mask, (byte) 0);
            for (int index = 0; index < palette.length; ++index) {
                sample = palette[index];
                boolean survives = candidate.canSurvive(level, ORIGIN);
                if (observed == UNREAD) {
                    rules[id] = (byte) (survives ? 0 : 1);
                    break;
                }
                if (observed == CONTEXT) {
                    dynamic.add(BuiltInRegistries.BLOCK.getKey(candidate.getBlock()).getPath());
                    rules[id] = 2;
                    break;
                }
                if (survives) mask[index >>> 3] |= (byte) (1 << (index & 7));
            }
            if (observed >= 0) {
                int rule = profile(observed);
                if (rule > 255) throw new IllegalStateException("Too many support rules");
                rules[id] = (byte) rule;
            }
        }
        scanning = false;
    }

    private int profile(int offset) {
        var key = new Profile(offset, Base64.getEncoder().encodeToString(mask));
        return profiles.computeIfAbsent(key, unused -> profiles.size() + 3);
    }

    private static BlockState state(String text) {
        return CraftBlockData.newData(null, "minecraft:" + text).getState();
    }

    private void reset() {
        Arrays.fill(cells, air);
        light = 15;
    }

    private final Map<String, Integer> probes = new LinkedHashMap<>();

    /** Hold every other input fixed and observe one candidate against the entire neighbor palette. */
    private void probe(String name, String candidate, int offset) {
        var block = state(candidate);
        Arrays.fill(mask, (byte) 0);
        for (int index = 0; index < palette.length; ++index) {
            cells[offset] = palette[index];
            if (block.canSurvive(level, ORIGIN)) mask[index >>> 3] |= (byte) (1 << (index & 7));
        }
        if (probes.put(name, profile(offset)) != null) throw new IllegalArgumentException(name);
        reset();
    }

    private static final String[] FACES = {"down", "up", "north", "south", "west", "east"};

    private void contexts() {
        reset();
        probe("MUSHROOM_BRIGHT", "brown_mushroom", DOWN);
        light = 0;
        probe("MUSHROOM_DARK", "brown_mushroom", DOWN);
        probe("CROPS", "wheat", DOWN);
        probe("CACTUS_FLOOR", "cactus", DOWN);
        cells[DOWN] = state("sand");
        probe("CACTUS_SIDE", "cactus", NORTH);
        cells[DOWN] = state("sand");
        probe("CACTUS_ABOVE", "cactus", UP);
        probe("CANE_DRY", "sugar_cane", DOWN);
        cells[NORTH_LOW] = state("water");
        probe("CANE_SOIL", "sugar_cane", DOWN);
        cells[DOWN] = state("sand");
        probe("CANE_WATER", "sugar_cane", NORTH_LOW);
        probe("SCAFFOLD_FLOOR", "scaffolding", DOWN);
        probe("SCAFFOLD_SIDE", "scaffolding", NORTH);
        probe("LILY_FLOOR", "lily_pad", DOWN);
        cells[DOWN] = state("water");
        probe("LILY_HERE", "lily_pad", HERE);
        probe("FROG_FLOOR", "frogspawn", DOWN);
        cells[DOWN] = state("water");
        probe("FROG_HERE", "frogspawn", HERE);
        probe("BLOSSOM_CEILING", "spore_blossom", UP);
        cells[UP] = state("stone");
        probe("BLOSSOM_HERE", "spore_blossom", HERE);
        cells[UP] = state("big_dripleaf");
        probe("LEAF_FLOOR", "big_dripleaf_stem", DOWN);
        cells[DOWN] = state("dirt");
        probe("LEAF_ABOVE", "big_dripleaf_stem", UP);
        probe("SMALL_LEAF_DRY", "small_dripleaf", DOWN);
        cells[HERE] = state("water");
        probe("SMALL_LEAF_WET", "small_dripleaf", DOWN);
        cells[DOWN] = state("dirt");
        probe("SMALL_LEAF_HERE", "small_dripleaf", HERE);
        cells[HERE] = state("water");
        probe("GRASS_FLOOR", "tall_seagrass", DOWN);
        cells[DOWN] = state("stone");
        probe("GRASS_HERE", "tall_seagrass", HERE);
        probe("MOSS_CEILING", "pale_hanging_moss", UP);
        cells[UP] = state("pale_hanging_moss");
        probe("MOSS_HIGH", "pale_hanging_moss", HIGH);
        for (int slot = DOWN; slot <= EAST; slot++) {
            String face = FACES[slot];
            String suffix = face.toUpperCase(java.util.Locale.ROOT);
            probe("FIRE_" + suffix, "fire", slot);
            probe("ATTACH_" + suffix, "glow_lichen[" + face + "=true]", slot);
            if (slot == DOWN) continue;
            probe("VINE_" + suffix, "vine[" + face + "=true]", slot);
            if (slot == UP) continue;
            probe("VINE_FROM_" + suffix, "vine[" + face + "=true]", UP);
        }
    }

    private void cases(Path path) throws Exception {
        reset();
        var scenarios = org.astrium.probe.BlockSupportChecks.cases();
        byte[][] answers = new byte[palette.length][(scenarios.size() + 7) / 8];
        for (int index = 0; index < scenarios.size(); ++index) {
            var scenario = scenarios.get(index);
            light = scenario.light();
            for (int slot = 0; slot < cells.length; ++slot) cells[slot] = state(scenario.cells()[slot]);
            for (int candidate = 0; candidate < palette.length; ++candidate) {
                if (palette[candidate].canSurvive(level, ORIGIN)) {
                    answers[candidate][index >>> 3] |= (byte) (1 << (index & 7));
                }
            }
        }
        try (var out = Files.newBufferedWriter(path, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
            for (int id = 0; id < palette.length; ++id) {
                out.write(id + "\t" + Base64.getEncoder().encodeToString(answers[id]) + "\n");
            }
        }
    }

    private void write(Path path) throws Exception {
        try (var out = Files.newBufferedWriter(path, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
            out.write("states\t" + Base64.getEncoder().encodeToString(rules) + "\n");
            out.write("context\t" + String.join(",", dynamic) + "\n");
            for (var row : profiles.entrySet()) {
                out.write("rule\t" + row.getValue() + "\t" + row.getKey().offset + "\t" + row.getKey().states + "\n");
            }
            for (var row : probes.entrySet()) out.write("probe\t" + row.getKey() + "\t" + row.getValue() + "\n");
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || Files.exists(Path.of(args[0])) || Files.exists(Path.of(args[1]))
                || Path.of(args[0]).toAbsolutePath().normalize().equals(Path.of(args[1]).toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("Provide new and distinct profile and scenario TSV paths");
        }
        BlockDataApiFixture.bootstrap();
        var fixture = new BlockSupportApiFixture();
        fixture.classify();
        fixture.contexts();
        fixture.write(Path.of(args[0]));
        fixture.cases(Path.of(args[1]));
    }
}
