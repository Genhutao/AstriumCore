package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 群系标签表（vanilla 1.21.11 data/minecraft/tags/worldgen/biome/*.json）。
 *
 * <p>由 {@code tools/codegen/gen-biome-tags.py} 从 vanilla server jar 生成并提交；运行时不依赖 jar。
 * 共 68 个 tag、65 个不同群系成员；所有 {@code #} 引用已在生成期递归展开并保序去重。
 * 键为完整 tag id（如 {@code minecraft:is_forest}），值为群系 key 列表（如 {@code minecraft:forest}）。
 */
public final class BiomeTags {
    private static final Map<String, List<String>> TAGS;

    static {
        final Map<String, List<String>> m = new LinkedHashMap<String, List<String>>();
        m.put("minecraft:allows_surface_slime_spawns", split("minecraft:swamp,minecraft:mangrove_swamp"));
        m.put("minecraft:allows_tropical_fish_spawns_at_any_height", split("minecraft:lush_caves"));
        m.put("minecraft:has_structure/ancient_city", split("minecraft:deep_dark"));
        m.put("minecraft:has_structure/bastion_remnant", split(
                "minecraft:crimson_forest,minecraft:nether_wastes,minecraft:soul_sand_valley,minecraft:warped_for" +
                "est"));
        m.put("minecraft:has_structure/buried_treasure", split("minecraft:beach,minecraft:snowy_beach"));
        m.put("minecraft:has_structure/desert_pyramid", split("minecraft:desert"));
        m.put("minecraft:has_structure/end_city", split("minecraft:end_highlands,minecraft:end_midlands"));
        m.put("minecraft:has_structure/igloo", split("minecraft:snowy_taiga,minecraft:snowy_plains,minecraft:snowy_slopes"));
        m.put("minecraft:has_structure/jungle_temple", split("minecraft:bamboo_jungle,minecraft:jungle"));
        m.put("minecraft:has_structure/mineshaft", split(
                "minecraft:deep_frozen_ocean,minecraft:deep_cold_ocean,minecraft:deep_ocean,minecraft:deep_lukewa" +
                "rm_ocean,minecraft:frozen_ocean,minecraft:ocean,minecraft:cold_ocean,minecraft:lukewarm_ocean,mi" +
                "necraft:warm_ocean,minecraft:river,minecraft:frozen_river,minecraft:beach,minecraft:snowy_beach," +
                "minecraft:meadow,minecraft:frozen_peaks,minecraft:jagged_peaks,minecraft:stony_peaks,minecraft:s" +
                "nowy_slopes,minecraft:cherry_grove,minecraft:windswept_hills,minecraft:windswept_forest,minecraf" +
                "t:windswept_gravelly_hills,minecraft:taiga,minecraft:snowy_taiga,minecraft:old_growth_pine_taiga" +
                ",minecraft:old_growth_spruce_taiga,minecraft:bamboo_jungle,minecraft:jungle,minecraft:sparse_jun" +
                "gle,minecraft:forest,minecraft:flower_forest,minecraft:birch_forest,minecraft:old_growth_birch_f" +
                "orest,minecraft:dark_forest,minecraft:pale_garden,minecraft:grove,minecraft:stony_shore,minecraf" +
                "t:mushroom_fields,minecraft:ice_spikes,minecraft:windswept_savanna,minecraft:desert,minecraft:sa" +
                "vanna,minecraft:snowy_plains,minecraft:plains,minecraft:sunflower_plains,minecraft:swamp,minecra" +
                "ft:mangrove_swamp,minecraft:savanna_plateau,minecraft:dripstone_caves,minecraft:lush_caves"));
        m.put("minecraft:has_structure/mineshaft_mesa", split("minecraft:badlands,minecraft:eroded_badlands,minecraft:wooded_badlands"));
        m.put("minecraft:has_structure/nether_fortress", split(
                "minecraft:nether_wastes,minecraft:soul_sand_valley,minecraft:crimson_forest,minecraft:warped_for" +
                "est,minecraft:basalt_deltas"));
        m.put("minecraft:has_structure/nether_fossil", split("minecraft:soul_sand_valley"));
        m.put("minecraft:has_structure/ocean_monument", split(
                "minecraft:deep_frozen_ocean,minecraft:deep_cold_ocean,minecraft:deep_ocean,minecraft:deep_lukewa" +
                "rm_ocean"));
        m.put("minecraft:has_structure/ocean_ruin_cold", split(
                "minecraft:frozen_ocean,minecraft:cold_ocean,minecraft:ocean,minecraft:deep_frozen_ocean,minecraf" +
                "t:deep_cold_ocean,minecraft:deep_ocean"));
        m.put("minecraft:has_structure/ocean_ruin_warm", split("minecraft:lukewarm_ocean,minecraft:warm_ocean,minecraft:deep_lukewarm_ocean"));
        m.put("minecraft:has_structure/pillager_outpost", split(
                "minecraft:desert,minecraft:plains,minecraft:savanna,minecraft:snowy_plains,minecraft:taiga,minec" +
                "raft:meadow,minecraft:frozen_peaks,minecraft:jagged_peaks,minecraft:stony_peaks,minecraft:snowy_" +
                "slopes,minecraft:cherry_grove,minecraft:grove"));
        m.put("minecraft:has_structure/ruined_portal_desert", split("minecraft:desert"));
        m.put("minecraft:has_structure/ruined_portal_jungle", split("minecraft:bamboo_jungle,minecraft:jungle,minecraft:sparse_jungle"));
        m.put("minecraft:has_structure/ruined_portal_mountain", split(
                "minecraft:badlands,minecraft:eroded_badlands,minecraft:wooded_badlands,minecraft:windswept_hills" +
                ",minecraft:windswept_forest,minecraft:windswept_gravelly_hills,minecraft:savanna_plateau,minecra" +
                "ft:windswept_savanna,minecraft:stony_shore,minecraft:meadow,minecraft:frozen_peaks,minecraft:jag" +
                "ged_peaks,minecraft:stony_peaks,minecraft:snowy_slopes,minecraft:cherry_grove"));
        m.put("minecraft:has_structure/ruined_portal_nether", split(
                "minecraft:nether_wastes,minecraft:soul_sand_valley,minecraft:crimson_forest,minecraft:warped_for" +
                "est,minecraft:basalt_deltas"));
        m.put("minecraft:has_structure/ruined_portal_ocean", split(
                "minecraft:deep_frozen_ocean,minecraft:deep_cold_ocean,minecraft:deep_ocean,minecraft:deep_lukewa" +
                "rm_ocean,minecraft:frozen_ocean,minecraft:ocean,minecraft:cold_ocean,minecraft:lukewarm_ocean,mi" +
                "necraft:warm_ocean"));
        m.put("minecraft:has_structure/ruined_portal_standard", split(
                "minecraft:beach,minecraft:snowy_beach,minecraft:river,minecraft:frozen_river,minecraft:taiga,min" +
                "ecraft:snowy_taiga,minecraft:old_growth_pine_taiga,minecraft:old_growth_spruce_taiga,minecraft:f" +
                "orest,minecraft:flower_forest,minecraft:birch_forest,minecraft:old_growth_birch_forest,minecraft" +
                ":dark_forest,minecraft:pale_garden,minecraft:grove,minecraft:mushroom_fields,minecraft:ice_spike" +
                "s,minecraft:dripstone_caves,minecraft:lush_caves,minecraft:savanna,minecraft:snowy_plains,minecr" +
                "aft:plains,minecraft:sunflower_plains"));
        m.put("minecraft:has_structure/ruined_portal_swamp", split("minecraft:swamp,minecraft:mangrove_swamp"));
        m.put("minecraft:has_structure/shipwreck", split(
                "minecraft:deep_frozen_ocean,minecraft:deep_cold_ocean,minecraft:deep_ocean,minecraft:deep_lukewa" +
                "rm_ocean,minecraft:frozen_ocean,minecraft:ocean,minecraft:cold_ocean,minecraft:lukewarm_ocean,mi" +
                "necraft:warm_ocean"));
        m.put("minecraft:has_structure/shipwreck_beached", split("minecraft:beach,minecraft:snowy_beach"));
        m.put("minecraft:has_structure/stronghold", split(
                "minecraft:mushroom_fields,minecraft:deep_frozen_ocean,minecraft:frozen_ocean,minecraft:deep_cold" +
                "_ocean,minecraft:cold_ocean,minecraft:deep_ocean,minecraft:ocean,minecraft:deep_lukewarm_ocean,m" +
                "inecraft:lukewarm_ocean,minecraft:warm_ocean,minecraft:stony_shore,minecraft:swamp,minecraft:man" +
                "grove_swamp,minecraft:snowy_slopes,minecraft:snowy_plains,minecraft:snowy_beach,minecraft:windsw" +
                "ept_gravelly_hills,minecraft:grove,minecraft:windswept_hills,minecraft:snowy_taiga,minecraft:win" +
                "dswept_forest,minecraft:taiga,minecraft:plains,minecraft:meadow,minecraft:beach,minecraft:forest" +
                ",minecraft:old_growth_spruce_taiga,minecraft:flower_forest,minecraft:birch_forest,minecraft:dark" +
                "_forest,minecraft:pale_garden,minecraft:savanna_plateau,minecraft:savanna,minecraft:jungle,minec" +
                "raft:badlands,minecraft:desert,minecraft:wooded_badlands,minecraft:jagged_peaks,minecraft:stony_" +
                "peaks,minecraft:frozen_river,minecraft:river,minecraft:ice_spikes,minecraft:old_growth_pine_taig" +
                "a,minecraft:sunflower_plains,minecraft:old_growth_birch_forest,minecraft:sparse_jungle,minecraft" +
                ":bamboo_jungle,minecraft:eroded_badlands,minecraft:windswept_savanna,minecraft:cherry_grove,mine" +
                "craft:frozen_peaks,minecraft:dripstone_caves,minecraft:lush_caves,minecraft:deep_dark"));
        m.put("minecraft:has_structure/swamp_hut", split("minecraft:swamp"));
        m.put("minecraft:has_structure/trail_ruins", split(
                "minecraft:taiga,minecraft:snowy_taiga,minecraft:old_growth_pine_taiga,minecraft:old_growth_spruc" +
                "e_taiga,minecraft:old_growth_birch_forest,minecraft:jungle"));
        m.put("minecraft:has_structure/trial_chambers", split(
                "minecraft:mushroom_fields,minecraft:deep_frozen_ocean,minecraft:frozen_ocean,minecraft:deep_cold" +
                "_ocean,minecraft:cold_ocean,minecraft:deep_ocean,minecraft:ocean,minecraft:deep_lukewarm_ocean,m" +
                "inecraft:lukewarm_ocean,minecraft:warm_ocean,minecraft:stony_shore,minecraft:swamp,minecraft:man" +
                "grove_swamp,minecraft:snowy_slopes,minecraft:snowy_plains,minecraft:snowy_beach,minecraft:windsw" +
                "ept_gravelly_hills,minecraft:grove,minecraft:windswept_hills,minecraft:snowy_taiga,minecraft:win" +
                "dswept_forest,minecraft:taiga,minecraft:plains,minecraft:meadow,minecraft:beach,minecraft:forest" +
                ",minecraft:old_growth_spruce_taiga,minecraft:flower_forest,minecraft:birch_forest,minecraft:dark" +
                "_forest,minecraft:pale_garden,minecraft:savanna_plateau,minecraft:savanna,minecraft:jungle,minec" +
                "raft:badlands,minecraft:desert,minecraft:wooded_badlands,minecraft:jagged_peaks,minecraft:stony_" +
                "peaks,minecraft:frozen_river,minecraft:river,minecraft:ice_spikes,minecraft:old_growth_pine_taig" +
                "a,minecraft:sunflower_plains,minecraft:old_growth_birch_forest,minecraft:sparse_jungle,minecraft" +
                ":bamboo_jungle,minecraft:eroded_badlands,minecraft:windswept_savanna,minecraft:cherry_grove,mine" +
                "craft:frozen_peaks,minecraft:dripstone_caves,minecraft:lush_caves"));
        m.put("minecraft:has_structure/village_desert", split("minecraft:desert"));
        m.put("minecraft:has_structure/village_plains", split("minecraft:plains,minecraft:meadow"));
        m.put("minecraft:has_structure/village_savanna", split("minecraft:savanna"));
        m.put("minecraft:has_structure/village_snowy", split("minecraft:snowy_plains"));
        m.put("minecraft:has_structure/village_taiga", split("minecraft:taiga"));
        m.put("minecraft:has_structure/woodland_mansion", split("minecraft:dark_forest,minecraft:pale_garden"));
        m.put("minecraft:is_badlands", split("minecraft:badlands,minecraft:eroded_badlands,minecraft:wooded_badlands"));
        m.put("minecraft:is_beach", split("minecraft:beach,minecraft:snowy_beach"));
        m.put("minecraft:is_deep_ocean", split(
                "minecraft:deep_frozen_ocean,minecraft:deep_cold_ocean,minecraft:deep_ocean,minecraft:deep_lukewa" +
                "rm_ocean"));
        m.put("minecraft:is_end", split(
                "minecraft:the_end,minecraft:end_highlands,minecraft:end_midlands,minecraft:small_end_islands,min" +
                "ecraft:end_barrens"));
        m.put("minecraft:is_forest", split(
                "minecraft:forest,minecraft:flower_forest,minecraft:birch_forest,minecraft:old_growth_birch_fores" +
                "t,minecraft:dark_forest,minecraft:pale_garden,minecraft:grove"));
        m.put("minecraft:is_hill", split("minecraft:windswept_hills,minecraft:windswept_forest,minecraft:windswept_gravelly_hills"));
        m.put("minecraft:is_jungle", split("minecraft:bamboo_jungle,minecraft:jungle,minecraft:sparse_jungle"));
        m.put("minecraft:is_mountain", split(
                "minecraft:meadow,minecraft:frozen_peaks,minecraft:jagged_peaks,minecraft:stony_peaks,minecraft:s" +
                "nowy_slopes,minecraft:cherry_grove"));
        m.put("minecraft:is_nether", split(
                "minecraft:nether_wastes,minecraft:soul_sand_valley,minecraft:crimson_forest,minecraft:warped_for" +
                "est,minecraft:basalt_deltas"));
        m.put("minecraft:is_ocean", split(
                "minecraft:deep_frozen_ocean,minecraft:deep_cold_ocean,minecraft:deep_ocean,minecraft:deep_lukewa" +
                "rm_ocean,minecraft:frozen_ocean,minecraft:ocean,minecraft:cold_ocean,minecraft:lukewarm_ocean,mi" +
                "necraft:warm_ocean"));
        m.put("minecraft:is_overworld", split(
                "minecraft:mushroom_fields,minecraft:deep_frozen_ocean,minecraft:frozen_ocean,minecraft:deep_cold" +
                "_ocean,minecraft:cold_ocean,minecraft:deep_ocean,minecraft:ocean,minecraft:deep_lukewarm_ocean,m" +
                "inecraft:lukewarm_ocean,minecraft:warm_ocean,minecraft:stony_shore,minecraft:swamp,minecraft:man" +
                "grove_swamp,minecraft:snowy_slopes,minecraft:snowy_plains,minecraft:snowy_beach,minecraft:windsw" +
                "ept_gravelly_hills,minecraft:grove,minecraft:windswept_hills,minecraft:snowy_taiga,minecraft:win" +
                "dswept_forest,minecraft:taiga,minecraft:plains,minecraft:meadow,minecraft:beach,minecraft:forest" +
                ",minecraft:old_growth_spruce_taiga,minecraft:flower_forest,minecraft:birch_forest,minecraft:dark" +
                "_forest,minecraft:pale_garden,minecraft:savanna_plateau,minecraft:savanna,minecraft:jungle,minec" +
                "raft:badlands,minecraft:desert,minecraft:wooded_badlands,minecraft:jagged_peaks,minecraft:stony_" +
                "peaks,minecraft:frozen_river,minecraft:river,minecraft:ice_spikes,minecraft:old_growth_pine_taig" +
                "a,minecraft:sunflower_plains,minecraft:old_growth_birch_forest,minecraft:sparse_jungle,minecraft" +
                ":bamboo_jungle,minecraft:eroded_badlands,minecraft:windswept_savanna,minecraft:cherry_grove,mine" +
                "craft:frozen_peaks,minecraft:dripstone_caves,minecraft:lush_caves,minecraft:deep_dark"));
        m.put("minecraft:is_river", split("minecraft:river,minecraft:frozen_river"));
        m.put("minecraft:is_savanna", split("minecraft:savanna,minecraft:savanna_plateau,minecraft:windswept_savanna"));
        m.put("minecraft:is_taiga", split(
                "minecraft:taiga,minecraft:snowy_taiga,minecraft:old_growth_pine_taiga,minecraft:old_growth_spruc" +
                "e_taiga"));
        m.put("minecraft:mineshaft_blocking", split("minecraft:deep_dark"));
        m.put("minecraft:more_frequent_drowned_spawns", split("minecraft:river,minecraft:frozen_river"));
        m.put("minecraft:polar_bears_spawn_on_alternate_blocks", split("minecraft:frozen_ocean,minecraft:deep_frozen_ocean"));
        m.put("minecraft:produces_corals_from_bonemeal", split("minecraft:warm_ocean"));
        m.put("minecraft:reduce_water_ambient_spawns", split("minecraft:river,minecraft:frozen_river"));
        m.put("minecraft:required_ocean_monument_surrounding", split(
                "minecraft:deep_frozen_ocean,minecraft:deep_cold_ocean,minecraft:deep_ocean,minecraft:deep_lukewa" +
                "rm_ocean,minecraft:frozen_ocean,minecraft:ocean,minecraft:cold_ocean,minecraft:lukewarm_ocean,mi" +
                "necraft:warm_ocean,minecraft:river,minecraft:frozen_river"));
        m.put("minecraft:spawns_cold_variant_farm_animals", split(
                "minecraft:snowy_plains,minecraft:ice_spikes,minecraft:frozen_peaks,minecraft:jagged_peaks,minecr" +
                "aft:snowy_slopes,minecraft:frozen_ocean,minecraft:deep_frozen_ocean,minecraft:grove,minecraft:de" +
                "ep_dark,minecraft:frozen_river,minecraft:snowy_taiga,minecraft:snowy_beach,minecraft:the_end,min" +
                "ecraft:end_highlands,minecraft:end_midlands,minecraft:small_end_islands,minecraft:end_barrens,mi" +
                "necraft:cold_ocean,minecraft:deep_cold_ocean,minecraft:old_growth_pine_taiga,minecraft:old_growt" +
                "h_spruce_taiga,minecraft:taiga,minecraft:windswept_forest,minecraft:windswept_gravelly_hills,min" +
                "ecraft:windswept_hills,minecraft:stony_peaks"));
        m.put("minecraft:spawns_cold_variant_frogs", split(
                "minecraft:snowy_plains,minecraft:ice_spikes,minecraft:frozen_peaks,minecraft:jagged_peaks,minecr" +
                "aft:snowy_slopes,minecraft:frozen_ocean,minecraft:deep_frozen_ocean,minecraft:grove,minecraft:de" +
                "ep_dark,minecraft:frozen_river,minecraft:snowy_taiga,minecraft:snowy_beach,minecraft:the_end,min" +
                "ecraft:end_highlands,minecraft:end_midlands,minecraft:small_end_islands,minecraft:end_barrens"));
        m.put("minecraft:spawns_coral_variant_zombie_nautilus", split("minecraft:warm_ocean"));
        m.put("minecraft:spawns_gold_rabbits", split("minecraft:desert"));
        m.put("minecraft:spawns_snow_foxes", split(
                "minecraft:snowy_plains,minecraft:ice_spikes,minecraft:frozen_ocean,minecraft:snowy_taiga,minecra" +
                "ft:frozen_river,minecraft:snowy_beach,minecraft:frozen_peaks,minecraft:jagged_peaks,minecraft:sn" +
                "owy_slopes,minecraft:grove"));
        m.put("minecraft:spawns_warm_variant_farm_animals", split(
                "minecraft:desert,minecraft:warm_ocean,minecraft:bamboo_jungle,minecraft:jungle,minecraft:sparse_" +
                "jungle,minecraft:savanna,minecraft:savanna_plateau,minecraft:windswept_savanna,minecraft:nether_" +
                "wastes,minecraft:soul_sand_valley,minecraft:crimson_forest,minecraft:warped_forest,minecraft:bas" +
                "alt_deltas,minecraft:badlands,minecraft:eroded_badlands,minecraft:wooded_badlands,minecraft:mang" +
                "rove_swamp,minecraft:deep_lukewarm_ocean,minecraft:lukewarm_ocean"));
        m.put("minecraft:spawns_warm_variant_frogs", split(
                "minecraft:desert,minecraft:warm_ocean,minecraft:bamboo_jungle,minecraft:jungle,minecraft:sparse_" +
                "jungle,minecraft:savanna,minecraft:savanna_plateau,minecraft:windswept_savanna,minecraft:nether_" +
                "wastes,minecraft:soul_sand_valley,minecraft:crimson_forest,minecraft:warped_forest,minecraft:bas" +
                "alt_deltas,minecraft:badlands,minecraft:eroded_badlands,minecraft:wooded_badlands,minecraft:mang" +
                "rove_swamp"));
        m.put("minecraft:spawns_white_rabbits", split(
                "minecraft:snowy_plains,minecraft:ice_spikes,minecraft:frozen_ocean,minecraft:snowy_taiga,minecra" +
                "ft:frozen_river,minecraft:snowy_beach,minecraft:frozen_peaks,minecraft:jagged_peaks,minecraft:sn" +
                "owy_slopes,minecraft:grove"));
        m.put("minecraft:stronghold_biased_to", split(
                "minecraft:plains,minecraft:sunflower_plains,minecraft:snowy_plains,minecraft:ice_spikes,minecraf" +
                "t:desert,minecraft:forest,minecraft:flower_forest,minecraft:birch_forest,minecraft:dark_forest,m" +
                "inecraft:pale_garden,minecraft:old_growth_birch_forest,minecraft:old_growth_pine_taiga,minecraft" +
                ":old_growth_spruce_taiga,minecraft:taiga,minecraft:snowy_taiga,minecraft:savanna,minecraft:savan" +
                "na_plateau,minecraft:windswept_hills,minecraft:windswept_gravelly_hills,minecraft:windswept_fore" +
                "st,minecraft:windswept_savanna,minecraft:jungle,minecraft:sparse_jungle,minecraft:bamboo_jungle," +
                "minecraft:badlands,minecraft:eroded_badlands,minecraft:wooded_badlands,minecraft:meadow,minecraf" +
                "t:cherry_grove,minecraft:grove,minecraft:snowy_slopes,minecraft:frozen_peaks,minecraft:jagged_pe" +
                "aks,minecraft:stony_peaks,minecraft:mushroom_fields,minecraft:dripstone_caves,minecraft:lush_cav" +
                "es"));
        m.put("minecraft:water_on_map_outlines", split(
                "minecraft:deep_frozen_ocean,minecraft:deep_cold_ocean,minecraft:deep_ocean,minecraft:deep_lukewa" +
                "rm_ocean,minecraft:frozen_ocean,minecraft:ocean,minecraft:cold_ocean,minecraft:lukewarm_ocean,mi" +
                "necraft:warm_ocean,minecraft:river,minecraft:frozen_river,minecraft:swamp,minecraft:mangrove_swa" +
                "mp"));
        m.put("minecraft:without_wandering_trader_spawns", split("minecraft:the_void"));
        m.put("minecraft:without_zombie_sieges", split("minecraft:mushroom_fields"));
        TAGS = Collections.unmodifiableMap(m);
    }

    private BiomeTags() {
    }

    private static List<String> split(final String csv) {
        final List<String> out = new ArrayList<String>();
        int start = 0;
        while (start <= csv.length()) {
            final int comma = csv.indexOf(',', start);
            if (comma < 0) {
                out.add(csv.substring(start));
                break;
            }
            out.add(csv.substring(start, comma));
            start = comma + 1;
        }
        return Collections.unmodifiableList(out);
    }

    /** 解析 tag 的群系成员（已递归展开 # 引用、保序去重）；未知 tag 返回空列表。 */
    public static List<String> members(final String tagKey) {
        if (tagKey == null) {
            return Collections.emptyList();
        }
        final List<String> out = TAGS.get(tagKey);
        return out == null ? Collections.emptyList() : out;
    }

    /** 已知 tag id（按字典序）。 */
    public static List<String> tagKeys() {
        return new ArrayList<String>(TAGS.keySet());
    }

    /** tag 数量（自测/诊断）。 */
    public static int size() {
        return TAGS.size();
    }
}
