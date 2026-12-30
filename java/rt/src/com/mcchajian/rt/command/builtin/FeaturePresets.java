package com.mcchajian.rt.command.builtin;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import com.mcchajian.rt.command.builtin.BlockStates.Resolved;
import com.mcchajian.rt.command.builtin.FeaturePlan.Feature;
import com.mcchajian.rt.command.builtin.FeaturePlan.Provider;
import com.mcchajian.rt.command.builtin.FeaturePlan.Range;
import com.mcchajian.rt.command.builtin.FeaturePlan.Target;
import com.mcchajian.rt.command.builtin.FeaturePlan.Tree;

import static com.mcchajian.rt.command.builtin.ConfiguredFeatures.constant;

/**
 * Small, explicit 1.21.11 fallback catalogue. World packs and mods always take precedence.
 * No worldgen archives are required. Only resolve states for the selected preset so completion
 * works without an attached world, and unavailable blocks on older hosts fail explicitly.
 */
final class FeaturePresets {
    private FeaturePresets() {}

    private static final Set<String> STONE = names("stone", "granite", "diorite", "andesite");
    private static final Set<String> DEEP = names("deepslate", "tuff");
    private static final Set<String> BASE = names("stone", "granite", "diorite", "andesite", "deepslate", "tuff");
    private static final Set<String> NETHER = names("netherrack", "basalt", "blackstone");
    static final Set<String> ROCK_GROUND = names("stone", "granite", "diorite", "andesite", "deepslate",
            "tuff", "netherrack", "basalt", "blackstone", "grass_block", "dirt", "coarse_dirt",
            "podzol", "rooted_dirt", "mycelium", "moss_block", "pale_moss_block", "mud", "sand",
            "red_sand", "gravel", "clay", "sandstone", "red_sandstone", "end_stone", "calcite");
    private static final Map<String, Supplier<Feature>> PRESETS = build();

    private static Set<String> names(String... names) {
        return java.util.Arrays.stream(names).map(name -> "minecraft:" + name).collect(Collectors.toUnmodifiableSet());
    }

    static Set<String> tag(String key) {
        return switch (key) {
            case "minecraft:stone_ore_replaceables" -> STONE;
            case "minecraft:deepslate_ore_replaceables" -> DEEP;
            case "minecraft:base_stone_overworld" -> BASE;
            case "minecraft:base_stone_nether" -> NETHER;
            default -> throw new IllegalArgumentException("Unsupported feature target tag: " + key);
        };
    }

    static Set<String> ids() {
        return PRESETS.keySet();
    }

    static Feature resolve(String id) {
        Supplier<Feature> factory = PRESETS.get(id);
        if (factory == null) throw new IllegalArgumentException("There is no feature with id \"" + id + "\"");
        return factory.get();
    }

    private static Map<String, Supplier<Feature>> build() {
        Map<String, Supplier<Feature>> map = new HashMap<>();
        map.put("oak", () -> tree("oak", 4, 2, 0, "blob", new Range(3, 3), new Range(2, 2), new Range(0, 0)));
        map.put("birch", () -> tree("birch", 5, 2, 0, "blob", new Range(3, 3), new Range(2, 2), new Range(0, 0)));
        map.put("pine", () -> tree("spruce", 6, 4, 0, "pine", new Range(3, 4), new Range(1, 1), new Range(1, 1)));
        map.put("spruce", () -> tree("spruce", 5, 2, 1, "spruce", new Range(1, 2), new Range(2, 3), new Range(0, 2)));
        map.put("pile_hay", () -> pile(ConfiguredFeatures.rotated(BlockStates.resolve("hay_block"))));
        map.put("pile_melon", () -> pile(constant("melon")));
        map.put("pile_ice", () -> pile(weighted(new int[]{1, 5}, "blue_ice", "packed_ice")));
        map.put("pile_pumpkin", () -> pile(weighted(new int[]{19, 1}, "pumpkin", "jack_o_lantern")));
        map.put("pile_snow", () -> pile(constant("snow[layers=1]")));
        map.put("single_piece_of_grass", () -> simple(constant("short_grass")));
        map.put("spore_blossom", () -> simple(constant("spore_blossom")));
        map.put("moss_vegetation", () -> simple(weighted(new int[]{4, 7, 25, 50, 10},
                "flowering_azalea", "azalea", "moss_carpet", "short_grass", "tall_grass")));
        map.put("pale_moss_vegetation", () -> simple(weighted(new int[]{25, 25, 10},
                "pale_moss_carpet", "short_grass", "tall_grass")));
        map.put("patch_grass", () -> patch("short_grass", 32));
        map.put("patch_tall_grass", () -> patch("tall_grass", 96));
        map.put("forest_rock", () -> {
            Resolved rock = BlockStates.resolve("mossy_cobblestone");
            return (plan, at) -> plan.rock(at, rock, ROCK_GROUND);
        });
        mineral(map, "coal", "coal", 17, 0);
        mineral(map, "coal_buried", "coal", 17, 0.5);
        mineral(map, "copper_large", "copper", 20, 0);
        mineral(map, "copper_small", "copper", 10, 0);
        mineral(map, "iron", "iron", 9, 0);
        mineral(map, "iron_small", "iron", 4, 0);
        mineral(map, "gold", "gold", 9, 0);
        mineral(map, "gold_buried", "gold", 9, 0.5);
        mineral(map, "lapis", "lapis", 7, 0);
        mineral(map, "lapis_buried", "lapis", 7, 1);
        mineral(map, "redstone", "redstone", 8, 0);
        mineral(map, "emerald", "emerald", 3, 0);
        mineral(map, "diamond_small", "diamond", 4, 0.5);
        mineral(map, "diamond_medium", "diamond", 8, 0.5);
        mineral(map, "diamond_large", "diamond", 12, 0.7);
        mineral(map, "diamond_buried", "diamond", 8, 1);
        map.put("ore_infested", () -> ore(9, 0, List.of(new Target(STONE, BlockStates.resolve("infested_stone")),
                new Target(DEEP, BlockStates.resolve("infested_deepslate")))));
        for (String block : List.of("dirt", "gravel", "clay", "granite", "diorite", "andesite", "tuff")) {
            int size = switch (block) {
                case "dirt", "gravel", "clay" -> 33;
                default -> 64;
            };
            map.put("ore_" + block, () -> ore(size, 0, List.of(new Target(BASE, BlockStates.resolve(block)))));
        }
        nether(map, "nether_gold", "nether_gold_ore", 10);
        nether(map, "quartz", "nether_quartz_ore", 14);
        nether(map, "magma", "magma_block", 33);
        nether(map, "soul_sand", "soul_sand", 12);
        nether(map, "blackstone", "blackstone", 33);
        nether(map, "gravel_nether", "gravel", 33);
        Map<String, Supplier<Feature>> result = new HashMap<>();
        map.forEach((name, feature) -> result.put("minecraft:" + name, feature));
        return Map.copyOf(result);
    }

    private static void mineral(Map<String, Supplier<Feature>> map, String name, String element,
                                int size, double discard) {
        map.put("ore_" + name, () -> ore(size, discard, List.of(
                new Target(STONE, BlockStates.resolve(element + "_ore")),
                new Target(DEEP, BlockStates.resolve("deepslate_" + element + "_ore")))));
    }

    private static void nether(Map<String, Supplier<Feature>> map, String name, String material, int size) {
        map.put("ore_" + name, () -> ore(size, 0, List.of(
                new Target(Set.of("minecraft:netherrack"), BlockStates.resolve(material)))));
    }

    private static Feature ore(int size, double discard, List<Target> targets) {
        return (plan, at) -> plan.ore(at, size, discard, targets);
    }

    private static Provider weighted(int[] weights, String... names) {
        Resolved[] blocks = new Resolved[names.length];
        for (int i = 0; i < names.length; i++) blocks[i] = BlockStates.resolve(names[i]);
        return ConfiguredFeatures.weighted(blocks, weights);
    }

    private static Feature tree(String species, int base, int first, int second, String shape,
                                Range height, Range radius, Range offset) {
        int clearance = "blob".equals(shape) ? 1 : 2;
        Tree tree = new Tree(constant(species + "_log[axis=y]"), constant(species + "_leaves"),
                constant("dirt"), false, base, first, second, shape + "_foliage_placer",
                height, radius, offset, clearance, 0, clearance, true);
        return (plan, at) -> plan.tree(at, tree);
    }

    private static Feature simple(Provider provider) {
        return (plan, at) -> plan.simple(at, provider);
    }

    private static Feature pile(Provider provider) {
        return (plan, at) -> plan.pile(at, provider);
    }

    private static Feature patch(String material, int tries) {
        Feature block = simple(constant(material));
        return (plan, at) -> plan.patch(at, block, tries, 7, 3);
    }
}
