// ============================================================================
//  AUTO-GENERATED FILE - DO NOT EDIT BY HAND.
//  Source     : reference/mcdata/blocks.json
//  SHA256     : 894b926701b73047f1e24ad9650356d8d6f4c1a6d79f65143facbc9c58598a47
//  Generator  : tools/regigen/gen_registry.py
//  Contract   : docs/contracts/registry-v1.md (frozen)
// ============================================================================


#include "mcchajian/registry/api.h"

#include <cstdint>
#include <cstring>

namespace {

constexpr uint32_t kBlockCount = 1166u;
constexpr uint32_t kStateCount = 29671u;
constexpr uint32_t kAirBlockIndex = 19u;

// names[] sorted by name (enables binary search in mc_reg_find_block).
const char* const kNames[kBlockCount] = {
    "acacia_button",
    "acacia_door",
    "acacia_fence",
    "acacia_fence_gate",
    "acacia_hanging_sign",
    "acacia_leaves",
    "acacia_log",
    "acacia_planks",
    "acacia_pressure_plate",
    "acacia_sapling",
    "acacia_shelf",
    "acacia_sign",
    "acacia_slab",
    "acacia_stairs",
    "acacia_trapdoor",
    "acacia_wall_hanging_sign",
    "acacia_wall_sign",
    "acacia_wood",
    "activator_rail",
    "air",
    "allium",
    "amethyst_block",
    "amethyst_cluster",
    "ancient_debris",
    "andesite",
    "andesite_slab",
    "andesite_stairs",
    "andesite_wall",
    "anvil",
    "attached_melon_stem",
    "attached_pumpkin_stem",
    "azalea",
    "azalea_leaves",
    "azure_bluet",
    "bamboo",
    "bamboo_block",
    "bamboo_button",
    "bamboo_door",
    "bamboo_fence",
    "bamboo_fence_gate",
    "bamboo_hanging_sign",
    "bamboo_mosaic",
    "bamboo_mosaic_slab",
    "bamboo_mosaic_stairs",
    "bamboo_planks",
    "bamboo_pressure_plate",
    "bamboo_sapling",
    "bamboo_shelf",
    "bamboo_sign",
    "bamboo_slab",
    "bamboo_stairs",
    "bamboo_trapdoor",
    "bamboo_wall_hanging_sign",
    "bamboo_wall_sign",
    "barrel",
    "barrier",
    "basalt",
    "beacon",
    "bedrock",
    "bee_nest",
    "beehive",
    "beetroots",
    "bell",
    "big_dripleaf",
    "big_dripleaf_stem",
    "birch_button",
    "birch_door",
    "birch_fence",
    "birch_fence_gate",
    "birch_hanging_sign",
    "birch_leaves",
    "birch_log",
    "birch_planks",
    "birch_pressure_plate",
    "birch_sapling",
    "birch_shelf",
    "birch_sign",
    "birch_slab",
    "birch_stairs",
    "birch_trapdoor",
    "birch_wall_hanging_sign",
    "birch_wall_sign",
    "birch_wood",
    "black_banner",
    "black_bed",
    "black_candle",
    "black_candle_cake",
    "black_carpet",
    "black_concrete",
    "black_concrete_powder",
    "black_glazed_terracotta",
    "black_shulker_box",
    "black_stained_glass",
    "black_stained_glass_pane",
    "black_terracotta",
    "black_wall_banner",
    "black_wool",
    "blackstone",
    "blackstone_slab",
    "blackstone_stairs",
    "blackstone_wall",
    "blast_furnace",
    "blue_banner",
    "blue_bed",
    "blue_candle",
    "blue_candle_cake",
    "blue_carpet",
    "blue_concrete",
    "blue_concrete_powder",
    "blue_glazed_terracotta",
    "blue_ice",
    "blue_orchid",
    "blue_shulker_box",
    "blue_stained_glass",
    "blue_stained_glass_pane",
    "blue_terracotta",
    "blue_wall_banner",
    "blue_wool",
    "bone_block",
    "bookshelf",
    "brain_coral",
    "brain_coral_block",
    "brain_coral_fan",
    "brain_coral_wall_fan",
    "brewing_stand",
    "brick_slab",
    "brick_stairs",
    "brick_wall",
    "bricks",
    "brown_banner",
    "brown_bed",
    "brown_candle",
    "brown_candle_cake",
    "brown_carpet",
    "brown_concrete",
    "brown_concrete_powder",
    "brown_glazed_terracotta",
    "brown_mushroom",
    "brown_mushroom_block",
    "brown_shulker_box",
    "brown_stained_glass",
    "brown_stained_glass_pane",
    "brown_terracotta",
    "brown_wall_banner",
    "brown_wool",
    "bubble_column",
    "bubble_coral",
    "bubble_coral_block",
    "bubble_coral_fan",
    "bubble_coral_wall_fan",
    "budding_amethyst",
    "bush",
    "cactus",
    "cactus_flower",
    "cake",
    "calcite",
    "calibrated_sculk_sensor",
    "campfire",
    "candle",
    "candle_cake",
    "carrots",
    "cartography_table",
    "carved_pumpkin",
    "cauldron",
    "cave_air",
    "cave_vines",
    "cave_vines_plant",
    "chain_command_block",
    "cherry_button",
    "cherry_door",
    "cherry_fence",
    "cherry_fence_gate",
    "cherry_hanging_sign",
    "cherry_leaves",
    "cherry_log",
    "cherry_planks",
    "cherry_pressure_plate",
    "cherry_sapling",
    "cherry_shelf",
    "cherry_sign",
    "cherry_slab",
    "cherry_stairs",
    "cherry_trapdoor",
    "cherry_wall_hanging_sign",
    "cherry_wall_sign",
    "cherry_wood",
    "chest",
    "chipped_anvil",
    "chiseled_bookshelf",
    "chiseled_copper",
    "chiseled_deepslate",
    "chiseled_nether_bricks",
    "chiseled_polished_blackstone",
    "chiseled_quartz_block",
    "chiseled_red_sandstone",
    "chiseled_resin_bricks",
    "chiseled_sandstone",
    "chiseled_stone_bricks",
    "chiseled_tuff",
    "chiseled_tuff_bricks",
    "chorus_flower",
    "chorus_plant",
    "clay",
    "closed_eyeblossom",
    "coal_block",
    "coal_ore",
    "coarse_dirt",
    "cobbled_deepslate",
    "cobbled_deepslate_slab",
    "cobbled_deepslate_stairs",
    "cobbled_deepslate_wall",
    "cobblestone",
    "cobblestone_slab",
    "cobblestone_stairs",
    "cobblestone_wall",
    "cobweb",
    "cocoa",
    "command_block",
    "comparator",
    "composter",
    "conduit",
    "copper_bars",
    "copper_block",
    "copper_bulb",
    "copper_chain",
    "copper_chest",
    "copper_door",
    "copper_golem_statue",
    "copper_grate",
    "copper_lantern",
    "copper_ore",
    "copper_torch",
    "copper_trapdoor",
    "copper_wall_torch",
    "cornflower",
    "cracked_deepslate_bricks",
    "cracked_deepslate_tiles",
    "cracked_nether_bricks",
    "cracked_polished_blackstone_bricks",
    "cracked_stone_bricks",
    "crafter",
    "crafting_table",
    "creaking_heart",
    "creeper_head",
    "creeper_wall_head",
    "crimson_button",
    "crimson_door",
    "crimson_fence",
    "crimson_fence_gate",
    "crimson_fungus",
    "crimson_hanging_sign",
    "crimson_hyphae",
    "crimson_nylium",
    "crimson_planks",
    "crimson_pressure_plate",
    "crimson_roots",
    "crimson_shelf",
    "crimson_sign",
    "crimson_slab",
    "crimson_stairs",
    "crimson_stem",
    "crimson_trapdoor",
    "crimson_wall_hanging_sign",
    "crimson_wall_sign",
    "crying_obsidian",
    "cut_copper",
    "cut_copper_slab",
    "cut_copper_stairs",
    "cut_red_sandstone",
    "cut_red_sandstone_slab",
    "cut_sandstone",
    "cut_sandstone_slab",
    "cyan_banner",
    "cyan_bed",
    "cyan_candle",
    "cyan_candle_cake",
    "cyan_carpet",
    "cyan_concrete",
    "cyan_concrete_powder",
    "cyan_glazed_terracotta",
    "cyan_shulker_box",
    "cyan_stained_glass",
    "cyan_stained_glass_pane",
    "cyan_terracotta",
    "cyan_wall_banner",
    "cyan_wool",
    "damaged_anvil",
    "dandelion",
    "dark_oak_button",
    "dark_oak_door",
    "dark_oak_fence",
    "dark_oak_fence_gate",
    "dark_oak_hanging_sign",
    "dark_oak_leaves",
    "dark_oak_log",
    "dark_oak_planks",
    "dark_oak_pressure_plate",
    "dark_oak_sapling",
    "dark_oak_shelf",
    "dark_oak_sign",
    "dark_oak_slab",
    "dark_oak_stairs",
    "dark_oak_trapdoor",
    "dark_oak_wall_hanging_sign",
    "dark_oak_wall_sign",
    "dark_oak_wood",
    "dark_prismarine",
    "dark_prismarine_slab",
    "dark_prismarine_stairs",
    "daylight_detector",
    "dead_brain_coral",
    "dead_brain_coral_block",
    "dead_brain_coral_fan",
    "dead_brain_coral_wall_fan",
    "dead_bubble_coral",
    "dead_bubble_coral_block",
    "dead_bubble_coral_fan",
    "dead_bubble_coral_wall_fan",
    "dead_bush",
    "dead_fire_coral",
    "dead_fire_coral_block",
    "dead_fire_coral_fan",
    "dead_fire_coral_wall_fan",
    "dead_horn_coral",
    "dead_horn_coral_block",
    "dead_horn_coral_fan",
    "dead_horn_coral_wall_fan",
    "dead_tube_coral",
    "dead_tube_coral_block",
    "dead_tube_coral_fan",
    "dead_tube_coral_wall_fan",
    "decorated_pot",
    "deepslate",
    "deepslate_brick_slab",
    "deepslate_brick_stairs",
    "deepslate_brick_wall",
    "deepslate_bricks",
    "deepslate_coal_ore",
    "deepslate_copper_ore",
    "deepslate_diamond_ore",
    "deepslate_emerald_ore",
    "deepslate_gold_ore",
    "deepslate_iron_ore",
    "deepslate_lapis_ore",
    "deepslate_redstone_ore",
    "deepslate_tile_slab",
    "deepslate_tile_stairs",
    "deepslate_tile_wall",
    "deepslate_tiles",
    "detector_rail",
    "diamond_block",
    "diamond_ore",
    "diorite",
    "diorite_slab",
    "diorite_stairs",
    "diorite_wall",
    "dirt",
    "dirt_path",
    "dispenser",
    "dragon_egg",
    "dragon_head",
    "dragon_wall_head",
    "dried_ghast",
    "dried_kelp_block",
    "dripstone_block",
    "dropper",
    "emerald_block",
    "emerald_ore",
    "enchanting_table",
    "end_gateway",
    "end_portal",
    "end_portal_frame",
    "end_rod",
    "end_stone",
    "end_stone_brick_slab",
    "end_stone_brick_stairs",
    "end_stone_brick_wall",
    "end_stone_bricks",
    "ender_chest",
    "exposed_chiseled_copper",
    "exposed_copper",
    "exposed_copper_bars",
    "exposed_copper_bulb",
    "exposed_copper_chain",
    "exposed_copper_chest",
    "exposed_copper_door",
    "exposed_copper_golem_statue",
    "exposed_copper_grate",
    "exposed_copper_lantern",
    "exposed_copper_trapdoor",
    "exposed_cut_copper",
    "exposed_cut_copper_slab",
    "exposed_cut_copper_stairs",
    "exposed_lightning_rod",
    "farmland",
    "fern",
    "fire",
    "fire_coral",
    "fire_coral_block",
    "fire_coral_fan",
    "fire_coral_wall_fan",
    "firefly_bush",
    "fletching_table",
    "flower_pot",
    "flowering_azalea",
    "flowering_azalea_leaves",
    "frogspawn",
    "frosted_ice",
    "furnace",
    "gilded_blackstone",
    "glass",
    "glass_pane",
    "glow_lichen",
    "glowstone",
    "gold_block",
    "gold_ore",
    "granite",
    "granite_slab",
    "granite_stairs",
    "granite_wall",
    "grass_block",
    "gravel",
    "gray_banner",
    "gray_bed",
    "gray_candle",
    "gray_candle_cake",
    "gray_carpet",
    "gray_concrete",
    "gray_concrete_powder",
    "gray_glazed_terracotta",
    "gray_shulker_box",
    "gray_stained_glass",
    "gray_stained_glass_pane",
    "gray_terracotta",
    "gray_wall_banner",
    "gray_wool",
    "green_banner",
    "green_bed",
    "green_candle",
    "green_candle_cake",
    "green_carpet",
    "green_concrete",
    "green_concrete_powder",
    "green_glazed_terracotta",
    "green_shulker_box",
    "green_stained_glass",
    "green_stained_glass_pane",
    "green_terracotta",
    "green_wall_banner",
    "green_wool",
    "grindstone",
    "hanging_roots",
    "hay_block",
    "heavy_core",
    "heavy_weighted_pressure_plate",
    "honey_block",
    "honeycomb_block",
    "hopper",
    "horn_coral",
    "horn_coral_block",
    "horn_coral_fan",
    "horn_coral_wall_fan",
    "ice",
    "infested_chiseled_stone_bricks",
    "infested_cobblestone",
    "infested_cracked_stone_bricks",
    "infested_deepslate",
    "infested_mossy_stone_bricks",
    "infested_stone",
    "infested_stone_bricks",
    "iron_bars",
    "iron_block",
    "iron_chain",
    "iron_door",
    "iron_ore",
    "iron_trapdoor",
    "jack_o_lantern",
    "jigsaw",
    "jukebox",
    "jungle_button",
    "jungle_door",
    "jungle_fence",
    "jungle_fence_gate",
    "jungle_hanging_sign",
    "jungle_leaves",
    "jungle_log",
    "jungle_planks",
    "jungle_pressure_plate",
    "jungle_sapling",
    "jungle_shelf",
    "jungle_sign",
    "jungle_slab",
    "jungle_stairs",
    "jungle_trapdoor",
    "jungle_wall_hanging_sign",
    "jungle_wall_sign",
    "jungle_wood",
    "kelp",
    "kelp_plant",
    "ladder",
    "lantern",
    "lapis_block",
    "lapis_ore",
    "large_amethyst_bud",
    "large_fern",
    "lava",
    "lava_cauldron",
    "leaf_litter",
    "lectern",
    "lever",
    "light",
    "light_blue_banner",
    "light_blue_bed",
    "light_blue_candle",
    "light_blue_candle_cake",
    "light_blue_carpet",
    "light_blue_concrete",
    "light_blue_concrete_powder",
    "light_blue_glazed_terracotta",
    "light_blue_shulker_box",
    "light_blue_stained_glass",
    "light_blue_stained_glass_pane",
    "light_blue_terracotta",
    "light_blue_wall_banner",
    "light_blue_wool",
    "light_gray_banner",
    "light_gray_bed",
    "light_gray_candle",
    "light_gray_candle_cake",
    "light_gray_carpet",
    "light_gray_concrete",
    "light_gray_concrete_powder",
    "light_gray_glazed_terracotta",
    "light_gray_shulker_box",
    "light_gray_stained_glass",
    "light_gray_stained_glass_pane",
    "light_gray_terracotta",
    "light_gray_wall_banner",
    "light_gray_wool",
    "light_weighted_pressure_plate",
    "lightning_rod",
    "lilac",
    "lily_of_the_valley",
    "lily_pad",
    "lime_banner",
    "lime_bed",
    "lime_candle",
    "lime_candle_cake",
    "lime_carpet",
    "lime_concrete",
    "lime_concrete_powder",
    "lime_glazed_terracotta",
    "lime_shulker_box",
    "lime_stained_glass",
    "lime_stained_glass_pane",
    "lime_terracotta",
    "lime_wall_banner",
    "lime_wool",
    "lodestone",
    "loom",
    "magenta_banner",
    "magenta_bed",
    "magenta_candle",
    "magenta_candle_cake",
    "magenta_carpet",
    "magenta_concrete",
    "magenta_concrete_powder",
    "magenta_glazed_terracotta",
    "magenta_shulker_box",
    "magenta_stained_glass",
    "magenta_stained_glass_pane",
    "magenta_terracotta",
    "magenta_wall_banner",
    "magenta_wool",
    "magma_block",
    "mangrove_button",
    "mangrove_door",
    "mangrove_fence",
    "mangrove_fence_gate",
    "mangrove_hanging_sign",
    "mangrove_leaves",
    "mangrove_log",
    "mangrove_planks",
    "mangrove_pressure_plate",
    "mangrove_propagule",
    "mangrove_roots",
    "mangrove_shelf",
    "mangrove_sign",
    "mangrove_slab",
    "mangrove_stairs",
    "mangrove_trapdoor",
    "mangrove_wall_hanging_sign",
    "mangrove_wall_sign",
    "mangrove_wood",
    "medium_amethyst_bud",
    "melon",
    "melon_stem",
    "moss_block",
    "moss_carpet",
    "mossy_cobblestone",
    "mossy_cobblestone_slab",
    "mossy_cobblestone_stairs",
    "mossy_cobblestone_wall",
    "mossy_stone_brick_slab",
    "mossy_stone_brick_stairs",
    "mossy_stone_brick_wall",
    "mossy_stone_bricks",
    "moving_piston",
    "mud",
    "mud_brick_slab",
    "mud_brick_stairs",
    "mud_brick_wall",
    "mud_bricks",
    "muddy_mangrove_roots",
    "mushroom_stem",
    "mycelium",
    "nether_brick_fence",
    "nether_brick_slab",
    "nether_brick_stairs",
    "nether_brick_wall",
    "nether_bricks",
    "nether_gold_ore",
    "nether_portal",
    "nether_quartz_ore",
    "nether_sprouts",
    "nether_wart",
    "nether_wart_block",
    "netherite_block",
    "netherrack",
    "note_block",
    "oak_button",
    "oak_door",
    "oak_fence",
    "oak_fence_gate",
    "oak_hanging_sign",
    "oak_leaves",
    "oak_log",
    "oak_planks",
    "oak_pressure_plate",
    "oak_sapling",
    "oak_shelf",
    "oak_sign",
    "oak_slab",
    "oak_stairs",
    "oak_trapdoor",
    "oak_wall_hanging_sign",
    "oak_wall_sign",
    "oak_wood",
    "observer",
    "obsidian",
    "ochre_froglight",
    "open_eyeblossom",
    "orange_banner",
    "orange_bed",
    "orange_candle",
    "orange_candle_cake",
    "orange_carpet",
    "orange_concrete",
    "orange_concrete_powder",
    "orange_glazed_terracotta",
    "orange_shulker_box",
    "orange_stained_glass",
    "orange_stained_glass_pane",
    "orange_terracotta",
    "orange_tulip",
    "orange_wall_banner",
    "orange_wool",
    "oxeye_daisy",
    "oxidized_chiseled_copper",
    "oxidized_copper",
    "oxidized_copper_bars",
    "oxidized_copper_bulb",
    "oxidized_copper_chain",
    "oxidized_copper_chest",
    "oxidized_copper_door",
    "oxidized_copper_golem_statue",
    "oxidized_copper_grate",
    "oxidized_copper_lantern",
    "oxidized_copper_trapdoor",
    "oxidized_cut_copper",
    "oxidized_cut_copper_slab",
    "oxidized_cut_copper_stairs",
    "oxidized_lightning_rod",
    "packed_ice",
    "packed_mud",
    "pale_hanging_moss",
    "pale_moss_block",
    "pale_moss_carpet",
    "pale_oak_button",
    "pale_oak_door",
    "pale_oak_fence",
    "pale_oak_fence_gate",
    "pale_oak_hanging_sign",
    "pale_oak_leaves",
    "pale_oak_log",
    "pale_oak_planks",
    "pale_oak_pressure_plate",
    "pale_oak_sapling",
    "pale_oak_shelf",
    "pale_oak_sign",
    "pale_oak_slab",
    "pale_oak_stairs",
    "pale_oak_trapdoor",
    "pale_oak_wall_hanging_sign",
    "pale_oak_wall_sign",
    "pale_oak_wood",
    "pearlescent_froglight",
    "peony",
    "petrified_oak_slab",
    "piglin_head",
    "piglin_wall_head",
    "pink_banner",
    "pink_bed",
    "pink_candle",
    "pink_candle_cake",
    "pink_carpet",
    "pink_concrete",
    "pink_concrete_powder",
    "pink_glazed_terracotta",
    "pink_petals",
    "pink_shulker_box",
    "pink_stained_glass",
    "pink_stained_glass_pane",
    "pink_terracotta",
    "pink_tulip",
    "pink_wall_banner",
    "pink_wool",
    "piston",
    "piston_head",
    "pitcher_crop",
    "pitcher_plant",
    "player_head",
    "player_wall_head",
    "podzol",
    "pointed_dripstone",
    "polished_andesite",
    "polished_andesite_slab",
    "polished_andesite_stairs",
    "polished_basalt",
    "polished_blackstone",
    "polished_blackstone_brick_slab",
    "polished_blackstone_brick_stairs",
    "polished_blackstone_brick_wall",
    "polished_blackstone_bricks",
    "polished_blackstone_button",
    "polished_blackstone_pressure_plate",
    "polished_blackstone_slab",
    "polished_blackstone_stairs",
    "polished_blackstone_wall",
    "polished_deepslate",
    "polished_deepslate_slab",
    "polished_deepslate_stairs",
    "polished_deepslate_wall",
    "polished_diorite",
    "polished_diorite_slab",
    "polished_diorite_stairs",
    "polished_granite",
    "polished_granite_slab",
    "polished_granite_stairs",
    "polished_tuff",
    "polished_tuff_slab",
    "polished_tuff_stairs",
    "polished_tuff_wall",
    "poppy",
    "potatoes",
    "potted_acacia_sapling",
    "potted_allium",
    "potted_azalea_bush",
    "potted_azure_bluet",
    "potted_bamboo",
    "potted_birch_sapling",
    "potted_blue_orchid",
    "potted_brown_mushroom",
    "potted_cactus",
    "potted_cherry_sapling",
    "potted_closed_eyeblossom",
    "potted_cornflower",
    "potted_crimson_fungus",
    "potted_crimson_roots",
    "potted_dandelion",
    "potted_dark_oak_sapling",
    "potted_dead_bush",
    "potted_fern",
    "potted_flowering_azalea_bush",
    "potted_jungle_sapling",
    "potted_lily_of_the_valley",
    "potted_mangrove_propagule",
    "potted_oak_sapling",
    "potted_open_eyeblossom",
    "potted_orange_tulip",
    "potted_oxeye_daisy",
    "potted_pale_oak_sapling",
    "potted_pink_tulip",
    "potted_poppy",
    "potted_red_mushroom",
    "potted_red_tulip",
    "potted_spruce_sapling",
    "potted_torchflower",
    "potted_warped_fungus",
    "potted_warped_roots",
    "potted_white_tulip",
    "potted_wither_rose",
    "powder_snow",
    "powder_snow_cauldron",
    "powered_rail",
    "prismarine",
    "prismarine_brick_slab",
    "prismarine_brick_stairs",
    "prismarine_bricks",
    "prismarine_slab",
    "prismarine_stairs",
    "prismarine_wall",
    "pumpkin",
    "pumpkin_stem",
    "purple_banner",
    "purple_bed",
    "purple_candle",
    "purple_candle_cake",
    "purple_carpet",
    "purple_concrete",
    "purple_concrete_powder",
    "purple_glazed_terracotta",
    "purple_shulker_box",
    "purple_stained_glass",
    "purple_stained_glass_pane",
    "purple_terracotta",
    "purple_wall_banner",
    "purple_wool",
    "purpur_block",
    "purpur_pillar",
    "purpur_slab",
    "purpur_stairs",
    "quartz_block",
    "quartz_bricks",
    "quartz_pillar",
    "quartz_slab",
    "quartz_stairs",
    "rail",
    "raw_copper_block",
    "raw_gold_block",
    "raw_iron_block",
    "red_banner",
    "red_bed",
    "red_candle",
    "red_candle_cake",
    "red_carpet",
    "red_concrete",
    "red_concrete_powder",
    "red_glazed_terracotta",
    "red_mushroom",
    "red_mushroom_block",
    "red_nether_brick_slab",
    "red_nether_brick_stairs",
    "red_nether_brick_wall",
    "red_nether_bricks",
    "red_sand",
    "red_sandstone",
    "red_sandstone_slab",
    "red_sandstone_stairs",
    "red_sandstone_wall",
    "red_shulker_box",
    "red_stained_glass",
    "red_stained_glass_pane",
    "red_terracotta",
    "red_tulip",
    "red_wall_banner",
    "red_wool",
    "redstone_block",
    "redstone_lamp",
    "redstone_ore",
    "redstone_torch",
    "redstone_wall_torch",
    "redstone_wire",
    "reinforced_deepslate",
    "repeater",
    "repeating_command_block",
    "resin_block",
    "resin_brick_slab",
    "resin_brick_stairs",
    "resin_brick_wall",
    "resin_bricks",
    "resin_clump",
    "respawn_anchor",
    "rooted_dirt",
    "rose_bush",
    "sand",
    "sandstone",
    "sandstone_slab",
    "sandstone_stairs",
    "sandstone_wall",
    "scaffolding",
    "sculk",
    "sculk_catalyst",
    "sculk_sensor",
    "sculk_shrieker",
    "sculk_vein",
    "sea_lantern",
    "sea_pickle",
    "seagrass",
    "short_dry_grass",
    "short_grass",
    "shroomlight",
    "shulker_box",
    "skeleton_skull",
    "skeleton_wall_skull",
    "slime_block",
    "small_amethyst_bud",
    "small_dripleaf",
    "smithing_table",
    "smoker",
    "smooth_basalt",
    "smooth_quartz",
    "smooth_quartz_slab",
    "smooth_quartz_stairs",
    "smooth_red_sandstone",
    "smooth_red_sandstone_slab",
    "smooth_red_sandstone_stairs",
    "smooth_sandstone",
    "smooth_sandstone_slab",
    "smooth_sandstone_stairs",
    "smooth_stone",
    "smooth_stone_slab",
    "sniffer_egg",
    "snow",
    "snow_block",
    "soul_campfire",
    "soul_fire",
    "soul_lantern",
    "soul_sand",
    "soul_soil",
    "soul_torch",
    "soul_wall_torch",
    "spawner",
    "sponge",
    "spore_blossom",
    "spruce_button",
    "spruce_door",
    "spruce_fence",
    "spruce_fence_gate",
    "spruce_hanging_sign",
    "spruce_leaves",
    "spruce_log",
    "spruce_planks",
    "spruce_pressure_plate",
    "spruce_sapling",
    "spruce_shelf",
    "spruce_sign",
    "spruce_slab",
    "spruce_stairs",
    "spruce_trapdoor",
    "spruce_wall_hanging_sign",
    "spruce_wall_sign",
    "spruce_wood",
    "sticky_piston",
    "stone",
    "stone_brick_slab",
    "stone_brick_stairs",
    "stone_brick_wall",
    "stone_bricks",
    "stone_button",
    "stone_pressure_plate",
    "stone_slab",
    "stone_stairs",
    "stonecutter",
    "stripped_acacia_log",
    "stripped_acacia_wood",
    "stripped_bamboo_block",
    "stripped_birch_log",
    "stripped_birch_wood",
    "stripped_cherry_log",
    "stripped_cherry_wood",
    "stripped_crimson_hyphae",
    "stripped_crimson_stem",
    "stripped_dark_oak_log",
    "stripped_dark_oak_wood",
    "stripped_jungle_log",
    "stripped_jungle_wood",
    "stripped_mangrove_log",
    "stripped_mangrove_wood",
    "stripped_oak_log",
    "stripped_oak_wood",
    "stripped_pale_oak_log",
    "stripped_pale_oak_wood",
    "stripped_spruce_log",
    "stripped_spruce_wood",
    "stripped_warped_hyphae",
    "stripped_warped_stem",
    "structure_block",
    "structure_void",
    "sugar_cane",
    "sunflower",
    "suspicious_gravel",
    "suspicious_sand",
    "sweet_berry_bush",
    "tall_dry_grass",
    "tall_grass",
    "tall_seagrass",
    "target",
    "terracotta",
    "test_block",
    "test_instance_block",
    "tinted_glass",
    "tnt",
    "torch",
    "torchflower",
    "torchflower_crop",
    "trapped_chest",
    "trial_spawner",
    "tripwire",
    "tripwire_hook",
    "tube_coral",
    "tube_coral_block",
    "tube_coral_fan",
    "tube_coral_wall_fan",
    "tuff",
    "tuff_brick_slab",
    "tuff_brick_stairs",
    "tuff_brick_wall",
    "tuff_bricks",
    "tuff_slab",
    "tuff_stairs",
    "tuff_wall",
    "turtle_egg",
    "twisting_vines",
    "twisting_vines_plant",
    "vault",
    "verdant_froglight",
    "vine",
    "void_air",
    "wall_torch",
    "warped_button",
    "warped_door",
    "warped_fence",
    "warped_fence_gate",
    "warped_fungus",
    "warped_hanging_sign",
    "warped_hyphae",
    "warped_nylium",
    "warped_planks",
    "warped_pressure_plate",
    "warped_roots",
    "warped_shelf",
    "warped_sign",
    "warped_slab",
    "warped_stairs",
    "warped_stem",
    "warped_trapdoor",
    "warped_wall_hanging_sign",
    "warped_wall_sign",
    "warped_wart_block",
    "water",
    "water_cauldron",
    "waxed_chiseled_copper",
    "waxed_copper_bars",
    "waxed_copper_block",
    "waxed_copper_bulb",
    "waxed_copper_chain",
    "waxed_copper_chest",
    "waxed_copper_door",
    "waxed_copper_golem_statue",
    "waxed_copper_grate",
    "waxed_copper_lantern",
    "waxed_copper_trapdoor",
    "waxed_cut_copper",
    "waxed_cut_copper_slab",
    "waxed_cut_copper_stairs",
    "waxed_exposed_chiseled_copper",
    "waxed_exposed_copper",
    "waxed_exposed_copper_bars",
    "waxed_exposed_copper_bulb",
    "waxed_exposed_copper_chain",
    "waxed_exposed_copper_chest",
    "waxed_exposed_copper_door",
    "waxed_exposed_copper_golem_statue",
    "waxed_exposed_copper_grate",
    "waxed_exposed_copper_lantern",
    "waxed_exposed_copper_trapdoor",
    "waxed_exposed_cut_copper",
    "waxed_exposed_cut_copper_slab",
    "waxed_exposed_cut_copper_stairs",
    "waxed_exposed_lightning_rod",
    "waxed_lightning_rod",
    "waxed_oxidized_chiseled_copper",
    "waxed_oxidized_copper",
    "waxed_oxidized_copper_bars",
    "waxed_oxidized_copper_bulb",
    "waxed_oxidized_copper_chain",
    "waxed_oxidized_copper_chest",
    "waxed_oxidized_copper_door",
    "waxed_oxidized_copper_golem_statue",
    "waxed_oxidized_copper_grate",
    "waxed_oxidized_copper_lantern",
    "waxed_oxidized_copper_trapdoor",
    "waxed_oxidized_cut_copper",
    "waxed_oxidized_cut_copper_slab",
    "waxed_oxidized_cut_copper_stairs",
    "waxed_oxidized_lightning_rod",
    "waxed_weathered_chiseled_copper",
    "waxed_weathered_copper",
    "waxed_weathered_copper_bars",
    "waxed_weathered_copper_bulb",
    "waxed_weathered_copper_chain",
    "waxed_weathered_copper_chest",
    "waxed_weathered_copper_door",
    "waxed_weathered_copper_golem_statue",
    "waxed_weathered_copper_grate",
    "waxed_weathered_copper_lantern",
    "waxed_weathered_copper_trapdoor",
    "waxed_weathered_cut_copper",
    "waxed_weathered_cut_copper_slab",
    "waxed_weathered_cut_copper_stairs",
    "waxed_weathered_lightning_rod",
    "weathered_chiseled_copper",
    "weathered_copper",
    "weathered_copper_bars",
    "weathered_copper_bulb",
    "weathered_copper_chain",
    "weathered_copper_chest",
    "weathered_copper_door",
    "weathered_copper_golem_statue",
    "weathered_copper_grate",
    "weathered_copper_lantern",
    "weathered_copper_trapdoor",
    "weathered_cut_copper",
    "weathered_cut_copper_slab",
    "weathered_cut_copper_stairs",
    "weathered_lightning_rod",
    "weeping_vines",
    "weeping_vines_plant",
    "wet_sponge",
    "wheat",
    "white_banner",
    "white_bed",
    "white_candle",
    "white_candle_cake",
    "white_carpet",
    "white_concrete",
    "white_concrete_powder",
    "white_glazed_terracotta",
    "white_shulker_box",
    "white_stained_glass",
    "white_stained_glass_pane",
    "white_terracotta",
    "white_tulip",
    "white_wall_banner",
    "white_wool",
    "wildflowers",
    "wither_rose",
    "wither_skeleton_skull",
    "wither_skeleton_wall_skull",
    "yellow_banner",
    "yellow_bed",
    "yellow_candle",
    "yellow_candle_cake",
    "yellow_carpet",
    "yellow_concrete",
    "yellow_concrete_powder",
    "yellow_glazed_terracotta",
    "yellow_shulker_box",
    "yellow_stained_glass",
    "yellow_stained_glass_pane",
    "yellow_terracotta",
    "yellow_wall_banner",
    "yellow_wool",
    "zombie_head",
    "zombie_wall_head",
};

// ranges[]: min/max/default per block, same index order as kNames.
struct Range { uint32_t min_state; uint32_t max_state; uint32_t default_state; };
constexpr Range kRanges[kBlockCount] = {
    { 10569u, 10592u, 10578u }, // acacia_button
    { 14050u, 14113u, 14061u }, // acacia_door
    { 13666u, 13697u, 13697u }, // acacia_fence
    { 13378u, 13409u, 13385u }, // acacia_fence_gate
    { 5898u, 5961u, 5931u }, // acacia_hanging_sign
    { 364u, 391u, 391u }, // acacia_leaves
    { 148u, 150u, 149u }, // acacia_log
    { 19u, 19u, 19u }, // acacia_planks
    { 6668u, 6669u, 6669u }, // acacia_pressure_plate
    { 37u, 38u, 37u }, // acacia_sapling
    { 2399u, 2462u, 2408u }, // acacia_shelf
    { 5230u, 5261u, 5231u }, // acacia_sign
    { 13152u, 13157u, 13155u }, // acacia_slab
    { 11770u, 11849u, 11781u }, // acacia_stairs
    { 7169u, 7232u, 7184u }, // acacia_trapdoor
    { 6498u, 6505u, 6499u }, // acacia_wall_hanging_sign
    { 5650u, 5657u, 5651u }, // acacia_wall_sign
    { 213u, 215u, 214u }, // acacia_wood
    { 11206u, 11229u, 11219u }, // activator_rail
    { 0u, 0u, 0u }, // air
    { 2125u, 2125u, 2125u }, // allium
    { 23200u, 23200u, 23200u }, // amethyst_block
    { 23202u, 23213u, 23211u }, // amethyst_cluster
    { 21617u, 21617u, 21617u }, // ancient_debris
    { 6u, 6u, 6u }, // andesite
    { 16268u, 16273u, 16271u }, // andesite_slab
    { 15894u, 15973u, 15905u }, // andesite_stairs
    { 18884u, 19207u, 18887u }, // andesite_wall
    { 10993u, 10996u, 10993u }, // anvil
    { 8137u, 8140u, 8137u }, // attached_melon_stem
    { 8133u, 8136u, 8133u }, // attached_pumpkin_stem
    { 27609u, 27609u, 27609u }, // azalea
    { 504u, 531u, 531u }, // azalea_leaves
    { 2126u, 2126u, 2126u }, // azure_bluet
    { 15077u, 15088u, 15077u }, // bamboo
    { 168u, 170u, 169u }, // bamboo_block
    { 10689u, 10712u, 10698u }, // bamboo_button
    { 14370u, 14433u, 14381u }, // bamboo_door
    { 13826u, 13857u, 13857u }, // bamboo_fence
    { 13538u, 13569u, 13545u }, // bamboo_fence_gate
    { 6410u, 6473u, 6443u }, // bamboo_hanging_sign
    { 28u, 28u, 28u }, // bamboo_mosaic
    { 13188u, 13193u, 13191u }, // bamboo_mosaic_slab
    { 12250u, 12329u, 12261u }, // bamboo_mosaic_stairs
    { 27u, 27u, 27u }, // bamboo_planks
    { 6678u, 6679u, 6679u }, // bamboo_pressure_plate
    { 15076u, 15076u, 15076u }, // bamboo_sapling
    { 2463u, 2526u, 2472u }, // bamboo_shelf
    { 5422u, 5453u, 5423u }, // bamboo_sign
    { 13182u, 13187u, 13185u }, // bamboo_slab
    { 12170u, 12249u, 12181u }, // bamboo_stairs
    { 7489u, 7552u, 7504u }, // bamboo_trapdoor
    { 6562u, 6569u, 6563u }, // bamboo_wall_hanging_sign
    { 5698u, 5705u, 5699u }, // bamboo_wall_sign
    { 20540u, 20551u, 20541u }, // barrel
    { 12331u, 12332u, 12332u }, // barrier
    { 6799u, 6801u, 6800u }, // basalt
    { 9779u, 9779u, 9779u }, // beacon
    { 85u, 85u, 85u }, // bedrock
    { 21566u, 21589u, 21566u }, // bee_nest
    { 21590u, 21613u, 21590u }, // beehive
    { 14609u, 14612u, 14609u }, // beetroots
    { 20603u, 20634u, 20604u }, // bell
    { 27661u, 27692u, 27662u }, // big_dripleaf
    { 27693u, 27700u, 27694u }, // big_dripleaf_stem
    { 10521u, 10544u, 10530u }, // birch_button
    { 13922u, 13985u, 13933u }, // birch_door
    { 13602u, 13633u, 13633u }, // birch_fence
    { 13314u, 13345u, 13321u }, // birch_fence_gate
    { 5834u, 5897u, 5867u }, // birch_hanging_sign
    { 308u, 335u, 335u }, // birch_leaves
    { 142u, 144u, 143u }, // birch_log
    { 17u, 17u, 17u }, // birch_planks
    { 6664u, 6665u, 6665u }, // birch_pressure_plate
    { 33u, 34u, 33u }, // birch_sapling
    { 2527u, 2590u, 2536u }, // birch_shelf
    { 5198u, 5229u, 5199u }, // birch_sign
    { 13140u, 13145u, 13143u }, // birch_slab
    { 9607u, 9686u, 9618u }, // birch_stairs
    { 7041u, 7104u, 7056u }, // birch_trapdoor
    { 6490u, 6497u, 6491u }, // birch_wall_hanging_sign
    { 5642u, 5649u, 5643u }, // birch_wall_sign
    { 207u, 209u, 208u }, // birch_wood
    { 12965u, 12980u, 12965u }, // black_banner
    { 1971u, 1986u, 1974u }, // black_bed
    { 23150u, 23165u, 23153u }, // black_candle
    { 23198u, 23199u, 23199u }, // black_candle_cake
    { 12709u, 12709u, 12709u }, // black_carpet
    { 14843u, 14843u, 14843u }, // black_concrete
    { 14859u, 14859u, 14859u }, // black_concrete_powder
    { 14824u, 14827u, 14824u }, // black_glazed_terracotta
    { 14758u, 14763u, 14762u }, // black_shulker_box
    { 6912u, 6912u, 6912u }, // black_stained_glass
    { 11738u, 11769u, 11769u }, // black_stained_glass_pane
    { 11257u, 11257u, 11257u }, // black_terracotta
    { 13041u, 13044u, 13041u }, // black_wall_banner
    { 2108u, 2108u, 2108u }, // black_wool
    { 21629u, 21629u, 21629u }, // blackstone
    { 22034u, 22039u, 22037u }, // blackstone_slab
    { 21630u, 21709u, 21641u }, // blackstone_stairs
    { 21710u, 22033u, 21713u }, // blackstone_wall
    { 20560u, 20567u, 20561u }, // blast_furnace
    { 12901u, 12916u, 12901u }, // blue_banner
    { 1907u, 1922u, 1910u }, // blue_bed
    { 23086u, 23101u, 23089u }, // blue_candle
    { 23190u, 23191u, 23191u }, // blue_candle_cake
    { 12705u, 12705u, 12705u }, // blue_carpet
    { 14839u, 14839u, 14839u }, // blue_concrete
    { 14855u, 14855u, 14855u }, // blue_concrete_powder
    { 14808u, 14811u, 14808u }, // blue_glazed_terracotta
    { 15073u, 15073u, 15073u }, // blue_ice
    { 2124u, 2124u, 2124u }, // blue_orchid
    { 14734u, 14739u, 14738u }, // blue_shulker_box
    { 6908u, 6908u, 6908u }, // blue_stained_glass
    { 11610u, 11641u, 11641u }, // blue_stained_glass_pane
    { 11253u, 11253u, 11253u }, // blue_terracotta
    { 13025u, 13028u, 13025u }, // blue_wall_banner
    { 2104u, 2104u, 2104u }, // blue_wool
    { 14646u, 14648u, 14647u }, // bone_block
    { 2142u, 2142u, 2142u }, // bookshelf
    { 14957u, 14958u, 14957u }, // brain_coral
    { 14941u, 14941u, 14941u }, // brain_coral_block
    { 14977u, 14978u, 14977u }, // brain_coral_fan
    { 15033u, 15040u, 15033u }, // brain_coral_wall_fan
    { 9251u, 9258u, 9258u }, // brewing_stand
    { 13230u, 13235u, 13233u }, // brick_slab
    { 8477u, 8556u, 8488u }, // brick_stairs
    { 16292u, 16615u, 16295u }, // brick_wall
    { 2139u, 2139u, 2139u }, // bricks
    { 12917u, 12932u, 12917u }, // brown_banner
    { 1923u, 1938u, 1926u }, // brown_bed
    { 23102u, 23117u, 23105u }, // brown_candle
    { 23192u, 23193u, 23193u }, // brown_candle_cake
    { 12706u, 12706u, 12706u }, // brown_carpet
    { 14840u, 14840u, 14840u }, // brown_concrete
    { 14856u, 14856u, 14856u }, // brown_concrete_powder
    { 14812u, 14815u, 14812u }, // brown_glazed_terracotta
    { 2135u, 2135u, 2135u }, // brown_mushroom
    { 7565u, 7628u, 7565u }, // brown_mushroom_block
    { 14740u, 14745u, 14744u }, // brown_shulker_box
    { 6909u, 6909u, 6909u }, // brown_stained_glass
    { 11642u, 11673u, 11673u }, // brown_stained_glass_pane
    { 11254u, 11254u, 11254u }, // brown_terracotta
    { 13029u, 13032u, 13029u }, // brown_wall_banner
    { 2105u, 2105u, 2105u }, // brown_wool
    { 15092u, 15093u, 15092u }, // bubble_column
    { 14959u, 14960u, 14959u }, // bubble_coral
    { 14942u, 14942u, 14942u }, // bubble_coral_block
    { 14979u, 14980u, 14979u }, // bubble_coral_fan
    { 15041u, 15048u, 15041u }, // bubble_coral_wall_fan
    { 23201u, 23201u, 23201u }, // budding_amethyst
    { 2051u, 2051u, 2051u }, // bush
    { 6728u, 6743u, 6728u }, // cactus
    { 6744u, 6744u, 6744u }, // cactus_flower
    { 6826u, 6832u, 6826u }, // cake
    { 24485u, 24485u, 24485u }, // calcite
    { 24584u, 24967u, 24585u }, // calibrated_sculk_sensor
    { 20675u, 20706u, 20678u }, // campfire
    { 22894u, 22909u, 22897u }, // candle
    { 23166u, 23167u, 23167u }, // candle_cake
    { 10457u, 10464u, 10457u }, // carrots
    { 20568u, 20568u, 20568u }, // cartography_table
    { 6818u, 6821u, 6818u }, // carved_pumpkin
    { 9259u, 9259u, 9259u }, // cauldron
    { 15091u, 15091u, 15091u }, // cave_air
    { 27554u, 27605u, 27555u }, // cave_vines
    { 27606u, 27607u, 27607u }, // cave_vines_plant
    { 14627u, 14638u, 14633u }, // chain_command_block
    { 10593u, 10616u, 10602u }, // cherry_button
    { 14114u, 14177u, 14125u }, // cherry_door
    { 13698u, 13729u, 13729u }, // cherry_fence
    { 13410u, 13441u, 13417u }, // cherry_fence_gate
    { 5962u, 6025u, 5995u }, // cherry_hanging_sign
    { 392u, 419u, 419u }, // cherry_leaves
    { 151u, 153u, 152u }, // cherry_log
    { 20u, 20u, 20u }, // cherry_planks
    { 6670u, 6671u, 6671u }, // cherry_pressure_plate
    { 39u, 40u, 39u }, // cherry_sapling
    { 2591u, 2654u, 2600u }, // cherry_shelf
    { 5262u, 5293u, 5263u }, // cherry_sign
    { 13158u, 13163u, 13161u }, // cherry_slab
    { 11850u, 11929u, 11861u }, // cherry_stairs
    { 7233u, 7296u, 7248u }, // cherry_trapdoor
    { 6506u, 6513u, 6507u }, // cherry_wall_hanging_sign
    { 5658u, 5665u, 5659u }, // cherry_wall_sign
    { 216u, 218u, 217u }, // cherry_wood
    { 3786u, 3809u, 3787u }, // chest
    { 10997u, 11000u, 10997u }, // chipped_anvil
    { 2143u, 2398u, 2206u }, // chiseled_bookshelf
    { 25120u, 25120u, 25120u }, // chiseled_copper
    { 29368u, 29368u, 29368u }, // chiseled_deepslate
    { 22891u, 22891u, 22891u }, // chiseled_nether_bricks
    { 22043u, 22043u, 22043u }, // chiseled_polished_blackstone
    { 11122u, 11122u, 11122u }, // chiseled_quartz_block
    { 13046u, 13046u, 13046u }, // chiseled_red_sandstone
    { 9132u, 9132u, 9132u }, // chiseled_resin_bricks
    { 579u, 579u, 579u }, // chiseled_sandstone
    { 7556u, 7556u, 7556u }, // chiseled_stone_bricks
    { 24072u, 24072u, 24072u }, // chiseled_tuff
    { 24484u, 24484u, 24484u }, // chiseled_tuff_bricks
    { 14504u, 14509u, 14504u }, // chorus_flower
    { 14440u, 14503u, 14503u }, // chorus_plant
    { 6745u, 6745u, 6745u }, // clay
    { 29667u, 29667u, 29667u }, // closed_eyeblossom
    { 12711u, 12711u, 12711u }, // coal_block
    { 133u, 133u, 133u }, // coal_ore
    { 11u, 11u, 11u }, // coarse_dirt
    { 27724u, 27724u, 27724u }, // cobbled_deepslate
    { 27805u, 27810u, 27808u }, // cobbled_deepslate_slab
    { 27725u, 27804u, 27736u }, // cobbled_deepslate_stairs
    { 27811u, 28134u, 27814u }, // cobbled_deepslate_wall
    { 14u, 14u, 14u }, // cobblestone
    { 13224u, 13229u, 13227u }, // cobblestone_slab
    { 5546u, 5625u, 5557u }, // cobblestone_stairs
    { 9780u, 10103u, 9783u }, // cobblestone_wall
    { 2047u, 2047u, 2047u }, // cobweb
    { 9280u, 9291u, 9280u }, // cocoa
    { 9767u, 9778u, 9773u }, // command_block
    { 11061u, 11076u, 11062u }, // comparator
    { 21541u, 21549u, 21541u }, // composter
    { 15074u, 15075u, 15074u }, // conduit
    { 7789u, 7820u, 7820u }, // copper_bars
    { 25107u, 25107u, 25107u }, // copper_block
    { 26861u, 26864u, 26864u }, // copper_bulb
    { 8051u, 8056u, 8054u }, // copper_chain
    { 26893u, 26916u, 26894u }, // copper_chest
    { 25821u, 25884u, 25832u }, // copper_door
    { 27085u, 27116u, 27086u }, // copper_golem_statue
    { 26845u, 26846u, 26846u }, // copper_grate
    { 20643u, 20646u, 20646u }, // copper_lantern
    { 25111u, 25111u, 25111u }, // copper_ore
    { 6810u, 6810u, 6810u }, // copper_torch
    { 26333u, 26396u, 26348u }, // copper_trapdoor
    { 6811u, 6814u, 6811u }, // copper_wall_torch
    { 2132u, 2132u, 2132u }, // cornflower
    { 29369u, 29369u, 29369u }, // cracked_deepslate_bricks
    { 29370u, 29370u, 29370u }, // cracked_deepslate_tiles
    { 22892u, 22892u, 22892u }, // cracked_nether_bricks
    { 22042u, 22042u, 22042u }, // cracked_polished_blackstone_bricks
    { 7555u, 7555u, 7555u }, // cracked_stone_bricks
    { 29407u, 29454u, 29452u }, // crafter
    { 5109u, 5109u, 5109u }, // crafting_table
    { 3688u, 3705u, 3695u }, // creaking_heart
    { 10873u, 10904u, 10889u }, // creeper_head
    { 10905u, 10912u, 10906u }, // creeper_wall_head
    { 21264u, 21287u, 21273u }, // crimson_button
    { 21312u, 21375u, 21323u }, // crimson_door
    { 20848u, 20879u, 20879u }, // crimson_fence
    { 21040u, 21071u, 21047u }, // crimson_fence_gate
    { 20773u, 20773u, 20773u }, // crimson_fungus
    { 6218u, 6281u, 6251u }, // crimson_hanging_sign
    { 20766u, 20768u, 20767u }, // crimson_hyphae
    { 20772u, 20772u, 20772u }, // crimson_nylium
    { 20830u, 20830u, 20830u }, // crimson_planks
    { 20844u, 20845u, 20845u }, // crimson_pressure_plate
    { 20829u, 20829u, 20829u }, // crimson_roots
    { 2655u, 2718u, 2664u }, // crimson_shelf
    { 21440u, 21471u, 21441u }, // crimson_sign
    { 20832u, 20837u, 20835u }, // crimson_slab
    { 21104u, 21183u, 21115u }, // crimson_stairs
    { 20760u, 20762u, 20761u }, // crimson_stem
    { 20912u, 20975u, 20927u }, // crimson_trapdoor
    { 6546u, 6553u, 6547u }, // crimson_wall_hanging_sign
    { 21504u, 21511u, 21505u }, // crimson_wall_sign
    { 21618u, 21618u, 21618u }, // crying_obsidian
    { 25116u, 25116u, 25116u }, // cut_copper
    { 25463u, 25468u, 25466u }, // cut_copper_slab
    { 25365u, 25444u, 25376u }, // cut_copper_stairs
    { 13047u, 13047u, 13047u }, // cut_red_sandstone
    { 13266u, 13271u, 13269u }, // cut_red_sandstone_slab
    { 580u, 580u, 580u }, // cut_sandstone
    { 13212u, 13217u, 13215u }, // cut_sandstone_slab
    { 12869u, 12884u, 12869u }, // cyan_banner
    { 1875u, 1890u, 1878u }, // cyan_bed
    { 23054u, 23069u, 23057u }, // cyan_candle
    { 23186u, 23187u, 23187u }, // cyan_candle_cake
    { 12703u, 12703u, 12703u }, // cyan_carpet
    { 14837u, 14837u, 14837u }, // cyan_concrete
    { 14853u, 14853u, 14853u }, // cyan_concrete_powder
    { 14800u, 14803u, 14800u }, // cyan_glazed_terracotta
    { 14722u, 14727u, 14726u }, // cyan_shulker_box
    { 6906u, 6906u, 6906u }, // cyan_stained_glass
    { 11546u, 11577u, 11577u }, // cyan_stained_glass_pane
    { 11251u, 11251u, 11251u }, // cyan_terracotta
    { 13017u, 13020u, 13017u }, // cyan_wall_banner
    { 2102u, 2102u, 2102u }, // cyan_wool
    { 11001u, 11004u, 11001u }, // damaged_anvil
    { 2121u, 2121u, 2121u }, // dandelion
    { 10617u, 10640u, 10626u }, // dark_oak_button
    { 14178u, 14241u, 14189u }, // dark_oak_door
    { 13730u, 13761u, 13761u }, // dark_oak_fence
    { 13442u, 13473u, 13449u }, // dark_oak_fence_gate
    { 6090u, 6153u, 6123u }, // dark_oak_hanging_sign
    { 420u, 447u, 447u }, // dark_oak_leaves
    { 154u, 156u, 155u }, // dark_oak_log
    { 21u, 21u, 21u }, // dark_oak_planks
    { 6672u, 6673u, 6673u }, // dark_oak_pressure_plate
    { 41u, 42u, 41u }, // dark_oak_sapling
    { 2719u, 2782u, 2728u }, // dark_oak_shelf
    { 5326u, 5357u, 5327u }, // dark_oak_sign
    { 13164u, 13169u, 13167u }, // dark_oak_slab
    { 11930u, 12009u, 11941u }, // dark_oak_stairs
    { 7297u, 7360u, 7312u }, // dark_oak_trapdoor
    { 6522u, 6529u, 6523u }, // dark_oak_wall_hanging_sign
    { 5674u, 5681u, 5675u }, // dark_oak_wall_sign
    { 219u, 221u, 220u }, // dark_oak_wood
    { 12431u, 12431u, 12431u }, // dark_prismarine
    { 12684u, 12689u, 12687u }, // dark_prismarine_slab
    { 12592u, 12671u, 12603u }, // dark_prismarine_stairs
    { 11077u, 11108u, 11093u }, // daylight_detector
    { 14947u, 14948u, 14947u }, // dead_brain_coral
    { 14936u, 14936u, 14936u }, // dead_brain_coral_block
    { 14967u, 14968u, 14967u }, // dead_brain_coral_fan
    { 14993u, 15000u, 14993u }, // dead_brain_coral_wall_fan
    { 14949u, 14950u, 14949u }, // dead_bubble_coral
    { 14937u, 14937u, 14937u }, // dead_bubble_coral_block
    { 14969u, 14970u, 14969u }, // dead_bubble_coral_fan
    { 15001u, 15008u, 15001u }, // dead_bubble_coral_wall_fan
    { 2050u, 2050u, 2050u }, // dead_bush
    { 14951u, 14952u, 14951u }, // dead_fire_coral
    { 14938u, 14938u, 14938u }, // dead_fire_coral_block
    { 14971u, 14972u, 14971u }, // dead_fire_coral_fan
    { 15009u, 15016u, 15009u }, // dead_fire_coral_wall_fan
    { 14953u, 14954u, 14953u }, // dead_horn_coral
    { 14939u, 14939u, 14939u }, // dead_horn_coral_block
    { 14973u, 14974u, 14973u }, // dead_horn_coral_fan
    { 15017u, 15024u, 15017u }, // dead_horn_coral_wall_fan
    { 14945u, 14946u, 14945u }, // dead_tube_coral
    { 14935u, 14935u, 14935u }, // dead_tube_coral_block
    { 14965u, 14966u, 14965u }, // dead_tube_coral_fan
    { 14985u, 14992u, 14985u }, // dead_tube_coral_wall_fan
    { 29391u, 29406u, 29400u }, // decorated_pot
    { 27721u, 27723u, 27722u }, // deepslate
    { 29038u, 29043u, 29041u }, // deepslate_brick_slab
    { 28958u, 29037u, 28969u }, // deepslate_brick_stairs
    { 29044u, 29367u, 29047u }, // deepslate_brick_wall
    { 28957u, 28957u, 28957u }, // deepslate_bricks
    { 134u, 134u, 134u }, // deepslate_coal_ore
    { 25112u, 25112u, 25112u }, // deepslate_copper_ore
    { 5107u, 5107u, 5107u }, // deepslate_diamond_ore
    { 9373u, 9373u, 9373u }, // deepslate_emerald_ore
    { 130u, 130u, 130u }, // deepslate_gold_ore
    { 132u, 132u, 132u }, // deepslate_iron_ore
    { 564u, 564u, 564u }, // deepslate_lapis_ore
    { 6682u, 6683u, 6683u }, // deepslate_redstone_ore
    { 28627u, 28632u, 28630u }, // deepslate_tile_slab
    { 28547u, 28626u, 28558u }, // deepslate_tile_stairs
    { 28633u, 28956u, 28636u }, // deepslate_tile_wall
    { 28546u, 28546u, 28546u }, // deepslate_tiles
    { 2011u, 2034u, 2024u }, // detector_rail
    { 5108u, 5108u, 5108u }, // diamond_block
    { 5106u, 5106u, 5106u }, // diamond_ore
    { 4u, 4u, 4u }, // diorite
    { 16286u, 16291u, 16289u }, // diorite_slab
    { 16134u, 16213u, 16145u }, // diorite_stairs
    { 20180u, 20503u, 20183u }, // diorite_wall
    { 10u, 10u, 10u }, // dirt
    { 14613u, 14613u, 14613u }, // dirt_path
    { 566u, 577u, 567u }, // dispenser
    { 9277u, 9277u, 9277u }, // dragon_egg
    { 10913u, 10944u, 10929u }, // dragon_head
    { 10945u, 10952u, 10946u }, // dragon_wall_head
    { 14903u, 14934u, 14904u }, // dried_ghast
    { 14887u, 14887u, 14887u }, // dried_kelp_block
    { 27553u, 27553u, 27553u }, // dripstone_block
    { 11230u, 11241u, 11231u }, // dropper
    { 9526u, 9526u, 9526u }, // emerald_block
    { 9372u, 9372u, 9372u }, // emerald_ore
    { 9250u, 9250u, 9250u }, // enchanting_table
    { 14614u, 14614u, 14614u }, // end_gateway
    { 9267u, 9267u, 9267u }, // end_portal
    { 9268u, 9275u, 9272u }, // end_portal_frame
    { 14434u, 14439u, 14438u }, // end_rod
    { 9276u, 9276u, 9276u }, // end_stone
    { 16244u, 16249u, 16247u }, // end_stone_brick_slab
    { 15494u, 15573u, 15505u }, // end_stone_brick_stairs
    { 19856u, 20179u, 19859u }, // end_stone_brick_wall
    { 14594u, 14594u, 14594u }, // end_stone_bricks
    { 9374u, 9381u, 9375u }, // ender_chest
    { 25119u, 25119u, 25119u }, // exposed_chiseled_copper
    { 25108u, 25108u, 25108u }, // exposed_copper
    { 7821u, 7852u, 7852u }, // exposed_copper_bars
    { 26865u, 26868u, 26868u }, // exposed_copper_bulb
    { 8057u, 8062u, 8060u }, // exposed_copper_chain
    { 26917u, 26940u, 26918u }, // exposed_copper_chest
    { 25885u, 25948u, 25896u }, // exposed_copper_door
    { 27117u, 27148u, 27118u }, // exposed_copper_golem_statue
    { 26847u, 26848u, 26848u }, // exposed_copper_grate
    { 20647u, 20650u, 20650u }, // exposed_copper_lantern
    { 26397u, 26460u, 26412u }, // exposed_copper_trapdoor
    { 25115u, 25115u, 25115u }, // exposed_cut_copper
    { 25457u, 25462u, 25460u }, // exposed_cut_copper_slab
    { 25285u, 25364u, 25296u }, // exposed_cut_copper_stairs
    { 27365u, 27388u, 27384u }, // exposed_lightning_rod
    { 5118u, 5125u, 5118u }, // farmland
    { 2049u, 2049u, 2049u }, // fern
    { 3174u, 3685u, 3205u }, // fire
    { 14961u, 14962u, 14961u }, // fire_coral
    { 14943u, 14943u, 14943u }, // fire_coral_block
    { 14981u, 14982u, 14981u }, // fire_coral_fan
    { 15049u, 15056u, 15049u }, // fire_coral_wall_fan
    { 29670u, 29670u, 29670u }, // firefly_bush
    { 20569u, 20569u, 20569u }, // fletching_table
    { 10428u, 10428u, 10428u }, // flower_pot
    { 27610u, 27610u, 27610u }, // flowering_azalea
    { 532u, 559u, 559u }, // flowering_azalea_leaves
    { 29389u, 29389u, 29389u }, // frogspawn
    { 14639u, 14642u, 14639u }, // frosted_ice
    { 5126u, 5133u, 5127u }, // furnace
    { 22454u, 22454u, 22454u }, // gilded_blackstone
    { 562u, 562u, 562u }, // glass
    { 8099u, 8130u, 8130u }, // glass_pane
    { 8189u, 8316u, 8316u }, // glow_lichen
    { 6815u, 6815u, 6815u }, // glowstone
    { 2137u, 2137u, 2137u }, // gold_block
    { 129u, 129u, 129u }, // gold_ore
    { 2u, 2u, 2u }, // granite
    { 16262u, 16267u, 16265u }, // granite_slab
    { 15814u, 15893u, 15825u }, // granite_stairs
    { 17588u, 17911u, 17591u }, // granite_wall
    { 8u, 9u, 9u }, // grass_block
    { 124u, 124u, 124u }, // gravel
    { 12837u, 12852u, 12837u }, // gray_banner
    { 1843u, 1858u, 1846u }, // gray_bed
    { 23022u, 23037u, 23025u }, // gray_candle
    { 23182u, 23183u, 23183u }, // gray_candle_cake
    { 12701u, 12701u, 12701u }, // gray_carpet
    { 14835u, 14835u, 14835u }, // gray_concrete
    { 14851u, 14851u, 14851u }, // gray_concrete_powder
    { 14792u, 14795u, 14792u }, // gray_glazed_terracotta
    { 14710u, 14715u, 14714u }, // gray_shulker_box
    { 6904u, 6904u, 6904u }, // gray_stained_glass
    { 11482u, 11513u, 11513u }, // gray_stained_glass_pane
    { 11249u, 11249u, 11249u }, // gray_terracotta
    { 13009u, 13012u, 13009u }, // gray_wall_banner
    { 2100u, 2100u, 2100u }, // gray_wool
    { 12933u, 12948u, 12933u }, // green_banner
    { 1939u, 1954u, 1942u }, // green_bed
    { 23118u, 23133u, 23121u }, // green_candle
    { 23194u, 23195u, 23195u }, // green_candle_cake
    { 12707u, 12707u, 12707u }, // green_carpet
    { 14841u, 14841u, 14841u }, // green_concrete
    { 14857u, 14857u, 14857u }, // green_concrete_powder
    { 14816u, 14819u, 14816u }, // green_glazed_terracotta
    { 14746u, 14751u, 14750u }, // green_shulker_box
    { 6910u, 6910u, 6910u }, // green_stained_glass
    { 11674u, 11705u, 11705u }, // green_stained_glass_pane
    { 11255u, 11255u, 11255u }, // green_terracotta
    { 13033u, 13036u, 13033u }, // green_wall_banner
    { 2106u, 2106u, 2106u }, // green_wool
    { 20570u, 20581u, 20574u }, // grindstone
    { 27717u, 27718u, 27718u }, // hanging_roots
    { 12691u, 12693u, 12692u }, // hay_block
    { 29499u, 29500u, 29500u }, // heavy_core
    { 11045u, 11060u, 11045u }, // heavy_weighted_pressure_plate
    { 21614u, 21614u, 21614u }, // honey_block
    { 21615u, 21615u, 21615u }, // honeycomb_block
    { 11111u, 11120u, 11111u }, // hopper
    { 14963u, 14964u, 14963u }, // horn_coral
    { 14944u, 14944u, 14944u }, // horn_coral_block
    { 14983u, 14984u, 14983u }, // horn_coral_fan
    { 15057u, 15064u, 15057u }, // horn_coral_wall_fan
    { 6726u, 6726u, 6726u }, // ice
    { 7564u, 7564u, 7564u }, // infested_chiseled_stone_bricks
    { 7560u, 7560u, 7560u }, // infested_cobblestone
    { 7563u, 7563u, 7563u }, // infested_cracked_stone_bricks
    { 29371u, 29373u, 29372u }, // infested_deepslate
    { 7562u, 7562u, 7562u }, // infested_mossy_stone_bricks
    { 7559u, 7559u, 7559u }, // infested_stone
    { 7561u, 7561u, 7561u }, // infested_stone_bricks
    { 7757u, 7788u, 7788u }, // iron_bars
    { 2138u, 2138u, 2138u }, // iron_block
    { 8045u, 8050u, 8048u }, // iron_chain
    { 6596u, 6659u, 6607u }, // iron_door
    { 131u, 131u, 131u }, // iron_ore
    { 12365u, 12428u, 12380u }, // iron_trapdoor
    { 6822u, 6825u, 6822u }, // jack_o_lantern
    { 21524u, 21535u, 21534u }, // jigsaw
    { 6762u, 6763u, 6763u }, // jukebox
    { 10545u, 10568u, 10554u }, // jungle_button
    { 13986u, 14049u, 13997u }, // jungle_door
    { 13634u, 13665u, 13665u }, // jungle_fence
    { 13346u, 13377u, 13353u }, // jungle_fence_gate
    { 6026u, 6089u, 6059u }, // jungle_hanging_sign
    { 336u, 363u, 363u }, // jungle_leaves
    { 145u, 147u, 146u }, // jungle_log
    { 18u, 18u, 18u }, // jungle_planks
    { 6666u, 6667u, 6667u }, // jungle_pressure_plate
    { 35u, 36u, 35u }, // jungle_sapling
    { 2783u, 2846u, 2792u }, // jungle_shelf
    { 5294u, 5325u, 5295u }, // jungle_sign
    { 13146u, 13151u, 13149u }, // jungle_slab
    { 9687u, 9766u, 9698u }, // jungle_stairs
    { 7105u, 7168u, 7120u }, // jungle_trapdoor
    { 6514u, 6521u, 6515u }, // jungle_wall_hanging_sign
    { 5666u, 5673u, 5667u }, // jungle_wall_sign
    { 210u, 212u, 211u }, // jungle_wood
    { 14860u, 14885u, 14860u }, // kelp
    { 14886u, 14886u, 14886u }, // kelp_plant
    { 5518u, 5525u, 5519u }, // ladder
    { 20635u, 20638u, 20638u }, // lantern
    { 565u, 565u, 565u }, // lapis_block
    { 563u, 563u, 563u }, // lapis_ore
    { 23214u, 23225u, 23223u }, // large_amethyst_bud
    { 12723u, 12724u, 12724u }, // large_fern
    { 102u, 117u, 102u }, // lava
    { 9263u, 9263u, 9263u }, // lava_cauldron
    { 27644u, 27659u, 27644u }, // leaf_litter
    { 20582u, 20597u, 20585u }, // lectern
    { 6570u, 6593u, 6579u }, // lever
    { 12333u, 12364u, 12364u }, // light
    { 12773u, 12788u, 12773u }, // light_blue_banner
    { 1779u, 1794u, 1782u }, // light_blue_bed
    { 22958u, 22973u, 22961u }, // light_blue_candle
    { 23174u, 23175u, 23175u }, // light_blue_candle_cake
    { 12697u, 12697u, 12697u }, // light_blue_carpet
    { 14831u, 14831u, 14831u }, // light_blue_concrete
    { 14847u, 14847u, 14847u }, // light_blue_concrete_powder
    { 14776u, 14779u, 14776u }, // light_blue_glazed_terracotta
    { 14686u, 14691u, 14690u }, // light_blue_shulker_box
    { 6900u, 6900u, 6900u }, // light_blue_stained_glass
    { 11354u, 11385u, 11385u }, // light_blue_stained_glass_pane
    { 11245u, 11245u, 11245u }, // light_blue_terracotta
    { 12993u, 12996u, 12993u }, // light_blue_wall_banner
    { 2096u, 2096u, 2096u }, // light_blue_wool
    { 12853u, 12868u, 12853u }, // light_gray_banner
    { 1859u, 1874u, 1862u }, // light_gray_bed
    { 23038u, 23053u, 23041u }, // light_gray_candle
    { 23184u, 23185u, 23185u }, // light_gray_candle_cake
    { 12702u, 12702u, 12702u }, // light_gray_carpet
    { 14836u, 14836u, 14836u }, // light_gray_concrete
    { 14852u, 14852u, 14852u }, // light_gray_concrete_powder
    { 14796u, 14799u, 14796u }, // light_gray_glazed_terracotta
    { 14716u, 14721u, 14720u }, // light_gray_shulker_box
    { 6905u, 6905u, 6905u }, // light_gray_stained_glass
    { 11514u, 11545u, 11545u }, // light_gray_stained_glass_pane
    { 11250u, 11250u, 11250u }, // light_gray_terracotta
    { 13013u, 13016u, 13013u }, // light_gray_wall_banner
    { 2101u, 2101u, 2101u }, // light_gray_wool
    { 11029u, 11044u, 11029u }, // light_weighted_pressure_plate
    { 27341u, 27364u, 27360u }, // lightning_rod
    { 12715u, 12716u, 12716u }, // lilac
    { 2134u, 2134u, 2134u }, // lily_of_the_valley
    { 8719u, 8719u, 8719u }, // lily_pad
    { 12805u, 12820u, 12805u }, // lime_banner
    { 1811u, 1826u, 1814u }, // lime_bed
    { 22990u, 23005u, 22993u }, // lime_candle
    { 23178u, 23179u, 23179u }, // lime_candle_cake
    { 12699u, 12699u, 12699u }, // lime_carpet
    { 14833u, 14833u, 14833u }, // lime_concrete
    { 14849u, 14849u, 14849u }, // lime_concrete_powder
    { 14784u, 14787u, 14784u }, // lime_glazed_terracotta
    { 14698u, 14703u, 14702u }, // lime_shulker_box
    { 6902u, 6902u, 6902u }, // lime_stained_glass
    { 11418u, 11449u, 11449u }, // lime_stained_glass_pane
    { 11247u, 11247u, 11247u }, // lime_terracotta
    { 13001u, 13004u, 13001u }, // lime_wall_banner
    { 2098u, 2098u, 2098u }, // lime_wool
    { 21628u, 21628u, 21628u }, // lodestone
    { 20536u, 20539u, 20536u }, // loom
    { 12757u, 12772u, 12757u }, // magenta_banner
    { 1763u, 1778u, 1766u }, // magenta_bed
    { 22942u, 22957u, 22945u }, // magenta_candle
    { 23172u, 23173u, 23173u }, // magenta_candle_cake
    { 12696u, 12696u, 12696u }, // magenta_carpet
    { 14830u, 14830u, 14830u }, // magenta_concrete
    { 14846u, 14846u, 14846u }, // magenta_concrete_powder
    { 14772u, 14775u, 14772u }, // magenta_glazed_terracotta
    { 14680u, 14685u, 14684u }, // magenta_shulker_box
    { 6899u, 6899u, 6899u }, // magenta_stained_glass
    { 11322u, 11353u, 11353u }, // magenta_stained_glass_pane
    { 11244u, 11244u, 11244u }, // magenta_terracotta
    { 12989u, 12992u, 12989u }, // magenta_wall_banner
    { 2095u, 2095u, 2095u }, // magenta_wool
    { 14643u, 14643u, 14643u }, // magma_block
    { 10665u, 10688u, 10674u }, // mangrove_button
    { 14306u, 14369u, 14317u }, // mangrove_door
    { 13794u, 13825u, 13825u }, // mangrove_fence
    { 13506u, 13537u, 13513u }, // mangrove_fence_gate
    { 6346u, 6409u, 6379u }, // mangrove_hanging_sign
    { 476u, 503u, 503u }, // mangrove_leaves
    { 160u, 162u, 161u }, // mangrove_log
    { 26u, 26u, 26u }, // mangrove_planks
    { 6676u, 6677u, 6677u }, // mangrove_pressure_plate
    { 45u, 84u, 50u }, // mangrove_propagule
    { 163u, 164u, 164u }, // mangrove_roots
    { 2847u, 2910u, 2856u }, // mangrove_shelf
    { 5390u, 5421u, 5391u }, // mangrove_sign
    { 13176u, 13181u, 13179u }, // mangrove_slab
    { 12090u, 12169u, 12101u }, // mangrove_stairs
    { 7425u, 7488u, 7440u }, // mangrove_trapdoor
    { 6538u, 6545u, 6539u }, // mangrove_wall_hanging_sign
    { 5690u, 5697u, 5691u }, // mangrove_wall_sign
    { 222u, 224u, 223u }, // mangrove_wood
    { 23226u, 23237u, 23235u }, // medium_amethyst_bud
    { 8132u, 8132u, 8132u }, // melon
    { 8149u, 8156u, 8149u }, // melon_stem
    { 27660u, 27660u, 27660u }, // moss_block
    { 27611u, 27611u, 27611u }, // moss_carpet
    { 3167u, 3167u, 3167u }, // mossy_cobblestone
    { 16238u, 16243u, 16241u }, // mossy_cobblestone_slab
    { 15414u, 15493u, 15425u }, // mossy_cobblestone_stairs
    { 10104u, 10427u, 10107u }, // mossy_cobblestone_wall
    { 16226u, 16231u, 16229u }, // mossy_stone_brick_slab
    { 15254u, 15333u, 15265u }, // mossy_stone_brick_stairs
    { 17264u, 17587u, 17267u }, // mossy_stone_brick_wall
    { 7554u, 7554u, 7554u }, // mossy_stone_bricks
    { 2109u, 2120u, 2109u }, // moving_piston
    { 27720u, 27720u, 27720u }, // mud
    { 13242u, 13247u, 13245u }, // mud_brick_slab
    { 8637u, 8716u, 8648u }, // mud_brick_stairs
    { 18236u, 18559u, 18239u }, // mud_brick_wall
    { 7558u, 7558u, 7558u }, // mud_bricks
    { 165u, 167u, 166u }, // muddy_mangrove_roots
    { 7693u, 7756u, 7693u }, // mushroom_stem
    { 8717u, 8718u, 8718u }, // mycelium
    { 9134u, 9165u, 9165u }, // nether_brick_fence
    { 13248u, 13253u, 13251u }, // nether_brick_slab
    { 9166u, 9245u, 9177u }, // nether_brick_stairs
    { 18560u, 18883u, 18563u }, // nether_brick_wall
    { 9133u, 9133u, 9133u }, // nether_bricks
    { 135u, 135u, 135u }, // nether_gold_ore
    { 6816u, 6817u, 6816u }, // nether_portal
    { 11110u, 11110u, 11110u }, // nether_quartz_ore
    { 20759u, 20759u, 20759u }, // nether_sprouts
    { 9246u, 9249u, 9246u }, // nether_wart
    { 14644u, 14644u, 14644u }, // nether_wart_block
    { 21616u, 21616u, 21616u }, // netherite_block
    { 6796u, 6796u, 6796u }, // netherrack
    { 581u, 1730u, 582u }, // note_block
    { 10473u, 10496u, 10482u }, // oak_button
    { 5454u, 5517u, 5465u }, // oak_door
    { 6764u, 6795u, 6795u }, // oak_fence
    { 8445u, 8476u, 8452u }, // oak_fence_gate
    { 5706u, 5769u, 5739u }, // oak_hanging_sign
    { 252u, 279u, 279u }, // oak_leaves
    { 136u, 138u, 137u }, // oak_log
    { 15u, 15u, 15u }, // oak_planks
    { 6660u, 6661u, 6661u }, // oak_pressure_plate
    { 29u, 30u, 29u }, // oak_sapling
    { 2911u, 2974u, 2920u }, // oak_shelf
    { 5134u, 5165u, 5135u }, // oak_sign
    { 13128u, 13133u, 13131u }, // oak_slab
    { 3706u, 3785u, 3717u }, // oak_stairs
    { 6913u, 6976u, 6928u }, // oak_trapdoor
    { 6474u, 6481u, 6475u }, // oak_wall_hanging_sign
    { 5626u, 5633u, 5627u }, // oak_wall_sign
    { 201u, 203u, 202u }, // oak_wood
    { 14650u, 14661u, 14655u }, // observer
    { 3168u, 3168u, 3168u }, // obsidian
    { 29380u, 29382u, 29381u }, // ochre_froglight
    { 29666u, 29666u, 29666u }, // open_eyeblossom
    { 12741u, 12756u, 12741u }, // orange_banner
    { 1747u, 1762u, 1750u }, // orange_bed
    { 22926u, 22941u, 22929u }, // orange_candle
    { 23170u, 23171u, 23171u }, // orange_candle_cake
    { 12695u, 12695u, 12695u }, // orange_carpet
    { 14829u, 14829u, 14829u }, // orange_concrete
    { 14845u, 14845u, 14845u }, // orange_concrete_powder
    { 14768u, 14771u, 14768u }, // orange_glazed_terracotta
    { 14674u, 14679u, 14678u }, // orange_shulker_box
    { 6898u, 6898u, 6898u }, // orange_stained_glass
    { 11290u, 11321u, 11321u }, // orange_stained_glass_pane
    { 11243u, 11243u, 11243u }, // orange_terracotta
    { 2128u, 2128u, 2128u }, // orange_tulip
    { 12985u, 12988u, 12985u }, // orange_wall_banner
    { 2094u, 2094u, 2094u }, // orange_wool
    { 2131u, 2131u, 2131u }, // oxeye_daisy
    { 25117u, 25117u, 25117u }, // oxidized_chiseled_copper
    { 25110u, 25110u, 25110u }, // oxidized_copper
    { 7885u, 7916u, 7916u }, // oxidized_copper_bars
    { 26873u, 26876u, 26876u }, // oxidized_copper_bulb
    { 8069u, 8074u, 8072u }, // oxidized_copper_chain
    { 26965u, 26988u, 26966u }, // oxidized_copper_chest
    { 25949u, 26012u, 25960u }, // oxidized_copper_door
    { 27181u, 27212u, 27182u }, // oxidized_copper_golem_statue
    { 26851u, 26852u, 26852u }, // oxidized_copper_grate
    { 20655u, 20658u, 20658u }, // oxidized_copper_lantern
    { 26461u, 26524u, 26476u }, // oxidized_copper_trapdoor
    { 25113u, 25113u, 25113u }, // oxidized_cut_copper
    { 25445u, 25450u, 25448u }, // oxidized_cut_copper_slab
    { 25125u, 25204u, 25136u }, // oxidized_cut_copper_stairs
    { 27413u, 27436u, 27432u }, // oxidized_lightning_rod
    { 12712u, 12712u, 12712u }, // packed_ice
    { 7557u, 7557u, 7557u }, // packed_mud
    { 29664u, 29665u, 29664u }, // pale_hanging_moss
    { 29501u, 29501u, 29501u }, // pale_moss_block
    { 29502u, 29663u, 29502u }, // pale_moss_carpet
    { 10641u, 10664u, 10650u }, // pale_oak_button
    { 14242u, 14305u, 14253u }, // pale_oak_door
    { 13762u, 13793u, 13793u }, // pale_oak_fence
    { 13474u, 13505u, 13481u }, // pale_oak_fence_gate
    { 6154u, 6217u, 6187u }, // pale_oak_hanging_sign
    { 448u, 475u, 475u }, // pale_oak_leaves
    { 157u, 159u, 158u }, // pale_oak_log
    { 25u, 25u, 25u }, // pale_oak_planks
    { 6674u, 6675u, 6675u }, // pale_oak_pressure_plate
    { 43u, 44u, 43u }, // pale_oak_sapling
    { 2975u, 3038u, 2984u }, // pale_oak_shelf
    { 5358u, 5389u, 5359u }, // pale_oak_sign
    { 13170u, 13175u, 13173u }, // pale_oak_slab
    { 12010u, 12089u, 12021u }, // pale_oak_stairs
    { 7361u, 7424u, 7376u }, // pale_oak_trapdoor
    { 6530u, 6537u, 6531u }, // pale_oak_wall_hanging_sign
    { 5682u, 5689u, 5683u }, // pale_oak_wall_sign
    { 22u, 24u, 23u }, // pale_oak_wood
    { 29386u, 29388u, 29387u }, // pearlescent_froglight
    { 12719u, 12720u, 12720u }, // peony
    { 13218u, 13223u, 13221u }, // petrified_oak_slab
    { 10953u, 10984u, 10969u }, // piglin_head
    { 10985u, 10992u, 10986u }, // piglin_wall_head
    { 12821u, 12836u, 12821u }, // pink_banner
    { 1827u, 1842u, 1830u }, // pink_bed
    { 23006u, 23021u, 23009u }, // pink_candle
    { 23180u, 23181u, 23181u }, // pink_candle_cake
    { 12700u, 12700u, 12700u }, // pink_carpet
    { 14834u, 14834u, 14834u }, // pink_concrete
    { 14850u, 14850u, 14850u }, // pink_concrete_powder
    { 14788u, 14791u, 14788u }, // pink_glazed_terracotta
    { 27612u, 27627u, 27612u }, // pink_petals
    { 14704u, 14709u, 14708u }, // pink_shulker_box
    { 6903u, 6903u, 6903u }, // pink_stained_glass
    { 11450u, 11481u, 11481u }, // pink_stained_glass_pane
    { 11248u, 11248u, 11248u }, // pink_terracotta
    { 2130u, 2130u, 2130u }, // pink_tulip
    { 13005u, 13008u, 13005u }, // pink_wall_banner
    { 2099u, 2099u, 2099u }, // pink_wool
    { 2057u, 2068u, 2063u }, // piston
    { 2069u, 2092u, 2071u }, // piston_head
    { 14597u, 14606u, 14598u }, // pitcher_crop
    { 14607u, 14608u, 14608u }, // pitcher_plant
    { 10833u, 10864u, 10849u }, // player_head
    { 10865u, 10872u, 10866u }, // player_wall_head
    { 12u, 13u, 13u }, // podzol
    { 27533u, 27552u, 27538u }, // pointed_dripstone
    { 7u, 7u, 7u }, // polished_andesite
    { 16280u, 16285u, 16283u }, // polished_andesite_slab
    { 16054u, 16133u, 16065u }, // polished_andesite_stairs
    { 6802u, 6804u, 6803u }, // polished_basalt
    { 22040u, 22040u, 22040u }, // polished_blackstone
    { 22044u, 22049u, 22047u }, // polished_blackstone_brick_slab
    { 22050u, 22129u, 22061u }, // polished_blackstone_brick_stairs
    { 22130u, 22453u, 22133u }, // polished_blackstone_brick_wall
    { 22041u, 22041u, 22041u }, // polished_blackstone_bricks
    { 22543u, 22566u, 22552u }, // polished_blackstone_button
    { 22541u, 22542u, 22542u }, // polished_blackstone_pressure_plate
    { 22535u, 22540u, 22538u }, // polished_blackstone_slab
    { 22455u, 22534u, 22466u }, // polished_blackstone_stairs
    { 22567u, 22890u, 22570u }, // polished_blackstone_wall
    { 28135u, 28135u, 28135u }, // polished_deepslate
    { 28216u, 28221u, 28219u }, // polished_deepslate_slab
    { 28136u, 28215u, 28147u }, // polished_deepslate_stairs
    { 28222u, 28545u, 28225u }, // polished_deepslate_wall
    { 5u, 5u, 5u }, // polished_diorite
    { 16232u, 16237u, 16235u }, // polished_diorite_slab
    { 15334u, 15413u, 15345u }, // polished_diorite_stairs
    { 3u, 3u, 3u }, // polished_granite
    { 16214u, 16219u, 16217u }, // polished_granite_slab
    { 15094u, 15173u, 15105u }, // polished_granite_stairs
    { 23661u, 23661u, 23661u }, // polished_tuff
    { 23662u, 23667u, 23665u }, // polished_tuff_slab
    { 23668u, 23747u, 23679u }, // polished_tuff_stairs
    { 23748u, 24071u, 23751u }, // polished_tuff_wall
    { 2123u, 2123u, 2123u }, // poppy
    { 10465u, 10472u, 10465u }, // potatoes
    { 10434u, 10434u, 10434u }, // potted_acacia_sapling
    { 10443u, 10443u, 10443u }, // potted_allium
    { 29378u, 29378u, 29378u }, // potted_azalea_bush
    { 10444u, 10444u, 10444u }, // potted_azure_bluet
    { 15089u, 15089u, 15089u }, // potted_bamboo
    { 10432u, 10432u, 10432u }, // potted_birch_sapling
    { 10442u, 10442u, 10442u }, // potted_blue_orchid
    { 10454u, 10454u, 10454u }, // potted_brown_mushroom
    { 10456u, 10456u, 10456u }, // potted_cactus
    { 10435u, 10435u, 10435u }, // potted_cherry_sapling
    { 29669u, 29669u, 29669u }, // potted_closed_eyeblossom
    { 10450u, 10450u, 10450u }, // potted_cornflower
    { 21624u, 21624u, 21624u }, // potted_crimson_fungus
    { 21626u, 21626u, 21626u }, // potted_crimson_roots
    { 10440u, 10440u, 10440u }, // potted_dandelion
    { 10436u, 10436u, 10436u }, // potted_dark_oak_sapling
    { 10455u, 10455u, 10455u }, // potted_dead_bush
    { 10439u, 10439u, 10439u }, // potted_fern
    { 29379u, 29379u, 29379u }, // potted_flowering_azalea_bush
    { 10433u, 10433u, 10433u }, // potted_jungle_sapling
    { 10451u, 10451u, 10451u }, // potted_lily_of_the_valley
    { 10438u, 10438u, 10438u }, // potted_mangrove_propagule
    { 10430u, 10430u, 10430u }, // potted_oak_sapling
    { 29668u, 29668u, 29668u }, // potted_open_eyeblossom
    { 10446u, 10446u, 10446u }, // potted_orange_tulip
    { 10449u, 10449u, 10449u }, // potted_oxeye_daisy
    { 10437u, 10437u, 10437u }, // potted_pale_oak_sapling
    { 10448u, 10448u, 10448u }, // potted_pink_tulip
    { 10441u, 10441u, 10441u }, // potted_poppy
    { 10453u, 10453u, 10453u }, // potted_red_mushroom
    { 10445u, 10445u, 10445u }, // potted_red_tulip
    { 10431u, 10431u, 10431u }, // potted_spruce_sapling
    { 10429u, 10429u, 10429u }, // potted_torchflower
    { 21625u, 21625u, 21625u }, // potted_warped_fungus
    { 21627u, 21627u, 21627u }, // potted_warped_roots
    { 10447u, 10447u, 10447u }, // potted_white_tulip
    { 10452u, 10452u, 10452u }, // potted_wither_rose
    { 24487u, 24487u, 24487u }, // powder_snow
    { 9264u, 9266u, 9264u }, // powder_snow_cauldron
    { 1987u, 2010u, 2000u }, // powered_rail
    { 12429u, 12429u, 12429u }, // prismarine
    { 12678u, 12683u, 12681u }, // prismarine_brick_slab
    { 12512u, 12591u, 12523u }, // prismarine_brick_stairs
    { 12430u, 12430u, 12430u }, // prismarine_bricks
    { 12672u, 12677u, 12675u }, // prismarine_slab
    { 12432u, 12511u, 12443u }, // prismarine_stairs
    { 16616u, 16939u, 16619u }, // prismarine_wall
    { 8131u, 8131u, 8131u }, // pumpkin
    { 8141u, 8148u, 8141u }, // pumpkin_stem
    { 12885u, 12900u, 12885u }, // purple_banner
    { 1891u, 1906u, 1894u }, // purple_bed
    { 23070u, 23085u, 23073u }, // purple_candle
    { 23188u, 23189u, 23189u }, // purple_candle_cake
    { 12704u, 12704u, 12704u }, // purple_carpet
    { 14838u, 14838u, 14838u }, // purple_concrete
    { 14854u, 14854u, 14854u }, // purple_concrete_powder
    { 14804u, 14807u, 14804u }, // purple_glazed_terracotta
    { 14728u, 14733u, 14732u }, // purple_shulker_box
    { 6907u, 6907u, 6907u }, // purple_stained_glass
    { 11578u, 11609u, 11609u }, // purple_stained_glass_pane
    { 11252u, 11252u, 11252u }, // purple_terracotta
    { 13021u, 13024u, 13021u }, // purple_wall_banner
    { 2103u, 2103u, 2103u }, // purple_wool
    { 14510u, 14510u, 14510u }, // purpur_block
    { 14511u, 14513u, 14512u }, // purpur_pillar
    { 13272u, 13277u, 13275u }, // purpur_slab
    { 14514u, 14593u, 14525u }, // purpur_stairs
    { 11121u, 11121u, 11121u }, // quartz_block
    { 22893u, 22893u, 22893u }, // quartz_bricks
    { 11123u, 11125u, 11124u }, // quartz_pillar
    { 13254u, 13259u, 13257u }, // quartz_slab
    { 11126u, 11205u, 11137u }, // quartz_stairs
    { 5526u, 5545u, 5527u }, // rail
    { 29376u, 29376u, 29376u }, // raw_copper_block
    { 29377u, 29377u, 29377u }, // raw_gold_block
    { 29375u, 29375u, 29375u }, // raw_iron_block
    { 12949u, 12964u, 12949u }, // red_banner
    { 1955u, 1970u, 1958u }, // red_bed
    { 23134u, 23149u, 23137u }, // red_candle
    { 23196u, 23197u, 23197u }, // red_candle_cake
    { 12708u, 12708u, 12708u }, // red_carpet
    { 14842u, 14842u, 14842u }, // red_concrete
    { 14858u, 14858u, 14858u }, // red_concrete_powder
    { 14820u, 14823u, 14820u }, // red_glazed_terracotta
    { 2136u, 2136u, 2136u }, // red_mushroom
    { 7629u, 7692u, 7629u }, // red_mushroom_block
    { 16274u, 16279u, 16277u }, // red_nether_brick_slab
    { 15974u, 16053u, 15985u }, // red_nether_brick_stairs
    { 19208u, 19531u, 19211u }, // red_nether_brick_wall
    { 14645u, 14645u, 14645u }, // red_nether_bricks
    { 123u, 123u, 123u }, // red_sand
    { 13045u, 13045u, 13045u }, // red_sandstone
    { 13260u, 13265u, 13263u }, // red_sandstone_slab
    { 13048u, 13127u, 13059u }, // red_sandstone_stairs
    { 16940u, 17263u, 16943u }, // red_sandstone_wall
    { 14752u, 14757u, 14756u }, // red_shulker_box
    { 6911u, 6911u, 6911u }, // red_stained_glass
    { 11706u, 11737u, 11737u }, // red_stained_glass_pane
    { 11256u, 11256u, 11256u }, // red_terracotta
    { 2127u, 2127u, 2127u }, // red_tulip
    { 13037u, 13040u, 13037u }, // red_wall_banner
    { 2107u, 2107u, 2107u }, // red_wool
    { 11109u, 11109u, 11109u }, // redstone_block
    { 9278u, 9279u, 9279u }, // redstone_lamp
    { 6680u, 6681u, 6681u }, // redstone_ore
    { 6684u, 6685u, 6684u }, // redstone_torch
    { 6686u, 6693u, 6686u }, // redstone_wall_torch
    { 3810u, 5105u, 4970u }, // redstone_wire
    { 29390u, 29390u, 29390u }, // reinforced_deepslate
    { 6833u, 6896u, 6836u }, // repeater
    { 14615u, 14626u, 14621u }, // repeating_command_block
    { 8720u, 8720u, 8720u }, // resin_block
    { 8802u, 8807u, 8805u }, // resin_brick_slab
    { 8722u, 8801u, 8733u }, // resin_brick_stairs
    { 8808u, 9131u, 8811u }, // resin_brick_wall
    { 8721u, 8721u, 8721u }, // resin_bricks
    { 8317u, 8444u, 8444u }, // resin_clump
    { 21619u, 21623u, 21619u }, // respawn_anchor
    { 27719u, 27719u, 27719u }, // rooted_dirt
    { 12717u, 12718u, 12718u }, // rose_bush
    { 118u, 118u, 118u }, // sand
    { 578u, 578u, 578u }, // sandstone
    { 13206u, 13211u, 13209u }, // sandstone_slab
    { 9292u, 9371u, 9303u }, // sandstone_stairs
    { 19532u, 19855u, 19535u }, // sandstone_wall
    { 20504u, 20535u, 20535u }, // scaffolding
    { 24968u, 24968u, 24968u }, // sculk
    { 25097u, 25098u, 25098u }, // sculk_catalyst
    { 24488u, 24583u, 24489u }, // sculk_sensor
    { 25099u, 25106u, 25106u }, // sculk_shrieker
    { 24969u, 25096u, 25096u }, // sculk_vein
    { 12690u, 12690u, 12690u }, // sea_lantern
    { 15065u, 15072u, 15065u }, // sea_pickle
    { 2054u, 2054u, 2054u }, // seagrass
    { 2052u, 2052u, 2052u }, // short_dry_grass
    { 2048u, 2048u, 2048u }, // short_grass
    { 20774u, 20774u, 20774u }, // shroomlight
    { 14662u, 14667u, 14666u }, // shulker_box
    { 10713u, 10744u, 10729u }, // skeleton_skull
    { 10745u, 10752u, 10746u }, // skeleton_wall_skull
    { 12330u, 12330u, 12330u }, // slime_block
    { 23238u, 23249u, 23247u }, // small_amethyst_bud
    { 27701u, 27716u, 27704u }, // small_dripleaf
    { 20598u, 20598u, 20598u }, // smithing_table
    { 20552u, 20559u, 20553u }, // smoker
    { 29374u, 29374u, 29374u }, // smooth_basalt
    { 13280u, 13280u, 13280u }, // smooth_quartz
    { 16256u, 16261u, 16259u }, // smooth_quartz_slab
    { 15734u, 15813u, 15745u }, // smooth_quartz_stairs
    { 13281u, 13281u, 13281u }, // smooth_red_sandstone
    { 16220u, 16225u, 16223u }, // smooth_red_sandstone_slab
    { 15174u, 15253u, 15185u }, // smooth_red_sandstone_stairs
    { 13279u, 13279u, 13279u }, // smooth_sandstone
    { 16250u, 16255u, 16253u }, // smooth_sandstone_slab
    { 15654u, 15733u, 15665u }, // smooth_sandstone_stairs
    { 13278u, 13278u, 13278u }, // smooth_stone
    { 13200u, 13205u, 13203u }, // smooth_stone_slab
    { 14900u, 14902u, 14900u }, // sniffer_egg
    { 6718u, 6725u, 6718u }, // snow
    { 6727u, 6727u, 6727u }, // snow_block
    { 20707u, 20738u, 20710u }, // soul_campfire
    { 3686u, 3686u, 3686u }, // soul_fire
    { 20639u, 20642u, 20642u }, // soul_lantern
    { 6797u, 6797u, 6797u }, // soul_sand
    { 6798u, 6798u, 6798u }, // soul_soil
    { 6805u, 6805u, 6805u }, // soul_torch
    { 6806u, 6809u, 6806u }, // soul_wall_torch
    { 3687u, 3687u, 3687u }, // spawner
    { 560u, 560u, 560u }, // sponge
    { 27608u, 27608u, 27608u }, // spore_blossom
    { 10497u, 10520u, 10506u }, // spruce_button
    { 13858u, 13921u, 13869u }, // spruce_door
    { 13570u, 13601u, 13601u }, // spruce_fence
    { 13282u, 13313u, 13289u }, // spruce_fence_gate
    { 5770u, 5833u, 5803u }, // spruce_hanging_sign
    { 280u, 307u, 307u }, // spruce_leaves
    { 139u, 141u, 140u }, // spruce_log
    { 16u, 16u, 16u }, // spruce_planks
    { 6662u, 6663u, 6663u }, // spruce_pressure_plate
    { 31u, 32u, 31u }, // spruce_sapling
    { 3039u, 3102u, 3048u }, // spruce_shelf
    { 5166u, 5197u, 5167u }, // spruce_sign
    { 13134u, 13139u, 13137u }, // spruce_slab
    { 9527u, 9606u, 9538u }, // spruce_stairs
    { 6977u, 7040u, 6992u }, // spruce_trapdoor
    { 6482u, 6489u, 6483u }, // spruce_wall_hanging_sign
    { 5634u, 5641u, 5635u }, // spruce_wall_sign
    { 204u, 206u, 205u }, // spruce_wood
    { 2035u, 2046u, 2041u }, // sticky_piston
    { 1u, 1u, 1u }, // stone
    { 13236u, 13241u, 13239u }, // stone_brick_slab
    { 8557u, 8636u, 8568u }, // stone_brick_stairs
    { 17912u, 18235u, 17915u }, // stone_brick_wall
    { 7553u, 7553u, 7553u }, // stone_bricks
    { 6694u, 6717u, 6703u }, // stone_button
    { 6594u, 6595u, 6595u }, // stone_pressure_plate
    { 13194u, 13199u, 13197u }, // stone_slab
    { 15574u, 15653u, 15585u }, // stone_stairs
    { 20599u, 20602u, 20599u }, // stonecutter
    { 180u, 182u, 181u }, // stripped_acacia_log
    { 237u, 239u, 238u }, // stripped_acacia_wood
    { 198u, 200u, 199u }, // stripped_bamboo_block
    { 174u, 176u, 175u }, // stripped_birch_log
    { 231u, 233u, 232u }, // stripped_birch_wood
    { 183u, 185u, 184u }, // stripped_cherry_log
    { 240u, 242u, 241u }, // stripped_cherry_wood
    { 20769u, 20771u, 20770u }, // stripped_crimson_hyphae
    { 20763u, 20765u, 20764u }, // stripped_crimson_stem
    { 186u, 188u, 187u }, // stripped_dark_oak_log
    { 243u, 245u, 244u }, // stripped_dark_oak_wood
    { 177u, 179u, 178u }, // stripped_jungle_log
    { 234u, 236u, 235u }, // stripped_jungle_wood
    { 195u, 197u, 196u }, // stripped_mangrove_log
    { 249u, 251u, 250u }, // stripped_mangrove_wood
    { 192u, 194u, 193u }, // stripped_oak_log
    { 225u, 227u, 226u }, // stripped_oak_wood
    { 189u, 191u, 190u }, // stripped_pale_oak_log
    { 246u, 248u, 247u }, // stripped_pale_oak_wood
    { 171u, 173u, 172u }, // stripped_spruce_log
    { 228u, 230u, 229u }, // stripped_spruce_wood
    { 20752u, 20754u, 20753u }, // stripped_warped_hyphae
    { 20746u, 20748u, 20747u }, // stripped_warped_stem
    { 21520u, 21523u, 21521u }, // structure_block
    { 14649u, 14649u, 14649u }, // structure_void
    { 6746u, 6761u, 6746u }, // sugar_cane
    { 12713u, 12714u, 12714u }, // sunflower
    { 125u, 128u, 125u }, // suspicious_gravel
    { 119u, 122u, 119u }, // suspicious_sand
    { 20739u, 20742u, 20739u }, // sweet_berry_bush
    { 2053u, 2053u, 2053u }, // tall_dry_grass
    { 12721u, 12722u, 12722u }, // tall_grass
    { 2055u, 2056u, 2056u }, // tall_seagrass
    { 21550u, 21565u, 21550u }, // target
    { 12710u, 12710u, 12710u }, // terracotta
    { 21536u, 21539u, 21536u }, // test_block
    { 21540u, 21540u, 21540u }, // test_instance_block
    { 24486u, 24486u, 24486u }, // tinted_glass
    { 2140u, 2141u, 2141u }, // tnt
    { 3169u, 3169u, 3169u }, // torch
    { 2122u, 2122u, 2122u }, // torchflower
    { 14595u, 14596u, 14595u }, // torchflower_crop
    { 11005u, 11028u, 11006u }, // trapped_chest
    { 29455u, 29466u, 29461u }, // trial_spawner
    { 9398u, 9525u, 9525u }, // tripwire
    { 9382u, 9397u, 9391u }, // tripwire_hook
    { 14955u, 14956u, 14955u }, // tube_coral
    { 14940u, 14940u, 14940u }, // tube_coral_block
    { 14975u, 14976u, 14975u }, // tube_coral_fan
    { 15025u, 15032u, 15025u }, // tube_coral_wall_fan
    { 23250u, 23250u, 23250u }, // tuff
    { 24074u, 24079u, 24077u }, // tuff_brick_slab
    { 24080u, 24159u, 24091u }, // tuff_brick_stairs
    { 24160u, 24483u, 24163u }, // tuff_brick_wall
    { 24073u, 24073u, 24073u }, // tuff_bricks
    { 23251u, 23256u, 23254u }, // tuff_slab
    { 23257u, 23336u, 23268u }, // tuff_stairs
    { 23337u, 23660u, 23340u }, // tuff_wall
    { 14888u, 14899u, 14888u }, // turtle_egg
    { 20802u, 20827u, 20802u }, // twisting_vines
    { 20828u, 20828u, 20828u }, // twisting_vines_plant
    { 29467u, 29498u, 29471u }, // vault
    { 29383u, 29385u, 29384u }, // verdant_froglight
    { 8157u, 8188u, 8188u }, // vine
    { 15090u, 15090u, 15090u }, // void_air
    { 3170u, 3173u, 3170u }, // wall_torch
    { 21288u, 21311u, 21297u }, // warped_button
    { 21376u, 21439u, 21387u }, // warped_door
    { 20880u, 20911u, 20911u }, // warped_fence
    { 21072u, 21103u, 21079u }, // warped_fence_gate
    { 20756u, 20756u, 20756u }, // warped_fungus
    { 6282u, 6345u, 6315u }, // warped_hanging_sign
    { 20749u, 20751u, 20750u }, // warped_hyphae
    { 20755u, 20755u, 20755u }, // warped_nylium
    { 20831u, 20831u, 20831u }, // warped_planks
    { 20846u, 20847u, 20847u }, // warped_pressure_plate
    { 20758u, 20758u, 20758u }, // warped_roots
    { 3103u, 3166u, 3112u }, // warped_shelf
    { 21472u, 21503u, 21473u }, // warped_sign
    { 20838u, 20843u, 20841u }, // warped_slab
    { 21184u, 21263u, 21195u }, // warped_stairs
    { 20743u, 20745u, 20744u }, // warped_stem
    { 20976u, 21039u, 20991u }, // warped_trapdoor
    { 6554u, 6561u, 6555u }, // warped_wall_hanging_sign
    { 21512u, 21519u, 21513u }, // warped_wall_sign
    { 20757u, 20757u, 20757u }, // warped_wart_block
    { 86u, 101u, 86u }, // water
    { 9260u, 9262u, 9260u }, // water_cauldron
    { 25124u, 25124u, 25124u }, // waxed_chiseled_copper
    { 7917u, 7948u, 7948u }, // waxed_copper_bars
    { 25469u, 25469u, 25469u }, // waxed_copper_block
    { 26877u, 26880u, 26880u }, // waxed_copper_bulb
    { 8075u, 8080u, 8078u }, // waxed_copper_chain
    { 26989u, 27012u, 26990u }, // waxed_copper_chest
    { 26077u, 26140u, 26088u }, // waxed_copper_door
    { 27213u, 27244u, 27214u }, // waxed_copper_golem_statue
    { 26853u, 26854u, 26854u }, // waxed_copper_grate
    { 20659u, 20662u, 20662u }, // waxed_copper_lantern
    { 26589u, 26652u, 26604u }, // waxed_copper_trapdoor
    { 25476u, 25476u, 25476u }, // waxed_cut_copper
    { 25815u, 25820u, 25818u }, // waxed_cut_copper_slab
    { 25717u, 25796u, 25728u }, // waxed_cut_copper_stairs
    { 25123u, 25123u, 25123u }, // waxed_exposed_chiseled_copper
    { 25471u, 25471u, 25471u }, // waxed_exposed_copper
    { 7949u, 7980u, 7980u }, // waxed_exposed_copper_bars
    { 26881u, 26884u, 26884u }, // waxed_exposed_copper_bulb
    { 8081u, 8086u, 8084u }, // waxed_exposed_copper_chain
    { 27013u, 27036u, 27014u }, // waxed_exposed_copper_chest
    { 26141u, 26204u, 26152u }, // waxed_exposed_copper_door
    { 27245u, 27276u, 27246u }, // waxed_exposed_copper_golem_statue
    { 26855u, 26856u, 26856u }, // waxed_exposed_copper_grate
    { 20663u, 20666u, 20666u }, // waxed_exposed_copper_lantern
    { 26653u, 26716u, 26668u }, // waxed_exposed_copper_trapdoor
    { 25475u, 25475u, 25475u }, // waxed_exposed_cut_copper
    { 25809u, 25814u, 25812u }, // waxed_exposed_cut_copper_slab
    { 25637u, 25716u, 25648u }, // waxed_exposed_cut_copper_stairs
    { 27461u, 27484u, 27480u }, // waxed_exposed_lightning_rod
    { 27437u, 27460u, 27456u }, // waxed_lightning_rod
    { 25121u, 25121u, 25121u }, // waxed_oxidized_chiseled_copper
    { 25472u, 25472u, 25472u }, // waxed_oxidized_copper
    { 8013u, 8044u, 8044u }, // waxed_oxidized_copper_bars
    { 26889u, 26892u, 26892u }, // waxed_oxidized_copper_bulb
    { 8093u, 8098u, 8096u }, // waxed_oxidized_copper_chain
    { 27061u, 27084u, 27062u }, // waxed_oxidized_copper_chest
    { 26205u, 26268u, 26216u }, // waxed_oxidized_copper_door
    { 27309u, 27340u, 27310u }, // waxed_oxidized_copper_golem_statue
    { 26859u, 26860u, 26860u }, // waxed_oxidized_copper_grate
    { 20671u, 20674u, 20674u }, // waxed_oxidized_copper_lantern
    { 26717u, 26780u, 26732u }, // waxed_oxidized_copper_trapdoor
    { 25473u, 25473u, 25473u }, // waxed_oxidized_cut_copper
    { 25797u, 25802u, 25800u }, // waxed_oxidized_cut_copper_slab
    { 25477u, 25556u, 25488u }, // waxed_oxidized_cut_copper_stairs
    { 27509u, 27532u, 27528u }, // waxed_oxidized_lightning_rod
    { 25122u, 25122u, 25122u }, // waxed_weathered_chiseled_copper
    { 25470u, 25470u, 25470u }, // waxed_weathered_copper
    { 7981u, 8012u, 8012u }, // waxed_weathered_copper_bars
    { 26885u, 26888u, 26888u }, // waxed_weathered_copper_bulb
    { 8087u, 8092u, 8090u }, // waxed_weathered_copper_chain
    { 27037u, 27060u, 27038u }, // waxed_weathered_copper_chest
    { 26269u, 26332u, 26280u }, // waxed_weathered_copper_door
    { 27277u, 27308u, 27278u }, // waxed_weathered_copper_golem_statue
    { 26857u, 26858u, 26858u }, // waxed_weathered_copper_grate
    { 20667u, 20670u, 20670u }, // waxed_weathered_copper_lantern
    { 26781u, 26844u, 26796u }, // waxed_weathered_copper_trapdoor
    { 25474u, 25474u, 25474u }, // waxed_weathered_cut_copper
    { 25803u, 25808u, 25806u }, // waxed_weathered_cut_copper_slab
    { 25557u, 25636u, 25568u }, // waxed_weathered_cut_copper_stairs
    { 27485u, 27508u, 27504u }, // waxed_weathered_lightning_rod
    { 25118u, 25118u, 25118u }, // weathered_chiseled_copper
    { 25109u, 25109u, 25109u }, // weathered_copper
    { 7853u, 7884u, 7884u }, // weathered_copper_bars
    { 26869u, 26872u, 26872u }, // weathered_copper_bulb
    { 8063u, 8068u, 8066u }, // weathered_copper_chain
    { 26941u, 26964u, 26942u }, // weathered_copper_chest
    { 26013u, 26076u, 26024u }, // weathered_copper_door
    { 27149u, 27180u, 27150u }, // weathered_copper_golem_statue
    { 26849u, 26850u, 26850u }, // weathered_copper_grate
    { 20651u, 20654u, 20654u }, // weathered_copper_lantern
    { 26525u, 26588u, 26540u }, // weathered_copper_trapdoor
    { 25114u, 25114u, 25114u }, // weathered_cut_copper
    { 25451u, 25456u, 25454u }, // weathered_cut_copper_slab
    { 25205u, 25284u, 25216u }, // weathered_cut_copper_stairs
    { 27389u, 27412u, 27408u }, // weathered_lightning_rod
    { 20775u, 20800u, 20775u }, // weeping_vines
    { 20801u, 20801u, 20801u }, // weeping_vines_plant
    { 561u, 561u, 561u }, // wet_sponge
    { 5110u, 5117u, 5110u }, // wheat
    { 12725u, 12740u, 12725u }, // white_banner
    { 1731u, 1746u, 1734u }, // white_bed
    { 22910u, 22925u, 22913u }, // white_candle
    { 23168u, 23169u, 23169u }, // white_candle_cake
    { 12694u, 12694u, 12694u }, // white_carpet
    { 14828u, 14828u, 14828u }, // white_concrete
    { 14844u, 14844u, 14844u }, // white_concrete_powder
    { 14764u, 14767u, 14764u }, // white_glazed_terracotta
    { 14668u, 14673u, 14672u }, // white_shulker_box
    { 6897u, 6897u, 6897u }, // white_stained_glass
    { 11258u, 11289u, 11289u }, // white_stained_glass_pane
    { 11242u, 11242u, 11242u }, // white_terracotta
    { 2129u, 2129u, 2129u }, // white_tulip
    { 12981u, 12984u, 12981u }, // white_wall_banner
    { 2093u, 2093u, 2093u }, // white_wool
    { 27628u, 27643u, 27628u }, // wildflowers
    { 2133u, 2133u, 2133u }, // wither_rose
    { 10753u, 10784u, 10769u }, // wither_skeleton_skull
    { 10785u, 10792u, 10786u }, // wither_skeleton_wall_skull
    { 12789u, 12804u, 12789u }, // yellow_banner
    { 1795u, 1810u, 1798u }, // yellow_bed
    { 22974u, 22989u, 22977u }, // yellow_candle
    { 23176u, 23177u, 23177u }, // yellow_candle_cake
    { 12698u, 12698u, 12698u }, // yellow_carpet
    { 14832u, 14832u, 14832u }, // yellow_concrete
    { 14848u, 14848u, 14848u }, // yellow_concrete_powder
    { 14780u, 14783u, 14780u }, // yellow_glazed_terracotta
    { 14692u, 14697u, 14696u }, // yellow_shulker_box
    { 6901u, 6901u, 6901u }, // yellow_stained_glass
    { 11386u, 11417u, 11417u }, // yellow_stained_glass_pane
    { 11246u, 11246u, 11246u }, // yellow_terracotta
    { 12997u, 13000u, 12997u }, // yellow_wall_banner
    { 2097u, 2097u, 2097u }, // yellow_wool
    { 10793u, 10824u, 10809u }, // zombie_head
    { 10825u, 10832u, 10826u }, // zombie_wall_head
};

// attrs[] (12 B): flags | light(emit low 8, filter bits 8..15) | hardness bits.
struct Attrs { uint32_t flags; uint32_t light; uint32_t hardness_bits; };
constexpr Attrs kAttrs[kBlockCount] = {
    { 5u, 0u, 0x3F000000u }, // acacia_button
    { 7u, 0u, 0x40400000u }, // acacia_door
    { 6u, 0u, 0x40000000u }, // acacia_fence
    { 6u, 0u, 0x40000000u }, // acacia_fence_gate
    { 5u, 0u, 0x3F800000u }, // acacia_hanging_sign
    { 7u, 256u, 0x3E4CCCCDu }, // acacia_leaves
    { 6u, 3840u, 0x40000000u }, // acacia_log
    { 6u, 3840u, 0x40000000u }, // acacia_planks
    { 5u, 0u, 0x3F000000u }, // acacia_pressure_plate
    { 5u, 0u, 0x00000000u }, // acacia_sapling
    { 6u, 0u, 0x40000000u }, // acacia_shelf
    { 5u, 0u, 0x3F800000u }, // acacia_sign
    { 6u, 0u, 0x40000000u }, // acacia_slab
    { 6u, 0u, 0x40000000u }, // acacia_stairs
    { 7u, 0u, 0x40400000u }, // acacia_trapdoor
    { 7u, 0u, 0x3F800000u }, // acacia_wall_hanging_sign
    { 5u, 0u, 0x3F800000u }, // acacia_wall_sign
    { 6u, 3840u, 0x40000000u }, // acacia_wood
    { 5u, 0u, 0x3F333333u }, // activator_rail
    { 1u, 0u, 0x00000000u }, // air
    { 5u, 0u, 0x00000000u }, // allium
    { 6u, 3840u, 0x3FC00000u }, // amethyst_block
    { 7u, 5u, 0x3FC00000u }, // amethyst_cluster
    { 6u, 3840u, 0x41F00000u }, // ancient_debris
    { 6u, 3840u, 0x3FC00000u }, // andesite
    { 6u, 0u, 0x3FC00000u }, // andesite_slab
    { 6u, 0u, 0x3FC00000u }, // andesite_stairs
    { 6u, 0u, 0x3FC00000u }, // andesite_wall
    { 6u, 0u, 0x40A00000u }, // anvil
    { 5u, 0u, 0x00000000u }, // attached_melon_stem
    { 5u, 0u, 0x00000000u }, // attached_pumpkin_stem
    { 7u, 0u, 0x00000000u }, // azalea
    { 7u, 256u, 0x3E4CCCCDu }, // azalea_leaves
    { 5u, 0u, 0x00000000u }, // azure_bluet
    { 7u, 0u, 0x3F800000u }, // bamboo
    { 6u, 3840u, 0x40000000u }, // bamboo_block
    { 5u, 0u, 0x3F000000u }, // bamboo_button
    { 7u, 0u, 0x40400000u }, // bamboo_door
    { 6u, 0u, 0x40000000u }, // bamboo_fence
    { 6u, 0u, 0x40000000u }, // bamboo_fence_gate
    { 5u, 0u, 0x3F800000u }, // bamboo_hanging_sign
    { 6u, 3840u, 0x40000000u }, // bamboo_mosaic
    { 6u, 0u, 0x40000000u }, // bamboo_mosaic_slab
    { 6u, 0u, 0x40000000u }, // bamboo_mosaic_stairs
    { 6u, 3840u, 0x40000000u }, // bamboo_planks
    { 5u, 0u, 0x3F000000u }, // bamboo_pressure_plate
    { 5u, 0u, 0x3F800000u }, // bamboo_sapling
    { 6u, 0u, 0x40000000u }, // bamboo_shelf
    { 5u, 0u, 0x3F800000u }, // bamboo_sign
    { 6u, 0u, 0x40000000u }, // bamboo_slab
    { 6u, 0u, 0x40000000u }, // bamboo_stairs
    { 7u, 0u, 0x40400000u }, // bamboo_trapdoor
    { 7u, 0u, 0x3F800000u }, // bamboo_wall_hanging_sign
    { 5u, 0u, 0x3F800000u }, // bamboo_wall_sign
    { 6u, 3840u, 0x40200000u }, // barrel
    { 3u, 0u, 0xBF800000u }, // barrier
    { 6u, 3840u, 0x3FA00000u }, // basalt
    { 7u, 271u, 0x40400000u }, // beacon
    { 2u, 3840u, 0xBF800000u }, // bedrock
    { 6u, 3840u, 0x3E99999Au }, // bee_nest
    { 6u, 3840u, 0x3F19999Au }, // beehive
    { 5u, 0u, 0x00000000u }, // beetroots
    { 6u, 0u, 0x40A00000u }, // bell
    { 6u, 0u, 0x3DCCCCCDu }, // big_dripleaf
    { 5u, 0u, 0x3DCCCCCDu }, // big_dripleaf_stem
    { 5u, 0u, 0x3F000000u }, // birch_button
    { 7u, 0u, 0x40400000u }, // birch_door
    { 6u, 0u, 0x40000000u }, // birch_fence
    { 6u, 0u, 0x40000000u }, // birch_fence_gate
    { 5u, 0u, 0x3F800000u }, // birch_hanging_sign
    { 7u, 256u, 0x3E4CCCCDu }, // birch_leaves
    { 6u, 3840u, 0x40000000u }, // birch_log
    { 6u, 3840u, 0x40000000u }, // birch_planks
    { 5u, 0u, 0x3F000000u }, // birch_pressure_plate
    { 5u, 0u, 0x00000000u }, // birch_sapling
    { 6u, 0u, 0x40000000u }, // birch_shelf
    { 5u, 0u, 0x3F800000u }, // birch_sign
    { 6u, 0u, 0x40000000u }, // birch_slab
    { 6u, 0u, 0x40000000u }, // birch_stairs
    { 7u, 0u, 0x40400000u }, // birch_trapdoor
    { 7u, 0u, 0x3F800000u }, // birch_wall_hanging_sign
    { 5u, 0u, 0x3F800000u }, // birch_wall_sign
    { 6u, 3840u, 0x40000000u }, // birch_wood
    { 5u, 0u, 0x3F800000u }, // black_banner
    { 7u, 0u, 0x3E4CCCCDu }, // black_bed
    { 7u, 0u, 0x3DCCCCCDu }, // black_candle
    { 6u, 0u, 0x3F000000u }, // black_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // black_carpet
    { 6u, 3840u, 0x3FE66666u }, // black_concrete
    { 6u, 3840u, 0x3F000000u }, // black_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // black_glazed_terracotta
    { 7u, 256u, 0x40000000u }, // black_shulker_box
    { 7u, 0u, 0x3E99999Au }, // black_stained_glass
    { 7u, 0u, 0x3E99999Au }, // black_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // black_terracotta
    { 5u, 0u, 0x3F800000u }, // black_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // black_wool
    { 6u, 3840u, 0x3FC00000u }, // blackstone
    { 6u, 0u, 0x40000000u }, // blackstone_slab
    { 6u, 0u, 0x3FC00000u }, // blackstone_stairs
    { 6u, 0u, 0x3FC00000u }, // blackstone_wall
    { 6u, 3840u, 0x40600000u }, // blast_furnace
    { 5u, 0u, 0x3F800000u }, // blue_banner
    { 7u, 0u, 0x3E4CCCCDu }, // blue_bed
    { 7u, 0u, 0x3DCCCCCDu }, // blue_candle
    { 6u, 0u, 0x3F000000u }, // blue_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // blue_carpet
    { 6u, 3840u, 0x3FE66666u }, // blue_concrete
    { 6u, 3840u, 0x3F000000u }, // blue_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // blue_glazed_terracotta
    { 6u, 3840u, 0x40333333u }, // blue_ice
    { 5u, 0u, 0x00000000u }, // blue_orchid
    { 7u, 256u, 0x40000000u }, // blue_shulker_box
    { 7u, 0u, 0x3E99999Au }, // blue_stained_glass
    { 7u, 0u, 0x3E99999Au }, // blue_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // blue_terracotta
    { 5u, 0u, 0x3F800000u }, // blue_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // blue_wool
    { 6u, 3840u, 0x40000000u }, // bone_block
    { 6u, 3840u, 0x3FC00000u }, // bookshelf
    { 5u, 256u, 0x00000000u }, // brain_coral
    { 6u, 3840u, 0x3FC00000u }, // brain_coral_block
    { 5u, 256u, 0x00000000u }, // brain_coral_fan
    { 5u, 256u, 0x00000000u }, // brain_coral_wall_fan
    { 7u, 1u, 0x3F000000u }, // brewing_stand
    { 6u, 0u, 0x40000000u }, // brick_slab
    { 6u, 0u, 0x40000000u }, // brick_stairs
    { 6u, 0u, 0x40000000u }, // brick_wall
    { 6u, 3840u, 0x40000000u }, // bricks
    { 5u, 0u, 0x3F800000u }, // brown_banner
    { 7u, 0u, 0x3E4CCCCDu }, // brown_bed
    { 7u, 0u, 0x3DCCCCCDu }, // brown_candle
    { 6u, 0u, 0x3F000000u }, // brown_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // brown_carpet
    { 6u, 3840u, 0x3FE66666u }, // brown_concrete
    { 6u, 3840u, 0x3F000000u }, // brown_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // brown_glazed_terracotta
    { 5u, 1u, 0x00000000u }, // brown_mushroom
    { 6u, 3840u, 0x3E4CCCCDu }, // brown_mushroom_block
    { 7u, 256u, 0x40000000u }, // brown_shulker_box
    { 7u, 0u, 0x3E99999Au }, // brown_stained_glass
    { 7u, 0u, 0x3E99999Au }, // brown_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // brown_terracotta
    { 5u, 0u, 0x3F800000u }, // brown_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // brown_wool
    { 5u, 256u, 0x00000000u }, // bubble_column
    { 5u, 256u, 0x00000000u }, // bubble_coral
    { 6u, 3840u, 0x3FC00000u }, // bubble_coral_block
    { 5u, 256u, 0x00000000u }, // bubble_coral_fan
    { 5u, 256u, 0x00000000u }, // bubble_coral_wall_fan
    { 6u, 3840u, 0x3FC00000u }, // budding_amethyst
    { 5u, 0u, 0x00000000u }, // bush
    { 6u, 0u, 0x3ECCCCCDu }, // cactus
    { 5u, 0u, 0x00000000u }, // cactus_flower
    { 6u, 0u, 0x3F000000u }, // cake
    { 6u, 3840u, 0x3F400000u }, // calcite
    { 6u, 1u, 0x3FC00000u }, // calibrated_sculk_sensor
    { 7u, 15u, 0x40000000u }, // campfire
    { 7u, 0u, 0x3DCCCCCDu }, // candle
    { 6u, 0u, 0x3F000000u }, // candle_cake
    { 5u, 0u, 0x00000000u }, // carrots
    { 6u, 3840u, 0x40200000u }, // cartography_table
    { 6u, 3840u, 0x3F800000u }, // carved_pumpkin
    { 7u, 0u, 0x40000000u }, // cauldron
    { 1u, 0u, 0x00000000u }, // cave_air
    { 5u, 0u, 0x00000000u }, // cave_vines
    { 5u, 0u, 0x00000000u }, // cave_vines_plant
    { 2u, 3840u, 0xBF800000u }, // chain_command_block
    { 5u, 0u, 0x3F000000u }, // cherry_button
    { 7u, 0u, 0x40400000u }, // cherry_door
    { 6u, 0u, 0x40000000u }, // cherry_fence
    { 6u, 0u, 0x40000000u }, // cherry_fence_gate
    { 5u, 0u, 0x3F800000u }, // cherry_hanging_sign
    { 7u, 256u, 0x3E4CCCCDu }, // cherry_leaves
    { 6u, 3840u, 0x40000000u }, // cherry_log
    { 6u, 3840u, 0x40000000u }, // cherry_planks
    { 5u, 0u, 0x3F000000u }, // cherry_pressure_plate
    { 5u, 0u, 0x00000000u }, // cherry_sapling
    { 6u, 0u, 0x40000000u }, // cherry_shelf
    { 5u, 0u, 0x3F800000u }, // cherry_sign
    { 6u, 0u, 0x40000000u }, // cherry_slab
    { 6u, 0u, 0x40000000u }, // cherry_stairs
    { 7u, 0u, 0x40400000u }, // cherry_trapdoor
    { 7u, 0u, 0x3F800000u }, // cherry_wall_hanging_sign
    { 5u, 0u, 0x3F800000u }, // cherry_wall_sign
    { 6u, 3840u, 0x40000000u }, // cherry_wood
    { 6u, 0u, 0x40200000u }, // chest
    { 6u, 0u, 0x40A00000u }, // chipped_anvil
    { 6u, 3840u, 0x3FC00000u }, // chiseled_bookshelf
    { 6u, 3840u, 0x40400000u }, // chiseled_copper
    { 6u, 3840u, 0x40600000u }, // chiseled_deepslate
    { 6u, 3840u, 0x40000000u }, // chiseled_nether_bricks
    { 6u, 3840u, 0x3FC00000u }, // chiseled_polished_blackstone
    { 6u, 3840u, 0x3F4CCCCDu }, // chiseled_quartz_block
    { 6u, 3840u, 0x3F4CCCCDu }, // chiseled_red_sandstone
    { 6u, 3840u, 0x3FC00000u }, // chiseled_resin_bricks
    { 6u, 3840u, 0x3F4CCCCDu }, // chiseled_sandstone
    { 6u, 3840u, 0x3FC00000u }, // chiseled_stone_bricks
    { 6u, 3840u, 0x3FC00000u }, // chiseled_tuff
    { 6u, 3840u, 0x3FC00000u }, // chiseled_tuff_bricks
    { 7u, 256u, 0x3ECCCCCDu }, // chorus_flower
    { 7u, 256u, 0x3ECCCCCDu }, // chorus_plant
    { 6u, 3840u, 0x3F19999Au }, // clay
    { 5u, 0u, 0x00000000u }, // closed_eyeblossom
    { 6u, 3840u, 0x40A00000u }, // coal_block
    { 6u, 3840u, 0x40400000u }, // coal_ore
    { 6u, 3840u, 0x3F000000u }, // coarse_dirt
    { 6u, 3840u, 0x40600000u }, // cobbled_deepslate
    { 6u, 0u, 0x40600000u }, // cobbled_deepslate_slab
    { 6u, 0u, 0x40600000u }, // cobbled_deepslate_stairs
    { 6u, 0u, 0x40600000u }, // cobbled_deepslate_wall
    { 6u, 3840u, 0x40000000u }, // cobblestone
    { 6u, 0u, 0x40000000u }, // cobblestone_slab
    { 6u, 0u, 0x40000000u }, // cobblestone_stairs
    { 6u, 0u, 0x40000000u }, // cobblestone_wall
    { 5u, 256u, 0x40800000u }, // cobweb
    { 7u, 0u, 0x3E4CCCCDu }, // cocoa
    { 2u, 3840u, 0xBF800000u }, // command_block
    { 6u, 0u, 0x00000000u }, // comparator
    { 6u, 0u, 0x3F19999Au }, // composter
    { 7u, 271u, 0x40400000u }, // conduit
    { 7u, 0u, 0x40A00000u }, // copper_bars
    { 6u, 3840u, 0x40400000u }, // copper_block
    { 6u, 3840u, 0x40400000u }, // copper_bulb
    { 7u, 0u, 0x40A00000u }, // copper_chain
    { 6u, 0u, 0x40400000u }, // copper_chest
    { 7u, 0u, 0x40400000u }, // copper_door
    { 7u, 0u, 0x40400000u }, // copper_golem_statue
    { 7u, 0u, 0x40400000u }, // copper_grate
    { 7u, 15u, 0x40600000u }, // copper_lantern
    { 6u, 3840u, 0x40400000u }, // copper_ore
    { 5u, 14u, 0x00000000u }, // copper_torch
    { 7u, 0u, 0x40400000u }, // copper_trapdoor
    { 5u, 14u, 0x00000000u }, // copper_wall_torch
    { 5u, 0u, 0x00000000u }, // cornflower
    { 6u, 3840u, 0x40600000u }, // cracked_deepslate_bricks
    { 6u, 3840u, 0x40600000u }, // cracked_deepslate_tiles
    { 6u, 3840u, 0x40000000u }, // cracked_nether_bricks
    { 6u, 3840u, 0x3FC00000u }, // cracked_polished_blackstone_bricks
    { 6u, 3840u, 0x3FC00000u }, // cracked_stone_bricks
    { 6u, 3840u, 0x3FC00000u }, // crafter
    { 6u, 3840u, 0x40200000u }, // crafting_table
    { 6u, 3840u, 0x41200000u }, // creaking_heart
    { 7u, 0u, 0x3F800000u }, // creeper_head
    { 6u, 0u, 0x3F800000u }, // creeper_wall_head
    { 5u, 0u, 0x3F000000u }, // crimson_button
    { 7u, 0u, 0x40400000u }, // crimson_door
    { 6u, 0u, 0x40000000u }, // crimson_fence
    { 6u, 0u, 0x40000000u }, // crimson_fence_gate
    { 5u, 0u, 0x00000000u }, // crimson_fungus
    { 5u, 0u, 0x3F800000u }, // crimson_hanging_sign
    { 6u, 3840u, 0x40000000u }, // crimson_hyphae
    { 6u, 3840u, 0x3ECCCCCDu }, // crimson_nylium
    { 6u, 3840u, 0x40000000u }, // crimson_planks
    { 5u, 0u, 0x3F000000u }, // crimson_pressure_plate
    { 5u, 0u, 0x00000000u }, // crimson_roots
    { 6u, 0u, 0x40000000u }, // crimson_shelf
    { 5u, 0u, 0x3F800000u }, // crimson_sign
    { 6u, 0u, 0x40000000u }, // crimson_slab
    { 6u, 0u, 0x40000000u }, // crimson_stairs
    { 6u, 3840u, 0x40000000u }, // crimson_stem
    { 7u, 0u, 0x40400000u }, // crimson_trapdoor
    { 7u, 0u, 0x3F800000u }, // crimson_wall_hanging_sign
    { 5u, 0u, 0x3F800000u }, // crimson_wall_sign
    { 6u, 3850u, 0x42480000u }, // crying_obsidian
    { 6u, 3840u, 0x40400000u }, // cut_copper
    { 6u, 0u, 0x40400000u }, // cut_copper_slab
    { 6u, 0u, 0x40400000u }, // cut_copper_stairs
    { 6u, 3840u, 0x3F4CCCCDu }, // cut_red_sandstone
    { 6u, 0u, 0x40000000u }, // cut_red_sandstone_slab
    { 6u, 3840u, 0x3F4CCCCDu }, // cut_sandstone
    { 6u, 0u, 0x40000000u }, // cut_sandstone_slab
    { 5u, 0u, 0x3F800000u }, // cyan_banner
    { 7u, 0u, 0x3E4CCCCDu }, // cyan_bed
    { 7u, 0u, 0x3DCCCCCDu }, // cyan_candle
    { 6u, 0u, 0x3F000000u }, // cyan_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // cyan_carpet
    { 6u, 3840u, 0x3FE66666u }, // cyan_concrete
    { 6u, 3840u, 0x3F000000u }, // cyan_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // cyan_glazed_terracotta
    { 7u, 256u, 0x40000000u }, // cyan_shulker_box
    { 7u, 0u, 0x3E99999Au }, // cyan_stained_glass
    { 7u, 0u, 0x3E99999Au }, // cyan_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // cyan_terracotta
    { 5u, 0u, 0x3F800000u }, // cyan_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // cyan_wool
    { 6u, 0u, 0x40A00000u }, // damaged_anvil
    { 5u, 0u, 0x00000000u }, // dandelion
    { 5u, 0u, 0x3F000000u }, // dark_oak_button
    { 7u, 0u, 0x40400000u }, // dark_oak_door
    { 6u, 0u, 0x40000000u }, // dark_oak_fence
    { 6u, 0u, 0x40000000u }, // dark_oak_fence_gate
    { 5u, 0u, 0x3F800000u }, // dark_oak_hanging_sign
    { 7u, 256u, 0x3E4CCCCDu }, // dark_oak_leaves
    { 6u, 3840u, 0x40000000u }, // dark_oak_log
    { 6u, 3840u, 0x40000000u }, // dark_oak_planks
    { 5u, 0u, 0x3F000000u }, // dark_oak_pressure_plate
    { 5u, 0u, 0x00000000u }, // dark_oak_sapling
    { 6u, 0u, 0x40000000u }, // dark_oak_shelf
    { 5u, 0u, 0x3F800000u }, // dark_oak_sign
    { 6u, 0u, 0x40000000u }, // dark_oak_slab
    { 6u, 0u, 0x40000000u }, // dark_oak_stairs
    { 7u, 0u, 0x40400000u }, // dark_oak_trapdoor
    { 7u, 0u, 0x3F800000u }, // dark_oak_wall_hanging_sign
    { 5u, 0u, 0x3F800000u }, // dark_oak_wall_sign
    { 6u, 3840u, 0x40000000u }, // dark_oak_wood
    { 6u, 3840u, 0x3FC00000u }, // dark_prismarine
    { 6u, 0u, 0x3FC00000u }, // dark_prismarine_slab
    { 6u, 0u, 0x3FC00000u }, // dark_prismarine_stairs
    { 6u, 0u, 0x3E4CCCCDu }, // daylight_detector
    { 5u, 256u, 0x00000000u }, // dead_brain_coral
    { 6u, 3840u, 0x3FC00000u }, // dead_brain_coral_block
    { 5u, 256u, 0x00000000u }, // dead_brain_coral_fan
    { 5u, 256u, 0x00000000u }, // dead_brain_coral_wall_fan
    { 5u, 256u, 0x00000000u }, // dead_bubble_coral
    { 6u, 3840u, 0x3FC00000u }, // dead_bubble_coral_block
    { 5u, 256u, 0x00000000u }, // dead_bubble_coral_fan
    { 5u, 256u, 0x00000000u }, // dead_bubble_coral_wall_fan
    { 5u, 0u, 0x00000000u }, // dead_bush
    { 5u, 256u, 0x00000000u }, // dead_fire_coral
    { 6u, 3840u, 0x3FC00000u }, // dead_fire_coral_block
    { 5u, 256u, 0x00000000u }, // dead_fire_coral_fan
    { 5u, 256u, 0x00000000u }, // dead_fire_coral_wall_fan
    { 5u, 256u, 0x00000000u }, // dead_horn_coral
    { 6u, 3840u, 0x3FC00000u }, // dead_horn_coral_block
    { 5u, 256u, 0x00000000u }, // dead_horn_coral_fan
    { 5u, 256u, 0x00000000u }, // dead_horn_coral_wall_fan
    { 5u, 256u, 0x00000000u }, // dead_tube_coral
    { 6u, 3840u, 0x3FC00000u }, // dead_tube_coral_block
    { 5u, 256u, 0x00000000u }, // dead_tube_coral_fan
    { 5u, 256u, 0x00000000u }, // dead_tube_coral_wall_fan
    { 7u, 0u, 0x00000000u }, // decorated_pot
    { 6u, 3840u, 0x40400000u }, // deepslate
    { 6u, 0u, 0x40600000u }, // deepslate_brick_slab
    { 6u, 0u, 0x40600000u }, // deepslate_brick_stairs
    { 6u, 0u, 0x40600000u }, // deepslate_brick_wall
    { 6u, 3840u, 0x40600000u }, // deepslate_bricks
    { 6u, 3840u, 0x40900000u }, // deepslate_coal_ore
    { 6u, 3840u, 0x40900000u }, // deepslate_copper_ore
    { 6u, 3840u, 0x40900000u }, // deepslate_diamond_ore
    { 6u, 3840u, 0x40900000u }, // deepslate_emerald_ore
    { 6u, 3840u, 0x40900000u }, // deepslate_gold_ore
    { 6u, 3840u, 0x40900000u }, // deepslate_iron_ore
    { 6u, 3840u, 0x40900000u }, // deepslate_lapis_ore
    { 6u, 3840u, 0x40900000u }, // deepslate_redstone_ore
    { 6u, 0u, 0x40600000u }, // deepslate_tile_slab
    { 6u, 0u, 0x40600000u }, // deepslate_tile_stairs
    { 6u, 0u, 0x40600000u }, // deepslate_tile_wall
    { 6u, 3840u, 0x40600000u }, // deepslate_tiles
    { 5u, 0u, 0x3F333333u }, // detector_rail
    { 6u, 3840u, 0x40A00000u }, // diamond_block
    { 6u, 3840u, 0x40400000u }, // diamond_ore
    { 6u, 3840u, 0x3FC00000u }, // diorite
    { 6u, 0u, 0x3FC00000u }, // diorite_slab
    { 6u, 0u, 0x3FC00000u }, // diorite_stairs
    { 6u, 0u, 0x3FC00000u }, // diorite_wall
    { 6u, 3840u, 0x3F000000u }, // dirt
    { 6u, 0u, 0x3F266666u }, // dirt_path
    { 6u, 3840u, 0x40600000u }, // dispenser
    { 7u, 1u, 0x40400000u }, // dragon_egg
    { 7u, 0u, 0x3F800000u }, // dragon_head
    { 6u, 0u, 0x3F800000u }, // dragon_wall_head
    { 7u, 0u, 0x00000000u }, // dried_ghast
    { 6u, 3840u, 0x3F000000u }, // dried_kelp_block
    { 6u, 3840u, 0x3FC00000u }, // dripstone_block
    { 6u, 3840u, 0x40600000u }, // dropper
    { 6u, 3840u, 0x40A00000u }, // emerald_block
    { 6u, 3840u, 0x40400000u }, // emerald_ore
    { 6u, 7u, 0x40A00000u }, // enchanting_table
    { 1u, 271u, 0xBF800000u }, // end_gateway
    { 1u, 15u, 0xBF800000u }, // end_portal
    { 2u, 1u, 0xBF800000u }, // end_portal_frame
    { 7u, 14u, 0x00000000u }, // end_rod
    { 6u, 3840u, 0x40400000u }, // end_stone
    { 6u, 0u, 0x40400000u }, // end_stone_brick_slab
    { 6u, 0u, 0x40400000u }, // end_stone_brick_stairs
    { 6u, 0u, 0x40400000u }, // end_stone_brick_wall
    { 6u, 3840u, 0x40400000u }, // end_stone_bricks
    { 6u, 7u, 0x41B40000u }, // ender_chest
    { 6u, 3840u, 0x40400000u }, // exposed_chiseled_copper
    { 6u, 3840u, 0x40400000u }, // exposed_copper
    { 7u, 0u, 0x40A00000u }, // exposed_copper_bars
    { 6u, 3840u, 0x40400000u }, // exposed_copper_bulb
    { 7u, 0u, 0x40A00000u }, // exposed_copper_chain
    { 6u, 0u, 0x40400000u }, // exposed_copper_chest
    { 7u, 0u, 0x40400000u }, // exposed_copper_door
    { 7u, 0u, 0x40400000u }, // exposed_copper_golem_statue
    { 7u, 0u, 0x40400000u }, // exposed_copper_grate
    { 7u, 15u, 0x40600000u }, // exposed_copper_lantern
    { 7u, 0u, 0x40400000u }, // exposed_copper_trapdoor
    { 6u, 3840u, 0x40400000u }, // exposed_cut_copper
    { 6u, 0u, 0x40400000u }, // exposed_cut_copper_slab
    { 6u, 0u, 0x40400000u }, // exposed_cut_copper_stairs
    { 7u, 0u, 0x40400000u }, // exposed_lightning_rod
    { 6u, 0u, 0x3F19999Au }, // farmland
    { 5u, 0u, 0x00000000u }, // fern
    { 5u, 15u, 0x00000000u }, // fire
    { 5u, 256u, 0x00000000u }, // fire_coral
    { 6u, 3840u, 0x3FC00000u }, // fire_coral_block
    { 5u, 256u, 0x00000000u }, // fire_coral_fan
    { 5u, 256u, 0x00000000u }, // fire_coral_wall_fan
    { 5u, 2u, 0x00000000u }, // firefly_bush
    { 6u, 3840u, 0x40200000u }, // fletching_table
    { 7u, 0u, 0x00000000u }, // flower_pot
    { 7u, 0u, 0x00000000u }, // flowering_azalea
    { 7u, 256u, 0x3E4CCCCDu }, // flowering_azalea_leaves
    { 5u, 0u, 0x00000000u }, // frogspawn
    { 7u, 256u, 0x3F000000u }, // frosted_ice
    { 6u, 3840u, 0x40600000u }, // furnace
    { 6u, 3840u, 0x3FC00000u }, // gilded_blackstone
    { 7u, 0u, 0x3E99999Au }, // glass
    { 7u, 0u, 0x3E99999Au }, // glass_pane
    { 5u, 0u, 0x3E4CCCCDu }, // glow_lichen
    { 6u, 3855u, 0x3E99999Au }, // glowstone
    { 6u, 3840u, 0x40400000u }, // gold_block
    { 6u, 3840u, 0x40400000u }, // gold_ore
    { 6u, 3840u, 0x3FC00000u }, // granite
    { 6u, 0u, 0x3FC00000u }, // granite_slab
    { 6u, 0u, 0x3FC00000u }, // granite_stairs
    { 6u, 0u, 0x3FC00000u }, // granite_wall
    { 6u, 3840u, 0x3F19999Au }, // grass_block
    { 6u, 3840u, 0x3F19999Au }, // gravel
    { 5u, 0u, 0x3F800000u }, // gray_banner
    { 7u, 0u, 0x3E4CCCCDu }, // gray_bed
    { 7u, 0u, 0x3DCCCCCDu }, // gray_candle
    { 6u, 0u, 0x3F000000u }, // gray_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // gray_carpet
    { 6u, 3840u, 0x3FE66666u }, // gray_concrete
    { 6u, 3840u, 0x3F000000u }, // gray_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // gray_glazed_terracotta
    { 7u, 256u, 0x40000000u }, // gray_shulker_box
    { 7u, 0u, 0x3E99999Au }, // gray_stained_glass
    { 7u, 0u, 0x3E99999Au }, // gray_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // gray_terracotta
    { 5u, 0u, 0x3F800000u }, // gray_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // gray_wool
    { 5u, 0u, 0x3F800000u }, // green_banner
    { 7u, 0u, 0x3E4CCCCDu }, // green_bed
    { 7u, 0u, 0x3DCCCCCDu }, // green_candle
    { 6u, 0u, 0x3F000000u }, // green_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // green_carpet
    { 6u, 3840u, 0x3FE66666u }, // green_concrete
    { 6u, 3840u, 0x3F000000u }, // green_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // green_glazed_terracotta
    { 7u, 256u, 0x40000000u }, // green_shulker_box
    { 7u, 0u, 0x3E99999Au }, // green_stained_glass
    { 7u, 0u, 0x3E99999Au }, // green_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // green_terracotta
    { 5u, 0u, 0x3F800000u }, // green_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // green_wool
    { 6u, 0u, 0x40000000u }, // grindstone
    { 5u, 0u, 0x00000000u }, // hanging_roots
    { 6u, 3840u, 0x3F000000u }, // hay_block
    { 6u, 0u, 0x41200000u }, // heavy_core
    { 5u, 0u, 0x3F000000u }, // heavy_weighted_pressure_plate
    { 7u, 256u, 0x00000000u }, // honey_block
    { 6u, 3840u, 0x3F19999Au }, // honeycomb_block
    { 7u, 0u, 0x40400000u }, // hopper
    { 5u, 256u, 0x00000000u }, // horn_coral
    { 6u, 3840u, 0x3FC00000u }, // horn_coral_block
    { 5u, 256u, 0x00000000u }, // horn_coral_fan
    { 5u, 256u, 0x00000000u }, // horn_coral_wall_fan
    { 7u, 256u, 0x3F000000u }, // ice
    { 6u, 3840u, 0x3F400000u }, // infested_chiseled_stone_bricks
    { 6u, 3840u, 0x3F800000u }, // infested_cobblestone
    { 6u, 3840u, 0x3F400000u }, // infested_cracked_stone_bricks
    { 6u, 3840u, 0x3FC00000u }, // infested_deepslate
    { 6u, 3840u, 0x3F400000u }, // infested_mossy_stone_bricks
    { 6u, 3840u, 0x3F400000u }, // infested_stone
    { 6u, 3840u, 0x3F400000u }, // infested_stone_bricks
    { 7u, 0u, 0x40A00000u }, // iron_bars
    { 6u, 3840u, 0x40A00000u }, // iron_block
    { 7u, 0u, 0x40A00000u }, // iron_chain
    { 7u, 0u, 0x40A00000u }, // iron_door
    { 6u, 3840u, 0x40400000u }, // iron_ore
    { 7u, 0u, 0x40A00000u }, // iron_trapdoor
    { 6u, 3855u, 0x3F800000u }, // jack_o_lantern
    { 2u, 3840u, 0xBF800000u }, // jigsaw
    { 6u, 3840u, 0x40000000u }, // jukebox
    { 5u, 0u, 0x3F000000u }, // jungle_button
    { 7u, 0u, 0x40400000u }, // jungle_door
    { 6u, 0u, 0x40000000u }, // jungle_fence
    { 6u, 0u, 0x40000000u }, // jungle_fence_gate
    { 5u, 0u, 0x3F800000u }, // jungle_hanging_sign
    { 7u, 256u, 0x3E4CCCCDu }, // jungle_leaves
    { 6u, 3840u, 0x40000000u }, // jungle_log
    { 6u, 3840u, 0x40000000u }, // jungle_planks
    { 5u, 0u, 0x3F000000u }, // jungle_pressure_plate
    { 5u, 0u, 0x00000000u }, // jungle_sapling
    { 6u, 0u, 0x40000000u }, // jungle_shelf
    { 5u, 0u, 0x3F800000u }, // jungle_sign
    { 6u, 0u, 0x40000000u }, // jungle_slab
    { 6u, 0u, 0x40000000u }, // jungle_stairs
    { 7u, 0u, 0x40400000u }, // jungle_trapdoor
    { 7u, 0u, 0x3F800000u }, // jungle_wall_hanging_sign
    { 5u, 0u, 0x3F800000u }, // jungle_wall_sign
    { 6u, 3840u, 0x40000000u }, // jungle_wood
    { 5u, 256u, 0x00000000u }, // kelp
    { 5u, 256u, 0x00000000u }, // kelp_plant
    { 7u, 0u, 0x3ECCCCCDu }, // ladder
    { 7u, 15u, 0x40600000u }, // lantern
    { 6u, 3840u, 0x40400000u }, // lapis_block
    { 6u, 3840u, 0x40400000u }, // lapis_ore
    { 7u, 4u, 0x3FC00000u }, // large_amethyst_bud
    { 5u, 0u, 0x00000000u }, // large_fern
    { 5u, 271u, 0x42C80000u }, // lava
    { 7u, 15u, 0x40000000u }, // lava_cauldron
    { 5u, 0u, 0x00000000u }, // leaf_litter
    { 6u, 0u, 0x40200000u }, // lectern
    { 5u, 0u, 0x3F000000u }, // lever
    { 1u, 15u, 0xBF800000u }, // light
    { 5u, 0u, 0x3F800000u }, // light_blue_banner
    { 7u, 0u, 0x3E4CCCCDu }, // light_blue_bed
    { 7u, 0u, 0x3DCCCCCDu }, // light_blue_candle
    { 6u, 0u, 0x3F000000u }, // light_blue_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // light_blue_carpet
    { 6u, 3840u, 0x3FE66666u }, // light_blue_concrete
    { 6u, 3840u, 0x3F000000u }, // light_blue_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // light_blue_glazed_terracotta
    { 7u, 256u, 0x40000000u }, // light_blue_shulker_box
    { 7u, 0u, 0x3E99999Au }, // light_blue_stained_glass
    { 7u, 0u, 0x3E99999Au }, // light_blue_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // light_blue_terracotta
    { 5u, 0u, 0x3F800000u }, // light_blue_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // light_blue_wool
    { 5u, 0u, 0x3F800000u }, // light_gray_banner
    { 7u, 0u, 0x3E4CCCCDu }, // light_gray_bed
    { 7u, 0u, 0x3DCCCCCDu }, // light_gray_candle
    { 6u, 0u, 0x3F000000u }, // light_gray_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // light_gray_carpet
    { 6u, 3840u, 0x3FE66666u }, // light_gray_concrete
    { 6u, 3840u, 0x3F000000u }, // light_gray_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // light_gray_glazed_terracotta
    { 7u, 256u, 0x40000000u }, // light_gray_shulker_box
    { 7u, 0u, 0x3E99999Au }, // light_gray_stained_glass
    { 7u, 0u, 0x3E99999Au }, // light_gray_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // light_gray_terracotta
    { 5u, 0u, 0x3F800000u }, // light_gray_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // light_gray_wool
    { 5u, 0u, 0x3F000000u }, // light_weighted_pressure_plate
    { 7u, 0u, 0x40400000u }, // lightning_rod
    { 5u, 0u, 0x00000000u }, // lilac
    { 5u, 0u, 0x00000000u }, // lily_of_the_valley
    { 7u, 0u, 0x00000000u }, // lily_pad
    { 5u, 0u, 0x3F800000u }, // lime_banner
    { 7u, 0u, 0x3E4CCCCDu }, // lime_bed
    { 7u, 0u, 0x3DCCCCCDu }, // lime_candle
    { 6u, 0u, 0x3F000000u }, // lime_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // lime_carpet
    { 6u, 3840u, 0x3FE66666u }, // lime_concrete
    { 6u, 3840u, 0x3F000000u }, // lime_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // lime_glazed_terracotta
    { 7u, 256u, 0x40000000u }, // lime_shulker_box
    { 7u, 0u, 0x3E99999Au }, // lime_stained_glass
    { 7u, 0u, 0x3E99999Au }, // lime_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // lime_terracotta
    { 5u, 0u, 0x3F800000u }, // lime_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // lime_wool
    { 6u, 3840u, 0x40600000u }, // lodestone
    { 6u, 3840u, 0x40200000u }, // loom
    { 5u, 0u, 0x3F800000u }, // magenta_banner
    { 7u, 0u, 0x3E4CCCCDu }, // magenta_bed
    { 7u, 0u, 0x3DCCCCCDu }, // magenta_candle
    { 6u, 0u, 0x3F000000u }, // magenta_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // magenta_carpet
    { 6u, 3840u, 0x3FE66666u }, // magenta_concrete
    { 6u, 3840u, 0x3F000000u }, // magenta_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // magenta_glazed_terracotta
    { 7u, 256u, 0x40000000u }, // magenta_shulker_box
    { 7u, 0u, 0x3E99999Au }, // magenta_stained_glass
    { 7u, 0u, 0x3E99999Au }, // magenta_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // magenta_terracotta
    { 5u, 0u, 0x3F800000u }, // magenta_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // magenta_wool
    { 6u, 3843u, 0x3F000000u }, // magma_block
    { 5u, 0u, 0x3F000000u }, // mangrove_button
    { 7u, 0u, 0x40400000u }, // mangrove_door
    { 6u, 0u, 0x40000000u }, // mangrove_fence
    { 6u, 0u, 0x40000000u }, // mangrove_fence_gate
    { 5u, 0u, 0x3F800000u }, // mangrove_hanging_sign
    { 7u, 256u, 0x3E4CCCCDu }, // mangrove_leaves
    { 6u, 3840u, 0x40000000u }, // mangrove_log
    { 6u, 3840u, 0x40000000u }, // mangrove_planks
    { 5u, 0u, 0x3F000000u }, // mangrove_pressure_plate
    { 5u, 0u, 0x00000000u }, // mangrove_propagule
    { 7u, 256u, 0x3F333333u }, // mangrove_roots
    { 6u, 0u, 0x40000000u }, // mangrove_shelf
    { 5u, 0u, 0x3F800000u }, // mangrove_sign
    { 6u, 0u, 0x40000000u }, // mangrove_slab
    { 6u, 0u, 0x40000000u }, // mangrove_stairs
    { 7u, 0u, 0x40400000u }, // mangrove_trapdoor
    { 7u, 0u, 0x3F800000u }, // mangrove_wall_hanging_sign
    { 5u, 0u, 0x3F800000u }, // mangrove_wall_sign
    { 6u, 3840u, 0x40000000u }, // mangrove_wood
    { 7u, 2u, 0x3FC00000u }, // medium_amethyst_bud
    { 6u, 3840u, 0x3F800000u }, // melon
    { 5u, 0u, 0x00000000u }, // melon_stem
    { 6u, 3840u, 0x3DCCCCCDu }, // moss_block
    { 6u, 0u, 0x3DCCCCCDu }, // moss_carpet
    { 6u, 3840u, 0x40000000u }, // mossy_cobblestone
    { 6u, 0u, 0x40000000u }, // mossy_cobblestone_slab
    { 6u, 0u, 0x40000000u }, // mossy_cobblestone_stairs
    { 6u, 0u, 0x40000000u }, // mossy_cobblestone_wall
    { 6u, 0u, 0x3FC00000u }, // mossy_stone_brick_slab
    { 6u, 0u, 0x3FC00000u }, // mossy_stone_brick_stairs
    { 6u, 0u, 0x3FC00000u }, // mossy_stone_brick_wall
    { 6u, 3840u, 0x3FC00000u }, // mossy_stone_bricks
    { 1u, 0u, 0xBF800000u }, // moving_piston
    { 6u, 3840u, 0x3F000000u }, // mud
    { 6u, 0u, 0x3FC00000u }, // mud_brick_slab
    { 6u, 0u, 0x3FC00000u }, // mud_brick_stairs
    { 6u, 0u, 0x3FC00000u }, // mud_brick_wall
    { 6u, 3840u, 0x3FC00000u }, // mud_bricks
    { 6u, 3840u, 0x3F333333u }, // muddy_mangrove_roots
    { 6u, 3840u, 0x3E4CCCCDu }, // mushroom_stem
    { 6u, 3840u, 0x3F19999Au }, // mycelium
    { 6u, 0u, 0x40000000u }, // nether_brick_fence
    { 6u, 0u, 0x40000000u }, // nether_brick_slab
    { 6u, 0u, 0x40000000u }, // nether_brick_stairs
    { 6u, 0u, 0x40000000u }, // nether_brick_wall
    { 6u, 3840u, 0x40000000u }, // nether_bricks
    { 6u, 3840u, 0x40400000u }, // nether_gold_ore
    { 1u, 11u, 0xBF800000u }, // nether_portal
    { 6u, 3840u, 0x40400000u }, // nether_quartz_ore
    { 5u, 0u, 0x00000000u }, // nether_sprouts
    { 5u, 0u, 0x00000000u }, // nether_wart
    { 6u, 3840u, 0x3F800000u }, // nether_wart_block
    { 6u, 3840u, 0x42480000u }, // netherite_block
    { 6u, 3840u, 0x3ECCCCCDu }, // netherrack
    { 6u, 3840u, 0x3F4CCCCDu }, // note_block
    { 5u, 0u, 0x3F000000u }, // oak_button
    { 7u, 0u, 0x40400000u }, // oak_door
    { 6u, 0u, 0x40000000u }, // oak_fence
    { 6u, 0u, 0x40000000u }, // oak_fence_gate
    { 5u, 0u, 0x3F800000u }, // oak_hanging_sign
    { 7u, 256u, 0x3E4CCCCDu }, // oak_leaves
    { 6u, 3840u, 0x40000000u }, // oak_log
    { 6u, 3840u, 0x40000000u }, // oak_planks
    { 5u, 0u, 0x3F000000u }, // oak_pressure_plate
    { 5u, 0u, 0x00000000u }, // oak_sapling
    { 6u, 0u, 0x40000000u }, // oak_shelf
    { 5u, 0u, 0x3F800000u }, // oak_sign
    { 6u, 0u, 0x40000000u }, // oak_slab
    { 6u, 0u, 0x40000000u }, // oak_stairs
    { 7u, 0u, 0x40400000u }, // oak_trapdoor
    { 7u, 0u, 0x3F800000u }, // oak_wall_hanging_sign
    { 5u, 0u, 0x3F800000u }, // oak_wall_sign
    { 6u, 3840u, 0x40000000u }, // oak_wood
    { 6u, 3840u, 0x40400000u }, // observer
    { 6u, 3840u, 0x42480000u }, // obsidian
    { 6u, 3855u, 0x3E99999Au }, // ochre_froglight
    { 5u, 0u, 0x00000000u }, // open_eyeblossom
    { 5u, 0u, 0x3F800000u }, // orange_banner
    { 7u, 0u, 0x3E4CCCCDu }, // orange_bed
    { 7u, 0u, 0x3DCCCCCDu }, // orange_candle
    { 6u, 0u, 0x3F000000u }, // orange_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // orange_carpet
    { 6u, 3840u, 0x3FE66666u }, // orange_concrete
    { 6u, 3840u, 0x3F000000u }, // orange_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // orange_glazed_terracotta
    { 7u, 256u, 0x40000000u }, // orange_shulker_box
    { 7u, 0u, 0x3E99999Au }, // orange_stained_glass
    { 7u, 0u, 0x3E99999Au }, // orange_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // orange_terracotta
    { 5u, 0u, 0x00000000u }, // orange_tulip
    { 5u, 0u, 0x3F800000u }, // orange_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // orange_wool
    { 5u, 0u, 0x00000000u }, // oxeye_daisy
    { 6u, 3840u, 0x40400000u }, // oxidized_chiseled_copper
    { 6u, 3840u, 0x40400000u }, // oxidized_copper
    { 7u, 0u, 0x40A00000u }, // oxidized_copper_bars
    { 6u, 3840u, 0x40400000u }, // oxidized_copper_bulb
    { 7u, 0u, 0x40A00000u }, // oxidized_copper_chain
    { 6u, 0u, 0x40400000u }, // oxidized_copper_chest
    { 7u, 0u, 0x40400000u }, // oxidized_copper_door
    { 7u, 0u, 0x40400000u }, // oxidized_copper_golem_statue
    { 7u, 0u, 0x40400000u }, // oxidized_copper_grate
    { 7u, 15u, 0x40600000u }, // oxidized_copper_lantern
    { 7u, 0u, 0x40400000u }, // oxidized_copper_trapdoor
    { 6u, 3840u, 0x40400000u }, // oxidized_cut_copper
    { 6u, 0u, 0x40400000u }, // oxidized_cut_copper_slab
    { 6u, 0u, 0x40400000u }, // oxidized_cut_copper_stairs
    { 7u, 0u, 0x40400000u }, // oxidized_lightning_rod
    { 6u, 3840u, 0x3F000000u }, // packed_ice
    { 6u, 3840u, 0x3F800000u }, // packed_mud
    { 5u, 0u, 0x00000000u }, // pale_hanging_moss
    { 6u, 3840u, 0x3DCCCCCDu }, // pale_moss_block
    { 7u, 0u, 0x3DCCCCCDu }, // pale_moss_carpet
    { 5u, 0u, 0x3F000000u }, // pale_oak_button
    { 7u, 0u, 0x40400000u }, // pale_oak_door
    { 6u, 0u, 0x40000000u }, // pale_oak_fence
    { 6u, 0u, 0x40000000u }, // pale_oak_fence_gate
    { 5u, 0u, 0x3F800000u }, // pale_oak_hanging_sign
    { 7u, 256u, 0x3E4CCCCDu }, // pale_oak_leaves
    { 6u, 3840u, 0x40000000u }, // pale_oak_log
    { 6u, 3840u, 0x40000000u }, // pale_oak_planks
    { 5u, 0u, 0x3F000000u }, // pale_oak_pressure_plate
    { 5u, 0u, 0x00000000u }, // pale_oak_sapling
    { 6u, 0u, 0x40000000u }, // pale_oak_shelf
    { 5u, 0u, 0x3F800000u }, // pale_oak_sign
    { 6u, 0u, 0x40000000u }, // pale_oak_slab
    { 6u, 0u, 0x40000000u }, // pale_oak_stairs
    { 7u, 0u, 0x40400000u }, // pale_oak_trapdoor
    { 7u, 0u, 0x3F800000u }, // pale_oak_wall_hanging_sign
    { 5u, 0u, 0x3F800000u }, // pale_oak_wall_sign
    { 6u, 3840u, 0x40000000u }, // pale_oak_wood
    { 6u, 3855u, 0x3E99999Au }, // pearlescent_froglight
    { 5u, 0u, 0x00000000u }, // peony
    { 6u, 0u, 0x40000000u }, // petrified_oak_slab
    { 7u, 0u, 0x3F800000u }, // piglin_head
    { 6u, 0u, 0x3F800000u }, // piglin_wall_head
    { 5u, 0u, 0x3F800000u }, // pink_banner
    { 7u, 0u, 0x3E4CCCCDu }, // pink_bed
    { 7u, 0u, 0x3DCCCCCDu }, // pink_candle
    { 6u, 0u, 0x3F000000u }, // pink_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // pink_carpet
    { 6u, 3840u, 0x3FE66666u }, // pink_concrete
    { 6u, 3840u, 0x3F000000u }, // pink_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // pink_glazed_terracotta
    { 5u, 0u, 0x00000000u }, // pink_petals
    { 7u, 256u, 0x40000000u }, // pink_shulker_box
    { 7u, 0u, 0x3E99999Au }, // pink_stained_glass
    { 7u, 0u, 0x3E99999Au }, // pink_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // pink_terracotta
    { 5u, 0u, 0x00000000u }, // pink_tulip
    { 5u, 0u, 0x3F800000u }, // pink_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // pink_wool
    { 6u, 3840u, 0x3FC00000u }, // piston
    { 6u, 0u, 0x3FC00000u }, // piston_head
    { 7u, 0u, 0x00000000u }, // pitcher_crop
    { 5u, 0u, 0x00000000u }, // pitcher_plant
    { 7u, 0u, 0x3F800000u }, // player_head
    { 6u, 0u, 0x3F800000u }, // player_wall_head
    { 6u, 3840u, 0x3F000000u }, // podzol
    { 7u, 0u, 0x3FC00000u }, // pointed_dripstone
    { 6u, 3840u, 0x3FC00000u }, // polished_andesite
    { 6u, 0u, 0x3FC00000u }, // polished_andesite_slab
    { 6u, 0u, 0x3FC00000u }, // polished_andesite_stairs
    { 6u, 3840u, 0x3FA00000u }, // polished_basalt
    { 6u, 3840u, 0x40000000u }, // polished_blackstone
    { 6u, 0u, 0x40000000u }, // polished_blackstone_brick_slab
    { 6u, 0u, 0x3FC00000u }, // polished_blackstone_brick_stairs
    { 6u, 0u, 0x3FC00000u }, // polished_blackstone_brick_wall
    { 6u, 3840u, 0x3FC00000u }, // polished_blackstone_bricks
    { 5u, 0u, 0x3F000000u }, // polished_blackstone_button
    { 5u, 0u, 0x3F000000u }, // polished_blackstone_pressure_plate
    { 6u, 0u, 0x40000000u }, // polished_blackstone_slab
    { 6u, 0u, 0x40000000u }, // polished_blackstone_stairs
    { 6u, 0u, 0x40000000u }, // polished_blackstone_wall
    { 6u, 3840u, 0x40600000u }, // polished_deepslate
    { 6u, 0u, 0x40600000u }, // polished_deepslate_slab
    { 6u, 0u, 0x40600000u }, // polished_deepslate_stairs
    { 6u, 0u, 0x40600000u }, // polished_deepslate_wall
    { 6u, 3840u, 0x3FC00000u }, // polished_diorite
    { 6u, 0u, 0x3FC00000u }, // polished_diorite_slab
    { 6u, 0u, 0x3FC00000u }, // polished_diorite_stairs
    { 6u, 3840u, 0x3FC00000u }, // polished_granite
    { 6u, 0u, 0x3FC00000u }, // polished_granite_slab
    { 6u, 0u, 0x3FC00000u }, // polished_granite_stairs
    { 6u, 3840u, 0x3FC00000u }, // polished_tuff
    { 6u, 0u, 0x3FC00000u }, // polished_tuff_slab
    { 6u, 0u, 0x3FC00000u }, // polished_tuff_stairs
    { 6u, 0u, 0x3FC00000u }, // polished_tuff_wall
    { 5u, 0u, 0x00000000u }, // poppy
    { 5u, 0u, 0x00000000u }, // potatoes
    { 7u, 0u, 0x00000000u }, // potted_acacia_sapling
    { 7u, 0u, 0x00000000u }, // potted_allium
    { 7u, 0u, 0x00000000u }, // potted_azalea_bush
    { 7u, 0u, 0x00000000u }, // potted_azure_bluet
    { 7u, 0u, 0x00000000u }, // potted_bamboo
    { 7u, 0u, 0x00000000u }, // potted_birch_sapling
    { 7u, 0u, 0x00000000u }, // potted_blue_orchid
    { 7u, 0u, 0x00000000u }, // potted_brown_mushroom
    { 7u, 0u, 0x00000000u }, // potted_cactus
    { 7u, 0u, 0x00000000u }, // potted_cherry_sapling
    { 7u, 0u, 0x00000000u }, // potted_closed_eyeblossom
    { 7u, 0u, 0x00000000u }, // potted_cornflower
    { 7u, 0u, 0x00000000u }, // potted_crimson_fungus
    { 7u, 0u, 0x00000000u }, // potted_crimson_roots
    { 7u, 0u, 0x00000000u }, // potted_dandelion
    { 7u, 0u, 0x00000000u }, // potted_dark_oak_sapling
    { 7u, 0u, 0x00000000u }, // potted_dead_bush
    { 7u, 0u, 0x00000000u }, // potted_fern
    { 7u, 0u, 0x00000000u }, // potted_flowering_azalea_bush
    { 7u, 0u, 0x00000000u }, // potted_jungle_sapling
    { 7u, 0u, 0x00000000u }, // potted_lily_of_the_valley
    { 7u, 0u, 0x00000000u }, // potted_mangrove_propagule
    { 7u, 0u, 0x00000000u }, // potted_oak_sapling
    { 7u, 0u, 0x00000000u }, // potted_open_eyeblossom
    { 7u, 0u, 0x00000000u }, // potted_orange_tulip
    { 7u, 0u, 0x00000000u }, // potted_oxeye_daisy
    { 7u, 0u, 0x00000000u }, // potted_pale_oak_sapling
    { 7u, 0u, 0x00000000u }, // potted_pink_tulip
    { 7u, 0u, 0x00000000u }, // potted_poppy
    { 7u, 0u, 0x00000000u }, // potted_red_mushroom
    { 7u, 0u, 0x00000000u }, // potted_red_tulip
    { 7u, 0u, 0x00000000u }, // potted_spruce_sapling
    { 7u, 0u, 0x00000000u }, // potted_torchflower
    { 7u, 0u, 0x00000000u }, // potted_warped_fungus
    { 7u, 0u, 0x00000000u }, // potted_warped_roots
    { 7u, 0u, 0x00000000u }, // potted_white_tulip
    { 7u, 0u, 0x00000000u }, // potted_wither_rose
    { 5u, 256u, 0x3E800000u }, // powder_snow
    { 7u, 0u, 0x40000000u }, // powder_snow_cauldron
    { 5u, 0u, 0x3F333333u }, // powered_rail
    { 6u, 3840u, 0x3FC00000u }, // prismarine
    { 6u, 0u, 0x3FC00000u }, // prismarine_brick_slab
    { 6u, 0u, 0x3FC00000u }, // prismarine_brick_stairs
    { 6u, 3840u, 0x3FC00000u }, // prismarine_bricks
    { 6u, 0u, 0x3FC00000u }, // prismarine_slab
    { 6u, 0u, 0x3FC00000u }, // prismarine_stairs
    { 6u, 0u, 0x3FC00000u }, // prismarine_wall
    { 6u, 3840u, 0x3F800000u }, // pumpkin
    { 5u, 0u, 0x00000000u }, // pumpkin_stem
    { 5u, 0u, 0x3F800000u }, // purple_banner
    { 7u, 0u, 0x3E4CCCCDu }, // purple_bed
    { 7u, 0u, 0x3DCCCCCDu }, // purple_candle
    { 6u, 0u, 0x3F000000u }, // purple_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // purple_carpet
    { 6u, 3840u, 0x3FE66666u }, // purple_concrete
    { 6u, 3840u, 0x3F000000u }, // purple_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // purple_glazed_terracotta
    { 7u, 256u, 0x40000000u }, // purple_shulker_box
    { 7u, 0u, 0x3E99999Au }, // purple_stained_glass
    { 7u, 0u, 0x3E99999Au }, // purple_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // purple_terracotta
    { 5u, 0u, 0x3F800000u }, // purple_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // purple_wool
    { 6u, 3840u, 0x3FC00000u }, // purpur_block
    { 6u, 3840u, 0x3FC00000u }, // purpur_pillar
    { 6u, 0u, 0x40000000u }, // purpur_slab
    { 6u, 0u, 0x3FC00000u }, // purpur_stairs
    { 6u, 3840u, 0x3F4CCCCDu }, // quartz_block
    { 6u, 3840u, 0x3F4CCCCDu }, // quartz_bricks
    { 6u, 3840u, 0x3F4CCCCDu }, // quartz_pillar
    { 6u, 0u, 0x40000000u }, // quartz_slab
    { 6u, 0u, 0x3F4CCCCDu }, // quartz_stairs
    { 5u, 0u, 0x3F333333u }, // rail
    { 6u, 3840u, 0x40A00000u }, // raw_copper_block
    { 6u, 3840u, 0x40A00000u }, // raw_gold_block
    { 6u, 3840u, 0x40A00000u }, // raw_iron_block
    { 5u, 0u, 0x3F800000u }, // red_banner
    { 7u, 0u, 0x3E4CCCCDu }, // red_bed
    { 7u, 0u, 0x3DCCCCCDu }, // red_candle
    { 6u, 0u, 0x3F000000u }, // red_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // red_carpet
    { 6u, 3840u, 0x3FE66666u }, // red_concrete
    { 6u, 3840u, 0x3F000000u }, // red_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // red_glazed_terracotta
    { 5u, 0u, 0x00000000u }, // red_mushroom
    { 6u, 3840u, 0x3E4CCCCDu }, // red_mushroom_block
    { 6u, 0u, 0x40000000u }, // red_nether_brick_slab
    { 6u, 0u, 0x40000000u }, // red_nether_brick_stairs
    { 6u, 0u, 0x40000000u }, // red_nether_brick_wall
    { 6u, 3840u, 0x40000000u }, // red_nether_bricks
    { 6u, 3840u, 0x3F000000u }, // red_sand
    { 6u, 3840u, 0x3F4CCCCDu }, // red_sandstone
    { 6u, 0u, 0x40000000u }, // red_sandstone_slab
    { 6u, 0u, 0x3F4CCCCDu }, // red_sandstone_stairs
    { 6u, 0u, 0x3F4CCCCDu }, // red_sandstone_wall
    { 7u, 256u, 0x40000000u }, // red_shulker_box
    { 7u, 0u, 0x3E99999Au }, // red_stained_glass
    { 7u, 0u, 0x3E99999Au }, // red_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // red_terracotta
    { 5u, 0u, 0x00000000u }, // red_tulip
    { 5u, 0u, 0x3F800000u }, // red_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // red_wool
    { 6u, 3840u, 0x40A00000u }, // redstone_block
    { 6u, 3840u, 0x3E99999Au }, // redstone_lamp
    { 6u, 3840u, 0x40400000u }, // redstone_ore
    { 5u, 7u, 0x00000000u }, // redstone_torch
    { 5u, 7u, 0x00000000u }, // redstone_wall_torch
    { 5u, 0u, 0x00000000u }, // redstone_wire
    { 6u, 3840u, 0x425C0000u }, // reinforced_deepslate
    { 6u, 0u, 0x00000000u }, // repeater
    { 2u, 3840u, 0xBF800000u }, // repeating_command_block
    { 6u, 3840u, 0x00000000u }, // resin_block
    { 6u, 0u, 0x3FC00000u }, // resin_brick_slab
    { 6u, 0u, 0x3FC00000u }, // resin_brick_stairs
    { 6u, 0u, 0x3FC00000u }, // resin_brick_wall
    { 6u, 3840u, 0x3FC00000u }, // resin_bricks
    { 5u, 256u, 0x00000000u }, // resin_clump
    { 6u, 3840u, 0x42480000u }, // respawn_anchor
    { 6u, 3840u, 0x3F000000u }, // rooted_dirt
    { 5u, 0u, 0x00000000u }, // rose_bush
    { 6u, 3840u, 0x3F000000u }, // sand
    { 6u, 3840u, 0x3F4CCCCDu }, // sandstone
    { 6u, 0u, 0x40000000u }, // sandstone_slab
    { 6u, 0u, 0x3F4CCCCDu }, // sandstone_stairs
    { 6u, 0u, 0x3F4CCCCDu }, // sandstone_wall
    { 7u, 0u, 0x00000000u }, // scaffolding
    { 6u, 3840u, 0x3E4CCCCDu }, // sculk
    { 6u, 3846u, 0x40400000u }, // sculk_catalyst
    { 6u, 1u, 0x3FC00000u }, // sculk_sensor
    { 6u, 256u, 0x40400000u }, // sculk_shrieker
    { 5u, 256u, 0x3E4CCCCDu }, // sculk_vein
    { 6u, 3855u, 0x3E99999Au }, // sea_lantern
    { 7u, 262u, 0x00000000u }, // sea_pickle
    { 5u, 256u, 0x00000000u }, // seagrass
    { 5u, 0u, 0x00000000u }, // short_dry_grass
    { 5u, 0u, 0x00000000u }, // short_grass
    { 6u, 3855u, 0x3F800000u }, // shroomlight
    { 7u, 256u, 0x40000000u }, // shulker_box
    { 7u, 0u, 0x3F800000u }, // skeleton_skull
    { 6u, 0u, 0x3F800000u }, // skeleton_wall_skull
    { 7u, 256u, 0x00000000u }, // slime_block
    { 7u, 1u, 0x3FC00000u }, // small_amethyst_bud
    { 5u, 0u, 0x00000000u }, // small_dripleaf
    { 6u, 3840u, 0x40200000u }, // smithing_table
    { 6u, 3840u, 0x40600000u }, // smoker
    { 6u, 3840u, 0x3FA00000u }, // smooth_basalt
    { 6u, 3840u, 0x40000000u }, // smooth_quartz
    { 6u, 0u, 0x40000000u }, // smooth_quartz_slab
    { 6u, 0u, 0x40000000u }, // smooth_quartz_stairs
    { 6u, 3840u, 0x40000000u }, // smooth_red_sandstone
    { 6u, 0u, 0x40000000u }, // smooth_red_sandstone_slab
    { 6u, 0u, 0x40000000u }, // smooth_red_sandstone_stairs
    { 6u, 3840u, 0x40000000u }, // smooth_sandstone
    { 6u, 0u, 0x40000000u }, // smooth_sandstone_slab
    { 6u, 0u, 0x40000000u }, // smooth_sandstone_stairs
    { 6u, 3840u, 0x40000000u }, // smooth_stone
    { 6u, 0u, 0x40000000u }, // smooth_stone_slab
    { 7u, 0u, 0x3F000000u }, // sniffer_egg
    { 4u, 0u, 0x3DCCCCCDu }, // snow
    { 6u, 3840u, 0x3E4CCCCDu }, // snow_block
    { 7u, 10u, 0x40000000u }, // soul_campfire
    { 5u, 10u, 0x00000000u }, // soul_fire
    { 7u, 10u, 0x40600000u }, // soul_lantern
    { 6u, 3840u, 0x3F000000u }, // soul_sand
    { 6u, 3840u, 0x3F000000u }, // soul_soil
    { 5u, 10u, 0x00000000u }, // soul_torch
    { 5u, 10u, 0x00000000u }, // soul_wall_torch
    { 7u, 256u, 0x40A00000u }, // spawner
    { 6u, 3840u, 0x3F19999Au }, // sponge
    { 5u, 0u, 0x00000000u }, // spore_blossom
    { 5u, 0u, 0x3F000000u }, // spruce_button
    { 7u, 0u, 0x40400000u }, // spruce_door
    { 6u, 0u, 0x40000000u }, // spruce_fence
    { 6u, 0u, 0x40000000u }, // spruce_fence_gate
    { 5u, 0u, 0x3F800000u }, // spruce_hanging_sign
    { 7u, 256u, 0x3E4CCCCDu }, // spruce_leaves
    { 6u, 3840u, 0x40000000u }, // spruce_log
    { 6u, 3840u, 0x40000000u }, // spruce_planks
    { 5u, 0u, 0x3F000000u }, // spruce_pressure_plate
    { 5u, 0u, 0x00000000u }, // spruce_sapling
    { 6u, 0u, 0x40000000u }, // spruce_shelf
    { 5u, 0u, 0x3F800000u }, // spruce_sign
    { 6u, 0u, 0x40000000u }, // spruce_slab
    { 6u, 0u, 0x40000000u }, // spruce_stairs
    { 7u, 0u, 0x40400000u }, // spruce_trapdoor
    { 7u, 0u, 0x3F800000u }, // spruce_wall_hanging_sign
    { 5u, 0u, 0x3F800000u }, // spruce_wall_sign
    { 6u, 3840u, 0x40000000u }, // spruce_wood
    { 6u, 3840u, 0x3FC00000u }, // sticky_piston
    { 6u, 3840u, 0x3FC00000u }, // stone
    { 6u, 0u, 0x40000000u }, // stone_brick_slab
    { 6u, 0u, 0x3FC00000u }, // stone_brick_stairs
    { 6u, 0u, 0x3FC00000u }, // stone_brick_wall
    { 6u, 3840u, 0x3FC00000u }, // stone_bricks
    { 5u, 0u, 0x3F000000u }, // stone_button
    { 5u, 0u, 0x3F000000u }, // stone_pressure_plate
    { 6u, 0u, 0x40000000u }, // stone_slab
    { 6u, 0u, 0x3FC00000u }, // stone_stairs
    { 6u, 0u, 0x40600000u }, // stonecutter
    { 6u, 3840u, 0x40000000u }, // stripped_acacia_log
    { 6u, 3840u, 0x40000000u }, // stripped_acacia_wood
    { 6u, 3840u, 0x40000000u }, // stripped_bamboo_block
    { 6u, 3840u, 0x40000000u }, // stripped_birch_log
    { 6u, 3840u, 0x40000000u }, // stripped_birch_wood
    { 6u, 3840u, 0x40000000u }, // stripped_cherry_log
    { 6u, 3840u, 0x40000000u }, // stripped_cherry_wood
    { 6u, 3840u, 0x40000000u }, // stripped_crimson_hyphae
    { 6u, 3840u, 0x40000000u }, // stripped_crimson_stem
    { 6u, 3840u, 0x40000000u }, // stripped_dark_oak_log
    { 6u, 3840u, 0x40000000u }, // stripped_dark_oak_wood
    { 6u, 3840u, 0x40000000u }, // stripped_jungle_log
    { 6u, 3840u, 0x40000000u }, // stripped_jungle_wood
    { 6u, 3840u, 0x40000000u }, // stripped_mangrove_log
    { 6u, 3840u, 0x40000000u }, // stripped_mangrove_wood
    { 6u, 3840u, 0x40000000u }, // stripped_oak_log
    { 6u, 3840u, 0x40000000u }, // stripped_oak_wood
    { 6u, 3840u, 0x40000000u }, // stripped_pale_oak_log
    { 6u, 3840u, 0x40000000u }, // stripped_pale_oak_wood
    { 6u, 3840u, 0x40000000u }, // stripped_spruce_log
    { 6u, 3840u, 0x40000000u }, // stripped_spruce_wood
    { 6u, 3840u, 0x40000000u }, // stripped_warped_hyphae
    { 6u, 3840u, 0x40000000u }, // stripped_warped_stem
    { 2u, 3840u, 0xBF800000u }, // structure_block
    { 5u, 0u, 0x00000000u }, // structure_void
    { 5u, 0u, 0x00000000u }, // sugar_cane
    { 5u, 0u, 0x00000000u }, // sunflower
    { 6u, 3840u, 0x3E800000u }, // suspicious_gravel
    { 6u, 3840u, 0x3E800000u }, // suspicious_sand
    { 5u, 0u, 0x00000000u }, // sweet_berry_bush
    { 5u, 0u, 0x00000000u }, // tall_dry_grass
    { 5u, 0u, 0x00000000u }, // tall_grass
    { 5u, 256u, 0x00000000u }, // tall_seagrass
    { 6u, 3840u, 0x3F000000u }, // target
    { 6u, 3840u, 0x3FA00000u }, // terracotta
    { 2u, 3840u, 0xBF800000u }, // test_block
    { 3u, 256u, 0xBF800000u }, // test_instance_block
    { 7u, 3840u, 0x3E99999Au }, // tinted_glass
    { 6u, 3840u, 0x00000000u }, // tnt
    { 5u, 14u, 0x00000000u }, // torch
    { 5u, 0u, 0x00000000u }, // torchflower
    { 5u, 0u, 0x00000000u }, // torchflower_crop
    { 6u, 0u, 0x40200000u }, // trapped_chest
    { 7u, 256u, 0x42480000u }, // trial_spawner
    { 5u, 0u, 0x00000000u }, // tripwire
    { 5u, 0u, 0x00000000u }, // tripwire_hook
    { 5u, 256u, 0x00000000u }, // tube_coral
    { 6u, 3840u, 0x3FC00000u }, // tube_coral_block
    { 5u, 256u, 0x00000000u }, // tube_coral_fan
    { 5u, 256u, 0x00000000u }, // tube_coral_wall_fan
    { 6u, 3840u, 0x3FC00000u }, // tuff
    { 6u, 0u, 0x3FC00000u }, // tuff_brick_slab
    { 6u, 0u, 0x3FC00000u }, // tuff_brick_stairs
    { 6u, 0u, 0x3FC00000u }, // tuff_brick_wall
    { 6u, 3840u, 0x3FC00000u }, // tuff_bricks
    { 6u, 0u, 0x3FC00000u }, // tuff_slab
    { 6u, 0u, 0x3FC00000u }, // tuff_stairs
    { 6u, 0u, 0x3FC00000u }, // tuff_wall
    { 7u, 0u, 0x3F000000u }, // turtle_egg
    { 5u, 0u, 0x00000000u }, // twisting_vines
    { 5u, 0u, 0x00000000u }, // twisting_vines_plant
    { 7u, 262u, 0x42480000u }, // vault
    { 6u, 3855u, 0x3E99999Au }, // verdant_froglight
    { 5u, 0u, 0x3E4CCCCDu }, // vine
    { 1u, 0u, 0x00000000u }, // void_air
    { 5u, 14u, 0x00000000u }, // wall_torch
    { 5u, 0u, 0x3F000000u }, // warped_button
    { 7u, 0u, 0x40400000u }, // warped_door
    { 6u, 0u, 0x40000000u }, // warped_fence
    { 6u, 0u, 0x40000000u }, // warped_fence_gate
    { 5u, 0u, 0x00000000u }, // warped_fungus
    { 5u, 0u, 0x3F800000u }, // warped_hanging_sign
    { 6u, 3840u, 0x40000000u }, // warped_hyphae
    { 6u, 3840u, 0x3ECCCCCDu }, // warped_nylium
    { 6u, 3840u, 0x40000000u }, // warped_planks
    { 5u, 0u, 0x3F000000u }, // warped_pressure_plate
    { 5u, 0u, 0x00000000u }, // warped_roots
    { 6u, 0u, 0x40000000u }, // warped_shelf
    { 5u, 0u, 0x3F800000u }, // warped_sign
    { 6u, 0u, 0x40000000u }, // warped_slab
    { 6u, 0u, 0x40000000u }, // warped_stairs
    { 6u, 3840u, 0x40000000u }, // warped_stem
    { 7u, 0u, 0x40400000u }, // warped_trapdoor
    { 7u, 0u, 0x3F800000u }, // warped_wall_hanging_sign
    { 5u, 0u, 0x3F800000u }, // warped_wall_sign
    { 6u, 3840u, 0x3F800000u }, // warped_wart_block
    { 5u, 256u, 0x42C80000u }, // water
    { 7u, 0u, 0x40000000u }, // water_cauldron
    { 6u, 3840u, 0x40400000u }, // waxed_chiseled_copper
    { 7u, 0u, 0x40A00000u }, // waxed_copper_bars
    { 6u, 3840u, 0x40400000u }, // waxed_copper_block
    { 6u, 3840u, 0x40400000u }, // waxed_copper_bulb
    { 7u, 0u, 0x40A00000u }, // waxed_copper_chain
    { 6u, 0u, 0x40400000u }, // waxed_copper_chest
    { 7u, 0u, 0x40400000u }, // waxed_copper_door
    { 7u, 0u, 0x40400000u }, // waxed_copper_golem_statue
    { 7u, 0u, 0x40400000u }, // waxed_copper_grate
    { 7u, 15u, 0x40600000u }, // waxed_copper_lantern
    { 7u, 0u, 0x40400000u }, // waxed_copper_trapdoor
    { 6u, 3840u, 0x40400000u }, // waxed_cut_copper
    { 6u, 0u, 0x40400000u }, // waxed_cut_copper_slab
    { 6u, 0u, 0x40400000u }, // waxed_cut_copper_stairs
    { 6u, 3840u, 0x40400000u }, // waxed_exposed_chiseled_copper
    { 6u, 3840u, 0x40400000u }, // waxed_exposed_copper
    { 7u, 0u, 0x40A00000u }, // waxed_exposed_copper_bars
    { 6u, 3840u, 0x40400000u }, // waxed_exposed_copper_bulb
    { 7u, 0u, 0x40A00000u }, // waxed_exposed_copper_chain
    { 6u, 0u, 0x40400000u }, // waxed_exposed_copper_chest
    { 7u, 0u, 0x40400000u }, // waxed_exposed_copper_door
    { 7u, 0u, 0x40400000u }, // waxed_exposed_copper_golem_statue
    { 7u, 0u, 0x40400000u }, // waxed_exposed_copper_grate
    { 7u, 15u, 0x40600000u }, // waxed_exposed_copper_lantern
    { 7u, 0u, 0x40400000u }, // waxed_exposed_copper_trapdoor
    { 6u, 3840u, 0x40400000u }, // waxed_exposed_cut_copper
    { 6u, 0u, 0x40400000u }, // waxed_exposed_cut_copper_slab
    { 6u, 0u, 0x40400000u }, // waxed_exposed_cut_copper_stairs
    { 7u, 0u, 0x40400000u }, // waxed_exposed_lightning_rod
    { 7u, 0u, 0x40400000u }, // waxed_lightning_rod
    { 6u, 3840u, 0x40400000u }, // waxed_oxidized_chiseled_copper
    { 6u, 3840u, 0x40400000u }, // waxed_oxidized_copper
    { 7u, 0u, 0x40A00000u }, // waxed_oxidized_copper_bars
    { 6u, 3840u, 0x40400000u }, // waxed_oxidized_copper_bulb
    { 7u, 0u, 0x40A00000u }, // waxed_oxidized_copper_chain
    { 6u, 0u, 0x40400000u }, // waxed_oxidized_copper_chest
    { 7u, 0u, 0x40400000u }, // waxed_oxidized_copper_door
    { 7u, 0u, 0x40400000u }, // waxed_oxidized_copper_golem_statue
    { 7u, 0u, 0x40400000u }, // waxed_oxidized_copper_grate
    { 7u, 15u, 0x40600000u }, // waxed_oxidized_copper_lantern
    { 7u, 0u, 0x40400000u }, // waxed_oxidized_copper_trapdoor
    { 6u, 3840u, 0x40400000u }, // waxed_oxidized_cut_copper
    { 6u, 0u, 0x40400000u }, // waxed_oxidized_cut_copper_slab
    { 6u, 0u, 0x40400000u }, // waxed_oxidized_cut_copper_stairs
    { 7u, 0u, 0x40400000u }, // waxed_oxidized_lightning_rod
    { 6u, 3840u, 0x40400000u }, // waxed_weathered_chiseled_copper
    { 6u, 3840u, 0x40400000u }, // waxed_weathered_copper
    { 7u, 0u, 0x40A00000u }, // waxed_weathered_copper_bars
    { 6u, 3840u, 0x40400000u }, // waxed_weathered_copper_bulb
    { 7u, 0u, 0x40A00000u }, // waxed_weathered_copper_chain
    { 6u, 0u, 0x40400000u }, // waxed_weathered_copper_chest
    { 7u, 0u, 0x40400000u }, // waxed_weathered_copper_door
    { 7u, 0u, 0x40400000u }, // waxed_weathered_copper_golem_statue
    { 7u, 0u, 0x40400000u }, // waxed_weathered_copper_grate
    { 7u, 15u, 0x40600000u }, // waxed_weathered_copper_lantern
    { 7u, 0u, 0x40400000u }, // waxed_weathered_copper_trapdoor
    { 6u, 3840u, 0x40400000u }, // waxed_weathered_cut_copper
    { 6u, 0u, 0x40400000u }, // waxed_weathered_cut_copper_slab
    { 6u, 0u, 0x40400000u }, // waxed_weathered_cut_copper_stairs
    { 7u, 0u, 0x40400000u }, // waxed_weathered_lightning_rod
    { 6u, 3840u, 0x40400000u }, // weathered_chiseled_copper
    { 6u, 3840u, 0x40400000u }, // weathered_copper
    { 7u, 0u, 0x40A00000u }, // weathered_copper_bars
    { 6u, 3840u, 0x40400000u }, // weathered_copper_bulb
    { 7u, 0u, 0x40A00000u }, // weathered_copper_chain
    { 6u, 0u, 0x40400000u }, // weathered_copper_chest
    { 7u, 0u, 0x40400000u }, // weathered_copper_door
    { 7u, 0u, 0x40400000u }, // weathered_copper_golem_statue
    { 7u, 0u, 0x40400000u }, // weathered_copper_grate
    { 7u, 15u, 0x40600000u }, // weathered_copper_lantern
    { 7u, 0u, 0x40400000u }, // weathered_copper_trapdoor
    { 6u, 3840u, 0x40400000u }, // weathered_cut_copper
    { 6u, 0u, 0x40400000u }, // weathered_cut_copper_slab
    { 6u, 0u, 0x40400000u }, // weathered_cut_copper_stairs
    { 7u, 0u, 0x40400000u }, // weathered_lightning_rod
    { 5u, 0u, 0x00000000u }, // weeping_vines
    { 5u, 0u, 0x00000000u }, // weeping_vines_plant
    { 6u, 3840u, 0x3F19999Au }, // wet_sponge
    { 5u, 0u, 0x00000000u }, // wheat
    { 5u, 0u, 0x3F800000u }, // white_banner
    { 7u, 0u, 0x3E4CCCCDu }, // white_bed
    { 7u, 0u, 0x3DCCCCCDu }, // white_candle
    { 6u, 0u, 0x3F000000u }, // white_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // white_carpet
    { 6u, 3840u, 0x3FE66666u }, // white_concrete
    { 6u, 3840u, 0x3F000000u }, // white_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // white_glazed_terracotta
    { 7u, 256u, 0x40000000u }, // white_shulker_box
    { 7u, 0u, 0x3E99999Au }, // white_stained_glass
    { 7u, 0u, 0x3E99999Au }, // white_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // white_terracotta
    { 5u, 0u, 0x00000000u }, // white_tulip
    { 5u, 0u, 0x3F800000u }, // white_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // white_wool
    { 5u, 0u, 0x00000000u }, // wildflowers
    { 5u, 0u, 0x00000000u }, // wither_rose
    { 7u, 0u, 0x3F800000u }, // wither_skeleton_skull
    { 6u, 0u, 0x3F800000u }, // wither_skeleton_wall_skull
    { 5u, 0u, 0x3F800000u }, // yellow_banner
    { 7u, 0u, 0x3E4CCCCDu }, // yellow_bed
    { 7u, 0u, 0x3DCCCCCDu }, // yellow_candle
    { 6u, 0u, 0x3F000000u }, // yellow_candle_cake
    { 6u, 0u, 0x3DCCCCCDu }, // yellow_carpet
    { 6u, 3840u, 0x3FE66666u }, // yellow_concrete
    { 6u, 3840u, 0x3F000000u }, // yellow_concrete_powder
    { 6u, 3840u, 0x3FB33333u }, // yellow_glazed_terracotta
    { 7u, 256u, 0x40000000u }, // yellow_shulker_box
    { 7u, 0u, 0x3E99999Au }, // yellow_stained_glass
    { 7u, 0u, 0x3E99999Au }, // yellow_stained_glass_pane
    { 6u, 3840u, 0x3FA00000u }, // yellow_terracotta
    { 5u, 0u, 0x3F800000u }, // yellow_wall_banner
    { 6u, 3840u, 0x3F4CCCCDu }, // yellow_wool
    { 7u, 0u, 0x3F800000u }, // zombie_head
    { 6u, 0u, 0x3F800000u }, // zombie_wall_head
};

// state_to_block[]: expanded u16 table, one entry per state id (no runtime search).
constexpr uint16_t kStateToBlock[kStateCount] = {
    19u, 954u, 416u, 756u, 352u, 753u, 24u, 735u, 420u, 420u, 356u, 206u, 733u, 733u, 211u, 637u, 942u, 72u, 486u, 7u, 175u, 295u, 705u, 705u,
    705u, 695u, 582u, 44u, 41u, 639u, 639u, 944u, 944u, 74u, 74u, 488u, 488u, 9u, 9u, 177u, 177u, 297u, 297u, 697u, 697u, 584u, 584u, 584u,
    584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u,
    584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 584u, 58u, 1050u, 1050u, 1050u, 1050u, 1050u, 1050u, 1050u, 1050u, 1050u, 1050u,
    1050u, 1050u, 1050u, 1050u, 1050u, 1050u, 505u, 505u, 505u, 505u, 505u, 505u, 505u, 505u, 505u, 505u, 505u, 505u, 505u, 505u, 505u, 505u, 885u, 992u,
    992u, 992u, 992u, 855u, 421u, 991u, 991u, 991u, 991u, 415u, 341u, 474u, 342u, 205u, 337u, 621u, 636u, 636u, 636u, 941u, 941u, 941u, 71u, 71u,
    71u, 485u, 485u, 485u, 6u, 6u, 6u, 174u, 174u, 174u, 294u, 294u, 294u, 694u, 694u, 694u, 581u, 581u, 581u, 585u, 585u, 613u, 613u, 613u,
    35u, 35u, 35u, 983u, 983u, 983u, 967u, 967u, 967u, 975u, 975u, 975u, 964u, 964u, 964u, 969u, 969u, 969u, 973u, 973u, 973u, 981u, 981u, 981u,
    979u, 979u, 979u, 977u, 977u, 977u, 966u, 966u, 966u, 647u, 647u, 647u, 952u, 952u, 952u, 82u, 82u, 82u, 496u, 496u, 496u, 17u, 17u, 17u,
    185u, 185u, 185u, 305u, 305u, 305u, 593u, 593u, 593u, 980u, 980u, 980u, 984u, 984u, 984u, 968u, 968u, 968u, 976u, 976u, 976u, 965u, 965u, 965u,
    970u, 970u, 970u, 974u, 974u, 974u, 982u, 982u, 982u, 978u, 978u, 978u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u,
    635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 635u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u,
    940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 940u, 70u, 70u, 70u, 70u,
    70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u, 70u,
    484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u, 484u,
    484u, 484u, 484u, 484u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u,
    5u, 5u, 5u, 5u, 5u, 5u, 5u, 5u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u,
    173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 173u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u,
    293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 293u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u,
    693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 693u, 580u, 580u, 580u, 580u,
    580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u, 580u,
    32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u, 32u,
    32u, 32u, 32u, 32u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u,
    405u, 405u, 405u, 405u, 405u, 405u, 405u, 405u, 933u, 1129u, 410u, 502u, 343u, 501u, 358u, 358u, 358u, 358u, 358u, 358u, 358u, 358u, 358u, 358u,
    358u, 358u, 886u, 196u, 270u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u, 629u,
    629u, 629u, 629u, 1132u, 1132u, 1132u, 1132u, 1132u, 1132u, 1132u, 1132u, 1132u, 1132u, 1132u, 1132u, 1132u, 1132u, 1132u, 1132u, 653u, 653u, 653u, 653u, 653u,
    653u, 653u, 653u, 653u, 653u, 653u, 653u, 653u, 653u, 653u, 653u, 561u, 561u, 561u, 561u, 561u, 561u, 561u, 561u, 561u, 561u, 561u, 561u, 561u,
    561u, 561u, 561u, 512u, 512u, 512u, 512u, 512u, 512u, 512u, 512u, 512u, 512u, 512u, 512u, 512u, 512u, 512u, 512u, 1151u, 1151u, 1151u, 1151u, 1151u,
    1151u, 1151u, 1151u, 1151u, 1151u, 1151u, 1151u, 1151u, 1151u, 1151u, 1151u, 545u, 545u, 545u, 545u, 545u, 545u, 545u, 545u, 545u, 545u, 545u, 545u, 545u,
    545u, 545u, 545u, 712u, 712u, 712u, 712u, 712u, 712u, 712u, 712u, 712u, 712u, 712u, 712u, 712u, 712u, 712u, 712u, 423u, 423u, 423u, 423u, 423u,
    423u, 423u, 423u, 423u, 423u, 423u, 423u, 423u, 423u, 423u, 423u, 526u, 526u, 526u, 526u, 526u, 526u, 526u, 526u, 526u, 526u, 526u, 526u, 526u,
    526u, 526u, 526u, 273u, 273u, 273u, 273u, 273u, 273u, 273u, 273u, 273u, 273u, 273u, 273u, 273u, 273u, 273u, 273u, 815u, 815u, 815u, 815u, 815u,
    815u, 815u, 815u, 815u, 815u, 815u, 815u, 815u, 815u, 815u, 815u, 103u, 103u, 103u, 103u, 103u, 103u, 103u, 103u, 103u, 103u, 103u, 103u, 103u,
    103u, 103u, 103u, 130u, 130u, 130u, 130u, 130u, 130u, 130u, 130u, 130u, 130u, 130u, 130u, 130u, 130u, 130u, 130u, 437u, 437u, 437u, 437u, 437u,
    437u, 437u, 437u, 437u, 437u, 437u, 437u, 437u, 437u, 437u, 437u, 842u, 842u, 842u, 842u, 842u, 842u, 842u, 842u, 842u, 842u, 842u, 842u, 842u,
    842u, 842u, 842u, 84u, 84u, 84u, 84u, 84u, 84u, 84u, 84u, 84u, 84u, 84u, 84u, 84u, 84u, 84u, 84u, 804u, 804u, 804u, 804u, 804u,
    804u, 804u, 804u, 804u, 804u, 804u, 804u, 804u, 804u, 804u, 804u, 804u, 804u, 804u, 804u, 804u, 804u, 804u, 804u, 349u, 349u, 349u, 349u, 349u,
    349u, 349u, 349u, 349u, 349u, 349u, 349u, 349u, 349u, 349u, 349u, 349u, 349u, 349u, 349u, 349u, 349u, 349u, 349u, 953u, 953u, 953u, 953u, 953u,
    953u, 953u, 953u, 953u, 953u, 953u, 953u, 215u, 900u, 395u, 318u, 151u, 899u, 994u, 898u, 996u, 996u, 727u, 727u, 727u, 727u, 727u, 727u, 727u,
    727u, 727u, 727u, 727u, 727u, 728u, 728u, 728u, 728u, 728u, 728u, 728u, 728u, 728u, 728u, 728u, 728u, 728u, 728u, 728u, 728u, 728u, 728u, 728u,
    728u, 728u, 728u, 728u, 728u, 1145u, 666u, 573u, 524u, 1163u, 557u, 726u, 435u, 538u, 285u, 827u, 117u, 144u, 449u, 866u, 96u, 607u, 607u, 607u,
    607u, 607u, 607u, 607u, 607u, 607u, 607u, 607u, 607u, 287u, 1004u, 763u, 111u, 20u, 33u, 864u, 664u, 1143u, 724u, 667u, 234u, 1147u, 542u, 137u,
    849u, 414u, 471u, 128u, 1002u, 1002u, 119u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u,
    188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u,
    188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u,
    188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u,
    188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u,
    188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u,
    188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u,
    188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u,
    188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u,
    188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u,
    188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 188u, 10u,
    10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u,
    10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u,
    10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u,
    47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u,
    47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u, 47u,
    47u, 47u, 47u, 47u, 47u, 47u, 47u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u,
    75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u,
    75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 75u, 178u,
    178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u,
    178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u,
    178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 178u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u,
    256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u,
    256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u, 256u,
    256u, 256u, 256u, 256u, 256u, 256u, 256u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u,
    298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u,
    298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 298u, 489u,
    489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u,
    489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u,
    489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 489u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u,
    586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u,
    586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u, 586u,
    586u, 586u, 586u, 586u, 586u, 586u, 586u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u,
    640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u,
    640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 640u, 698u,
    698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u,
    698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u,
    698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 698u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u,
    945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u,
    945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u, 945u,
    945u, 945u, 945u, 945u, 945u, 945u, 945u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u,
    1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u,
    1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 1041u, 599u,
    649u, 1003u, 1029u, 1029u, 1029u, 1029u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u,
    396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 396u, 926u, 932u, 242u, 242u, 242u, 242u, 242u, 242u, 242u, 242u,
    242u, 242u, 242u, 242u, 242u, 242u, 242u, 242u, 242u, 242u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u,
    643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u,
    643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u,
    643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 643u, 186u, 186u, 186u, 186u, 186u, 186u,
    186u, 186u, 186u, 186u, 186u, 186u, 186u, 186u, 186u, 186u, 186u, 186u, 186u, 186u, 186u, 186u, 186u, 186u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u,
    872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 872u, 351u, 339u, 350u, 241u, 1130u, 1130u,
    1130u, 1130u, 1130u, 1130u, 1130u, 1130u, 394u, 394u, 394u, 394u, 394u, 394u, 394u, 394u, 408u, 408u, 408u, 408u, 408u, 408u, 408u, 408u, 641u, 641u,
    641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u, 641u,
    641u, 641u, 641u, 641u, 641u, 641u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u,
    946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 946u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u,
    76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 76u, 11u, 11u,
    11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u, 11u,
    11u, 11u, 11u, 11u, 11u, 11u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u,
    179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 179u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u,
    490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 490u, 299u, 299u,
    299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u, 299u,
    299u, 299u, 299u, 299u, 299u, 299u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u,
    699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 699u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u,
    587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 587u, 48u, 48u,
    48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u, 48u,
    48u, 48u, 48u, 48u, 48u, 48u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u,
    631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u,
    631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 631u, 499u, 499u,
    499u, 499u, 499u, 499u, 499u, 499u, 837u, 837u, 837u, 837u, 837u, 837u, 837u, 837u, 837u, 837u, 837u, 837u, 837u, 837u, 837u, 837u, 837u, 837u,
    837u, 837u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u,
    213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u,
    213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u,
    213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 213u, 646u, 646u, 646u, 646u, 646u, 646u, 646u, 646u, 951u, 951u, 951u, 951u, 951u, 951u,
    951u, 951u, 81u, 81u, 81u, 81u, 81u, 81u, 81u, 81u, 16u, 16u, 16u, 16u, 16u, 16u, 16u, 16u, 184u, 184u, 184u, 184u, 184u, 184u,
    184u, 184u, 495u, 495u, 495u, 495u, 495u, 495u, 495u, 495u, 304u, 304u, 304u, 304u, 304u, 304u, 304u, 304u, 704u, 704u, 704u, 704u, 704u, 704u,
    704u, 704u, 592u, 592u, 592u, 592u, 592u, 592u, 592u, 592u, 53u, 53u, 53u, 53u, 53u, 53u, 53u, 53u, 634u, 634u, 634u, 634u, 634u, 634u,
    634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u,
    634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u,
    634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 634u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u,
    939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u,
    939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u, 939u,
    939u, 939u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u,
    69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u,
    69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 69u, 4u, 4u, 4u, 4u, 4u, 4u,
    4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u,
    4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u,
    4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 4u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u,
    172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u,
    172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u, 172u,
    172u, 172u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u,
    483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u,
    483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 483u, 292u, 292u, 292u, 292u, 292u, 292u,
    292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u,
    292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u,
    292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 292u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u,
    692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u,
    692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u, 692u,
    692u, 692u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u,
    250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u,
    250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 250u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u,
    1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u,
    1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u,
    1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 1035u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u,
    579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u,
    579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u, 579u,
    579u, 579u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u,
    40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u,
    40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 40u, 645u, 645u, 645u, 645u, 645u, 645u,
    645u, 645u, 950u, 950u, 950u, 950u, 950u, 950u, 950u, 950u, 80u, 80u, 80u, 80u, 80u, 80u, 80u, 80u, 15u, 15u, 15u, 15u, 15u, 15u,
    15u, 15u, 183u, 183u, 183u, 183u, 183u, 183u, 183u, 183u, 494u, 494u, 494u, 494u, 494u, 494u, 494u, 494u, 303u, 303u, 303u, 303u, 303u, 303u,
    303u, 303u, 703u, 703u, 703u, 703u, 703u, 703u, 703u, 703u, 591u, 591u, 591u, 591u, 591u, 591u, 591u, 591u, 262u, 262u, 262u, 262u, 262u, 262u,
    262u, 262u, 1047u, 1047u, 1047u, 1047u, 1047u, 1047u, 1047u, 1047u, 52u, 52u, 52u, 52u, 52u, 52u, 52u, 52u, 509u, 509u, 509u, 509u, 509u, 509u,
    509u, 509u, 509u, 509u, 509u, 509u, 509u, 509u, 509u, 509u, 509u, 509u, 509u, 509u, 509u, 509u, 509u, 509u, 960u, 960u, 473u, 473u, 473u, 473u,
    473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u,
    473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u,
    473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 473u, 638u, 638u, 943u, 943u, 73u, 73u, 487u, 487u, 8u, 8u, 176u, 176u,
    296u, 296u, 696u, 696u, 583u, 583u, 45u, 45u, 869u, 869u, 344u, 344u, 870u, 870u, 871u, 871u, 871u, 871u, 871u, 871u, 871u, 871u, 959u, 959u,
    959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 959u, 923u, 923u,
    923u, 923u, 923u, 923u, 923u, 923u, 462u, 924u, 152u, 152u, 152u, 152u, 152u, 152u, 152u, 152u, 152u, 152u, 152u, 152u, 152u, 152u, 152u, 152u,
    153u, 202u, 989u, 989u, 989u, 989u, 989u, 989u, 989u, 989u, 989u, 989u, 989u, 989u, 989u, 989u, 989u, 989u, 478u, 478u, 632u, 632u, 632u, 632u,
    632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u, 632u,
    632u, 632u, 632u, 632u, 628u, 928u, 929u, 56u, 56u, 56u, 738u, 738u, 738u, 930u, 931u, 931u, 931u, 931u, 231u, 233u, 233u, 233u, 233u, 413u,
    622u, 622u, 162u, 162u, 162u, 162u, 476u, 476u, 476u, 476u, 154u, 154u, 154u, 154u, 154u, 154u, 154u, 874u, 874u, 874u, 874u, 874u, 874u, 874u,
    874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u,
    874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u,
    874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 874u, 1140u, 661u, 569u, 520u, 1159u, 553u, 721u, 431u, 534u, 281u, 823u, 113u, 140u, 445u, 861u,
    92u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u,
    644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u,
    644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 644u, 949u, 949u, 949u, 949u, 949u, 949u, 949u,
    949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u,
    949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u,
    949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 949u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u,
    79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u,
    79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u, 79u,
    79u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u,
    493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u,
    493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 493u, 14u, 14u, 14u, 14u, 14u, 14u, 14u,
    14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u,
    14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u,
    14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 14u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u,
    182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u,
    182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u, 182u,
    182u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u,
    302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u,
    302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 302u, 702u, 702u, 702u, 702u, 702u, 702u, 702u,
    702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u,
    702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u,
    702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 702u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u,
    590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u,
    590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u, 590u,
    590u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u,
    51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u,
    51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 51u, 958u, 606u, 239u, 197u, 684u, 612u, 468u,
    464u, 469u, 467u, 465u, 463u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u,
    138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u,
    138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 138u, 850u, 850u, 850u,
    850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u,
    850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u,
    850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 850u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u,
    614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u,
    614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u, 614u,
    614u, 614u, 614u, 614u, 614u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u,
    470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 470u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u,
    221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 221u, 381u, 381u, 381u,
    381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u, 381u,
    381u, 381u, 381u, 381u, 381u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u,
    1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 1114u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u,
    670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 670u, 1053u, 1053u, 1053u,
    1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u, 1053u,
    1053u, 1053u, 1053u, 1053u, 1053u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u,
    1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1068u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u,
    1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1099u, 1084u, 1084u, 1084u,
    1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u, 1084u,
    1084u, 1084u, 1084u, 1084u, 1084u, 472u, 472u, 472u, 472u, 472u, 472u, 224u, 224u, 224u, 224u, 224u, 224u, 383u, 383u, 383u, 383u, 383u, 383u, 1116u,
    1116u, 1116u, 1116u, 1116u, 1116u, 672u, 672u, 672u, 672u, 672u, 672u, 1056u, 1056u, 1056u, 1056u, 1056u, 1056u, 1070u, 1070u, 1070u, 1070u, 1070u, 1070u, 1101u,
    1101u, 1101u, 1101u, 1101u, 1101u, 1086u, 1086u, 1086u, 1086u, 1086u, 1086u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u,
    411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 411u, 812u, 595u, 30u, 30u, 30u,
    30u, 29u, 29u, 29u, 29u, 813u, 813u, 813u, 813u, 813u, 813u, 813u, 813u, 596u, 596u, 596u, 596u, 596u, 596u, 596u, 596u, 1027u, 1027u, 1027u,
    1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u, 1027u,
    1027u, 1027u, 1027u, 1027u, 1027u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u,
    412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u,
    412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u,
    412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u,
    412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u,
    412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 412u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u,
    881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u,
    881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u,
    881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u,
    881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u,
    881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 881u, 633u, 633u, 633u,
    633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u, 633u,
    633u, 633u, 633u, 633u, 633u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u,
    126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u,
    126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u,
    126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 126u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u,
    956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u,
    956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u,
    956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 956u, 610u, 610u, 610u,
    610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u,
    610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u,
    610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u, 610u,
    610u, 610u, 610u, 610u, 610u, 615u, 615u, 543u, 876u, 880u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u,
    878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u,
    878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u,
    878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 878u, 877u, 877u, 877u, 877u, 877u, 877u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u,
    879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 879u, 195u, 620u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u,
    616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 616u, 618u, 618u,
    618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u,
    618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u,
    618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u, 618u,
    618u, 618u, 618u, 618u, 618u, 618u, 625u, 625u, 625u, 625u, 368u, 124u, 124u, 124u, 124u, 124u, 124u, 124u, 124u, 163u, 1051u, 1051u, 1051u, 506u,
    803u, 803u, 803u, 370u, 371u, 371u, 371u, 371u, 371u, 371u, 371u, 371u, 373u, 359u, 868u, 868u, 216u, 216u, 216u, 216u, 216u, 216u, 216u, 216u,
    216u, 216u, 216u, 216u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u,
    888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u,
    888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u,
    888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 888u, 367u, 340u, 378u, 378u, 378u, 378u, 378u, 378u, 378u, 378u, 1009u, 1009u,
    1009u, 1009u, 1009u, 1009u, 1009u, 1009u, 1009u, 1009u, 1009u, 1009u, 1009u, 1009u, 1009u, 1009u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u,
    1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u,
    1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u,
    1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u,
    1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u,
    1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 1008u, 366u, 948u,
    948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u,
    948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u,
    948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u, 948u,
    948u, 948u, 948u, 948u, 948u, 948u, 948u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u,
    78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u,
    78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u,
    78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 78u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u,
    492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u,
    492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u,
    492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 492u, 217u,
    217u, 217u, 217u, 217u, 217u, 217u, 217u, 217u, 217u, 217u, 217u, 57u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u, 214u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u,
    602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 602u, 403u, 797u, 787u, 796u, 770u, 784u, 765u, 774u, 780u, 791u, 786u, 782u,
    779u, 793u, 771u, 766u, 768u, 795u, 789u, 800u, 792u, 790u, 776u, 785u, 801u, 794u, 772u, 781u, 773u, 160u, 160u, 160u, 160u, 160u, 160u, 160u,
    160u, 764u, 764u, 764u, 764u, 764u, 764u, 764u, 764u, 630u, 630u, 630u, 630u, 630u, 630u, 630u, 630u, 630u, 630u, 630u, 630u, 630u, 630u, 630u,
    630u, 630u, 630u, 630u, 630u, 630u, 630u, 630u, 630u, 935u, 935u, 935u, 935u, 935u, 935u, 935u, 935u, 935u, 935u, 935u, 935u, 935u, 935u, 935u,
    935u, 935u, 935u, 935u, 935u, 935u, 935u, 935u, 935u, 65u, 65u, 65u, 65u, 65u, 65u, 65u, 65u, 65u, 65u, 65u, 65u, 65u, 65u, 65u,
    65u, 65u, 65u, 65u, 65u, 65u, 65u, 65u, 65u, 479u, 479u, 479u, 479u, 479u, 479u, 479u, 479u, 479u, 479u, 479u, 479u, 479u, 479u, 479u,
    479u, 479u, 479u, 479u, 479u, 479u, 479u, 479u, 479u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u,
    0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 168u, 168u, 168u, 168u, 168u, 168u, 168u, 168u, 168u, 168u, 168u, 168u, 168u, 168u, 168u,
    168u, 168u, 168u, 168u, 168u, 168u, 168u, 168u, 168u, 288u, 288u, 288u, 288u, 288u, 288u, 288u, 288u, 288u, 288u, 288u, 288u, 288u, 288u, 288u,
    288u, 288u, 288u, 288u, 288u, 288u, 288u, 288u, 288u, 688u, 688u, 688u, 688u, 688u, 688u, 688u, 688u, 688u, 688u, 688u, 688u, 688u, 688u, 688u,
    688u, 688u, 688u, 688u, 688u, 688u, 688u, 688u, 688u, 575u, 575u, 575u, 575u, 575u, 575u, 575u, 575u, 575u, 575u, 575u, 575u, 575u, 575u, 575u,
    575u, 575u, 575u, 575u, 575u, 575u, 575u, 575u, 575u, 36u, 36u, 36u, 36u, 36u, 36u, 36u, 36u, 36u, 36u, 36u, 36u, 36u, 36u, 36u,
    36u, 36u, 36u, 36u, 36u, 36u, 36u, 36u, 36u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u,
    903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 903u, 904u, 904u, 904u, 904u, 904u, 904u, 904u,
    904u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u,
    1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1148u, 1149u, 1149u, 1149u, 1149u, 1149u, 1149u, 1149u, 1149u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u,
    1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u, 1164u,
    1164u, 1165u, 1165u, 1165u, 1165u, 1165u, 1165u, 1165u, 1165u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u,
    731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 731u, 732u, 732u, 732u, 732u, 732u, 732u, 732u,
    732u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u,
    243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 243u, 244u, 244u, 244u, 244u, 244u, 244u, 244u, 244u, 360u, 360u, 360u, 360u, 360u, 360u, 360u,
    360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u, 360u,
    360u, 361u, 361u, 361u, 361u, 361u, 361u, 361u, 361u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u,
    709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 709u, 710u, 710u, 710u, 710u, 710u, 710u, 710u,
    710u, 28u, 28u, 28u, 28u, 187u, 187u, 187u, 187u, 286u, 286u, 286u, 286u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u,
    1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 1006u, 539u, 539u, 539u, 539u, 539u, 539u, 539u, 539u, 539u, 539u, 539u,
    539u, 539u, 539u, 539u, 539u, 454u, 454u, 454u, 454u, 454u, 454u, 454u, 454u, 454u, 454u, 454u, 454u, 454u, 454u, 454u, 454u, 218u, 218u, 218u,
    218u, 218u, 218u, 218u, 218u, 218u, 218u, 218u, 218u, 218u, 218u, 218u, 218u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u,
    309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 309u, 867u, 623u, 457u,
    457u, 457u, 457u, 457u, 457u, 457u, 457u, 457u, 457u, 832u, 193u, 834u, 834u, 834u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u,
    836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u,
    836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u,
    836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 836u, 18u, 18u,
    18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 18u, 365u, 365u,
    365u, 365u, 365u, 365u, 365u, 365u, 365u, 365u, 365u, 365u, 1142u, 663u, 571u, 522u, 1161u, 555u, 723u, 433u, 536u, 283u, 825u, 115u, 142u, 447u,
    863u, 94u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u,
    1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 1141u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u,
    662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 662u, 570u, 570u, 570u, 570u, 570u, 570u,
    570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u, 570u,
    570u, 570u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u,
    521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 521u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u,
    1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 1160u, 554u, 554u, 554u, 554u, 554u, 554u,
    554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u, 554u,
    554u, 554u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u,
    722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 722u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u,
    432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 432u, 535u, 535u, 535u, 535u, 535u, 535u,
    535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u, 535u,
    535u, 535u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u,
    282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 282u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u,
    824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 824u, 114u, 114u, 114u, 114u, 114u, 114u,
    114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u, 114u,
    114u, 114u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u,
    141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 141u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u,
    446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 446u, 862u, 862u, 862u, 862u, 862u, 862u,
    862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u, 862u,
    862u, 862u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u,
    93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 93u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u,
    13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u,
    13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u,
    13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 13u, 181u, 181u, 181u, 181u, 181u, 181u,
    181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u,
    181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u,
    181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u, 181u,
    181u, 181u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u,
    301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u,
    301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u,
    301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 301u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u,
    701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u,
    701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u,
    701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 701u, 589u, 589u, 589u, 589u, 589u, 589u,
    589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u,
    589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u,
    589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u, 589u,
    589u, 589u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u,
    50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u,
    50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u,
    50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 50u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u,
    43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u,
    43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u,
    43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 43u, 905u, 55u, 55u, 510u, 510u, 510u,
    510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u, 510u,
    510u, 510u, 510u, 510u, 510u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u,
    475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u,
    475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 475u, 805u, 808u, 306u,
    810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u,
    810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u,
    810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u,
    810u, 810u, 810u, 810u, 810u, 810u, 810u, 810u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u,
    807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u,
    807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u,
    807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 807u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u,
    308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u,
    308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u,
    308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u, 308u,
    809u, 809u, 809u, 809u, 809u, 809u, 806u, 806u, 806u, 806u, 806u, 806u, 307u, 307u, 307u, 307u, 307u, 307u, 896u, 452u, 452u, 452u, 1135u, 656u,
    564u, 515u, 1154u, 548u, 715u, 426u, 529u, 276u, 818u, 106u, 133u, 440u, 845u, 87u, 998u, 204u, 683u, 990u, 990u, 541u, 541u, 884u, 884u, 707u,
    707u, 995u, 995u, 504u, 504u, 1131u, 1131u, 1131u, 1131u, 1131u, 1131u, 1131u, 1131u, 1131u, 1131u, 1131u, 1131u, 1131u, 1131u, 1131u, 1131u, 652u, 652u, 652u,
    652u, 652u, 652u, 652u, 652u, 652u, 652u, 652u, 652u, 652u, 652u, 652u, 652u, 560u, 560u, 560u, 560u, 560u, 560u, 560u, 560u, 560u, 560u, 560u,
    560u, 560u, 560u, 560u, 560u, 511u, 511u, 511u, 511u, 511u, 511u, 511u, 511u, 511u, 511u, 511u, 511u, 511u, 511u, 511u, 511u, 1150u, 1150u, 1150u,
    1150u, 1150u, 1150u, 1150u, 1150u, 1150u, 1150u, 1150u, 1150u, 1150u, 1150u, 1150u, 1150u, 544u, 544u, 544u, 544u, 544u, 544u, 544u, 544u, 544u, 544u, 544u,
    544u, 544u, 544u, 544u, 544u, 711u, 711u, 711u, 711u, 711u, 711u, 711u, 711u, 711u, 711u, 711u, 711u, 711u, 711u, 711u, 711u, 422u, 422u, 422u,
    422u, 422u, 422u, 422u, 422u, 422u, 422u, 422u, 422u, 422u, 422u, 422u, 422u, 525u, 525u, 525u, 525u, 525u, 525u, 525u, 525u, 525u, 525u, 525u,
    525u, 525u, 525u, 525u, 525u, 272u, 272u, 272u, 272u, 272u, 272u, 272u, 272u, 272u, 272u, 272u, 272u, 272u, 272u, 272u, 272u, 814u, 814u, 814u,
    814u, 814u, 814u, 814u, 814u, 814u, 814u, 814u, 814u, 814u, 814u, 814u, 814u, 102u, 102u, 102u, 102u, 102u, 102u, 102u, 102u, 102u, 102u, 102u,
    102u, 102u, 102u, 102u, 102u, 129u, 129u, 129u, 129u, 129u, 129u, 129u, 129u, 129u, 129u, 129u, 129u, 129u, 129u, 129u, 129u, 436u, 436u, 436u,
    436u, 436u, 436u, 436u, 436u, 436u, 436u, 436u, 436u, 436u, 436u, 436u, 436u, 841u, 841u, 841u, 841u, 841u, 841u, 841u, 841u, 841u, 841u, 841u,
    841u, 841u, 841u, 841u, 841u, 83u, 83u, 83u, 83u, 83u, 83u, 83u, 83u, 83u, 83u, 83u, 83u, 83u, 83u, 83u, 83u, 1144u, 1144u, 1144u,
    1144u, 665u, 665u, 665u, 665u, 572u, 572u, 572u, 572u, 523u, 523u, 523u, 523u, 1162u, 1162u, 1162u, 1162u, 556u, 556u, 556u, 556u, 725u, 725u, 725u,
    725u, 434u, 434u, 434u, 434u, 537u, 537u, 537u, 537u, 284u, 284u, 284u, 284u, 826u, 826u, 826u, 826u, 116u, 116u, 116u, 116u, 143u, 143u, 143u,
    143u, 448u, 448u, 448u, 448u, 865u, 865u, 865u, 865u, 95u, 95u, 95u, 95u, 856u, 194u, 268u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u,
    858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u,
    858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u,
    858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u, 858u,
    642u, 642u, 642u, 642u, 642u, 642u, 947u, 947u, 947u, 947u, 947u, 947u, 77u, 77u, 77u, 77u, 77u, 77u, 491u, 491u, 491u, 491u, 491u, 491u,
    12u, 12u, 12u, 12u, 12u, 12u, 180u, 180u, 180u, 180u, 180u, 180u, 300u, 300u, 300u, 300u, 300u, 300u, 700u, 700u, 700u, 700u, 700u, 700u,
    588u, 588u, 588u, 588u, 588u, 588u, 49u, 49u, 49u, 49u, 49u, 49u, 42u, 42u, 42u, 42u, 42u, 42u, 961u, 961u, 961u, 961u, 961u, 961u,
    921u, 921u, 921u, 921u, 921u, 921u, 887u, 887u, 887u, 887u, 887u, 887u, 271u, 271u, 271u, 271u, 271u, 271u, 708u, 708u, 708u, 708u, 708u, 708u,
    212u, 212u, 212u, 212u, 212u, 212u, 125u, 125u, 125u, 125u, 125u, 125u, 955u, 955u, 955u, 955u, 955u, 955u, 609u, 609u, 609u, 609u, 609u, 609u,
    617u, 617u, 617u, 617u, 617u, 617u, 835u, 835u, 835u, 835u, 835u, 835u, 857u, 857u, 857u, 857u, 857u, 857u, 269u, 269u, 269u, 269u, 269u, 269u,
    830u, 830u, 830u, 830u, 830u, 830u, 920u, 917u, 911u, 914u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u,
    938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 938u, 68u, 68u, 68u, 68u, 68u, 68u,
    68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u, 68u,
    68u, 68u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u,
    482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 482u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u,
    3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 3u, 171u, 171u, 171u, 171u, 171u, 171u,
    171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u, 171u,
    171u, 171u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u,
    291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 291u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u,
    691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 691u, 578u, 578u, 578u, 578u, 578u, 578u,
    578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u, 578u,
    578u, 578u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u,
    39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 39u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u,
    937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 937u, 67u, 67u, 67u, 67u, 67u, 67u,
    67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u, 67u,
    67u, 67u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u,
    481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 481u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u,
    2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 2u, 170u, 170u, 170u, 170u, 170u, 170u,
    170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u, 170u,
    170u, 170u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u,
    290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 290u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u,
    690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 690u, 577u, 577u, 577u, 577u, 577u, 577u,
    577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u, 577u,
    577u, 577u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u,
    38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 38u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u,
    936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u,
    936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u, 936u,
    936u, 936u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u,
    66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u,
    66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 66u, 480u, 480u, 480u, 480u, 480u, 480u,
    480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u,
    480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u,
    480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 480u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u,
    1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u,
    1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u, 1u,
    1u, 1u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u,
    169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u,
    169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 169u, 289u, 289u, 289u, 289u, 289u, 289u,
    289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u,
    289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u,
    289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 289u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u,
    689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u,
    689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u, 689u,
    689u, 689u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u,
    576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u,
    576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 576u, 37u, 37u, 37u, 37u, 37u, 37u,
    37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u,
    37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u,
    37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 37u, 372u, 372u, 372u, 372u, 372u, 372u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u,
    201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u,
    201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u,
    201u, 201u, 201u, 201u, 201u, 201u, 201u, 201u, 200u, 200u, 200u, 200u, 200u, 200u, 828u, 829u, 829u, 829u, 831u, 831u, 831u, 831u, 831u, 831u,
    831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u,
    831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u,
    831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u, 831u,
    831u, 831u, 377u, 1005u, 1005u, 729u, 729u, 729u, 729u, 729u, 729u, 729u, 729u, 729u, 729u, 730u, 730u, 61u, 61u, 61u, 61u, 357u, 369u, 875u,
    875u, 875u, 875u, 875u, 875u, 875u, 875u, 875u, 875u, 875u, 875u, 167u, 167u, 167u, 167u, 167u, 167u, 167u, 167u, 167u, 167u, 167u, 167u, 407u,
    407u, 407u, 407u, 574u, 626u, 854u, 118u, 118u, 118u, 988u, 648u, 648u, 648u, 648u, 648u, 648u, 648u, 648u, 648u, 648u, 648u, 648u, 902u, 902u,
    902u, 902u, 902u, 902u, 1139u, 1139u, 1139u, 1139u, 1139u, 1139u, 660u, 660u, 660u, 660u, 660u, 660u, 568u, 568u, 568u, 568u, 568u, 568u, 519u, 519u,
    519u, 519u, 519u, 519u, 1158u, 1158u, 1158u, 1158u, 1158u, 1158u, 552u, 552u, 552u, 552u, 552u, 552u, 720u, 720u, 720u, 720u, 720u, 720u, 430u, 430u,
    430u, 430u, 430u, 430u, 533u, 533u, 533u, 533u, 533u, 533u, 280u, 280u, 280u, 280u, 280u, 280u, 822u, 822u, 822u, 822u, 822u, 822u, 112u, 112u,
    112u, 112u, 112u, 112u, 139u, 139u, 139u, 139u, 139u, 139u, 444u, 444u, 444u, 444u, 444u, 444u, 860u, 860u, 860u, 860u, 860u, 860u, 91u, 91u,
    91u, 91u, 91u, 91u, 1138u, 1138u, 1138u, 1138u, 659u, 659u, 659u, 659u, 567u, 567u, 567u, 567u, 518u, 518u, 518u, 518u, 1157u, 1157u, 1157u, 1157u,
    551u, 551u, 551u, 551u, 718u, 718u, 718u, 718u, 429u, 429u, 429u, 429u, 532u, 532u, 532u, 532u, 279u, 279u, 279u, 279u, 821u, 821u, 821u, 821u,
    109u, 109u, 109u, 109u, 136u, 136u, 136u, 136u, 443u, 443u, 443u, 443u, 848u, 848u, 848u, 848u, 90u, 90u, 90u, 90u, 1136u, 657u, 565u, 516u,
    1155u, 549u, 716u, 427u, 530u, 277u, 819u, 107u, 134u, 441u, 846u, 88u, 1137u, 658u, 566u, 517u, 1156u, 550u, 717u, 428u, 531u, 278u, 820u, 108u,
    135u, 442u, 847u, 89u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u, 497u,
    497u, 497u, 497u, 497u, 497u, 497u, 498u, 363u, 1022u, 1022u, 1022u, 1022u, 1022u, 1022u, 1022u, 1022u, 1022u, 1022u, 1022u, 1022u, 922u, 922u, 922u, 362u,
    362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u, 362u,
    362u, 362u, 362u, 362u, 362u, 362u, 362u, 328u, 311u, 315u, 320u, 324u, 1011u, 121u, 147u, 398u, 459u, 327u, 327u, 310u, 310u, 314u, 314u, 319u,
    319u, 323u, 323u, 1010u, 1010u, 120u, 120u, 146u, 146u, 397u, 397u, 458u, 458u, 329u, 329u, 312u, 312u, 316u, 316u, 321u, 321u, 325u, 325u, 1012u,
    1012u, 122u, 122u, 148u, 148u, 399u, 399u, 460u, 460u, 330u, 330u, 330u, 330u, 330u, 330u, 330u, 330u, 313u, 313u, 313u, 313u, 313u, 313u, 313u,
    313u, 317u, 317u, 317u, 317u, 317u, 317u, 317u, 317u, 322u, 322u, 322u, 322u, 322u, 322u, 322u, 322u, 326u, 326u, 326u, 326u, 326u, 326u, 326u,
    326u, 1013u, 1013u, 1013u, 1013u, 1013u, 1013u, 1013u, 1013u, 123u, 123u, 123u, 123u, 123u, 123u, 123u, 123u, 149u, 149u, 149u, 149u, 149u, 149u, 149u,
    149u, 400u, 400u, 400u, 400u, 400u, 400u, 400u, 400u, 461u, 461u, 461u, 461u, 461u, 461u, 461u, 461u, 897u, 897u, 897u, 897u, 897u, 897u, 897u,
    897u, 110u, 220u, 220u, 46u, 34u, 34u, 34u, 34u, 34u, 34u, 34u, 34u, 34u, 34u, 34u, 34u, 769u, 1028u, 164u, 145u, 145u, 758u, 758u,
    758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u,
    758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u,
    758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u, 758u,
    758u, 758u, 758u, 758u, 758u, 758u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u,
    916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u,
    916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u,
    916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 916u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u,
    604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u,
    604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u,
    604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 604u, 755u, 755u,
    755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u,
    755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u,
    755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u, 755u,
    755u, 755u, 755u, 755u, 755u, 755u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u,
    601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u,
    601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u,
    601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 601u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u,
    375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u,
    375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u,
    375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 375u, 962u, 962u,
    962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u,
    962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u,
    962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u, 962u,
    962u, 962u, 962u, 962u, 962u, 962u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u,
    919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u,
    919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u,
    919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 919u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u,
    913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u,
    913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u,
    913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 913u, 418u, 418u,
    418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u,
    418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u,
    418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u, 418u,
    418u, 418u, 418u, 418u, 418u, 418u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u,
    26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u,
    26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u,
    26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 26u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u,
    852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u,
    852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u,
    852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 852u, 737u, 737u,
    737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u,
    737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u,
    737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u, 737u,
    737u, 737u, 737u, 737u, 737u, 737u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u,
    354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u,
    354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u,
    354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 354u, 757u, 757u, 757u, 757u, 757u, 757u, 915u, 915u, 915u, 915u,
    915u, 915u, 603u, 603u, 603u, 603u, 603u, 603u, 754u, 754u, 754u, 754u, 754u, 754u, 600u, 600u, 600u, 600u, 600u, 600u, 374u, 374u, 374u, 374u,
    374u, 374u, 918u, 918u, 918u, 918u, 918u, 918u, 912u, 912u, 912u, 912u, 912u, 912u, 417u, 417u, 417u, 417u, 417u, 417u, 25u, 25u, 25u, 25u,
    25u, 25u, 851u, 851u, 851u, 851u, 851u, 851u, 736u, 736u, 736u, 736u, 736u, 736u, 353u, 353u, 353u, 353u, 353u, 353u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u,
    127u, 127u, 127u, 127u, 127u, 127u, 127u, 127u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u,
    811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 811u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u,
    859u, 859u, 859u, 859u, 859u, 859u, 859u, 859u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u,
    605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 605u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u,
    419u, 419u, 419u, 419u, 419u, 419u, 419u, 419u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u,
    957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 957u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u,
    611u, 611u, 611u, 611u, 611u, 611u, 611u, 611u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u,
    619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 619u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u,
    27u, 27u, 27u, 27u, 27u, 27u, 27u, 27u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u,
    853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 853u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u,
    889u, 889u, 889u, 889u, 889u, 889u, 889u, 889u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u,
    376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 376u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u,
    355u, 355u, 355u, 355u, 355u, 355u, 355u, 355u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u,
    890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 890u, 559u, 559u, 559u, 559u, 54u, 54u, 54u, 54u,
    54u, 54u, 54u, 54u, 54u, 54u, 54u, 54u, 909u, 909u, 909u, 909u, 909u, 909u, 909u, 909u, 101u, 101u, 101u, 101u, 101u, 101u, 101u, 101u,
    161u, 402u, 450u, 450u, 450u, 450u, 450u, 450u, 450u, 450u, 450u, 450u, 450u, 450u, 508u, 508u, 508u, 508u, 508u, 508u, 508u, 508u, 508u, 508u,
    508u, 508u, 508u, 508u, 508u, 508u, 908u, 963u, 963u, 963u, 963u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u,
    62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 62u, 500u, 500u, 500u, 500u, 927u,
    927u, 927u, 927u, 229u, 229u, 229u, 229u, 388u, 388u, 388u, 388u, 1121u, 1121u, 1121u, 1121u, 677u, 677u, 677u, 677u, 1061u, 1061u, 1061u, 1061u, 1075u,
    1075u, 1075u, 1075u, 1106u, 1106u, 1106u, 1106u, 1091u, 1091u, 1091u, 1091u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u,
    157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 157u, 925u, 925u, 925u, 925u, 925u,
    925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u, 925u,
    925u, 925u, 925u, 993u, 993u, 993u, 993u, 1045u, 1045u, 1045u, 986u, 986u, 986u, 1036u, 1036u, 1036u, 985u, 985u, 985u, 1037u, 1034u, 1049u, 1040u, 624u,
    260u, 260u, 260u, 972u, 972u, 972u, 251u, 251u, 251u, 971u, 971u, 971u, 252u, 249u, 901u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u,
    1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1127u, 1128u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u,
    1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1023u, 1024u, 255u, 253u, 1038u,
    258u, 258u, 258u, 258u, 258u, 258u, 1043u, 1043u, 1043u, 1043u, 1043u, 1043u, 254u, 254u, 1039u, 1039u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u,
    247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u, 247u,
    1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u,
    1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 1032u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u,
    261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u,
    261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u, 261u,
    1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u,
    1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u,
    1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 1046u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u,
    248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u, 248u,
    1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u,
    1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 1033u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u,
    259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u,
    259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u,
    259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 259u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u,
    1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u,
    1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u,
    1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u, 1044u,
    245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u, 245u,
    1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u, 1030u,
    246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u,
    246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u,
    246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 246u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u,
    1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u,
    1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u,
    1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 1031u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u,
    257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 257u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u,
    1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u, 1042u,
    263u, 263u, 263u, 263u, 263u, 263u, 263u, 263u, 1048u, 1048u, 1048u, 1048u, 1048u, 1048u, 1048u, 1048u, 987u, 987u, 987u, 987u, 477u, 477u, 477u, 477u,
    477u, 477u, 477u, 477u, 477u, 477u, 477u, 477u, 999u, 999u, 999u, 999u, 1000u, 219u, 219u, 219u, 219u, 219u, 219u, 219u, 219u, 219u, 997u, 997u,
    997u, 997u, 997u, 997u, 997u, 997u, 997u, 997u, 997u, 997u, 997u, 997u, 997u, 997u, 59u, 59u, 59u, 59u, 59u, 59u, 59u, 59u, 59u, 59u,
    59u, 59u, 59u, 59u, 59u, 59u, 59u, 59u, 59u, 59u, 59u, 59u, 59u, 59u, 60u, 60u, 60u, 60u, 60u, 60u, 60u, 60u, 60u, 60u,
    60u, 60u, 60u, 60u, 60u, 60u, 60u, 60u, 60u, 60u, 60u, 60u, 60u, 60u, 455u, 456u, 627u, 23u, 264u, 882u, 882u, 882u, 882u, 882u,
    777u, 798u, 778u, 799u, 558u, 97u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u,
    99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u,
    99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u,
    99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 99u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u, 100u,
    100u, 100u, 98u, 98u, 98u, 98u, 98u, 98u, 739u, 743u, 238u, 192u, 740u, 740u, 740u, 740u, 740u, 740u, 741u, 741u, 741u, 741u, 741u, 741u,
    741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u,
    741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u,
    741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u, 741u,
    741u, 741u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u,
    742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 742u, 409u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u,
    747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u,
    747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u,
    747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 747u, 746u,
    746u, 746u, 746u, 746u, 746u, 745u, 745u, 744u, 744u, 744u, 744u, 744u, 744u, 744u, 744u, 744u, 744u, 744u, 744u, 744u, 744u, 744u, 744u, 744u,
    744u, 744u, 744u, 744u, 744u, 744u, 744u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u,
    748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 748u, 191u, 237u, 833u, 158u, 158u,
    158u, 158u, 158u, 158u, 158u, 158u, 158u, 158u, 158u, 158u, 158u, 158u, 158u, 158u, 1133u, 1133u, 1133u, 1133u, 1133u, 1133u, 1133u, 1133u, 1133u, 1133u,
    1133u, 1133u, 1133u, 1133u, 1133u, 1133u, 654u, 654u, 654u, 654u, 654u, 654u, 654u, 654u, 654u, 654u, 654u, 654u, 654u, 654u, 654u, 654u, 562u, 562u,
    562u, 562u, 562u, 562u, 562u, 562u, 562u, 562u, 562u, 562u, 562u, 562u, 562u, 562u, 513u, 513u, 513u, 513u, 513u, 513u, 513u, 513u, 513u, 513u,
    513u, 513u, 513u, 513u, 513u, 513u, 1152u, 1152u, 1152u, 1152u, 1152u, 1152u, 1152u, 1152u, 1152u, 1152u, 1152u, 1152u, 1152u, 1152u, 1152u, 1152u, 546u, 546u,
    546u, 546u, 546u, 546u, 546u, 546u, 546u, 546u, 546u, 546u, 546u, 546u, 546u, 546u, 713u, 713u, 713u, 713u, 713u, 713u, 713u, 713u, 713u, 713u,
    713u, 713u, 713u, 713u, 713u, 713u, 424u, 424u, 424u, 424u, 424u, 424u, 424u, 424u, 424u, 424u, 424u, 424u, 424u, 424u, 424u, 424u, 527u, 527u,
    527u, 527u, 527u, 527u, 527u, 527u, 527u, 527u, 527u, 527u, 527u, 527u, 527u, 527u, 274u, 274u, 274u, 274u, 274u, 274u, 274u, 274u, 274u, 274u,
    274u, 274u, 274u, 274u, 274u, 274u, 816u, 816u, 816u, 816u, 816u, 816u, 816u, 816u, 816u, 816u, 816u, 816u, 816u, 816u, 816u, 816u, 104u, 104u,
    104u, 104u, 104u, 104u, 104u, 104u, 104u, 104u, 104u, 104u, 104u, 104u, 104u, 104u, 131u, 131u, 131u, 131u, 131u, 131u, 131u, 131u, 131u, 131u,
    131u, 131u, 131u, 131u, 131u, 131u, 438u, 438u, 438u, 438u, 438u, 438u, 438u, 438u, 438u, 438u, 438u, 438u, 438u, 438u, 438u, 438u, 843u, 843u,
    843u, 843u, 843u, 843u, 843u, 843u, 843u, 843u, 843u, 843u, 843u, 843u, 843u, 843u, 85u, 85u, 85u, 85u, 85u, 85u, 85u, 85u, 85u, 85u,
    85u, 85u, 85u, 85u, 85u, 85u, 159u, 159u, 1134u, 1134u, 655u, 655u, 563u, 563u, 514u, 514u, 1153u, 1153u, 547u, 547u, 714u, 714u, 425u, 425u,
    528u, 528u, 275u, 275u, 817u, 817u, 105u, 105u, 132u, 132u, 439u, 439u, 844u, 844u, 86u, 86u, 21u, 150u, 22u, 22u, 22u, 22u, 22u, 22u,
    22u, 22u, 22u, 22u, 22u, 22u, 503u, 503u, 503u, 503u, 503u, 503u, 503u, 503u, 503u, 503u, 503u, 503u, 594u, 594u, 594u, 594u, 594u, 594u,
    594u, 594u, 594u, 594u, 594u, 594u, 906u, 906u, 906u, 906u, 906u, 906u, 906u, 906u, 906u, 906u, 906u, 906u, 1014u, 1019u, 1019u, 1019u, 1019u, 1019u,
    1019u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u,
    1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u,
    1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u,
    1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1020u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u,
    1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 1021u, 759u, 760u, 760u,
    760u, 760u, 760u, 760u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u,
    761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u,
    761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u,
    761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 761u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u, 762u,
    198u, 1018u, 1015u, 1015u, 1015u, 1015u, 1015u, 1015u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u,
    1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u,
    1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u,
    1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1016u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u, 1017u,
    1017u, 1017u, 1017u, 1017u, 199u, 155u, 1001u, 802u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u,
    893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u,
    893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u,
    893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u,
    893u, 893u, 893u, 893u, 893u, 893u, 893u, 893u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u,
    156u, 156u, 156u, 156u, 156u, 156u, 156u, 156u, 891u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u,
    895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u,
    895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u,
    895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u,
    895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u,
    895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 895u, 892u, 892u, 894u, 894u, 894u, 894u, 894u,
    894u, 894u, 894u, 222u, 380u, 1113u, 669u, 230u, 338u, 679u, 1123u, 390u, 265u, 668u, 1112u, 379u, 189u, 1082u, 1097u, 1066u, 1052u, 681u, 681u, 681u,
    681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u,
    681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u,
    681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u, 681u,
    681u, 681u, 681u, 681u, 681u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u,
    1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u,
    1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u,
    1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 1125u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u,
    392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u,
    392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u,
    392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 392u, 267u, 267u, 267u,
    267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u,
    267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u,
    267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u, 267u,
    267u, 267u, 267u, 267u, 267u, 680u, 680u, 680u, 680u, 680u, 680u, 1124u, 1124u, 1124u, 1124u, 1124u, 1124u, 391u, 391u, 391u, 391u, 391u, 391u, 266u,
    266u, 266u, 266u, 266u, 266u, 1054u, 1098u, 1067u, 1083u, 1093u, 1108u, 1077u, 1063u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u,
    1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u,
    1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u,
    1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1095u, 1110u, 1110u, 1110u,
    1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u,
    1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u,
    1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u, 1110u,
    1110u, 1110u, 1110u, 1110u, 1110u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u,
    1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u,
    1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u,
    1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1079u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u,
    1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u,
    1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u,
    1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1065u, 1094u, 1094u, 1094u,
    1094u, 1094u, 1094u, 1109u, 1109u, 1109u, 1109u, 1109u, 1109u, 1078u, 1078u, 1078u, 1078u, 1078u, 1078u, 1064u, 1064u, 1064u, 1064u, 1064u, 1064u, 226u, 226u, 226u,
    226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u,
    226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u,
    226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 226u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u,
    385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u,
    385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u, 385u,
    385u, 385u, 385u, 385u, 385u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u,
    674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u,
    674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 674u, 1118u, 1118u, 1118u,
    1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u,
    1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u,
    1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1118u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u,
    1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u,
    1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u, 1058u,
    1058u, 1058u, 1058u, 1058u, 1058u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u,
    1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u,
    1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1072u, 1088u, 1088u, 1088u,
    1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u,
    1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u,
    1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1088u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u,
    1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u,
    1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u, 1103u,
    1103u, 1103u, 1103u, 1103u, 1103u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u,
    232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u,
    232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 232u, 389u, 389u, 389u,
    389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u,
    389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u,
    389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 389u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u,
    678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u,
    678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u, 678u,
    678u, 678u, 678u, 678u, 678u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u,
    1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u,
    1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1122u, 1062u, 1062u, 1062u,
    1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u,
    1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u,
    1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1062u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u,
    1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u,
    1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u, 1076u,
    1076u, 1076u, 1076u, 1076u, 1076u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u,
    1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u,
    1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1092u, 1107u, 1107u, 1107u,
    1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u,
    1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u,
    1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 1107u, 228u, 228u, 387u, 387u, 1120u, 1120u, 676u, 676u, 1060u, 1060u, 1074u,
    1074u, 1105u, 1105u, 1090u, 1090u, 223u, 223u, 223u, 223u, 382u, 382u, 382u, 382u, 1115u, 1115u, 1115u, 1115u, 671u, 671u, 671u, 671u, 1055u, 1055u, 1055u,
    1055u, 1069u, 1069u, 1069u, 1069u, 1100u, 1100u, 1100u, 1100u, 1085u, 1085u, 1085u, 1085u, 225u, 225u, 225u, 225u, 225u, 225u, 225u, 225u, 225u, 225u, 225u,
    225u, 225u, 225u, 225u, 225u, 225u, 225u, 225u, 225u, 225u, 225u, 225u, 225u, 384u, 384u, 384u, 384u, 384u, 384u, 384u, 384u, 384u, 384u, 384u,
    384u, 384u, 384u, 384u, 384u, 384u, 384u, 384u, 384u, 384u, 384u, 384u, 384u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u,
    1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 1117u, 673u, 673u, 673u, 673u, 673u, 673u, 673u, 673u, 673u, 673u, 673u,
    673u, 673u, 673u, 673u, 673u, 673u, 673u, 673u, 673u, 673u, 673u, 673u, 673u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u,
    1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1057u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u,
    1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1071u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u,
    1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1102u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u,
    1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 1087u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u,
    227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 227u, 386u, 386u, 386u,
    386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u, 386u,
    386u, 386u, 386u, 386u, 386u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u,
    1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 1119u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u,
    675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 675u, 1059u, 1059u, 1059u,
    1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u, 1059u,
    1059u, 1059u, 1059u, 1059u, 1059u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u,
    1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1073u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u,
    1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1104u, 1089u, 1089u, 1089u,
    1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u, 1089u,
    1089u, 1089u, 1089u, 1089u, 1089u, 540u, 540u, 540u, 540u, 540u, 540u, 540u, 540u, 540u, 540u, 540u, 540u, 540u, 540u, 540u, 540u, 540u, 540u, 540u,
    540u, 540u, 540u, 540u, 540u, 393u, 393u, 393u, 393u, 393u, 393u, 393u, 393u, 393u, 393u, 393u, 393u, 393u, 393u, 393u, 393u, 393u, 393u, 393u,
    393u, 393u, 393u, 393u, 393u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u, 1126u,
    1126u, 1126u, 1126u, 1126u, 1126u, 682u, 682u, 682u, 682u, 682u, 682u, 682u, 682u, 682u, 682u, 682u, 682u, 682u, 682u, 682u, 682u, 682u, 682u, 682u,
    682u, 682u, 682u, 682u, 682u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u, 1081u,
    1081u, 1081u, 1081u, 1081u, 1081u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u, 1080u,
    1080u, 1080u, 1080u, 1080u, 1080u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u, 1111u,
    1111u, 1111u, 1111u, 1111u, 1111u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u, 1096u,
    1096u, 1096u, 1096u, 1096u, 1096u, 734u, 734u, 734u, 734u, 734u, 734u, 734u, 734u, 734u, 734u, 734u, 734u, 734u, 734u, 734u, 734u, 734u, 734u, 734u,
    734u, 364u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u,
    165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u, 165u,
    165u, 165u, 165u, 165u, 165u, 165u, 166u, 166u, 934u, 31u, 404u, 598u, 719u, 719u, 719u, 719u, 719u, 719u, 719u, 719u, 719u, 719u, 719u, 719u,
    719u, 719u, 719u, 719u, 1146u, 1146u, 1146u, 1146u, 1146u, 1146u, 1146u, 1146u, 1146u, 1146u, 1146u, 1146u, 1146u, 1146u, 1146u, 1146u, 507u, 507u, 507u, 507u,
    507u, 507u, 507u, 507u, 507u, 507u, 507u, 507u, 507u, 507u, 507u, 507u, 597u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u,
    63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 63u, 64u, 64u, 64u,
    64u, 64u, 64u, 64u, 64u, 907u, 907u, 907u, 907u, 907u, 907u, 907u, 907u, 907u, 907u, 907u, 907u, 907u, 907u, 907u, 907u, 451u, 451u, 883u,
    608u, 332u, 332u, 332u, 207u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u,
    209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u,
    209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u,
    209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 209u, 208u, 208u, 208u, 208u, 208u, 208u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u, 210u,
    210u, 210u, 210u, 210u, 210u, 210u, 210u, 749u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u,
    751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u,
    751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u,
    751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 751u, 750u, 750u, 750u, 750u, 750u, 750u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u,
    752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 752u, 348u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u,
    346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u,
    346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u,
    346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 346u, 345u, 345u, 345u, 345u, 345u,
    345u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u,
    347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 347u, 336u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u,
    334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u,
    334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u,
    334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 334u, 333u, 333u,
    333u, 333u, 333u, 333u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u,
    335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 335u, 190u, 235u, 236u, 466u, 466u, 466u, 910u, 840u,
    838u, 839u, 767u, 783u, 650u, 650u, 650u, 1026u, 1026u, 1026u, 706u, 706u, 706u, 406u, 873u, 331u, 331u, 331u, 331u, 331u, 331u, 331u, 331u, 331u,
    331u, 331u, 331u, 331u, 331u, 331u, 331u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u,
    240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u, 240u,
    240u, 240u, 240u, 240u, 240u, 240u, 240u, 1007u, 1007u, 1007u, 1007u, 1007u, 1007u, 1007u, 1007u, 1007u, 1007u, 1007u, 1007u, 1025u, 1025u, 1025u, 1025u, 1025u,
    1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u, 1025u,
    1025u, 1025u, 1025u, 453u, 453u, 686u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u,
    687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u,
    687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u,
    687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u,
    687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u,
    687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u,
    687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u, 687u,
    685u, 685u, 651u, 203u, 788u, 775u, 401u,
};

} // namespace

extern "C" {

uint32_t mc_reg_block_count(void) { return kBlockCount; }
uint32_t mc_reg_state_count(void) { return kStateCount; }

const char* mc_reg_block_name(uint32_t block_index) {
    return block_index < kBlockCount ? kNames[block_index] : "";
}

int32_t mc_reg_find_block(const char* name) {
    if (name == nullptr) {
        return -1;
    }
    uint32_t lo = 0;
    uint32_t hi = kBlockCount;
    while (lo < hi) {
        const uint32_t mid = lo + (hi - lo) / 2u;
        const int cmp = std::strcmp(kNames[mid], name);
        if (cmp < 0) {
            lo = mid + 1u;
        } else if (cmp > 0) {
            hi = mid;
        } else {
            return static_cast<int32_t>(mid);
        }
    }
    return -1;
}

uint32_t mc_reg_block_min_state(uint32_t block_index) {
    return block_index < kBlockCount ? kRanges[block_index].min_state : 0u;
}

uint32_t mc_reg_block_max_state(uint32_t block_index) {
    return block_index < kBlockCount ? kRanges[block_index].max_state : 0u;
}

uint32_t mc_reg_block_default_state(uint32_t block_index) {
    return block_index < kBlockCount ? kRanges[block_index].default_state : 0u;
}

uint32_t mc_reg_block_of_state(uint32_t state_id) {
    return state_id < kStateCount ? static_cast<uint32_t>(kStateToBlock[state_id])
                                    : kAirBlockIndex;
}

uint32_t mc_reg_flags(uint32_t block_index) {
    return block_index < kBlockCount ? kAttrs[block_index].flags : 0u;
}

uint32_t mc_reg_light_emit(uint32_t block_index) {
    return block_index < kBlockCount ? (kAttrs[block_index].light & 0xFFu) : 0u;
}

uint32_t mc_reg_filter_light(uint32_t block_index) {
    return block_index < kBlockCount ? ((kAttrs[block_index].light >> 8) & 0xFFu) : 0u;
}

const mc_reg_attrs* mc_reg_attrs_table(void) {
    return reinterpret_cast<const mc_reg_attrs*>(kAttrs);
}

int mc_reg_gen_attrs(uint32_t block_index, uint32_t* flags,
                     uint32_t* light, uint32_t* hardness_bits) {
    if (block_index >= kBlockCount || flags == nullptr || light == nullptr ||
        hardness_bits == nullptr) {
        return -1;
    }
    const Attrs& a = kAttrs[block_index];
    *flags = a.flags;
    *light = a.light;
    *hardness_bits = a.hardness_bits;
    return 0;
}

} // extern "C"


// ============================================================================
//  P3b: property descriptor tables (appended by gen_registry.py).
//  Properties are in blocks.json declaration order; the first declared
//  property is the most significant digit of the per-block state index:
//      idx = 0; for p in props: idx = idx * p.num_values + v(p)
//  bool value order is ["true", "false"] (true -> 0, false -> 1).
// ============================================================================
namespace {

// Distinct property names (sorted).
const char* const kPropNames[] = {
    "age", "attached", "attachment", "axis", "berries", "bites", "bloom", "bottom",
    "can_summon", "candles", "charges", "conditional", "copper_golem_pose", "cracked", "crafting", "creaking_heart_state",
    "delay", "disarmed", "distance", "down", "drag", "dusted", "east", "eggs",
    "enabled", "extended", "eye", "face", "facing", "flower_amount", "half", "hanging",
    "has_book", "has_bottle_0", "has_bottle_1", "has_bottle_2", "has_record", "hatch", "hinge", "honey_level",
    "hydration", "in_wall", "instrument", "inverted", "layers", "leaves", "level", "lit",
    "locked", "mode", "moisture", "natural", "north", "note", "occupied", "ominous",
    "open", "orientation", "part", "persistent", "pickles", "power", "powered", "rotation",
    "sculk_sensor_phase", "segment_amount", "shape", "short", "shrieking", "side_chain", "signal_fire", "slot_0_occupied",
    "slot_1_occupied", "slot_2_occupied", "slot_3_occupied", "slot_4_occupied", "slot_5_occupied", "snowy", "south", "stage",
    "thickness", "tilt", "tip", "trial_spawner_state", "triggered", "type", "unstable", "up",
    "vault_state", "vertical_direction", "waterlogged", "west",
};

// Distinct property value strings (sorted).
const char* const kPropValueNames[] = {
    "0", "1", "10", "11", "12", "13", "14", "15",
    "16", "17", "18", "19", "2", "20", "21", "22",
    "23", "24", "25", "3", "4", "5", "6", "7",
    "8", "9", "accept", "active", "ascending_east", "ascending_north", "ascending_south", "ascending_west",
    "awake", "banjo", "base", "basedrum", "bass", "bell", "bit", "bottom",
    "ceiling", "center", "chime", "compare", "cooldown", "corner", "cow_bell", "creeper",
    "custom_head", "data", "didgeridoo", "dormant", "double", "double_wall", "down", "down_east",
    "down_north", "down_south", "down_west", "dragon", "east", "east_up", "east_west", "ejecting",
    "ejecting_reward", "fail", "false", "floor", "flute", "foot", "frustum", "full",
    "guitar", "harp", "hat", "head", "inactive", "inner_left", "inner_right", "iron_xylophone",
    "large", "left", "load", "log", "low", "lower", "middle", "none",
    "normal", "north", "north_east", "north_south", "north_up", "north_west", "outer_left", "outer_right",
    "partial", "piglin", "pling", "right", "running", "save", "side", "single",
    "single_wall", "sitting", "skeleton", "small", "snare", "south", "south_east", "south_up",
    "south_west", "standing", "star", "start", "sticky", "straight", "subtract", "tall",
    "tip", "tip_merge", "top", "true", "unconnected", "unlocking", "unstable", "up",
    "up_east", "up_north", "up_south", "up_west", "upper", "uprooted", "waiting_for_players", "waiting_for_reward_ejection",
    "wall", "west", "west_up", "wither_skeleton", "x", "xylophone", "y", "z",
    "zombie",
};

// One record per (block, property).
struct GenProp { uint32_t name_idx; uint32_t num_values; uint32_t value_base; };
constexpr GenProp kGenProps[1984u] = {
    { 27u, 3u, 0u },
    { 28u, 4u, 3u },
    { 62u, 2u, 7u },
    { 28u, 4u, 9u },
    { 30u, 2u, 13u },
    { 38u, 2u, 15u },
    { 56u, 2u, 17u },
    { 62u, 2u, 19u },
    { 22u, 2u, 21u },
    { 52u, 2u, 23u },
    { 78u, 2u, 25u },
    { 90u, 2u, 27u },
    { 91u, 2u, 29u },
    { 28u, 4u, 31u },
    { 41u, 2u, 35u },
    { 56u, 2u, 37u },
    { 62u, 2u, 39u },
    { 1u, 2u, 41u },
    { 63u, 16u, 43u },
    { 90u, 2u, 59u },
    { 18u, 7u, 61u },
    { 59u, 2u, 68u },
    { 90u, 2u, 70u },
    { 3u, 3u, 72u },
    { 62u, 2u, 75u },
    { 79u, 2u, 77u },
    { 28u, 4u, 79u },
    { 62u, 2u, 83u },
    { 69u, 4u, 85u },
    { 90u, 2u, 89u },
    { 63u, 16u, 91u },
    { 90u, 2u, 107u },
    { 85u, 3u, 109u },
    { 90u, 2u, 112u },
    { 28u, 4u, 114u },
    { 30u, 2u, 118u },
    { 66u, 5u, 120u },
    { 90u, 2u, 125u },
    { 28u, 4u, 127u },
    { 30u, 2u, 131u },
    { 56u, 2u, 133u },
    { 62u, 2u, 135u },
    { 90u, 2u, 137u },
    { 28u, 4u, 139u },
    { 90u, 2u, 143u },
    { 28u, 4u, 145u },
    { 90u, 2u, 149u },
    { 3u, 3u, 151u },
    { 62u, 2u, 154u },
    { 66u, 6u, 156u },
    { 90u, 2u, 162u },
    { 28u, 6u, 164u },
    { 90u, 2u, 170u },
    { 85u, 3u, 172u },
    { 90u, 2u, 175u },
    { 28u, 4u, 177u },
    { 30u, 2u, 181u },
    { 66u, 5u, 183u },
    { 90u, 2u, 188u },
    { 22u, 3u, 190u },
    { 52u, 3u, 193u },
    { 78u, 3u, 196u },
    { 87u, 2u, 199u },
    { 90u, 2u, 201u },
    { 91u, 3u, 203u },
    { 28u, 4u, 206u },
    { 28u, 4u, 210u },
    { 28u, 4u, 214u },
    { 18u, 7u, 218u },
    { 59u, 2u, 225u },
    { 90u, 2u, 227u },
    { 0u, 2u, 229u },
    { 45u, 3u, 231u },
    { 79u, 2u, 234u },
    { 3u, 3u, 236u },
    { 27u, 3u, 239u },
    { 28u, 4u, 242u },
    { 62u, 2u, 246u },
    { 28u, 4u, 248u },
    { 30u, 2u, 252u },
    { 38u, 2u, 254u },
    { 56u, 2u, 256u },
    { 62u, 2u, 258u },
    { 22u, 2u, 260u },
    { 52u, 2u, 262u },
    { 78u, 2u, 264u },
    { 90u, 2u, 266u },
    { 91u, 2u, 268u },
    { 28u, 4u, 270u },
    { 41u, 2u, 274u },
    { 56u, 2u, 276u },
    { 62u, 2u, 278u },
    { 1u, 2u, 280u },
    { 63u, 16u, 282u },
    { 90u, 2u, 298u },
    { 85u, 3u, 300u },
    { 90u, 2u, 303u },
    { 28u, 4u, 305u },
    { 30u, 2u, 309u },
    { 66u, 5u, 311u },
    { 90u, 2u, 316u },
    { 62u, 2u, 318u },
    { 28u, 4u, 320u },
    { 62u, 2u, 324u },
    { 69u, 4u, 326u },
    { 90u, 2u, 330u },
    { 63u, 16u, 332u },
    { 90u, 2u, 348u },
    { 85u, 3u, 350u },
    { 90u, 2u, 353u },
    { 28u, 4u, 355u },
    { 30u, 2u, 359u },
    { 66u, 5u, 361u },
    { 90u, 2u, 366u },
    { 28u, 4u, 368u },
    { 30u, 2u, 372u },
    { 56u, 2u, 374u },
    { 62u, 2u, 376u },
    { 90u, 2u, 378u },
    { 28u, 4u, 380u },
    { 90u, 2u, 384u },
    { 28u, 4u, 386u },
    { 90u, 2u, 390u },
    { 28u, 6u, 392u },
    { 56u, 2u, 398u },
    { 90u, 2u, 400u },
    { 3u, 3u, 402u },
    { 28u, 4u, 405u },
    { 39u, 6u, 409u },
    { 28u, 4u, 415u },
    { 39u, 6u, 419u },
    { 0u, 4u, 425u },
    { 2u, 4u, 429u },
    { 28u, 4u, 433u },
    { 62u, 2u, 437u },
    { 28u, 4u, 439u },
    { 81u, 4u, 443u },
    { 90u, 2u, 447u },
    { 28u, 4u, 449u },
    { 90u, 2u, 453u },
    { 27u, 3u, 455u },
    { 28u, 4u, 458u },
    { 62u, 2u, 462u },
    { 28u, 4u, 464u },
    { 30u, 2u, 468u },
    { 38u, 2u, 470u },
    { 56u, 2u, 472u },
    { 62u, 2u, 474u },
    { 22u, 2u, 476u },
    { 52u, 2u, 478u },
    { 78u, 2u, 480u },
    { 90u, 2u, 482u },
    { 91u, 2u, 484u },
    { 28u, 4u, 486u },
    { 41u, 2u, 490u },
    { 56u, 2u, 492u },
    { 62u, 2u, 494u },
    { 1u, 2u, 496u },
    { 63u, 16u, 498u },
    { 90u, 2u, 514u },
    { 18u, 7u, 516u },
    { 59u, 2u, 523u },
    { 90u, 2u, 525u },
    { 3u, 3u, 527u },
    { 62u, 2u, 530u },
    { 79u, 2u, 532u },
    { 28u, 4u, 534u },
    { 62u, 2u, 538u },
    { 69u, 4u, 540u },
    { 90u, 2u, 544u },
    { 63u, 16u, 546u },
    { 90u, 2u, 562u },
    { 85u, 3u, 564u },
    { 90u, 2u, 567u },
    { 28u, 4u, 569u },
    { 30u, 2u, 573u },
    { 66u, 5u, 575u },
    { 90u, 2u, 580u },
    { 28u, 4u, 582u },
    { 30u, 2u, 586u },
    { 56u, 2u, 588u },
    { 62u, 2u, 590u },
    { 90u, 2u, 592u },
    { 28u, 4u, 594u },
    { 90u, 2u, 598u },
    { 28u, 4u, 600u },
    { 90u, 2u, 604u },
    { 3u, 3u, 606u },
    { 63u, 16u, 609u },
    { 28u, 4u, 625u },
    { 54u, 2u, 629u },
    { 58u, 2u, 631u },
    { 9u, 4u, 633u },
    { 47u, 2u, 637u },
    { 90u, 2u, 639u },
    { 47u, 2u, 641u },
    { 28u, 4u, 643u },
    { 28u, 6u, 647u },
    { 22u, 2u, 653u },
    { 52u, 2u, 655u },
    { 78u, 2u, 657u },
    { 90u, 2u, 659u },
    { 91u, 2u, 661u },
    { 28u, 4u, 663u },
    { 85u, 3u, 667u },
    { 90u, 2u, 670u },
    { 28u, 4u, 672u },
    { 30u, 2u, 676u },
    { 66u, 5u, 678u },
    { 90u, 2u, 683u },
    { 22u, 3u, 685u },
    { 52u, 3u, 688u },
    { 78u, 3u, 691u },
    { 87u, 2u, 694u },
    { 90u, 2u, 696u },
    { 91u, 3u, 698u },
    { 28u, 4u, 701u },
    { 47u, 2u, 705u },
    { 63u, 16u, 707u },
    { 28u, 4u, 723u },
    { 54u, 2u, 727u },
    { 58u, 2u, 729u },
    { 9u, 4u, 731u },
    { 47u, 2u, 735u },
    { 90u, 2u, 737u },
    { 47u, 2u, 739u },
    { 28u, 4u, 741u },
    { 28u, 6u, 745u },
    { 22u, 2u, 751u },
    { 52u, 2u, 753u },
    { 78u, 2u, 755u },
    { 90u, 2u, 757u },
    { 91u, 2u, 759u },
    { 28u, 4u, 761u },
    { 3u, 3u, 765u },
    { 90u, 2u, 768u },
    { 90u, 2u, 770u },
    { 28u, 4u, 772u },
    { 90u, 2u, 776u },
    { 33u, 2u, 778u },
    { 34u, 2u, 780u },
    { 35u, 2u, 782u },
    { 85u, 3u, 784u },
    { 90u, 2u, 787u },
    { 28u, 4u, 789u },
    { 30u, 2u, 793u },
    { 66u, 5u, 795u },
    { 90u, 2u, 800u },
    { 22u, 3u, 802u },
    { 52u, 3u, 805u },
    { 78u, 3u, 808u },
    { 87u, 2u, 811u },
    { 90u, 2u, 813u },
    { 91u, 3u, 815u },
    { 63u, 16u, 818u },
    { 28u, 4u, 834u },
    { 54u, 2u, 838u },
    { 58u, 2u, 840u },
    { 9u, 4u, 842u },
    { 47u, 2u, 846u },
    { 90u, 2u, 848u },
    { 47u, 2u, 850u },
    { 28u, 4u, 852u },
    { 19u, 2u, 856u },
    { 22u, 2u, 858u },
    { 52u, 2u, 860u },
    { 78u, 2u, 862u },
    { 87u, 2u, 864u },
    { 91u, 2u, 866u },
    { 28u, 6u, 868u },
    { 22u, 2u, 874u },
    { 52u, 2u, 876u },
    { 78u, 2u, 878u },
    { 90u, 2u, 880u },
    { 91u, 2u, 882u },
    { 28u, 4u, 884u },
    { 20u, 2u, 888u },
    { 90u, 2u, 890u },
    { 90u, 2u, 892u },
    { 28u, 4u, 894u },
    { 90u, 2u, 898u },
    { 0u, 16u, 900u },
    { 5u, 7u, 916u },
    { 28u, 4u, 923u },
    { 61u, 16u, 927u },
    { 64u, 3u, 943u },
    { 90u, 2u, 946u },
    { 28u, 4u, 948u },
    { 47u, 2u, 952u },
    { 70u, 2u, 954u },
    { 90u, 2u, 956u },
    { 9u, 4u, 958u },
    { 47u, 2u, 962u },
    { 90u, 2u, 964u },
    { 47u, 2u, 966u },
    { 0u, 8u, 968u },
    { 28u, 4u, 976u },
    { 0u, 26u, 980u },
    { 4u, 2u, 1006u },
    { 4u, 2u, 1008u },
    { 11u, 2u, 1010u },
    { 28u, 6u, 1012u },
    { 27u, 3u, 1018u },
    { 28u, 4u, 1021u },
    { 62u, 2u, 1025u },
    { 28u, 4u, 1027u },
    { 30u, 2u, 1031u },
    { 38u, 2u, 1033u },
    { 56u, 2u, 1035u },
    { 62u, 2u, 1037u },
    { 22u, 2u, 1039u },
    { 52u, 2u, 1041u },
    { 78u, 2u, 1043u },
    { 90u, 2u, 1045u },
    { 91u, 2u, 1047u },
    { 28u, 4u, 1049u },
    { 41u, 2u, 1053u },
    { 56u, 2u, 1055u },
    { 62u, 2u, 1057u },
    { 1u, 2u, 1059u },
    { 63u, 16u, 1061u },
    { 90u, 2u, 1077u },
    { 18u, 7u, 1079u },
    { 59u, 2u, 1086u },
    { 90u, 2u, 1088u },
    { 3u, 3u, 1090u },
    { 62u, 2u, 1093u },
    { 79u, 2u, 1095u },
    { 28u, 4u, 1097u },
    { 62u, 2u, 1101u },
    { 69u, 4u, 1103u },
    { 90u, 2u, 1107u },
    { 63u, 16u, 1109u },
    { 90u, 2u, 1125u },
    { 85u, 3u, 1127u },
    { 90u, 2u, 1130u },
    { 28u, 4u, 1132u },
    { 30u, 2u, 1136u },
    { 66u, 5u, 1138u },
    { 90u, 2u, 1143u },
    { 28u, 4u, 1145u },
    { 30u, 2u, 1149u },
    { 56u, 2u, 1151u },
    { 62u, 2u, 1153u },
    { 90u, 2u, 1155u },
    { 28u, 4u, 1157u },
    { 90u, 2u, 1161u },
    { 28u, 4u, 1163u },
    { 90u, 2u, 1167u },
    { 3u, 3u, 1169u },
    { 28u, 4u, 1172u },
    { 85u, 3u, 1176u },
    { 90u, 2u, 1179u },
    { 28u, 4u, 1181u },
    { 28u, 4u, 1185u },
    { 71u, 2u, 1189u },
    { 72u, 2u, 1191u },
    { 73u, 2u, 1193u },
    { 74u, 2u, 1195u },
    { 75u, 2u, 1197u },
    { 76u, 2u, 1199u },
    { 0u, 6u, 1201u },
    { 19u, 2u, 1207u },
    { 22u, 2u, 1209u },
    { 52u, 2u, 1211u },
    { 78u, 2u, 1213u },
    { 87u, 2u, 1215u },
    { 91u, 2u, 1217u },
    { 85u, 3u, 1219u },
    { 90u, 2u, 1222u },
    { 28u, 4u, 1224u },
    { 30u, 2u, 1228u },
    { 66u, 5u, 1230u },
    { 90u, 2u, 1235u },
    { 22u, 3u, 1237u },
    { 52u, 3u, 1240u },
    { 78u, 3u, 1243u },
    { 87u, 2u, 1246u },
    { 90u, 2u, 1248u },
    { 91u, 3u, 1250u },
    { 85u, 3u, 1253u },
    { 90u, 2u, 1256u },
    { 28u, 4u, 1258u },
    { 30u, 2u, 1262u },
    { 66u, 5u, 1264u },
    { 90u, 2u, 1269u },
    { 22u, 3u, 1271u },
    { 52u, 3u, 1274u },
    { 78u, 3u, 1277u },
    { 87u, 2u, 1280u },
    { 90u, 2u, 1282u },
    { 91u, 3u, 1284u },
    { 0u, 3u, 1287u },
    { 28u, 4u, 1290u },
    { 11u, 2u, 1294u },
    { 28u, 6u, 1296u },
    { 28u, 4u, 1302u },
    { 49u, 2u, 1306u },
    { 62u, 2u, 1308u },
    { 46u, 9u, 1310u },
    { 90u, 2u, 1319u },
    { 22u, 2u, 1321u },
    { 52u, 2u, 1323u },
    { 78u, 2u, 1325u },
    { 90u, 2u, 1327u },
    { 91u, 2u, 1329u },
    { 47u, 2u, 1331u },
    { 62u, 2u, 1333u },
    { 3u, 3u, 1335u },
    { 90u, 2u, 1338u },
    { 28u, 4u, 1340u },
    { 85u, 3u, 1344u },
    { 90u, 2u, 1347u },
    { 28u, 4u, 1349u },
    { 30u, 2u, 1353u },
    { 38u, 2u, 1355u },
    { 56u, 2u, 1357u },
    { 62u, 2u, 1359u },
    { 12u, 4u, 1361u },
    { 28u, 4u, 1365u },
    { 90u, 2u, 1369u },
    { 90u, 2u, 1371u },
    { 31u, 2u, 1373u },
    { 90u, 2u, 1375u },
    { 28u, 4u, 1377u },
    { 30u, 2u, 1381u },
    { 56u, 2u, 1383u },
    { 62u, 2u, 1385u },
    { 90u, 2u, 1387u },
    { 28u, 4u, 1389u },
    { 14u, 2u, 1393u },
    { 57u, 12u, 1395u },
    { 84u, 2u, 1407u },
    { 3u, 3u, 1409u },
    { 15u, 3u, 1412u },
    { 51u, 2u, 1415u },
    { 62u, 2u, 1417u },
    { 63u, 16u, 1419u },
    { 28u, 4u, 1435u },
    { 62u, 2u, 1439u },
    { 27u, 3u, 1441u },
    { 28u, 4u, 1444u },
    { 62u, 2u, 1448u },
    { 28u, 4u, 1450u },
    { 30u, 2u, 1454u },
    { 38u, 2u, 1456u },
    { 56u, 2u, 1458u },
    { 62u, 2u, 1460u },
    { 22u, 2u, 1462u },
    { 52u, 2u, 1464u },
    { 78u, 2u, 1466u },
    { 90u, 2u, 1468u },
    { 91u, 2u, 1470u },
    { 28u, 4u, 1472u },
    { 41u, 2u, 1476u },
    { 56u, 2u, 1478u },
    { 62u, 2u, 1480u },
    { 1u, 2u, 1482u },
    { 63u, 16u, 1484u },
    { 90u, 2u, 1500u },
    { 3u, 3u, 1502u },
    { 62u, 2u, 1505u },
    { 28u, 4u, 1507u },
    { 62u, 2u, 1511u },
    { 69u, 4u, 1513u },
    { 90u, 2u, 1517u },
    { 63u, 16u, 1519u },
    { 90u, 2u, 1535u },
    { 85u, 3u, 1537u },
    { 90u, 2u, 1540u },
    { 28u, 4u, 1542u },
    { 30u, 2u, 1546u },
    { 66u, 5u, 1548u },
    { 90u, 2u, 1553u },
    { 3u, 3u, 1555u },
    { 28u, 4u, 1558u },
    { 30u, 2u, 1562u },
    { 56u, 2u, 1564u },
    { 62u, 2u, 1566u },
    { 90u, 2u, 1568u },
    { 28u, 4u, 1570u },
    { 90u, 2u, 1574u },
    { 28u, 4u, 1576u },
    { 90u, 2u, 1580u },
    { 85u, 3u, 1582u },
    { 90u, 2u, 1585u },
    { 28u, 4u, 1587u },
    { 30u, 2u, 1591u },
    { 66u, 5u, 1593u },
    { 90u, 2u, 1598u },
    { 85u, 3u, 1600u },
    { 90u, 2u, 1603u },
    { 85u, 3u, 1605u },
    { 90u, 2u, 1608u },
    { 63u, 16u, 1610u },
    { 28u, 4u, 1626u },
    { 54u, 2u, 1630u },
    { 58u, 2u, 1632u },
    { 9u, 4u, 1634u },
    { 47u, 2u, 1638u },
    { 90u, 2u, 1640u },
    { 47u, 2u, 1642u },
    { 28u, 4u, 1644u },
    { 28u, 6u, 1648u },
    { 22u, 2u, 1654u },
    { 52u, 2u, 1656u },
    { 78u, 2u, 1658u },
    { 90u, 2u, 1660u },
    { 91u, 2u, 1662u },
    { 28u, 4u, 1664u },
    { 28u, 4u, 1668u },
    { 27u, 3u, 1672u },
    { 28u, 4u, 1675u },
    { 62u, 2u, 1679u },
    { 28u, 4u, 1681u },
    { 30u, 2u, 1685u },
    { 38u, 2u, 1687u },
    { 56u, 2u, 1689u },
    { 62u, 2u, 1691u },
    { 22u, 2u, 1693u },
    { 52u, 2u, 1695u },
    { 78u, 2u, 1697u },
    { 90u, 2u, 1699u },
    { 91u, 2u, 1701u },
    { 28u, 4u, 1703u },
    { 41u, 2u, 1707u },
    { 56u, 2u, 1709u },
    { 62u, 2u, 1711u },
    { 1u, 2u, 1713u },
    { 63u, 16u, 1715u },
    { 90u, 2u, 1731u },
    { 18u, 7u, 1733u },
    { 59u, 2u, 1740u },
    { 90u, 2u, 1742u },
    { 3u, 3u, 1744u },
    { 62u, 2u, 1747u },
    { 79u, 2u, 1749u },
    { 28u, 4u, 1751u },
    { 62u, 2u, 1755u },
    { 69u, 4u, 1757u },
    { 90u, 2u, 1761u },
    { 63u, 16u, 1763u },
    { 90u, 2u, 1779u },
    { 85u, 3u, 1781u },
    { 90u, 2u, 1784u },
    { 28u, 4u, 1786u },
    { 30u, 2u, 1790u },
    { 66u, 5u, 1792u },
    { 90u, 2u, 1797u },
    { 28u, 4u, 1799u },
    { 30u, 2u, 1803u },
    { 56u, 2u, 1805u },
    { 62u, 2u, 1807u },
    { 90u, 2u, 1809u },
    { 28u, 4u, 1811u },
    { 90u, 2u, 1815u },
    { 28u, 4u, 1817u },
    { 90u, 2u, 1821u },
    { 3u, 3u, 1823u },
    { 85u, 3u, 1826u },
    { 90u, 2u, 1829u },
    { 28u, 4u, 1831u },
    { 30u, 2u, 1835u },
    { 66u, 5u, 1837u },
    { 90u, 2u, 1842u },
    { 43u, 2u, 1844u },
    { 61u, 16u, 1846u },
    { 90u, 2u, 1862u },
    { 90u, 2u, 1864u },
    { 28u, 4u, 1866u },
    { 90u, 2u, 1870u },
    { 90u, 2u, 1872u },
    { 90u, 2u, 1874u },
    { 28u, 4u, 1876u },
    { 90u, 2u, 1880u },
    { 90u, 2u, 1882u },
    { 90u, 2u, 1884u },
    { 28u, 4u, 1886u },
    { 90u, 2u, 1890u },
    { 90u, 2u, 1892u },
    { 90u, 2u, 1894u },
    { 28u, 4u, 1896u },
    { 90u, 2u, 1900u },
    { 90u, 2u, 1902u },
    { 90u, 2u, 1904u },
    { 28u, 4u, 1906u },
    { 90u, 2u, 1910u },
    { 13u, 2u, 1912u },
    { 28u, 4u, 1914u },
    { 90u, 2u, 1918u },
    { 3u, 3u, 1920u },
    { 85u, 3u, 1923u },
    { 90u, 2u, 1926u },
    { 28u, 4u, 1928u },
    { 30u, 2u, 1932u },
    { 66u, 5u, 1934u },
    { 90u, 2u, 1939u },
    { 22u, 3u, 1941u },
    { 52u, 3u, 1944u },
    { 78u, 3u, 1947u },
    { 87u, 2u, 1950u },
    { 90u, 2u, 1952u },
    { 91u, 3u, 1954u },
    { 47u, 2u, 1957u },
    { 85u, 3u, 1959u },
    { 90u, 2u, 1962u },
    { 28u, 4u, 1964u },
    { 30u, 2u, 1968u },
    { 66u, 5u, 1970u },
    { 90u, 2u, 1975u },
    { 22u, 3u, 1977u },
    { 52u, 3u, 1980u },
    { 78u, 3u, 1983u },
    { 87u, 2u, 1986u },
    { 90u, 2u, 1988u },
    { 91u, 3u, 1990u },
    { 62u, 2u, 1993u },
    { 66u, 6u, 1995u },
    { 90u, 2u, 2001u },
    { 85u, 3u, 2003u },
    { 90u, 2u, 2006u },
    { 28u, 4u, 2008u },
    { 30u, 2u, 2012u },
    { 66u, 5u, 2014u },
    { 90u, 2u, 2019u },
    { 22u, 3u, 2021u },
    { 52u, 3u, 2024u },
    { 78u, 3u, 2027u },
    { 87u, 2u, 2030u },
    { 90u, 2u, 2032u },
    { 91u, 3u, 2034u },
    { 28u, 6u, 2037u },
    { 84u, 2u, 2043u },
    { 62u, 2u, 2045u },
    { 63u, 16u, 2047u },
    { 28u, 4u, 2063u },
    { 62u, 2u, 2067u },
    { 28u, 4u, 2069u },
    { 40u, 4u, 2073u },
    { 90u, 2u, 2077u },
    { 28u, 6u, 2079u },
    { 84u, 2u, 2085u },
    { 26u, 2u, 2087u },
    { 28u, 4u, 2089u },
    { 28u, 6u, 2093u },
    { 85u, 3u, 2099u },
    { 90u, 2u, 2102u },
    { 28u, 4u, 2104u },
    { 30u, 2u, 2108u },
    { 66u, 5u, 2110u },
    { 90u, 2u, 2115u },
    { 22u, 3u, 2117u },
    { 52u, 3u, 2120u },
    { 78u, 3u, 2123u },
    { 87u, 2u, 2126u },
    { 90u, 2u, 2128u },
    { 91u, 3u, 2130u },
    { 28u, 4u, 2133u },
    { 90u, 2u, 2137u },
    { 22u, 2u, 2139u },
    { 52u, 2u, 2141u },
    { 78u, 2u, 2143u },
    { 90u, 2u, 2145u },
    { 91u, 2u, 2147u },
    { 47u, 2u, 2149u },
    { 62u, 2u, 2151u },
    { 3u, 3u, 2153u },
    { 90u, 2u, 2156u },
    { 28u, 4u, 2158u },
    { 85u, 3u, 2162u },
    { 90u, 2u, 2165u },
    { 28u, 4u, 2167u },
    { 30u, 2u, 2171u },
    { 38u, 2u, 2173u },
    { 56u, 2u, 2175u },
    { 62u, 2u, 2177u },
    { 12u, 4u, 2179u },
    { 28u, 4u, 2183u },
    { 90u, 2u, 2187u },
    { 90u, 2u, 2189u },
    { 31u, 2u, 2191u },
    { 90u, 2u, 2193u },
    { 28u, 4u, 2195u },
    { 30u, 2u, 2199u },
    { 56u, 2u, 2201u },
    { 62u, 2u, 2203u },
    { 90u, 2u, 2205u },
    { 85u, 3u, 2207u },
    { 90u, 2u, 2210u },
    { 28u, 4u, 2212u },
    { 30u, 2u, 2216u },
    { 66u, 5u, 2218u },
    { 90u, 2u, 2223u },
    { 28u, 6u, 2225u },
    { 62u, 2u, 2231u },
    { 90u, 2u, 2233u },
    { 50u, 8u, 2235u },
    { 0u, 16u, 2243u },
    { 22u, 2u, 2259u },
    { 52u, 2u, 2261u },
    { 78u, 2u, 2263u },
    { 87u, 2u, 2265u },
    { 91u, 2u, 2267u },
    { 90u, 2u, 2269u },
    { 90u, 2u, 2271u },
    { 28u, 4u, 2273u },
    { 90u, 2u, 2277u },
    { 18u, 7u, 2279u },
    { 59u, 2u, 2286u },
    { 90u, 2u, 2288u },
    { 0u, 4u, 2290u },
    { 28u, 4u, 2294u },
    { 47u, 2u, 2298u },
    { 22u, 2u, 2300u },
    { 52u, 2u, 2302u },
    { 78u, 2u, 2304u },
    { 90u, 2u, 2306u },
    { 91u, 2u, 2308u },
    { 19u, 2u, 2310u },
    { 22u, 2u, 2312u },
    { 52u, 2u, 2314u },
    { 78u, 2u, 2316u },
    { 87u, 2u, 2318u },
    { 90u, 2u, 2320u },
    { 91u, 2u, 2322u },
    { 85u, 3u, 2324u },
    { 90u, 2u, 2327u },
    { 28u, 4u, 2329u },
    { 30u, 2u, 2333u },
    { 66u, 5u, 2335u },
    { 90u, 2u, 2340u },
    { 22u, 3u, 2342u },
    { 52u, 3u, 2345u },
    { 78u, 3u, 2348u },
    { 87u, 2u, 2351u },
    { 90u, 2u, 2353u },
    { 91u, 3u, 2355u },
    { 77u, 2u, 2358u },
    { 63u, 16u, 2360u },
    { 28u, 4u, 2376u },
    { 54u, 2u, 2380u },
    { 58u, 2u, 2382u },
    { 9u, 4u, 2384u },
    { 47u, 2u, 2388u },
    { 90u, 2u, 2390u },
    { 47u, 2u, 2392u },
    { 28u, 4u, 2394u },
    { 28u, 6u, 2398u },
    { 22u, 2u, 2404u },
    { 52u, 2u, 2406u },
    { 78u, 2u, 2408u },
    { 90u, 2u, 2410u },
    { 91u, 2u, 2412u },
    { 28u, 4u, 2414u },
    { 63u, 16u, 2418u },
    { 28u, 4u, 2434u },
    { 54u, 2u, 2438u },
    { 58u, 2u, 2440u },
    { 9u, 4u, 2442u },
    { 47u, 2u, 2446u },
    { 90u, 2u, 2448u },
    { 47u, 2u, 2450u },
    { 28u, 4u, 2452u },
    { 28u, 6u, 2456u },
    { 22u, 2u, 2462u },
    { 52u, 2u, 2464u },
    { 78u, 2u, 2466u },
    { 90u, 2u, 2468u },
    { 91u, 2u, 2470u },
    { 28u, 4u, 2472u },
    { 27u, 3u, 2476u },
    { 28u, 4u, 2479u },
    { 90u, 2u, 2483u },
    { 3u, 3u, 2485u },
    { 90u, 2u, 2488u },
    { 61u, 16u, 2490u },
    { 24u, 2u, 2506u },
    { 28u, 5u, 2508u },
    { 90u, 2u, 2513u },
    { 90u, 2u, 2515u },
    { 28u, 4u, 2517u },
    { 90u, 2u, 2521u },
    { 3u, 3u, 2523u },
    { 22u, 2u, 2526u },
    { 52u, 2u, 2528u },
    { 78u, 2u, 2530u },
    { 90u, 2u, 2532u },
    { 91u, 2u, 2534u },
    { 3u, 3u, 2536u },
    { 90u, 2u, 2539u },
    { 28u, 4u, 2541u },
    { 30u, 2u, 2545u },
    { 38u, 2u, 2547u },
    { 56u, 2u, 2549u },
    { 62u, 2u, 2551u },
    { 28u, 4u, 2553u },
    { 30u, 2u, 2557u },
    { 56u, 2u, 2559u },
    { 62u, 2u, 2561u },
    { 90u, 2u, 2563u },
    { 28u, 4u, 2565u },
    { 57u, 12u, 2569u },
    { 36u, 2u, 2581u },
    { 27u, 3u, 2583u },
    { 28u, 4u, 2586u },
    { 62u, 2u, 2590u },
    { 28u, 4u, 2592u },
    { 30u, 2u, 2596u },
    { 38u, 2u, 2598u },
    { 56u, 2u, 2600u },
    { 62u, 2u, 2602u },
    { 22u, 2u, 2604u },
    { 52u, 2u, 2606u },
    { 78u, 2u, 2608u },
    { 90u, 2u, 2610u },
    { 91u, 2u, 2612u },
    { 28u, 4u, 2614u },
    { 41u, 2u, 2618u },
    { 56u, 2u, 2620u },
    { 62u, 2u, 2622u },
    { 1u, 2u, 2624u },
    { 63u, 16u, 2626u },
    { 90u, 2u, 2642u },
    { 18u, 7u, 2644u },
    { 59u, 2u, 2651u },
    { 90u, 2u, 2653u },
    { 3u, 3u, 2655u },
    { 62u, 2u, 2658u },
    { 79u, 2u, 2660u },
    { 28u, 4u, 2662u },
    { 62u, 2u, 2666u },
    { 69u, 4u, 2668u },
    { 90u, 2u, 2672u },
    { 63u, 16u, 2674u },
    { 90u, 2u, 2690u },
    { 85u, 3u, 2692u },
    { 90u, 2u, 2695u },
    { 28u, 4u, 2697u },
    { 30u, 2u, 2701u },
    { 66u, 5u, 2703u },
    { 90u, 2u, 2708u },
    { 28u, 4u, 2710u },
    { 30u, 2u, 2714u },
    { 56u, 2u, 2716u },
    { 62u, 2u, 2718u },
    { 90u, 2u, 2720u },
    { 28u, 4u, 2722u },
    { 90u, 2u, 2726u },
    { 28u, 4u, 2728u },
    { 90u, 2u, 2732u },
    { 3u, 3u, 2734u },
    { 0u, 26u, 2737u },
    { 28u, 4u, 2763u },
    { 90u, 2u, 2767u },
    { 31u, 2u, 2769u },
    { 90u, 2u, 2771u },
    { 28u, 6u, 2773u },
    { 90u, 2u, 2779u },
    { 30u, 2u, 2781u },
    { 46u, 16u, 2783u },
    { 28u, 4u, 2799u },
    { 65u, 4u, 2803u },
    { 28u, 4u, 2807u },
    { 32u, 2u, 2811u },
    { 62u, 2u, 2813u },
    { 27u, 3u, 2815u },
    { 28u, 4u, 2818u },
    { 62u, 2u, 2822u },
    { 46u, 16u, 2824u },
    { 90u, 2u, 2840u },
    { 63u, 16u, 2842u },
    { 28u, 4u, 2858u },
    { 54u, 2u, 2862u },
    { 58u, 2u, 2864u },
    { 9u, 4u, 2866u },
    { 47u, 2u, 2870u },
    { 90u, 2u, 2872u },
    { 47u, 2u, 2874u },
    { 28u, 4u, 2876u },
    { 28u, 6u, 2880u },
    { 22u, 2u, 2886u },
    { 52u, 2u, 2888u },
    { 78u, 2u, 2890u },
    { 90u, 2u, 2892u },
    { 91u, 2u, 2894u },
    { 28u, 4u, 2896u },
    { 63u, 16u, 2900u },
    { 28u, 4u, 2916u },
    { 54u, 2u, 2920u },
    { 58u, 2u, 2922u },
    { 9u, 4u, 2924u },
    { 47u, 2u, 2928u },
    { 90u, 2u, 2930u },
    { 47u, 2u, 2932u },
    { 28u, 4u, 2934u },
    { 28u, 6u, 2938u },
    { 22u, 2u, 2944u },
    { 52u, 2u, 2946u },
    { 78u, 2u, 2948u },
    { 90u, 2u, 2950u },
    { 91u, 2u, 2952u },
    { 28u, 4u, 2954u },
    { 61u, 16u, 2958u },
    { 28u, 6u, 2974u },
    { 62u, 2u, 2980u },
    { 90u, 2u, 2982u },
    { 30u, 2u, 2984u },
    { 63u, 16u, 2986u },
    { 28u, 4u, 3002u },
    { 54u, 2u, 3006u },
    { 58u, 2u, 3008u },
    { 9u, 4u, 3010u },
    { 47u, 2u, 3014u },
    { 90u, 2u, 3016u },
    { 47u, 2u, 3018u },
    { 28u, 4u, 3020u },
    { 28u, 6u, 3024u },
    { 22u, 2u, 3030u },
    { 52u, 2u, 3032u },
    { 78u, 2u, 3034u },
    { 90u, 2u, 3036u },
    { 91u, 2u, 3038u },
    { 28u, 4u, 3040u },
    { 28u, 4u, 3044u },
    { 63u, 16u, 3048u },
    { 28u, 4u, 3064u },
    { 54u, 2u, 3068u },
    { 58u, 2u, 3070u },
    { 9u, 4u, 3072u },
    { 47u, 2u, 3076u },
    { 90u, 2u, 3078u },
    { 47u, 2u, 3080u },
    { 28u, 4u, 3082u },
    { 28u, 6u, 3086u },
    { 22u, 2u, 3092u },
    { 52u, 2u, 3094u },
    { 78u, 2u, 3096u },
    { 90u, 2u, 3098u },
    { 91u, 2u, 3100u },
    { 28u, 4u, 3102u },
    { 27u, 3u, 3106u },
    { 28u, 4u, 3109u },
    { 62u, 2u, 3113u },
    { 28u, 4u, 3115u },
    { 30u, 2u, 3119u },
    { 38u, 2u, 3121u },
    { 56u, 2u, 3123u },
    { 62u, 2u, 3125u },
    { 22u, 2u, 3127u },
    { 52u, 2u, 3129u },
    { 78u, 2u, 3131u },
    { 90u, 2u, 3133u },
    { 91u, 2u, 3135u },
    { 28u, 4u, 3137u },
    { 41u, 2u, 3141u },
    { 56u, 2u, 3143u },
    { 62u, 2u, 3145u },
    { 1u, 2u, 3147u },
    { 63u, 16u, 3149u },
    { 90u, 2u, 3165u },
    { 18u, 7u, 3167u },
    { 59u, 2u, 3174u },
    { 90u, 2u, 3176u },
    { 3u, 3u, 3178u },
    { 62u, 2u, 3181u },
    { 0u, 5u, 3183u },
    { 31u, 2u, 3188u },
    { 79u, 2u, 3190u },
    { 90u, 2u, 3192u },
    { 90u, 2u, 3194u },
    { 28u, 4u, 3196u },
    { 62u, 2u, 3200u },
    { 69u, 4u, 3202u },
    { 90u, 2u, 3206u },
    { 63u, 16u, 3208u },
    { 90u, 2u, 3224u },
    { 85u, 3u, 3226u },
    { 90u, 2u, 3229u },
    { 28u, 4u, 3231u },
    { 30u, 2u, 3235u },
    { 66u, 5u, 3237u },
    { 90u, 2u, 3242u },
    { 28u, 4u, 3244u },
    { 30u, 2u, 3248u },
    { 56u, 2u, 3250u },
    { 62u, 2u, 3252u },
    { 90u, 2u, 3254u },
    { 28u, 4u, 3256u },
    { 90u, 2u, 3260u },
    { 28u, 4u, 3262u },
    { 90u, 2u, 3266u },
    { 3u, 3u, 3268u },
    { 28u, 6u, 3271u },
    { 90u, 2u, 3277u },
    { 0u, 8u, 3279u },
    { 85u, 3u, 3287u },
    { 90u, 2u, 3290u },
    { 28u, 4u, 3292u },
    { 30u, 2u, 3296u },
    { 66u, 5u, 3298u },
    { 90u, 2u, 3303u },
    { 22u, 3u, 3305u },
    { 52u, 3u, 3308u },
    { 78u, 3u, 3311u },
    { 87u, 2u, 3314u },
    { 90u, 2u, 3316u },
    { 91u, 3u, 3318u },
    { 85u, 3u, 3321u },
    { 90u, 2u, 3324u },
    { 28u, 4u, 3326u },
    { 30u, 2u, 3330u },
    { 66u, 5u, 3332u },
    { 90u, 2u, 3337u },
    { 22u, 3u, 3339u },
    { 52u, 3u, 3342u },
    { 78u, 3u, 3345u },
    { 87u, 2u, 3348u },
    { 90u, 2u, 3350u },
    { 91u, 3u, 3352u },
    { 28u, 6u, 3355u },
    { 85u, 2u, 3361u },
    { 85u, 3u, 3363u },
    { 90u, 2u, 3366u },
    { 28u, 4u, 3368u },
    { 30u, 2u, 3372u },
    { 66u, 5u, 3374u },
    { 90u, 2u, 3379u },
    { 22u, 3u, 3381u },
    { 52u, 3u, 3384u },
    { 78u, 3u, 3387u },
    { 87u, 2u, 3390u },
    { 90u, 2u, 3392u },
    { 91u, 3u, 3394u },
    { 3u, 3u, 3397u },
    { 19u, 2u, 3400u },
    { 22u, 2u, 3402u },
    { 52u, 2u, 3404u },
    { 78u, 2u, 3406u },
    { 87u, 2u, 3408u },
    { 91u, 2u, 3410u },
    { 77u, 2u, 3412u },
    { 22u, 2u, 3414u },
    { 52u, 2u, 3416u },
    { 78u, 2u, 3418u },
    { 90u, 2u, 3420u },
    { 91u, 2u, 3422u },
    { 85u, 3u, 3424u },
    { 90u, 2u, 3427u },
    { 28u, 4u, 3429u },
    { 30u, 2u, 3433u },
    { 66u, 5u, 3435u },
    { 90u, 2u, 3440u },
    { 22u, 3u, 3442u },
    { 52u, 3u, 3445u },
    { 78u, 3u, 3448u },
    { 87u, 2u, 3451u },
    { 90u, 2u, 3453u },
    { 91u, 3u, 3455u },
    { 3u, 2u, 3458u },
    { 0u, 4u, 3460u },
    { 42u, 23u, 3464u },
    { 53u, 25u, 3487u },
    { 62u, 2u, 3512u },
    { 27u, 3u, 3514u },
    { 28u, 4u, 3517u },
    { 62u, 2u, 3521u },
    { 28u, 4u, 3523u },
    { 30u, 2u, 3527u },
    { 38u, 2u, 3529u },
    { 56u, 2u, 3531u },
    { 62u, 2u, 3533u },
    { 22u, 2u, 3535u },
    { 52u, 2u, 3537u },
    { 78u, 2u, 3539u },
    { 90u, 2u, 3541u },
    { 91u, 2u, 3543u },
    { 28u, 4u, 3545u },
    { 41u, 2u, 3549u },
    { 56u, 2u, 3551u },
    { 62u, 2u, 3553u },
    { 1u, 2u, 3555u },
    { 63u, 16u, 3557u },
    { 90u, 2u, 3573u },
    { 18u, 7u, 3575u },
    { 59u, 2u, 3582u },
    { 90u, 2u, 3584u },
    { 3u, 3u, 3586u },
    { 62u, 2u, 3589u },
    { 79u, 2u, 3591u },
    { 28u, 4u, 3593u },
    { 62u, 2u, 3597u },
    { 69u, 4u, 3599u },
    { 90u, 2u, 3603u },
    { 63u, 16u, 3605u },
    { 90u, 2u, 3621u },
    { 85u, 3u, 3623u },
    { 90u, 2u, 3626u },
    { 28u, 4u, 3628u },
    { 30u, 2u, 3632u },
    { 66u, 5u, 3634u },
    { 90u, 2u, 3639u },
    { 28u, 4u, 3641u },
    { 30u, 2u, 3645u },
    { 56u, 2u, 3647u },
    { 62u, 2u, 3649u },
    { 90u, 2u, 3651u },
    { 28u, 4u, 3653u },
    { 90u, 2u, 3657u },
    { 28u, 4u, 3659u },
    { 90u, 2u, 3663u },
    { 3u, 3u, 3665u },
    { 28u, 6u, 3668u },
    { 62u, 2u, 3674u },
    { 3u, 3u, 3676u },
    { 63u, 16u, 3679u },
    { 28u, 4u, 3695u },
    { 54u, 2u, 3699u },
    { 58u, 2u, 3701u },
    { 9u, 4u, 3703u },
    { 47u, 2u, 3707u },
    { 90u, 2u, 3709u },
    { 47u, 2u, 3711u },
    { 28u, 4u, 3713u },
    { 28u, 6u, 3717u },
    { 22u, 2u, 3723u },
    { 52u, 2u, 3725u },
    { 78u, 2u, 3727u },
    { 90u, 2u, 3729u },
    { 91u, 2u, 3731u },
    { 28u, 4u, 3733u },
    { 22u, 2u, 3737u },
    { 52u, 2u, 3739u },
    { 78u, 2u, 3741u },
    { 90u, 2u, 3743u },
    { 91u, 2u, 3745u },
    { 47u, 2u, 3747u },
    { 62u, 2u, 3749u },
    { 3u, 3u, 3751u },
    { 90u, 2u, 3754u },
    { 28u, 4u, 3756u },
    { 85u, 3u, 3760u },
    { 90u, 2u, 3763u },
    { 28u, 4u, 3765u },
    { 30u, 2u, 3769u },
    { 38u, 2u, 3771u },
    { 56u, 2u, 3773u },
    { 62u, 2u, 3775u },
    { 12u, 4u, 3777u },
    { 28u, 4u, 3781u },
    { 90u, 2u, 3785u },
    { 90u, 2u, 3787u },
    { 31u, 2u, 3789u },
    { 90u, 2u, 3791u },
    { 28u, 4u, 3793u },
    { 30u, 2u, 3797u },
    { 56u, 2u, 3799u },
    { 62u, 2u, 3801u },
    { 90u, 2u, 3803u },
    { 85u, 3u, 3805u },
    { 90u, 2u, 3808u },
    { 28u, 4u, 3810u },
    { 30u, 2u, 3814u },
    { 66u, 5u, 3816u },
    { 90u, 2u, 3821u },
    { 28u, 6u, 3823u },
    { 62u, 2u, 3829u },
    { 90u, 2u, 3831u },
    { 82u, 2u, 3833u },
    { 7u, 2u, 3835u },
    { 22u, 3u, 3837u },
    { 52u, 3u, 3840u },
    { 78u, 3u, 3843u },
    { 91u, 3u, 3846u },
    { 27u, 3u, 3849u },
    { 28u, 4u, 3852u },
    { 62u, 2u, 3856u },
    { 28u, 4u, 3858u },
    { 30u, 2u, 3862u },
    { 38u, 2u, 3864u },
    { 56u, 2u, 3866u },
    { 62u, 2u, 3868u },
    { 22u, 2u, 3870u },
    { 52u, 2u, 3872u },
    { 78u, 2u, 3874u },
    { 90u, 2u, 3876u },
    { 91u, 2u, 3878u },
    { 28u, 4u, 3880u },
    { 41u, 2u, 3884u },
    { 56u, 2u, 3886u },
    { 62u, 2u, 3888u },
    { 1u, 2u, 3890u },
    { 63u, 16u, 3892u },
    { 90u, 2u, 3908u },
    { 18u, 7u, 3910u },
    { 59u, 2u, 3917u },
    { 90u, 2u, 3919u },
    { 3u, 3u, 3921u },
    { 62u, 2u, 3924u },
    { 79u, 2u, 3926u },
    { 28u, 4u, 3928u },
    { 62u, 2u, 3932u },
    { 69u, 4u, 3934u },
    { 90u, 2u, 3938u },
    { 63u, 16u, 3940u },
    { 90u, 2u, 3956u },
    { 85u, 3u, 3958u },
    { 90u, 2u, 3961u },
    { 28u, 4u, 3963u },
    { 30u, 2u, 3967u },
    { 66u, 5u, 3969u },
    { 90u, 2u, 3974u },
    { 28u, 4u, 3976u },
    { 30u, 2u, 3980u },
    { 56u, 2u, 3982u },
    { 62u, 2u, 3984u },
    { 90u, 2u, 3986u },
    { 28u, 4u, 3988u },
    { 90u, 2u, 3992u },
    { 28u, 4u, 3994u },
    { 90u, 2u, 3998u },
    { 3u, 3u, 4000u },
    { 3u, 3u, 4003u },
    { 30u, 2u, 4006u },
    { 85u, 3u, 4008u },
    { 90u, 2u, 4011u },
    { 62u, 2u, 4013u },
    { 63u, 16u, 4015u },
    { 28u, 4u, 4031u },
    { 62u, 2u, 4035u },
    { 63u, 16u, 4037u },
    { 28u, 4u, 4053u },
    { 54u, 2u, 4057u },
    { 58u, 2u, 4059u },
    { 9u, 4u, 4061u },
    { 47u, 2u, 4065u },
    { 90u, 2u, 4067u },
    { 47u, 2u, 4069u },
    { 28u, 4u, 4071u },
    { 28u, 4u, 4075u },
    { 29u, 4u, 4079u },
    { 28u, 6u, 4083u },
    { 22u, 2u, 4089u },
    { 52u, 2u, 4091u },
    { 78u, 2u, 4093u },
    { 90u, 2u, 4095u },
    { 91u, 2u, 4097u },
    { 28u, 4u, 4099u },
    { 25u, 2u, 4103u },
    { 28u, 6u, 4105u },
    { 28u, 6u, 4111u },
    { 67u, 2u, 4117u },
    { 85u, 2u, 4119u },
    { 0u, 5u, 4121u },
    { 30u, 2u, 4126u },
    { 30u, 2u, 4128u },
    { 62u, 2u, 4130u },
    { 63u, 16u, 4132u },
    { 28u, 4u, 4148u },
    { 62u, 2u, 4152u },
    { 77u, 2u, 4154u },
    { 80u, 5u, 4156u },
    { 89u, 2u, 4161u },
    { 90u, 2u, 4163u },
    { 85u, 3u, 4165u },
    { 90u, 2u, 4168u },
    { 28u, 4u, 4170u },
    { 30u, 2u, 4174u },
    { 66u, 5u, 4176u },
    { 90u, 2u, 4181u },
    { 3u, 3u, 4183u },
    { 85u, 3u, 4186u },
    { 90u, 2u, 4189u },
    { 28u, 4u, 4191u },
    { 30u, 2u, 4195u },
    { 66u, 5u, 4197u },
    { 90u, 2u, 4202u },
    { 22u, 3u, 4204u },
    { 52u, 3u, 4207u },
    { 78u, 3u, 4210u },
    { 87u, 2u, 4213u },
    { 90u, 2u, 4215u },
    { 91u, 3u, 4217u },
    { 27u, 3u, 4220u },
    { 28u, 4u, 4223u },
    { 62u, 2u, 4227u },
    { 62u, 2u, 4229u },
    { 85u, 3u, 4231u },
    { 90u, 2u, 4234u },
    { 28u, 4u, 4236u },
    { 30u, 2u, 4240u },
    { 66u, 5u, 4242u },
    { 90u, 2u, 4247u },
    { 22u, 3u, 4249u },
    { 52u, 3u, 4252u },
    { 78u, 3u, 4255u },
    { 87u, 2u, 4258u },
    { 90u, 2u, 4260u },
    { 91u, 3u, 4262u },
    { 85u, 3u, 4265u },
    { 90u, 2u, 4268u },
    { 28u, 4u, 4270u },
    { 30u, 2u, 4274u },
    { 66u, 5u, 4276u },
    { 90u, 2u, 4281u },
    { 22u, 3u, 4283u },
    { 52u, 3u, 4286u },
    { 78u, 3u, 4289u },
    { 87u, 2u, 4292u },
    { 90u, 2u, 4294u },
    { 91u, 3u, 4296u },
    { 85u, 3u, 4299u },
    { 90u, 2u, 4302u },
    { 28u, 4u, 4304u },
    { 30u, 2u, 4308u },
    { 66u, 5u, 4310u },
    { 90u, 2u, 4315u },
    { 85u, 3u, 4317u },
    { 90u, 2u, 4320u },
    { 28u, 4u, 4322u },
    { 30u, 2u, 4326u },
    { 66u, 5u, 4328u },
    { 90u, 2u, 4333u },
    { 85u, 3u, 4335u },
    { 90u, 2u, 4338u },
    { 28u, 4u, 4340u },
    { 30u, 2u, 4344u },
    { 66u, 5u, 4346u },
    { 90u, 2u, 4351u },
    { 22u, 3u, 4353u },
    { 52u, 3u, 4356u },
    { 78u, 3u, 4359u },
    { 87u, 2u, 4362u },
    { 90u, 2u, 4364u },
    { 91u, 3u, 4366u },
    { 0u, 8u, 4369u },
    { 46u, 3u, 4377u },
    { 62u, 2u, 4380u },
    { 66u, 6u, 4382u },
    { 90u, 2u, 4388u },
    { 85u, 3u, 4390u },
    { 90u, 2u, 4393u },
    { 28u, 4u, 4395u },
    { 30u, 2u, 4399u },
    { 66u, 5u, 4401u },
    { 90u, 2u, 4406u },
    { 85u, 3u, 4408u },
    { 90u, 2u, 4411u },
    { 28u, 4u, 4413u },
    { 30u, 2u, 4417u },
    { 66u, 5u, 4419u },
    { 90u, 2u, 4424u },
    { 22u, 3u, 4426u },
    { 52u, 3u, 4429u },
    { 78u, 3u, 4432u },
    { 87u, 2u, 4435u },
    { 90u, 2u, 4437u },
    { 91u, 3u, 4439u },
    { 0u, 8u, 4442u },
    { 63u, 16u, 4450u },
    { 28u, 4u, 4466u },
    { 54u, 2u, 4470u },
    { 58u, 2u, 4472u },
    { 9u, 4u, 4474u },
    { 47u, 2u, 4478u },
    { 90u, 2u, 4480u },
    { 47u, 2u, 4482u },
    { 28u, 4u, 4484u },
    { 28u, 6u, 4488u },
    { 22u, 2u, 4494u },
    { 52u, 2u, 4496u },
    { 78u, 2u, 4498u },
    { 90u, 2u, 4500u },
    { 91u, 2u, 4502u },
    { 28u, 4u, 4504u },
    { 3u, 3u, 4508u },
    { 85u, 3u, 4511u },
    { 90u, 2u, 4514u },
    { 28u, 4u, 4516u },
    { 30u, 2u, 4520u },
    { 66u, 5u, 4522u },
    { 90u, 2u, 4527u },
    { 3u, 3u, 4529u },
    { 85u, 3u, 4532u },
    { 90u, 2u, 4535u },
    { 28u, 4u, 4537u },
    { 30u, 2u, 4541u },
    { 66u, 5u, 4543u },
    { 90u, 2u, 4548u },
    { 66u, 10u, 4550u },
    { 90u, 2u, 4560u },
    { 63u, 16u, 4562u },
    { 28u, 4u, 4578u },
    { 54u, 2u, 4582u },
    { 58u, 2u, 4584u },
    { 9u, 4u, 4586u },
    { 47u, 2u, 4590u },
    { 90u, 2u, 4592u },
    { 47u, 2u, 4594u },
    { 28u, 4u, 4596u },
    { 19u, 2u, 4600u },
    { 22u, 2u, 4602u },
    { 52u, 2u, 4604u },
    { 78u, 2u, 4606u },
    { 87u, 2u, 4608u },
    { 91u, 2u, 4610u },
    { 85u, 3u, 4612u },
    { 90u, 2u, 4615u },
    { 28u, 4u, 4617u },
    { 30u, 2u, 4621u },
    { 66u, 5u, 4623u },
    { 90u, 2u, 4628u },
    { 22u, 3u, 4630u },
    { 52u, 3u, 4633u },
    { 78u, 3u, 4636u },
    { 87u, 2u, 4639u },
    { 90u, 2u, 4641u },
    { 91u, 3u, 4643u },
    { 85u, 3u, 4646u },
    { 90u, 2u, 4649u },
    { 28u, 4u, 4651u },
    { 30u, 2u, 4655u },
    { 66u, 5u, 4657u },
    { 90u, 2u, 4662u },
    { 22u, 3u, 4664u },
    { 52u, 3u, 4667u },
    { 78u, 3u, 4670u },
    { 87u, 2u, 4673u },
    { 90u, 2u, 4675u },
    { 91u, 3u, 4677u },
    { 28u, 6u, 4680u },
    { 22u, 2u, 4686u },
    { 52u, 2u, 4688u },
    { 78u, 2u, 4690u },
    { 90u, 2u, 4692u },
    { 91u, 2u, 4694u },
    { 28u, 4u, 4696u },
    { 47u, 2u, 4700u },
    { 47u, 2u, 4702u },
    { 47u, 2u, 4704u },
    { 28u, 4u, 4706u },
    { 47u, 2u, 4710u },
    { 22u, 3u, 4712u },
    { 52u, 3u, 4715u },
    { 61u, 16u, 4718u },
    { 78u, 3u, 4734u },
    { 91u, 3u, 4737u },
    { 16u, 4u, 4740u },
    { 28u, 4u, 4744u },
    { 48u, 2u, 4748u },
    { 62u, 2u, 4750u },
    { 11u, 2u, 4752u },
    { 28u, 6u, 4754u },
    { 85u, 3u, 4760u },
    { 90u, 2u, 4763u },
    { 28u, 4u, 4765u },
    { 30u, 2u, 4769u },
    { 66u, 5u, 4771u },
    { 90u, 2u, 4776u },
    { 22u, 3u, 4778u },
    { 52u, 3u, 4781u },
    { 78u, 3u, 4784u },
    { 87u, 2u, 4787u },
    { 90u, 2u, 4789u },
    { 91u, 3u, 4791u },
    { 19u, 2u, 4794u },
    { 22u, 2u, 4796u },
    { 52u, 2u, 4798u },
    { 78u, 2u, 4800u },
    { 87u, 2u, 4802u },
    { 90u, 2u, 4804u },
    { 91u, 2u, 4806u },
    { 10u, 5u, 4808u },
    { 30u, 2u, 4813u },
    { 85u, 3u, 4815u },
    { 90u, 2u, 4818u },
    { 28u, 4u, 4820u },
    { 30u, 2u, 4824u },
    { 66u, 5u, 4826u },
    { 90u, 2u, 4831u },
    { 22u, 3u, 4833u },
    { 52u, 3u, 4836u },
    { 78u, 3u, 4839u },
    { 87u, 2u, 4842u },
    { 90u, 2u, 4844u },
    { 91u, 3u, 4846u },
    { 7u, 2u, 4849u },
    { 18u, 8u, 4851u },
    { 90u, 2u, 4859u },
    { 6u, 2u, 4861u },
    { 61u, 16u, 4863u },
    { 64u, 3u, 4879u },
    { 90u, 2u, 4882u },
    { 8u, 2u, 4884u },
    { 68u, 2u, 4886u },
    { 90u, 2u, 4888u },
    { 19u, 2u, 4890u },
    { 22u, 2u, 4892u },
    { 52u, 2u, 4894u },
    { 78u, 2u, 4896u },
    { 87u, 2u, 4898u },
    { 90u, 2u, 4900u },
    { 91u, 2u, 4902u },
    { 60u, 4u, 4904u },
    { 90u, 2u, 4908u },
    { 28u, 6u, 4910u },
    { 62u, 2u, 4916u },
    { 63u, 16u, 4918u },
    { 28u, 4u, 4934u },
    { 62u, 2u, 4938u },
    { 28u, 6u, 4940u },
    { 90u, 2u, 4946u },
    { 28u, 4u, 4948u },
    { 30u, 2u, 4952u },
    { 90u, 2u, 4954u },
    { 28u, 4u, 4956u },
    { 47u, 2u, 4960u },
    { 85u, 3u, 4962u },
    { 90u, 2u, 4965u },
    { 28u, 4u, 4967u },
    { 30u, 2u, 4971u },
    { 66u, 5u, 4973u },
    { 90u, 2u, 4978u },
    { 85u, 3u, 4980u },
    { 90u, 2u, 4983u },
    { 28u, 4u, 4985u },
    { 30u, 2u, 4989u },
    { 66u, 5u, 4991u },
    { 90u, 2u, 4996u },
    { 85u, 3u, 4998u },
    { 90u, 2u, 5001u },
    { 28u, 4u, 5003u },
    { 30u, 2u, 5007u },
    { 66u, 5u, 5009u },
    { 90u, 2u, 5014u },
    { 85u, 3u, 5016u },
    { 90u, 2u, 5019u },
    { 37u, 3u, 5021u },
    { 44u, 8u, 5024u },
    { 28u, 4u, 5032u },
    { 47u, 2u, 5036u },
    { 70u, 2u, 5038u },
    { 90u, 2u, 5040u },
    { 31u, 2u, 5042u },
    { 90u, 2u, 5044u },
    { 28u, 4u, 5046u },
    { 27u, 3u, 5050u },
    { 28u, 4u, 5053u },
    { 62u, 2u, 5057u },
    { 28u, 4u, 5059u },
    { 30u, 2u, 5063u },
    { 38u, 2u, 5065u },
    { 56u, 2u, 5067u },
    { 62u, 2u, 5069u },
    { 22u, 2u, 5071u },
    { 52u, 2u, 5073u },
    { 78u, 2u, 5075u },
    { 90u, 2u, 5077u },
    { 91u, 2u, 5079u },
    { 28u, 4u, 5081u },
    { 41u, 2u, 5085u },
    { 56u, 2u, 5087u },
    { 62u, 2u, 5089u },
    { 1u, 2u, 5091u },
    { 63u, 16u, 5093u },
    { 90u, 2u, 5109u },
    { 18u, 7u, 5111u },
    { 59u, 2u, 5118u },
    { 90u, 2u, 5120u },
    { 3u, 3u, 5122u },
    { 62u, 2u, 5125u },
    { 79u, 2u, 5127u },
    { 28u, 4u, 5129u },
    { 62u, 2u, 5133u },
    { 69u, 4u, 5135u },
    { 90u, 2u, 5139u },
    { 63u, 16u, 5141u },
    { 90u, 2u, 5157u },
    { 85u, 3u, 5159u },
    { 90u, 2u, 5162u },
    { 28u, 4u, 5164u },
    { 30u, 2u, 5168u },
    { 66u, 5u, 5170u },
    { 90u, 2u, 5175u },
    { 28u, 4u, 5177u },
    { 30u, 2u, 5181u },
    { 56u, 2u, 5183u },
    { 62u, 2u, 5185u },
    { 90u, 2u, 5187u },
    { 28u, 4u, 5189u },
    { 90u, 2u, 5193u },
    { 28u, 4u, 5195u },
    { 90u, 2u, 5199u },
    { 3u, 3u, 5201u },
    { 25u, 2u, 5204u },
    { 28u, 6u, 5206u },
    { 85u, 3u, 5212u },
    { 90u, 2u, 5215u },
    { 28u, 4u, 5217u },
    { 30u, 2u, 5221u },
    { 66u, 5u, 5223u },
    { 90u, 2u, 5228u },
    { 22u, 3u, 5230u },
    { 52u, 3u, 5233u },
    { 78u, 3u, 5236u },
    { 87u, 2u, 5239u },
    { 90u, 2u, 5241u },
    { 91u, 3u, 5243u },
    { 27u, 3u, 5246u },
    { 28u, 4u, 5249u },
    { 62u, 2u, 5253u },
    { 62u, 2u, 5255u },
    { 85u, 3u, 5257u },
    { 90u, 2u, 5260u },
    { 28u, 4u, 5262u },
    { 30u, 2u, 5266u },
    { 66u, 5u, 5268u },
    { 90u, 2u, 5273u },
    { 28u, 4u, 5275u },
    { 3u, 3u, 5279u },
    { 3u, 3u, 5282u },
    { 3u, 3u, 5285u },
    { 3u, 3u, 5288u },
    { 3u, 3u, 5291u },
    { 3u, 3u, 5294u },
    { 3u, 3u, 5297u },
    { 3u, 3u, 5300u },
    { 3u, 3u, 5303u },
    { 3u, 3u, 5306u },
    { 3u, 3u, 5309u },
    { 3u, 3u, 5312u },
    { 3u, 3u, 5315u },
    { 3u, 3u, 5318u },
    { 3u, 3u, 5321u },
    { 3u, 3u, 5324u },
    { 3u, 3u, 5327u },
    { 3u, 3u, 5330u },
    { 3u, 3u, 5333u },
    { 3u, 3u, 5336u },
    { 3u, 3u, 5339u },
    { 3u, 3u, 5342u },
    { 3u, 3u, 5345u },
    { 49u, 4u, 5348u },
    { 0u, 16u, 5352u },
    { 30u, 2u, 5368u },
    { 21u, 4u, 5370u },
    { 21u, 4u, 5374u },
    { 0u, 4u, 5378u },
    { 30u, 2u, 5382u },
    { 30u, 2u, 5384u },
    { 61u, 16u, 5386u },
    { 49u, 4u, 5402u },
    { 86u, 2u, 5406u },
    { 0u, 2u, 5408u },
    { 28u, 4u, 5410u },
    { 85u, 3u, 5414u },
    { 90u, 2u, 5417u },
    { 55u, 2u, 5419u },
    { 83u, 6u, 5421u },
    { 1u, 2u, 5427u },
    { 17u, 2u, 5429u },
    { 22u, 2u, 5431u },
    { 52u, 2u, 5433u },
    { 62u, 2u, 5435u },
    { 78u, 2u, 5437u },
    { 91u, 2u, 5439u },
    { 1u, 2u, 5441u },
    { 28u, 4u, 5443u },
    { 62u, 2u, 5447u },
    { 90u, 2u, 5449u },
    { 90u, 2u, 5451u },
    { 28u, 4u, 5453u },
    { 90u, 2u, 5457u },
    { 85u, 3u, 5459u },
    { 90u, 2u, 5462u },
    { 28u, 4u, 5464u },
    { 30u, 2u, 5468u },
    { 66u, 5u, 5470u },
    { 90u, 2u, 5475u },
    { 22u, 3u, 5477u },
    { 52u, 3u, 5480u },
    { 78u, 3u, 5483u },
    { 87u, 2u, 5486u },
    { 90u, 2u, 5488u },
    { 91u, 3u, 5490u },
    { 85u, 3u, 5493u },
    { 90u, 2u, 5496u },
    { 28u, 4u, 5498u },
    { 30u, 2u, 5502u },
    { 66u, 5u, 5504u },
    { 90u, 2u, 5509u },
    { 22u, 3u, 5511u },
    { 52u, 3u, 5514u },
    { 78u, 3u, 5517u },
    { 87u, 2u, 5520u },
    { 90u, 2u, 5522u },
    { 91u, 3u, 5524u },
    { 23u, 4u, 5527u },
    { 37u, 3u, 5531u },
    { 0u, 26u, 5534u },
    { 28u, 4u, 5560u },
    { 55u, 2u, 5564u },
    { 88u, 4u, 5566u },
    { 3u, 3u, 5570u },
    { 22u, 2u, 5573u },
    { 52u, 2u, 5575u },
    { 78u, 2u, 5577u },
    { 87u, 2u, 5579u },
    { 91u, 2u, 5581u },
    { 28u, 4u, 5583u },
    { 27u, 3u, 5587u },
    { 28u, 4u, 5590u },
    { 62u, 2u, 5594u },
    { 28u, 4u, 5596u },
    { 30u, 2u, 5600u },
    { 38u, 2u, 5602u },
    { 56u, 2u, 5604u },
    { 62u, 2u, 5606u },
    { 22u, 2u, 5608u },
    { 52u, 2u, 5610u },
    { 78u, 2u, 5612u },
    { 90u, 2u, 5614u },
    { 91u, 2u, 5616u },
    { 28u, 4u, 5618u },
    { 41u, 2u, 5622u },
    { 56u, 2u, 5624u },
    { 62u, 2u, 5626u },
    { 1u, 2u, 5628u },
    { 63u, 16u, 5630u },
    { 90u, 2u, 5646u },
    { 3u, 3u, 5648u },
    { 62u, 2u, 5651u },
    { 28u, 4u, 5653u },
    { 62u, 2u, 5657u },
    { 69u, 4u, 5659u },
    { 90u, 2u, 5663u },
    { 63u, 16u, 5665u },
    { 90u, 2u, 5681u },
    { 85u, 3u, 5683u },
    { 90u, 2u, 5686u },
    { 28u, 4u, 5688u },
    { 30u, 2u, 5692u },
    { 66u, 5u, 5694u },
    { 90u, 2u, 5699u },
    { 3u, 3u, 5701u },
    { 28u, 4u, 5704u },
    { 30u, 2u, 5708u },
    { 56u, 2u, 5710u },
    { 62u, 2u, 5712u },
    { 90u, 2u, 5714u },
    { 28u, 4u, 5716u },
    { 90u, 2u, 5720u },
    { 28u, 4u, 5722u },
    { 90u, 2u, 5726u },
    { 46u, 16u, 5728u },
    { 46u, 3u, 5744u },
    { 22u, 2u, 5747u },
    { 52u, 2u, 5749u },
    { 78u, 2u, 5751u },
    { 90u, 2u, 5753u },
    { 91u, 2u, 5755u },
    { 47u, 2u, 5757u },
    { 62u, 2u, 5759u },
    { 3u, 3u, 5761u },
    { 90u, 2u, 5764u },
    { 28u, 4u, 5766u },
    { 85u, 3u, 5770u },
    { 90u, 2u, 5773u },
    { 28u, 4u, 5775u },
    { 30u, 2u, 5779u },
    { 38u, 2u, 5781u },
    { 56u, 2u, 5783u },
    { 62u, 2u, 5785u },
    { 12u, 4u, 5787u },
    { 28u, 4u, 5791u },
    { 90u, 2u, 5795u },
    { 90u, 2u, 5797u },
    { 31u, 2u, 5799u },
    { 90u, 2u, 5801u },
    { 28u, 4u, 5803u },
    { 30u, 2u, 5807u },
    { 56u, 2u, 5809u },
    { 62u, 2u, 5811u },
    { 90u, 2u, 5813u },
    { 85u, 3u, 5815u },
    { 90u, 2u, 5818u },
    { 28u, 4u, 5820u },
    { 30u, 2u, 5824u },
    { 66u, 5u, 5826u },
    { 90u, 2u, 5831u },
    { 22u, 2u, 5833u },
    { 52u, 2u, 5835u },
    { 78u, 2u, 5837u },
    { 90u, 2u, 5839u },
    { 91u, 2u, 5841u },
    { 47u, 2u, 5843u },
    { 62u, 2u, 5845u },
    { 3u, 3u, 5847u },
    { 90u, 2u, 5850u },
    { 28u, 4u, 5852u },
    { 85u, 3u, 5856u },
    { 90u, 2u, 5859u },
    { 28u, 4u, 5861u },
    { 30u, 2u, 5865u },
    { 38u, 2u, 5867u },
    { 56u, 2u, 5869u },
    { 62u, 2u, 5871u },
    { 12u, 4u, 5873u },
    { 28u, 4u, 5877u },
    { 90u, 2u, 5881u },
    { 90u, 2u, 5883u },
    { 31u, 2u, 5885u },
    { 90u, 2u, 5887u },
    { 28u, 4u, 5889u },
    { 30u, 2u, 5893u },
    { 56u, 2u, 5895u },
    { 62u, 2u, 5897u },
    { 90u, 2u, 5899u },
    { 85u, 3u, 5901u },
    { 90u, 2u, 5904u },
    { 28u, 4u, 5906u },
    { 30u, 2u, 5910u },
    { 66u, 5u, 5912u },
    { 90u, 2u, 5917u },
    { 28u, 6u, 5919u },
    { 62u, 2u, 5925u },
    { 90u, 2u, 5927u },
    { 28u, 6u, 5929u },
    { 62u, 2u, 5935u },
    { 90u, 2u, 5937u },
    { 22u, 2u, 5939u },
    { 52u, 2u, 5941u },
    { 78u, 2u, 5943u },
    { 90u, 2u, 5945u },
    { 91u, 2u, 5947u },
    { 47u, 2u, 5949u },
    { 62u, 2u, 5951u },
    { 3u, 3u, 5953u },
    { 90u, 2u, 5956u },
    { 28u, 4u, 5958u },
    { 85u, 3u, 5962u },
    { 90u, 2u, 5965u },
    { 28u, 4u, 5967u },
    { 30u, 2u, 5971u },
    { 38u, 2u, 5973u },
    { 56u, 2u, 5975u },
    { 62u, 2u, 5977u },
    { 12u, 4u, 5979u },
    { 28u, 4u, 5983u },
    { 90u, 2u, 5987u },
    { 90u, 2u, 5989u },
    { 31u, 2u, 5991u },
    { 90u, 2u, 5993u },
    { 28u, 4u, 5995u },
    { 30u, 2u, 5999u },
    { 56u, 2u, 6001u },
    { 62u, 2u, 6003u },
    { 90u, 2u, 6005u },
    { 85u, 3u, 6007u },
    { 90u, 2u, 6010u },
    { 28u, 4u, 6012u },
    { 30u, 2u, 6016u },
    { 66u, 5u, 6018u },
    { 90u, 2u, 6023u },
    { 28u, 6u, 6025u },
    { 62u, 2u, 6031u },
    { 90u, 2u, 6033u },
    { 22u, 2u, 6035u },
    { 52u, 2u, 6037u },
    { 78u, 2u, 6039u },
    { 90u, 2u, 6041u },
    { 91u, 2u, 6043u },
    { 47u, 2u, 6045u },
    { 62u, 2u, 6047u },
    { 3u, 3u, 6049u },
    { 90u, 2u, 6052u },
    { 28u, 4u, 6054u },
    { 85u, 3u, 6058u },
    { 90u, 2u, 6061u },
    { 28u, 4u, 6063u },
    { 30u, 2u, 6067u },
    { 38u, 2u, 6069u },
    { 56u, 2u, 6071u },
    { 62u, 2u, 6073u },
    { 12u, 4u, 6075u },
    { 28u, 4u, 6079u },
    { 90u, 2u, 6083u },
    { 90u, 2u, 6085u },
    { 31u, 2u, 6087u },
    { 90u, 2u, 6089u },
    { 28u, 4u, 6091u },
    { 30u, 2u, 6095u },
    { 56u, 2u, 6097u },
    { 62u, 2u, 6099u },
    { 90u, 2u, 6101u },
    { 85u, 3u, 6103u },
    { 90u, 2u, 6106u },
    { 28u, 4u, 6108u },
    { 30u, 2u, 6112u },
    { 66u, 5u, 6114u },
    { 90u, 2u, 6119u },
    { 28u, 6u, 6121u },
    { 62u, 2u, 6127u },
    { 90u, 2u, 6129u },
    { 22u, 2u, 6131u },
    { 52u, 2u, 6133u },
    { 78u, 2u, 6135u },
    { 90u, 2u, 6137u },
    { 91u, 2u, 6139u },
    { 47u, 2u, 6141u },
    { 62u, 2u, 6143u },
    { 3u, 3u, 6145u },
    { 90u, 2u, 6148u },
    { 28u, 4u, 6150u },
    { 85u, 3u, 6154u },
    { 90u, 2u, 6157u },
    { 28u, 4u, 6159u },
    { 30u, 2u, 6163u },
    { 38u, 2u, 6165u },
    { 56u, 2u, 6167u },
    { 62u, 2u, 6169u },
    { 12u, 4u, 6171u },
    { 28u, 4u, 6175u },
    { 90u, 2u, 6179u },
    { 90u, 2u, 6181u },
    { 31u, 2u, 6183u },
    { 90u, 2u, 6185u },
    { 28u, 4u, 6187u },
    { 30u, 2u, 6191u },
    { 56u, 2u, 6193u },
    { 62u, 2u, 6195u },
    { 90u, 2u, 6197u },
    { 85u, 3u, 6199u },
    { 90u, 2u, 6202u },
    { 28u, 4u, 6204u },
    { 30u, 2u, 6208u },
    { 66u, 5u, 6210u },
    { 90u, 2u, 6215u },
    { 28u, 6u, 6217u },
    { 62u, 2u, 6223u },
    { 90u, 2u, 6225u },
    { 0u, 26u, 6227u },
    { 0u, 8u, 6253u },
    { 63u, 16u, 6261u },
    { 28u, 4u, 6277u },
    { 54u, 2u, 6281u },
    { 58u, 2u, 6283u },
    { 9u, 4u, 6285u },
    { 47u, 2u, 6289u },
    { 90u, 2u, 6291u },
    { 47u, 2u, 6293u },
    { 28u, 4u, 6295u },
    { 28u, 6u, 6299u },
    { 22u, 2u, 6305u },
    { 52u, 2u, 6307u },
    { 78u, 2u, 6309u },
    { 90u, 2u, 6311u },
    { 91u, 2u, 6313u },
    { 28u, 4u, 6315u },
    { 28u, 4u, 6319u },
    { 29u, 4u, 6323u },
    { 62u, 2u, 6327u },
    { 63u, 16u, 6329u },
    { 28u, 4u, 6345u },
    { 62u, 2u, 6349u },
    { 63u, 16u, 6351u },
    { 28u, 4u, 6367u },
    { 54u, 2u, 6371u },
    { 58u, 2u, 6373u },
    { 9u, 4u, 6375u },
    { 47u, 2u, 6379u },
    { 90u, 2u, 6381u },
    { 47u, 2u, 6383u },
    { 28u, 4u, 6385u },
    { 28u, 6u, 6389u },
    { 22u, 2u, 6395u },
    { 52u, 2u, 6397u },
    { 78u, 2u, 6399u },
    { 90u, 2u, 6401u },
    { 91u, 2u, 6403u },
    { 28u, 4u, 6405u },
    { 62u, 2u, 6409u },
    { 63u, 16u, 6411u },
    { 28u, 4u, 6427u },
    { 62u, 2u, 6431u },
};

// Value indices into kPropValueNames[] (per property, in value order).
constexpr uint32_t kGenPropValueIdx[6433u] = {
    67u, 136u, 40u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 132u, 85u, 81u,
    99u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u,
    109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u,
    21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 123u, 66u, 1u, 12u, 19u,
    20u, 21u, 22u, 23u, 123u, 66u, 123u, 66u, 140u, 142u, 143u, 123u, 66u, 0u, 1u, 89u,
    109u, 137u, 60u, 123u, 66u, 124u, 99u, 41u, 81u, 123u, 66u, 0u, 1u, 12u, 19u, 20u,
    21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 123u, 66u, 122u, 39u, 52u,
    123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u,
    109u, 137u, 60u, 122u, 39u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u,
    66u, 89u, 109u, 137u, 60u, 123u, 66u, 140u, 142u, 143u, 123u, 66u, 91u, 62u, 28u, 31u,
    29u, 30u, 123u, 66u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 122u, 39u, 52u, 123u,
    66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u,
    119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u, 119u, 89u, 109u,
    137u, 60u, 89u, 109u, 137u, 60u, 89u, 109u, 137u, 60u, 1u, 12u, 19u, 20u, 21u, 22u,
    23u, 123u, 66u, 123u, 66u, 0u, 1u, 87u, 107u, 80u, 0u, 1u, 140u, 142u, 143u, 67u,
    136u, 40u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 132u, 85u, 81u, 99u,
    123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u,
    137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u,
    22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 123u, 66u, 122u, 39u, 52u, 123u,
    66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 123u, 66u,
    89u, 109u, 137u, 60u, 123u, 66u, 124u, 99u, 41u, 81u, 123u, 66u, 0u, 1u, 12u, 19u,
    20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 123u, 66u, 122u, 39u,
    52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u,
    89u, 109u, 137u, 60u, 122u, 39u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u,
    123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u,
    123u, 66u, 140u, 142u, 143u, 89u, 109u, 137u, 60u, 0u, 1u, 12u, 19u, 20u, 21u, 89u,
    109u, 137u, 60u, 0u, 1u, 12u, 19u, 20u, 21u, 0u, 1u, 12u, 19u, 67u, 40u, 104u,
    53u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 87u, 126u, 96u, 71u, 123u,
    66u, 89u, 109u, 137u, 60u, 123u, 66u, 67u, 136u, 40u, 89u, 109u, 137u, 60u, 123u, 66u,
    89u, 109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u,
    6u, 7u, 123u, 66u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 123u, 66u, 123u, 66u, 140u,
    142u, 143u, 123u, 66u, 0u, 1u, 89u, 109u, 137u, 60u, 123u, 66u, 124u, 99u, 41u, 81u,
    123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u,
    6u, 7u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u,
    77u, 78u, 94u, 95u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 123u, 66u, 123u, 66u,
    123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 140u, 142u,
    143u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u,
    7u, 89u, 109u, 137u, 60u, 123u, 66u, 75u, 69u, 1u, 12u, 19u, 20u, 123u, 66u, 123u,
    66u, 123u, 66u, 89u, 109u, 137u, 60u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 52u, 123u, 66u,
    89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u,
    87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u, 119u, 89u, 109u, 137u,
    60u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u,
    5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 75u, 69u, 1u, 12u, 19u, 20u, 123u,
    66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 89u, 60u, 109u, 137u, 127u, 54u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 140u, 142u, 143u,
    123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u,
    123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u, 123u, 66u, 87u,
    84u, 119u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u,
    6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 75u, 69u, 1u, 12u, 19u, 20u, 123u, 66u,
    123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u,
    137u, 60u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u,
    4u, 5u, 6u, 7u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 89u, 109u, 137u, 60u, 0u,
    1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 76u,
    27u, 44u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 1u, 12u,
    19u, 20u, 123u, 66u, 123u, 66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u,
    89u, 109u, 137u, 60u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u,
    4u, 5u, 6u, 7u, 8u, 9u, 10u, 11u, 13u, 14u, 15u, 16u, 17u, 18u, 123u, 66u,
    123u, 66u, 123u, 66u, 89u, 60u, 109u, 137u, 127u, 54u, 67u, 136u, 40u, 89u, 109u, 137u,
    60u, 123u, 66u, 89u, 109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u,
    3u, 4u, 5u, 6u, 7u, 123u, 66u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 123u, 66u,
    123u, 66u, 140u, 142u, 143u, 123u, 66u, 0u, 1u, 89u, 109u, 137u, 60u, 123u, 66u, 124u,
    99u, 41u, 81u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u,
    3u, 4u, 5u, 6u, 7u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u,
    122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 123u,
    66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 123u,
    66u, 140u, 142u, 143u, 89u, 109u, 137u, 60u, 103u, 81u, 99u, 123u, 66u, 89u, 109u, 137u,
    60u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 0u, 1u, 12u, 19u, 20u, 21u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u,
    78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u,
    123u, 66u, 87u, 84u, 119u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u,
    117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u,
    123u, 66u, 123u, 66u, 87u, 84u, 119u, 0u, 1u, 12u, 89u, 109u, 137u, 60u, 123u, 66u,
    89u, 60u, 109u, 137u, 127u, 54u, 89u, 109u, 137u, 60u, 43u, 118u, 123u, 66u, 0u, 1u,
    12u, 19u, 20u, 21u, 22u, 23u, 24u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 140u, 142u, 143u, 123u, 66u, 89u, 109u, 137u, 60u,
    103u, 81u, 99u, 123u, 66u, 89u, 109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u,
    66u, 113u, 105u, 100u, 114u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 89u, 109u, 137u, 60u, 122u, 39u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u,
    60u, 123u, 66u, 55u, 56u, 57u, 58u, 128u, 129u, 130u, 131u, 138u, 61u, 92u, 111u, 123u,
    66u, 140u, 142u, 143u, 133u, 51u, 32u, 123u, 66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u,
    21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u,
    66u, 67u, 136u, 40u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 132u, 85u,
    81u, 99u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 0u, 1u, 12u, 19u,
    20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 123u, 66u, 140u, 142u,
    143u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 124u, 99u, 41u, 81u, 123u, 66u, 0u,
    1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 123u,
    66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u,
    95u, 123u, 66u, 140u, 142u, 143u, 89u, 109u, 137u, 60u, 122u, 39u, 123u, 66u, 123u, 66u,
    123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 122u, 39u,
    52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u,
    122u, 39u, 52u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u,
    22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u,
    75u, 69u, 1u, 12u, 19u, 20u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u,
    89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    89u, 109u, 137u, 60u, 89u, 109u, 137u, 60u, 67u, 136u, 40u, 89u, 109u, 137u, 60u, 123u,
    66u, 89u, 109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u,
    5u, 6u, 7u, 123u, 66u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 123u, 66u, 123u, 66u,
    140u, 142u, 143u, 123u, 66u, 0u, 1u, 89u, 109u, 137u, 60u, 123u, 66u, 124u, 99u, 41u,
    81u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u,
    5u, 6u, 7u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u,
    117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 123u, 66u, 123u,
    66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 140u,
    142u, 143u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u,
    94u, 95u, 123u, 66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u,
    2u, 3u, 4u, 5u, 6u, 7u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u,
    123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u,
    137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u,
    123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u,
    140u, 142u, 143u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u,
    78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u,
    123u, 66u, 87u, 84u, 119u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u,
    122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u,
    84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u, 119u, 123u, 66u, 91u, 62u, 28u, 31u, 29u,
    30u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u,
    78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u,
    123u, 66u, 87u, 84u, 119u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 0u,
    1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u,
    109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 0u, 1u, 12u, 19u, 123u, 66u, 89u,
    60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 89u, 60u, 109u,
    137u, 127u, 54u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u,
    78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u,
    123u, 66u, 87u, 84u, 119u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 140u, 142u, 143u, 123u, 66u, 89u, 109u,
    137u, 60u, 103u, 81u, 99u, 123u, 66u, 89u, 109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u,
    66u, 123u, 66u, 113u, 105u, 100u, 114u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 123u, 66u, 123u, 66u, 123u, 66u, 122u,
    39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u,
    66u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u,
    21u, 22u, 23u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u,
    5u, 6u, 7u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 89u, 109u, 137u, 60u, 123u, 66u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 123u, 66u,
    123u, 66u, 0u, 1u, 12u, 19u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u,
    77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u,
    66u, 123u, 66u, 87u, 84u, 119u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u,
    24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 75u, 69u,
    1u, 12u, 19u, 20u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 89u, 60u,
    109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u,
    137u, 60u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u,
    6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 75u, 69u, 1u, 12u, 19u, 20u, 123u, 66u,
    123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u,
    123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 67u, 136u, 40u, 89u,
    109u, 137u, 60u, 123u, 66u, 140u, 142u, 143u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u,
    22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 123u, 66u, 54u, 89u, 109u, 137u,
    60u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 140u, 142u, 143u, 123u, 66u,
    123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 140u, 142u, 143u, 123u, 66u, 89u, 109u, 137u,
    60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 123u,
    66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 55u, 56u, 57u, 58u, 128u, 129u, 130u,
    131u, 138u, 61u, 92u, 111u, 123u, 66u, 67u, 136u, 40u, 89u, 109u, 137u, 60u, 123u, 66u,
    89u, 109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u,
    6u, 7u, 123u, 66u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 123u, 66u, 123u, 66u, 140u,
    142u, 143u, 123u, 66u, 0u, 1u, 89u, 109u, 137u, 60u, 123u, 66u, 124u, 99u, 41u, 81u,
    123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u,
    6u, 7u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u,
    77u, 78u, 94u, 95u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 123u, 66u, 123u, 66u,
    123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 140u, 142u,
    143u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u,
    7u, 8u, 9u, 10u, 11u, 13u, 14u, 15u, 16u, 17u, 18u, 89u, 109u, 137u, 60u, 123u,
    66u, 123u, 66u, 123u, 66u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 132u, 85u, 0u,
    1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u,
    109u, 137u, 60u, 1u, 12u, 19u, 20u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 67u,
    136u, 40u, 89u, 109u, 137u, 60u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u,
    24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u,
    22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u,
    75u, 69u, 1u, 12u, 19u, 20u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u,
    89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    89u, 109u, 137u, 60u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u,
    4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 75u, 69u, 1u, 12u, 19u, 20u,
    123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 89u, 60u, 109u, 137u, 127u, 54u,
    123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 0u, 1u,
    12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u, 60u,
    109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 132u, 85u, 0u, 1u, 12u, 19u, 20u, 21u,
    22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u,
    75u, 69u, 1u, 12u, 19u, 20u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u,
    89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    89u, 109u, 137u, 60u, 89u, 109u, 137u, 60u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u,
    24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 75u, 69u,
    1u, 12u, 19u, 20u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 89u, 60u,
    109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u,
    137u, 60u, 67u, 136u, 40u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 132u,
    85u, 81u, 99u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 0u, 1u, 12u,
    19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 123u, 66u, 1u,
    12u, 19u, 20u, 21u, 22u, 23u, 123u, 66u, 123u, 66u, 140u, 142u, 143u, 123u, 66u, 0u,
    1u, 12u, 19u, 20u, 123u, 66u, 0u, 1u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u,
    123u, 66u, 124u, 99u, 41u, 81u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u,
    24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u,
    109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u, 109u, 137u, 60u,
    122u, 39u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u,
    137u, 60u, 123u, 66u, 140u, 142u, 143u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 0u,
    1u, 12u, 19u, 20u, 21u, 22u, 23u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u,
    122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u,
    84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u, 119u, 122u, 39u, 52u, 123u, 66u, 89u, 109u,
    137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u,
    119u, 87u, 84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u, 119u, 89u, 60u, 109u, 137u, 127u,
    54u, 88u, 116u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u,
    78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u,
    123u, 66u, 87u, 84u, 119u, 140u, 142u, 143u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u,
    123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u, 123u, 66u, 87u,
    84u, 119u, 140u, 143u, 0u, 1u, 12u, 19u, 73u, 35u, 108u, 74u, 36u, 68u, 37u, 72u,
    42u, 141u, 79u, 46u, 50u, 38u, 33u, 98u, 144u, 106u, 47u, 59u, 139u, 97u, 48u, 0u,
    1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 8u,
    9u, 10u, 11u, 13u, 14u, 15u, 16u, 17u, 123u, 66u, 67u, 136u, 40u, 89u, 109u, 137u,
    60u, 123u, 66u, 89u, 109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u,
    3u, 4u, 5u, 6u, 7u, 123u, 66u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 123u, 66u,
    123u, 66u, 140u, 142u, 143u, 123u, 66u, 0u, 1u, 89u, 109u, 137u, 60u, 123u, 66u, 124u,
    99u, 41u, 81u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u,
    3u, 4u, 5u, 6u, 7u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u,
    122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 123u,
    66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 123u,
    66u, 140u, 142u, 143u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 140u, 142u, 143u, 0u,
    1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u,
    109u, 137u, 60u, 123u, 66u, 75u, 69u, 1u, 12u, 19u, 20u, 123u, 66u, 123u, 66u, 123u,
    66u, 89u, 109u, 137u, 60u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 140u, 142u, 143u, 123u, 66u, 89u, 109u, 137u, 60u,
    103u, 81u, 99u, 123u, 66u, 89u, 109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u,
    66u, 113u, 105u, 100u, 114u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 89u, 109u, 137u, 60u, 122u, 39u, 123u, 66u, 123u, 66u, 123u, 66u, 122u, 39u, 52u,
    123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u,
    60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 87u, 84u, 119u,
    87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 67u, 136u, 40u, 89u, 109u, 137u, 60u,
    123u, 66u, 89u, 109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u,
    4u, 5u, 6u, 7u, 123u, 66u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 123u, 66u, 123u,
    66u, 140u, 142u, 143u, 123u, 66u, 0u, 1u, 89u, 109u, 137u, 60u, 123u, 66u, 124u, 99u,
    41u, 81u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u,
    4u, 5u, 6u, 7u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u,
    39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 123u, 66u,
    123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u,
    140u, 142u, 143u, 140u, 142u, 143u, 132u, 85u, 122u, 39u, 52u, 123u, 66u, 123u, 66u, 0u,
    1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u,
    109u, 137u, 60u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u,
    3u, 4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 75u, 69u, 1u, 12u, 19u,
    20u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 89u, 109u, 137u, 60u, 1u,
    12u, 19u, 20u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 60u, 109u, 137u, 127u, 54u, 89u,
    60u, 109u, 137u, 127u, 54u, 123u, 66u, 88u, 116u, 0u, 1u, 12u, 19u, 20u, 132u, 85u,
    132u, 85u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u,
    4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 121u, 120u, 70u, 86u,
    34u, 127u, 54u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u,
    117u, 77u, 78u, 94u, 95u, 123u, 66u, 140u, 142u, 143u, 122u, 39u, 52u, 123u, 66u, 89u,
    109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u,
    84u, 119u, 87u, 84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u, 119u, 67u, 136u, 40u, 89u,
    109u, 137u, 60u, 123u, 66u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u,
    122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u,
    84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u, 119u, 122u, 39u, 52u, 123u, 66u, 89u, 109u,
    137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u,
    119u, 87u, 84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u, 119u, 122u, 39u, 52u, 123u, 66u,
    89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 122u, 39u, 52u,
    123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 122u,
    39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u,
    66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u,
    119u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 1u, 12u, 19u, 123u, 66u, 91u, 62u,
    28u, 31u, 29u, 30u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u,
    39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u,
    60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u,
    87u, 84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u, 119u, 0u, 1u, 12u, 19u, 20u, 21u,
    22u, 23u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u,
    6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 75u, 69u, 1u, 12u, 19u, 20u, 123u, 66u,
    123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u,
    123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 140u, 142u, 143u, 122u,
    39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u,
    66u, 140u, 142u, 143u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u,
    77u, 78u, 94u, 95u, 123u, 66u, 91u, 62u, 28u, 31u, 29u, 30u, 110u, 112u, 93u, 90u,
    123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u,
    6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 75u, 69u, 1u, 12u, 19u, 20u, 123u, 66u,
    123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u,
    77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u,
    66u, 123u, 66u, 87u, 84u, 119u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u,
    39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u,
    119u, 123u, 66u, 123u, 66u, 87u, 84u, 119u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u,
    123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u,
    123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 127u, 102u, 87u, 127u, 102u, 87u, 0u, 1u,
    12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 127u, 102u,
    87u, 127u, 102u, 87u, 1u, 12u, 19u, 20u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u,
    123u, 66u, 89u, 60u, 109u, 137u, 127u, 54u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u,
    60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u,
    87u, 84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u, 119u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 132u, 85u, 122u,
    39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u,
    66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u,
    119u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 123u, 66u, 123u, 66u, 0u,
    1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 76u,
    27u, 44u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 1u, 12u, 19u, 20u, 123u, 66u, 89u, 60u,
    109u, 137u, 127u, 54u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u,
    2u, 3u, 4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 60u, 109u, 137u,
    127u, 54u, 123u, 66u, 89u, 109u, 137u, 60u, 132u, 85u, 123u, 66u, 89u, 109u, 137u, 60u,
    123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u,
    94u, 95u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u,
    77u, 78u, 94u, 95u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u,
    39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 0u, 1u, 12u,
    1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u,
    123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 67u, 136u, 40u, 89u, 109u, 137u,
    60u, 123u, 66u, 89u, 109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u,
    3u, 4u, 5u, 6u, 7u, 123u, 66u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 123u, 66u,
    123u, 66u, 140u, 142u, 143u, 123u, 66u, 0u, 1u, 89u, 109u, 137u, 60u, 123u, 66u, 124u,
    99u, 41u, 81u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u,
    3u, 4u, 5u, 6u, 7u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u,
    122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 123u,
    66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 123u,
    66u, 140u, 142u, 143u, 123u, 66u, 89u, 60u, 109u, 137u, 127u, 54u, 122u, 39u, 52u, 123u,
    66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u,
    119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u, 123u, 66u, 87u, 84u, 119u, 67u, 136u,
    40u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u,
    137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u, 109u, 137u, 60u, 140u,
    142u, 143u, 140u, 142u, 143u, 140u, 142u, 143u, 140u, 142u, 143u, 140u, 142u, 143u, 140u, 142u,
    143u, 140u, 142u, 143u, 140u, 142u, 143u, 140u, 142u, 143u, 140u, 142u, 143u, 140u, 142u, 143u,
    140u, 142u, 143u, 140u, 142u, 143u, 140u, 142u, 143u, 140u, 142u, 143u, 140u, 142u, 143u, 140u,
    142u, 143u, 140u, 142u, 143u, 140u, 142u, 143u, 140u, 142u, 143u, 140u, 142u, 143u, 140u, 142u,
    143u, 140u, 142u, 143u, 101u, 82u, 45u, 49u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u,
    24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 132u, 85u, 0u, 1u, 12u, 19u, 0u, 1u,
    12u, 19u, 0u, 1u, 12u, 19u, 132u, 85u, 132u, 85u, 0u, 1u, 12u, 19u, 20u, 21u,
    22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 115u, 83u, 65u, 26u, 123u, 66u,
    0u, 1u, 89u, 109u, 137u, 60u, 103u, 81u, 99u, 123u, 66u, 123u, 66u, 76u, 134u, 27u,
    135u, 64u, 44u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u,
    60u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u,
    78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u, 123u, 66u,
    123u, 66u, 87u, 84u, 119u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u,
    117u, 77u, 78u, 94u, 95u, 123u, 66u, 87u, 84u, 119u, 87u, 84u, 119u, 87u, 84u, 119u,
    123u, 66u, 123u, 66u, 87u, 84u, 119u, 1u, 12u, 19u, 20u, 0u, 1u, 12u, 0u, 1u,
    12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 8u, 9u,
    10u, 11u, 13u, 14u, 15u, 16u, 17u, 18u, 89u, 109u, 137u, 60u, 123u, 66u, 76u, 27u,
    125u, 63u, 140u, 142u, 143u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u,
    109u, 137u, 60u, 67u, 136u, 40u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u,
    132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u,
    123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 0u, 1u,
    12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 123u, 66u,
    140u, 142u, 143u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 124u, 99u, 41u, 81u, 123u,
    66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u,
    7u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u,
    78u, 94u, 95u, 123u, 66u, 140u, 142u, 143u, 89u, 109u, 137u, 60u, 122u, 39u, 123u, 66u,
    123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u,
    0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u,
    1u, 12u, 19u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 140u, 142u, 143u, 123u, 66u, 89u, 109u, 137u, 60u, 103u, 81u, 99u, 123u, 66u, 89u,
    109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 113u, 105u, 100u, 114u, 89u,
    109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 122u,
    39u, 123u, 66u, 123u, 66u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u,
    122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 140u, 142u, 143u, 123u, 66u, 89u, 109u, 137u, 60u,
    103u, 81u, 99u, 123u, 66u, 89u, 109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u,
    66u, 113u, 105u, 100u, 114u, 89u, 109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 89u, 109u, 137u, 60u, 122u, 39u, 123u, 66u, 123u, 66u, 123u, 66u, 122u, 39u, 52u,
    123u, 66u, 89u, 109u, 137u, 60u, 122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u,
    60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 89u, 60u, 109u, 137u, 127u, 54u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 140u, 142u, 143u, 123u, 66u, 89u, 109u, 137u, 60u, 103u, 81u, 99u, 123u, 66u, 89u,
    109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 113u, 105u, 100u, 114u, 89u,
    109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 122u,
    39u, 123u, 66u, 123u, 66u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u,
    122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u, 60u, 109u, 137u, 127u, 54u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 140u, 142u, 143u, 123u, 66u, 89u, 109u, 137u, 60u, 103u, 81u, 99u, 123u, 66u, 89u,
    109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 113u, 105u, 100u, 114u, 89u,
    109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 122u,
    39u, 123u, 66u, 123u, 66u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u,
    122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u, 60u, 109u, 137u, 127u, 54u, 123u,
    66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u,
    66u, 140u, 142u, 143u, 123u, 66u, 89u, 109u, 137u, 60u, 103u, 81u, 99u, 123u, 66u, 89u,
    109u, 137u, 60u, 132u, 85u, 81u, 99u, 123u, 66u, 123u, 66u, 113u, 105u, 100u, 114u, 89u,
    109u, 137u, 60u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 122u,
    39u, 123u, 66u, 123u, 66u, 123u, 66u, 122u, 39u, 52u, 123u, 66u, 89u, 109u, 137u, 60u,
    122u, 39u, 117u, 77u, 78u, 94u, 95u, 123u, 66u, 89u, 60u, 109u, 137u, 127u, 54u, 123u,
    66u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u,
    5u, 6u, 7u, 8u, 9u, 10u, 11u, 13u, 14u, 15u, 16u, 17u, 18u, 0u, 1u, 12u,
    19u, 20u, 21u, 22u, 23u, 0u, 1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u,
    3u, 4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 75u, 69u, 1u, 12u, 19u,
    20u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 89u, 60u, 109u, 137u, 127u,
    54u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 89u,
    109u, 137u, 60u, 1u, 12u, 19u, 20u, 123u, 66u, 0u, 1u, 12u, 19u, 20u, 21u, 22u,
    23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u, 66u, 0u,
    1u, 12u, 19u, 20u, 21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u,
    109u, 137u, 60u, 123u, 66u, 75u, 69u, 1u, 12u, 19u, 20u, 123u, 66u, 123u, 66u, 123u,
    66u, 89u, 109u, 137u, 60u, 89u, 60u, 109u, 137u, 127u, 54u, 123u, 66u, 123u, 66u, 123u,
    66u, 123u, 66u, 123u, 66u, 89u, 109u, 137u, 60u, 123u, 66u, 0u, 1u, 12u, 19u, 20u,
    21u, 22u, 23u, 24u, 25u, 2u, 3u, 4u, 5u, 6u, 7u, 89u, 109u, 137u, 60u, 123u,
    66u,
};

// Per-block (name-sorted) slice into kGenProps[].
struct GenBlockProps { uint32_t prop_base; uint32_t prop_count; };
constexpr GenBlockProps kGenBlockProps[kBlockCount] = {
    { 0u, 3u },
    { 3u, 5u },
    { 8u, 5u },
    { 13u, 4u },
    { 17u, 3u },
    { 20u, 3u },
    { 23u, 1u },
    { 24u, 0u },
    { 24u, 1u },
    { 25u, 1u },
    { 26u, 4u },
    { 30u, 2u },
    { 32u, 2u },
    { 34u, 4u },
    { 38u, 5u },
    { 43u, 2u },
    { 45u, 2u },
    { 47u, 1u },
    { 48u, 3u },
    { 51u, 0u },
    { 51u, 0u },
    { 51u, 0u },
    { 51u, 2u },
    { 53u, 0u },
    { 53u, 0u },
    { 53u, 2u },
    { 55u, 4u },
    { 59u, 6u },
    { 65u, 1u },
    { 66u, 1u },
    { 67u, 1u },
    { 68u, 0u },
    { 68u, 3u },
    { 71u, 0u },
    { 71u, 3u },
    { 74u, 1u },
    { 75u, 3u },
    { 78u, 5u },
    { 83u, 5u },
    { 88u, 4u },
    { 92u, 3u },
    { 95u, 0u },
    { 95u, 2u },
    { 97u, 4u },
    { 101u, 0u },
    { 101u, 1u },
    { 102u, 0u },
    { 102u, 4u },
    { 106u, 2u },
    { 108u, 2u },
    { 110u, 4u },
    { 114u, 5u },
    { 119u, 2u },
    { 121u, 2u },
    { 123u, 2u },
    { 125u, 1u },
    { 126u, 1u },
    { 127u, 0u },
    { 127u, 0u },
    { 127u, 2u },
    { 129u, 2u },
    { 131u, 1u },
    { 132u, 3u },
    { 135u, 3u },
    { 138u, 2u },
    { 140u, 3u },
    { 143u, 5u },
    { 148u, 5u },
    { 153u, 4u },
    { 157u, 3u },
    { 160u, 3u },
    { 163u, 1u },
    { 164u, 0u },
    { 164u, 1u },
    { 165u, 1u },
    { 166u, 4u },
    { 170u, 2u },
    { 172u, 2u },
    { 174u, 4u },
    { 178u, 5u },
    { 183u, 2u },
    { 185u, 2u },
    { 187u, 1u },
    { 188u, 1u },
    { 189u, 3u },
    { 192u, 3u },
    { 195u, 1u },
    { 196u, 0u },
    { 196u, 0u },
    { 196u, 0u },
    { 196u, 1u },
    { 197u, 1u },
    { 198u, 0u },
    { 198u, 5u },
    { 203u, 0u },
    { 203u, 1u },
    { 204u, 0u },
    { 204u, 0u },
    { 204u, 2u },
    { 206u, 4u },
    { 210u, 6u },
    { 216u, 2u },
    { 218u, 1u },
    { 219u, 3u },
    { 222u, 3u },
    { 225u, 1u },
    { 226u, 0u },
    { 226u, 0u },
    { 226u, 0u },
    { 226u, 1u },
    { 227u, 0u },
    { 227u, 0u },
    { 227u, 1u },
    { 228u, 0u },
    { 228u, 5u },
    { 233u, 0u },
    { 233u, 1u },
    { 234u, 0u },
    { 234u, 1u },
    { 235u, 0u },
    { 235u, 1u },
    { 236u, 0u },
    { 236u, 1u },
    { 237u, 2u },
    { 239u, 3u },
    { 242u, 2u },
    { 244u, 4u },
    { 248u, 6u },
    { 254u, 0u },
    { 254u, 1u },
    { 255u, 3u },
    { 258u, 3u },
    { 261u, 1u },
    { 262u, 0u },
    { 262u, 0u },
    { 262u, 0u },
    { 262u, 1u },
    { 263u, 0u },
    { 263u, 6u },
    { 269u, 1u },
    { 270u, 0u },
    { 270u, 5u },
    { 275u, 0u },
    { 275u, 1u },
    { 276u, 0u },
    { 276u, 1u },
    { 277u, 1u },
    { 278u, 0u },
    { 278u, 1u },
    { 279u, 2u },
    { 281u, 0u },
    { 281u, 0u },
    { 281u, 1u },
    { 282u, 0u },
    { 282u, 1u },
    { 283u, 0u },
    { 283u, 4u },
    { 287u, 4u },
    { 291u, 3u },
    { 294u, 1u },
    { 295u, 1u },
    { 296u, 0u },
    { 296u, 1u },
    { 297u, 0u },
    { 297u, 0u },
    { 297u, 2u },
    { 299u, 1u },
    { 300u, 2u },
    { 302u, 3u },
    { 305u, 5u },
    { 310u, 5u },
    { 315u, 4u },
    { 319u, 3u },
    { 322u, 3u },
    { 325u, 1u },
    { 326u, 0u },
    { 326u, 1u },
    { 327u, 1u },
    { 328u, 4u },
    { 332u, 2u },
    { 334u, 2u },
    { 336u, 4u },
    { 340u, 5u },
    { 345u, 2u },
    { 347u, 2u },
    { 349u, 1u },
    { 350u, 3u },
    { 353u, 1u },
    { 354u, 7u },
    { 361u, 0u },
    { 361u, 0u },
    { 361u, 0u },
    { 361u, 0u },
    { 361u, 0u },
    { 361u, 0u },
    { 361u, 0u },
    { 361u, 0u },
    { 361u, 0u },
    { 361u, 0u },
    { 361u, 0u },
    { 361u, 1u },
    { 362u, 6u },
    { 368u, 0u },
    { 368u, 0u },
    { 368u, 0u },
    { 368u, 0u },
    { 368u, 0u },
    { 368u, 0u },
    { 368u, 2u },
    { 370u, 4u },
    { 374u, 6u },
    { 380u, 0u },
    { 380u, 2u },
    { 382u, 4u },
    { 386u, 6u },
    { 392u, 0u },
    { 392u, 2u },
    { 394u, 2u },
    { 396u, 3u },
    { 399u, 1u },
    { 400u, 1u },
    { 401u, 5u },
    { 406u, 0u },
    { 406u, 2u },
    { 408u, 2u },
    { 410u, 3u },
    { 413u, 5u },
    { 418u, 3u },
    { 421u, 1u },
    { 422u, 2u },
    { 424u, 0u },
    { 424u, 0u },
    { 424u, 5u },
    { 429u, 1u },
    { 430u, 0u },
    { 430u, 0u },
    { 430u, 0u },
    { 430u, 0u },
    { 430u, 0u },
    { 430u, 0u },
    { 430u, 3u },
    { 433u, 0u },
    { 433u, 3u },
    { 436u, 2u },
    { 438u, 2u },
    { 440u, 3u },
    { 443u, 5u },
    { 448u, 5u },
    { 453u, 4u },
    { 457u, 0u },
    { 457u, 3u },
    { 460u, 1u },
    { 461u, 0u },
    { 461u, 0u },
    { 461u, 1u },
    { 462u, 0u },
    { 462u, 4u },
    { 466u, 2u },
    { 468u, 2u },
    { 470u, 4u },
    { 474u, 1u },
    { 475u, 5u },
    { 480u, 2u },
    { 482u, 2u },
    { 484u, 0u },
    { 484u, 0u },
    { 484u, 2u },
    { 486u, 4u },
    { 490u, 0u },
    { 490u, 2u },
    { 492u, 0u },
    { 492u, 2u },
    { 494u, 1u },
    { 495u, 3u },
    { 498u, 3u },
    { 501u, 1u },
    { 502u, 0u },
    { 502u, 0u },
    { 502u, 0u },
    { 502u, 1u },
    { 503u, 1u },
    { 504u, 0u },
    { 504u, 5u },
    { 509u, 0u },
    { 509u, 1u },
    { 510u, 0u },
    { 510u, 1u },
    { 511u, 0u },
    { 511u, 3u },
    { 514u, 5u },
    { 519u, 5u },
    { 524u, 4u },
    { 528u, 3u },
    { 531u, 3u },
    { 534u, 1u },
    { 535u, 0u },
    { 535u, 1u },
    { 536u, 1u },
    { 537u, 4u },
    { 541u, 2u },
    { 543u, 2u },
    { 545u, 4u },
    { 549u, 5u },
    { 554u, 2u },
    { 556u, 2u },
    { 558u, 1u },
    { 559u, 0u },
    { 559u, 2u },
    { 561u, 4u },
    { 565u, 2u },
    { 567u, 1u },
    { 568u, 0u },
    { 568u, 1u },
    { 569u, 2u },
    { 571u, 1u },
    { 572u, 0u },
    { 572u, 1u },
    { 573u, 2u },
    { 575u, 0u },
    { 575u, 1u },
    { 576u, 0u },
    { 576u, 1u },
    { 577u, 2u },
    { 579u, 1u },
    { 580u, 0u },
    { 580u, 1u },
    { 581u, 2u },
    { 583u, 1u },
    { 584u, 0u },
    { 584u, 1u },
    { 585u, 2u },
    { 587u, 3u },
    { 590u, 1u },
    { 591u, 2u },
    { 593u, 4u },
    { 597u, 6u },
    { 603u, 0u },
    { 603u, 0u },
    { 603u, 0u },
    { 603u, 0u },
    { 603u, 0u },
    { 603u, 0u },
    { 603u, 0u },
    { 603u, 0u },
    { 603u, 1u },
    { 604u, 2u },
    { 606u, 4u },
    { 610u, 6u },
    { 616u, 0u },
    { 616u, 3u },
    { 619u, 0u },
    { 619u, 0u },
    { 619u, 0u },
    { 619u, 2u },
    { 621u, 4u },
    { 625u, 6u },
    { 631u, 0u },
    { 631u, 0u },
    { 631u, 2u },
    { 633u, 0u },
    { 633u, 2u },
    { 635u, 2u },
    { 637u, 3u },
    { 640u, 0u },
    { 640u, 0u },
    { 640u, 2u },
    { 642u, 0u },
    { 642u, 0u },
    { 642u, 0u },
    { 642u, 0u },
    { 642u, 0u },
    { 642u, 2u },
    { 644u, 1u },
    { 645u, 0u },
    { 645u, 2u },
    { 647u, 4u },
    { 651u, 6u },
    { 657u, 0u },
    { 657u, 2u },
    { 659u, 0u },
    { 659u, 0u },
    { 659u, 5u },
    { 664u, 2u },
    { 666u, 2u },
    { 668u, 3u },
    { 671u, 5u },
    { 676u, 3u },
    { 679u, 1u },
    { 680u, 2u },
    { 682u, 5u },
    { 687u, 0u },
    { 687u, 2u },
    { 689u, 4u },
    { 693u, 3u },
    { 696u, 1u },
    { 697u, 0u },
    { 697u, 6u },
    { 703u, 1u },
    { 704u, 0u },
    { 704u, 1u },
    { 705u, 2u },
    { 707u, 0u },
    { 707u, 0u },
    { 707u, 0u },
    { 707u, 0u },
    { 707u, 3u },
    { 710u, 0u },
    { 710u, 1u },
    { 711u, 2u },
    { 713u, 0u },
    { 713u, 0u },
    { 713u, 5u },
    { 718u, 7u },
    { 725u, 0u },
    { 725u, 0u },
    { 725u, 0u },
    { 725u, 0u },
    { 725u, 2u },
    { 727u, 4u },
    { 731u, 6u },
    { 737u, 1u },
    { 738u, 0u },
    { 738u, 1u },
    { 739u, 3u },
    { 742u, 3u },
    { 745u, 1u },
    { 746u, 0u },
    { 746u, 0u },
    { 746u, 0u },
    { 746u, 1u },
    { 747u, 1u },
    { 748u, 0u },
    { 748u, 5u },
    { 753u, 0u },
    { 753u, 1u },
    { 754u, 0u },
    { 754u, 1u },
    { 755u, 3u },
    { 758u, 3u },
    { 761u, 1u },
    { 762u, 0u },
    { 762u, 0u },
    { 762u, 0u },
    { 762u, 1u },
    { 763u, 1u },
    { 764u, 0u },
    { 764u, 5u },
    { 769u, 0u },
    { 769u, 1u },
    { 770u, 0u },
    { 770u, 2u },
    { 772u, 1u },
    { 773u, 1u },
    { 774u, 1u },
    { 775u, 1u },
    { 776u, 0u },
    { 776u, 0u },
    { 776u, 2u },
    { 778u, 1u },
    { 779u, 0u },
    { 779u, 1u },
    { 780u, 2u },
    { 782u, 0u },
    { 782u, 0u },
    { 782u, 0u },
    { 782u, 0u },
    { 782u, 1u },
    { 783u, 0u },
    { 783u, 0u },
    { 783u, 0u },
    { 783u, 5u },
    { 788u, 0u },
    { 788u, 2u },
    { 790u, 5u },
    { 795u, 0u },
    { 795u, 5u },
    { 800u, 1u },
    { 801u, 1u },
    { 802u, 1u },
    { 803u, 3u },
    { 806u, 5u },
    { 811u, 5u },
    { 816u, 4u },
    { 820u, 3u },
    { 823u, 3u },
    { 826u, 1u },
    { 827u, 0u },
    { 827u, 1u },
    { 828u, 1u },
    { 829u, 4u },
    { 833u, 2u },
    { 835u, 2u },
    { 837u, 4u },
    { 841u, 5u },
    { 846u, 2u },
    { 848u, 2u },
    { 850u, 1u },
    { 851u, 1u },
    { 852u, 0u },
    { 852u, 2u },
    { 854u, 2u },
    { 856u, 0u },
    { 856u, 0u },
    { 856u, 2u },
    { 858u, 1u },
    { 859u, 1u },
    { 860u, 0u },
    { 860u, 2u },
    { 862u, 3u },
    { 865u, 3u },
    { 868u, 2u },
    { 870u, 1u },
    { 871u, 3u },
    { 874u, 3u },
    { 877u, 1u },
    { 878u, 0u },
    { 878u, 0u },
    { 878u, 0u },
    { 878u, 1u },
    { 879u, 1u },
    { 880u, 0u },
    { 880u, 5u },
    { 885u, 0u },
    { 885u, 1u },
    { 886u, 0u },
    { 886u, 1u },
    { 887u, 3u },
    { 890u, 3u },
    { 893u, 1u },
    { 894u, 0u },
    { 894u, 0u },
    { 894u, 0u },
    { 894u, 1u },
    { 895u, 1u },
    { 896u, 0u },
    { 896u, 5u },
    { 901u, 0u },
    { 901u, 1u },
    { 902u, 0u },
    { 902u, 1u },
    { 903u, 3u },
    { 906u, 1u },
    { 907u, 0u },
    { 907u, 0u },
    { 907u, 1u },
    { 908u, 3u },
    { 911u, 3u },
    { 914u, 1u },
    { 915u, 0u },
    { 915u, 0u },
    { 915u, 0u },
    { 915u, 1u },
    { 916u, 1u },
    { 917u, 0u },
    { 917u, 5u },
    { 922u, 0u },
    { 922u, 1u },
    { 923u, 0u },
    { 923u, 0u },
    { 923u, 1u },
    { 924u, 1u },
    { 925u, 3u },
    { 928u, 3u },
    { 931u, 1u },
    { 932u, 0u },
    { 932u, 0u },
    { 932u, 0u },
    { 932u, 1u },
    { 933u, 1u },
    { 934u, 0u },
    { 934u, 5u },
    { 939u, 0u },
    { 939u, 1u },
    { 940u, 0u },
    { 940u, 0u },
    { 940u, 3u },
    { 943u, 5u },
    { 948u, 5u },
    { 953u, 4u },
    { 957u, 3u },
    { 960u, 3u },
    { 963u, 1u },
    { 964u, 0u },
    { 964u, 1u },
    { 965u, 4u },
    { 969u, 1u },
    { 970u, 4u },
    { 974u, 2u },
    { 976u, 2u },
    { 978u, 4u },
    { 982u, 5u },
    { 987u, 2u },
    { 989u, 2u },
    { 991u, 1u },
    { 992u, 2u },
    { 994u, 0u },
    { 994u, 1u },
    { 995u, 0u },
    { 995u, 0u },
    { 995u, 0u },
    { 995u, 2u },
    { 997u, 4u },
    { 1001u, 6u },
    { 1007u, 2u },
    { 1009u, 4u },
    { 1013u, 6u },
    { 1019u, 0u },
    { 1019u, 2u },
    { 1021u, 0u },
    { 1021u, 2u },
    { 1023u, 4u },
    { 1027u, 6u },
    { 1033u, 0u },
    { 1033u, 1u },
    { 1034u, 6u },
    { 1040u, 1u },
    { 1041u, 5u },
    { 1046u, 2u },
    { 1048u, 4u },
    { 1052u, 6u },
    { 1058u, 0u },
    { 1058u, 0u },
    { 1058u, 1u },
    { 1059u, 0u },
    { 1059u, 0u },
    { 1059u, 1u },
    { 1060u, 0u },
    { 1060u, 0u },
    { 1060u, 0u },
    { 1060u, 3u },
    { 1063u, 3u },
    { 1066u, 5u },
    { 1071u, 5u },
    { 1076u, 4u },
    { 1080u, 3u },
    { 1083u, 3u },
    { 1086u, 1u },
    { 1087u, 0u },
    { 1087u, 1u },
    { 1088u, 1u },
    { 1089u, 4u },
    { 1093u, 2u },
    { 1095u, 2u },
    { 1097u, 4u },
    { 1101u, 5u },
    { 1106u, 2u },
    { 1108u, 2u },
    { 1110u, 1u },
    { 1111u, 2u },
    { 1113u, 0u },
    { 1113u, 1u },
    { 1114u, 0u },
    { 1114u, 1u },
    { 1115u, 3u },
    { 1118u, 3u },
    { 1121u, 1u },
    { 1122u, 0u },
    { 1122u, 0u },
    { 1122u, 0u },
    { 1122u, 1u },
    { 1123u, 1u },
    { 1124u, 0u },
    { 1124u, 5u },
    { 1129u, 0u },
    { 1129u, 0u },
    { 1129u, 1u },
    { 1130u, 0u },
    { 1130u, 0u },
    { 1130u, 0u },
    { 1130u, 0u },
    { 1130u, 5u },
    { 1135u, 2u },
    { 1137u, 2u },
    { 1139u, 3u },
    { 1142u, 5u },
    { 1147u, 3u },
    { 1150u, 1u },
    { 1151u, 2u },
    { 1153u, 5u },
    { 1158u, 0u },
    { 1158u, 2u },
    { 1160u, 4u },
    { 1164u, 3u },
    { 1167u, 0u },
    { 1167u, 0u },
    { 1167u, 1u },
    { 1168u, 0u },
    { 1168u, 5u },
    { 1173u, 3u },
    { 1176u, 5u },
    { 1181u, 5u },
    { 1186u, 4u },
    { 1190u, 3u },
    { 1193u, 3u },
    { 1196u, 1u },
    { 1197u, 0u },
    { 1197u, 1u },
    { 1198u, 1u },
    { 1199u, 4u },
    { 1203u, 2u },
    { 1205u, 2u },
    { 1207u, 4u },
    { 1211u, 5u },
    { 1216u, 2u },
    { 1218u, 2u },
    { 1220u, 1u },
    { 1221u, 1u },
    { 1222u, 1u },
    { 1223u, 2u },
    { 1225u, 2u },
    { 1227u, 2u },
    { 1229u, 1u },
    { 1230u, 3u },
    { 1233u, 3u },
    { 1236u, 1u },
    { 1237u, 0u },
    { 1237u, 0u },
    { 1237u, 0u },
    { 1237u, 1u },
    { 1238u, 2u },
    { 1240u, 1u },
    { 1241u, 0u },
    { 1241u, 5u },
    { 1246u, 0u },
    { 1246u, 0u },
    { 1246u, 1u },
    { 1247u, 0u },
    { 1247u, 2u },
    { 1249u, 3u },
    { 1252u, 2u },
    { 1254u, 1u },
    { 1255u, 2u },
    { 1257u, 2u },
    { 1259u, 1u },
    { 1260u, 3u },
    { 1263u, 0u },
    { 1263u, 2u },
    { 1265u, 4u },
    { 1269u, 1u },
    { 1270u, 0u },
    { 1270u, 2u },
    { 1272u, 4u },
    { 1276u, 6u },
    { 1282u, 0u },
    { 1282u, 3u },
    { 1285u, 1u },
    { 1286u, 2u },
    { 1288u, 4u },
    { 1292u, 6u },
    { 1298u, 0u },
    { 1298u, 2u },
    { 1300u, 4u },
    { 1304u, 6u },
    { 1310u, 0u },
    { 1310u, 2u },
    { 1312u, 4u },
    { 1316u, 0u },
    { 1316u, 2u },
    { 1318u, 4u },
    { 1322u, 0u },
    { 1322u, 2u },
    { 1324u, 4u },
    { 1328u, 6u },
    { 1334u, 0u },
    { 1334u, 1u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 0u },
    { 1335u, 1u },
    { 1336u, 3u },
    { 1339u, 0u },
    { 1339u, 2u },
    { 1341u, 4u },
    { 1345u, 0u },
    { 1345u, 2u },
    { 1347u, 4u },
    { 1351u, 6u },
    { 1357u, 0u },
    { 1357u, 1u },
    { 1358u, 1u },
    { 1359u, 3u },
    { 1362u, 3u },
    { 1365u, 1u },
    { 1366u, 0u },
    { 1366u, 0u },
    { 1366u, 0u },
    { 1366u, 1u },
    { 1367u, 1u },
    { 1368u, 0u },
    { 1368u, 5u },
    { 1373u, 0u },
    { 1373u, 1u },
    { 1374u, 0u },
    { 1374u, 0u },
    { 1374u, 1u },
    { 1375u, 2u },
    { 1377u, 4u },
    { 1381u, 0u },
    { 1381u, 0u },
    { 1381u, 1u },
    { 1382u, 2u },
    { 1384u, 4u },
    { 1388u, 2u },
    { 1390u, 0u },
    { 1390u, 0u },
    { 1390u, 0u },
    { 1390u, 1u },
    { 1391u, 3u },
    { 1394u, 3u },
    { 1397u, 1u },
    { 1398u, 0u },
    { 1398u, 0u },
    { 1398u, 0u },
    { 1398u, 1u },
    { 1399u, 0u },
    { 1399u, 6u },
    { 1405u, 2u },
    { 1407u, 4u },
    { 1411u, 6u },
    { 1417u, 0u },
    { 1417u, 0u },
    { 1417u, 0u },
    { 1417u, 2u },
    { 1419u, 4u },
    { 1423u, 6u },
    { 1429u, 1u },
    { 1430u, 0u },
    { 1430u, 5u },
    { 1435u, 0u },
    { 1435u, 0u },
    { 1435u, 1u },
    { 1436u, 0u },
    { 1436u, 0u },
    { 1436u, 1u },
    { 1437u, 1u },
    { 1438u, 1u },
    { 1439u, 2u },
    { 1441u, 5u },
    { 1446u, 0u },
    { 1446u, 4u },
    { 1450u, 2u },
    { 1452u, 0u },
    { 1452u, 2u },
    { 1454u, 4u },
    { 1458u, 6u },
    { 1464u, 0u },
    { 1464u, 7u },
    { 1471u, 1u },
    { 1472u, 0u },
    { 1472u, 1u },
    { 1473u, 0u },
    { 1473u, 0u },
    { 1473u, 2u },
    { 1475u, 4u },
    { 1479u, 6u },
    { 1485u, 3u },
    { 1488u, 0u },
    { 1488u, 1u },
    { 1489u, 3u },
    { 1492u, 3u },
    { 1495u, 7u },
    { 1502u, 0u },
    { 1502u, 2u },
    { 1504u, 0u },
    { 1504u, 0u },
    { 1504u, 0u },
    { 1504u, 0u },
    { 1504u, 1u },
    { 1505u, 2u },
    { 1507u, 2u },
    { 1509u, 0u },
    { 1509u, 2u },
    { 1511u, 3u },
    { 1514u, 0u },
    { 1514u, 2u },
    { 1516u, 0u },
    { 1516u, 0u },
    { 1516u, 2u },
    { 1518u, 4u },
    { 1522u, 0u },
    { 1522u, 2u },
    { 1524u, 4u },
    { 1528u, 0u },
    { 1528u, 2u },
    { 1530u, 4u },
    { 1534u, 0u },
    { 1534u, 2u },
    { 1536u, 1u },
    { 1537u, 1u },
    { 1538u, 0u },
    { 1538u, 4u },
    { 1542u, 0u },
    { 1542u, 2u },
    { 1544u, 0u },
    { 1544u, 0u },
    { 1544u, 0u },
    { 1544u, 1u },
    { 1545u, 0u },
    { 1545u, 0u },
    { 1545u, 0u },
    { 1545u, 3u },
    { 1548u, 5u },
    { 1553u, 5u },
    { 1558u, 4u },
    { 1562u, 3u },
    { 1565u, 3u },
    { 1568u, 1u },
    { 1569u, 0u },
    { 1569u, 1u },
    { 1570u, 1u },
    { 1571u, 4u },
    { 1575u, 2u },
    { 1577u, 2u },
    { 1579u, 4u },
    { 1583u, 5u },
    { 1588u, 2u },
    { 1590u, 2u },
    { 1592u, 1u },
    { 1593u, 2u },
    { 1595u, 0u },
    { 1595u, 2u },
    { 1597u, 4u },
    { 1601u, 6u },
    { 1607u, 0u },
    { 1607u, 3u },
    { 1610u, 1u },
    { 1611u, 2u },
    { 1613u, 4u },
    { 1617u, 1u },
    { 1618u, 1u },
    { 1619u, 1u },
    { 1620u, 1u },
    { 1621u, 1u },
    { 1622u, 1u },
    { 1623u, 1u },
    { 1624u, 1u },
    { 1625u, 1u },
    { 1626u, 1u },
    { 1627u, 1u },
    { 1628u, 1u },
    { 1629u, 1u },
    { 1630u, 1u },
    { 1631u, 1u },
    { 1632u, 1u },
    { 1633u, 1u },
    { 1634u, 1u },
    { 1635u, 1u },
    { 1636u, 1u },
    { 1637u, 1u },
    { 1638u, 1u },
    { 1639u, 1u },
    { 1640u, 1u },
    { 1641u, 1u },
    { 1642u, 0u },
    { 1642u, 1u },
    { 1643u, 1u },
    { 1644u, 1u },
    { 1645u, 1u },
    { 1646u, 1u },
    { 1647u, 0u },
    { 1647u, 1u },
    { 1648u, 1u },
    { 1649u, 1u },
    { 1650u, 0u },
    { 1650u, 1u },
    { 1651u, 0u },
    { 1651u, 0u },
    { 1651u, 1u },
    { 1652u, 0u },
    { 1652u, 0u },
    { 1652u, 1u },
    { 1653u, 3u },
    { 1656u, 2u },
    { 1658u, 7u },
    { 1665u, 3u },
    { 1668u, 1u },
    { 1669u, 0u },
    { 1669u, 1u },
    { 1670u, 2u },
    { 1672u, 0u },
    { 1672u, 2u },
    { 1674u, 4u },
    { 1678u, 6u },
    { 1684u, 0u },
    { 1684u, 2u },
    { 1686u, 4u },
    { 1690u, 6u },
    { 1696u, 2u },
    { 1698u, 1u },
    { 1699u, 0u },
    { 1699u, 3u },
    { 1702u, 1u },
    { 1703u, 5u },
    { 1708u, 0u },
    { 1708u, 1u },
    { 1709u, 3u },
    { 1712u, 5u },
    { 1717u, 5u },
    { 1722u, 4u },
    { 1726u, 0u },
    { 1726u, 3u },
    { 1729u, 1u },
    { 1730u, 0u },
    { 1730u, 0u },
    { 1730u, 1u },
    { 1731u, 0u },
    { 1731u, 4u },
    { 1735u, 2u },
    { 1737u, 2u },
    { 1739u, 4u },
    { 1743u, 1u },
    { 1744u, 5u },
    { 1749u, 2u },
    { 1751u, 2u },
    { 1753u, 0u },
    { 1753u, 1u },
    { 1754u, 1u },
    { 1755u, 0u },
    { 1755u, 5u },
    { 1760u, 0u },
    { 1760u, 2u },
    { 1762u, 2u },
    { 1764u, 3u },
    { 1767u, 5u },
    { 1772u, 3u },
    { 1775u, 1u },
    { 1776u, 2u },
    { 1778u, 5u },
    { 1783u, 0u },
    { 1783u, 2u },
    { 1785u, 4u },
    { 1789u, 0u },
    { 1789u, 0u },
    { 1789u, 5u },
    { 1794u, 2u },
    { 1796u, 2u },
    { 1798u, 3u },
    { 1801u, 5u },
    { 1806u, 3u },
    { 1809u, 1u },
    { 1810u, 2u },
    { 1812u, 5u },
    { 1817u, 0u },
    { 1817u, 2u },
    { 1819u, 4u },
    { 1823u, 3u },
    { 1826u, 3u },
    { 1829u, 0u },
    { 1829u, 0u },
    { 1829u, 5u },
    { 1834u, 2u },
    { 1836u, 2u },
    { 1838u, 3u },
    { 1841u, 5u },
    { 1846u, 3u },
    { 1849u, 1u },
    { 1850u, 2u },
    { 1852u, 5u },
    { 1857u, 0u },
    { 1857u, 2u },
    { 1859u, 4u },
    { 1863u, 3u },
    { 1866u, 0u },
    { 1866u, 0u },
    { 1866u, 5u },
    { 1871u, 2u },
    { 1873u, 2u },
    { 1875u, 3u },
    { 1878u, 5u },
    { 1883u, 3u },
    { 1886u, 1u },
    { 1887u, 2u },
    { 1889u, 5u },
    { 1894u, 0u },
    { 1894u, 2u },
    { 1896u, 4u },
    { 1900u, 3u },
    { 1903u, 0u },
    { 1903u, 0u },
    { 1903u, 5u },
    { 1908u, 2u },
    { 1910u, 2u },
    { 1912u, 3u },
    { 1915u, 5u },
    { 1920u, 3u },
    { 1923u, 1u },
    { 1924u, 2u },
    { 1926u, 5u },
    { 1931u, 0u },
    { 1931u, 2u },
    { 1933u, 4u },
    { 1937u, 3u },
    { 1940u, 1u },
    { 1941u, 0u },
    { 1941u, 0u },
    { 1941u, 1u },
    { 1942u, 1u },
    { 1943u, 3u },
    { 1946u, 3u },
    { 1949u, 1u },
    { 1950u, 0u },
    { 1950u, 0u },
    { 1950u, 0u },
    { 1950u, 1u },
    { 1951u, 1u },
    { 1952u, 0u },
    { 1952u, 5u },
    { 1957u, 0u },
    { 1957u, 0u },
    { 1957u, 1u },
    { 1958u, 0u },
    { 1958u, 2u },
    { 1960u, 0u },
    { 1960u, 2u },
    { 1962u, 2u },
    { 1964u, 1u },
    { 1965u, 3u },
    { 1968u, 3u },
    { 1971u, 1u },
    { 1972u, 0u },
    { 1972u, 0u },
    { 1972u, 0u },
    { 1972u, 1u },
    { 1973u, 1u },
    { 1974u, 0u },
    { 1974u, 5u },
    { 1979u, 0u },
    { 1979u, 1u },
    { 1980u, 0u },
    { 1980u, 2u },
    { 1982u, 2u },
};

} // namespace

extern "C" {
uint32_t mc_reg_gen_prop_count(uint32_t block_index) {
    return block_index < kBlockCount ? kGenBlockProps[block_index].prop_count : 0u;
}

int mc_reg_gen_prop_at(uint32_t block_index, uint32_t i,
                       const char** name, uint32_t* num_values) {
    if (block_index >= kBlockCount || name == nullptr || num_values == nullptr) {
        return -1;
    }
    const GenBlockProps& bp = kGenBlockProps[block_index];
    if (i >= bp.prop_count) {
        return -1;
    }
    const GenProp& p = kGenProps[bp.prop_base + i];
    *name = kPropNames[p.name_idx];
    *num_values = p.num_values;
    return 0;
}

const char* mc_reg_gen_prop_value_name(uint32_t block_index,
                                        uint32_t prop_index,
                                        uint32_t value_index) {
    if (block_index >= kBlockCount) {
        return nullptr;
    }
    const GenBlockProps& bp = kGenBlockProps[block_index];
    if (prop_index >= bp.prop_count) {
        return nullptr;
    }
    const GenProp& p = kGenProps[bp.prop_base + prop_index];
    if (value_index >= p.num_values) {
        return nullptr;
    }
    return kPropValueNames[kGenPropValueIdx[p.value_base + value_index]];
}
} // extern "C"
