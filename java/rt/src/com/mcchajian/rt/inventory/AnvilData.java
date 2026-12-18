package com.mcchajian.rt.inventory;

/**
 * 铁砧修理材料表 —— 由 1.21.11 客户端 jar 的物品标签 + Items 代码中 repairable 声明生成
 * （勿手改；生成脚本：{@code tools/server-bench/gen_anvil_data.py}）。
 *
 * <p>与真实注册表对照：{@code <material>_tool_materials} 标签 → 该材质工具（剑/镐/斧/锹/锄/矛）；
 * {@code repairs_*_armor} → 对应盔甲；特殊：elytra→phantom_membrane、mace→breeze_rod、
 * shield→wooden_tool_materials。
 */
final class AnvilData {

    static final String[] REPAIR_KEYS = {
            "chainmail_boots", "chainmail_chestplate", "chainmail_helmet", "chainmail_leggings",
            "copper_axe", "copper_boots", "copper_chestplate", "copper_helmet", "copper_hoe",
            "copper_leggings", "copper_pickaxe", "copper_shovel", "copper_spear", "copper_sword",
            "diamond_axe", "diamond_boots", "diamond_chestplate", "diamond_helmet", "diamond_hoe",
            "diamond_leggings", "diamond_pickaxe", "diamond_shovel", "diamond_spear", "diamond_sword",
            "elytra", "golden_boots", "golden_chestplate", "golden_helmet", "golden_leggings",
            "iron_axe", "iron_boots", "iron_chestplate", "iron_helmet", "iron_hoe", "iron_leggings",
            "iron_pickaxe", "iron_shovel", "iron_spear", "iron_sword", "leather_boots",
            "leather_chestplate", "leather_helmet", "leather_leggings", "mace", "netherite_axe",
            "netherite_boots", "netherite_chestplate", "netherite_helmet", "netherite_hoe",
            "netherite_leggings", "netherite_pickaxe", "netherite_shovel", "netherite_spear",
            "netherite_sword", "shield", "stone_axe", "stone_hoe", "stone_pickaxe", "stone_shovel",
            "stone_spear", "stone_sword", "turtle_helmet", "wolf_armor", "wooden_axe", "wooden_hoe",
            "wooden_pickaxe", "wooden_shovel", "wooden_spear", "wooden_sword",
    };

    static final String[] REPAIR_ROWS = {
            "iron_ingot", "iron_ingot", "iron_ingot", "iron_ingot", "copper_ingot", "copper_ingot",
            "copper_ingot", "copper_ingot", "copper_ingot", "copper_ingot", "copper_ingot",
            "copper_ingot", "copper_ingot", "copper_ingot", "diamond", "diamond", "diamond", "diamond",
            "diamond", "diamond", "diamond", "diamond", "diamond", "diamond", "phantom_membrane",
            "gold_ingot", "gold_ingot", "gold_ingot", "gold_ingot", "iron_ingot", "iron_ingot",
            "iron_ingot", "iron_ingot", "iron_ingot", "iron_ingot", "iron_ingot", "iron_ingot",
            "iron_ingot", "iron_ingot", "leather", "leather", "leather", "leather", "breeze_rod",
            "netherite_ingot", "netherite_ingot", "netherite_ingot", "netherite_ingot",
            "netherite_ingot", "netherite_ingot", "netherite_ingot", "netherite_ingot",
            "netherite_ingot", "netherite_ingot",
            "oak_planks,spruce_planks,birch_planks,jungle_planks,acacia_planks,dark_oak_planks,pale_oak_planks,crimson_planks,warped_planks,mangrove_planks,bamboo_planks,cherry_planks",
            "cobblestone,blackstone,cobbled_deepslate", "cobblestone,blackstone,cobbled_deepslate",
            "cobblestone,blackstone,cobbled_deepslate", "cobblestone,blackstone,cobbled_deepslate",
            "cobblestone,blackstone,cobbled_deepslate", "cobblestone,blackstone,cobbled_deepslate",
            "turtle_scute", "armadillo_scute",
            "oak_planks,spruce_planks,birch_planks,jungle_planks,acacia_planks,dark_oak_planks,pale_oak_planks,crimson_planks,warped_planks,mangrove_planks,bamboo_planks,cherry_planks",
            "oak_planks,spruce_planks,birch_planks,jungle_planks,acacia_planks,dark_oak_planks,pale_oak_planks,crimson_planks,warped_planks,mangrove_planks,bamboo_planks,cherry_planks",
            "oak_planks,spruce_planks,birch_planks,jungle_planks,acacia_planks,dark_oak_planks,pale_oak_planks,crimson_planks,warped_planks,mangrove_planks,bamboo_planks,cherry_planks",
            "oak_planks,spruce_planks,birch_planks,jungle_planks,acacia_planks,dark_oak_planks,pale_oak_planks,crimson_planks,warped_planks,mangrove_planks,bamboo_planks,cherry_planks",
            "oak_planks,spruce_planks,birch_planks,jungle_planks,acacia_planks,dark_oak_planks,pale_oak_planks,crimson_planks,warped_planks,mangrove_planks,bamboo_planks,cherry_planks",
            "oak_planks,spruce_planks,birch_planks,jungle_planks,acacia_planks,dark_oak_planks,pale_oak_planks,crimson_planks,warped_planks,mangrove_planks,bamboo_planks,cherry_planks",
    };

    private AnvilData() {
    }
}
