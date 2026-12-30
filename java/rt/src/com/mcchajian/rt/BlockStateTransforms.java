package com.mcchajian.rt;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Block orientation rules shared by structure placement and Bukkit BlockData.
 * Operations are checked over every registered state in blockdata_probe.py. */
public final class BlockStateTransforms {
    private BlockStateTransforms() {}

    private static final int LEFT_RIGHT = 1;
    private static final int FRONT_BACK = 2;
    private static final String[] DIRECTIONS = {"north", "east", "south", "west"};
    private static final AtomicReferenceArray<AtomicIntegerArray> CACHE = new AtomicReferenceArray<>(5);

    /** Mirror first (1 swaps north/south, 2 east/west), then rotate clockwise by quarter turns. */
    public static int transform(int state, int turns, int mirror) {
        if (turns < 0 || turns > 3 || mirror < 0 || mirror > 2) throw new IllegalArgumentException("Bad transform");
        if (mirror != 0) state = step(state, 0, mirror);
        return turns == 0 ? state : step(state, turns, 0);
    }

    private static int step(int state, int turns, int mirror) {
        int kind = mirror == 0 ? turns - 1 : mirror + 2;
        AtomicIntegerArray cache = CACHE.get(kind);
        if (cache == null) {
            CACHE.compareAndSet(kind, null, new AtomicIntegerArray(BlockRegistry.STATE_COUNT));
            cache = CACHE.get(kind);
        }
        int encoded = cache.get(state);
        if (encoded != 0) return encoded - 1;
        var definition = BlockStateCatalog.definition(BlockRegistry.blockOfState(state));
        var original = definition.properties(state);
        String name = BlockRegistry.materialOfState(state).name().toLowerCase(Locale.ROOT);
        var moved = properties(name, original, turns, mirror);
        int result = (moved == original || moved.equals(original)) ? state : definition.with(state, moved);
        cache.set(state, result + 1);
        return result;
    }

    /** Property-only fallback for custom template entries that have no Bukkit Material. */
    public static Map<String, String> properties(String name, Map<String, String> original, int turns, int mirror) {
        if (original.isEmpty() || (turns == 0 && mirror == 0)) return original;
        if ("fire".equals(name) || "chorus_plant".equals(name)) return original;
        if ("anvil".equals(name) || "chipped_anvil".equals(name) || "damaged_anvil".equals(name)) mirror = 0;
        if (turns == 0 && mirror == 0) return original;
        var result = new LinkedHashMap<String, String>();
        for (var entry : original.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            switch (key) {
                case "north", "east", "south", "west" -> key = direction(key, turns, mirror);
                case "facing" -> value = direction(value, turns, mirror);
                case "orientation" -> {
                    int split = value.indexOf('_');
                    if (split > 0) value = direction(value.substring(0, split), turns, mirror) + "_"
                            + direction(value.substring(split + 1), turns, mirror);
                }
                case "axis" -> {
                    if ((turns & 1) != 0) value = switch (value) { case "x" -> "z"; case "z" -> "x"; default -> value; };
                }
                case "rotation" -> {
                    try {
                        int r = Integer.parseInt(value);
                        if (mirror == LEFT_RIGHT) r = 8 - r;
                        if (mirror == FRONT_BACK) r = -r;
                        value = Integer.toString((r + 4 * turns) & 15);
                    } catch (NumberFormatException custom) {
                        // A custom property sharing this name may use a different representation.
                    }
                }
                case "hinge" -> {
                    if (mirror != 0) value = switch (value) { case "left" -> "right"; case "right" -> "left"; default -> value; };
                }
                case "shape" -> {
                    if (name.equals("rail") || name.endsWith("_rail")) value = rail(value, turns, mirror);
                    else if (mirror != 0) value = stair(value, original.get("facing"), mirror);
                }
                default -> { }
            }
            result.put(key, value);
        }
        return result;
    }

    private static String direction(String value, int turns, int mirror) {
        int index = switch (value) {
            case "north" -> 0;
            case "east" -> 1;
            case "south" -> 2;
            case "west" -> 3;
            default -> -1;
        };
        if (index < 0) return value;
        if (mirror == LEFT_RIGHT) index = 2 - index;
        if (mirror == FRONT_BACK) index = -index;
        return DIRECTIONS[(index + turns) & 3];
    }

    private static String stair(String shape, String facing, int mirror) {
        if (facing == null || facing.equals(direction(facing, 0, mirror))) return shape;
        return switch (shape) {
            case "outer_left" -> "outer_right";
            case "outer_right" -> "outer_left";
            case "inner_left" -> mirror == LEFT_RIGHT ? "inner_right" : shape;
            case "inner_right" -> mirror == LEFT_RIGHT ? "inner_left" : shape;
            default -> shape;
        };
    }

    private static String rail(String value, int turns, int mirror) {
        if (value.equals("north_south")) return (turns & 1) == 0 ? value : "east_west";
        if (value.equals("east_west")) return (turns & 1) == 0 ? value : "north_south";
        if (value.startsWith("ascending_")) return "ascending_" + direction(value.substring(10), turns, mirror);
        int split = value.indexOf('_');
        if (split < 1) return value;
        String first = direction(value.substring(0, split), turns, mirror);
        String second = direction(value.substring(split + 1), turns, mirror);
        return first.equals("north") || first.equals("south") ? first + "_" + second : second + "_" + first;
    }
}
