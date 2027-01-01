package com.mcchajian.rt.inventory;

/**
 * 附魔台/铁砧数据表 —— 由 1.21.11 真实注册表导出生成（勿手改；生成脚本：
 * {@code tools/server-bench/gen_enchanting_data.py}）。
 *
 * <ul>
 *   <li>{@code KEYS/MAX_LEVEL/WEIGHT/...}：43 条附魔，下标 = 线缆枚举/注册表 id
 *       （与 config Registry Data 的 {@code minecraft:enchantment} 条目顺序一致）；</li>
 *   <li>{@code IN_TABLE_ORDER}：{@code #minecraft:in_enchanting_table} 标签的成员顺序；</li>
 *   <li>{@code PRIMARY}：可被附魔台选中的物品（primaryItemIds，含命名空间已剥离）；</li>
 *   <li>{@code CONFLICTS}：exclusive_set 展开后的互斥附魔名；</li>
 *   <li>{@code ENCHANTABLE_*}：物品的可附魔值（EnchantmentHelper.getEnchantmentCost 用）。</li>
 * </ul>
 */
final class EnchantingData {

    static final String[] KEYS = {
            "aqua_affinity", "bane_of_arthropods", "binding_curse", "blast_protection", "breach",
            "channeling", "density", "depth_strider", "efficiency", "feather_falling", "fire_aspect",
            "fire_protection", "flame", "fortune", "frost_walker", "impaling", "infinity", "knockback",
            "looting", "loyalty", "luck_of_the_sea", "lunge", "lure", "mending", "multishot",
            "piercing", "power", "projectile_protection", "protection", "punch", "quick_charge",
            "respiration", "riptide", "sharpness", "silk_touch", "smite", "soul_speed",
            "sweeping_edge", "swift_sneak", "thorns", "unbreaking", "vanishing_curse", "wind_burst",
    };

    static final int[] MAX_LEVEL = {
            1, 5, 1, 4, 4, 1, 5, 3, 5, 4, 2, 4, 1, 3, 2, 5,
            1, 2, 3, 3, 3, 3, 3, 1, 1, 4, 5, 4, 4, 2, 3, 3,
            3, 5, 1, 5, 3, 3, 3, 3, 3, 1, 3,
    };

    static final int[] WEIGHT = {
            2, 5, 1, 2, 2, 1, 5, 2, 10, 5, 2, 5, 2, 2, 2, 2,
            1, 5, 2, 5, 2, 5, 2, 2, 2, 10, 10, 5, 10, 2, 5, 2,
            2, 10, 1, 5, 1, 2, 1, 1, 5, 1, 2,
    };

    static final int[] MIN_BASE = {
            1, 5, 25, 5, 15, 25, 5, 10, 1, 5, 10, 10, 20, 15, 10, 1,
            20, 5, 15, 12, 15, 5, 15, 25, 20, 1, 1, 3, 1, 12, 12, 10,
            17, 1, 15, 5, 10, 5, 25, 10, 5, 25, 15,
    };

    static final int[] MIN_PER = {
            0, 8, 0, 8, 9, 0, 8, 10, 10, 6, 20, 8, 0, 9, 10, 8,
            0, 20, 9, 7, 9, 8, 9, 25, 0, 10, 10, 6, 11, 20, 20, 10,
            7, 11, 0, 8, 10, 9, 25, 20, 8, 0, 9,
    };

    static final int[] MAX_BASE = {
            41, 25, 50, 13, 65, 50, 25, 25, 51, 11, 60, 18, 50, 65, 25, 21,
            50, 55, 65, 50, 65, 25, 65, 75, 50, 50, 16, 9, 12, 37, 50, 40,
            50, 21, 65, 25, 25, 20, 75, 60, 55, 50, 65,
    };

    static final int[] MAX_PER = {
            0, 8, 0, 8, 9, 0, 8, 10, 10, 6, 20, 8, 0, 9, 10, 8,
            0, 20, 9, 0, 9, 8, 9, 25, 0, 0, 10, 6, 11, 20, 0, 10,
            0, 11, 0, 8, 10, 9, 25, 20, 8, 0, 9,
    };

    static final int[] ANVIL_COST = {
            4, 2, 8, 4, 4, 8, 2, 4, 1, 2, 4, 2, 4, 4, 4, 4,
            8, 2, 4, 2, 4, 2, 4, 4, 4, 1, 1, 2, 1, 4, 2, 4,
            4, 1, 8, 2, 8, 4, 8, 8, 2, 8, 4,
    };

    /** #minecraft:in_enchanting_table 成员（按标签顺序的线缆 id）。 */
    static final int[] IN_TABLE_ORDER = {
            28, 11, 9, 3, 27, 31, 0, 39, 7, 33, 35, 1, 17, 10, 18, 37,
            8, 34, 40, 13, 26, 29, 12, 16, 20, 22, 19, 15, 32, 5, 24, 30,
            25, 6, 4, 21,
    };

    static final String[] PRIMARY = {

            "leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet,elytra,player_head,creeper_head,zombie_head,skeleton_skull,wither_skeleton_skull,dragon_head,piglin_head,carved_pumpkin",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "mace", "trident", "mace",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots",
            "diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,diamond_pickaxe,stone_pickaxe,golden_pickaxe,netherite_pickaxe,wooden_pickaxe,iron_pickaxe,copper_pickaxe,diamond_shovel,stone_shovel,golden_shovel,netherite_shovel,wooden_shovel,iron_shovel,copper_shovel,diamond_hoe,stone_hoe,golden_hoe,netherite_hoe,wooden_hoe,iron_hoe,copper_hoe,shears",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "bow",
            "diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,diamond_pickaxe,stone_pickaxe,golden_pickaxe,netherite_pickaxe,wooden_pickaxe,iron_pickaxe,copper_pickaxe,diamond_shovel,stone_shovel,golden_shovel,netherite_shovel,wooden_shovel,iron_shovel,copper_shovel,diamond_hoe,stone_hoe,golden_hoe,netherite_hoe,wooden_hoe,iron_hoe,copper_hoe",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots",
            "trident", "bow",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "trident", "fishing_rod",
            "diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "fishing_rod",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet,elytra,shield,diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,diamond_pickaxe,stone_pickaxe,golden_pickaxe,netherite_pickaxe,wooden_pickaxe,iron_pickaxe,copper_pickaxe,diamond_shovel,stone_shovel,golden_shovel,netherite_shovel,wooden_shovel,iron_shovel,copper_shovel,diamond_hoe,stone_hoe,golden_hoe,netherite_hoe,wooden_hoe,iron_hoe,copper_hoe,bow,crossbow,trident,flint_and_steel,shears,brush,fishing_rod,carrot_on_a_stick,warped_fungus_on_a_stick,mace,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "crossbow", "crossbow", "bow",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "bow", "crossbow",
            "leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "trident",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,diamond_pickaxe,stone_pickaxe,golden_pickaxe,netherite_pickaxe,wooden_pickaxe,iron_pickaxe,copper_pickaxe,diamond_shovel,stone_shovel,golden_shovel,netherite_shovel,wooden_shovel,iron_shovel,copper_shovel,diamond_hoe,stone_hoe,golden_hoe,netherite_hoe,wooden_hoe,iron_hoe,copper_hoe",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword",
            "leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings",
            "leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet,elytra,shield,diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,diamond_pickaxe,stone_pickaxe,golden_pickaxe,netherite_pickaxe,wooden_pickaxe,iron_pickaxe,copper_pickaxe,diamond_shovel,stone_shovel,golden_shovel,netherite_shovel,wooden_shovel,iron_shovel,copper_shovel,diamond_hoe,stone_hoe,golden_hoe,netherite_hoe,wooden_hoe,iron_hoe,copper_hoe,bow,crossbow,trident,flint_and_steel,shears,brush,fishing_rod,carrot_on_a_stick,warped_fungus_on_a_stick,mace,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet,elytra,shield,diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,diamond_pickaxe,stone_pickaxe,golden_pickaxe,netherite_pickaxe,wooden_pickaxe,iron_pickaxe,copper_pickaxe,diamond_shovel,stone_shovel,golden_shovel,netherite_shovel,wooden_shovel,iron_shovel,copper_shovel,diamond_hoe,stone_hoe,golden_hoe,netherite_hoe,wooden_hoe,iron_hoe,copper_hoe,bow,crossbow,trident,flint_and_steel,shears,brush,fishing_rod,carrot_on_a_stick,warped_fungus_on_a_stick,mace,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear,compass,carved_pumpkin,player_head,creeper_head,zombie_head,skeleton_skull,wither_skeleton_skull,dragon_head,piglin_head",
            "mace",
    };

    /** 铁砧用：supportedItemIds（可接受该附魔的物品；含命名空间已剥离）。 */
    static final String[] SUPPORTED = {

            "leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear,diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,mace",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet,elytra,player_head,creeper_head,zombie_head,skeleton_skull,wither_skeleton_skull,dragon_head,piglin_head,carved_pumpkin",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "mace", "trident", "mace",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots",
            "diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,diamond_pickaxe,stone_pickaxe,golden_pickaxe,netherite_pickaxe,wooden_pickaxe,iron_pickaxe,copper_pickaxe,diamond_shovel,stone_shovel,golden_shovel,netherite_shovel,wooden_shovel,iron_shovel,copper_shovel,diamond_hoe,stone_hoe,golden_hoe,netherite_hoe,wooden_hoe,iron_hoe,copper_hoe,shears",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear,mace",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "bow",
            "diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,diamond_pickaxe,stone_pickaxe,golden_pickaxe,netherite_pickaxe,wooden_pickaxe,iron_pickaxe,copper_pickaxe,diamond_shovel,stone_shovel,golden_shovel,netherite_shovel,wooden_shovel,iron_shovel,copper_shovel,diamond_hoe,stone_hoe,golden_hoe,netherite_hoe,wooden_hoe,iron_hoe,copper_hoe",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots",
            "trident", "bow",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "trident", "fishing_rod",
            "diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "fishing_rod",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet,elytra,shield,diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,diamond_pickaxe,stone_pickaxe,golden_pickaxe,netherite_pickaxe,wooden_pickaxe,iron_pickaxe,copper_pickaxe,diamond_shovel,stone_shovel,golden_shovel,netherite_shovel,wooden_shovel,iron_shovel,copper_shovel,diamond_hoe,stone_hoe,golden_hoe,netherite_hoe,wooden_hoe,iron_hoe,copper_hoe,bow,crossbow,trident,flint_and_steel,shears,brush,fishing_rod,carrot_on_a_stick,warped_fungus_on_a_stick,mace,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "crossbow", "crossbow", "bow",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "bow", "crossbow",
            "leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "trident",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear,diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe",
            "diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,diamond_pickaxe,stone_pickaxe,golden_pickaxe,netherite_pickaxe,wooden_pickaxe,iron_pickaxe,copper_pickaxe,diamond_shovel,stone_shovel,golden_shovel,netherite_shovel,wooden_shovel,iron_shovel,copper_shovel,diamond_hoe,stone_hoe,golden_hoe,netherite_hoe,wooden_hoe,iron_hoe,copper_hoe",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear,diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,mace",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots",
            "diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword",
            "leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet,elytra,shield,diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,diamond_pickaxe,stone_pickaxe,golden_pickaxe,netherite_pickaxe,wooden_pickaxe,iron_pickaxe,copper_pickaxe,diamond_shovel,stone_shovel,golden_shovel,netherite_shovel,wooden_shovel,iron_shovel,copper_shovel,diamond_hoe,stone_hoe,golden_hoe,netherite_hoe,wooden_hoe,iron_hoe,copper_hoe,bow,crossbow,trident,flint_and_steel,shears,brush,fishing_rod,carrot_on_a_stick,warped_fungus_on_a_stick,mace,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear",
            "leather_boots,copper_boots,chainmail_boots,golden_boots,iron_boots,diamond_boots,netherite_boots,leather_leggings,copper_leggings,chainmail_leggings,golden_leggings,iron_leggings,diamond_leggings,netherite_leggings,leather_chestplate,copper_chestplate,chainmail_chestplate,golden_chestplate,iron_chestplate,diamond_chestplate,netherite_chestplate,leather_helmet,copper_helmet,chainmail_helmet,golden_helmet,iron_helmet,diamond_helmet,netherite_helmet,turtle_helmet,elytra,shield,diamond_sword,stone_sword,golden_sword,netherite_sword,wooden_sword,iron_sword,copper_sword,diamond_axe,stone_axe,golden_axe,netherite_axe,wooden_axe,iron_axe,copper_axe,diamond_pickaxe,stone_pickaxe,golden_pickaxe,netherite_pickaxe,wooden_pickaxe,iron_pickaxe,copper_pickaxe,diamond_shovel,stone_shovel,golden_shovel,netherite_shovel,wooden_shovel,iron_shovel,copper_shovel,diamond_hoe,stone_hoe,golden_hoe,netherite_hoe,wooden_hoe,iron_hoe,copper_hoe,bow,crossbow,trident,flint_and_steel,shears,brush,fishing_rod,carrot_on_a_stick,warped_fungus_on_a_stick,mace,diamond_spear,stone_spear,golden_spear,netherite_spear,wooden_spear,iron_spear,copper_spear,compass,carved_pumpkin,player_head,creeper_head,zombie_head,skeleton_skull,wither_skeleton_skull,dragon_head,piglin_head",
            "mace",
    };

    static final String[] CONFLICTS = {
            "", "breach,density,impaling,sharpness,smite", "",
            "fire_protection,projectile_protection,protection",
            "bane_of_arthropods,density,impaling,sharpness,smite", "riptide",
            "bane_of_arthropods,breach,impaling,sharpness,smite", "frost_walker", "", "", "",
            "blast_protection,projectile_protection,protection", "", "silk_touch", "depth_strider",
            "bane_of_arthropods,breach,density,sharpness,smite", "mending", "", "", "riptide", "", "",
            "", "infinity", "piercing", "multishot", "", "blast_protection,fire_protection,protection",
            "blast_protection,fire_protection,projectile_protection", "", "", "", "channeling,loyalty",
            "bane_of_arthropods,breach,density,impaling,smite", "fortune",
            "bane_of_arthropods,breach,density,impaling,sharpness", "", "", "", "", "", "", "",
    };

    /** 带 enchantable 组件的物品：名称与数值（item_components.json）。 */
    static final String[] ENCHANTABLE_NAMES = {
            "turtle_helmet", "bow", "wooden_sword", "wooden_shovel", "wooden_pickaxe", "wooden_axe",
            "wooden_hoe", "copper_sword", "copper_shovel", "copper_pickaxe", "copper_axe",
            "copper_hoe", "stone_sword", "stone_shovel", "stone_pickaxe", "stone_axe", "stone_hoe",
            "golden_sword", "golden_shovel", "golden_pickaxe", "golden_axe", "golden_hoe",
            "iron_sword", "iron_shovel", "iron_pickaxe", "iron_axe", "iron_hoe", "diamond_sword",
            "diamond_shovel", "diamond_pickaxe", "diamond_axe", "diamond_hoe", "netherite_sword",
            "netherite_shovel", "netherite_pickaxe", "netherite_axe", "netherite_hoe",
            "leather_helmet", "leather_chestplate", "leather_leggings", "leather_boots",
            "copper_helmet", "copper_chestplate", "copper_leggings", "copper_boots",
            "chainmail_helmet", "chainmail_chestplate", "chainmail_leggings", "chainmail_boots",
            "iron_helmet", "iron_chestplate", "iron_leggings", "iron_boots", "diamond_helmet",
            "diamond_chestplate", "diamond_leggings", "diamond_boots", "golden_helmet",
            "golden_chestplate", "golden_leggings", "golden_boots", "netherite_helmet",
            "netherite_chestplate", "netherite_leggings", "netherite_boots", "book", "fishing_rod",
            "mace", "wooden_spear", "stone_spear", "copper_spear", "iron_spear", "golden_spear",
            "diamond_spear", "netherite_spear", "trident", "crossbow",
    };

    static final int[] ENCHANTABLE_VALUES = {
            9, 1, 15, 15, 15, 15, 15, 13, 13, 13, 13, 13, 5, 5, 5, 5,
            5, 22, 22, 22, 22, 22, 14, 14, 14, 14, 14, 10, 10, 10, 10, 10,
            15, 15, 15, 15, 15, 15, 15, 15, 15, 8, 8, 8, 8, 12, 12, 12,
            12, 9, 9, 9, 9, 10, 10, 10, 10, 25, 25, 25, 25, 15, 15, 15,
            15, 1, 1, 15, 15, 5, 13, 14, 22, 10, 15, 1, 1,
    };

    private EnchantingData() {
    }
}
