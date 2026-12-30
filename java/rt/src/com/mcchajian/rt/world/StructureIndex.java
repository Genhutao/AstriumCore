package com.mcchajian.rt.world;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 1.21.11 structure keys and tags. Native ids follow worldgen_sites.h, append only. */
public final class StructureIndex {
    private StructureIndex() {}

    public static final List<String> IDS = List.of(
            "village_plains", "desert_pyramid", "swamp_hut", "jungle_pyramid",
            "pillager_outpost", "shipwreck_beached", "igloo", "mansion", "trail_ruins",
            "ruined_portal", "monument", "ocean_ruin_cold", "buried_treasure",
            "mineshaft", "stronghold", "trial_chambers", "ancient_city", "fortress",
            "bastion_remnant", "nether_fossil", "end_city");

    private static final Map<String, String> ALIASES = Map.of(
            "jungle_temple", "jungle_pyramid", "woodland_mansion", "mansion",
            "ocean_monument", "monument", "nether_fortress", "fortress");

    public static final Set<String> UNINDEXED = Set.of(
            "village_desert", "village_savanna", "village_snowy", "village_taiga",
            "ocean_ruin_warm", "shipwreck", "ruined_portal_desert", "ruined_portal_jungle",
            "ruined_portal_mountain", "ruined_portal_nether", "ruined_portal_ocean",
            "ruined_portal_swamp", "mineshaft_mesa");

    // Flattened vanilla tags from data/minecraft/tags/worldgen/structure/*.json.
    // A tag is searchable only for members actually produced by this generator.
    public static final Map<String, List<String>> TAGS = Map.ofEntries(
            Map.entry("village", List.of("village_plains", "village_desert", "village_savanna",
                    "village_snowy", "village_taiga")),
            Map.entry("mineshaft", List.of("mineshaft", "mineshaft_mesa")),
            Map.entry("shipwreck", List.of("shipwreck", "shipwreck_beached")),
            Map.entry("ocean_ruin", List.of("ocean_ruin_cold", "ocean_ruin_warm")),
            Map.entry("ruined_portal", List.of("ruined_portal_desert",
                    "ruined_portal_jungle", "ruined_portal_mountain", "ruined_portal_nether",
                    "ruined_portal_ocean", "ruined_portal", "ruined_portal_swamp")),
            Map.entry("dolphin_located", List.of("ocean_ruin_cold", "ocean_ruin_warm",
                    "shipwreck", "shipwreck_beached")),
            Map.entry("eye_of_ender_located", List.of("stronghold")),
            Map.entry("cats_spawn_as_black", List.of("swamp_hut")),
            Map.entry("cats_spawn_in", List.of("swamp_hut")),
            Map.entry("on_treasure_maps", List.of("buried_treasure")),
            Map.entry("on_jungle_explorer_maps", List.of("jungle_pyramid")),
            Map.entry("on_ocean_explorer_maps", List.of("monument")),
            Map.entry("on_swamp_explorer_maps", List.of("swamp_hut")),
            Map.entry("on_woodland_explorer_maps", List.of("mansion")),
            Map.entry("on_trial_chambers_maps", List.of("trial_chambers")),
            Map.entry("on_desert_village_maps", List.of("village_desert")),
            Map.entry("on_plains_village_maps", List.of("village_plains")),
            Map.entry("on_savanna_village_maps", List.of("village_savanna")),
            Map.entry("on_snowy_village_maps", List.of("village_snowy")),
            Map.entry("on_taiga_village_maps", List.of("village_taiga")));

    public static final List<String> NAMES = IDS.stream().map(s -> "minecraft:" + s).toList();
    public static final List<String> TAG_NAMES = TAGS.entrySet().stream()
            .filter(e -> e.getValue().stream().anyMatch(IDS::contains))
            .map(e -> "#minecraft:" + e.getKey()).sorted().toList();

    public static String bare(String raw) {
        String key = raw.toLowerCase(Locale.ROOT);
        if (key.startsWith("#")) key = key.substring(1);
        return key.startsWith("minecraft:") ? key.substring("minecraft:".length()) : key;
    }

    public static int kind(String key) {
        return IDS.indexOf(ALIASES.getOrDefault(key, key));
    }

    public static String display(String key) {
        // Preserve existing responses for previously supported aliases.
        return "minecraft:" + ("nether_fortress".equals(key) ? "fortress" : key);
    }
}
