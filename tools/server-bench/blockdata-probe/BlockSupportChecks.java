package org.astrium.probe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Independent mixed neighborhoods shared by the standalone reference process and the test plugin. */
public final class BlockSupportChecks {
    private BlockSupportChecks() {}
    private static final int BELOW = 0, ABOVE = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5;
    private static final int HERE = 6, HIGH = 7, NORTH_LOW = 8;
    public static final int COUNT = 256;

    public record Scenario(int light, String[] cells) {}

    public static int slot(int x, int y, int z) {
        if (x == 0 && z == 0) {
            return switch (y) {
                case -1 -> BELOW;
                case 0 -> HERE;
                case 1 -> ABOVE;
                case 2 -> HIGH;
                default -> throw new IllegalArgumentException("Unknown vertical offset " + y);
            };
        }
        if (Math.abs(x) + Math.abs(z) != 1 || y < -1 || y > 1) throw new IllegalArgumentException("Unknown offset");
        int side = x < 0 ? WEST : x > 0 ? EAST : z < 0 ? NORTH : SOUTH;
        return side + (y == -1 ? 6 : y == 1 ? 10 : 0);
    }

    private static void add(List<Scenario> cases, int light, Object... settings) {
        String[] blocks = new String[16];
        Arrays.fill(blocks, "air");
        for (int i = 0; i < settings.length; i += 2) blocks[(int) settings[i]] = (String) settings[i + 1];
        cases.add(new Scenario(light, blocks));
    }

    public static List<Scenario> cases() {
        var result = new ArrayList<Scenario>();
        add(result, 15);
        for (String base : List.of("stone", "glass", "oak_log", "oak_leaves", "dirt", "grass_block", "sand",
                "red_sand", "cactus", "soul_sand", "end_stone", "stone_slab", "stone_slab[type=top]",
                "farmland", "coarse_dirt", "podzol", "clay", "mud", "moss_block", "mycelium", "warped_nylium",
                "oak_fence", "cobblestone_wall", "sugar_cane", "water", "water[level=5]", "bubble_column",
                "oak_slab[waterlogged=true]", "lava", "packed_ice", "ice", "blue_ice", "frosted_ice", "hopper",
                "chorus_plant", "scaffolding[distance=6]", "scaffolding", "snow[layers=8]", "oak_door", "tall_grass",
                "pitcher_crop[age=3]", "big_dripleaf_stem", "tall_seagrass", "sunflower", "moving_piston")) {
            add(result, 15, BELOW, base);
        }
        for (int light = 0; light < 16; ++light) {
            add(result, light, BELOW, "farmland");
            add(result, light, BELOW, "stone", HERE, "air");
        }
        for (int side = BELOW; side <= EAST; side++) {
            add(result, 10, side, "stone");
            add(result, 10, side, "oak_leaves");
            add(result, 10, side, "glass");
            add(result, 10, side, "stone_stairs[facing=east,half=top]");
            add(result, 10, side, "stone_slab");
            add(result, 10, side, "stone_slab[type=top]");
        }
        for (String water : List.of("air", "water", "water[level=7]", "water[level=8]", "frosted_ice",
                "lava", "bubble_column", "oak_slab[waterlogged=true]")) {
            add(result, 15, HERE, water, BELOW, "stone", ABOVE, "stone");
            add(result, 15, HERE, water, BELOW, "dirt", NORTH_LOW, water);
            add(result, 15, HERE, water, BELOW, "clay");
            add(result, 15, HERE, water, BELOW, "water");
            add(result, 15, BELOW, "sand", EAST, water);
            add(result, 15, BELOW, "sand", ABOVE, water);
        }
        add(result, 15, ABOVE, "pale_hanging_moss[tip=false]", HIGH, "stone");
        add(result, 15, ABOVE, "pale_hanging_moss[tip=true]");
        add(result, 15, ABOVE, "big_dripleaf", BELOW, "clay");
        add(result, 15, ABOVE, "big_dripleaf_stem", BELOW, "big_dripleaf_stem");
        add(result, 15, BELOW, "farmland", ABOVE, "pitcher_crop[half=upper,age=4]");
        add(result, 15, BELOW, "cactus", EAST, "stone");
        for (String side : List.of("north", "east", "south", "west")) {
            add(result, 15, ABOVE, "vine[" + side + "=true]");
            add(result, 15, NORTH, "scaffolding[distance=5]", ABOVE, "vine[" + side + "=true]");
        }
        for (int i = NORTH; i <= EAST; ++i) {
            add(result, 15, i, "scaffolding[distance=6]");
            add(result, 15, i, "scaffolding[distance=5]");
            add(result, 15, i, "chorus_plant");
            add(result, 15, i, "chorus_plant", i + 6, "end_stone");
            add(result, 15, i, "chorus_plant", i + 6, "chorus_plant", BELOW, "stone");
            add(result, 15, i, "chorus_plant", i + 6, "end_stone", BELOW, "end_stone", ABOVE, "stone");
        }
        var pool = List.of("air", "air", "air", "cave_air", "stone", "dirt", "water", "stone_slab",
                "sand", "water[level=4]", "oak_stairs", "lava", "clay", "end_stone", "chorus_plant",
                "scaffolding[distance=4]", "oak_button", "sculk_sensor", "oak_log", "glass",
                "stone_slab[type=top]", "moss_block", "farmland", "magenta_wool", "vine[north=true]");
        var random = new Random(774);
        while (result.size() < COUNT) {
            String[] cells = new String[16];
            for (int i = 0; i < cells.length; ++i) cells[i] = pool.get(random.nextInt(pool.size()));
            result.add(new Scenario(random.nextInt(16), cells));
        }
        if (result.size() != COUNT) throw new IllegalStateException("Too many support cases");
        return List.copyOf(result);
    }
}
