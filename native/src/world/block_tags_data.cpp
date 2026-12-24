// ============================================================================
//  native/src/world/block_tags_data.cpp —— 由生成器产出，禁止手工修改。
//  生成器：tools/codegen/gen-block-tags/gen_block_tags.py
//  输入：J:/MC-chajian/build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar（sha256=1473c9489ac50fda…）
//  产物：209 个 block tag（含 5 个影子字段名别名）/4494 条成员；
//        nested 缺失 0 / 缺失 tag 0 / 环 0。
//  语义：vanilla core datapack data/minecraft/tags/block/**.json 递归展开；
//        只覆盖 minecraft 命名空间 block 标签，未知 tag/方块返回 0（不伪造）。
// ============================================================================
#include "block_tags.h"

#include <cstring>

namespace {

struct BlockTagDef {
    const char* id;
    const char* const* blocks;
    unsigned int count;
};

const char* const kBlocks0[] = {
    "minecraft:acacia_log", "minecraft:acacia_wood",
    "minecraft:stripped_acacia_log", "minecraft:stripped_acacia_wood",
};

const char* const kBlocks1[] = {
    "minecraft:air", "minecraft:cave_air",
    "minecraft:void_air",
};

const char* const kBlocks2[] = {
    "minecraft:acacia_hanging_sign", "minecraft:acacia_wall_hanging_sign",
    "minecraft:bamboo_hanging_sign", "minecraft:bamboo_wall_hanging_sign",
    "minecraft:birch_hanging_sign", "minecraft:birch_wall_hanging_sign",
    "minecraft:cherry_hanging_sign", "minecraft:cherry_wall_hanging_sign",
    "minecraft:crimson_hanging_sign", "minecraft:crimson_wall_hanging_sign",
    "minecraft:dark_oak_hanging_sign", "minecraft:dark_oak_wall_hanging_sign",
    "minecraft:jungle_hanging_sign", "minecraft:jungle_wall_hanging_sign",
    "minecraft:mangrove_hanging_sign", "minecraft:mangrove_wall_hanging_sign",
    "minecraft:oak_hanging_sign", "minecraft:oak_wall_hanging_sign",
    "minecraft:pale_oak_hanging_sign", "minecraft:pale_oak_wall_hanging_sign",
    "minecraft:spruce_hanging_sign", "minecraft:spruce_wall_hanging_sign",
    "minecraft:warped_hanging_sign", "minecraft:warped_wall_hanging_sign",
};

const char* const kBlocks3[] = {
    "minecraft:acacia_hanging_sign", "minecraft:acacia_sign",
    "minecraft:acacia_wall_hanging_sign", "minecraft:acacia_wall_sign",
    "minecraft:bamboo_hanging_sign", "minecraft:bamboo_sign",
    "minecraft:bamboo_wall_hanging_sign", "minecraft:bamboo_wall_sign",
    "minecraft:birch_hanging_sign", "minecraft:birch_sign",
    "minecraft:birch_wall_hanging_sign", "minecraft:birch_wall_sign",
    "minecraft:cherry_hanging_sign", "minecraft:cherry_sign",
    "minecraft:cherry_wall_hanging_sign", "minecraft:cherry_wall_sign",
    "minecraft:crimson_hanging_sign", "minecraft:crimson_sign",
    "minecraft:crimson_wall_hanging_sign", "minecraft:crimson_wall_sign",
    "minecraft:dark_oak_hanging_sign", "minecraft:dark_oak_sign",
    "minecraft:dark_oak_wall_hanging_sign", "minecraft:dark_oak_wall_sign",
    "minecraft:jungle_hanging_sign", "minecraft:jungle_sign",
    "minecraft:jungle_wall_hanging_sign", "minecraft:jungle_wall_sign",
    "minecraft:mangrove_hanging_sign", "minecraft:mangrove_sign",
    "minecraft:mangrove_wall_hanging_sign", "minecraft:mangrove_wall_sign",
    "minecraft:oak_hanging_sign", "minecraft:oak_sign",
    "minecraft:oak_wall_hanging_sign", "minecraft:oak_wall_sign",
    "minecraft:pale_oak_hanging_sign", "minecraft:pale_oak_sign",
    "minecraft:pale_oak_wall_hanging_sign", "minecraft:pale_oak_wall_sign",
    "minecraft:spruce_hanging_sign", "minecraft:spruce_sign",
    "minecraft:spruce_wall_hanging_sign", "minecraft:spruce_wall_sign",
    "minecraft:warped_hanging_sign", "minecraft:warped_sign",
    "minecraft:warped_wall_hanging_sign", "minecraft:warped_wall_sign",
};

const char* const kBlocks4[] = {
    "minecraft:cobbled_deepslate", "minecraft:cracked_deepslate_bricks",
    "minecraft:cracked_deepslate_tiles", "minecraft:deepslate",
    "minecraft:deepslate_brick_slab", "minecraft:deepslate_brick_stairs",
    "minecraft:deepslate_brick_wall", "minecraft:deepslate_bricks",
    "minecraft:deepslate_tile_slab", "minecraft:deepslate_tile_wall",
    "minecraft:deepslate_tiles", "minecraft:gray_wool",
};

const char* const kBlocks5[] = {
    "minecraft:grass_block",
};

const char* const kBlocks6[] = {
    "minecraft:anvil", "minecraft:chipped_anvil",
    "minecraft:damaged_anvil",
};

const char* const kBlocks7[] = {
    "minecraft:brown_terracotta", "minecraft:coarse_dirt",
    "minecraft:grass_block", "minecraft:light_gray_terracotta",
    "minecraft:orange_terracotta", "minecraft:red_sand",
    "minecraft:red_terracotta", "minecraft:terracotta",
    "minecraft:white_terracotta", "minecraft:yellow_terracotta",
};

const char* const kBlocks8[] = {
    "minecraft:clay",
};

const char* const kBlocks9[] = {
    "minecraft:black_terracotta", "minecraft:blue_terracotta",
    "minecraft:brown_terracotta", "minecraft:coarse_dirt",
    "minecraft:cyan_terracotta", "minecraft:dirt",
    "minecraft:grass_block", "minecraft:gray_terracotta",
    "minecraft:green_terracotta", "minecraft:light_blue_terracotta",
    "minecraft:light_gray_terracotta", "minecraft:lime_terracotta",
    "minecraft:magenta_terracotta", "minecraft:moss_block",
    "minecraft:mud", "minecraft:muddy_mangrove_roots",
    "minecraft:mycelium", "minecraft:orange_terracotta",
    "minecraft:pale_moss_block", "minecraft:pink_terracotta",
    "minecraft:podzol", "minecraft:powder_snow",
    "minecraft:purple_terracotta", "minecraft:red_sand",
    "minecraft:red_terracotta", "minecraft:rooted_dirt",
    "minecraft:sand", "minecraft:snow_block",
    "minecraft:suspicious_sand", "minecraft:terracotta",
    "minecraft:white_terracotta", "minecraft:yellow_terracotta",
};

const char* const kBlocks10[] = {
    "minecraft:andesite", "minecraft:black_terracotta",
    "minecraft:blue_terracotta", "minecraft:brown_terracotta",
    "minecraft:clay", "minecraft:coarse_dirt",
    "minecraft:cyan_terracotta", "minecraft:deepslate",
    "minecraft:diorite", "minecraft:dirt",
    "minecraft:granite", "minecraft:grass_block",
    "minecraft:gravel", "minecraft:gray_terracotta",
    "minecraft:green_terracotta", "minecraft:light_blue_terracotta",
    "minecraft:light_gray_terracotta", "minecraft:lime_terracotta",
    "minecraft:magenta_terracotta", "minecraft:moss_block",
    "minecraft:mud", "minecraft:muddy_mangrove_roots",
    "minecraft:mycelium", "minecraft:orange_terracotta",
    "minecraft:pale_moss_block", "minecraft:pink_terracotta",
    "minecraft:podzol", "minecraft:powder_snow",
    "minecraft:purple_terracotta", "minecraft:red_sand",
    "minecraft:red_terracotta", "minecraft:rooted_dirt",
    "minecraft:sand", "minecraft:snow_block",
    "minecraft:stone", "minecraft:terracotta",
    "minecraft:tuff", "minecraft:white_terracotta",
    "minecraft:yellow_terracotta",
};

const char* const kBlocks11[] = {
    "minecraft:brown_terracotta", "minecraft:light_gray_terracotta",
    "minecraft:orange_terracotta", "minecraft:red_terracotta",
    "minecraft:terracotta", "minecraft:white_terracotta",
    "minecraft:yellow_terracotta",
};

const char* const kBlocks12[] = {
    "minecraft:bamboo_block", "minecraft:stripped_bamboo_block",
};

const char* const kBlocks13[] = {
    "minecraft:bamboo", "minecraft:bamboo_sapling",
    "minecraft:coarse_dirt", "minecraft:dirt",
    "minecraft:grass_block", "minecraft:gravel",
    "minecraft:moss_block", "minecraft:mud",
    "minecraft:muddy_mangrove_roots", "minecraft:mycelium",
    "minecraft:pale_moss_block", "minecraft:podzol",
    "minecraft:red_sand", "minecraft:rooted_dirt",
    "minecraft:sand", "minecraft:suspicious_gravel",
    "minecraft:suspicious_sand",
};

const char* const kBlocks14[] = {
    "minecraft:black_banner", "minecraft:black_wall_banner",
    "minecraft:blue_banner", "minecraft:blue_wall_banner",
    "minecraft:brown_banner", "minecraft:brown_wall_banner",
    "minecraft:cyan_banner", "minecraft:cyan_wall_banner",
    "minecraft:gray_banner", "minecraft:gray_wall_banner",
    "minecraft:green_banner", "minecraft:green_wall_banner",
    "minecraft:light_blue_banner", "minecraft:light_blue_wall_banner",
    "minecraft:light_gray_banner", "minecraft:light_gray_wall_banner",
    "minecraft:lime_banner", "minecraft:lime_wall_banner",
    "minecraft:magenta_banner", "minecraft:magenta_wall_banner",
    "minecraft:orange_banner", "minecraft:orange_wall_banner",
    "minecraft:pink_banner", "minecraft:pink_wall_banner",
    "minecraft:purple_banner", "minecraft:purple_wall_banner",
    "minecraft:red_banner", "minecraft:red_wall_banner",
    "minecraft:white_banner", "minecraft:white_wall_banner",
    "minecraft:yellow_banner", "minecraft:yellow_wall_banner",
};

const char* const kBlocks15[] = {
    "minecraft:copper_bars", "minecraft:exposed_copper_bars",
    "minecraft:iron_bars", "minecraft:oxidized_copper_bars",
    "minecraft:waxed_copper_bars", "minecraft:waxed_exposed_copper_bars",
    "minecraft:waxed_oxidized_copper_bars", "minecraft:waxed_weathered_copper_bars",
    "minecraft:weathered_copper_bars",
};

const char* const kBlocks16[] = {
    "minecraft:basalt", "minecraft:blackstone",
    "minecraft:netherrack",
};

const char* const kBlocks17[] = {
    "minecraft:andesite", "minecraft:deepslate",
    "minecraft:diorite", "minecraft:granite",
    "minecraft:stone", "minecraft:tuff",
};

const char* const kBlocks18[] = {
    "minecraft:andesite", "minecraft:deepslate",
    "minecraft:diorite", "minecraft:granite",
    "minecraft:stone", "minecraft:tuff",
};

const char* const kBlocks19[] = {
    "minecraft:diamond_block", "minecraft:emerald_block",
    "minecraft:gold_block", "minecraft:iron_block",
    "minecraft:netherite_block",
};

const char* const kBlocks20[] = {
    "minecraft:black_bed", "minecraft:blue_bed",
    "minecraft:brown_bed", "minecraft:cyan_bed",
    "minecraft:gray_bed", "minecraft:green_bed",
    "minecraft:light_blue_bed", "minecraft:light_gray_bed",
    "minecraft:lime_bed", "minecraft:magenta_bed",
    "minecraft:orange_bed", "minecraft:pink_bed",
    "minecraft:purple_bed", "minecraft:red_bed",
    "minecraft:white_bed", "minecraft:yellow_bed",
};

const char* const kBlocks21[] = {
    "minecraft:allium", "minecraft:azure_bluet",
    "minecraft:blue_orchid", "minecraft:cactus_flower",
    "minecraft:cherry_leaves", "minecraft:chorus_flower",
    "minecraft:cornflower", "minecraft:dandelion",
    "minecraft:flowering_azalea", "minecraft:flowering_azalea_leaves",
    "minecraft:lilac", "minecraft:lily_of_the_valley",
    "minecraft:mangrove_propagule", "minecraft:open_eyeblossom",
    "minecraft:orange_tulip", "minecraft:oxeye_daisy",
    "minecraft:peony", "minecraft:pink_petals",
    "minecraft:pink_tulip", "minecraft:pitcher_plant",
    "minecraft:poppy", "minecraft:red_tulip",
    "minecraft:rose_bush", "minecraft:spore_blossom",
    "minecraft:sunflower", "minecraft:torchflower",
    "minecraft:white_tulip", "minecraft:wildflowers",
    "minecraft:wither_rose",
};

const char* const kBlocks22[] = {
    "minecraft:beetroots", "minecraft:carrots",
    "minecraft:cave_vines", "minecraft:cave_vines_plant",
    "minecraft:melon_stem", "minecraft:pitcher_crop",
    "minecraft:potatoes", "minecraft:pumpkin_stem",
    "minecraft:sweet_berry_bush", "minecraft:torchflower_crop",
    "minecraft:wheat",
};

const char* const kBlocks23[] = {
    "minecraft:bee_nest", "minecraft:beehive",
};

const char* const kBlocks24[] = {
    "minecraft:clay", "minecraft:coarse_dirt",
    "minecraft:dirt", "minecraft:farmland",
    "minecraft:grass_block", "minecraft:moss_block",
    "minecraft:mud", "minecraft:muddy_mangrove_roots",
    "minecraft:mycelium", "minecraft:podzol",
    "minecraft:rooted_dirt",
};

const char* const kBlocks25[] = {
    "minecraft:birch_log", "minecraft:birch_wood",
    "minecraft:stripped_birch_log", "minecraft:stripped_birch_wood",
};

const char* const kBlocks26[] = {
    "minecraft:barrier", "minecraft:bedrock",
};

const char* const kBlocks27[] = {
    "minecraft:acacia_button", "minecraft:bamboo_button",
    "minecraft:birch_button", "minecraft:cherry_button",
    "minecraft:crimson_button", "minecraft:dark_oak_button",
    "minecraft:jungle_button", "minecraft:mangrove_button",
    "minecraft:oak_button", "minecraft:pale_oak_button",
    "minecraft:polished_blackstone_button", "minecraft:spruce_button",
    "minecraft:stone_button", "minecraft:warped_button",
};

const char* const kBlocks28[] = {
    "minecraft:black_concrete_powder", "minecraft:blue_concrete_powder",
    "minecraft:brown_concrete_powder", "minecraft:cyan_concrete_powder",
    "minecraft:gray_concrete_powder", "minecraft:green_concrete_powder",
    "minecraft:light_blue_concrete_powder", "minecraft:light_gray_concrete_powder",
    "minecraft:lime_concrete_powder", "minecraft:magenta_concrete_powder",
    "minecraft:orange_concrete_powder", "minecraft:pink_concrete_powder",
    "minecraft:purple_concrete_powder", "minecraft:red_concrete_powder",
    "minecraft:red_sand", "minecraft:sand",
    "minecraft:suspicious_sand", "minecraft:white_concrete_powder",
    "minecraft:yellow_concrete_powder",
};

const char* const kBlocks29[] = {
    "minecraft:red_sand", "minecraft:sand",
    "minecraft:suspicious_sand",
};

const char* const kBlocks30[] = {
    "minecraft:campfire", "minecraft:soul_campfire",
};

const char* const kBlocks31[] = {
    "minecraft:cave_vines", "minecraft:cave_vines_plant",
    "minecraft:twisting_vines", "minecraft:twisting_vines_plant",
    "minecraft:vine", "minecraft:weeping_vines",
    "minecraft:weeping_vines_plant",
};

const char* const kBlocks32[] = {
    "minecraft:black_candle_cake", "minecraft:blue_candle_cake",
    "minecraft:brown_candle_cake", "minecraft:candle_cake",
    "minecraft:cyan_candle_cake", "minecraft:gray_candle_cake",
    "minecraft:green_candle_cake", "minecraft:light_blue_candle_cake",
    "minecraft:light_gray_candle_cake", "minecraft:lime_candle_cake",
    "minecraft:magenta_candle_cake", "minecraft:orange_candle_cake",
    "minecraft:pink_candle_cake", "minecraft:purple_candle_cake",
    "minecraft:red_candle_cake", "minecraft:white_candle_cake",
    "minecraft:yellow_candle_cake",
};

const char* const kBlocks33[] = {
    "minecraft:black_candle", "minecraft:blue_candle",
    "minecraft:brown_candle", "minecraft:candle",
    "minecraft:cyan_candle", "minecraft:gray_candle",
    "minecraft:green_candle", "minecraft:light_blue_candle",
    "minecraft:light_gray_candle", "minecraft:lime_candle",
    "minecraft:magenta_candle", "minecraft:orange_candle",
    "minecraft:pink_candle", "minecraft:purple_candle",
    "minecraft:red_candle", "minecraft:white_candle",
    "minecraft:yellow_candle",
};

const char* const kBlocks34[] = {
    "minecraft:cauldron", "minecraft:lava_cauldron",
    "minecraft:powder_snow_cauldron", "minecraft:water_cauldron",
};

const char* const kBlocks35[] = {
    "minecraft:cave_vines", "minecraft:cave_vines_plant",
};

const char* const kBlocks36[] = {
    "minecraft:acacia_hanging_sign", "minecraft:bamboo_hanging_sign",
    "minecraft:birch_hanging_sign", "minecraft:cherry_hanging_sign",
    "minecraft:crimson_hanging_sign", "minecraft:dark_oak_hanging_sign",
    "minecraft:jungle_hanging_sign", "minecraft:mangrove_hanging_sign",
    "minecraft:oak_hanging_sign", "minecraft:pale_oak_hanging_sign",
    "minecraft:spruce_hanging_sign", "minecraft:warped_hanging_sign",
};

const char* const kBlocks37[] = {
    "minecraft:copper_chain", "minecraft:exposed_copper_chain",
    "minecraft:iron_chain", "minecraft:oxidized_copper_chain",
    "minecraft:waxed_copper_chain", "minecraft:waxed_exposed_copper_chain",
    "minecraft:waxed_oxidized_copper_chain", "minecraft:waxed_weathered_copper_chain",
    "minecraft:weathered_copper_chain",
};

const char* const kBlocks38[] = {
    "minecraft:cherry_log", "minecraft:cherry_wood",
    "minecraft:stripped_cherry_log", "minecraft:stripped_cherry_wood",
};

const char* const kBlocks39[] = {
    "minecraft:cave_vines", "minecraft:cave_vines_plant",
    "minecraft:ladder", "minecraft:scaffolding",
    "minecraft:twisting_vines", "minecraft:twisting_vines_plant",
    "minecraft:vine", "minecraft:weeping_vines",
    "minecraft:weeping_vines_plant",
};

const char* const kBlocks40[] = {
    "minecraft:coal_ore", "minecraft:deepslate_coal_ore",
};

const char* const kBlocks41[] = {
    "minecraft:black_carpet", "minecraft:blue_carpet",
    "minecraft:brown_carpet", "minecraft:crimson_roots",
    "minecraft:cyan_carpet", "minecraft:gray_carpet",
    "minecraft:green_carpet", "minecraft:light_blue_carpet",
    "minecraft:light_gray_carpet", "minecraft:lime_carpet",
    "minecraft:magenta_carpet", "minecraft:moss_carpet",
    "minecraft:nether_sprouts", "minecraft:orange_carpet",
    "minecraft:pale_moss_carpet", "minecraft:pink_carpet",
    "minecraft:purple_carpet", "minecraft:red_carpet",
    "minecraft:resin_clump", "minecraft:snow",
    "minecraft:warped_roots", "minecraft:white_carpet",
    "minecraft:yellow_carpet",
};

const char* const kBlocks42[] = {
    "minecraft:acacia_leaves", "minecraft:acacia_log",
    "minecraft:acacia_wood", "minecraft:azalea_leaves",
    "minecraft:birch_leaves", "minecraft:birch_log",
    "minecraft:birch_wood", "minecraft:cherry_leaves",
    "minecraft:cherry_log", "minecraft:cherry_wood",
    "minecraft:crimson_hyphae", "minecraft:crimson_stem",
    "minecraft:dark_oak_leaves", "minecraft:dark_oak_log",
    "minecraft:dark_oak_wood", "minecraft:flowering_azalea_leaves",
    "minecraft:jungle_leaves", "minecraft:jungle_log",
    "minecraft:jungle_wood", "minecraft:mangrove_leaves",
    "minecraft:mangrove_log", "minecraft:mangrove_wood",
    "minecraft:nether_wart_block", "minecraft:oak_leaves",
    "minecraft:oak_log", "minecraft:oak_wood",
    "minecraft:pale_oak_leaves", "minecraft:pale_oak_log",
    "minecraft:pale_oak_wood", "minecraft:spruce_leaves",
    "minecraft:spruce_log", "minecraft:spruce_wood",
    "minecraft:stripped_acacia_log", "minecraft:stripped_acacia_wood",
    "minecraft:stripped_birch_log", "minecraft:stripped_birch_wood",
    "minecraft:stripped_cherry_log", "minecraft:stripped_cherry_wood",
    "minecraft:stripped_crimson_hyphae", "minecraft:stripped_crimson_stem",
    "minecraft:stripped_dark_oak_log", "minecraft:stripped_dark_oak_wood",
    "minecraft:stripped_jungle_log", "minecraft:stripped_jungle_wood",
    "minecraft:stripped_mangrove_log", "minecraft:stripped_mangrove_wood",
    "minecraft:stripped_oak_log", "minecraft:stripped_oak_wood",
    "minecraft:stripped_pale_oak_log", "minecraft:stripped_pale_oak_wood",
    "minecraft:stripped_spruce_log", "minecraft:stripped_spruce_wood",
    "minecraft:stripped_warped_hyphae", "minecraft:stripped_warped_stem",
    "minecraft:warped_hyphae", "minecraft:warped_stem",
    "minecraft:warped_wart_block",
};

const char* const kBlocks43[] = {
    "minecraft:black_concrete_powder", "minecraft:blue_concrete_powder",
    "minecraft:brown_concrete_powder", "minecraft:cyan_concrete_powder",
    "minecraft:gray_concrete_powder", "minecraft:green_concrete_powder",
    "minecraft:light_blue_concrete_powder", "minecraft:light_gray_concrete_powder",
    "minecraft:lime_concrete_powder", "minecraft:magenta_concrete_powder",
    "minecraft:orange_concrete_powder", "minecraft:pink_concrete_powder",
    "minecraft:purple_concrete_powder", "minecraft:red_concrete_powder",
    "minecraft:white_concrete_powder", "minecraft:yellow_concrete_powder",
};

const char* const kBlocks44[] = {
    "minecraft:coarse_dirt", "minecraft:dirt",
    "minecraft:rooted_dirt",
};

const char* const kBlocks45[] = {
    "minecraft:copper_block", "minecraft:exposed_copper",
    "minecraft:oxidized_copper", "minecraft:waxed_copper_block",
    "minecraft:waxed_exposed_copper", "minecraft:waxed_oxidized_copper",
    "minecraft:waxed_weathered_copper", "minecraft:weathered_copper",
};

const char* const kBlocks46[] = {
    "minecraft:copper_chest", "minecraft:exposed_copper_chest",
    "minecraft:oxidized_copper_chest", "minecraft:waxed_copper_chest",
    "minecraft:waxed_exposed_copper_chest", "minecraft:waxed_oxidized_copper_chest",
    "minecraft:waxed_weathered_copper_chest", "minecraft:weathered_copper_chest",
};

const char* const kBlocks47[] = {
    "minecraft:copper_golem_statue", "minecraft:exposed_copper_golem_statue",
    "minecraft:oxidized_copper_golem_statue", "minecraft:waxed_copper_golem_statue",
    "minecraft:waxed_exposed_copper_golem_statue", "minecraft:waxed_oxidized_copper_golem_statue",
    "minecraft:waxed_weathered_copper_golem_statue", "minecraft:weathered_copper_golem_statue",
};

const char* const kBlocks48[] = {
    "minecraft:copper_ore", "minecraft:deepslate_copper_ore",
};

const char* const kBlocks49[] = {
    "minecraft:brain_coral_block", "minecraft:bubble_coral_block",
    "minecraft:fire_coral_block", "minecraft:horn_coral_block",
    "minecraft:tube_coral_block",
};

const char* const kBlocks50[] = {
    "minecraft:brain_coral", "minecraft:bubble_coral",
    "minecraft:fire_coral", "minecraft:horn_coral",
    "minecraft:tube_coral",
};

const char* const kBlocks51[] = {
    "minecraft:brain_coral", "minecraft:brain_coral_fan",
    "minecraft:bubble_coral", "minecraft:bubble_coral_fan",
    "minecraft:fire_coral", "minecraft:fire_coral_fan",
    "minecraft:horn_coral", "minecraft:horn_coral_fan",
    "minecraft:tube_coral", "minecraft:tube_coral_fan",
};

const char* const kBlocks52[] = {
    "minecraft:crimson_hyphae", "minecraft:crimson_stem",
    "minecraft:stripped_crimson_hyphae", "minecraft:stripped_crimson_stem",
};

const char* const kBlocks53[] = {
    "minecraft:beetroots", "minecraft:carrots",
    "minecraft:melon_stem", "minecraft:pitcher_crop",
    "minecraft:potatoes", "minecraft:pumpkin_stem",
    "minecraft:torchflower_crop", "minecraft:wheat",
};

const char* const kBlocks54[] = {
    "minecraft:amethyst_block", "minecraft:budding_amethyst",
};

const char* const kBlocks55[] = {
    "minecraft:black_carpet", "minecraft:black_wool",
    "minecraft:blue_carpet", "minecraft:blue_wool",
    "minecraft:brown_carpet", "minecraft:brown_wool",
    "minecraft:cyan_carpet", "minecraft:cyan_wool",
    "minecraft:gray_carpet", "minecraft:gray_wool",
    "minecraft:green_carpet", "minecraft:green_wool",
    "minecraft:light_blue_carpet", "minecraft:light_blue_wool",
    "minecraft:light_gray_carpet", "minecraft:light_gray_wool",
    "minecraft:lime_carpet", "minecraft:lime_wool",
    "minecraft:magenta_carpet", "minecraft:magenta_wool",
    "minecraft:orange_carpet", "minecraft:orange_wool",
    "minecraft:pink_carpet", "minecraft:pink_wool",
    "minecraft:purple_carpet", "minecraft:purple_wool",
    "minecraft:red_carpet", "minecraft:red_wool",
    "minecraft:white_carpet", "minecraft:white_wool",
    "minecraft:yellow_carpet", "minecraft:yellow_wool",
};

const char* const kBlocks56[] = {
    "minecraft:dark_oak_log", "minecraft:dark_oak_wood",
    "minecraft:stripped_dark_oak_log", "minecraft:stripped_dark_oak_wood",
};

const char* const kBlocks57[] = {
    "minecraft:deepslate", "minecraft:tuff",
};

const char* const kBlocks58[] = {
    "minecraft:deepslate_diamond_ore", "minecraft:diamond_ore",
};

const char* const kBlocks59[] = {
    "minecraft:coarse_dirt", "minecraft:dirt",
    "minecraft:grass_block", "minecraft:moss_block",
    "minecraft:mud", "minecraft:muddy_mangrove_roots",
    "minecraft:mycelium", "minecraft:pale_moss_block",
    "minecraft:podzol", "minecraft:rooted_dirt",
};

const char* const kBlocks60[] = {
    "minecraft:bee_nest", "minecraft:beehive",
};

const char* const kBlocks61[] = {
    "minecraft:acacia_door", "minecraft:bamboo_door",
    "minecraft:birch_door", "minecraft:cherry_door",
    "minecraft:copper_door", "minecraft:crimson_door",
    "minecraft:dark_oak_door", "minecraft:exposed_copper_door",
    "minecraft:iron_door", "minecraft:jungle_door",
    "minecraft:mangrove_door", "minecraft:oak_door",
    "minecraft:oxidized_copper_door", "minecraft:pale_oak_door",
    "minecraft:spruce_door", "minecraft:warped_door",
    "minecraft:waxed_copper_door", "minecraft:waxed_exposed_copper_door",
    "minecraft:waxed_oxidized_copper_door", "minecraft:waxed_weathered_copper_door",
    "minecraft:weathered_copper_door",
};

const char* const kBlocks62[] = {
    "minecraft:barrier", "minecraft:bedrock",
    "minecraft:chain_command_block", "minecraft:command_block",
    "minecraft:crying_obsidian", "minecraft:end_gateway",
    "minecraft:end_portal", "minecraft:end_portal_frame",
    "minecraft:end_stone", "minecraft:iron_bars",
    "minecraft:jigsaw", "minecraft:moving_piston",
    "minecraft:obsidian", "minecraft:reinforced_deepslate",
    "minecraft:repeating_command_block", "minecraft:respawn_anchor",
    "minecraft:structure_block", "minecraft:test_block",
    "minecraft:test_instance_block",
};

const char* const kBlocks63[] = {
    "minecraft:fire", "minecraft:light",
    "minecraft:soul_fire",
};

const char* const kBlocks64[] = {
    "minecraft:andesite", "minecraft:deepslate",
    "minecraft:diorite", "minecraft:granite",
    "minecraft:stone", "minecraft:tuff",
};

const char* const kBlocks65[] = {
    "minecraft:andesite", "minecraft:deepslate",
    "minecraft:diorite", "minecraft:granite",
    "minecraft:stone", "minecraft:tuff",
};

const char* const kBlocks66[] = {
    "minecraft:black_terracotta", "minecraft:blue_terracotta",
    "minecraft:brown_terracotta", "minecraft:coarse_dirt",
    "minecraft:cyan_terracotta", "minecraft:dirt",
    "minecraft:farmland", "minecraft:grass_block",
    "minecraft:gray_terracotta", "minecraft:green_terracotta",
    "minecraft:light_blue_terracotta", "minecraft:light_gray_terracotta",
    "minecraft:lime_terracotta", "minecraft:magenta_terracotta",
    "minecraft:moss_block", "minecraft:mud",
    "minecraft:muddy_mangrove_roots", "minecraft:mycelium",
    "minecraft:orange_terracotta", "minecraft:pale_moss_block",
    "minecraft:pink_terracotta", "minecraft:podzol",
    "minecraft:purple_terracotta", "minecraft:red_sand",
    "minecraft:red_terracotta", "minecraft:rooted_dirt",
    "minecraft:sand", "minecraft:suspicious_sand",
    "minecraft:terracotta", "minecraft:white_terracotta",
    "minecraft:yellow_terracotta",
};

const char* const kBlocks67[] = {
    "minecraft:fern", "minecraft:short_dry_grass",
    "minecraft:short_grass", "minecraft:tall_dry_grass",
};

const char* const kBlocks68[] = {
    "minecraft:deepslate_emerald_ore", "minecraft:emerald_ore",
};

const char* const kBlocks69[] = {
    "minecraft:bookshelf",
};

const char* const kBlocks70[] = {
    "minecraft:air", "minecraft:bubble_column",
    "minecraft:bush", "minecraft:cave_air",
    "minecraft:crimson_roots", "minecraft:dead_bush",
    "minecraft:fern", "minecraft:fire",
    "minecraft:glow_lichen", "minecraft:hanging_roots",
    "minecraft:large_fern", "minecraft:lava",
    "minecraft:leaf_litter", "minecraft:light",
    "minecraft:nether_sprouts", "minecraft:resin_clump",
    "minecraft:seagrass", "minecraft:short_dry_grass",
    "minecraft:short_grass", "minecraft:snow",
    "minecraft:soul_fire", "minecraft:structure_void",
    "minecraft:tall_dry_grass", "minecraft:tall_grass",
    "minecraft:tall_seagrass", "minecraft:vine",
    "minecraft:void_air", "minecraft:warped_roots",
    "minecraft:water",
};

const char* const kBlocks71[] = {
    "minecraft:allium", "minecraft:azure_bluet",
    "minecraft:blue_orchid", "minecraft:brown_mushroom",
    "minecraft:cactus", "minecraft:cactus_flower",
    "minecraft:carved_pumpkin", "minecraft:clay",
    "minecraft:closed_eyeblossom", "minecraft:coarse_dirt",
    "minecraft:cornflower", "minecraft:crimson_fungus",
    "minecraft:crimson_nylium", "minecraft:crimson_roots",
    "minecraft:dandelion", "minecraft:dirt",
    "minecraft:grass_block", "minecraft:gravel",
    "minecraft:lily_of_the_valley", "minecraft:melon",
    "minecraft:moss_block", "minecraft:mud",
    "minecraft:muddy_mangrove_roots", "minecraft:mycelium",
    "minecraft:open_eyeblossom", "minecraft:orange_tulip",
    "minecraft:oxeye_daisy", "minecraft:pale_moss_block",
    "minecraft:pink_tulip", "minecraft:podzol",
    "minecraft:poppy", "minecraft:pumpkin",
    "minecraft:red_mushroom", "minecraft:red_sand",
    "minecraft:red_tulip", "minecraft:rooted_dirt",
    "minecraft:sand", "minecraft:tnt",
    "minecraft:torchflower", "minecraft:warped_fungus",
    "minecraft:warped_nylium", "minecraft:warped_roots",
    "minecraft:white_tulip", "minecraft:wither_rose",
};

const char* const kBlocks72[] = {
    "minecraft:cave_vines", "minecraft:cave_vines_plant",
    "minecraft:cobweb", "minecraft:ladder",
    "minecraft:scaffolding", "minecraft:sweet_berry_bush",
    "minecraft:twisting_vines", "minecraft:twisting_vines_plant",
    "minecraft:vine", "minecraft:weeping_vines",
    "minecraft:weeping_vines_plant",
};

const char* const kBlocks73[] = {
    "minecraft:bedrock", "minecraft:chest",
    "minecraft:end_portal_frame", "minecraft:reinforced_deepslate",
    "minecraft:spawner", "minecraft:trial_spawner",
    "minecraft:vault",
};

const char* const kBlocks74[] = {
    "minecraft:acacia_fence_gate", "minecraft:bamboo_fence_gate",
    "minecraft:birch_fence_gate", "minecraft:cherry_fence_gate",
    "minecraft:crimson_fence_gate", "minecraft:dark_oak_fence_gate",
    "minecraft:jungle_fence_gate", "minecraft:mangrove_fence_gate",
    "minecraft:oak_fence_gate", "minecraft:pale_oak_fence_gate",
    "minecraft:spruce_fence_gate", "minecraft:warped_fence_gate",
};

const char* const kBlocks75[] = {
    "minecraft:acacia_fence", "minecraft:bamboo_fence",
    "minecraft:birch_fence", "minecraft:cherry_fence",
    "minecraft:crimson_fence", "minecraft:dark_oak_fence",
    "minecraft:jungle_fence", "minecraft:mangrove_fence",
    "minecraft:nether_brick_fence", "minecraft:oak_fence",
    "minecraft:pale_oak_fence", "minecraft:spruce_fence",
    "minecraft:warped_fence",
};

const char* const kBlocks76[] = {
    "minecraft:fire", "minecraft:soul_fire",
};

const char* const kBlocks77[] = {
    "minecraft:flower_pot", "minecraft:potted_acacia_sapling",
    "minecraft:potted_allium", "minecraft:potted_azalea_bush",
    "minecraft:potted_azure_bluet", "minecraft:potted_bamboo",
    "minecraft:potted_birch_sapling", "minecraft:potted_blue_orchid",
    "minecraft:potted_brown_mushroom", "minecraft:potted_cactus",
    "minecraft:potted_cherry_sapling", "minecraft:potted_closed_eyeblossom",
    "minecraft:potted_cornflower", "minecraft:potted_crimson_fungus",
    "minecraft:potted_crimson_roots", "minecraft:potted_dandelion",
    "minecraft:potted_dark_oak_sapling", "minecraft:potted_dead_bush",
    "minecraft:potted_fern", "minecraft:potted_flowering_azalea_bush",
    "minecraft:potted_jungle_sapling", "minecraft:potted_lily_of_the_valley",
    "minecraft:potted_mangrove_propagule", "minecraft:potted_oak_sapling",
    "minecraft:potted_open_eyeblossom", "minecraft:potted_orange_tulip",
    "minecraft:potted_oxeye_daisy", "minecraft:potted_pale_oak_sapling",
    "minecraft:potted_pink_tulip", "minecraft:potted_poppy",
    "minecraft:potted_red_mushroom", "minecraft:potted_red_tulip",
    "minecraft:potted_spruce_sapling", "minecraft:potted_torchflower",
    "minecraft:potted_warped_fungus", "minecraft:potted_warped_roots",
    "minecraft:potted_white_tulip", "minecraft:potted_wither_rose",
};

const char* const kBlocks78[] = {
    "minecraft:allium", "minecraft:azure_bluet",
    "minecraft:blue_orchid", "minecraft:cactus_flower",
    "minecraft:cherry_leaves", "minecraft:chorus_flower",
    "minecraft:closed_eyeblossom", "minecraft:cornflower",
    "minecraft:dandelion", "minecraft:flowering_azalea",
    "minecraft:flowering_azalea_leaves", "minecraft:lilac",
    "minecraft:lily_of_the_valley", "minecraft:mangrove_propagule",
    "minecraft:open_eyeblossom", "minecraft:orange_tulip",
    "minecraft:oxeye_daisy", "minecraft:peony",
    "minecraft:pink_petals", "minecraft:pink_tulip",
    "minecraft:pitcher_plant", "minecraft:poppy",
    "minecraft:red_tulip", "minecraft:rose_bush",
    "minecraft:spore_blossom", "minecraft:sunflower",
    "minecraft:torchflower", "minecraft:white_tulip",
    "minecraft:wildflowers", "minecraft:wither_rose",
};

const char* const kBlocks79[] = {
    "minecraft:coarse_dirt", "minecraft:grass_block",
    "minecraft:podzol", "minecraft:snow",
    "minecraft:snow_block",
};

const char* const kBlocks80[] = {
    "minecraft:big_dripleaf", "minecraft:lily_pad",
};

const char* const kBlocks81[] = {
    "minecraft:grass_block", "minecraft:mangrove_roots",
    "minecraft:mud", "minecraft:muddy_mangrove_roots",
};

const char* const kBlocks82[] = {
    "minecraft:bedrock", "minecraft:blue_ice",
    "minecraft:ice", "minecraft:lava",
    "minecraft:packed_ice", "minecraft:water",
};

const char* const kBlocks83[] = {
    "minecraft:grass_block", "minecraft:gravel",
    "minecraft:packed_ice", "minecraft:snow",
    "minecraft:snow_block", "minecraft:stone",
};

const char* const kBlocks84[] = {
    "minecraft:deepslate_gold_ore", "minecraft:gold_ore",
    "minecraft:nether_gold_ore",
};

const char* const kBlocks85[] = {
    "minecraft:barrel", "minecraft:black_shulker_box",
    "minecraft:blue_shulker_box", "minecraft:brown_shulker_box",
    "minecraft:chest", "minecraft:copper_chest",
    "minecraft:cyan_shulker_box", "minecraft:deepslate_gold_ore",
    "minecraft:ender_chest", "minecraft:exposed_copper_chest",
    "minecraft:gilded_blackstone", "minecraft:gold_block",
    "minecraft:gold_ore", "minecraft:gray_shulker_box",
    "minecraft:green_shulker_box", "minecraft:light_blue_shulker_box",
    "minecraft:light_gray_shulker_box", "minecraft:lime_shulker_box",
    "minecraft:magenta_shulker_box", "minecraft:nether_gold_ore",
    "minecraft:orange_shulker_box", "minecraft:oxidized_copper_chest",
    "minecraft:pink_shulker_box", "minecraft:purple_shulker_box",
    "minecraft:raw_gold_block", "minecraft:red_shulker_box",
    "minecraft:shulker_box", "minecraft:trapped_chest",
    "minecraft:waxed_copper_chest", "minecraft:waxed_exposed_copper_chest",
    "minecraft:waxed_oxidized_copper_chest", "minecraft:waxed_weathered_copper_chest",
    "minecraft:weathered_copper_chest", "minecraft:white_shulker_box",
    "minecraft:yellow_shulker_box",
};

const char* const kBlocks86[] = {
    "minecraft:cactus", "minecraft:fire",
    "minecraft:magma_block", "minecraft:pointed_dripstone",
    "minecraft:sweet_berry_bush", "minecraft:wither_rose",
};

const char* const kBlocks87[] = {
    "minecraft:nether_portal", "minecraft:potted_warped_fungus",
    "minecraft:respawn_anchor", "minecraft:warped_fungus",
};

const char* const kBlocks88[] = {
    "minecraft:blue_ice", "minecraft:frosted_ice",
    "minecraft:ice", "minecraft:packed_ice",
};

const char* const kBlocks89[] = {
    "minecraft:barrier", "minecraft:black_stained_glass",
    "minecraft:blue_stained_glass", "minecraft:brown_stained_glass",
    "minecraft:cyan_stained_glass", "minecraft:glass",
    "minecraft:gray_stained_glass", "minecraft:green_stained_glass",
    "minecraft:light_blue_stained_glass", "minecraft:light_gray_stained_glass",
    "minecraft:lime_stained_glass", "minecraft:magenta_stained_glass",
    "minecraft:orange_stained_glass", "minecraft:pink_stained_glass",
    "minecraft:purple_stained_glass", "minecraft:red_stained_glass",
    "minecraft:tinted_glass", "minecraft:white_stained_glass",
    "minecraft:yellow_stained_glass",
};

const char* const kBlocks90[] = {
    "minecraft:ancient_debris", "minecraft:crying_obsidian",
    "minecraft:deepslate_diamond_ore", "minecraft:deepslate_emerald_ore",
    "minecraft:deepslate_gold_ore", "minecraft:deepslate_redstone_ore",
    "minecraft:diamond_block", "minecraft:diamond_ore",
    "minecraft:emerald_block", "minecraft:emerald_ore",
    "minecraft:gold_block", "minecraft:gold_ore",
    "minecraft:netherite_block", "minecraft:obsidian",
    "minecraft:raw_gold_block", "minecraft:redstone_ore",
    "minecraft:respawn_anchor",
};

const char* const kBlocks91[] = {
    "minecraft:ancient_debris", "minecraft:chiseled_copper",
    "minecraft:copper_block", "minecraft:copper_bulb",
    "minecraft:copper_chest", "minecraft:copper_grate",
    "minecraft:copper_ore", "minecraft:copper_trapdoor",
    "minecraft:crafter", "minecraft:crying_obsidian",
    "minecraft:cut_copper", "minecraft:cut_copper_slab",
    "minecraft:cut_copper_stairs", "minecraft:deepslate_copper_ore",
    "minecraft:deepslate_diamond_ore", "minecraft:deepslate_emerald_ore",
    "minecraft:deepslate_gold_ore", "minecraft:deepslate_iron_ore",
    "minecraft:deepslate_lapis_ore", "minecraft:deepslate_redstone_ore",
    "minecraft:diamond_block", "minecraft:diamond_ore",
    "minecraft:emerald_block", "minecraft:emerald_ore",
    "minecraft:exposed_chiseled_copper", "minecraft:exposed_copper",
    "minecraft:exposed_copper_bulb", "minecraft:exposed_copper_chest",
    "minecraft:exposed_copper_grate", "minecraft:exposed_copper_trapdoor",
    "minecraft:exposed_cut_copper", "minecraft:exposed_cut_copper_slab",
    "minecraft:exposed_cut_copper_stairs", "minecraft:exposed_lightning_rod",
    "minecraft:gold_block", "minecraft:gold_ore",
    "minecraft:iron_block", "minecraft:iron_ore",
    "minecraft:lapis_block", "minecraft:lapis_ore",
    "minecraft:lightning_rod", "minecraft:netherite_block",
    "minecraft:obsidian", "minecraft:oxidized_chiseled_copper",
    "minecraft:oxidized_copper", "minecraft:oxidized_copper_bulb",
    "minecraft:oxidized_copper_chest", "minecraft:oxidized_copper_grate",
    "minecraft:oxidized_copper_trapdoor", "minecraft:oxidized_cut_copper",
    "minecraft:oxidized_cut_copper_slab", "minecraft:oxidized_cut_copper_stairs",
    "minecraft:oxidized_lightning_rod", "minecraft:raw_copper_block",
    "minecraft:raw_gold_block", "minecraft:raw_iron_block",
    "minecraft:redstone_ore", "minecraft:respawn_anchor",
    "minecraft:waxed_chiseled_copper", "minecraft:waxed_copper_block",
    "minecraft:waxed_copper_bulb", "minecraft:waxed_copper_chest",
    "minecraft:waxed_copper_grate", "minecraft:waxed_copper_trapdoor",
    "minecraft:waxed_cut_copper", "minecraft:waxed_cut_copper_slab",
    "minecraft:waxed_cut_copper_stairs", "minecraft:waxed_exposed_chiseled_copper",
    "minecraft:waxed_exposed_copper", "minecraft:waxed_exposed_copper_bulb",
    "minecraft:waxed_exposed_copper_chest", "minecraft:waxed_exposed_copper_grate",
    "minecraft:waxed_exposed_copper_trapdoor", "minecraft:waxed_exposed_cut_copper",
    "minecraft:waxed_exposed_cut_copper_slab", "minecraft:waxed_exposed_cut_copper_stairs",
    "minecraft:waxed_exposed_lightning_rod", "minecraft:waxed_lightning_rod",
    "minecraft:waxed_oxidized_chiseled_copper", "minecraft:waxed_oxidized_copper",
    "minecraft:waxed_oxidized_copper_bulb", "minecraft:waxed_oxidized_copper_chest",
    "minecraft:waxed_oxidized_copper_grate", "minecraft:waxed_oxidized_copper_trapdoor",
    "minecraft:waxed_oxidized_cut_copper", "minecraft:waxed_oxidized_cut_copper_slab",
    "minecraft:waxed_oxidized_cut_copper_stairs", "minecraft:waxed_oxidized_lightning_rod",
    "minecraft:waxed_weathered_chiseled_copper", "minecraft:waxed_weathered_copper",
    "minecraft:waxed_weathered_copper_bulb", "minecraft:waxed_weathered_copper_chest",
    "minecraft:waxed_weathered_copper_grate", "minecraft:waxed_weathered_copper_trapdoor",
    "minecraft:waxed_weathered_cut_copper", "minecraft:waxed_weathered_cut_copper_slab",
    "minecraft:waxed_weathered_cut_copper_stairs", "minecraft:waxed_weathered_lightning_rod",
    "minecraft:weathered_chiseled_copper", "minecraft:weathered_copper",
    "minecraft:weathered_copper_bulb", "minecraft:weathered_copper_chest",
    "minecraft:weathered_copper_grate", "minecraft:weathered_copper_trapdoor",
    "minecraft:weathered_cut_copper", "minecraft:weathered_cut_copper_slab",
    "minecraft:weathered_cut_copper_stairs", "minecraft:weathered_lightning_rod",
};

const char* const kBlocks92[] = {
    "minecraft:ancient_debris", "minecraft:crying_obsidian",
    "minecraft:netherite_block", "minecraft:obsidian",
    "minecraft:respawn_anchor",
};

const char* const kBlocks93[] = {
    "minecraft:ancient_debris", "minecraft:crying_obsidian",
    "minecraft:deepslate_diamond_ore", "minecraft:deepslate_emerald_ore",
    "minecraft:deepslate_gold_ore", "minecraft:deepslate_redstone_ore",
    "minecraft:diamond_block", "minecraft:diamond_ore",
    "minecraft:emerald_block", "minecraft:emerald_ore",
    "minecraft:gold_block", "minecraft:gold_ore",
    "minecraft:netherite_block", "minecraft:obsidian",
    "minecraft:raw_gold_block", "minecraft:redstone_ore",
    "minecraft:respawn_anchor",
};

const char* const kBlocks94[] = {
    "minecraft:ancient_debris", "minecraft:chiseled_copper",
    "minecraft:copper_block", "minecraft:copper_bulb",
    "minecraft:copper_chest", "minecraft:copper_grate",
    "minecraft:copper_ore", "minecraft:copper_trapdoor",
    "minecraft:crafter", "minecraft:crying_obsidian",
    "minecraft:cut_copper", "minecraft:cut_copper_slab",
    "minecraft:cut_copper_stairs", "minecraft:deepslate_copper_ore",
    "minecraft:deepslate_diamond_ore", "minecraft:deepslate_emerald_ore",
    "minecraft:deepslate_gold_ore", "minecraft:deepslate_iron_ore",
    "minecraft:deepslate_lapis_ore", "minecraft:deepslate_redstone_ore",
    "minecraft:diamond_block", "minecraft:diamond_ore",
    "minecraft:emerald_block", "minecraft:emerald_ore",
    "minecraft:exposed_chiseled_copper", "minecraft:exposed_copper",
    "minecraft:exposed_copper_bulb", "minecraft:exposed_copper_chest",
    "minecraft:exposed_copper_grate", "minecraft:exposed_copper_trapdoor",
    "minecraft:exposed_cut_copper", "minecraft:exposed_cut_copper_slab",
    "minecraft:exposed_cut_copper_stairs", "minecraft:exposed_lightning_rod",
    "minecraft:gold_block", "minecraft:gold_ore",
    "minecraft:iron_block", "minecraft:iron_ore",
    "minecraft:lapis_block", "minecraft:lapis_ore",
    "minecraft:lightning_rod", "minecraft:netherite_block",
    "minecraft:obsidian", "minecraft:oxidized_chiseled_copper",
    "minecraft:oxidized_copper", "minecraft:oxidized_copper_bulb",
    "minecraft:oxidized_copper_chest", "minecraft:oxidized_copper_grate",
    "minecraft:oxidized_copper_trapdoor", "minecraft:oxidized_cut_copper",
    "minecraft:oxidized_cut_copper_slab", "minecraft:oxidized_cut_copper_stairs",
    "minecraft:oxidized_lightning_rod", "minecraft:raw_copper_block",
    "minecraft:raw_gold_block", "minecraft:raw_iron_block",
    "minecraft:redstone_ore", "minecraft:respawn_anchor",
    "minecraft:waxed_chiseled_copper", "minecraft:waxed_copper_block",
    "minecraft:waxed_copper_bulb", "minecraft:waxed_copper_chest",
    "minecraft:waxed_copper_grate", "minecraft:waxed_copper_trapdoor",
    "minecraft:waxed_cut_copper", "minecraft:waxed_cut_copper_slab",
    "minecraft:waxed_cut_copper_stairs", "minecraft:waxed_exposed_chiseled_copper",
    "minecraft:waxed_exposed_copper", "minecraft:waxed_exposed_copper_bulb",
    "minecraft:waxed_exposed_copper_chest", "minecraft:waxed_exposed_copper_grate",
    "minecraft:waxed_exposed_copper_trapdoor", "minecraft:waxed_exposed_cut_copper",
    "minecraft:waxed_exposed_cut_copper_slab", "minecraft:waxed_exposed_cut_copper_stairs",
    "minecraft:waxed_exposed_lightning_rod", "minecraft:waxed_lightning_rod",
    "minecraft:waxed_oxidized_chiseled_copper", "minecraft:waxed_oxidized_copper",
    "minecraft:waxed_oxidized_copper_bulb", "minecraft:waxed_oxidized_copper_chest",
    "minecraft:waxed_oxidized_copper_grate", "minecraft:waxed_oxidized_copper_trapdoor",
    "minecraft:waxed_oxidized_cut_copper", "minecraft:waxed_oxidized_cut_copper_slab",
    "minecraft:waxed_oxidized_cut_copper_stairs", "minecraft:waxed_oxidized_lightning_rod",
    "minecraft:waxed_weathered_chiseled_copper", "minecraft:waxed_weathered_copper",
    "minecraft:waxed_weathered_copper_bulb", "minecraft:waxed_weathered_copper_chest",
    "minecraft:waxed_weathered_copper_grate", "minecraft:waxed_weathered_copper_trapdoor",
    "minecraft:waxed_weathered_cut_copper", "minecraft:waxed_weathered_cut_copper_slab",
    "minecraft:waxed_weathered_cut_copper_stairs", "minecraft:waxed_weathered_lightning_rod",
    "minecraft:weathered_chiseled_copper", "minecraft:weathered_copper",
    "minecraft:weathered_copper_bulb", "minecraft:weathered_copper_chest",
    "minecraft:weathered_copper_grate", "minecraft:weathered_copper_trapdoor",
    "minecraft:weathered_cut_copper", "minecraft:weathered_cut_copper_slab",
    "minecraft:weathered_cut_copper_stairs", "minecraft:weathered_lightning_rod",
};

const char* const kBlocks95[] = {
    "minecraft:bedrock", "minecraft:magma_block",
    "minecraft:netherrack",
};

const char* const kBlocks96[] = {
    "minecraft:magma_block", "minecraft:netherrack",
};

const char* const kBlocks97[] = {
    "minecraft:magma_block", "minecraft:netherrack",
};

const char* const kBlocks98[] = {
    "minecraft:glow_lichen", "minecraft:leaf_litter",
    "minecraft:lily_pad", "minecraft:pink_petals",
    "minecraft:powder_snow", "minecraft:sculk_vein",
    "minecraft:small_amethyst_bud", "minecraft:wildflowers",
};

const char* const kBlocks99[] = {
    "minecraft:end_gateway", "minecraft:end_portal",
};

const char* const kBlocks100[] = {
    "minecraft:deepslate_iron_ore", "minecraft:iron_ore",
};

const char* const kBlocks101[] = {
    "minecraft:jungle_log", "minecraft:jungle_wood",
    "minecraft:stripped_jungle_log", "minecraft:stripped_jungle_wood",
};

const char* const kBlocks102[] = {
    "minecraft:copper_lantern", "minecraft:exposed_copper_lantern",
    "minecraft:lantern", "minecraft:oxidized_copper_lantern",
    "minecraft:soul_lantern", "minecraft:waxed_copper_lantern",
    "minecraft:waxed_exposed_copper_lantern", "minecraft:waxed_oxidized_copper_lantern",
    "minecraft:waxed_weathered_copper_lantern", "minecraft:weathered_copper_lantern",
};

const char* const kBlocks103[] = {
    "minecraft:deepslate_lapis_ore", "minecraft:lapis_ore",
};

const char* const kBlocks104[] = {
    "minecraft:acacia_leaves", "minecraft:acacia_log",
    "minecraft:acacia_wood", "minecraft:azalea_leaves",
    "minecraft:bedrock", "minecraft:birch_leaves",
    "minecraft:birch_log", "minecraft:birch_wood",
    "minecraft:cherry_leaves", "minecraft:cherry_log",
    "minecraft:cherry_wood", "minecraft:chest",
    "minecraft:crimson_hyphae", "minecraft:crimson_stem",
    "minecraft:dark_oak_leaves", "minecraft:dark_oak_log",
    "minecraft:dark_oak_wood", "minecraft:end_portal_frame",
    "minecraft:flowering_azalea_leaves", "minecraft:jungle_leaves",
    "minecraft:jungle_log", "minecraft:jungle_wood",
    "minecraft:mangrove_leaves", "minecraft:mangrove_log",
    "minecraft:mangrove_wood", "minecraft:oak_leaves",
    "minecraft:oak_log", "minecraft:oak_wood",
    "minecraft:pale_oak_leaves", "minecraft:pale_oak_log",
    "minecraft:pale_oak_wood", "minecraft:reinforced_deepslate",
    "minecraft:spawner", "minecraft:spruce_leaves",
    "minecraft:spruce_log", "minecraft:spruce_wood",
    "minecraft:stripped_acacia_log", "minecraft:stripped_acacia_wood",
    "minecraft:stripped_birch_log", "minecraft:stripped_birch_wood",
    "minecraft:stripped_cherry_log", "minecraft:stripped_cherry_wood",
    "minecraft:stripped_crimson_hyphae", "minecraft:stripped_crimson_stem",
    "minecraft:stripped_dark_oak_log", "minecraft:stripped_dark_oak_wood",
    "minecraft:stripped_jungle_log", "minecraft:stripped_jungle_wood",
    "minecraft:stripped_mangrove_log", "minecraft:stripped_mangrove_wood",
    "minecraft:stripped_oak_log", "minecraft:stripped_oak_wood",
    "minecraft:stripped_pale_oak_log", "minecraft:stripped_pale_oak_wood",
    "minecraft:stripped_spruce_log", "minecraft:stripped_spruce_wood",
    "minecraft:stripped_warped_hyphae", "minecraft:stripped_warped_stem",
    "minecraft:trial_spawner", "minecraft:vault",
    "minecraft:warped_hyphae", "minecraft:warped_stem",
};

const char* const kBlocks105[] = {
    "minecraft:acacia_leaves", "minecraft:azalea_leaves",
    "minecraft:birch_leaves", "minecraft:cherry_leaves",
    "minecraft:dark_oak_leaves", "minecraft:flowering_azalea_leaves",
    "minecraft:jungle_leaves", "minecraft:mangrove_leaves",
    "minecraft:oak_leaves", "minecraft:pale_oak_leaves",
    "minecraft:spruce_leaves",
};

const char* const kBlocks106[] = {
    "minecraft:exposed_lightning_rod", "minecraft:lightning_rod",
    "minecraft:oxidized_lightning_rod", "minecraft:waxed_exposed_lightning_rod",
    "minecraft:waxed_lightning_rod", "minecraft:waxed_oxidized_lightning_rod",
    "minecraft:waxed_weathered_lightning_rod", "minecraft:weathered_lightning_rod",
};

const char* const kBlocks107[] = {
    "minecraft:acacia_log", "minecraft:acacia_wood",
    "minecraft:birch_log", "minecraft:birch_wood",
    "minecraft:cherry_log", "minecraft:cherry_wood",
    "minecraft:crimson_hyphae", "minecraft:crimson_stem",
    "minecraft:dark_oak_log", "minecraft:dark_oak_wood",
    "minecraft:jungle_log", "minecraft:jungle_wood",
    "minecraft:mangrove_log", "minecraft:mangrove_wood",
    "minecraft:oak_log", "minecraft:oak_wood",
    "minecraft:pale_oak_log", "minecraft:pale_oak_wood",
    "minecraft:spruce_log", "minecraft:spruce_wood",
    "minecraft:stripped_acacia_log", "minecraft:stripped_acacia_wood",
    "minecraft:stripped_birch_log", "minecraft:stripped_birch_wood",
    "minecraft:stripped_cherry_log", "minecraft:stripped_cherry_wood",
    "minecraft:stripped_crimson_hyphae", "minecraft:stripped_crimson_stem",
    "minecraft:stripped_dark_oak_log", "minecraft:stripped_dark_oak_wood",
    "minecraft:stripped_jungle_log", "minecraft:stripped_jungle_wood",
    "minecraft:stripped_mangrove_log", "minecraft:stripped_mangrove_wood",
    "minecraft:stripped_oak_log", "minecraft:stripped_oak_wood",
    "minecraft:stripped_pale_oak_log", "minecraft:stripped_pale_oak_wood",
    "minecraft:stripped_spruce_log", "minecraft:stripped_spruce_wood",
    "minecraft:stripped_warped_hyphae", "minecraft:stripped_warped_stem",
    "minecraft:warped_hyphae", "minecraft:warped_stem",
};

const char* const kBlocks108[] = {
    "minecraft:acacia_log", "minecraft:acacia_wood",
    "minecraft:birch_log", "minecraft:birch_wood",
    "minecraft:cherry_log", "minecraft:cherry_wood",
    "minecraft:dark_oak_log", "minecraft:dark_oak_wood",
    "minecraft:jungle_log", "minecraft:jungle_wood",
    "minecraft:mangrove_log", "minecraft:mangrove_wood",
    "minecraft:oak_log", "minecraft:oak_wood",
    "minecraft:pale_oak_log", "minecraft:pale_oak_wood",
    "minecraft:spruce_log", "minecraft:spruce_wood",
    "minecraft:stripped_acacia_log", "minecraft:stripped_acacia_wood",
    "minecraft:stripped_birch_log", "minecraft:stripped_birch_wood",
    "minecraft:stripped_cherry_log", "minecraft:stripped_cherry_wood",
    "minecraft:stripped_dark_oak_log", "minecraft:stripped_dark_oak_wood",
    "minecraft:stripped_jungle_log", "minecraft:stripped_jungle_wood",
    "minecraft:stripped_mangrove_log", "minecraft:stripped_mangrove_wood",
    "minecraft:stripped_oak_log", "minecraft:stripped_oak_wood",
    "minecraft:stripped_pale_oak_log", "minecraft:stripped_pale_oak_wood",
    "minecraft:stripped_spruce_log", "minecraft:stripped_spruce_wood",
};

const char* const kBlocks109[] = {
    "minecraft:andesite", "minecraft:cave_vines",
    "minecraft:cave_vines_plant", "minecraft:clay",
    "minecraft:coarse_dirt", "minecraft:deepslate",
    "minecraft:diorite", "minecraft:dirt",
    "minecraft:granite", "minecraft:grass_block",
    "minecraft:gravel", "minecraft:moss_block",
    "minecraft:mud", "minecraft:muddy_mangrove_roots",
    "minecraft:mycelium", "minecraft:pale_moss_block",
    "minecraft:podzol", "minecraft:rooted_dirt",
    "minecraft:sand", "minecraft:stone",
    "minecraft:tuff",
};

const char* const kBlocks110[] = {
    "minecraft:attached_melon_stem", "minecraft:attached_pumpkin_stem",
    "minecraft:beetroots", "minecraft:carrots",
    "minecraft:melon_stem", "minecraft:pitcher_crop",
    "minecraft:potatoes", "minecraft:pumpkin_stem",
    "minecraft:torchflower", "minecraft:torchflower_crop",
    "minecraft:wheat",
};

const char* const kBlocks111[] = {
    "minecraft:mangrove_log", "minecraft:mangrove_wood",
    "minecraft:stripped_mangrove_log", "minecraft:stripped_mangrove_wood",
};

const char* const kBlocks112[] = {
    "minecraft:mangrove_leaves", "minecraft:mangrove_log",
    "minecraft:mangrove_propagule", "minecraft:mangrove_roots",
    "minecraft:moss_carpet", "minecraft:mud",
    "minecraft:muddy_mangrove_roots", "minecraft:vine",
};

const char* const kBlocks113[] = {
    "minecraft:mangrove_propagule", "minecraft:mangrove_roots",
    "minecraft:moss_carpet", "minecraft:mud",
    "minecraft:muddy_mangrove_roots", "minecraft:snow",
    "minecraft:vine",
};

const char* const kBlocks114[] = {
    "minecraft:acacia_button", "minecraft:acacia_door",
    "minecraft:acacia_fence", "minecraft:acacia_fence_gate",
    "minecraft:acacia_hanging_sign", "minecraft:acacia_log",
    "minecraft:acacia_planks", "minecraft:acacia_pressure_plate",
    "minecraft:acacia_shelf", "minecraft:acacia_sign",
    "minecraft:acacia_slab", "minecraft:acacia_stairs",
    "minecraft:acacia_trapdoor", "minecraft:acacia_wall_hanging_sign",
    "minecraft:acacia_wall_sign", "minecraft:acacia_wood",
    "minecraft:bamboo", "minecraft:bamboo_block",
    "minecraft:bamboo_button", "minecraft:bamboo_door",
    "minecraft:bamboo_fence", "minecraft:bamboo_fence_gate",
    "minecraft:bamboo_hanging_sign", "minecraft:bamboo_mosaic",
    "minecraft:bamboo_mosaic_slab", "minecraft:bamboo_mosaic_stairs",
    "minecraft:bamboo_planks", "minecraft:bamboo_pressure_plate",
    "minecraft:bamboo_shelf", "minecraft:bamboo_sign",
    "minecraft:bamboo_slab", "minecraft:bamboo_stairs",
    "minecraft:bamboo_trapdoor", "minecraft:bamboo_wall_hanging_sign",
    "minecraft:bamboo_wall_sign", "minecraft:barrel",
    "minecraft:bee_nest", "minecraft:beehive",
    "minecraft:big_dripleaf", "minecraft:big_dripleaf_stem",
    "minecraft:birch_button", "minecraft:birch_door",
    "minecraft:birch_fence", "minecraft:birch_fence_gate",
    "minecraft:birch_hanging_sign", "minecraft:birch_log",
    "minecraft:birch_planks", "minecraft:birch_pressure_plate",
    "minecraft:birch_shelf", "minecraft:birch_sign",
    "minecraft:birch_slab", "minecraft:birch_stairs",
    "minecraft:birch_trapdoor", "minecraft:birch_wall_hanging_sign",
    "minecraft:birch_wall_sign", "minecraft:birch_wood",
    "minecraft:black_banner", "minecraft:black_wall_banner",
    "minecraft:blue_banner", "minecraft:blue_wall_banner",
    "minecraft:bookshelf", "minecraft:brown_banner",
    "minecraft:brown_mushroom_block", "minecraft:brown_wall_banner",
    "minecraft:campfire", "minecraft:cartography_table",
    "minecraft:carved_pumpkin", "minecraft:cherry_button",
    "minecraft:cherry_door", "minecraft:cherry_fence",
    "minecraft:cherry_fence_gate", "minecraft:cherry_hanging_sign",
    "minecraft:cherry_log", "minecraft:cherry_planks",
    "minecraft:cherry_pressure_plate", "minecraft:cherry_shelf",
    "minecraft:cherry_sign", "minecraft:cherry_slab",
    "minecraft:cherry_stairs", "minecraft:cherry_trapdoor",
    "minecraft:cherry_wall_hanging_sign", "minecraft:cherry_wall_sign",
    "minecraft:cherry_wood", "minecraft:chest",
    "minecraft:chiseled_bookshelf", "minecraft:chorus_flower",
    "minecraft:chorus_plant", "minecraft:cocoa",
    "minecraft:composter", "minecraft:crafting_table",
    "minecraft:creaking_heart", "minecraft:crimson_button",
    "minecraft:crimson_door", "minecraft:crimson_fence",
    "minecraft:crimson_fence_gate", "minecraft:crimson_hanging_sign",
    "minecraft:crimson_hyphae", "minecraft:crimson_planks",
    "minecraft:crimson_pressure_plate", "minecraft:crimson_shelf",
    "minecraft:crimson_sign", "minecraft:crimson_slab",
    "minecraft:crimson_stairs", "minecraft:crimson_stem",
    "minecraft:crimson_trapdoor", "minecraft:crimson_wall_hanging_sign",
    "minecraft:crimson_wall_sign", "minecraft:cyan_banner",
    "minecraft:cyan_wall_banner", "minecraft:dark_oak_button",
    "minecraft:dark_oak_door", "minecraft:dark_oak_fence",
    "minecraft:dark_oak_fence_gate", "minecraft:dark_oak_hanging_sign",
    "minecraft:dark_oak_log", "minecraft:dark_oak_planks",
    "minecraft:dark_oak_pressure_plate", "minecraft:dark_oak_shelf",
    "minecraft:dark_oak_sign", "minecraft:dark_oak_slab",
    "minecraft:dark_oak_stairs", "minecraft:dark_oak_trapdoor",
    "minecraft:dark_oak_wall_hanging_sign", "minecraft:dark_oak_wall_sign",
    "minecraft:dark_oak_wood", "minecraft:daylight_detector",
    "minecraft:fletching_table", "minecraft:glow_lichen",
    "minecraft:gray_banner", "minecraft:gray_wall_banner",
    "minecraft:green_banner", "minecraft:green_wall_banner",
    "minecraft:jack_o_lantern", "minecraft:jukebox",
    "minecraft:jungle_button", "minecraft:jungle_door",
    "minecraft:jungle_fence", "minecraft:jungle_fence_gate",
    "minecraft:jungle_hanging_sign", "minecraft:jungle_log",
    "minecraft:jungle_planks", "minecraft:jungle_pressure_plate",
    "minecraft:jungle_shelf", "minecraft:jungle_sign",
    "minecraft:jungle_slab", "minecraft:jungle_stairs",
    "minecraft:jungle_trapdoor", "minecraft:jungle_wall_hanging_sign",
    "minecraft:jungle_wall_sign", "minecraft:jungle_wood",
    "minecraft:ladder", "minecraft:lectern",
    "minecraft:light_blue_banner", "minecraft:light_blue_wall_banner",
    "minecraft:light_gray_banner", "minecraft:light_gray_wall_banner",
    "minecraft:lime_banner", "minecraft:lime_wall_banner",
    "minecraft:loom", "minecraft:magenta_banner",
    "minecraft:magenta_wall_banner", "minecraft:mangrove_button",
    "minecraft:mangrove_door", "minecraft:mangrove_fence",
    "minecraft:mangrove_fence_gate", "minecraft:mangrove_hanging_sign",
    "minecraft:mangrove_log", "minecraft:mangrove_planks",
    "minecraft:mangrove_pressure_plate", "minecraft:mangrove_roots",
    "minecraft:mangrove_shelf", "minecraft:mangrove_sign",
    "minecraft:mangrove_slab", "minecraft:mangrove_stairs",
    "minecraft:mangrove_trapdoor", "minecraft:mangrove_wall_hanging_sign",
    "minecraft:mangrove_wall_sign", "minecraft:mangrove_wood",
    "minecraft:melon", "minecraft:mushroom_stem",
    "minecraft:note_block", "minecraft:oak_button",
    "minecraft:oak_door", "minecraft:oak_fence",
    "minecraft:oak_fence_gate", "minecraft:oak_hanging_sign",
    "minecraft:oak_log", "minecraft:oak_planks",
    "minecraft:oak_pressure_plate", "minecraft:oak_shelf",
    "minecraft:oak_sign", "minecraft:oak_slab",
    "minecraft:oak_stairs", "minecraft:oak_trapdoor",
    "minecraft:oak_wall_hanging_sign", "minecraft:oak_wall_sign",
    "minecraft:oak_wood", "minecraft:orange_banner",
    "minecraft:orange_wall_banner", "minecraft:pale_oak_button",
    "minecraft:pale_oak_door", "minecraft:pale_oak_fence",
    "minecraft:pale_oak_fence_gate", "minecraft:pale_oak_hanging_sign",
    "minecraft:pale_oak_log", "minecraft:pale_oak_planks",
    "minecraft:pale_oak_pressure_plate", "minecraft:pale_oak_shelf",
    "minecraft:pale_oak_sign", "minecraft:pale_oak_slab",
    "minecraft:pale_oak_stairs", "minecraft:pale_oak_trapdoor",
    "minecraft:pale_oak_wall_hanging_sign", "minecraft:pale_oak_wall_sign",
    "minecraft:pale_oak_wood", "minecraft:pink_banner",
    "minecraft:pink_wall_banner", "minecraft:pumpkin",
    "minecraft:purple_banner", "minecraft:purple_wall_banner",
    "minecraft:red_banner", "minecraft:red_mushroom_block",
    "minecraft:red_wall_banner", "minecraft:smithing_table",
    "minecraft:soul_campfire", "minecraft:spruce_button",
    "minecraft:spruce_door", "minecraft:spruce_fence",
    "minecraft:spruce_fence_gate", "minecraft:spruce_hanging_sign",
    "minecraft:spruce_log", "minecraft:spruce_planks",
    "minecraft:spruce_pressure_plate", "minecraft:spruce_shelf",
    "minecraft:spruce_sign", "minecraft:spruce_slab",
    "minecraft:spruce_stairs", "minecraft:spruce_trapdoor",
    "minecraft:spruce_wall_hanging_sign", "minecraft:spruce_wall_sign",
    "minecraft:spruce_wood", "minecraft:stripped_acacia_log",
    "minecraft:stripped_acacia_wood", "minecraft:stripped_bamboo_block",
    "minecraft:stripped_birch_log", "minecraft:stripped_birch_wood",
    "minecraft:stripped_cherry_log", "minecraft:stripped_cherry_wood",
    "minecraft:stripped_crimson_hyphae", "minecraft:stripped_crimson_stem",
    "minecraft:stripped_dark_oak_log", "minecraft:stripped_dark_oak_wood",
    "minecraft:stripped_jungle_log", "minecraft:stripped_jungle_wood",
    "minecraft:stripped_mangrove_log", "minecraft:stripped_mangrove_wood",
    "minecraft:stripped_oak_log", "minecraft:stripped_oak_wood",
    "minecraft:stripped_pale_oak_log", "minecraft:stripped_pale_oak_wood",
    "minecraft:stripped_spruce_log", "minecraft:stripped_spruce_wood",
    "minecraft:stripped_warped_hyphae", "minecraft:stripped_warped_stem",
    "minecraft:trapped_chest", "minecraft:vine",
    "minecraft:warped_button", "minecraft:warped_door",
    "minecraft:warped_fence", "minecraft:warped_fence_gate",
    "minecraft:warped_hanging_sign", "minecraft:warped_hyphae",
    "minecraft:warped_planks", "minecraft:warped_pressure_plate",
    "minecraft:warped_shelf", "minecraft:warped_sign",
    "minecraft:warped_slab", "minecraft:warped_stairs",
    "minecraft:warped_stem", "minecraft:warped_trapdoor",
    "minecraft:warped_wall_hanging_sign", "minecraft:warped_wall_sign",
    "minecraft:white_banner", "minecraft:white_wall_banner",
    "minecraft:yellow_banner", "minecraft:yellow_wall_banner",
};

const char* const kBlocks115[] = {
    "minecraft:acacia_leaves", "minecraft:azalea_leaves",
    "minecraft:birch_leaves", "minecraft:calibrated_sculk_sensor",
    "minecraft:cherry_leaves", "minecraft:dark_oak_leaves",
    "minecraft:dried_kelp_block", "minecraft:flowering_azalea_leaves",
    "minecraft:hay_block", "minecraft:jungle_leaves",
    "minecraft:mangrove_leaves", "minecraft:moss_block",
    "minecraft:moss_carpet", "minecraft:nether_wart_block",
    "minecraft:oak_leaves", "minecraft:pale_moss_block",
    "minecraft:pale_moss_carpet", "minecraft:pale_oak_leaves",
    "minecraft:sculk", "minecraft:sculk_catalyst",
    "minecraft:sculk_sensor", "minecraft:sculk_shrieker",
    "minecraft:sculk_vein", "minecraft:shroomlight",
    "minecraft:sponge", "minecraft:spruce_leaves",
    "minecraft:target", "minecraft:warped_wart_block",
    "minecraft:wet_sponge",
};

const char* const kBlocks116[] = {
    "minecraft:activator_rail", "minecraft:amethyst_block",
    "minecraft:amethyst_cluster", "minecraft:ancient_debris",
    "minecraft:andesite", "minecraft:andesite_slab",
    "minecraft:andesite_stairs", "minecraft:andesite_wall",
    "minecraft:anvil", "minecraft:basalt",
    "minecraft:bell", "minecraft:black_concrete",
    "minecraft:black_glazed_terracotta", "minecraft:black_shulker_box",
    "minecraft:black_terracotta", "minecraft:blackstone",
    "minecraft:blackstone_slab", "minecraft:blackstone_stairs",
    "minecraft:blackstone_wall", "minecraft:blast_furnace",
    "minecraft:blue_concrete", "minecraft:blue_glazed_terracotta",
    "minecraft:blue_ice", "minecraft:blue_shulker_box",
    "minecraft:blue_terracotta", "minecraft:bone_block",
    "minecraft:brain_coral_block", "minecraft:brewing_stand",
    "minecraft:brick_slab", "minecraft:brick_stairs",
    "minecraft:brick_wall", "minecraft:bricks",
    "minecraft:brown_concrete", "minecraft:brown_glazed_terracotta",
    "minecraft:brown_shulker_box", "minecraft:brown_terracotta",
    "minecraft:bubble_coral_block", "minecraft:budding_amethyst",
    "minecraft:calcite", "minecraft:cauldron",
    "minecraft:chipped_anvil", "minecraft:chiseled_copper",
    "minecraft:chiseled_deepslate", "minecraft:chiseled_nether_bricks",
    "minecraft:chiseled_polished_blackstone", "minecraft:chiseled_quartz_block",
    "minecraft:chiseled_red_sandstone", "minecraft:chiseled_resin_bricks",
    "minecraft:chiseled_sandstone", "minecraft:chiseled_stone_bricks",
    "minecraft:chiseled_tuff", "minecraft:chiseled_tuff_bricks",
    "minecraft:coal_block", "minecraft:coal_ore",
    "minecraft:cobbled_deepslate", "minecraft:cobbled_deepslate_slab",
    "minecraft:cobbled_deepslate_stairs", "minecraft:cobbled_deepslate_wall",
    "minecraft:cobblestone", "minecraft:cobblestone_slab",
    "minecraft:cobblestone_stairs", "minecraft:cobblestone_wall",
    "minecraft:conduit", "minecraft:copper_bars",
    "minecraft:copper_block", "minecraft:copper_bulb",
    "minecraft:copper_chain", "minecraft:copper_chest",
    "minecraft:copper_door", "minecraft:copper_golem_statue",
    "minecraft:copper_grate", "minecraft:copper_lantern",
    "minecraft:copper_ore", "minecraft:copper_trapdoor",
    "minecraft:cracked_deepslate_bricks", "minecraft:cracked_deepslate_tiles",
    "minecraft:cracked_nether_bricks", "minecraft:cracked_polished_blackstone_bricks",
    "minecraft:cracked_stone_bricks", "minecraft:crafter",
    "minecraft:crimson_nylium", "minecraft:crying_obsidian",
    "minecraft:cut_copper", "minecraft:cut_copper_slab",
    "minecraft:cut_copper_stairs", "minecraft:cut_red_sandstone",
    "minecraft:cut_red_sandstone_slab", "minecraft:cut_sandstone",
    "minecraft:cut_sandstone_slab", "minecraft:cyan_concrete",
    "minecraft:cyan_glazed_terracotta", "minecraft:cyan_shulker_box",
    "minecraft:cyan_terracotta", "minecraft:damaged_anvil",
    "minecraft:dark_prismarine", "minecraft:dark_prismarine_slab",
    "minecraft:dark_prismarine_stairs", "minecraft:dead_brain_coral",
    "minecraft:dead_brain_coral_block", "minecraft:dead_brain_coral_fan",
    "minecraft:dead_brain_coral_wall_fan", "minecraft:dead_bubble_coral",
    "minecraft:dead_bubble_coral_block", "minecraft:dead_bubble_coral_fan",
    "minecraft:dead_bubble_coral_wall_fan", "minecraft:dead_fire_coral",
    "minecraft:dead_fire_coral_block", "minecraft:dead_fire_coral_fan",
    "minecraft:dead_fire_coral_wall_fan", "minecraft:dead_horn_coral",
    "minecraft:dead_horn_coral_block", "minecraft:dead_horn_coral_fan",
    "minecraft:dead_horn_coral_wall_fan", "minecraft:dead_tube_coral",
    "minecraft:dead_tube_coral_block", "minecraft:dead_tube_coral_fan",
    "minecraft:dead_tube_coral_wall_fan", "minecraft:deepslate",
    "minecraft:deepslate_brick_slab", "minecraft:deepslate_brick_stairs",
    "minecraft:deepslate_brick_wall", "minecraft:deepslate_bricks",
    "minecraft:deepslate_coal_ore", "minecraft:deepslate_copper_ore",
    "minecraft:deepslate_diamond_ore", "minecraft:deepslate_emerald_ore",
    "minecraft:deepslate_gold_ore", "minecraft:deepslate_iron_ore",
    "minecraft:deepslate_lapis_ore", "minecraft:deepslate_redstone_ore",
    "minecraft:deepslate_tile_slab", "minecraft:deepslate_tile_stairs",
    "minecraft:deepslate_tile_wall", "minecraft:deepslate_tiles",
    "minecraft:detector_rail", "minecraft:diamond_block",
    "minecraft:diamond_ore", "minecraft:diorite",
    "minecraft:diorite_slab", "minecraft:diorite_stairs",
    "minecraft:diorite_wall", "minecraft:dispenser",
    "minecraft:dripstone_block", "minecraft:dropper",
    "minecraft:emerald_block", "minecraft:emerald_ore",
    "minecraft:enchanting_table", "minecraft:end_stone",
    "minecraft:end_stone_brick_slab", "minecraft:end_stone_brick_stairs",
    "minecraft:end_stone_brick_wall", "minecraft:end_stone_bricks",
    "minecraft:ender_chest", "minecraft:exposed_chiseled_copper",
    "minecraft:exposed_copper", "minecraft:exposed_copper_bars",
    "minecraft:exposed_copper_bulb", "minecraft:exposed_copper_chain",
    "minecraft:exposed_copper_chest", "minecraft:exposed_copper_door",
    "minecraft:exposed_copper_golem_statue", "minecraft:exposed_copper_grate",
    "minecraft:exposed_copper_lantern", "minecraft:exposed_copper_trapdoor",
    "minecraft:exposed_cut_copper", "minecraft:exposed_cut_copper_slab",
    "minecraft:exposed_cut_copper_stairs", "minecraft:exposed_lightning_rod",
    "minecraft:fire_coral_block", "minecraft:furnace",
    "minecraft:gilded_blackstone", "minecraft:gold_block",
    "minecraft:gold_ore", "minecraft:granite",
    "minecraft:granite_slab", "minecraft:granite_stairs",
    "minecraft:granite_wall", "minecraft:gray_concrete",
    "minecraft:gray_glazed_terracotta", "minecraft:gray_shulker_box",
    "minecraft:gray_terracotta", "minecraft:green_concrete",
    "minecraft:green_glazed_terracotta", "minecraft:green_shulker_box",
    "minecraft:green_terracotta", "minecraft:grindstone",
    "minecraft:heavy_core", "minecraft:heavy_weighted_pressure_plate",
    "minecraft:hopper", "minecraft:horn_coral_block",
    "minecraft:ice", "minecraft:infested_chiseled_stone_bricks",
    "minecraft:infested_cobblestone", "minecraft:infested_cracked_stone_bricks",
    "minecraft:infested_deepslate", "minecraft:infested_mossy_stone_bricks",
    "minecraft:infested_stone", "minecraft:infested_stone_bricks",
    "minecraft:iron_bars", "minecraft:iron_block",
    "minecraft:iron_chain", "minecraft:iron_door",
    "minecraft:iron_ore", "minecraft:iron_trapdoor",
    "minecraft:lantern", "minecraft:lapis_block",
    "minecraft:lapis_ore", "minecraft:large_amethyst_bud",
    "minecraft:lava_cauldron", "minecraft:light_blue_concrete",
    "minecraft:light_blue_glazed_terracotta", "minecraft:light_blue_shulker_box",
    "minecraft:light_blue_terracotta", "minecraft:light_gray_concrete",
    "minecraft:light_gray_glazed_terracotta", "minecraft:light_gray_shulker_box",
    "minecraft:light_gray_terracotta", "minecraft:light_weighted_pressure_plate",
    "minecraft:lightning_rod", "minecraft:lime_concrete",
    "minecraft:lime_glazed_terracotta", "minecraft:lime_shulker_box",
    "minecraft:lime_terracotta", "minecraft:lodestone",
    "minecraft:magenta_concrete", "minecraft:magenta_glazed_terracotta",
    "minecraft:magenta_shulker_box", "minecraft:magenta_terracotta",
    "minecraft:magma_block", "minecraft:medium_amethyst_bud",
    "minecraft:mossy_cobblestone", "minecraft:mossy_cobblestone_slab",
    "minecraft:mossy_cobblestone_stairs", "minecraft:mossy_cobblestone_wall",
    "minecraft:mossy_stone_brick_slab", "minecraft:mossy_stone_brick_stairs",
    "minecraft:mossy_stone_brick_wall", "minecraft:mossy_stone_bricks",
    "minecraft:mud_brick_slab", "minecraft:mud_brick_stairs",
    "minecraft:mud_brick_wall", "minecraft:mud_bricks",
    "minecraft:nether_brick_fence", "minecraft:nether_brick_slab",
    "minecraft:nether_brick_stairs", "minecraft:nether_brick_wall",
    "minecraft:nether_bricks", "minecraft:nether_gold_ore",
    "minecraft:nether_quartz_ore", "minecraft:netherite_block",
    "minecraft:netherrack", "minecraft:observer",
    "minecraft:obsidian", "minecraft:orange_concrete",
    "minecraft:orange_glazed_terracotta", "minecraft:orange_shulker_box",
    "minecraft:orange_terracotta", "minecraft:oxidized_chiseled_copper",
    "minecraft:oxidized_copper", "minecraft:oxidized_copper_bars",
    "minecraft:oxidized_copper_bulb", "minecraft:oxidized_copper_chain",
    "minecraft:oxidized_copper_chest", "minecraft:oxidized_copper_door",
    "minecraft:oxidized_copper_golem_statue", "minecraft:oxidized_copper_grate",
    "minecraft:oxidized_copper_lantern", "minecraft:oxidized_copper_trapdoor",
    "minecraft:oxidized_cut_copper", "minecraft:oxidized_cut_copper_slab",
    "minecraft:oxidized_cut_copper_stairs", "minecraft:oxidized_lightning_rod",
    "minecraft:packed_ice", "minecraft:packed_mud",
    "minecraft:petrified_oak_slab", "minecraft:pink_concrete",
    "minecraft:pink_glazed_terracotta", "minecraft:pink_shulker_box",
    "minecraft:pink_terracotta", "minecraft:piston",
    "minecraft:piston_head", "minecraft:pointed_dripstone",
    "minecraft:polished_andesite", "minecraft:polished_andesite_slab",
    "minecraft:polished_andesite_stairs", "minecraft:polished_basalt",
    "minecraft:polished_blackstone", "minecraft:polished_blackstone_brick_slab",
    "minecraft:polished_blackstone_brick_stairs", "minecraft:polished_blackstone_brick_wall",
    "minecraft:polished_blackstone_bricks", "minecraft:polished_blackstone_button",
    "minecraft:polished_blackstone_pressure_plate", "minecraft:polished_blackstone_slab",
    "minecraft:polished_blackstone_stairs", "minecraft:polished_blackstone_wall",
    "minecraft:polished_deepslate", "minecraft:polished_deepslate_slab",
    "minecraft:polished_deepslate_stairs", "minecraft:polished_deepslate_wall",
    "minecraft:polished_diorite", "minecraft:polished_diorite_slab",
    "minecraft:polished_diorite_stairs", "minecraft:polished_granite",
    "minecraft:polished_granite_slab", "minecraft:polished_granite_stairs",
    "minecraft:polished_tuff", "minecraft:polished_tuff_slab",
    "minecraft:polished_tuff_stairs", "minecraft:polished_tuff_wall",
    "minecraft:powder_snow_cauldron", "minecraft:powered_rail",
    "minecraft:prismarine", "minecraft:prismarine_brick_slab",
    "minecraft:prismarine_brick_stairs", "minecraft:prismarine_bricks",
    "minecraft:prismarine_slab", "minecraft:prismarine_stairs",
    "minecraft:prismarine_wall", "minecraft:purple_concrete",
    "minecraft:purple_glazed_terracotta", "minecraft:purple_shulker_box",
    "minecraft:purple_terracotta", "minecraft:purpur_block",
    "minecraft:purpur_pillar", "minecraft:purpur_slab",
    "minecraft:purpur_stairs", "minecraft:quartz_block",
    "minecraft:quartz_bricks", "minecraft:quartz_pillar",
    "minecraft:quartz_slab", "minecraft:quartz_stairs",
    "minecraft:rail", "minecraft:raw_copper_block",
    "minecraft:raw_gold_block", "minecraft:raw_iron_block",
    "minecraft:red_concrete", "minecraft:red_glazed_terracotta",
    "minecraft:red_nether_brick_slab", "minecraft:red_nether_brick_stairs",
    "minecraft:red_nether_brick_wall", "minecraft:red_nether_bricks",
    "minecraft:red_sandstone", "minecraft:red_sandstone_slab",
    "minecraft:red_sandstone_stairs", "minecraft:red_sandstone_wall",
    "minecraft:red_shulker_box", "minecraft:red_terracotta",
    "minecraft:redstone_block", "minecraft:redstone_ore",
    "minecraft:resin_brick_slab", "minecraft:resin_brick_stairs",
    "minecraft:resin_brick_wall", "minecraft:resin_bricks",
    "minecraft:respawn_anchor", "minecraft:sandstone",
    "minecraft:sandstone_slab", "minecraft:sandstone_stairs",
    "minecraft:sandstone_wall", "minecraft:shulker_box",
    "minecraft:small_amethyst_bud", "minecraft:smoker",
    "minecraft:smooth_basalt", "minecraft:smooth_quartz",
    "minecraft:smooth_quartz_slab", "minecraft:smooth_quartz_stairs",
    "minecraft:smooth_red_sandstone", "minecraft:smooth_red_sandstone_slab",
    "minecraft:smooth_red_sandstone_stairs", "minecraft:smooth_sandstone",
    "minecraft:smooth_sandstone_slab", "minecraft:smooth_sandstone_stairs",
    "minecraft:smooth_stone", "minecraft:smooth_stone_slab",
    "minecraft:soul_lantern", "minecraft:spawner",
    "minecraft:sticky_piston", "minecraft:stone",
    "minecraft:stone_brick_slab", "minecraft:stone_brick_stairs",
    "minecraft:stone_brick_wall", "minecraft:stone_bricks",
    "minecraft:stone_button", "minecraft:stone_pressure_plate",
    "minecraft:stone_slab", "minecraft:stone_stairs",
    "minecraft:stonecutter", "minecraft:terracotta",
    "minecraft:tube_coral_block", "minecraft:tuff",
    "minecraft:tuff_brick_slab", "minecraft:tuff_brick_stairs",
    "minecraft:tuff_brick_wall", "minecraft:tuff_bricks",
    "minecraft:tuff_slab", "minecraft:tuff_stairs",
    "minecraft:tuff_wall", "minecraft:warped_nylium",
    "minecraft:water_cauldron", "minecraft:waxed_chiseled_copper",
    "minecraft:waxed_copper_bars", "minecraft:waxed_copper_block",
    "minecraft:waxed_copper_bulb", "minecraft:waxed_copper_chain",
    "minecraft:waxed_copper_chest", "minecraft:waxed_copper_door",
    "minecraft:waxed_copper_golem_statue", "minecraft:waxed_copper_grate",
    "minecraft:waxed_copper_lantern", "minecraft:waxed_copper_trapdoor",
    "minecraft:waxed_cut_copper", "minecraft:waxed_cut_copper_slab",
    "minecraft:waxed_cut_copper_stairs", "minecraft:waxed_exposed_chiseled_copper",
    "minecraft:waxed_exposed_copper", "minecraft:waxed_exposed_copper_bars",
    "minecraft:waxed_exposed_copper_bulb", "minecraft:waxed_exposed_copper_chain",
    "minecraft:waxed_exposed_copper_chest", "minecraft:waxed_exposed_copper_door",
    "minecraft:waxed_exposed_copper_golem_statue", "minecraft:waxed_exposed_copper_grate",
    "minecraft:waxed_exposed_copper_lantern", "minecraft:waxed_exposed_copper_trapdoor",
    "minecraft:waxed_exposed_cut_copper", "minecraft:waxed_exposed_cut_copper_slab",
    "minecraft:waxed_exposed_cut_copper_stairs", "minecraft:waxed_exposed_lightning_rod",
    "minecraft:waxed_lightning_rod", "minecraft:waxed_oxidized_chiseled_copper",
    "minecraft:waxed_oxidized_copper", "minecraft:waxed_oxidized_copper_bars",
    "minecraft:waxed_oxidized_copper_bulb", "minecraft:waxed_oxidized_copper_chain",
    "minecraft:waxed_oxidized_copper_chest", "minecraft:waxed_oxidized_copper_door",
    "minecraft:waxed_oxidized_copper_golem_statue", "minecraft:waxed_oxidized_copper_grate",
    "minecraft:waxed_oxidized_copper_lantern", "minecraft:waxed_oxidized_copper_trapdoor",
    "minecraft:waxed_oxidized_cut_copper", "minecraft:waxed_oxidized_cut_copper_slab",
    "minecraft:waxed_oxidized_cut_copper_stairs", "minecraft:waxed_oxidized_lightning_rod",
    "minecraft:waxed_weathered_chiseled_copper", "minecraft:waxed_weathered_copper",
    "minecraft:waxed_weathered_copper_bars", "minecraft:waxed_weathered_copper_bulb",
    "minecraft:waxed_weathered_copper_chain", "minecraft:waxed_weathered_copper_chest",
    "minecraft:waxed_weathered_copper_door", "minecraft:waxed_weathered_copper_golem_statue",
    "minecraft:waxed_weathered_copper_grate", "minecraft:waxed_weathered_copper_lantern",
    "minecraft:waxed_weathered_copper_trapdoor", "minecraft:waxed_weathered_cut_copper",
    "minecraft:waxed_weathered_cut_copper_slab", "minecraft:waxed_weathered_cut_copper_stairs",
    "minecraft:waxed_weathered_lightning_rod", "minecraft:weathered_chiseled_copper",
    "minecraft:weathered_copper", "minecraft:weathered_copper_bars",
    "minecraft:weathered_copper_bulb", "minecraft:weathered_copper_chain",
    "minecraft:weathered_copper_chest", "minecraft:weathered_copper_door",
    "minecraft:weathered_copper_golem_statue", "minecraft:weathered_copper_grate",
    "minecraft:weathered_copper_lantern", "minecraft:weathered_copper_trapdoor",
    "minecraft:weathered_cut_copper", "minecraft:weathered_cut_copper_slab",
    "minecraft:weathered_cut_copper_stairs", "minecraft:weathered_lightning_rod",
    "minecraft:white_concrete", "minecraft:white_glazed_terracotta",
    "minecraft:white_shulker_box", "minecraft:white_terracotta",
    "minecraft:yellow_concrete", "minecraft:yellow_glazed_terracotta",
    "minecraft:yellow_shulker_box", "minecraft:yellow_terracotta",
};

const char* const kBlocks117[] = {
    "minecraft:black_concrete_powder", "minecraft:blue_concrete_powder",
    "minecraft:brown_concrete_powder", "minecraft:clay",
    "minecraft:coarse_dirt", "minecraft:cyan_concrete_powder",
    "minecraft:dirt", "minecraft:dirt_path",
    "minecraft:farmland", "minecraft:grass_block",
    "minecraft:gravel", "minecraft:gray_concrete_powder",
    "minecraft:green_concrete_powder", "minecraft:light_blue_concrete_powder",
    "minecraft:light_gray_concrete_powder", "minecraft:lime_concrete_powder",
    "minecraft:magenta_concrete_powder", "minecraft:mud",
    "minecraft:muddy_mangrove_roots", "minecraft:mycelium",
    "minecraft:orange_concrete_powder", "minecraft:pink_concrete_powder",
    "minecraft:podzol", "minecraft:purple_concrete_powder",
    "minecraft:red_concrete_powder", "minecraft:red_sand",
    "minecraft:rooted_dirt", "minecraft:sand",
    "minecraft:snow", "minecraft:snow_block",
    "minecraft:soul_sand", "minecraft:soul_soil",
    "minecraft:suspicious_gravel", "minecraft:suspicious_sand",
    "minecraft:white_concrete_powder", "minecraft:yellow_concrete_powder",
};

const char* const kBlocks118[] = {
    "minecraft:acacia_button", "minecraft:acacia_door",
    "minecraft:acacia_fence", "minecraft:acacia_fence_gate",
    "minecraft:acacia_hanging_sign", "minecraft:acacia_log",
    "minecraft:acacia_planks", "minecraft:acacia_pressure_plate",
    "minecraft:acacia_shelf", "minecraft:acacia_sign",
    "minecraft:acacia_slab", "minecraft:acacia_stairs",
    "minecraft:acacia_trapdoor", "minecraft:acacia_wall_hanging_sign",
    "minecraft:acacia_wall_sign", "minecraft:acacia_wood",
    "minecraft:bamboo", "minecraft:bamboo_block",
    "minecraft:bamboo_button", "minecraft:bamboo_door",
    "minecraft:bamboo_fence", "minecraft:bamboo_fence_gate",
    "minecraft:bamboo_hanging_sign", "minecraft:bamboo_mosaic",
    "minecraft:bamboo_mosaic_slab", "minecraft:bamboo_mosaic_stairs",
    "minecraft:bamboo_planks", "minecraft:bamboo_pressure_plate",
    "minecraft:bamboo_shelf", "minecraft:bamboo_sign",
    "minecraft:bamboo_slab", "minecraft:bamboo_stairs",
    "minecraft:bamboo_trapdoor", "minecraft:bamboo_wall_hanging_sign",
    "minecraft:bamboo_wall_sign", "minecraft:barrel",
    "minecraft:bee_nest", "minecraft:beehive",
    "minecraft:big_dripleaf", "minecraft:big_dripleaf_stem",
    "minecraft:birch_button", "minecraft:birch_door",
    "minecraft:birch_fence", "minecraft:birch_fence_gate",
    "minecraft:birch_hanging_sign", "minecraft:birch_log",
    "minecraft:birch_planks", "minecraft:birch_pressure_plate",
    "minecraft:birch_shelf", "minecraft:birch_sign",
    "minecraft:birch_slab", "minecraft:birch_stairs",
    "minecraft:birch_trapdoor", "minecraft:birch_wall_hanging_sign",
    "minecraft:birch_wall_sign", "minecraft:birch_wood",
    "minecraft:black_banner", "minecraft:black_wall_banner",
    "minecraft:blue_banner", "minecraft:blue_wall_banner",
    "minecraft:bookshelf", "minecraft:brown_banner",
    "minecraft:brown_mushroom_block", "minecraft:brown_wall_banner",
    "minecraft:campfire", "minecraft:cartography_table",
    "minecraft:carved_pumpkin", "minecraft:cherry_button",
    "minecraft:cherry_door", "minecraft:cherry_fence",
    "minecraft:cherry_fence_gate", "minecraft:cherry_hanging_sign",
    "minecraft:cherry_log", "minecraft:cherry_planks",
    "minecraft:cherry_pressure_plate", "minecraft:cherry_shelf",
    "minecraft:cherry_sign", "minecraft:cherry_slab",
    "minecraft:cherry_stairs", "minecraft:cherry_trapdoor",
    "minecraft:cherry_wall_hanging_sign", "minecraft:cherry_wall_sign",
    "minecraft:cherry_wood", "minecraft:chest",
    "minecraft:chiseled_bookshelf", "minecraft:chorus_flower",
    "minecraft:chorus_plant", "minecraft:cocoa",
    "minecraft:composter", "minecraft:crafting_table",
    "minecraft:creaking_heart", "minecraft:crimson_button",
    "minecraft:crimson_door", "minecraft:crimson_fence",
    "minecraft:crimson_fence_gate", "minecraft:crimson_hanging_sign",
    "minecraft:crimson_hyphae", "minecraft:crimson_planks",
    "minecraft:crimson_pressure_plate", "minecraft:crimson_shelf",
    "minecraft:crimson_sign", "minecraft:crimson_slab",
    "minecraft:crimson_stairs", "minecraft:crimson_stem",
    "minecraft:crimson_trapdoor", "minecraft:crimson_wall_hanging_sign",
    "minecraft:crimson_wall_sign", "minecraft:cyan_banner",
    "minecraft:cyan_wall_banner", "minecraft:dark_oak_button",
    "minecraft:dark_oak_door", "minecraft:dark_oak_fence",
    "minecraft:dark_oak_fence_gate", "minecraft:dark_oak_hanging_sign",
    "minecraft:dark_oak_log", "minecraft:dark_oak_planks",
    "minecraft:dark_oak_pressure_plate", "minecraft:dark_oak_shelf",
    "minecraft:dark_oak_sign", "minecraft:dark_oak_slab",
    "minecraft:dark_oak_stairs", "minecraft:dark_oak_trapdoor",
    "minecraft:dark_oak_wall_hanging_sign", "minecraft:dark_oak_wall_sign",
    "minecraft:dark_oak_wood", "minecraft:daylight_detector",
    "minecraft:fletching_table", "minecraft:glow_lichen",
    "minecraft:gray_banner", "minecraft:gray_wall_banner",
    "minecraft:green_banner", "minecraft:green_wall_banner",
    "minecraft:jack_o_lantern", "minecraft:jukebox",
    "minecraft:jungle_button", "minecraft:jungle_door",
    "minecraft:jungle_fence", "minecraft:jungle_fence_gate",
    "minecraft:jungle_hanging_sign", "minecraft:jungle_log",
    "minecraft:jungle_planks", "minecraft:jungle_pressure_plate",
    "minecraft:jungle_shelf", "minecraft:jungle_sign",
    "minecraft:jungle_slab", "minecraft:jungle_stairs",
    "minecraft:jungle_trapdoor", "minecraft:jungle_wall_hanging_sign",
    "minecraft:jungle_wall_sign", "minecraft:jungle_wood",
    "minecraft:ladder", "minecraft:lectern",
    "minecraft:light_blue_banner", "minecraft:light_blue_wall_banner",
    "minecraft:light_gray_banner", "minecraft:light_gray_wall_banner",
    "minecraft:lime_banner", "minecraft:lime_wall_banner",
    "minecraft:loom", "minecraft:magenta_banner",
    "minecraft:magenta_wall_banner", "minecraft:mangrove_button",
    "minecraft:mangrove_door", "minecraft:mangrove_fence",
    "minecraft:mangrove_fence_gate", "minecraft:mangrove_hanging_sign",
    "minecraft:mangrove_log", "minecraft:mangrove_planks",
    "minecraft:mangrove_pressure_plate", "minecraft:mangrove_roots",
    "minecraft:mangrove_shelf", "minecraft:mangrove_sign",
    "minecraft:mangrove_slab", "minecraft:mangrove_stairs",
    "minecraft:mangrove_trapdoor", "minecraft:mangrove_wall_hanging_sign",
    "minecraft:mangrove_wall_sign", "minecraft:mangrove_wood",
    "minecraft:melon", "minecraft:mushroom_stem",
    "minecraft:note_block", "minecraft:oak_button",
    "minecraft:oak_door", "minecraft:oak_fence",
    "minecraft:oak_fence_gate", "minecraft:oak_hanging_sign",
    "minecraft:oak_log", "minecraft:oak_planks",
    "minecraft:oak_pressure_plate", "minecraft:oak_shelf",
    "minecraft:oak_sign", "minecraft:oak_slab",
    "minecraft:oak_stairs", "minecraft:oak_trapdoor",
    "minecraft:oak_wall_hanging_sign", "minecraft:oak_wall_sign",
    "minecraft:oak_wood", "minecraft:orange_banner",
    "minecraft:orange_wall_banner", "minecraft:pale_oak_button",
    "minecraft:pale_oak_door", "minecraft:pale_oak_fence",
    "minecraft:pale_oak_fence_gate", "minecraft:pale_oak_hanging_sign",
    "minecraft:pale_oak_log", "minecraft:pale_oak_planks",
    "minecraft:pale_oak_pressure_plate", "minecraft:pale_oak_shelf",
    "minecraft:pale_oak_sign", "minecraft:pale_oak_slab",
    "minecraft:pale_oak_stairs", "minecraft:pale_oak_trapdoor",
    "minecraft:pale_oak_wall_hanging_sign", "minecraft:pale_oak_wall_sign",
    "minecraft:pale_oak_wood", "minecraft:pink_banner",
    "minecraft:pink_wall_banner", "minecraft:pumpkin",
    "minecraft:purple_banner", "minecraft:purple_wall_banner",
    "minecraft:red_banner", "minecraft:red_mushroom_block",
    "minecraft:red_wall_banner", "minecraft:smithing_table",
    "minecraft:soul_campfire", "minecraft:spruce_button",
    "minecraft:spruce_door", "minecraft:spruce_fence",
    "minecraft:spruce_fence_gate", "minecraft:spruce_hanging_sign",
    "minecraft:spruce_log", "minecraft:spruce_planks",
    "minecraft:spruce_pressure_plate", "minecraft:spruce_shelf",
    "minecraft:spruce_sign", "minecraft:spruce_slab",
    "minecraft:spruce_stairs", "minecraft:spruce_trapdoor",
    "minecraft:spruce_wall_hanging_sign", "minecraft:spruce_wall_sign",
    "minecraft:spruce_wood", "minecraft:stripped_acacia_log",
    "minecraft:stripped_acacia_wood", "minecraft:stripped_bamboo_block",
    "minecraft:stripped_birch_log", "minecraft:stripped_birch_wood",
    "minecraft:stripped_cherry_log", "minecraft:stripped_cherry_wood",
    "minecraft:stripped_crimson_hyphae", "minecraft:stripped_crimson_stem",
    "minecraft:stripped_dark_oak_log", "minecraft:stripped_dark_oak_wood",
    "minecraft:stripped_jungle_log", "minecraft:stripped_jungle_wood",
    "minecraft:stripped_mangrove_log", "minecraft:stripped_mangrove_wood",
    "minecraft:stripped_oak_log", "minecraft:stripped_oak_wood",
    "minecraft:stripped_pale_oak_log", "minecraft:stripped_pale_oak_wood",
    "minecraft:stripped_spruce_log", "minecraft:stripped_spruce_wood",
    "minecraft:stripped_warped_hyphae", "minecraft:stripped_warped_stem",
    "minecraft:trapped_chest", "minecraft:vine",
    "minecraft:warped_button", "minecraft:warped_door",
    "minecraft:warped_fence", "minecraft:warped_fence_gate",
    "minecraft:warped_hanging_sign", "minecraft:warped_hyphae",
    "minecraft:warped_planks", "minecraft:warped_pressure_plate",
    "minecraft:warped_shelf", "minecraft:warped_sign",
    "minecraft:warped_slab", "minecraft:warped_stairs",
    "minecraft:warped_stem", "minecraft:warped_trapdoor",
    "minecraft:warped_wall_hanging_sign", "minecraft:warped_wall_sign",
    "minecraft:white_banner", "minecraft:white_wall_banner",
    "minecraft:yellow_banner", "minecraft:yellow_wall_banner",
};

const char* const kBlocks119[] = {
    "minecraft:acacia_leaves", "minecraft:azalea_leaves",
    "minecraft:birch_leaves", "minecraft:calibrated_sculk_sensor",
    "minecraft:cherry_leaves", "minecraft:dark_oak_leaves",
    "minecraft:dried_kelp_block", "minecraft:flowering_azalea_leaves",
    "minecraft:hay_block", "minecraft:jungle_leaves",
    "minecraft:mangrove_leaves", "minecraft:moss_block",
    "minecraft:moss_carpet", "minecraft:nether_wart_block",
    "minecraft:oak_leaves", "minecraft:pale_moss_block",
    "minecraft:pale_moss_carpet", "minecraft:pale_oak_leaves",
    "minecraft:sculk", "minecraft:sculk_catalyst",
    "minecraft:sculk_sensor", "minecraft:sculk_shrieker",
    "minecraft:sculk_vein", "minecraft:shroomlight",
    "minecraft:sponge", "minecraft:spruce_leaves",
    "minecraft:target", "minecraft:warped_wart_block",
    "minecraft:wet_sponge",
};

const char* const kBlocks120[] = {
    "minecraft:activator_rail", "minecraft:amethyst_block",
    "minecraft:amethyst_cluster", "minecraft:ancient_debris",
    "minecraft:andesite", "minecraft:andesite_slab",
    "minecraft:andesite_stairs", "minecraft:andesite_wall",
    "minecraft:anvil", "minecraft:basalt",
    "minecraft:bell", "minecraft:black_concrete",
    "minecraft:black_glazed_terracotta", "minecraft:black_shulker_box",
    "minecraft:black_terracotta", "minecraft:blackstone",
    "minecraft:blackstone_slab", "minecraft:blackstone_stairs",
    "minecraft:blackstone_wall", "minecraft:blast_furnace",
    "minecraft:blue_concrete", "minecraft:blue_glazed_terracotta",
    "minecraft:blue_ice", "minecraft:blue_shulker_box",
    "minecraft:blue_terracotta", "minecraft:bone_block",
    "minecraft:brain_coral_block", "minecraft:brewing_stand",
    "minecraft:brick_slab", "minecraft:brick_stairs",
    "minecraft:brick_wall", "minecraft:bricks",
    "minecraft:brown_concrete", "minecraft:brown_glazed_terracotta",
    "minecraft:brown_shulker_box", "minecraft:brown_terracotta",
    "minecraft:bubble_coral_block", "minecraft:budding_amethyst",
    "minecraft:calcite", "minecraft:cauldron",
    "minecraft:chipped_anvil", "minecraft:chiseled_copper",
    "minecraft:chiseled_deepslate", "minecraft:chiseled_nether_bricks",
    "minecraft:chiseled_polished_blackstone", "minecraft:chiseled_quartz_block",
    "minecraft:chiseled_red_sandstone", "minecraft:chiseled_resin_bricks",
    "minecraft:chiseled_sandstone", "minecraft:chiseled_stone_bricks",
    "minecraft:chiseled_tuff", "minecraft:chiseled_tuff_bricks",
    "minecraft:coal_block", "minecraft:coal_ore",
    "minecraft:cobbled_deepslate", "minecraft:cobbled_deepslate_slab",
    "minecraft:cobbled_deepslate_stairs", "minecraft:cobbled_deepslate_wall",
    "minecraft:cobblestone", "minecraft:cobblestone_slab",
    "minecraft:cobblestone_stairs", "minecraft:cobblestone_wall",
    "minecraft:conduit", "minecraft:copper_bars",
    "minecraft:copper_block", "minecraft:copper_bulb",
    "minecraft:copper_chain", "minecraft:copper_chest",
    "minecraft:copper_door", "minecraft:copper_golem_statue",
    "minecraft:copper_grate", "minecraft:copper_lantern",
    "minecraft:copper_ore", "minecraft:copper_trapdoor",
    "minecraft:cracked_deepslate_bricks", "minecraft:cracked_deepslate_tiles",
    "minecraft:cracked_nether_bricks", "minecraft:cracked_polished_blackstone_bricks",
    "minecraft:cracked_stone_bricks", "minecraft:crafter",
    "minecraft:crimson_nylium", "minecraft:crying_obsidian",
    "minecraft:cut_copper", "minecraft:cut_copper_slab",
    "minecraft:cut_copper_stairs", "minecraft:cut_red_sandstone",
    "minecraft:cut_red_sandstone_slab", "minecraft:cut_sandstone",
    "minecraft:cut_sandstone_slab", "minecraft:cyan_concrete",
    "minecraft:cyan_glazed_terracotta", "minecraft:cyan_shulker_box",
    "minecraft:cyan_terracotta", "minecraft:damaged_anvil",
    "minecraft:dark_prismarine", "minecraft:dark_prismarine_slab",
    "minecraft:dark_prismarine_stairs", "minecraft:dead_brain_coral",
    "minecraft:dead_brain_coral_block", "minecraft:dead_brain_coral_fan",
    "minecraft:dead_brain_coral_wall_fan", "minecraft:dead_bubble_coral",
    "minecraft:dead_bubble_coral_block", "minecraft:dead_bubble_coral_fan",
    "minecraft:dead_bubble_coral_wall_fan", "minecraft:dead_fire_coral",
    "minecraft:dead_fire_coral_block", "minecraft:dead_fire_coral_fan",
    "minecraft:dead_fire_coral_wall_fan", "minecraft:dead_horn_coral",
    "minecraft:dead_horn_coral_block", "minecraft:dead_horn_coral_fan",
    "minecraft:dead_horn_coral_wall_fan", "minecraft:dead_tube_coral",
    "minecraft:dead_tube_coral_block", "minecraft:dead_tube_coral_fan",
    "minecraft:dead_tube_coral_wall_fan", "minecraft:deepslate",
    "minecraft:deepslate_brick_slab", "minecraft:deepslate_brick_stairs",
    "minecraft:deepslate_brick_wall", "minecraft:deepslate_bricks",
    "minecraft:deepslate_coal_ore", "minecraft:deepslate_copper_ore",
    "minecraft:deepslate_diamond_ore", "minecraft:deepslate_emerald_ore",
    "minecraft:deepslate_gold_ore", "minecraft:deepslate_iron_ore",
    "minecraft:deepslate_lapis_ore", "minecraft:deepslate_redstone_ore",
    "minecraft:deepslate_tile_slab", "minecraft:deepslate_tile_stairs",
    "minecraft:deepslate_tile_wall", "minecraft:deepslate_tiles",
    "minecraft:detector_rail", "minecraft:diamond_block",
    "minecraft:diamond_ore", "minecraft:diorite",
    "minecraft:diorite_slab", "minecraft:diorite_stairs",
    "minecraft:diorite_wall", "minecraft:dispenser",
    "minecraft:dripstone_block", "minecraft:dropper",
    "minecraft:emerald_block", "minecraft:emerald_ore",
    "minecraft:enchanting_table", "minecraft:end_stone",
    "minecraft:end_stone_brick_slab", "minecraft:end_stone_brick_stairs",
    "minecraft:end_stone_brick_wall", "minecraft:end_stone_bricks",
    "minecraft:ender_chest", "minecraft:exposed_chiseled_copper",
    "minecraft:exposed_copper", "minecraft:exposed_copper_bars",
    "minecraft:exposed_copper_bulb", "minecraft:exposed_copper_chain",
    "minecraft:exposed_copper_chest", "minecraft:exposed_copper_door",
    "minecraft:exposed_copper_golem_statue", "minecraft:exposed_copper_grate",
    "minecraft:exposed_copper_lantern", "minecraft:exposed_copper_trapdoor",
    "minecraft:exposed_cut_copper", "minecraft:exposed_cut_copper_slab",
    "minecraft:exposed_cut_copper_stairs", "minecraft:exposed_lightning_rod",
    "minecraft:fire_coral_block", "minecraft:furnace",
    "minecraft:gilded_blackstone", "minecraft:gold_block",
    "minecraft:gold_ore", "minecraft:granite",
    "minecraft:granite_slab", "minecraft:granite_stairs",
    "minecraft:granite_wall", "minecraft:gray_concrete",
    "minecraft:gray_glazed_terracotta", "minecraft:gray_shulker_box",
    "minecraft:gray_terracotta", "minecraft:green_concrete",
    "minecraft:green_glazed_terracotta", "minecraft:green_shulker_box",
    "minecraft:green_terracotta", "minecraft:grindstone",
    "minecraft:heavy_core", "minecraft:heavy_weighted_pressure_plate",
    "minecraft:hopper", "minecraft:horn_coral_block",
    "minecraft:ice", "minecraft:infested_chiseled_stone_bricks",
    "minecraft:infested_cobblestone", "minecraft:infested_cracked_stone_bricks",
    "minecraft:infested_deepslate", "minecraft:infested_mossy_stone_bricks",
    "minecraft:infested_stone", "minecraft:infested_stone_bricks",
    "minecraft:iron_bars", "minecraft:iron_block",
    "minecraft:iron_chain", "minecraft:iron_door",
    "minecraft:iron_ore", "minecraft:iron_trapdoor",
    "minecraft:lantern", "minecraft:lapis_block",
    "minecraft:lapis_ore", "minecraft:large_amethyst_bud",
    "minecraft:lava_cauldron", "minecraft:light_blue_concrete",
    "minecraft:light_blue_glazed_terracotta", "minecraft:light_blue_shulker_box",
    "minecraft:light_blue_terracotta", "minecraft:light_gray_concrete",
    "minecraft:light_gray_glazed_terracotta", "minecraft:light_gray_shulker_box",
    "minecraft:light_gray_terracotta", "minecraft:light_weighted_pressure_plate",
    "minecraft:lightning_rod", "minecraft:lime_concrete",
    "minecraft:lime_glazed_terracotta", "minecraft:lime_shulker_box",
    "minecraft:lime_terracotta", "minecraft:lodestone",
    "minecraft:magenta_concrete", "minecraft:magenta_glazed_terracotta",
    "minecraft:magenta_shulker_box", "minecraft:magenta_terracotta",
    "minecraft:magma_block", "minecraft:medium_amethyst_bud",
    "minecraft:mossy_cobblestone", "minecraft:mossy_cobblestone_slab",
    "minecraft:mossy_cobblestone_stairs", "minecraft:mossy_cobblestone_wall",
    "minecraft:mossy_stone_brick_slab", "minecraft:mossy_stone_brick_stairs",
    "minecraft:mossy_stone_brick_wall", "minecraft:mossy_stone_bricks",
    "minecraft:mud_brick_slab", "minecraft:mud_brick_stairs",
    "minecraft:mud_brick_wall", "minecraft:mud_bricks",
    "minecraft:nether_brick_fence", "minecraft:nether_brick_slab",
    "minecraft:nether_brick_stairs", "minecraft:nether_brick_wall",
    "minecraft:nether_bricks", "minecraft:nether_gold_ore",
    "minecraft:nether_quartz_ore", "minecraft:netherite_block",
    "minecraft:netherrack", "minecraft:observer",
    "minecraft:obsidian", "minecraft:orange_concrete",
    "minecraft:orange_glazed_terracotta", "minecraft:orange_shulker_box",
    "minecraft:orange_terracotta", "minecraft:oxidized_chiseled_copper",
    "minecraft:oxidized_copper", "minecraft:oxidized_copper_bars",
    "minecraft:oxidized_copper_bulb", "minecraft:oxidized_copper_chain",
    "minecraft:oxidized_copper_chest", "minecraft:oxidized_copper_door",
    "minecraft:oxidized_copper_golem_statue", "minecraft:oxidized_copper_grate",
    "minecraft:oxidized_copper_lantern", "minecraft:oxidized_copper_trapdoor",
    "minecraft:oxidized_cut_copper", "minecraft:oxidized_cut_copper_slab",
    "minecraft:oxidized_cut_copper_stairs", "minecraft:oxidized_lightning_rod",
    "minecraft:packed_ice", "minecraft:packed_mud",
    "minecraft:petrified_oak_slab", "minecraft:pink_concrete",
    "minecraft:pink_glazed_terracotta", "minecraft:pink_shulker_box",
    "minecraft:pink_terracotta", "minecraft:piston",
    "minecraft:piston_head", "minecraft:pointed_dripstone",
    "minecraft:polished_andesite", "minecraft:polished_andesite_slab",
    "minecraft:polished_andesite_stairs", "minecraft:polished_basalt",
    "minecraft:polished_blackstone", "minecraft:polished_blackstone_brick_slab",
    "minecraft:polished_blackstone_brick_stairs", "minecraft:polished_blackstone_brick_wall",
    "minecraft:polished_blackstone_bricks", "minecraft:polished_blackstone_button",
    "minecraft:polished_blackstone_pressure_plate", "minecraft:polished_blackstone_slab",
    "minecraft:polished_blackstone_stairs", "minecraft:polished_blackstone_wall",
    "minecraft:polished_deepslate", "minecraft:polished_deepslate_slab",
    "minecraft:polished_deepslate_stairs", "minecraft:polished_deepslate_wall",
    "minecraft:polished_diorite", "minecraft:polished_diorite_slab",
    "minecraft:polished_diorite_stairs", "minecraft:polished_granite",
    "minecraft:polished_granite_slab", "minecraft:polished_granite_stairs",
    "minecraft:polished_tuff", "minecraft:polished_tuff_slab",
    "minecraft:polished_tuff_stairs", "minecraft:polished_tuff_wall",
    "minecraft:powder_snow_cauldron", "minecraft:powered_rail",
    "minecraft:prismarine", "minecraft:prismarine_brick_slab",
    "minecraft:prismarine_brick_stairs", "minecraft:prismarine_bricks",
    "minecraft:prismarine_slab", "minecraft:prismarine_stairs",
    "minecraft:prismarine_wall", "minecraft:purple_concrete",
    "minecraft:purple_glazed_terracotta", "minecraft:purple_shulker_box",
    "minecraft:purple_terracotta", "minecraft:purpur_block",
    "minecraft:purpur_pillar", "minecraft:purpur_slab",
    "minecraft:purpur_stairs", "minecraft:quartz_block",
    "minecraft:quartz_bricks", "minecraft:quartz_pillar",
    "minecraft:quartz_slab", "minecraft:quartz_stairs",
    "minecraft:rail", "minecraft:raw_copper_block",
    "minecraft:raw_gold_block", "minecraft:raw_iron_block",
    "minecraft:red_concrete", "minecraft:red_glazed_terracotta",
    "minecraft:red_nether_brick_slab", "minecraft:red_nether_brick_stairs",
    "minecraft:red_nether_brick_wall", "minecraft:red_nether_bricks",
    "minecraft:red_sandstone", "minecraft:red_sandstone_slab",
    "minecraft:red_sandstone_stairs", "minecraft:red_sandstone_wall",
    "minecraft:red_shulker_box", "minecraft:red_terracotta",
    "minecraft:redstone_block", "minecraft:redstone_ore",
    "minecraft:resin_brick_slab", "minecraft:resin_brick_stairs",
    "minecraft:resin_brick_wall", "minecraft:resin_bricks",
    "minecraft:respawn_anchor", "minecraft:sandstone",
    "minecraft:sandstone_slab", "minecraft:sandstone_stairs",
    "minecraft:sandstone_wall", "minecraft:shulker_box",
    "minecraft:small_amethyst_bud", "minecraft:smoker",
    "minecraft:smooth_basalt", "minecraft:smooth_quartz",
    "minecraft:smooth_quartz_slab", "minecraft:smooth_quartz_stairs",
    "minecraft:smooth_red_sandstone", "minecraft:smooth_red_sandstone_slab",
    "minecraft:smooth_red_sandstone_stairs", "minecraft:smooth_sandstone",
    "minecraft:smooth_sandstone_slab", "minecraft:smooth_sandstone_stairs",
    "minecraft:smooth_stone", "minecraft:smooth_stone_slab",
    "minecraft:soul_lantern", "minecraft:spawner",
    "minecraft:sticky_piston", "minecraft:stone",
    "minecraft:stone_brick_slab", "minecraft:stone_brick_stairs",
    "minecraft:stone_brick_wall", "minecraft:stone_bricks",
    "minecraft:stone_button", "minecraft:stone_pressure_plate",
    "minecraft:stone_slab", "minecraft:stone_stairs",
    "minecraft:stonecutter", "minecraft:terracotta",
    "minecraft:tube_coral_block", "minecraft:tuff",
    "minecraft:tuff_brick_slab", "minecraft:tuff_brick_stairs",
    "minecraft:tuff_brick_wall", "minecraft:tuff_bricks",
    "minecraft:tuff_slab", "minecraft:tuff_stairs",
    "minecraft:tuff_wall", "minecraft:warped_nylium",
    "minecraft:water_cauldron", "minecraft:waxed_chiseled_copper",
    "minecraft:waxed_copper_bars", "minecraft:waxed_copper_block",
    "minecraft:waxed_copper_bulb", "minecraft:waxed_copper_chain",
    "minecraft:waxed_copper_chest", "minecraft:waxed_copper_door",
    "minecraft:waxed_copper_golem_statue", "minecraft:waxed_copper_grate",
    "minecraft:waxed_copper_lantern", "minecraft:waxed_copper_trapdoor",
    "minecraft:waxed_cut_copper", "minecraft:waxed_cut_copper_slab",
    "minecraft:waxed_cut_copper_stairs", "minecraft:waxed_exposed_chiseled_copper",
    "minecraft:waxed_exposed_copper", "minecraft:waxed_exposed_copper_bars",
    "minecraft:waxed_exposed_copper_bulb", "minecraft:waxed_exposed_copper_chain",
    "minecraft:waxed_exposed_copper_chest", "minecraft:waxed_exposed_copper_door",
    "minecraft:waxed_exposed_copper_golem_statue", "minecraft:waxed_exposed_copper_grate",
    "minecraft:waxed_exposed_copper_lantern", "minecraft:waxed_exposed_copper_trapdoor",
    "minecraft:waxed_exposed_cut_copper", "minecraft:waxed_exposed_cut_copper_slab",
    "minecraft:waxed_exposed_cut_copper_stairs", "minecraft:waxed_exposed_lightning_rod",
    "minecraft:waxed_lightning_rod", "minecraft:waxed_oxidized_chiseled_copper",
    "minecraft:waxed_oxidized_copper", "minecraft:waxed_oxidized_copper_bars",
    "minecraft:waxed_oxidized_copper_bulb", "minecraft:waxed_oxidized_copper_chain",
    "minecraft:waxed_oxidized_copper_chest", "minecraft:waxed_oxidized_copper_door",
    "minecraft:waxed_oxidized_copper_golem_statue", "minecraft:waxed_oxidized_copper_grate",
    "minecraft:waxed_oxidized_copper_lantern", "minecraft:waxed_oxidized_copper_trapdoor",
    "minecraft:waxed_oxidized_cut_copper", "minecraft:waxed_oxidized_cut_copper_slab",
    "minecraft:waxed_oxidized_cut_copper_stairs", "minecraft:waxed_oxidized_lightning_rod",
    "minecraft:waxed_weathered_chiseled_copper", "minecraft:waxed_weathered_copper",
    "minecraft:waxed_weathered_copper_bars", "minecraft:waxed_weathered_copper_bulb",
    "minecraft:waxed_weathered_copper_chain", "minecraft:waxed_weathered_copper_chest",
    "minecraft:waxed_weathered_copper_door", "minecraft:waxed_weathered_copper_golem_statue",
    "minecraft:waxed_weathered_copper_grate", "minecraft:waxed_weathered_copper_lantern",
    "minecraft:waxed_weathered_copper_trapdoor", "minecraft:waxed_weathered_cut_copper",
    "minecraft:waxed_weathered_cut_copper_slab", "minecraft:waxed_weathered_cut_copper_stairs",
    "minecraft:waxed_weathered_lightning_rod", "minecraft:weathered_chiseled_copper",
    "minecraft:weathered_copper", "minecraft:weathered_copper_bars",
    "minecraft:weathered_copper_bulb", "minecraft:weathered_copper_chain",
    "minecraft:weathered_copper_chest", "minecraft:weathered_copper_door",
    "minecraft:weathered_copper_golem_statue", "minecraft:weathered_copper_grate",
    "minecraft:weathered_copper_lantern", "minecraft:weathered_copper_trapdoor",
    "minecraft:weathered_cut_copper", "minecraft:weathered_cut_copper_slab",
    "minecraft:weathered_cut_copper_stairs", "minecraft:weathered_lightning_rod",
    "minecraft:white_concrete", "minecraft:white_glazed_terracotta",
    "minecraft:white_shulker_box", "minecraft:white_terracotta",
    "minecraft:yellow_concrete", "minecraft:yellow_glazed_terracotta",
    "minecraft:yellow_shulker_box", "minecraft:yellow_terracotta",
};

const char* const kBlocks121[] = {
    "minecraft:black_concrete_powder", "minecraft:blue_concrete_powder",
    "minecraft:brown_concrete_powder", "minecraft:clay",
    "minecraft:coarse_dirt", "minecraft:cyan_concrete_powder",
    "minecraft:dirt", "minecraft:dirt_path",
    "minecraft:farmland", "minecraft:grass_block",
    "minecraft:gravel", "minecraft:gray_concrete_powder",
    "minecraft:green_concrete_powder", "minecraft:light_blue_concrete_powder",
    "minecraft:light_gray_concrete_powder", "minecraft:lime_concrete_powder",
    "minecraft:magenta_concrete_powder", "minecraft:mud",
    "minecraft:muddy_mangrove_roots", "minecraft:mycelium",
    "minecraft:orange_concrete_powder", "minecraft:pink_concrete_powder",
    "minecraft:podzol", "minecraft:purple_concrete_powder",
    "minecraft:red_concrete_powder", "minecraft:red_sand",
    "minecraft:rooted_dirt", "minecraft:sand",
    "minecraft:snow", "minecraft:snow_block",
    "minecraft:soul_sand", "minecraft:soul_soil",
    "minecraft:suspicious_gravel", "minecraft:suspicious_sand",
    "minecraft:white_concrete_powder", "minecraft:yellow_concrete_powder",
};

const char* const kBlocks122[] = {
    "minecraft:acacia_door", "minecraft:bamboo_door",
    "minecraft:birch_door", "minecraft:cherry_door",
    "minecraft:copper_door", "minecraft:crimson_door",
    "minecraft:dark_oak_door", "minecraft:exposed_copper_door",
    "minecraft:jungle_door", "minecraft:mangrove_door",
    "minecraft:oak_door", "minecraft:oxidized_copper_door",
    "minecraft:pale_oak_door", "minecraft:spruce_door",
    "minecraft:warped_door", "minecraft:waxed_copper_door",
    "minecraft:waxed_exposed_copper_door", "minecraft:waxed_oxidized_copper_door",
    "minecraft:waxed_weathered_copper_door", "minecraft:weathered_copper_door",
};

const char* const kBlocks123[] = {
    "minecraft:mycelium",
};

const char* const kBlocks124[] = {
    "minecraft:andesite", "minecraft:cave_vines",
    "minecraft:cave_vines_plant", "minecraft:coarse_dirt",
    "minecraft:deepslate", "minecraft:diorite",
    "minecraft:dirt", "minecraft:granite",
    "minecraft:grass_block", "minecraft:moss_block",
    "minecraft:mud", "minecraft:muddy_mangrove_roots",
    "minecraft:mycelium", "minecraft:pale_moss_block",
    "minecraft:podzol", "minecraft:rooted_dirt",
    "minecraft:stone", "minecraft:tuff",
};

const char* const kBlocks125[] = {
    "minecraft:crimson_nylium", "minecraft:mycelium",
    "minecraft:podzol", "minecraft:warped_nylium",
};

const char* const kBlocks126[] = {
    "minecraft:ancient_debris", "minecraft:crying_obsidian",
    "minecraft:netherite_block", "minecraft:obsidian",
    "minecraft:respawn_anchor",
};

const char* const kBlocks127[] = {
    "minecraft:deepslate_diamond_ore", "minecraft:deepslate_emerald_ore",
    "minecraft:deepslate_gold_ore", "minecraft:deepslate_redstone_ore",
    "minecraft:diamond_block", "minecraft:diamond_ore",
    "minecraft:emerald_block", "minecraft:emerald_ore",
    "minecraft:gold_block", "minecraft:gold_ore",
    "minecraft:raw_gold_block", "minecraft:redstone_ore",
};

const char* const kBlocks128[] = {
    "minecraft:chiseled_copper", "minecraft:copper_block",
    "minecraft:copper_bulb", "minecraft:copper_chest",
    "minecraft:copper_grate", "minecraft:copper_ore",
    "minecraft:copper_trapdoor", "minecraft:crafter",
    "minecraft:cut_copper", "minecraft:cut_copper_slab",
    "minecraft:cut_copper_stairs", "minecraft:deepslate_copper_ore",
    "minecraft:deepslate_iron_ore", "minecraft:deepslate_lapis_ore",
    "minecraft:exposed_chiseled_copper", "minecraft:exposed_copper",
    "minecraft:exposed_copper_bulb", "minecraft:exposed_copper_chest",
    "minecraft:exposed_copper_grate", "minecraft:exposed_copper_trapdoor",
    "minecraft:exposed_cut_copper", "minecraft:exposed_cut_copper_slab",
    "minecraft:exposed_cut_copper_stairs", "minecraft:exposed_lightning_rod",
    "minecraft:iron_block", "minecraft:iron_ore",
    "minecraft:lapis_block", "minecraft:lapis_ore",
    "minecraft:lightning_rod", "minecraft:oxidized_chiseled_copper",
    "minecraft:oxidized_copper", "minecraft:oxidized_copper_bulb",
    "minecraft:oxidized_copper_chest", "minecraft:oxidized_copper_grate",
    "minecraft:oxidized_copper_trapdoor", "minecraft:oxidized_cut_copper",
    "minecraft:oxidized_cut_copper_slab", "minecraft:oxidized_cut_copper_stairs",
    "minecraft:oxidized_lightning_rod", "minecraft:raw_copper_block",
    "minecraft:raw_iron_block", "minecraft:waxed_chiseled_copper",
    "minecraft:waxed_copper_block", "minecraft:waxed_copper_bulb",
    "minecraft:waxed_copper_chest", "minecraft:waxed_copper_grate",
    "minecraft:waxed_copper_trapdoor", "minecraft:waxed_cut_copper",
    "minecraft:waxed_cut_copper_slab", "minecraft:waxed_cut_copper_stairs",
    "minecraft:waxed_exposed_chiseled_copper", "minecraft:waxed_exposed_copper",
    "minecraft:waxed_exposed_copper_bulb", "minecraft:waxed_exposed_copper_chest",
    "minecraft:waxed_exposed_copper_grate", "minecraft:waxed_exposed_copper_trapdoor",
    "minecraft:waxed_exposed_cut_copper", "minecraft:waxed_exposed_cut_copper_slab",
    "minecraft:waxed_exposed_cut_copper_stairs", "minecraft:waxed_exposed_lightning_rod",
    "minecraft:waxed_lightning_rod", "minecraft:waxed_oxidized_chiseled_copper",
    "minecraft:waxed_oxidized_copper", "minecraft:waxed_oxidized_copper_bulb",
    "minecraft:waxed_oxidized_copper_chest", "minecraft:waxed_oxidized_copper_grate",
    "minecraft:waxed_oxidized_copper_trapdoor", "minecraft:waxed_oxidized_cut_copper",
    "minecraft:waxed_oxidized_cut_copper_slab", "minecraft:waxed_oxidized_cut_copper_stairs",
    "minecraft:waxed_oxidized_lightning_rod", "minecraft:waxed_weathered_chiseled_copper",
    "minecraft:waxed_weathered_copper", "minecraft:waxed_weathered_copper_bulb",
    "minecraft:waxed_weathered_copper_chest", "minecraft:waxed_weathered_copper_grate",
    "minecraft:waxed_weathered_copper_trapdoor", "minecraft:waxed_weathered_cut_copper",
    "minecraft:waxed_weathered_cut_copper_slab", "minecraft:waxed_weathered_cut_copper_stairs",
    "minecraft:waxed_weathered_lightning_rod", "minecraft:weathered_chiseled_copper",
    "minecraft:weathered_copper", "minecraft:weathered_copper_bulb",
    "minecraft:weathered_copper_chest", "minecraft:weathered_copper_grate",
    "minecraft:weathered_copper_trapdoor", "minecraft:weathered_cut_copper",
    "minecraft:weathered_cut_copper_slab", "minecraft:weathered_cut_copper_stairs",
    "minecraft:weathered_lightning_rod",
};

const char* const kBlocks129[] = {
    "minecraft:andesite", "minecraft:basalt",
    "minecraft:blackstone", "minecraft:coarse_dirt",
    "minecraft:crimson_nylium", "minecraft:deepslate",
    "minecraft:diorite", "minecraft:dirt",
    "minecraft:granite", "minecraft:grass_block",
    "minecraft:moss_block", "minecraft:mud",
    "minecraft:muddy_mangrove_roots", "minecraft:mycelium",
    "minecraft:nether_wart_block", "minecraft:netherrack",
    "minecraft:pale_moss_block", "minecraft:podzol",
    "minecraft:rooted_dirt", "minecraft:soul_sand",
    "minecraft:soul_soil", "minecraft:stone",
    "minecraft:tuff", "minecraft:warped_nylium",
    "minecraft:warped_wart_block",
};

const char* const kBlocks130[] = {
    "minecraft:crimson_nylium", "minecraft:warped_nylium",
};

const char* const kBlocks131[] = {
    "minecraft:oak_log", "minecraft:oak_wood",
    "minecraft:stripped_oak_log", "minecraft:stripped_oak_wood",
};

const char* const kBlocks132[] = {
    "minecraft:black_wool", "minecraft:blue_wool",
    "minecraft:brown_wool", "minecraft:cyan_wool",
    "minecraft:gray_wool", "minecraft:green_wool",
    "minecraft:light_blue_wool", "minecraft:light_gray_wool",
    "minecraft:lime_wool", "minecraft:magenta_wool",
    "minecraft:orange_wool", "minecraft:pink_wool",
    "minecraft:purple_wool", "minecraft:red_wool",
    "minecraft:white_wool", "minecraft:yellow_wool",
};

const char* const kBlocks133[] = {
    "minecraft:andesite", "minecraft:black_terracotta",
    "minecraft:blue_terracotta", "minecraft:brown_terracotta",
    "minecraft:calcite", "minecraft:coarse_dirt",
    "minecraft:copper_ore", "minecraft:cyan_terracotta",
    "minecraft:deepslate", "minecraft:deepslate_copper_ore",
    "minecraft:deepslate_iron_ore", "minecraft:diorite",
    "minecraft:dirt", "minecraft:granite",
    "minecraft:grass_block", "minecraft:gravel",
    "minecraft:gray_terracotta", "minecraft:green_terracotta",
    "minecraft:iron_ore", "minecraft:light_blue_terracotta",
    "minecraft:light_gray_terracotta", "minecraft:lime_terracotta",
    "minecraft:magenta_terracotta", "minecraft:moss_block",
    "minecraft:mud", "minecraft:muddy_mangrove_roots",
    "minecraft:mycelium", "minecraft:orange_terracotta",
    "minecraft:packed_ice", "minecraft:pale_moss_block",
    "minecraft:pink_terracotta", "minecraft:podzol",
    "minecraft:powder_snow", "minecraft:purple_terracotta",
    "minecraft:raw_copper_block", "minecraft:raw_iron_block",
    "minecraft:red_sand", "minecraft:red_sandstone",
    "minecraft:red_terracotta", "minecraft:rooted_dirt",
    "minecraft:sand", "minecraft:sandstone",
    "minecraft:snow", "minecraft:snow_block",
    "minecraft:stone", "minecraft:suspicious_gravel",
    "minecraft:suspicious_sand", "minecraft:terracotta",
    "minecraft:tuff", "minecraft:water",
    "minecraft:white_terracotta", "minecraft:yellow_terracotta",
};

const char* const kBlocks134[] = {
    "minecraft:acacia_log", "minecraft:birch_log",
    "minecraft:cherry_log", "minecraft:dark_oak_log",
    "minecraft:jungle_log", "minecraft:mangrove_log",
    "minecraft:oak_log", "minecraft:pale_oak_log",
    "minecraft:spruce_log",
};

const char* const kBlocks135[] = {
    "minecraft:pale_oak_log", "minecraft:pale_oak_wood",
    "minecraft:stripped_pale_oak_log", "minecraft:stripped_pale_oak_wood",
};

const char* const kBlocks136[] = {
    "minecraft:acacia_leaves", "minecraft:acacia_log",
    "minecraft:acacia_wood", "minecraft:air",
    "minecraft:azalea_leaves", "minecraft:birch_leaves",
    "minecraft:birch_log", "minecraft:birch_wood",
    "minecraft:cherry_leaves", "minecraft:cherry_log",
    "minecraft:cherry_wood", "minecraft:crimson_hyphae",
    "minecraft:crimson_stem", "minecraft:dark_oak_leaves",
    "minecraft:dark_oak_log", "minecraft:dark_oak_wood",
    "minecraft:flowering_azalea_leaves", "minecraft:grass_block",
    "minecraft:jungle_leaves", "minecraft:jungle_log",
    "minecraft:jungle_wood", "minecraft:mangrove_leaves",
    "minecraft:mangrove_log", "minecraft:mangrove_wood",
    "minecraft:oak_leaves", "minecraft:oak_log",
    "minecraft:oak_wood", "minecraft:pale_oak_leaves",
    "minecraft:pale_oak_log", "minecraft:pale_oak_wood",
    "minecraft:spruce_leaves", "minecraft:spruce_log",
    "minecraft:spruce_wood", "minecraft:stripped_acacia_log",
    "minecraft:stripped_acacia_wood", "minecraft:stripped_birch_log",
    "minecraft:stripped_birch_wood", "minecraft:stripped_cherry_log",
    "minecraft:stripped_cherry_wood", "minecraft:stripped_crimson_hyphae",
    "minecraft:stripped_crimson_stem", "minecraft:stripped_dark_oak_log",
    "minecraft:stripped_dark_oak_wood", "minecraft:stripped_jungle_log",
    "minecraft:stripped_jungle_wood", "minecraft:stripped_mangrove_log",
    "minecraft:stripped_mangrove_wood", "minecraft:stripped_oak_log",
    "minecraft:stripped_oak_wood", "minecraft:stripped_pale_oak_log",
    "minecraft:stripped_pale_oak_wood", "minecraft:stripped_spruce_log",
    "minecraft:stripped_spruce_wood", "minecraft:stripped_warped_hyphae",
    "minecraft:stripped_warped_stem", "minecraft:warped_hyphae",
    "minecraft:warped_stem",
};

const char* const kBlocks137[] = {
    "minecraft:soul_campfire", "minecraft:soul_fire",
    "minecraft:soul_lantern", "minecraft:soul_torch",
    "minecraft:soul_wall_torch",
};

const char* const kBlocks138[] = {
    "minecraft:acacia_planks", "minecraft:bamboo_planks",
    "minecraft:birch_planks", "minecraft:cherry_planks",
    "minecraft:crimson_planks", "minecraft:dark_oak_planks",
    "minecraft:jungle_planks", "minecraft:mangrove_planks",
    "minecraft:oak_planks", "minecraft:pale_oak_planks",
    "minecraft:spruce_planks", "minecraft:warped_planks",
};

const char* const kBlocks139[] = {
    "minecraft:ice",
};

const char* const kBlocks140[] = {
    "minecraft:end_gateway", "minecraft:end_portal",
    "minecraft:nether_portal",
};

const char* const kBlocks141[] = {
    "minecraft:acacia_pressure_plate", "minecraft:bamboo_pressure_plate",
    "minecraft:birch_pressure_plate", "minecraft:cherry_pressure_plate",
    "minecraft:crimson_pressure_plate", "minecraft:dark_oak_pressure_plate",
    "minecraft:heavy_weighted_pressure_plate", "minecraft:jungle_pressure_plate",
    "minecraft:light_weighted_pressure_plate", "minecraft:mangrove_pressure_plate",
    "minecraft:oak_pressure_plate", "minecraft:pale_oak_pressure_plate",
    "minecraft:polished_blackstone_pressure_plate", "minecraft:spruce_pressure_plate",
    "minecraft:stone_pressure_plate", "minecraft:warped_pressure_plate",
};

const char* const kBlocks142[] = {
    "minecraft:activator_rail", "minecraft:detector_rail",
    "minecraft:powered_rail", "minecraft:rail",
};

const char* const kBlocks143[] = {
    "minecraft:grass_block", "minecraft:sand",
    "minecraft:snow", "minecraft:snow_block",
};

const char* const kBlocks144[] = {
    "minecraft:activator_rail", "minecraft:detector_rail",
    "minecraft:powered_rail", "minecraft:rail",
};

const char* const kBlocks145[] = {
    "minecraft:deepslate_redstone_ore", "minecraft:redstone_ore",
};

const char* const kBlocks146[] = {
    "minecraft:air", "minecraft:bubble_column",
    "minecraft:bush", "minecraft:cave_air",
    "minecraft:crimson_roots", "minecraft:dead_bush",
    "minecraft:fern", "minecraft:fire",
    "minecraft:glow_lichen", "minecraft:hanging_roots",
    "minecraft:large_fern", "minecraft:lava",
    "minecraft:leaf_litter", "minecraft:light",
    "minecraft:nether_sprouts", "minecraft:resin_clump",
    "minecraft:seagrass", "minecraft:short_dry_grass",
    "minecraft:short_grass", "minecraft:snow",
    "minecraft:soul_fire", "minecraft:structure_void",
    "minecraft:tall_dry_grass", "minecraft:tall_grass",
    "minecraft:tall_seagrass", "minecraft:vine",
    "minecraft:void_air", "minecraft:warped_roots",
    "minecraft:water",
};

const char* const kBlocks147[] = {
    "minecraft:acacia_leaves", "minecraft:allium",
    "minecraft:azalea_leaves", "minecraft:azure_bluet",
    "minecraft:birch_leaves", "minecraft:blue_orchid",
    "minecraft:brown_mushroom", "minecraft:brown_mushroom_block",
    "minecraft:bush", "minecraft:cherry_leaves",
    "minecraft:closed_eyeblossom", "minecraft:cornflower",
    "minecraft:crimson_roots", "minecraft:dandelion",
    "minecraft:dark_oak_leaves", "minecraft:dead_bush",
    "minecraft:fern", "minecraft:firefly_bush",
    "minecraft:flowering_azalea_leaves", "minecraft:glow_lichen",
    "minecraft:hanging_roots", "minecraft:jungle_leaves",
    "minecraft:large_fern", "minecraft:leaf_litter",
    "minecraft:lilac", "minecraft:lily_of_the_valley",
    "minecraft:mangrove_leaves", "minecraft:nether_sprouts",
    "minecraft:oak_leaves", "minecraft:open_eyeblossom",
    "minecraft:orange_tulip", "minecraft:oxeye_daisy",
    "minecraft:pale_moss_carpet", "minecraft:pale_oak_leaves",
    "minecraft:peony", "minecraft:pink_tulip",
    "minecraft:pitcher_plant", "minecraft:poppy",
    "minecraft:red_mushroom", "minecraft:red_mushroom_block",
    "minecraft:red_tulip", "minecraft:rose_bush",
    "minecraft:seagrass", "minecraft:short_dry_grass",
    "minecraft:short_grass", "minecraft:spruce_leaves",
    "minecraft:sunflower", "minecraft:tall_dry_grass",
    "minecraft:tall_grass", "minecraft:tall_seagrass",
    "minecraft:torchflower", "minecraft:vine",
    "minecraft:warped_roots", "minecraft:water",
    "minecraft:white_tulip", "minecraft:wither_rose",
};

const char* const kBlocks148[] = {
    "minecraft:acacia_leaves", "minecraft:allium",
    "minecraft:azalea_leaves", "minecraft:azure_bluet",
    "minecraft:birch_leaves", "minecraft:blue_orchid",
    "minecraft:bush", "minecraft:cherry_leaves",
    "minecraft:closed_eyeblossom", "minecraft:cornflower",
    "minecraft:crimson_roots", "minecraft:dandelion",
    "minecraft:dark_oak_leaves", "minecraft:dead_bush",
    "minecraft:fern", "minecraft:firefly_bush",
    "minecraft:flowering_azalea_leaves", "minecraft:glow_lichen",
    "minecraft:hanging_roots", "minecraft:jungle_leaves",
    "minecraft:large_fern", "minecraft:leaf_litter",
    "minecraft:lilac", "minecraft:lily_of_the_valley",
    "minecraft:mangrove_leaves", "minecraft:nether_sprouts",
    "minecraft:oak_leaves", "minecraft:open_eyeblossom",
    "minecraft:orange_tulip", "minecraft:oxeye_daisy",
    "minecraft:pale_moss_carpet", "minecraft:pale_oak_leaves",
    "minecraft:peony", "minecraft:pink_tulip",
    "minecraft:pitcher_plant", "minecraft:poppy",
    "minecraft:red_tulip", "minecraft:rose_bush",
    "minecraft:seagrass", "minecraft:short_dry_grass",
    "minecraft:short_grass", "minecraft:spruce_leaves",
    "minecraft:sunflower", "minecraft:tall_dry_grass",
    "minecraft:tall_grass", "minecraft:tall_seagrass",
    "minecraft:torchflower", "minecraft:vine",
    "minecraft:warped_roots", "minecraft:water",
    "minecraft:white_tulip", "minecraft:wither_rose",
};

const char* const kBlocks149[] = {
    "minecraft:red_sand", "minecraft:sand",
    "minecraft:suspicious_sand",
};

const char* const kBlocks150[] = {
    "minecraft:acacia_sapling", "minecraft:azalea",
    "minecraft:birch_sapling", "minecraft:cherry_sapling",
    "minecraft:dark_oak_sapling", "minecraft:flowering_azalea",
    "minecraft:jungle_sapling", "minecraft:mangrove_propagule",
    "minecraft:oak_sapling", "minecraft:pale_oak_sapling",
    "minecraft:spruce_sapling",
};

const char* const kBlocks151[] = {
    "minecraft:andesite", "minecraft:basalt",
    "minecraft:black_terracotta", "minecraft:blackstone",
    "minecraft:blue_terracotta", "minecraft:brown_terracotta",
    "minecraft:calcite", "minecraft:clay",
    "minecraft:coarse_dirt", "minecraft:crimson_nylium",
    "minecraft:cyan_terracotta", "minecraft:deepslate",
    "minecraft:diorite", "minecraft:dirt",
    "minecraft:dripstone_block", "minecraft:end_stone",
    "minecraft:granite", "minecraft:grass_block",
    "minecraft:gravel", "minecraft:gray_terracotta",
    "minecraft:green_terracotta", "minecraft:light_blue_terracotta",
    "minecraft:light_gray_terracotta", "minecraft:lime_terracotta",
    "minecraft:magenta_terracotta", "minecraft:moss_block",
    "minecraft:mud", "minecraft:muddy_mangrove_roots",
    "minecraft:mycelium", "minecraft:netherrack",
    "minecraft:orange_terracotta", "minecraft:pale_moss_block",
    "minecraft:pink_terracotta", "minecraft:podzol",
    "minecraft:purple_terracotta", "minecraft:red_sand",
    "minecraft:red_sandstone", "minecraft:red_terracotta",
    "minecraft:rooted_dirt", "minecraft:sand",
    "minecraft:sandstone", "minecraft:smooth_basalt",
    "minecraft:soul_sand", "minecraft:soul_soil",
    "minecraft:stone", "minecraft:terracotta",
    "minecraft:tuff", "minecraft:warped_nylium",
    "minecraft:white_terracotta", "minecraft:yellow_terracotta",
};

const char* const kBlocks152[] = {
    "minecraft:andesite", "minecraft:basalt",
    "minecraft:black_terracotta", "minecraft:blackstone",
    "minecraft:blue_terracotta", "minecraft:brown_terracotta",
    "minecraft:calcite", "minecraft:clay",
    "minecraft:coarse_dirt", "minecraft:cobbled_deepslate",
    "minecraft:cracked_deepslate_bricks", "minecraft:cracked_deepslate_tiles",
    "minecraft:crimson_nylium", "minecraft:cyan_terracotta",
    "minecraft:deepslate", "minecraft:deepslate_bricks",
    "minecraft:deepslate_tiles", "minecraft:diorite",
    "minecraft:dirt", "minecraft:dripstone_block",
    "minecraft:end_stone", "minecraft:granite",
    "minecraft:grass_block", "minecraft:gravel",
    "minecraft:gray_terracotta", "minecraft:green_terracotta",
    "minecraft:light_blue_terracotta", "minecraft:light_gray_terracotta",
    "minecraft:lime_terracotta", "minecraft:magenta_terracotta",
    "minecraft:moss_block", "minecraft:mud",
    "minecraft:muddy_mangrove_roots", "minecraft:mycelium",
    "minecraft:netherrack", "minecraft:orange_terracotta",
    "minecraft:pale_moss_block", "minecraft:pink_terracotta",
    "minecraft:podzol", "minecraft:polished_deepslate",
    "minecraft:purple_terracotta", "minecraft:red_sand",
    "minecraft:red_sandstone", "minecraft:red_terracotta",
    "minecraft:rooted_dirt", "minecraft:sand",
    "minecraft:sandstone", "minecraft:smooth_basalt",
    "minecraft:soul_sand", "minecraft:soul_soil",
    "minecraft:stone", "minecraft:terracotta",
    "minecraft:tuff", "minecraft:warped_nylium",
    "minecraft:white_terracotta", "minecraft:yellow_terracotta",
};

const char* const kBlocks153[] = {
    "minecraft:black_shulker_box", "minecraft:blue_shulker_box",
    "minecraft:brown_shulker_box", "minecraft:cyan_shulker_box",
    "minecraft:gray_shulker_box", "minecraft:green_shulker_box",
    "minecraft:light_blue_shulker_box", "minecraft:light_gray_shulker_box",
    "minecraft:lime_shulker_box", "minecraft:magenta_shulker_box",
    "minecraft:orange_shulker_box", "minecraft:pink_shulker_box",
    "minecraft:purple_shulker_box", "minecraft:red_shulker_box",
    "minecraft:shulker_box", "minecraft:white_shulker_box",
    "minecraft:yellow_shulker_box",
};

const char* const kBlocks154[] = {
    "minecraft:acacia_sign", "minecraft:acacia_wall_sign",
    "minecraft:bamboo_sign", "minecraft:bamboo_wall_sign",
    "minecraft:birch_sign", "minecraft:birch_wall_sign",
    "minecraft:cherry_sign", "minecraft:cherry_wall_sign",
    "minecraft:crimson_sign", "minecraft:crimson_wall_sign",
    "minecraft:dark_oak_sign", "minecraft:dark_oak_wall_sign",
    "minecraft:jungle_sign", "minecraft:jungle_wall_sign",
    "minecraft:mangrove_sign", "minecraft:mangrove_wall_sign",
    "minecraft:oak_sign", "minecraft:oak_wall_sign",
    "minecraft:pale_oak_sign", "minecraft:pale_oak_wall_sign",
    "minecraft:spruce_sign", "minecraft:spruce_wall_sign",
    "minecraft:warped_sign", "minecraft:warped_wall_sign",
};

const char* const kBlocks155[] = {
    "minecraft:acacia_slab", "minecraft:andesite_slab",
    "minecraft:bamboo_mosaic_slab", "minecraft:bamboo_slab",
    "minecraft:birch_slab", "minecraft:blackstone_slab",
    "minecraft:brick_slab", "minecraft:cherry_slab",
    "minecraft:cobbled_deepslate_slab", "minecraft:cobblestone_slab",
    "minecraft:crimson_slab", "minecraft:cut_copper_slab",
    "minecraft:cut_red_sandstone_slab", "minecraft:cut_sandstone_slab",
    "minecraft:dark_oak_slab", "minecraft:dark_prismarine_slab",
    "minecraft:deepslate_brick_slab", "minecraft:deepslate_tile_slab",
    "minecraft:diorite_slab", "minecraft:end_stone_brick_slab",
    "minecraft:exposed_cut_copper_slab", "minecraft:granite_slab",
    "minecraft:jungle_slab", "minecraft:mangrove_slab",
    "minecraft:mossy_cobblestone_slab", "minecraft:mossy_stone_brick_slab",
    "minecraft:mud_brick_slab", "minecraft:nether_brick_slab",
    "minecraft:oak_slab", "minecraft:oxidized_cut_copper_slab",
    "minecraft:pale_oak_slab", "minecraft:petrified_oak_slab",
    "minecraft:polished_andesite_slab", "minecraft:polished_blackstone_brick_slab",
    "minecraft:polished_blackstone_slab", "minecraft:polished_deepslate_slab",
    "minecraft:polished_diorite_slab", "minecraft:polished_granite_slab",
    "minecraft:polished_tuff_slab", "minecraft:prismarine_brick_slab",
    "minecraft:prismarine_slab", "minecraft:purpur_slab",
    "minecraft:quartz_slab", "minecraft:red_nether_brick_slab",
    "minecraft:red_sandstone_slab", "minecraft:resin_brick_slab",
    "minecraft:sandstone_slab", "minecraft:smooth_quartz_slab",
    "minecraft:smooth_red_sandstone_slab", "minecraft:smooth_sandstone_slab",
    "minecraft:smooth_stone_slab", "minecraft:spruce_slab",
    "minecraft:stone_brick_slab", "minecraft:stone_slab",
    "minecraft:tuff_brick_slab", "minecraft:tuff_slab",
    "minecraft:warped_slab", "minecraft:waxed_cut_copper_slab",
    "minecraft:waxed_exposed_cut_copper_slab", "minecraft:waxed_oxidized_cut_copper_slab",
    "minecraft:waxed_weathered_cut_copper_slab", "minecraft:weathered_cut_copper_slab",
};

const char* const kBlocks156[] = {
    "minecraft:clay", "minecraft:moss_block",
};

const char* const kBlocks157[] = {
    "minecraft:allium", "minecraft:azure_bluet",
    "minecraft:blue_orchid", "minecraft:closed_eyeblossom",
    "minecraft:cornflower", "minecraft:dandelion",
    "minecraft:lily_of_the_valley", "minecraft:open_eyeblossom",
    "minecraft:orange_tulip", "minecraft:oxeye_daisy",
    "minecraft:pink_tulip", "minecraft:poppy",
    "minecraft:red_tulip", "minecraft:torchflower",
    "minecraft:white_tulip", "minecraft:wither_rose",
};

const char* const kBlocks158[] = {
    "minecraft:red_sand", "minecraft:sand",
};

const char* const kBlocks159[] = {
    "minecraft:acacia_log", "minecraft:birch_log",
    "minecraft:cherry_log", "minecraft:coal_ore",
    "minecraft:copper_ore", "minecraft:dark_oak_log",
    "minecraft:emerald_ore", "minecraft:iron_ore",
    "minecraft:jungle_log", "minecraft:mangrove_log",
    "minecraft:oak_log", "minecraft:packed_ice",
    "minecraft:pale_oak_log", "minecraft:spruce_log",
    "minecraft:stone",
};

const char* const kBlocks160[] = {
    "minecraft:coarse_dirt", "minecraft:dirt",
    "minecraft:grass_block", "minecraft:moss_block",
    "minecraft:mud", "minecraft:muddy_mangrove_roots",
    "minecraft:pale_moss_block", "minecraft:podzol",
    "minecraft:rooted_dirt",
};

const char* const kBlocks161[] = {
    "minecraft:moss_block",
};

const char* const kBlocks162[] = {
    "minecraft:powder_snow", "minecraft:snow",
    "minecraft:snow_block",
};

const char* const kBlocks163[] = {
    "minecraft:honey_block", "minecraft:mud",
    "minecraft:soul_sand",
};

const char* const kBlocks164[] = {
    "minecraft:barrier", "minecraft:ice",
    "minecraft:packed_ice",
};

const char* const kBlocks165[] = {
    "minecraft:soul_sand", "minecraft:soul_soil",
};

const char* const kBlocks166[] = {
    "minecraft:soul_sand", "minecraft:soul_soil",
};

const char* const kBlocks167[] = {
    "minecraft:spruce_log", "minecraft:spruce_wood",
    "minecraft:stripped_spruce_log", "minecraft:stripped_spruce_wood",
};

const char* const kBlocks168[] = {
    "minecraft:acacia_stairs", "minecraft:andesite_stairs",
    "minecraft:bamboo_mosaic_stairs", "minecraft:bamboo_stairs",
    "minecraft:birch_stairs", "minecraft:blackstone_stairs",
    "minecraft:brick_stairs", "minecraft:cherry_stairs",
    "minecraft:cobbled_deepslate_stairs", "minecraft:cobblestone_stairs",
    "minecraft:crimson_stairs", "minecraft:cut_copper_stairs",
    "minecraft:dark_oak_stairs", "minecraft:dark_prismarine_stairs",
    "minecraft:deepslate_brick_stairs", "minecraft:deepslate_tile_stairs",
    "minecraft:diorite_stairs", "minecraft:end_stone_brick_stairs",
    "minecraft:exposed_cut_copper_stairs", "minecraft:granite_stairs",
    "minecraft:jungle_stairs", "minecraft:mangrove_stairs",
    "minecraft:mossy_cobblestone_stairs", "minecraft:mossy_stone_brick_stairs",
    "minecraft:mud_brick_stairs", "minecraft:nether_brick_stairs",
    "minecraft:oak_stairs", "minecraft:oxidized_cut_copper_stairs",
    "minecraft:pale_oak_stairs", "minecraft:polished_andesite_stairs",
    "minecraft:polished_blackstone_brick_stairs", "minecraft:polished_blackstone_stairs",
    "minecraft:polished_deepslate_stairs", "minecraft:polished_diorite_stairs",
    "minecraft:polished_granite_stairs", "minecraft:polished_tuff_stairs",
    "minecraft:prismarine_brick_stairs", "minecraft:prismarine_stairs",
    "minecraft:purpur_stairs", "minecraft:quartz_stairs",
    "minecraft:red_nether_brick_stairs", "minecraft:red_sandstone_stairs",
    "minecraft:resin_brick_stairs", "minecraft:sandstone_stairs",
    "minecraft:smooth_quartz_stairs", "minecraft:smooth_red_sandstone_stairs",
    "minecraft:smooth_sandstone_stairs", "minecraft:spruce_stairs",
    "minecraft:stone_brick_stairs", "minecraft:stone_stairs",
    "minecraft:tuff_brick_stairs", "minecraft:tuff_stairs",
    "minecraft:warped_stairs", "minecraft:waxed_cut_copper_stairs",
    "minecraft:waxed_exposed_cut_copper_stairs", "minecraft:waxed_oxidized_cut_copper_stairs",
    "minecraft:waxed_weathered_cut_copper_stairs", "minecraft:weathered_cut_copper_stairs",
};

const char* const kBlocks169[] = {
    "minecraft:acacia_sign", "minecraft:bamboo_sign",
    "minecraft:birch_sign", "minecraft:cherry_sign",
    "minecraft:crimson_sign", "minecraft:dark_oak_sign",
    "minecraft:jungle_sign", "minecraft:mangrove_sign",
    "minecraft:oak_sign", "minecraft:pale_oak_sign",
    "minecraft:spruce_sign", "minecraft:warped_sign",
};

const char* const kBlocks170[] = {
    "minecraft:chiseled_stone_bricks", "minecraft:cracked_stone_bricks",
    "minecraft:mossy_stone_bricks", "minecraft:stone_bricks",
};

const char* const kBlocks171[] = {
    "minecraft:polished_blackstone_button", "minecraft:stone_button",
};

const char* const kBlocks172[] = {
    "minecraft:andesite", "minecraft:diorite",
    "minecraft:granite", "minecraft:stone",
};

const char* const kBlocks173[] = {
    "minecraft:polished_blackstone_pressure_plate", "minecraft:stone_pressure_plate",
};

const char* const kBlocks174[] = {
    "minecraft:lava",
};

const char* const kBlocks175[] = {
    "minecraft:acacia_leaves", "minecraft:azalea_leaves",
    "minecraft:big_dripleaf", "minecraft:big_dripleaf_stem",
    "minecraft:birch_leaves", "minecraft:carved_pumpkin",
    "minecraft:cherry_leaves", "minecraft:chorus_flower",
    "minecraft:chorus_plant", "minecraft:cocoa",
    "minecraft:dark_oak_leaves", "minecraft:flowering_azalea_leaves",
    "minecraft:glow_lichen", "minecraft:jack_o_lantern",
    "minecraft:jungle_leaves", "minecraft:mangrove_leaves",
    "minecraft:melon", "minecraft:oak_leaves",
    "minecraft:pale_oak_leaves", "minecraft:pumpkin",
    "minecraft:spruce_leaves", "minecraft:vine",
};

const char* const kBlocks176[] = {
    "minecraft:bamboo", "minecraft:bamboo_sapling",
};

const char* const kBlocks177[] = {
    "minecraft:black_terracotta", "minecraft:blue_terracotta",
    "minecraft:brown_terracotta", "minecraft:cyan_terracotta",
    "minecraft:gray_terracotta", "minecraft:green_terracotta",
    "minecraft:light_blue_terracotta", "minecraft:light_gray_terracotta",
    "minecraft:lime_terracotta", "minecraft:magenta_terracotta",
    "minecraft:orange_terracotta", "minecraft:pink_terracotta",
    "minecraft:purple_terracotta", "minecraft:red_terracotta",
    "minecraft:terracotta", "minecraft:white_terracotta",
    "minecraft:yellow_terracotta",
};

const char* const kBlocks178[] = {
    "minecraft:gravel",
};

const char* const kBlocks179[] = {
    "minecraft:acacia_trapdoor", "minecraft:bamboo_trapdoor",
    "minecraft:birch_trapdoor", "minecraft:cherry_trapdoor",
    "minecraft:copper_trapdoor", "minecraft:crimson_trapdoor",
    "minecraft:dark_oak_trapdoor", "minecraft:exposed_copper_trapdoor",
    "minecraft:iron_trapdoor", "minecraft:jungle_trapdoor",
    "minecraft:mangrove_trapdoor", "minecraft:oak_trapdoor",
    "minecraft:oxidized_copper_trapdoor", "minecraft:pale_oak_trapdoor",
    "minecraft:spruce_trapdoor", "minecraft:warped_trapdoor",
    "minecraft:waxed_copper_trapdoor", "minecraft:waxed_exposed_copper_trapdoor",
    "minecraft:waxed_oxidized_copper_trapdoor", "minecraft:waxed_weathered_copper_trapdoor",
    "minecraft:weathered_copper_trapdoor",
};

const char* const kBlocks180[] = {
    "minecraft:black_terracotta", "minecraft:blue_terracotta",
    "minecraft:brown_terracotta", "minecraft:cyan_terracotta",
    "minecraft:gray_terracotta", "minecraft:green_terracotta",
    "minecraft:light_blue_terracotta", "minecraft:light_gray_terracotta",
    "minecraft:lime_terracotta", "minecraft:magenta_terracotta",
    "minecraft:orange_terracotta", "minecraft:pink_terracotta",
    "minecraft:purple_terracotta", "minecraft:red_sand",
    "minecraft:red_terracotta", "minecraft:sand",
    "minecraft:terracotta", "minecraft:white_terracotta",
    "minecraft:yellow_terracotta",
};

const char* const kBlocks181[] = {
    "minecraft:red_sand", "minecraft:sand",
};

const char* const kBlocks182[] = {
    "minecraft:soul_sand", "minecraft:soul_soil",
};

const char* const kBlocks183[] = {
    "minecraft:brain_coral", "minecraft:brain_coral_fan",
    "minecraft:brain_coral_wall_fan", "minecraft:bubble_coral",
    "minecraft:bubble_coral_fan", "minecraft:bubble_coral_wall_fan",
    "minecraft:fire_coral", "minecraft:fire_coral_fan",
    "minecraft:fire_coral_wall_fan", "minecraft:horn_coral",
    "minecraft:horn_coral_fan", "minecraft:horn_coral_wall_fan",
    "minecraft:seagrass", "minecraft:tube_coral",
    "minecraft:tube_coral_fan", "minecraft:tube_coral_wall_fan",
};

const char* const kBlocks184[] = {
    "minecraft:acacia_fence_gate", "minecraft:bamboo_fence_gate",
    "minecraft:birch_fence_gate", "minecraft:cherry_fence_gate",
    "minecraft:crimson_fence_gate", "minecraft:dark_oak_fence_gate",
    "minecraft:jungle_fence_gate", "minecraft:mangrove_fence_gate",
    "minecraft:oak_fence_gate", "minecraft:pale_oak_fence_gate",
    "minecraft:spruce_fence_gate", "minecraft:warped_fence_gate",
};

const char* const kBlocks185[] = {
    "minecraft:grass_block", "minecraft:podzol",
};

const char* const kBlocks186[] = {
    "minecraft:amethyst_block",
};

const char* const kBlocks187[] = {
    "minecraft:brain_coral_wall_fan", "minecraft:bubble_coral_wall_fan",
    "minecraft:fire_coral_wall_fan", "minecraft:horn_coral_wall_fan",
    "minecraft:tube_coral_wall_fan",
};

const char* const kBlocks188[] = {
    "minecraft:acacia_wall_hanging_sign", "minecraft:bamboo_wall_hanging_sign",
    "minecraft:birch_wall_hanging_sign", "minecraft:cherry_wall_hanging_sign",
    "minecraft:crimson_wall_hanging_sign", "minecraft:dark_oak_wall_hanging_sign",
    "minecraft:jungle_wall_hanging_sign", "minecraft:mangrove_wall_hanging_sign",
    "minecraft:oak_wall_hanging_sign", "minecraft:pale_oak_wall_hanging_sign",
    "minecraft:spruce_wall_hanging_sign", "minecraft:warped_wall_hanging_sign",
};

const char* const kBlocks189[] = {
    "minecraft:acacia_pressure_plate", "minecraft:acacia_sign",
    "minecraft:acacia_wall_sign", "minecraft:bamboo_pressure_plate",
    "minecraft:bamboo_sign", "minecraft:bamboo_wall_sign",
    "minecraft:birch_pressure_plate", "minecraft:birch_sign",
    "minecraft:birch_wall_sign", "minecraft:black_banner",
    "minecraft:black_wall_banner", "minecraft:blue_banner",
    "minecraft:blue_wall_banner", "minecraft:brown_banner",
    "minecraft:brown_wall_banner", "minecraft:cactus_flower",
    "minecraft:cherry_pressure_plate", "minecraft:cherry_sign",
    "minecraft:cherry_wall_sign", "minecraft:copper_torch",
    "minecraft:crimson_pressure_plate", "minecraft:crimson_sign",
    "minecraft:crimson_wall_sign", "minecraft:cyan_banner",
    "minecraft:cyan_wall_banner", "minecraft:dark_oak_pressure_plate",
    "minecraft:dark_oak_sign", "minecraft:dark_oak_wall_sign",
    "minecraft:gray_banner", "minecraft:gray_wall_banner",
    "minecraft:green_banner", "minecraft:green_wall_banner",
    "minecraft:heavy_weighted_pressure_plate", "minecraft:jungle_pressure_plate",
    "minecraft:jungle_sign", "minecraft:jungle_wall_sign",
    "minecraft:light_blue_banner", "minecraft:light_blue_wall_banner",
    "minecraft:light_gray_banner", "minecraft:light_gray_wall_banner",
    "minecraft:light_weighted_pressure_plate", "minecraft:lime_banner",
    "minecraft:lime_wall_banner", "minecraft:magenta_banner",
    "minecraft:magenta_wall_banner", "minecraft:mangrove_pressure_plate",
    "minecraft:mangrove_sign", "minecraft:mangrove_wall_sign",
    "minecraft:oak_pressure_plate", "minecraft:oak_sign",
    "minecraft:oak_wall_sign", "minecraft:orange_banner",
    "minecraft:orange_wall_banner", "minecraft:pale_oak_pressure_plate",
    "minecraft:pale_oak_sign", "minecraft:pale_oak_wall_sign",
    "minecraft:pink_banner", "minecraft:pink_wall_banner",
    "minecraft:polished_blackstone_pressure_plate", "minecraft:purple_banner",
    "minecraft:purple_wall_banner", "minecraft:red_banner",
    "minecraft:red_wall_banner", "minecraft:redstone_torch",
    "minecraft:soul_torch", "minecraft:spruce_pressure_plate",
    "minecraft:spruce_sign", "minecraft:spruce_wall_sign",
    "minecraft:stone_pressure_plate", "minecraft:torch",
    "minecraft:tripwire", "minecraft:warped_pressure_plate",
    "minecraft:warped_sign", "minecraft:warped_wall_sign",
    "minecraft:white_banner", "minecraft:white_wall_banner",
    "minecraft:yellow_banner", "minecraft:yellow_wall_banner",
};

const char* const kBlocks190[] = {
    "minecraft:acacia_wall_sign", "minecraft:bamboo_wall_sign",
    "minecraft:birch_wall_sign", "minecraft:cherry_wall_sign",
    "minecraft:crimson_wall_sign", "minecraft:dark_oak_wall_sign",
    "minecraft:jungle_wall_sign", "minecraft:mangrove_wall_sign",
    "minecraft:oak_wall_sign", "minecraft:pale_oak_wall_sign",
    "minecraft:spruce_wall_sign", "minecraft:warped_wall_sign",
};

const char* const kBlocks191[] = {
    "minecraft:andesite_wall", "minecraft:blackstone_wall",
    "minecraft:brick_wall", "minecraft:cobbled_deepslate_wall",
    "minecraft:cobblestone_wall", "minecraft:deepslate_brick_wall",
    "minecraft:deepslate_tile_wall", "minecraft:diorite_wall",
    "minecraft:end_stone_brick_wall", "minecraft:granite_wall",
    "minecraft:mossy_cobblestone_wall", "minecraft:mossy_stone_brick_wall",
    "minecraft:mud_brick_wall", "minecraft:nether_brick_wall",
    "minecraft:polished_blackstone_brick_wall", "minecraft:polished_blackstone_wall",
    "minecraft:polished_deepslate_wall", "minecraft:polished_tuff_wall",
    "minecraft:prismarine_wall", "minecraft:red_nether_brick_wall",
    "minecraft:red_sandstone_wall", "minecraft:resin_brick_wall",
    "minecraft:sandstone_wall", "minecraft:stone_brick_wall",
    "minecraft:tuff_brick_wall", "minecraft:tuff_wall",
};

const char* const kBlocks192[] = {
    "minecraft:stripped_warped_hyphae", "minecraft:stripped_warped_stem",
    "minecraft:warped_hyphae", "minecraft:warped_stem",
};

const char* const kBlocks193[] = {
    "minecraft:nether_wart_block", "minecraft:warped_wart_block",
};

const char* const kBlocks194[] = {
    "minecraft:barrier", "minecraft:bedrock",
    "minecraft:chain_command_block", "minecraft:command_block",
    "minecraft:end_gateway", "minecraft:end_portal",
    "minecraft:end_portal_frame", "minecraft:jigsaw",
    "minecraft:light", "minecraft:moving_piston",
    "minecraft:reinforced_deepslate", "minecraft:repeating_command_block",
    "minecraft:structure_block", "minecraft:test_block",
    "minecraft:test_instance_block",
};

const char* const kBlocks195[] = {
    "minecraft:soul_sand", "minecraft:soul_soil",
};

const char* const kBlocks196[] = {
    "minecraft:coarse_dirt", "minecraft:grass_block",
    "minecraft:podzol", "minecraft:snow",
    "minecraft:snow_block",
};

const char* const kBlocks197[] = {
    "minecraft:acacia_button", "minecraft:bamboo_button",
    "minecraft:birch_button", "minecraft:cherry_button",
    "minecraft:crimson_button", "minecraft:dark_oak_button",
    "minecraft:jungle_button", "minecraft:mangrove_button",
    "minecraft:oak_button", "minecraft:pale_oak_button",
    "minecraft:spruce_button", "minecraft:warped_button",
};

const char* const kBlocks198[] = {
    "minecraft:acacia_door", "minecraft:bamboo_door",
    "minecraft:birch_door", "minecraft:cherry_door",
    "minecraft:crimson_door", "minecraft:dark_oak_door",
    "minecraft:jungle_door", "minecraft:mangrove_door",
    "minecraft:oak_door", "minecraft:pale_oak_door",
    "minecraft:spruce_door", "minecraft:warped_door",
};

const char* const kBlocks199[] = {
    "minecraft:acacia_fence", "minecraft:bamboo_fence",
    "minecraft:birch_fence", "minecraft:cherry_fence",
    "minecraft:crimson_fence", "minecraft:dark_oak_fence",
    "minecraft:jungle_fence", "minecraft:mangrove_fence",
    "minecraft:oak_fence", "minecraft:pale_oak_fence",
    "minecraft:spruce_fence", "minecraft:warped_fence",
};

const char* const kBlocks200[] = {
    "minecraft:acacia_pressure_plate", "minecraft:bamboo_pressure_plate",
    "minecraft:birch_pressure_plate", "minecraft:cherry_pressure_plate",
    "minecraft:crimson_pressure_plate", "minecraft:dark_oak_pressure_plate",
    "minecraft:jungle_pressure_plate", "minecraft:mangrove_pressure_plate",
    "minecraft:oak_pressure_plate", "minecraft:pale_oak_pressure_plate",
    "minecraft:spruce_pressure_plate", "minecraft:warped_pressure_plate",
};

const char* const kBlocks201[] = {
    "minecraft:acacia_shelf", "minecraft:bamboo_shelf",
    "minecraft:birch_shelf", "minecraft:cherry_shelf",
    "minecraft:crimson_shelf", "minecraft:dark_oak_shelf",
    "minecraft:jungle_shelf", "minecraft:mangrove_shelf",
    "minecraft:oak_shelf", "minecraft:pale_oak_shelf",
    "minecraft:spruce_shelf", "minecraft:warped_shelf",
};

const char* const kBlocks202[] = {
    "minecraft:acacia_slab", "minecraft:bamboo_slab",
    "minecraft:birch_slab", "minecraft:cherry_slab",
    "minecraft:crimson_slab", "minecraft:dark_oak_slab",
    "minecraft:jungle_slab", "minecraft:mangrove_slab",
    "minecraft:oak_slab", "minecraft:pale_oak_slab",
    "minecraft:spruce_slab", "minecraft:warped_slab",
};

const char* const kBlocks203[] = {
    "minecraft:acacia_stairs", "minecraft:bamboo_stairs",
    "minecraft:birch_stairs", "minecraft:cherry_stairs",
    "minecraft:crimson_stairs", "minecraft:dark_oak_stairs",
    "minecraft:jungle_stairs", "minecraft:mangrove_stairs",
    "minecraft:oak_stairs", "minecraft:pale_oak_stairs",
    "minecraft:spruce_stairs", "minecraft:warped_stairs",
};

const char* const kBlocks204[] = {
    "minecraft:acacia_trapdoor", "minecraft:bamboo_trapdoor",
    "minecraft:birch_trapdoor", "minecraft:cherry_trapdoor",
    "minecraft:crimson_trapdoor", "minecraft:dark_oak_trapdoor",
    "minecraft:jungle_trapdoor", "minecraft:mangrove_trapdoor",
    "minecraft:oak_trapdoor", "minecraft:pale_oak_trapdoor",
    "minecraft:spruce_trapdoor", "minecraft:warped_trapdoor",
};

const char* const kBlocks205[] = {
    "minecraft:black_wool", "minecraft:blue_wool",
    "minecraft:brown_wool", "minecraft:cyan_wool",
    "minecraft:gray_wool", "minecraft:green_wool",
    "minecraft:light_blue_wool", "minecraft:light_gray_wool",
    "minecraft:lime_wool", "minecraft:magenta_wool",
    "minecraft:orange_wool", "minecraft:pink_wool",
    "minecraft:purple_wool", "minecraft:red_wool",
    "minecraft:white_wool", "minecraft:yellow_wool",
};

const char* const kBlocks206[] = {
    "minecraft:black_carpet", "minecraft:blue_carpet",
    "minecraft:brown_carpet", "minecraft:cyan_carpet",
    "minecraft:gray_carpet", "minecraft:green_carpet",
    "minecraft:light_blue_carpet", "minecraft:light_gray_carpet",
    "minecraft:lime_carpet", "minecraft:magenta_carpet",
    "minecraft:orange_carpet", "minecraft:pink_carpet",
    "minecraft:purple_carpet", "minecraft:red_carpet",
    "minecraft:white_carpet", "minecraft:yellow_carpet",
};

const BlockTagDef kTagDefs[] = {
    {"minecraft:acacia_logs", kBlocks0, 4u},
    {"minecraft:air", kBlocks1, 3u},
    {"minecraft:all_hanging_signs", kBlocks2, 24u},
    {"minecraft:all_signs", kBlocks3, 48u},
    {"minecraft:ancient_city_replaceable", kBlocks4, 12u},
    {"minecraft:animals_spawnable_on", kBlocks5, 1u},
    {"minecraft:anvil", kBlocks6, 3u},
    {"minecraft:armadillo_spawnable_on", kBlocks7, 10u},
    {"minecraft:axolotls_spawnable_on", kBlocks8, 1u},
    {"minecraft:azalea_grows_on", kBlocks9, 32u},
    {"minecraft:azalea_root_replaceable", kBlocks10, 39u},
    {"minecraft:badlands_terracotta", kBlocks11, 7u},
    {"minecraft:bamboo_blocks", kBlocks12, 2u},
    {"minecraft:bamboo_plantable_on", kBlocks13, 17u},
    {"minecraft:banners", kBlocks14, 32u},
    {"minecraft:bars", kBlocks15, 9u},
    {"minecraft:base_stone_nether", kBlocks16, 3u},
    {"minecraft:base_stone_overworld", kBlocks17, 6u},
    {"minecraft:bats_spawnable_on", kBlocks18, 6u},
    {"minecraft:beacon_base_blocks", kBlocks19, 5u},
    {"minecraft:beds", kBlocks20, 16u},
    {"minecraft:bee_attractive", kBlocks21, 29u},
    {"minecraft:bee_growables", kBlocks22, 11u},
    {"minecraft:beehives", kBlocks23, 2u},
    {"minecraft:big_dripleaf_placeable", kBlocks24, 11u},
    {"minecraft:birch_logs", kBlocks25, 4u},
    {"minecraft:blocks_wind_charge_explosions", kBlocks26, 2u},
    {"minecraft:buttons", kBlocks27, 14u},
    {"minecraft:camel_sand_step_sound_blocks", kBlocks28, 19u},
    {"minecraft:camels_spawnable_on", kBlocks29, 3u},
    {"minecraft:campfires", kBlocks30, 2u},
    {"minecraft:can_glide_through", kBlocks31, 7u},
    {"minecraft:candle_cakes", kBlocks32, 17u},
    {"minecraft:candles", kBlocks33, 17u},
    {"minecraft:cauldrons", kBlocks34, 4u},
    {"minecraft:cave_vines", kBlocks35, 2u},
    {"minecraft:ceiling_hanging_signs", kBlocks36, 12u},
    {"minecraft:chains", kBlocks37, 9u},
    {"minecraft:cherry_logs", kBlocks38, 4u},
    {"minecraft:climbable", kBlocks39, 9u},
    {"minecraft:coal_ores", kBlocks40, 2u},
    {"minecraft:combination_step_sound_blocks", kBlocks41, 23u},
    {"minecraft:completes_find_tree_tutorial", kBlocks42, 57u},
    {"minecraft:concrete_powder", kBlocks43, 16u},
    {"minecraft:convertable_to_mud", kBlocks44, 3u},
    {"minecraft:copper", kBlocks45, 8u},
    {"minecraft:copper_chests", kBlocks46, 8u},
    {"minecraft:copper_golem_statues", kBlocks47, 8u},
    {"minecraft:copper_ores", kBlocks48, 2u},
    {"minecraft:coral_blocks", kBlocks49, 5u},
    {"minecraft:coral_plants", kBlocks50, 5u},
    {"minecraft:corals", kBlocks51, 10u},
    {"minecraft:crimson_stems", kBlocks52, 4u},
    {"minecraft:crops", kBlocks53, 8u},
    {"minecraft:crystal_sound_blocks", kBlocks54, 2u},
    {"minecraft:dampens_vibrations", kBlocks55, 32u},
    {"minecraft:dark_oak_logs", kBlocks56, 4u},
    {"minecraft:deepslate_ore_replaceables", kBlocks57, 2u},
    {"minecraft:diamond_ores", kBlocks58, 2u},
    {"minecraft:dirt", kBlocks59, 10u},
    {"minecraft:does_not_block_hoppers", kBlocks60, 2u},
    {"minecraft:doors", kBlocks61, 21u},
    {"minecraft:dragon_immune", kBlocks62, 19u},
    {"minecraft:dragon_transparent", kBlocks63, 3u},
    {"minecraft:dripstone_replaceable", kBlocks64, 6u},
    {"minecraft:dripstone_replaceable_blocks", kBlocks65, 6u},
    {"minecraft:dry_vegetation_may_place_on", kBlocks66, 31u},
    {"minecraft:edible_for_sheep", kBlocks67, 4u},
    {"minecraft:emerald_ores", kBlocks68, 2u},
    {"minecraft:enchantment_power_provider", kBlocks69, 1u},
    {"minecraft:enchantment_power_transmitter", kBlocks70, 29u},
    {"minecraft:enderman_holdable", kBlocks71, 44u},
    {"minecraft:fall_damage_resetting", kBlocks72, 11u},
    {"minecraft:features_cannot_replace", kBlocks73, 7u},
    {"minecraft:fence_gates", kBlocks74, 12u},
    {"minecraft:fences", kBlocks75, 13u},
    {"minecraft:fire", kBlocks76, 2u},
    {"minecraft:flower_pots", kBlocks77, 38u},
    {"minecraft:flowers", kBlocks78, 30u},
    {"minecraft:foxes_spawnable_on", kBlocks79, 5u},
    {"minecraft:frog_prefer_jump_to", kBlocks80, 2u},
    {"minecraft:frogs_spawnable_on", kBlocks81, 4u},
    {"minecraft:geode_invalid_blocks", kBlocks82, 6u},
    {"minecraft:goats_spawnable_on", kBlocks83, 6u},
    {"minecraft:gold_ores", kBlocks84, 3u},
    {"minecraft:guarded_by_piglins", kBlocks85, 35u},
    {"minecraft:happy_ghast_avoids", kBlocks86, 6u},
    {"minecraft:hoglin_repellents", kBlocks87, 4u},
    {"minecraft:ice", kBlocks88, 4u},
    {"minecraft:impermeable", kBlocks89, 19u},
    {"minecraft:incorrect_for_copper_tool", kBlocks90, 17u},
    {"minecraft:incorrect_for_diamond_tool", nullptr, 0u},
    {"minecraft:incorrect_for_gold_tool", kBlocks91, 108u},
    {"minecraft:incorrect_for_iron_tool", kBlocks92, 5u},
    {"minecraft:incorrect_for_netherite_tool", nullptr, 0u},
    {"minecraft:incorrect_for_stone_tool", kBlocks93, 17u},
    {"minecraft:incorrect_for_wooden_tool", kBlocks94, 108u},
    {"minecraft:infiniburn_end", kBlocks95, 3u},
    {"minecraft:infiniburn_nether", kBlocks96, 2u},
    {"minecraft:infiniburn_overworld", kBlocks97, 2u},
    {"minecraft:inside_step_sound_blocks", kBlocks98, 8u},
    {"minecraft:invalid_spawn_inside", kBlocks99, 2u},
    {"minecraft:iron_ores", kBlocks100, 2u},
    {"minecraft:jungle_logs", kBlocks101, 4u},
    {"minecraft:lanterns", kBlocks102, 10u},
    {"minecraft:lapis_ores", kBlocks103, 2u},
    {"minecraft:lava_pool_stone_cannot_replace", kBlocks104, 62u},
    {"minecraft:leaves", kBlocks105, 11u},
    {"minecraft:lightning_rods", kBlocks106, 8u},
    {"minecraft:logs", kBlocks107, 44u},
    {"minecraft:logs_that_burn", kBlocks108, 36u},
    {"minecraft:lush_ground_replaceable", kBlocks109, 21u},
    {"minecraft:maintains_farmland", kBlocks110, 11u},
    {"minecraft:mangrove_logs", kBlocks111, 4u},
    {"minecraft:mangrove_logs_can_grow_through", kBlocks112, 8u},
    {"minecraft:mangrove_roots_can_grow_through", kBlocks113, 7u},
    {"minecraft:mineable/axe", kBlocks114, 286u},
    {"minecraft:mineable/hoe", kBlocks115, 29u},
    {"minecraft:mineable/pickaxe", kBlocks116, 482u},
    {"minecraft:mineable/shovel", kBlocks117, 36u},
    {"minecraft:mineable_with_axe", kBlocks118, 286u},
    {"minecraft:mineable_with_hoe", kBlocks119, 29u},
    {"minecraft:mineable_with_pickaxe", kBlocks120, 482u},
    {"minecraft:mineable_with_shovel", kBlocks121, 36u},
    {"minecraft:mob_interactable_doors", kBlocks122, 20u},
    {"minecraft:mooshrooms_spawnable_on", kBlocks123, 1u},
    {"minecraft:moss_replaceable", kBlocks124, 18u},
    {"minecraft:mushroom_grow_block", kBlocks125, 4u},
    {"minecraft:needs_diamond_tool", kBlocks126, 5u},
    {"minecraft:needs_iron_tool", kBlocks127, 12u},
    {"minecraft:needs_stone_tool", kBlocks128, 91u},
    {"minecraft:nether_carver_replaceables", kBlocks129, 25u},
    {"minecraft:nylium", kBlocks130, 2u},
    {"minecraft:oak_logs", kBlocks131, 4u},
    {"minecraft:occludes_vibration_signals", kBlocks132, 16u},
    {"minecraft:overworld_carver_replaceables", kBlocks133, 52u},
    {"minecraft:overworld_natural_logs", kBlocks134, 9u},
    {"minecraft:pale_oak_logs", kBlocks135, 4u},
    {"minecraft:parrots_spawnable_on", kBlocks136, 57u},
    {"minecraft:piglin_repellents", kBlocks137, 5u},
    {"minecraft:planks", kBlocks138, 12u},
    {"minecraft:polar_bears_spawnable_on_alternate", kBlocks139, 1u},
    {"minecraft:portals", kBlocks140, 3u},
    {"minecraft:pressure_plates", kBlocks141, 16u},
    {"minecraft:prevent_mob_spawning_inside", kBlocks142, 4u},
    {"minecraft:rabbits_spawnable_on", kBlocks143, 4u},
    {"minecraft:rails", kBlocks144, 4u},
    {"minecraft:redstone_ores", kBlocks145, 2u},
    {"minecraft:replaceable", kBlocks146, 29u},
    {"minecraft:replaceable_by_mushrooms", kBlocks147, 56u},
    {"minecraft:replaceable_by_trees", kBlocks148, 52u},
    {"minecraft:sand", kBlocks149, 3u},
    {"minecraft:saplings", kBlocks150, 11u},
    {"minecraft:sculk_replaceable", kBlocks151, 50u},
    {"minecraft:sculk_replaceable_world_gen", kBlocks152, 56u},
    {"minecraft:shulker_boxes", kBlocks153, 17u},
    {"minecraft:signs", kBlocks154, 24u},
    {"minecraft:slabs", kBlocks155, 62u},
    {"minecraft:small_dripleaf_placeable", kBlocks156, 2u},
    {"minecraft:small_flowers", kBlocks157, 16u},
    {"minecraft:smelts_to_glass", kBlocks158, 2u},
    {"minecraft:snaps_goat_horn", kBlocks159, 15u},
    {"minecraft:sniffer_diggable_block", kBlocks160, 9u},
    {"minecraft:sniffer_egg_hatch_boost", kBlocks161, 1u},
    {"minecraft:snow", kBlocks162, 3u},
    {"minecraft:snow_layer_can_survive_on", kBlocks163, 3u},
    {"minecraft:snow_layer_cannot_survive_on", kBlocks164, 3u},
    {"minecraft:soul_fire_base_blocks", kBlocks165, 2u},
    {"minecraft:soul_speed_blocks", kBlocks166, 2u},
    {"minecraft:spruce_logs", kBlocks167, 4u},
    {"minecraft:stairs", kBlocks168, 58u},
    {"minecraft:standing_signs", kBlocks169, 12u},
    {"minecraft:stone_bricks", kBlocks170, 4u},
    {"minecraft:stone_buttons", kBlocks171, 2u},
    {"minecraft:stone_ore_replaceables", kBlocks172, 4u},
    {"minecraft:stone_pressure_plates", kBlocks173, 2u},
    {"minecraft:strider_warm_blocks", kBlocks174, 1u},
    {"minecraft:sword_efficient", kBlocks175, 22u},
    {"minecraft:sword_instantly_mines", kBlocks176, 2u},
    {"minecraft:terracotta", kBlocks177, 17u},
    {"minecraft:trail_ruins_replaceable", kBlocks178, 1u},
    {"minecraft:trapdoors", kBlocks179, 21u},
    {"minecraft:triggers_ambient_desert_dry_vegetation_block_sounds", kBlocks180, 19u},
    {"minecraft:triggers_ambient_desert_sand_block_sounds", kBlocks181, 2u},
    {"minecraft:triggers_ambient_dried_ghast_block_sounds", kBlocks182, 2u},
    {"minecraft:underwater_bonemeals", kBlocks183, 16u},
    {"minecraft:unstable_bottom_center", kBlocks184, 12u},
    {"minecraft:valid_spawn", kBlocks185, 2u},
    {"minecraft:vibration_resonators", kBlocks186, 1u},
    {"minecraft:wall_corals", kBlocks187, 5u},
    {"minecraft:wall_hanging_signs", kBlocks188, 12u},
    {"minecraft:wall_post_override", kBlocks189, 78u},
    {"minecraft:wall_signs", kBlocks190, 12u},
    {"minecraft:walls", kBlocks191, 26u},
    {"minecraft:warped_stems", kBlocks192, 4u},
    {"minecraft:wart_blocks", kBlocks193, 2u},
    {"minecraft:wither_immune", kBlocks194, 15u},
    {"minecraft:wither_summon_base_blocks", kBlocks195, 2u},
    {"minecraft:wolves_spawnable_on", kBlocks196, 5u},
    {"minecraft:wooden_buttons", kBlocks197, 12u},
    {"minecraft:wooden_doors", kBlocks198, 12u},
    {"minecraft:wooden_fences", kBlocks199, 12u},
    {"minecraft:wooden_pressure_plates", kBlocks200, 12u},
    {"minecraft:wooden_shelves", kBlocks201, 12u},
    {"minecraft:wooden_slabs", kBlocks202, 12u},
    {"minecraft:wooden_stairs", kBlocks203, 12u},
    {"minecraft:wooden_trapdoors", kBlocks204, 12u},
    {"minecraft:wool", kBlocks205, 16u},
    {"minecraft:wool_carpets", kBlocks206, 16u},
};
constexpr unsigned int kTagCount = 209u;

} // namespace

extern "C" uint32_t mc_block_tag_count(void) {
    return kTagCount;
}

extern "C" int mc_block_tag_is_known(const char* tag_id) {
    if (tag_id == nullptr) {
        return 0;
    }
    unsigned int lo = 0;
    unsigned int hi = kTagCount;
    while (lo < hi) {
        const unsigned int mid = lo + (hi - lo) / 2u;
        const int c = std::strcmp(tag_id, kTagDefs[mid].id);
        if (c == 0) {
            return 1;
        }
        if (c < 0) {
            hi = mid;
        } else {
            lo = mid + 1u;
        }
    }
    return 0;
}

extern "C" int mc_block_tag_contains(const char* tag_id, const char* block_id) {
    if (tag_id == nullptr || block_id == nullptr) {
        return 0;
    }
    unsigned int lo = 0;
    unsigned int hi = kTagCount;
    const BlockTagDef* def = nullptr;
    while (lo < hi) {
        const unsigned int mid = lo + (hi - lo) / 2u;
        const int c = std::strcmp(tag_id, kTagDefs[mid].id);
        if (c == 0) {
            def = &kTagDefs[mid];
            break;
        }
        if (c < 0) {
            hi = mid;
        } else {
            lo = mid + 1u;
        }
    }
    if (def == nullptr || def->blocks == nullptr) {
        return 0;
    }
    unsigned int blo = 0;
    unsigned int bhi = def->count;
    while (blo < bhi) {
        const unsigned int bmid = blo + (bhi - blo) / 2u;
        const int c = std::strcmp(block_id, def->blocks[bmid]);
        if (c == 0) {
            return 1;
        }
        if (c < 0) {
            bhi = bmid;
        } else {
            blo = bmid + 1u;
        }
    }
    return 0;
}
