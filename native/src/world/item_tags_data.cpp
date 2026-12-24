// ============================================================================
//  native/src/world/item_tags_data.cpp —— 由生成器产出，禁止手工修改。
//  生成器：tools/codegen/gen-item-tags/gen_item_tags.py
//  输入：J:\MC-chajian\build\tmp\mcclient\install\versions\1.21.11\1.21.11.jar（sha256=1473c9489ac50fda…）
//  产物：220 个 item tag（含 22 个影子字段名别名）/2323 条成员；
//        nested 缺失 0 / 缺失 tag 0 / 环 0。
//  语义：vanilla core datapack data/minecraft/tags/item/**.json 递归展开；
//        只覆盖 minecraft 命名空间 item 标签，未知 tag/物品返回 0（不伪造）。
// ============================================================================
#include "item_tags.h"

#include <cstring>

namespace {

struct ItemTagDef {
    const char* id;
    const char* const* items;
    unsigned int count;
};

const char* const kItems0[] = {
    "minecraft:acacia_log", "minecraft:acacia_wood", "minecraft:stripped_acacia_log",
    "minecraft:stripped_acacia_wood",
};

const char* const kItems1[] = {
    "minecraft:anvil", "minecraft:chipped_anvil", "minecraft:damaged_anvil",
};

const char* const kItems2[] = {
    "minecraft:spider_eye",
};

const char* const kItems3[] = {
    "minecraft:chainmail_boots", "minecraft:chainmail_chestplate", "minecraft:chainmail_helmet",
    "minecraft:chainmail_leggings", "minecraft:copper_boots", "minecraft:copper_chestplate",
    "minecraft:copper_helmet", "minecraft:copper_leggings", "minecraft:diamond_boots",
    "minecraft:diamond_chestplate", "minecraft:diamond_helmet", "minecraft:diamond_leggings",
    "minecraft:golden_boots", "minecraft:golden_chestplate", "minecraft:golden_helmet",
    "minecraft:golden_leggings", "minecraft:iron_boots", "minecraft:iron_chestplate",
    "minecraft:iron_helmet", "minecraft:iron_leggings", "minecraft:leather_boots",
    "minecraft:leather_chestplate", "minecraft:leather_helmet", "minecraft:leather_leggings",
    "minecraft:netherite_boots", "minecraft:netherite_chestplate", "minecraft:netherite_helmet",
    "minecraft:netherite_leggings", "minecraft:turtle_helmet",
};

const char* const kItems4[] = {
    "minecraft:arrow", "minecraft:spectral_arrow", "minecraft:tipped_arrow",
};

const char* const kItems5[] = {
    "minecraft:copper_axe", "minecraft:diamond_axe", "minecraft:golden_axe",
    "minecraft:iron_axe", "minecraft:netherite_axe", "minecraft:stone_axe",
    "minecraft:wooden_axe",
};

const char* const kItems6[] = {
    "minecraft:tropical_fish_bucket",
};

const char* const kItems7[] = {
    "minecraft:bamboo_block", "minecraft:stripped_bamboo_block",
};

const char* const kItems8[] = {
    "minecraft:black_banner", "minecraft:blue_banner", "minecraft:brown_banner",
    "minecraft:cyan_banner", "minecraft:gray_banner", "minecraft:green_banner",
    "minecraft:light_blue_banner", "minecraft:light_gray_banner", "minecraft:lime_banner",
    "minecraft:magenta_banner", "minecraft:orange_banner", "minecraft:pink_banner",
    "minecraft:purple_banner", "minecraft:red_banner", "minecraft:white_banner",
    "minecraft:yellow_banner",
};

const char* const kItems9[] = {
    "minecraft:copper_bars", "minecraft:exposed_copper_bars", "minecraft:iron_bars",
    "minecraft:oxidized_copper_bars", "minecraft:waxed_copper_bars", "minecraft:waxed_exposed_copper_bars",
    "minecraft:waxed_oxidized_copper_bars", "minecraft:waxed_weathered_copper_bars", "minecraft:weathered_copper_bars",
};

const char* const kItems10[] = {
    "minecraft:diamond", "minecraft:emerald", "minecraft:gold_ingot",
    "minecraft:iron_ingot", "minecraft:netherite_ingot",
};

const char* const kItems11[] = {
    "minecraft:black_bed", "minecraft:blue_bed", "minecraft:brown_bed",
    "minecraft:cyan_bed", "minecraft:gray_bed", "minecraft:green_bed",
    "minecraft:light_blue_bed", "minecraft:light_gray_bed", "minecraft:lime_bed",
    "minecraft:magenta_bed", "minecraft:orange_bed", "minecraft:pink_bed",
    "minecraft:purple_bed", "minecraft:red_bed", "minecraft:white_bed",
    "minecraft:yellow_bed",
};

const char* const kItems12[] = {
    "minecraft:allium", "minecraft:azure_bluet", "minecraft:blue_orchid",
    "minecraft:cactus_flower", "minecraft:cherry_leaves", "minecraft:chorus_flower",
    "minecraft:cornflower", "minecraft:dandelion", "minecraft:flowering_azalea",
    "minecraft:flowering_azalea_leaves", "minecraft:lilac", "minecraft:lily_of_the_valley",
    "minecraft:mangrove_propagule", "minecraft:open_eyeblossom", "minecraft:orange_tulip",
    "minecraft:oxeye_daisy", "minecraft:peony", "minecraft:pink_petals",
    "minecraft:pink_tulip", "minecraft:pitcher_plant", "minecraft:poppy",
    "minecraft:red_tulip", "minecraft:rose_bush", "minecraft:spore_blossom",
    "minecraft:sunflower", "minecraft:torchflower", "minecraft:white_tulip",
    "minecraft:wildflowers", "minecraft:wither_rose",
};

const char* const kItems13[] = {
    "minecraft:birch_log", "minecraft:birch_wood", "minecraft:stripped_birch_log",
    "minecraft:stripped_birch_wood",
};

const char* const kItems14[] = {
    "minecraft:acacia_boat", "minecraft:acacia_chest_boat", "minecraft:bamboo_chest_raft",
    "minecraft:bamboo_raft", "minecraft:birch_boat", "minecraft:birch_chest_boat",
    "minecraft:cherry_boat", "minecraft:cherry_chest_boat", "minecraft:dark_oak_boat",
    "minecraft:dark_oak_chest_boat", "minecraft:jungle_boat", "minecraft:jungle_chest_boat",
    "minecraft:mangrove_boat", "minecraft:mangrove_chest_boat", "minecraft:oak_boat",
    "minecraft:oak_chest_boat", "minecraft:pale_oak_boat", "minecraft:pale_oak_chest_boat",
    "minecraft:spruce_boat", "minecraft:spruce_chest_boat",
};

const char* const kItems15[] = {
    "minecraft:writable_book",
};

const char* const kItems16[] = {
    "minecraft:book", "minecraft:enchanted_book", "minecraft:knowledge_book",
    "minecraft:writable_book", "minecraft:written_book",
};

const char* const kItems17[] = {
    "minecraft:bow",
};

const char* const kItems18[] = {
    "minecraft:copper_axe", "minecraft:copper_hoe", "minecraft:copper_pickaxe",
    "minecraft:copper_shovel", "minecraft:copper_sword", "minecraft:diamond_axe",
    "minecraft:diamond_hoe", "minecraft:diamond_pickaxe", "minecraft:diamond_shovel",
    "minecraft:diamond_sword", "minecraft:golden_axe", "minecraft:golden_hoe",
    "minecraft:golden_pickaxe", "minecraft:golden_shovel", "minecraft:golden_sword",
    "minecraft:iron_axe", "minecraft:iron_hoe", "minecraft:iron_pickaxe",
    "minecraft:iron_shovel", "minecraft:iron_sword", "minecraft:mace",
    "minecraft:netherite_axe", "minecraft:netherite_hoe", "minecraft:netherite_pickaxe",
    "minecraft:netherite_shovel", "minecraft:netherite_sword", "minecraft:stone_axe",
    "minecraft:stone_hoe", "minecraft:stone_pickaxe", "minecraft:stone_shovel",
    "minecraft:stone_sword", "minecraft:trident", "minecraft:wooden_axe",
    "minecraft:wooden_hoe", "minecraft:wooden_pickaxe", "minecraft:wooden_shovel",
    "minecraft:wooden_sword",
};

const char* const kItems19[] = {
    "minecraft:blaze_powder",
};

const char* const kItems20[] = {
    "minecraft:black_bundle", "minecraft:blue_bundle", "minecraft:brown_bundle",
    "minecraft:bundle", "minecraft:cyan_bundle", "minecraft:gray_bundle",
    "minecraft:green_bundle", "minecraft:light_blue_bundle", "minecraft:light_gray_bundle",
    "minecraft:lime_bundle", "minecraft:magenta_bundle", "minecraft:orange_bundle",
    "minecraft:pink_bundle", "minecraft:purple_bundle", "minecraft:red_bundle",
    "minecraft:white_bundle", "minecraft:yellow_bundle",
};

const char* const kItems21[] = {
    "minecraft:acacia_button", "minecraft:bamboo_button", "minecraft:birch_button",
    "minecraft:cherry_button", "minecraft:crimson_button", "minecraft:dark_oak_button",
    "minecraft:jungle_button", "minecraft:mangrove_button", "minecraft:oak_button",
    "minecraft:pale_oak_button", "minecraft:polished_blackstone_button", "minecraft:spruce_button",
    "minecraft:stone_button", "minecraft:warped_button",
};

const char* const kItems22[] = {
    "minecraft:cactus",
};

const char* const kItems23[] = {
    "minecraft:rabbit_foot",
};

const char* const kItems24[] = {
    "minecraft:black_candle", "minecraft:blue_candle", "minecraft:brown_candle",
    "minecraft:candle", "minecraft:cyan_candle", "minecraft:gray_candle",
    "minecraft:green_candle", "minecraft:light_blue_candle", "minecraft:light_gray_candle",
    "minecraft:lime_candle", "minecraft:magenta_candle", "minecraft:orange_candle",
    "minecraft:pink_candle", "minecraft:purple_candle", "minecraft:red_candle",
    "minecraft:white_candle", "minecraft:yellow_candle",
};

const char* const kItems25[] = {
    "minecraft:cod", "minecraft:salmon",
};

const char* const kItems26[] = {
    "minecraft:copper_chain", "minecraft:exposed_copper_chain", "minecraft:iron_chain",
    "minecraft:oxidized_copper_chain", "minecraft:waxed_copper_chain", "minecraft:waxed_exposed_copper_chain",
    "minecraft:waxed_oxidized_copper_chain", "minecraft:waxed_weathered_copper_chain", "minecraft:weathered_copper_chain",
};

const char* const kItems27[] = {
    "minecraft:cherry_log", "minecraft:cherry_wood", "minecraft:stripped_cherry_log",
    "minecraft:stripped_cherry_wood",
};

const char* const kItems28[] = {
    "minecraft:chainmail_chestplate", "minecraft:copper_chestplate", "minecraft:diamond_chestplate",
    "minecraft:golden_chestplate", "minecraft:iron_chestplate", "minecraft:leather_chestplate",
    "minecraft:netherite_chestplate",
};

const char* const kItems29[] = {
    "minecraft:acacia_chest_boat", "minecraft:bamboo_chest_raft", "minecraft:birch_chest_boat",
    "minecraft:cherry_chest_boat", "minecraft:dark_oak_chest_boat", "minecraft:jungle_chest_boat",
    "minecraft:mangrove_chest_boat", "minecraft:oak_chest_boat", "minecraft:pale_oak_chest_boat",
    "minecraft:spruce_chest_boat",
};

const char* const kItems30[] = {
    "minecraft:beetroot_seeds", "minecraft:melon_seeds", "minecraft:pitcher_pod",
    "minecraft:pumpkin_seeds", "minecraft:torchflower_seeds", "minecraft:wheat_seeds",
};

const char* const kItems31[] = {
    "minecraft:copper_pickaxe", "minecraft:diamond_pickaxe", "minecraft:golden_pickaxe",
    "minecraft:iron_pickaxe", "minecraft:netherite_pickaxe", "minecraft:stone_pickaxe",
    "minecraft:wooden_pickaxe",
};

const char* const kItems32[] = {
    "minecraft:coal_ore", "minecraft:deepslate_coal_ore",
};

const char* const kItems33[] = {
    "minecraft:charcoal", "minecraft:coal",
};

const char* const kItems34[] = {
    "minecraft:compass", "minecraft:recovery_compass",
};

const char* const kItems35[] = {
    "minecraft:acacia_leaves", "minecraft:acacia_log", "minecraft:acacia_wood",
    "minecraft:azalea_leaves", "minecraft:birch_leaves", "minecraft:birch_log",
    "minecraft:birch_wood", "minecraft:cherry_leaves", "minecraft:cherry_log",
    "minecraft:cherry_wood", "minecraft:crimson_hyphae", "minecraft:crimson_stem",
    "minecraft:dark_oak_leaves", "minecraft:dark_oak_log", "minecraft:dark_oak_wood",
    "minecraft:flowering_azalea_leaves", "minecraft:jungle_leaves", "minecraft:jungle_log",
    "minecraft:jungle_wood", "minecraft:mangrove_leaves", "minecraft:mangrove_log",
    "minecraft:mangrove_wood", "minecraft:nether_wart_block", "minecraft:oak_leaves",
    "minecraft:oak_log", "minecraft:oak_wood", "minecraft:pale_oak_leaves",
    "minecraft:pale_oak_log", "minecraft:pale_oak_wood", "minecraft:spruce_leaves",
    "minecraft:spruce_log", "minecraft:spruce_wood", "minecraft:stripped_acacia_log",
    "minecraft:stripped_acacia_wood", "minecraft:stripped_birch_log", "minecraft:stripped_birch_wood",
    "minecraft:stripped_cherry_log", "minecraft:stripped_cherry_wood", "minecraft:stripped_crimson_hyphae",
    "minecraft:stripped_crimson_stem", "minecraft:stripped_dark_oak_log", "minecraft:stripped_dark_oak_wood",
    "minecraft:stripped_jungle_log", "minecraft:stripped_jungle_wood", "minecraft:stripped_mangrove_log",
    "minecraft:stripped_mangrove_wood", "minecraft:stripped_oak_log", "minecraft:stripped_oak_wood",
    "minecraft:stripped_pale_oak_log", "minecraft:stripped_pale_oak_wood", "minecraft:stripped_spruce_log",
    "minecraft:stripped_spruce_wood", "minecraft:stripped_warped_hyphae", "minecraft:stripped_warped_stem",
    "minecraft:warped_hyphae", "minecraft:warped_stem", "minecraft:warped_wart_block",
};

const char* const kItems36[] = {
    "minecraft:copper_block", "minecraft:exposed_copper", "minecraft:oxidized_copper",
    "minecraft:waxed_copper_block", "minecraft:waxed_exposed_copper", "minecraft:waxed_oxidized_copper",
    "minecraft:waxed_weathered_copper", "minecraft:weathered_copper",
};

const char* const kItems37[] = {
    "minecraft:copper_chest", "minecraft:exposed_copper_chest", "minecraft:oxidized_copper_chest",
    "minecraft:waxed_copper_chest", "minecraft:waxed_exposed_copper_chest", "minecraft:waxed_oxidized_copper_chest",
    "minecraft:waxed_weathered_copper_chest", "minecraft:weathered_copper_chest",
};

const char* const kItems38[] = {
    "minecraft:copper_golem_statue", "minecraft:exposed_copper_golem_statue", "minecraft:oxidized_copper_golem_statue",
    "minecraft:waxed_copper_golem_statue", "minecraft:waxed_exposed_copper_golem_statue", "minecraft:waxed_oxidized_copper_golem_statue",
    "minecraft:waxed_weathered_copper_golem_statue", "minecraft:weathered_copper_golem_statue",
};

const char* const kItems39[] = {
    "minecraft:copper_ore", "minecraft:deepslate_copper_ore",
};

const char* const kItems40[] = {
    "minecraft:copper_ingot",
};

const char* const kItems41[] = {
    "minecraft:wheat",
};

const char* const kItems42[] = {
    "minecraft:music_disc_11", "minecraft:music_disc_13", "minecraft:music_disc_blocks",
    "minecraft:music_disc_cat", "minecraft:music_disc_chirp", "minecraft:music_disc_far",
    "minecraft:music_disc_mall", "minecraft:music_disc_mellohi", "minecraft:music_disc_stal",
    "minecraft:music_disc_strad", "minecraft:music_disc_wait", "minecraft:music_disc_ward",
};

const char* const kItems43[] = {
    "minecraft:fire_charge", "minecraft:flint_and_steel",
};

const char* const kItems44[] = {
    "minecraft:crimson_hyphae", "minecraft:crimson_stem", "minecraft:stripped_crimson_hyphae",
    "minecraft:stripped_crimson_stem",
};

const char* const kItems45[] = {
    "minecraft:crossbow",
};

const char* const kItems46[] = {
    "minecraft:black_carpet", "minecraft:black_wool", "minecraft:blue_carpet",
    "minecraft:blue_wool", "minecraft:brown_carpet", "minecraft:brown_wool",
    "minecraft:cyan_carpet", "minecraft:cyan_wool", "minecraft:gray_carpet",
    "minecraft:gray_wool", "minecraft:green_carpet", "minecraft:green_wool",
    "minecraft:light_blue_carpet", "minecraft:light_blue_wool", "minecraft:light_gray_carpet",
    "minecraft:light_gray_wool", "minecraft:lime_carpet", "minecraft:lime_wool",
    "minecraft:magenta_carpet", "minecraft:magenta_wool", "minecraft:orange_carpet",
    "minecraft:orange_wool", "minecraft:pink_carpet", "minecraft:pink_wool",
    "minecraft:purple_carpet", "minecraft:purple_wool", "minecraft:red_carpet",
    "minecraft:red_wool", "minecraft:white_carpet", "minecraft:white_wool",
    "minecraft:yellow_carpet", "minecraft:yellow_wool",
};

const char* const kItems47[] = {
    "minecraft:dark_oak_log", "minecraft:dark_oak_wood", "minecraft:stripped_dark_oak_log",
    "minecraft:stripped_dark_oak_wood",
};

const char* const kItems48[] = {
    "minecraft:angler_pottery_sherd", "minecraft:archer_pottery_sherd", "minecraft:arms_up_pottery_sherd",
    "minecraft:blade_pottery_sherd", "minecraft:brewer_pottery_sherd", "minecraft:brick",
    "minecraft:burn_pottery_sherd", "minecraft:danger_pottery_sherd", "minecraft:explorer_pottery_sherd",
    "minecraft:flow_pottery_sherd", "minecraft:friend_pottery_sherd", "minecraft:guster_pottery_sherd",
    "minecraft:heart_pottery_sherd", "minecraft:heartbreak_pottery_sherd", "minecraft:howl_pottery_sherd",
    "minecraft:miner_pottery_sherd", "minecraft:mourner_pottery_sherd", "minecraft:plenty_pottery_sherd",
    "minecraft:prize_pottery_sherd", "minecraft:scrape_pottery_sherd", "minecraft:sheaf_pottery_sherd",
    "minecraft:shelter_pottery_sherd", "minecraft:skull_pottery_sherd", "minecraft:snort_pottery_sherd",
};

const char* const kItems49[] = {
    "minecraft:angler_pottery_sherd", "minecraft:archer_pottery_sherd", "minecraft:arms_up_pottery_sherd",
    "minecraft:blade_pottery_sherd", "minecraft:brewer_pottery_sherd", "minecraft:burn_pottery_sherd",
    "minecraft:danger_pottery_sherd", "minecraft:explorer_pottery_sherd", "minecraft:flow_pottery_sherd",
    "minecraft:friend_pottery_sherd", "minecraft:guster_pottery_sherd", "minecraft:heart_pottery_sherd",
    "minecraft:heartbreak_pottery_sherd", "minecraft:howl_pottery_sherd", "minecraft:miner_pottery_sherd",
    "minecraft:mourner_pottery_sherd", "minecraft:plenty_pottery_sherd", "minecraft:prize_pottery_sherd",
    "minecraft:scrape_pottery_sherd", "minecraft:sheaf_pottery_sherd", "minecraft:shelter_pottery_sherd",
    "minecraft:skull_pottery_sherd", "minecraft:snort_pottery_sherd",
};

const char* const kItems50[] = {
    "minecraft:deepslate_diamond_ore", "minecraft:diamond_ore",
};

const char* const kItems51[] = {
    "minecraft:diamond",
};

const char* const kItems52[] = {
    "minecraft:coarse_dirt", "minecraft:dirt", "minecraft:grass_block",
    "minecraft:moss_block", "minecraft:mud", "minecraft:muddy_mangrove_roots",
    "minecraft:mycelium", "minecraft:pale_moss_block", "minecraft:podzol",
    "minecraft:rooted_dirt",
};

const char* const kItems53[] = {
    "minecraft:acacia_door", "minecraft:bamboo_door", "minecraft:birch_door",
    "minecraft:cherry_door", "minecraft:copper_door", "minecraft:crimson_door",
    "minecraft:dark_oak_door", "minecraft:exposed_copper_door", "minecraft:iron_door",
    "minecraft:jungle_door", "minecraft:mangrove_door", "minecraft:oak_door",
    "minecraft:oxidized_copper_door", "minecraft:pale_oak_door", "minecraft:spruce_door",
    "minecraft:warped_door", "minecraft:waxed_copper_door", "minecraft:waxed_exposed_copper_door",
    "minecraft:waxed_oxidized_copper_door", "minecraft:waxed_weathered_copper_door", "minecraft:weathered_copper_door",
};

const char* const kItems54[] = {
    "minecraft:trident",
};

const char* const kItems55[] = {
    "minecraft:amethyst_shard",
};

const char* const kItems56[] = {
    "minecraft:bow", "minecraft:brush", "minecraft:carrot_on_a_stick",
    "minecraft:chainmail_boots", "minecraft:chainmail_chestplate", "minecraft:chainmail_helmet",
    "minecraft:chainmail_leggings", "minecraft:copper_axe", "minecraft:copper_boots",
    "minecraft:copper_chestplate", "minecraft:copper_helmet", "minecraft:copper_hoe",
    "minecraft:copper_leggings", "minecraft:copper_pickaxe", "minecraft:copper_shovel",
    "minecraft:copper_spear", "minecraft:copper_sword", "minecraft:crossbow",
    "minecraft:diamond_axe", "minecraft:diamond_boots", "minecraft:diamond_chestplate",
    "minecraft:diamond_helmet", "minecraft:diamond_hoe", "minecraft:diamond_leggings",
    "minecraft:diamond_pickaxe", "minecraft:diamond_shovel", "minecraft:diamond_spear",
    "minecraft:diamond_sword", "minecraft:elytra", "minecraft:fishing_rod",
    "minecraft:flint_and_steel", "minecraft:golden_axe", "minecraft:golden_boots",
    "minecraft:golden_chestplate", "minecraft:golden_helmet", "minecraft:golden_hoe",
    "minecraft:golden_leggings", "minecraft:golden_pickaxe", "minecraft:golden_shovel",
    "minecraft:golden_spear", "minecraft:golden_sword", "minecraft:iron_axe",
    "minecraft:iron_boots", "minecraft:iron_chestplate", "minecraft:iron_helmet",
    "minecraft:iron_hoe", "minecraft:iron_leggings", "minecraft:iron_pickaxe",
    "minecraft:iron_shovel", "minecraft:iron_spear", "minecraft:iron_sword",
    "minecraft:leather_boots", "minecraft:leather_chestplate", "minecraft:leather_helmet",
    "minecraft:leather_leggings", "minecraft:mace", "minecraft:netherite_axe",
    "minecraft:netherite_boots", "minecraft:netherite_chestplate", "minecraft:netherite_helmet",
    "minecraft:netherite_hoe", "minecraft:netherite_leggings", "minecraft:netherite_pickaxe",
    "minecraft:netherite_shovel", "minecraft:netherite_spear", "minecraft:netherite_sword",
    "minecraft:shears", "minecraft:shield", "minecraft:stone_axe",
    "minecraft:stone_hoe", "minecraft:stone_pickaxe", "minecraft:stone_shovel",
    "minecraft:stone_spear", "minecraft:stone_sword", "minecraft:trident",
    "minecraft:turtle_helmet", "minecraft:warped_fungus_on_a_stick", "minecraft:wooden_axe",
    "minecraft:wooden_hoe", "minecraft:wooden_pickaxe", "minecraft:wooden_shovel",
    "minecraft:wooden_spear", "minecraft:wooden_sword",
};

const char* const kItems57[] = {
    "minecraft:leather_boots", "minecraft:leather_chestplate", "minecraft:leather_helmet",
    "minecraft:leather_horse_armor", "minecraft:leather_leggings", "minecraft:wolf_armor",
};

const char* const kItems58[] = {
    "minecraft:blue_egg", "minecraft:brown_egg", "minecraft:egg",
};

const char* const kItems59[] = {
    "minecraft:deepslate_emerald_ore", "minecraft:emerald_ore",
};

const char* const kItems60[] = {
    "minecraft:carved_pumpkin", "minecraft:chainmail_boots", "minecraft:chainmail_chestplate",
    "minecraft:chainmail_helmet", "minecraft:chainmail_leggings", "minecraft:copper_boots",
    "minecraft:copper_chestplate", "minecraft:copper_helmet", "minecraft:copper_leggings",
    "minecraft:creeper_head", "minecraft:diamond_boots", "minecraft:diamond_chestplate",
    "minecraft:diamond_helmet", "minecraft:diamond_leggings", "minecraft:dragon_head",
    "minecraft:elytra", "minecraft:golden_boots", "minecraft:golden_chestplate",
    "minecraft:golden_helmet", "minecraft:golden_leggings", "minecraft:iron_boots",
    "minecraft:iron_chestplate", "minecraft:iron_helmet", "minecraft:iron_leggings",
    "minecraft:leather_boots", "minecraft:leather_chestplate", "minecraft:leather_helmet",
    "minecraft:leather_leggings", "minecraft:netherite_boots", "minecraft:netherite_chestplate",
    "minecraft:netherite_helmet", "minecraft:netherite_leggings", "minecraft:piglin_head",
    "minecraft:player_head", "minecraft:skeleton_skull", "minecraft:turtle_helmet",
    "minecraft:wither_skeleton_skull", "minecraft:zombie_head",
};

const char* const kItems61[] = {
    "minecraft:copper_spear", "minecraft:copper_sword", "minecraft:diamond_spear",
    "minecraft:diamond_sword", "minecraft:golden_spear", "minecraft:golden_sword",
    "minecraft:iron_spear", "minecraft:iron_sword", "minecraft:mace",
    "minecraft:netherite_spear", "minecraft:netherite_sword", "minecraft:stone_spear",
    "minecraft:stone_sword", "minecraft:wooden_spear", "minecraft:wooden_sword",
};

const char* const kItems62[] = {
    "minecraft:fishing_rod",
};

const char* const kItems63[] = {
    "minecraft:chainmail_boots", "minecraft:copper_boots", "minecraft:diamond_boots",
    "minecraft:golden_boots", "minecraft:iron_boots", "minecraft:leather_boots",
    "minecraft:netherite_boots",
};

const char* const kItems64[] = {
    "minecraft:chainmail_helmet", "minecraft:copper_helmet", "minecraft:diamond_helmet",
    "minecraft:golden_helmet", "minecraft:iron_helmet", "minecraft:leather_helmet",
    "minecraft:netherite_helmet", "minecraft:turtle_helmet",
};

const char* const kItems65[] = {
    "minecraft:chainmail_leggings", "minecraft:copper_leggings", "minecraft:diamond_leggings",
    "minecraft:golden_leggings", "minecraft:iron_leggings", "minecraft:leather_leggings",
    "minecraft:netherite_leggings",
};

const char* const kItems66[] = {
    "minecraft:copper_spear", "minecraft:diamond_spear", "minecraft:golden_spear",
    "minecraft:iron_spear", "minecraft:netherite_spear", "minecraft:stone_spear",
    "minecraft:wooden_spear",
};

const char* const kItems67[] = {
    "minecraft:mace",
};

const char* const kItems68[] = {
    "minecraft:copper_spear", "minecraft:copper_sword", "minecraft:diamond_spear",
    "minecraft:diamond_sword", "minecraft:golden_spear", "minecraft:golden_sword",
    "minecraft:iron_spear", "minecraft:iron_sword", "minecraft:netherite_spear",
    "minecraft:netherite_sword", "minecraft:stone_spear", "minecraft:stone_sword",
    "minecraft:wooden_spear", "minecraft:wooden_sword",
};

const char* const kItems69[] = {
    "minecraft:copper_axe", "minecraft:copper_hoe", "minecraft:copper_pickaxe",
    "minecraft:copper_shovel", "minecraft:diamond_axe", "minecraft:diamond_hoe",
    "minecraft:diamond_pickaxe", "minecraft:diamond_shovel", "minecraft:golden_axe",
    "minecraft:golden_hoe", "minecraft:golden_pickaxe", "minecraft:golden_shovel",
    "minecraft:iron_axe", "minecraft:iron_hoe", "minecraft:iron_pickaxe",
    "minecraft:iron_shovel", "minecraft:netherite_axe", "minecraft:netherite_hoe",
    "minecraft:netherite_pickaxe", "minecraft:netherite_shovel", "minecraft:shears",
    "minecraft:stone_axe", "minecraft:stone_hoe", "minecraft:stone_pickaxe",
    "minecraft:stone_shovel", "minecraft:wooden_axe", "minecraft:wooden_hoe",
    "minecraft:wooden_pickaxe", "minecraft:wooden_shovel",
};

const char* const kItems70[] = {
    "minecraft:copper_axe", "minecraft:copper_hoe", "minecraft:copper_pickaxe",
    "minecraft:copper_shovel", "minecraft:diamond_axe", "minecraft:diamond_hoe",
    "minecraft:diamond_pickaxe", "minecraft:diamond_shovel", "minecraft:golden_axe",
    "minecraft:golden_hoe", "minecraft:golden_pickaxe", "minecraft:golden_shovel",
    "minecraft:iron_axe", "minecraft:iron_hoe", "minecraft:iron_pickaxe",
    "minecraft:iron_shovel", "minecraft:netherite_axe", "minecraft:netherite_hoe",
    "minecraft:netherite_pickaxe", "minecraft:netherite_shovel", "minecraft:stone_axe",
    "minecraft:stone_hoe", "minecraft:stone_pickaxe", "minecraft:stone_shovel",
    "minecraft:wooden_axe", "minecraft:wooden_hoe", "minecraft:wooden_pickaxe",
    "minecraft:wooden_shovel",
};

const char* const kItems71[] = {
    "minecraft:copper_axe", "minecraft:copper_spear", "minecraft:copper_sword",
    "minecraft:diamond_axe", "minecraft:diamond_spear", "minecraft:diamond_sword",
    "minecraft:golden_axe", "minecraft:golden_spear", "minecraft:golden_sword",
    "minecraft:iron_axe", "minecraft:iron_spear", "minecraft:iron_sword",
    "minecraft:netherite_axe", "minecraft:netherite_spear", "minecraft:netherite_sword",
    "minecraft:stone_axe", "minecraft:stone_spear", "minecraft:stone_sword",
    "minecraft:wooden_axe", "minecraft:wooden_spear", "minecraft:wooden_sword",
};

const char* const kItems72[] = {
    "minecraft:copper_sword", "minecraft:diamond_sword", "minecraft:golden_sword",
    "minecraft:iron_sword", "minecraft:netherite_sword", "minecraft:stone_sword",
    "minecraft:wooden_sword",
};

const char* const kItems73[] = {
    "minecraft:bow", "minecraft:brush", "minecraft:carrot_on_a_stick",
    "minecraft:carved_pumpkin", "minecraft:chainmail_boots", "minecraft:chainmail_chestplate",
    "minecraft:chainmail_helmet", "minecraft:chainmail_leggings", "minecraft:compass",
    "minecraft:copper_axe", "minecraft:copper_boots", "minecraft:copper_chestplate",
    "minecraft:copper_helmet", "minecraft:copper_hoe", "minecraft:copper_leggings",
    "minecraft:copper_pickaxe", "minecraft:copper_shovel", "minecraft:copper_spear",
    "minecraft:copper_sword", "minecraft:creeper_head", "minecraft:crossbow",
    "minecraft:diamond_axe", "minecraft:diamond_boots", "minecraft:diamond_chestplate",
    "minecraft:diamond_helmet", "minecraft:diamond_hoe", "minecraft:diamond_leggings",
    "minecraft:diamond_pickaxe", "minecraft:diamond_shovel", "minecraft:diamond_spear",
    "minecraft:diamond_sword", "minecraft:dragon_head", "minecraft:elytra",
    "minecraft:fishing_rod", "minecraft:flint_and_steel", "minecraft:golden_axe",
    "minecraft:golden_boots", "minecraft:golden_chestplate", "minecraft:golden_helmet",
    "minecraft:golden_hoe", "minecraft:golden_leggings", "minecraft:golden_pickaxe",
    "minecraft:golden_shovel", "minecraft:golden_spear", "minecraft:golden_sword",
    "minecraft:iron_axe", "minecraft:iron_boots", "minecraft:iron_chestplate",
    "minecraft:iron_helmet", "minecraft:iron_hoe", "minecraft:iron_leggings",
    "minecraft:iron_pickaxe", "minecraft:iron_shovel", "minecraft:iron_spear",
    "minecraft:iron_sword", "minecraft:leather_boots", "minecraft:leather_chestplate",
    "minecraft:leather_helmet", "minecraft:leather_leggings", "minecraft:mace",
    "minecraft:netherite_axe", "minecraft:netherite_boots", "minecraft:netherite_chestplate",
    "minecraft:netherite_helmet", "minecraft:netherite_hoe", "minecraft:netherite_leggings",
    "minecraft:netherite_pickaxe", "minecraft:netherite_shovel", "minecraft:netherite_spear",
    "minecraft:netherite_sword", "minecraft:piglin_head", "minecraft:player_head",
    "minecraft:shears", "minecraft:shield", "minecraft:skeleton_skull",
    "minecraft:stone_axe", "minecraft:stone_hoe", "minecraft:stone_pickaxe",
    "minecraft:stone_shovel", "minecraft:stone_spear", "minecraft:stone_sword",
    "minecraft:trident", "minecraft:turtle_helmet", "minecraft:warped_fungus_on_a_stick",
    "minecraft:wither_skeleton_skull", "minecraft:wooden_axe", "minecraft:wooden_hoe",
    "minecraft:wooden_pickaxe", "minecraft:wooden_shovel", "minecraft:wooden_spear",
    "minecraft:wooden_sword", "minecraft:zombie_head",
};

const char* const kItems74[] = {
    "minecraft:copper_axe", "minecraft:copper_spear", "minecraft:copper_sword",
    "minecraft:diamond_axe", "minecraft:diamond_spear", "minecraft:diamond_sword",
    "minecraft:golden_axe", "minecraft:golden_spear", "minecraft:golden_sword",
    "minecraft:iron_axe", "minecraft:iron_spear", "minecraft:iron_sword",
    "minecraft:mace", "minecraft:netherite_axe", "minecraft:netherite_spear",
    "minecraft:netherite_sword", "minecraft:stone_axe", "minecraft:stone_spear",
    "minecraft:stone_sword", "minecraft:wooden_axe", "minecraft:wooden_spear",
    "minecraft:wooden_sword",
};

const char* const kItems75[] = {
    "minecraft:acacia_fence_gate", "minecraft:bamboo_fence_gate", "minecraft:birch_fence_gate",
    "minecraft:cherry_fence_gate", "minecraft:crimson_fence_gate", "minecraft:dark_oak_fence_gate",
    "minecraft:jungle_fence_gate", "minecraft:mangrove_fence_gate", "minecraft:oak_fence_gate",
    "minecraft:pale_oak_fence_gate", "minecraft:spruce_fence_gate", "minecraft:warped_fence_gate",
};

const char* const kItems76[] = {
    "minecraft:acacia_fence", "minecraft:bamboo_fence", "minecraft:birch_fence",
    "minecraft:cherry_fence", "minecraft:crimson_fence", "minecraft:dark_oak_fence",
    "minecraft:jungle_fence", "minecraft:mangrove_fence", "minecraft:nether_brick_fence",
    "minecraft:oak_fence", "minecraft:pale_oak_fence", "minecraft:spruce_fence",
    "minecraft:warped_fence",
};

const char* const kItems77[] = {
    "minecraft:cod", "minecraft:cooked_cod", "minecraft:cooked_salmon",
    "minecraft:pufferfish", "minecraft:salmon", "minecraft:tropical_fish",
};

const char* const kItems78[] = {
    "minecraft:allium", "minecraft:azure_bluet", "minecraft:blue_orchid",
    "minecraft:cactus_flower", "minecraft:cherry_leaves", "minecraft:chorus_flower",
    "minecraft:closed_eyeblossom", "minecraft:cornflower", "minecraft:dandelion",
    "minecraft:flowering_azalea", "minecraft:flowering_azalea_leaves", "minecraft:lilac",
    "minecraft:lily_of_the_valley", "minecraft:mangrove_propagule", "minecraft:open_eyeblossom",
    "minecraft:orange_tulip", "minecraft:oxeye_daisy", "minecraft:peony",
    "minecraft:pink_petals", "minecraft:pink_tulip", "minecraft:pitcher_plant",
    "minecraft:poppy", "minecraft:red_tulip", "minecraft:rose_bush",
    "minecraft:spore_blossom", "minecraft:sunflower", "minecraft:torchflower",
    "minecraft:white_tulip", "minecraft:wildflowers", "minecraft:wither_rose",
};

const char* const kItems79[] = {
    "minecraft:glow_berries", "minecraft:sweet_berries",
};

const char* const kItems80[] = {
    "minecraft:leather_boots", "minecraft:leather_chestplate", "minecraft:leather_helmet",
    "minecraft:leather_horse_armor", "minecraft:leather_leggings",
};

const char* const kItems81[] = {
    "minecraft:slime_ball",
};

const char* const kItems82[] = {
    "minecraft:carved_pumpkin",
};

const char* const kItems83[] = {
    "minecraft:deepslate_gold_ore", "minecraft:gold_ore", "minecraft:nether_gold_ore",
};

const char* const kItems84[] = {
    "minecraft:gold_ingot",
};

const char* const kItems85[] = {
    "minecraft:acacia_hanging_sign", "minecraft:bamboo_hanging_sign", "minecraft:birch_hanging_sign",
    "minecraft:cherry_hanging_sign", "minecraft:crimson_hanging_sign", "minecraft:dark_oak_hanging_sign",
    "minecraft:jungle_hanging_sign", "minecraft:mangrove_hanging_sign", "minecraft:oak_hanging_sign",
    "minecraft:pale_oak_hanging_sign", "minecraft:spruce_hanging_sign", "minecraft:warped_hanging_sign",
};

const char* const kItems86[] = {
    "minecraft:snowball",
};

const char* const kItems87[] = {
    "minecraft:black_harness", "minecraft:blue_harness", "minecraft:brown_harness",
    "minecraft:cyan_harness", "minecraft:gray_harness", "minecraft:green_harness",
    "minecraft:light_blue_harness", "minecraft:light_gray_harness", "minecraft:lime_harness",
    "minecraft:magenta_harness", "minecraft:orange_harness", "minecraft:pink_harness",
    "minecraft:purple_harness", "minecraft:red_harness", "minecraft:snowball",
    "minecraft:white_harness", "minecraft:yellow_harness",
};

const char* const kItems88[] = {
    "minecraft:black_harness", "minecraft:blue_harness", "minecraft:brown_harness",
    "minecraft:cyan_harness", "minecraft:gray_harness", "minecraft:green_harness",
    "minecraft:light_blue_harness", "minecraft:light_gray_harness", "minecraft:lime_harness",
    "minecraft:magenta_harness", "minecraft:orange_harness", "minecraft:pink_harness",
    "minecraft:purple_harness", "minecraft:red_harness", "minecraft:white_harness",
    "minecraft:yellow_harness",
};

const char* const kItems89[] = {
    "minecraft:copper_hoe", "minecraft:diamond_hoe", "minecraft:golden_hoe",
    "minecraft:iron_hoe", "minecraft:netherite_hoe", "minecraft:stone_hoe",
    "minecraft:wooden_hoe",
};

const char* const kItems90[] = {
    "minecraft:crimson_fungus",
};

const char* const kItems91[] = {
    "minecraft:apple", "minecraft:carrot", "minecraft:enchanted_golden_apple",
    "minecraft:golden_apple", "minecraft:golden_carrot", "minecraft:hay_block",
    "minecraft:sugar", "minecraft:wheat",
};

const char* const kItems92[] = {
    "minecraft:enchanted_golden_apple", "minecraft:golden_apple", "minecraft:golden_carrot",
};

const char* const kItems93[] = {
    "minecraft:leather",
};

const char* const kItems94[] = {
    "minecraft:deepslate_iron_ore", "minecraft:iron_ore",
};

const char* const kItems95[] = {
    "minecraft:iron_ingot",
};

const char* const kItems96[] = {
    "minecraft:jungle_log", "minecraft:jungle_wood", "minecraft:stripped_jungle_log",
    "minecraft:stripped_jungle_wood",
};

const char* const kItems97[] = {
    "minecraft:copper_lantern", "minecraft:exposed_copper_lantern", "minecraft:lantern",
    "minecraft:oxidized_copper_lantern", "minecraft:soul_lantern", "minecraft:waxed_copper_lantern",
    "minecraft:waxed_exposed_copper_lantern", "minecraft:waxed_oxidized_copper_lantern", "minecraft:waxed_weathered_copper_lantern",
    "minecraft:weathered_copper_lantern",
};

const char* const kItems98[] = {
    "minecraft:deepslate_lapis_ore", "minecraft:lapis_ore",
};

const char* const kItems99[] = {
    "minecraft:acacia_leaves", "minecraft:azalea_leaves", "minecraft:birch_leaves",
    "minecraft:cherry_leaves", "minecraft:dark_oak_leaves", "minecraft:flowering_azalea_leaves",
    "minecraft:jungle_leaves", "minecraft:mangrove_leaves", "minecraft:oak_leaves",
    "minecraft:pale_oak_leaves", "minecraft:spruce_leaves",
};

const char* const kItems100[] = {
    "minecraft:writable_book", "minecraft:written_book",
};

const char* const kItems101[] = {
    "minecraft:exposed_lightning_rod", "minecraft:lightning_rod", "minecraft:oxidized_lightning_rod",
    "minecraft:waxed_exposed_lightning_rod", "minecraft:waxed_lightning_rod", "minecraft:waxed_oxidized_lightning_rod",
    "minecraft:waxed_weathered_lightning_rod", "minecraft:weathered_lightning_rod",
};

const char* const kItems102[] = {
    "minecraft:hay_block", "minecraft:wheat",
};

const char* const kItems103[] = {
    "minecraft:hay_block",
};

const char* const kItems104[] = {
    "minecraft:acacia_log", "minecraft:acacia_wood", "minecraft:birch_log",
    "minecraft:birch_wood", "minecraft:cherry_log", "minecraft:cherry_wood",
    "minecraft:crimson_hyphae", "minecraft:crimson_stem", "minecraft:dark_oak_log",
    "minecraft:dark_oak_wood", "minecraft:jungle_log", "minecraft:jungle_wood",
    "minecraft:mangrove_log", "minecraft:mangrove_wood", "minecraft:oak_log",
    "minecraft:oak_wood", "minecraft:pale_oak_log", "minecraft:pale_oak_wood",
    "minecraft:spruce_log", "minecraft:spruce_wood", "minecraft:stripped_acacia_log",
    "minecraft:stripped_acacia_wood", "minecraft:stripped_birch_log", "minecraft:stripped_birch_wood",
    "minecraft:stripped_cherry_log", "minecraft:stripped_cherry_wood", "minecraft:stripped_crimson_hyphae",
    "minecraft:stripped_crimson_stem", "minecraft:stripped_dark_oak_log", "minecraft:stripped_dark_oak_wood",
    "minecraft:stripped_jungle_log", "minecraft:stripped_jungle_wood", "minecraft:stripped_mangrove_log",
    "minecraft:stripped_mangrove_wood", "minecraft:stripped_oak_log", "minecraft:stripped_oak_wood",
    "minecraft:stripped_pale_oak_log", "minecraft:stripped_pale_oak_wood", "minecraft:stripped_spruce_log",
    "minecraft:stripped_spruce_wood", "minecraft:stripped_warped_hyphae", "minecraft:stripped_warped_stem",
    "minecraft:warped_hyphae", "minecraft:warped_stem",
};

const char* const kItems105[] = {
    "minecraft:acacia_log", "minecraft:acacia_wood", "minecraft:birch_log",
    "minecraft:birch_wood", "minecraft:cherry_log", "minecraft:cherry_wood",
    "minecraft:dark_oak_log", "minecraft:dark_oak_wood", "minecraft:jungle_log",
    "minecraft:jungle_wood", "minecraft:mangrove_log", "minecraft:mangrove_wood",
    "minecraft:oak_log", "minecraft:oak_wood", "minecraft:pale_oak_log",
    "minecraft:pale_oak_wood", "minecraft:spruce_log", "minecraft:spruce_wood",
    "minecraft:stripped_acacia_log", "minecraft:stripped_acacia_wood", "minecraft:stripped_birch_log",
    "minecraft:stripped_birch_wood", "minecraft:stripped_cherry_log", "minecraft:stripped_cherry_wood",
    "minecraft:stripped_dark_oak_log", "minecraft:stripped_dark_oak_wood", "minecraft:stripped_jungle_log",
    "minecraft:stripped_jungle_wood", "minecraft:stripped_mangrove_log", "minecraft:stripped_mangrove_wood",
    "minecraft:stripped_oak_log", "minecraft:stripped_oak_wood", "minecraft:stripped_pale_oak_log",
    "minecraft:stripped_pale_oak_wood", "minecraft:stripped_spruce_log", "minecraft:stripped_spruce_wood",
};

const char* const kItems106[] = {
    "minecraft:mangrove_log", "minecraft:mangrove_wood", "minecraft:stripped_mangrove_log",
    "minecraft:stripped_mangrove_wood",
};

const char* const kItems107[] = {
    "minecraft:beef", "minecraft:chicken", "minecraft:cooked_beef",
    "minecraft:cooked_chicken", "minecraft:cooked_mutton", "minecraft:cooked_porkchop",
    "minecraft:cooked_rabbit", "minecraft:mutton", "minecraft:porkchop",
    "minecraft:rabbit", "minecraft:rotten_flesh",
};

const char* const kItems108[] = {
    "minecraft:cod_bucket", "minecraft:pufferfish_bucket", "minecraft:salmon_bucket",
    "minecraft:tropical_fish_bucket",
};

const char* const kItems109[] = {
    "minecraft:cod", "minecraft:cod_bucket", "minecraft:cooked_cod",
    "minecraft:cooked_salmon", "minecraft:pufferfish", "minecraft:pufferfish_bucket",
    "minecraft:salmon", "minecraft:salmon_bucket", "minecraft:tropical_fish",
    "minecraft:tropical_fish_bucket",
};

const char* const kItems110[] = {
    "minecraft:pufferfish", "minecraft:pufferfish_bucket",
};

const char* const kItems111[] = {
    "minecraft:netherite_ingot",
};

const char* const kItems112[] = {
    "minecraft:crimson_button", "minecraft:crimson_door", "minecraft:crimson_fence",
    "minecraft:crimson_fence_gate", "minecraft:crimson_hanging_sign", "minecraft:crimson_hyphae",
    "minecraft:crimson_planks", "minecraft:crimson_pressure_plate", "minecraft:crimson_shelf",
    "minecraft:crimson_sign", "minecraft:crimson_slab", "minecraft:crimson_stairs",
    "minecraft:crimson_stem", "minecraft:crimson_trapdoor", "minecraft:stripped_crimson_hyphae",
    "minecraft:stripped_crimson_stem", "minecraft:stripped_warped_hyphae", "minecraft:stripped_warped_stem",
    "minecraft:warped_button", "minecraft:warped_door", "minecraft:warped_fence",
    "minecraft:warped_fence_gate", "minecraft:warped_hanging_sign", "minecraft:warped_hyphae",
    "minecraft:warped_planks", "minecraft:warped_pressure_plate", "minecraft:warped_shelf",
    "minecraft:warped_sign", "minecraft:warped_slab", "minecraft:warped_stairs",
    "minecraft:warped_stem", "minecraft:warped_trapdoor",
};

const char* const kItems113[] = {
    "minecraft:creeper_head", "minecraft:dragon_head", "minecraft:piglin_head",
    "minecraft:player_head", "minecraft:skeleton_skull", "minecraft:wither_skeleton_skull",
    "minecraft:zombie_head",
};

const char* const kItems114[] = {
    "minecraft:oak_log", "minecraft:oak_wood", "minecraft:stripped_oak_log",
    "minecraft:stripped_oak_wood",
};

const char* const kItems115[] = {
    "minecraft:pale_oak_log", "minecraft:pale_oak_wood", "minecraft:stripped_pale_oak_log",
    "minecraft:stripped_pale_oak_wood",
};

const char* const kItems116[] = {
    "minecraft:bamboo", "minecraft:cake",
};

const char* const kItems117[] = {
    "minecraft:bamboo",
};

const char* const kItems118[] = {
    "minecraft:cookie",
};

const char* const kItems119[] = {
    "minecraft:beetroot", "minecraft:carrot", "minecraft:potato",
};

const char* const kItems120[] = {
    "minecraft:cooked_porkchop", "minecraft:porkchop",
};

const char* const kItems121[] = {
    "minecraft:bell", "minecraft:clock", "minecraft:deepslate_gold_ore",
    "minecraft:enchanted_golden_apple", "minecraft:gilded_blackstone", "minecraft:glistering_melon_slice",
    "minecraft:gold_block", "minecraft:gold_ingot", "minecraft:gold_ore",
    "minecraft:golden_apple", "minecraft:golden_axe", "minecraft:golden_boots",
    "minecraft:golden_carrot", "minecraft:golden_chestplate", "minecraft:golden_helmet",
    "minecraft:golden_hoe", "minecraft:golden_horse_armor", "minecraft:golden_leggings",
    "minecraft:golden_nautilus_armor", "minecraft:golden_pickaxe", "minecraft:golden_shovel",
    "minecraft:golden_spear", "minecraft:golden_sword", "minecraft:light_weighted_pressure_plate",
    "minecraft:nether_gold_ore", "minecraft:raw_gold", "minecraft:raw_gold_block",
};

const char* const kItems122[] = {
    "minecraft:crossbow", "minecraft:golden_spear",
};

const char* const kItems123[] = {
    "minecraft:soul_campfire", "minecraft:soul_lantern", "minecraft:soul_torch",
};

const char* const kItems124[] = {
    "minecraft:golden_boots", "minecraft:golden_chestplate", "minecraft:golden_helmet",
    "minecraft:golden_leggings",
};

const char* const kItems125[] = {
    "minecraft:acacia_planks", "minecraft:bamboo_planks", "minecraft:birch_planks",
    "minecraft:cherry_planks", "minecraft:crimson_planks", "minecraft:dark_oak_planks",
    "minecraft:jungle_planks", "minecraft:mangrove_planks", "minecraft:oak_planks",
    "minecraft:pale_oak_planks", "minecraft:spruce_planks", "minecraft:warped_planks",
};

const char* const kItems126[] = {
    "minecraft:carrot", "minecraft:dandelion", "minecraft:golden_carrot",
};

const char* const kItems127[] = {
    "minecraft:activator_rail", "minecraft:detector_rail", "minecraft:powered_rail",
    "minecraft:rail",
};

const char* const kItems128[] = {
    "minecraft:deepslate_redstone_ore", "minecraft:redstone_ore",
};

const char* const kItems129[] = {
    "minecraft:turtle_scute",
};

const char* const kItems130[] = {
    "minecraft:armadillo_scute",
};

const char* const kItems131[] = {
    "minecraft:red_sand", "minecraft:sand", "minecraft:suspicious_sand",
};

const char* const kItems132[] = {
    "minecraft:acacia_sapling", "minecraft:azalea", "minecraft:birch_sapling",
    "minecraft:cherry_sapling", "minecraft:dark_oak_sapling", "minecraft:flowering_azalea",
    "minecraft:jungle_sapling", "minecraft:mangrove_propagule", "minecraft:oak_sapling",
    "minecraft:pale_oak_sapling", "minecraft:spruce_sapling",
};

const char* const kItems133[] = {
    "minecraft:poppy",
};

const char* const kItems134[] = {
    "minecraft:copper_shovel", "minecraft:diamond_shovel", "minecraft:golden_shovel",
    "minecraft:iron_shovel", "minecraft:netherite_shovel", "minecraft:stone_shovel",
    "minecraft:wooden_shovel",
};

const char* const kItems135[] = {
    "minecraft:black_shulker_box", "minecraft:blue_shulker_box", "minecraft:brown_shulker_box",
    "minecraft:cyan_shulker_box", "minecraft:gray_shulker_box", "minecraft:green_shulker_box",
    "minecraft:light_blue_shulker_box", "minecraft:light_gray_shulker_box", "minecraft:lime_shulker_box",
    "minecraft:magenta_shulker_box", "minecraft:orange_shulker_box", "minecraft:pink_shulker_box",
    "minecraft:purple_shulker_box", "minecraft:red_shulker_box", "minecraft:shulker_box",
    "minecraft:white_shulker_box", "minecraft:yellow_shulker_box",
};

const char* const kItems136[] = {
    "minecraft:acacia_sign", "minecraft:bamboo_sign", "minecraft:birch_sign",
    "minecraft:cherry_sign", "minecraft:crimson_sign", "minecraft:dark_oak_sign",
    "minecraft:jungle_sign", "minecraft:mangrove_sign", "minecraft:oak_sign",
    "minecraft:pale_oak_sign", "minecraft:spruce_sign", "minecraft:warped_sign",
};

const char* const kItems137[] = {
    "minecraft:acacia_slab", "minecraft:andesite_slab", "minecraft:bamboo_mosaic_slab",
    "minecraft:bamboo_slab", "minecraft:birch_slab", "minecraft:blackstone_slab",
    "minecraft:brick_slab", "minecraft:cherry_slab", "minecraft:cobbled_deepslate_slab",
    "minecraft:cobblestone_slab", "minecraft:crimson_slab", "minecraft:cut_copper_slab",
    "minecraft:cut_red_sandstone_slab", "minecraft:cut_sandstone_slab", "minecraft:dark_oak_slab",
    "minecraft:dark_prismarine_slab", "minecraft:deepslate_brick_slab", "minecraft:deepslate_tile_slab",
    "minecraft:diorite_slab", "minecraft:end_stone_brick_slab", "minecraft:exposed_cut_copper_slab",
    "minecraft:granite_slab", "minecraft:jungle_slab", "minecraft:mangrove_slab",
    "minecraft:mossy_cobblestone_slab", "minecraft:mossy_stone_brick_slab", "minecraft:mud_brick_slab",
    "minecraft:nether_brick_slab", "minecraft:oak_slab", "minecraft:oxidized_cut_copper_slab",
    "minecraft:pale_oak_slab", "minecraft:petrified_oak_slab", "minecraft:polished_andesite_slab",
    "minecraft:polished_blackstone_brick_slab", "minecraft:polished_blackstone_slab", "minecraft:polished_deepslate_slab",
    "minecraft:polished_diorite_slab", "minecraft:polished_granite_slab", "minecraft:polished_tuff_slab",
    "minecraft:prismarine_brick_slab", "minecraft:prismarine_slab", "minecraft:purpur_slab",
    "minecraft:quartz_slab", "minecraft:red_nether_brick_slab", "minecraft:red_sandstone_slab",
    "minecraft:resin_brick_slab", "minecraft:sandstone_slab", "minecraft:smooth_quartz_slab",
    "minecraft:smooth_red_sandstone_slab", "minecraft:smooth_sandstone_slab", "minecraft:smooth_stone_slab",
    "minecraft:spruce_slab", "minecraft:stone_brick_slab", "minecraft:stone_slab",
    "minecraft:tuff_brick_slab", "minecraft:tuff_slab", "minecraft:warped_slab",
    "minecraft:waxed_cut_copper_slab", "minecraft:waxed_exposed_cut_copper_slab", "minecraft:waxed_oxidized_cut_copper_slab",
    "minecraft:waxed_weathered_cut_copper_slab", "minecraft:weathered_cut_copper_slab",
};

const char* const kItems138[] = {
    "minecraft:allium", "minecraft:azure_bluet", "minecraft:blue_orchid",
    "minecraft:closed_eyeblossom", "minecraft:cornflower", "minecraft:dandelion",
    "minecraft:lily_of_the_valley", "minecraft:open_eyeblossom", "minecraft:orange_tulip",
    "minecraft:oxeye_daisy", "minecraft:pink_tulip", "minecraft:poppy",
    "minecraft:red_tulip", "minecraft:torchflower", "minecraft:white_tulip",
    "minecraft:wither_rose",
};

const char* const kItems139[] = {
    "minecraft:red_sand", "minecraft:sand",
};

const char* const kItems140[] = {
    "minecraft:torchflower_seeds",
};

const char* const kItems141[] = {
    "minecraft:soul_sand", "minecraft:soul_soil",
};

const char* const kItems142[] = {
    "minecraft:spruce_log", "minecraft:spruce_wood", "minecraft:stripped_spruce_log",
    "minecraft:stripped_spruce_wood",
};

const char* const kItems143[] = {
    "minecraft:acacia_stairs", "minecraft:andesite_stairs", "minecraft:bamboo_mosaic_stairs",
    "minecraft:bamboo_stairs", "minecraft:birch_stairs", "minecraft:blackstone_stairs",
    "minecraft:brick_stairs", "minecraft:cherry_stairs", "minecraft:cobbled_deepslate_stairs",
    "minecraft:cobblestone_stairs", "minecraft:crimson_stairs", "minecraft:cut_copper_stairs",
    "minecraft:dark_oak_stairs", "minecraft:dark_prismarine_stairs", "minecraft:deepslate_brick_stairs",
    "minecraft:deepslate_tile_stairs", "minecraft:diorite_stairs", "minecraft:end_stone_brick_stairs",
    "minecraft:exposed_cut_copper_stairs", "minecraft:granite_stairs", "minecraft:jungle_stairs",
    "minecraft:mangrove_stairs", "minecraft:mossy_cobblestone_stairs", "minecraft:mossy_stone_brick_stairs",
    "minecraft:mud_brick_stairs", "minecraft:nether_brick_stairs", "minecraft:oak_stairs",
    "minecraft:oxidized_cut_copper_stairs", "minecraft:pale_oak_stairs", "minecraft:polished_andesite_stairs",
    "minecraft:polished_blackstone_brick_stairs", "minecraft:polished_blackstone_stairs", "minecraft:polished_deepslate_stairs",
    "minecraft:polished_diorite_stairs", "minecraft:polished_granite_stairs", "minecraft:polished_tuff_stairs",
    "minecraft:prismarine_brick_stairs", "minecraft:prismarine_stairs", "minecraft:purpur_stairs",
    "minecraft:quartz_stairs", "minecraft:red_nether_brick_stairs", "minecraft:red_sandstone_stairs",
    "minecraft:resin_brick_stairs", "minecraft:sandstone_stairs", "minecraft:smooth_quartz_stairs",
    "minecraft:smooth_red_sandstone_stairs", "minecraft:smooth_sandstone_stairs", "minecraft:spruce_stairs",
    "minecraft:stone_brick_stairs", "minecraft:stone_stairs", "minecraft:tuff_brick_stairs",
    "minecraft:tuff_stairs", "minecraft:warped_stairs", "minecraft:waxed_cut_copper_stairs",
    "minecraft:waxed_exposed_cut_copper_stairs", "minecraft:waxed_oxidized_cut_copper_stairs", "minecraft:waxed_weathered_cut_copper_stairs",
    "minecraft:weathered_cut_copper_stairs",
};

const char* const kItems144[] = {
    "minecraft:chiseled_stone_bricks", "minecraft:cracked_stone_bricks", "minecraft:mossy_stone_bricks",
    "minecraft:stone_bricks",
};

const char* const kItems145[] = {
    "minecraft:polished_blackstone_button", "minecraft:stone_button",
};

const char* const kItems146[] = {
    "minecraft:blackstone", "minecraft:cobbled_deepslate", "minecraft:cobblestone",
};

const char* const kItems147[] = {
    "minecraft:warped_fungus",
};

const char* const kItems148[] = {
    "minecraft:warped_fungus", "minecraft:warped_fungus_on_a_stick",
};

const char* const kItems149[] = {
    "minecraft:black_terracotta", "minecraft:blue_terracotta", "minecraft:brown_terracotta",
    "minecraft:cyan_terracotta", "minecraft:gray_terracotta", "minecraft:green_terracotta",
    "minecraft:light_blue_terracotta", "minecraft:light_gray_terracotta", "minecraft:lime_terracotta",
    "minecraft:magenta_terracotta", "minecraft:orange_terracotta", "minecraft:pink_terracotta",
    "minecraft:purple_terracotta", "minecraft:red_terracotta", "minecraft:terracotta",
    "minecraft:white_terracotta", "minecraft:yellow_terracotta",
};

const char* const kItems150[] = {
    "minecraft:acacia_trapdoor", "minecraft:bamboo_trapdoor", "minecraft:birch_trapdoor",
    "minecraft:cherry_trapdoor", "minecraft:copper_trapdoor", "minecraft:crimson_trapdoor",
    "minecraft:dark_oak_trapdoor", "minecraft:exposed_copper_trapdoor", "minecraft:iron_trapdoor",
    "minecraft:jungle_trapdoor", "minecraft:mangrove_trapdoor", "minecraft:oak_trapdoor",
    "minecraft:oxidized_copper_trapdoor", "minecraft:pale_oak_trapdoor", "minecraft:spruce_trapdoor",
    "minecraft:warped_trapdoor", "minecraft:waxed_copper_trapdoor", "minecraft:waxed_exposed_copper_trapdoor",
    "minecraft:waxed_oxidized_copper_trapdoor", "minecraft:waxed_weathered_copper_trapdoor", "minecraft:weathered_copper_trapdoor",
};

const char* const kItems151[] = {
    "minecraft:amethyst_shard", "minecraft:copper_ingot", "minecraft:diamond",
    "minecraft:emerald", "minecraft:gold_ingot", "minecraft:iron_ingot",
    "minecraft:lapis_lazuli", "minecraft:netherite_ingot", "minecraft:quartz",
    "minecraft:redstone", "minecraft:resin_brick",
};

const char* const kItems152[] = {
    "minecraft:seagrass",
};

const char* const kItems153[] = {
    "minecraft:beetroot", "minecraft:beetroot_seeds", "minecraft:bread",
    "minecraft:carrot", "minecraft:pitcher_pod", "minecraft:potato",
    "minecraft:torchflower_seeds", "minecraft:wheat", "minecraft:wheat_seeds",
};

const char* const kItems154[] = {
    "minecraft:beetroot_seeds", "minecraft:carrot", "minecraft:pitcher_pod",
    "minecraft:potato", "minecraft:torchflower_seeds", "minecraft:wheat_seeds",
};

const char* const kItems155[] = {
    "minecraft:andesite_wall", "minecraft:blackstone_wall", "minecraft:brick_wall",
    "minecraft:cobbled_deepslate_wall", "minecraft:cobblestone_wall", "minecraft:deepslate_brick_wall",
    "minecraft:deepslate_tile_wall", "minecraft:diorite_wall", "minecraft:end_stone_brick_wall",
    "minecraft:granite_wall", "minecraft:mossy_cobblestone_wall", "minecraft:mossy_stone_brick_wall",
    "minecraft:mud_brick_wall", "minecraft:nether_brick_wall", "minecraft:polished_blackstone_brick_wall",
    "minecraft:polished_blackstone_wall", "minecraft:polished_deepslate_wall", "minecraft:polished_tuff_wall",
    "minecraft:prismarine_wall", "minecraft:red_nether_brick_wall", "minecraft:red_sandstone_wall",
    "minecraft:resin_brick_wall", "minecraft:sandstone_wall", "minecraft:stone_brick_wall",
    "minecraft:tuff_brick_wall", "minecraft:tuff_wall",
};

const char* const kItems156[] = {
    "minecraft:stripped_warped_hyphae", "minecraft:stripped_warped_stem", "minecraft:warped_hyphae",
    "minecraft:warped_stem",
};

const char* const kItems157[] = {
    "minecraft:nether_wart_block", "minecraft:warped_wart_block",
};

const char* const kItems158[] = {
    "minecraft:bow", "minecraft:crossbow",
};

const char* const kItems159[] = {
    "minecraft:beef", "minecraft:chicken", "minecraft:cod",
    "minecraft:cooked_beef", "minecraft:cooked_chicken", "minecraft:cooked_cod",
    "minecraft:cooked_mutton", "minecraft:cooked_porkchop", "minecraft:cooked_rabbit",
    "minecraft:cooked_salmon", "minecraft:mutton", "minecraft:porkchop",
    "minecraft:pufferfish", "minecraft:rabbit", "minecraft:rabbit_stew",
    "minecraft:rotten_flesh", "minecraft:salmon", "minecraft:tropical_fish",
};

const char* const kItems160[] = {
    "minecraft:acacia_button", "minecraft:bamboo_button", "minecraft:birch_button",
    "minecraft:cherry_button", "minecraft:crimson_button", "minecraft:dark_oak_button",
    "minecraft:jungle_button", "minecraft:mangrove_button", "minecraft:oak_button",
    "minecraft:pale_oak_button", "minecraft:spruce_button", "minecraft:warped_button",
};

const char* const kItems161[] = {
    "minecraft:acacia_door", "minecraft:bamboo_door", "minecraft:birch_door",
    "minecraft:cherry_door", "minecraft:crimson_door", "minecraft:dark_oak_door",
    "minecraft:jungle_door", "minecraft:mangrove_door", "minecraft:oak_door",
    "minecraft:pale_oak_door", "minecraft:spruce_door", "minecraft:warped_door",
};

const char* const kItems162[] = {
    "minecraft:acacia_fence", "minecraft:bamboo_fence", "minecraft:birch_fence",
    "minecraft:cherry_fence", "minecraft:crimson_fence", "minecraft:dark_oak_fence",
    "minecraft:jungle_fence", "minecraft:mangrove_fence", "minecraft:oak_fence",
    "minecraft:pale_oak_fence", "minecraft:spruce_fence", "minecraft:warped_fence",
};

const char* const kItems163[] = {
    "minecraft:acacia_pressure_plate", "minecraft:bamboo_pressure_plate", "minecraft:birch_pressure_plate",
    "minecraft:cherry_pressure_plate", "minecraft:crimson_pressure_plate", "minecraft:dark_oak_pressure_plate",
    "minecraft:jungle_pressure_plate", "minecraft:mangrove_pressure_plate", "minecraft:oak_pressure_plate",
    "minecraft:pale_oak_pressure_plate", "minecraft:spruce_pressure_plate", "minecraft:warped_pressure_plate",
};

const char* const kItems164[] = {
    "minecraft:acacia_shelf", "minecraft:bamboo_shelf", "minecraft:birch_shelf",
    "minecraft:cherry_shelf", "minecraft:crimson_shelf", "minecraft:dark_oak_shelf",
    "minecraft:jungle_shelf", "minecraft:mangrove_shelf", "minecraft:oak_shelf",
    "minecraft:pale_oak_shelf", "minecraft:spruce_shelf", "minecraft:warped_shelf",
};

const char* const kItems165[] = {
    "minecraft:acacia_slab", "minecraft:bamboo_slab", "minecraft:birch_slab",
    "minecraft:cherry_slab", "minecraft:crimson_slab", "minecraft:dark_oak_slab",
    "minecraft:jungle_slab", "minecraft:mangrove_slab", "minecraft:oak_slab",
    "minecraft:pale_oak_slab", "minecraft:spruce_slab", "minecraft:warped_slab",
};

const char* const kItems166[] = {
    "minecraft:acacia_stairs", "minecraft:bamboo_stairs", "minecraft:birch_stairs",
    "minecraft:cherry_stairs", "minecraft:crimson_stairs", "minecraft:dark_oak_stairs",
    "minecraft:jungle_stairs", "minecraft:mangrove_stairs", "minecraft:oak_stairs",
    "minecraft:pale_oak_stairs", "minecraft:spruce_stairs", "minecraft:warped_stairs",
};

const char* const kItems167[] = {
    "minecraft:acacia_trapdoor", "minecraft:bamboo_trapdoor", "minecraft:birch_trapdoor",
    "minecraft:cherry_trapdoor", "minecraft:crimson_trapdoor", "minecraft:dark_oak_trapdoor",
    "minecraft:jungle_trapdoor", "minecraft:mangrove_trapdoor", "minecraft:oak_trapdoor",
    "minecraft:pale_oak_trapdoor", "minecraft:spruce_trapdoor", "minecraft:warped_trapdoor",
};

const char* const kItems168[] = {
    "minecraft:black_wool", "minecraft:blue_wool", "minecraft:brown_wool",
    "minecraft:cyan_wool", "minecraft:gray_wool", "minecraft:green_wool",
    "minecraft:light_blue_wool", "minecraft:light_gray_wool", "minecraft:lime_wool",
    "minecraft:magenta_wool", "minecraft:orange_wool", "minecraft:pink_wool",
    "minecraft:purple_wool", "minecraft:red_wool", "minecraft:white_wool",
    "minecraft:yellow_wool",
};

const char* const kItems169[] = {
    "minecraft:black_carpet", "minecraft:blue_carpet", "minecraft:brown_carpet",
    "minecraft:cyan_carpet", "minecraft:gray_carpet", "minecraft:green_carpet",
    "minecraft:light_blue_carpet", "minecraft:light_gray_carpet", "minecraft:lime_carpet",
    "minecraft:magenta_carpet", "minecraft:orange_carpet", "minecraft:pink_carpet",
    "minecraft:purple_carpet", "minecraft:red_carpet", "minecraft:white_carpet",
    "minecraft:yellow_carpet",
};

const char* const kItems170[] = {
    "minecraft:red_mushroom",
};

const ItemTagDef kTagDefs[] = {
    {"minecraft:acacia_logs", kItems0, 4u},
    {"minecraft:anvil", kItems1, 3u},
    {"minecraft:armadillo_food", kItems2, 1u},
    {"minecraft:armor_enchantable", kItems3, 29u},
    {"minecraft:arrows", kItems4, 3u},
    {"minecraft:axes", kItems5, 7u},
    {"minecraft:axolotl_food", kItems6, 1u},
    {"minecraft:bamboo_blocks", kItems7, 2u},
    {"minecraft:banners", kItems8, 16u},
    {"minecraft:bars", kItems9, 9u},
    {"minecraft:beacon_payment_items", kItems10, 5u},
    {"minecraft:beds", kItems11, 16u},
    {"minecraft:bee_food", kItems12, 29u},
    {"minecraft:birch_logs", kItems13, 4u},
    {"minecraft:boats", kItems14, 20u},
    {"minecraft:book_cloning_target", kItems15, 1u},
    {"minecraft:bookshelf_books", kItems16, 5u},
    {"minecraft:bow_enchantable", kItems17, 1u},
    {"minecraft:breaks_decorated_pots", kItems18, 37u},
    {"minecraft:brewing_fuel", kItems19, 1u},
    {"minecraft:bundles", kItems20, 17u},
    {"minecraft:buttons", kItems21, 14u},
    {"minecraft:camel_food", kItems22, 1u},
    {"minecraft:camel_husk_food", kItems23, 1u},
    {"minecraft:candles", kItems24, 17u},
    {"minecraft:cat_food", kItems25, 2u},
    {"minecraft:chains", kItems26, 9u},
    {"minecraft:cherry_logs", kItems27, 4u},
    {"minecraft:chest_armor", kItems28, 7u},
    {"minecraft:chest_armor_enchantable", kItems28, 7u},
    {"minecraft:chest_boats", kItems29, 10u},
    {"minecraft:chicken_food", kItems30, 6u},
    {"minecraft:cluster_max_harvestables", kItems31, 7u},
    {"minecraft:coal_ores", kItems32, 2u},
    {"minecraft:coals", kItems33, 2u},
    {"minecraft:compasses", kItems34, 2u},
    {"minecraft:completes_find_tree_tutorial", kItems35, 57u},
    {"minecraft:copper", kItems36, 8u},
    {"minecraft:copper_chests", kItems37, 8u},
    {"minecraft:copper_golem_statues", kItems38, 8u},
    {"minecraft:copper_ores", kItems39, 2u},
    {"minecraft:copper_tool_materials", kItems40, 1u},
    {"minecraft:cow_food", kItems41, 1u},
    {"minecraft:creeper_drop_music_discs", kItems42, 12u},
    {"minecraft:creeper_igniters", kItems43, 2u},
    {"minecraft:crimson_stems", kItems44, 4u},
    {"minecraft:crossbow_enchantable", kItems45, 1u},
    {"minecraft:dampens_vibrations", kItems46, 32u},
    {"minecraft:dark_oak_logs", kItems47, 4u},
    {"minecraft:decorated_pot_ingredients", kItems48, 24u},
    {"minecraft:decorated_pot_sherds", kItems49, 23u},
    {"minecraft:diamond_ores", kItems50, 2u},
    {"minecraft:diamond_tool_materials", kItems51, 1u},
    {"minecraft:dirt", kItems52, 10u},
    {"minecraft:doors", kItems53, 21u},
    {"minecraft:drowned_preferred_weapons", kItems54, 1u},
    {"minecraft:duplicates_allays", kItems55, 1u},
    {"minecraft:durability_enchantable", kItems56, 83u},
    {"minecraft:dyeable", kItems57, 6u},
    {"minecraft:eggs", kItems58, 3u},
    {"minecraft:emerald_ores", kItems59, 2u},
    {"minecraft:enchantable/armor", kItems3, 29u},
    {"minecraft:enchantable/bow", kItems17, 1u},
    {"minecraft:enchantable/chest_armor", kItems28, 7u},
    {"minecraft:enchantable/crossbow", kItems45, 1u},
    {"minecraft:enchantable/durability", kItems56, 83u},
    {"minecraft:enchantable/equippable", kItems60, 38u},
    {"minecraft:enchantable/fire_aspect", kItems61, 15u},
    {"minecraft:enchantable/fishing", kItems62, 1u},
    {"minecraft:enchantable/foot_armor", kItems63, 7u},
    {"minecraft:enchantable/head_armor", kItems64, 8u},
    {"minecraft:enchantable/leg_armor", kItems65, 7u},
    {"minecraft:enchantable/lunge", kItems66, 7u},
    {"minecraft:enchantable/mace", kItems67, 1u},
    {"minecraft:enchantable/melee_weapon", kItems68, 14u},
    {"minecraft:enchantable/mining", kItems69, 29u},
    {"minecraft:enchantable/mining_loot", kItems70, 28u},
    {"minecraft:enchantable/sharp_weapon", kItems71, 21u},
    {"minecraft:enchantable/sweeping", kItems72, 7u},
    {"minecraft:enchantable/trident", kItems54, 1u},
    {"minecraft:enchantable/vanishing", kItems73, 92u},
    {"minecraft:enchantable/weapon", kItems74, 22u},
    {"minecraft:equippable_enchantable", kItems60, 38u},
    {"minecraft:fence_gates", kItems75, 12u},
    {"minecraft:fences", kItems76, 13u},
    {"minecraft:fire_aspect_enchantable", kItems61, 15u},
    {"minecraft:fishes", kItems77, 6u},
    {"minecraft:fishing_enchantable", kItems62, 1u},
    {"minecraft:flowers", kItems78, 30u},
    {"minecraft:foot_armor", kItems63, 7u},
    {"minecraft:foot_armor_enchantable", kItems63, 7u},
    {"minecraft:fox_food", kItems79, 2u},
    {"minecraft:freeze_immune_wearables", kItems80, 5u},
    {"minecraft:frog_food", kItems81, 1u},
    {"minecraft:furnace_minecart_fuel", kItems33, 2u},
    {"minecraft:gaze_disguise_equipment", kItems82, 1u},
    {"minecraft:goat_food", kItems41, 1u},
    {"minecraft:gold_ores", kItems83, 3u},
    {"minecraft:gold_tool_materials", kItems84, 1u},
    {"minecraft:hanging_signs", kItems85, 12u},
    {"minecraft:happy_ghast_food", kItems86, 1u},
    {"minecraft:happy_ghast_tempt_items", kItems87, 17u},
    {"minecraft:harnesses", kItems88, 16u},
    {"minecraft:head_armor", kItems64, 8u},
    {"minecraft:head_armor_enchantable", kItems64, 8u},
    {"minecraft:hoes", kItems89, 7u},
    {"minecraft:hoglin_food", kItems90, 1u},
    {"minecraft:horse_food", kItems91, 8u},
    {"minecraft:horse_tempt_items", kItems92, 3u},
    {"minecraft:ignored_by_piglin_babies", kItems93, 1u},
    {"minecraft:iron_ores", kItems94, 2u},
    {"minecraft:iron_tool_materials", kItems95, 1u},
    {"minecraft:jungle_logs", kItems96, 4u},
    {"minecraft:lanterns", kItems97, 10u},
    {"minecraft:lapis_ores", kItems98, 2u},
    {"minecraft:leaves", kItems99, 11u},
    {"minecraft:lectern_books", kItems100, 2u},
    {"minecraft:leg_armor", kItems65, 7u},
    {"minecraft:leg_armor_enchantable", kItems65, 7u},
    {"minecraft:lightning_rods", kItems101, 8u},
    {"minecraft:llama_food", kItems102, 2u},
    {"minecraft:llama_tempt_items", kItems103, 1u},
    {"minecraft:logs", kItems104, 44u},
    {"minecraft:logs_that_burn", kItems105, 36u},
    {"minecraft:lunge_enchantable", kItems66, 7u},
    {"minecraft:mace_enchantable", kItems67, 1u},
    {"minecraft:mangrove_logs", kItems106, 4u},
    {"minecraft:map_invisibility_equipment", kItems82, 1u},
    {"minecraft:meat", kItems107, 11u},
    {"minecraft:melee_weapon_enchantable", kItems68, 14u},
    {"minecraft:mining_enchantable", kItems69, 29u},
    {"minecraft:mining_loot_enchantable", kItems70, 28u},
    {"minecraft:nautilus_bucket_food", kItems108, 4u},
    {"minecraft:nautilus_food", kItems109, 10u},
    {"minecraft:nautilus_taming_items", kItems110, 2u},
    {"minecraft:netherite_tool_materials", kItems111, 1u},
    {"minecraft:non_flammable_wood", kItems112, 32u},
    {"minecraft:note_block_top_instruments", kItems113, 7u},
    {"minecraft:noteblock_top_instruments", kItems113, 7u},
    {"minecraft:oak_logs", kItems114, 4u},
    {"minecraft:ocelot_food", kItems25, 2u},
    {"minecraft:pale_oak_logs", kItems115, 4u},
    {"minecraft:panda_eats_from_ground", kItems116, 2u},
    {"minecraft:panda_food", kItems117, 1u},
    {"minecraft:parrot_food", kItems30, 6u},
    {"minecraft:parrot_poisonous_food", kItems118, 1u},
    {"minecraft:pickaxes", kItems31, 7u},
    {"minecraft:pig_food", kItems119, 3u},
    {"minecraft:piglin_food", kItems120, 2u},
    {"minecraft:piglin_loved", kItems121, 27u},
    {"minecraft:piglin_preferred_weapons", kItems122, 2u},
    {"minecraft:piglin_repellents", kItems123, 3u},
    {"minecraft:piglin_safe_armor", kItems124, 4u},
    {"minecraft:pillager_preferred_weapons", kItems45, 1u},
    {"minecraft:planks", kItems125, 12u},
    {"minecraft:rabbit_food", kItems126, 3u},
    {"minecraft:rails", kItems127, 4u},
    {"minecraft:redstone_ores", kItems128, 2u},
    {"minecraft:repairs_chain_armor", kItems95, 1u},
    {"minecraft:repairs_copper_armor", kItems40, 1u},
    {"minecraft:repairs_diamond_armor", kItems51, 1u},
    {"minecraft:repairs_gold_armor", kItems84, 1u},
    {"minecraft:repairs_iron_armor", kItems95, 1u},
    {"minecraft:repairs_leather_armor", kItems93, 1u},
    {"minecraft:repairs_netherite_armor", kItems111, 1u},
    {"minecraft:repairs_turtle_helmet", kItems129, 1u},
    {"minecraft:repairs_wolf_armor", kItems130, 1u},
    {"minecraft:sand", kItems131, 3u},
    {"minecraft:saplings", kItems132, 11u},
    {"minecraft:sharp_weapon_enchantable", kItems71, 21u},
    {"minecraft:shearable_from_copper_golem", kItems133, 1u},
    {"minecraft:sheep_food", kItems41, 1u},
    {"minecraft:shovels", kItems134, 7u},
    {"minecraft:shulker_boxes", kItems135, 17u},
    {"minecraft:signs", kItems136, 12u},
    {"minecraft:skeleton_preferred_weapons", kItems17, 1u},
    {"minecraft:skulls", kItems113, 7u},
    {"minecraft:slabs", kItems137, 62u},
    {"minecraft:small_flowers", kItems138, 16u},
    {"minecraft:smelts_to_glass", kItems139, 2u},
    {"minecraft:sniffer_food", kItems140, 1u},
    {"minecraft:soul_fire_base_blocks", kItems141, 2u},
    {"minecraft:spears", kItems66, 7u},
    {"minecraft:spruce_logs", kItems142, 4u},
    {"minecraft:stairs", kItems143, 58u},
    {"minecraft:stone_bricks", kItems144, 4u},
    {"minecraft:stone_buttons", kItems145, 2u},
    {"minecraft:stone_crafting_materials", kItems146, 3u},
    {"minecraft:stone_tool_materials", kItems146, 3u},
    {"minecraft:strider_food", kItems147, 1u},
    {"minecraft:strider_tempt_items", kItems148, 2u},
    {"minecraft:sweeping_enchantable", kItems72, 7u},
    {"minecraft:swords", kItems72, 7u},
    {"minecraft:terracotta", kItems149, 17u},
    {"minecraft:trapdoors", kItems150, 21u},
    {"minecraft:trident_enchantable", kItems54, 1u},
    {"minecraft:trim_materials", kItems151, 11u},
    {"minecraft:trimmable_armor", kItems3, 29u},
    {"minecraft:turtle_food", kItems152, 1u},
    {"minecraft:vanishing_enchantable", kItems73, 92u},
    {"minecraft:villager_picks_up", kItems153, 9u},
    {"minecraft:villager_plantable_seeds", kItems154, 6u},
    {"minecraft:walls", kItems155, 26u},
    {"minecraft:warped_stems", kItems156, 4u},
    {"minecraft:wart_blocks", kItems157, 2u},
    {"minecraft:weapon_enchantable", kItems74, 22u},
    {"minecraft:wither_skeleton_disliked_weapons", kItems158, 2u},
    {"minecraft:wolf_food", kItems159, 18u},
    {"minecraft:wooden_buttons", kItems160, 12u},
    {"minecraft:wooden_doors", kItems161, 12u},
    {"minecraft:wooden_fences", kItems162, 12u},
    {"minecraft:wooden_pressure_plates", kItems163, 12u},
    {"minecraft:wooden_shelves", kItems164, 12u},
    {"minecraft:wooden_slabs", kItems165, 12u},
    {"minecraft:wooden_stairs", kItems166, 12u},
    {"minecraft:wooden_tool_materials", kItems125, 12u},
    {"minecraft:wooden_trapdoors", kItems167, 12u},
    {"minecraft:wool", kItems168, 16u},
    {"minecraft:wool_carpets", kItems169, 16u},
    {"minecraft:zombie_horse_food", kItems170, 1u},
};

constexpr unsigned int kTagCount = 220u;

}  // namespace

extern "C" uint32_t mc_item_tag_count(void) {
    return kTagCount;
}

extern "C" int mc_item_tag_is_known(const char* tag_id) {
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

extern "C" int mc_item_tag_contains(const char* tag_id, const char* item_id) {
    if (tag_id == nullptr || item_id == nullptr) {
        return 0;
    }
    unsigned int lo = 0;
    unsigned int hi = kTagCount;
    const ItemTagDef* def = nullptr;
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
    if (def == nullptr || def->items == nullptr) {
        return 0;
    }
    unsigned int ilo = 0;
    unsigned int ihi = def->count;
    while (ilo < ihi) {
        const unsigned int imid = ilo + (ihi - ilo) / 2u;
        const int c = std::strcmp(item_id, def->items[imid]);
        if (c == 0) {
            return 1;
        }
        if (c < 0) {
            ihi = imid;
        } else {
            ilo = imid + 1u;
        }
    }
    return 0;
}
