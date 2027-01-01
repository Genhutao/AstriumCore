package com.mcchajian.rt.command.builtin;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 附魔兼容性 / 互斥表 —— 由 {@code reference/mcdata/enchantments_full.json}
 * 的 1.21.11 附魔注册表数据生成（43 条附魔、supportedItemIds 与 exclusive_set
 * 冲突集），仅服务于 {@code /enchant} 的 vanilla 兼容性判定。
 *
 * <p>数据来源为真实游戏注册表导出（非手写猜测）：{@code supportedItemIds} 逐项列出
 * 可接受该附魔的物品 id；按附魔各自声明的 exclusiveSet 与标签成员展开互斥关系。
 * 生成脚本：{@code tools/server-bench/gen_enchantment_data.py}（勿手改本文件）。
 */
final class EnchantmentCompatData {

    private static final String[] KEYS = {
            "aqua_affinity",
            "bane_of_arthropods",
            "binding_curse",
            "blast_protection",
            "breach",
            "channeling",
            "density",
            "depth_strider",
            "efficiency",
            "feather_falling",
            "fire_aspect",
            "fire_protection",
            "flame",
            "fortune",
            "frost_walker",
            "impaling",
            "infinity",
            "knockback",
            "looting",
            "loyalty",
            "luck_of_the_sea",
            "lunge",
            "lure",
            "mending",
            "multishot",
            "piercing",
            "power",
            "projectile_protection",
            "protection",
            "punch",
            "quick_charge",
            "respiration",
            "riptide",
            "sharpness",
            "silk_touch",
            "smite",
            "soul_speed",
            "sweeping_edge",
            "swift_sneak",
            "thorns",
            "unbreaking",
            "vanishing_curse",
            "wind_burst",
    };

    private static final String[] SUPPORTED = {
            "chainmail_helmet,copper_helmet,diamond_helmet,golden_helmet,iron_helmet,leather_helmet,netherite_helmet,turtle_helmet",
            "copper_axe,copper_spear,copper_sword,diamond_axe,diamond_spear,diamond_sword,golden_axe,golden_spear,golden_sword,iron_axe,iron_spear,iron_sword,mace,netherite_axe,netherite_spear,netherite_sword,stone_axe,stone_spear,stone_sword,wooden_axe,wooden_spear,wooden_sword",
            "carved_pumpkin,chainmail_boots,chainmail_chestplate,chainmail_helmet,chainmail_leggings,copper_boots,copper_chestplate,copper_helmet,copper_leggings,creeper_head,diamond_boots,diamond_chestplate,diamond_helmet,diamond_leggings,dragon_head,elytra,golden_boots,golden_chestplate,golden_helmet,golden_leggings,iron_boots,iron_chestplate,iron_helmet,iron_leggings,leather_boots,leather_chestplate,leather_helmet,leather_leggings,netherite_boots,netherite_chestplate,netherite_helmet,netherite_leggings,piglin_head,player_head,skeleton_skull,turtle_helmet,wither_skeleton_skull,zombie_head",
            "chainmail_boots,chainmail_chestplate,chainmail_helmet,chainmail_leggings,copper_boots,copper_chestplate,copper_helmet,copper_leggings,diamond_boots,diamond_chestplate,diamond_helmet,diamond_leggings,golden_boots,golden_chestplate,golden_helmet,golden_leggings,iron_boots,iron_chestplate,iron_helmet,iron_leggings,leather_boots,leather_chestplate,leather_helmet,leather_leggings,netherite_boots,netherite_chestplate,netherite_helmet,netherite_leggings,turtle_helmet",
            "mace",
            "trident",
            "mace",
            "chainmail_boots,copper_boots,diamond_boots,golden_boots,iron_boots,leather_boots,netherite_boots",
            "copper_axe,copper_hoe,copper_pickaxe,copper_shovel,diamond_axe,diamond_hoe,diamond_pickaxe,diamond_shovel,golden_axe,golden_hoe,golden_pickaxe,golden_shovel,iron_axe,iron_hoe,iron_pickaxe,iron_shovel,netherite_axe,netherite_hoe,netherite_pickaxe,netherite_shovel,shears,stone_axe,stone_hoe,stone_pickaxe,stone_shovel,wooden_axe,wooden_hoe,wooden_pickaxe,wooden_shovel",
            "chainmail_boots,copper_boots,diamond_boots,golden_boots,iron_boots,leather_boots,netherite_boots",
            "copper_spear,copper_sword,diamond_spear,diamond_sword,golden_spear,golden_sword,iron_spear,iron_sword,mace,netherite_spear,netherite_sword,stone_spear,stone_sword,wooden_spear,wooden_sword",
            "chainmail_boots,chainmail_chestplate,chainmail_helmet,chainmail_leggings,copper_boots,copper_chestplate,copper_helmet,copper_leggings,diamond_boots,diamond_chestplate,diamond_helmet,diamond_leggings,golden_boots,golden_chestplate,golden_helmet,golden_leggings,iron_boots,iron_chestplate,iron_helmet,iron_leggings,leather_boots,leather_chestplate,leather_helmet,leather_leggings,netherite_boots,netherite_chestplate,netherite_helmet,netherite_leggings,turtle_helmet",
            "bow",
            "copper_axe,copper_hoe,copper_pickaxe,copper_shovel,diamond_axe,diamond_hoe,diamond_pickaxe,diamond_shovel,golden_axe,golden_hoe,golden_pickaxe,golden_shovel,iron_axe,iron_hoe,iron_pickaxe,iron_shovel,netherite_axe,netherite_hoe,netherite_pickaxe,netherite_shovel,stone_axe,stone_hoe,stone_pickaxe,stone_shovel,wooden_axe,wooden_hoe,wooden_pickaxe,wooden_shovel",
            "chainmail_boots,copper_boots,diamond_boots,golden_boots,iron_boots,leather_boots,netherite_boots",
            "trident",
            "bow",
            "copper_spear,copper_sword,diamond_spear,diamond_sword,golden_spear,golden_sword,iron_spear,iron_sword,netherite_spear,netherite_sword,stone_spear,stone_sword,wooden_spear,wooden_sword",
            "copper_spear,copper_sword,diamond_spear,diamond_sword,golden_spear,golden_sword,iron_spear,iron_sword,netherite_spear,netherite_sword,stone_spear,stone_sword,wooden_spear,wooden_sword",
            "trident",
            "fishing_rod",
            "copper_spear,diamond_spear,golden_spear,iron_spear,netherite_spear,stone_spear,wooden_spear",
            "fishing_rod",
            "bow,brush,carrot_on_a_stick,chainmail_boots,chainmail_chestplate,chainmail_helmet,chainmail_leggings,copper_axe,copper_boots,copper_chestplate,copper_helmet,copper_hoe,copper_leggings,copper_pickaxe,copper_shovel,copper_spear,copper_sword,crossbow,diamond_axe,diamond_boots,diamond_chestplate,diamond_helmet,diamond_hoe,diamond_leggings,diamond_pickaxe,diamond_shovel,diamond_spear,diamond_sword,elytra,fishing_rod,flint_and_steel,golden_axe,golden_boots,golden_chestplate,golden_helmet,golden_hoe,golden_leggings,golden_pickaxe,golden_shovel,golden_spear,golden_sword,iron_axe,iron_boots,iron_chestplate,iron_helmet,iron_hoe,iron_leggings,iron_pickaxe,iron_shovel,iron_spear,iron_sword,leather_boots,leather_chestplate,leather_helmet,leather_leggings,mace,netherite_axe,netherite_boots,netherite_chestplate,netherite_helmet,netherite_hoe,netherite_leggings,netherite_pickaxe,netherite_shovel,netherite_spear,netherite_sword,shears,shield,stone_axe,stone_hoe,stone_pickaxe,stone_shovel,stone_spear,stone_sword,trident,turtle_helmet,warped_fungus_on_a_stick,wooden_axe,wooden_hoe,wooden_pickaxe,wooden_shovel,wooden_spear,wooden_sword",
            "crossbow",
            "crossbow",
            "bow",
            "chainmail_boots,chainmail_chestplate,chainmail_helmet,chainmail_leggings,copper_boots,copper_chestplate,copper_helmet,copper_leggings,diamond_boots,diamond_chestplate,diamond_helmet,diamond_leggings,golden_boots,golden_chestplate,golden_helmet,golden_leggings,iron_boots,iron_chestplate,iron_helmet,iron_leggings,leather_boots,leather_chestplate,leather_helmet,leather_leggings,netherite_boots,netherite_chestplate,netherite_helmet,netherite_leggings,turtle_helmet",
            "chainmail_boots,chainmail_chestplate,chainmail_helmet,chainmail_leggings,copper_boots,copper_chestplate,copper_helmet,copper_leggings,diamond_boots,diamond_chestplate,diamond_helmet,diamond_leggings,golden_boots,golden_chestplate,golden_helmet,golden_leggings,iron_boots,iron_chestplate,iron_helmet,iron_leggings,leather_boots,leather_chestplate,leather_helmet,leather_leggings,netherite_boots,netherite_chestplate,netherite_helmet,netherite_leggings,turtle_helmet",
            "bow",
            "crossbow",
            "chainmail_helmet,copper_helmet,diamond_helmet,golden_helmet,iron_helmet,leather_helmet,netherite_helmet,turtle_helmet",
            "trident",
            "copper_axe,copper_spear,copper_sword,diamond_axe,diamond_spear,diamond_sword,golden_axe,golden_spear,golden_sword,iron_axe,iron_spear,iron_sword,netherite_axe,netherite_spear,netherite_sword,stone_axe,stone_spear,stone_sword,wooden_axe,wooden_spear,wooden_sword",
            "copper_axe,copper_hoe,copper_pickaxe,copper_shovel,diamond_axe,diamond_hoe,diamond_pickaxe,diamond_shovel,golden_axe,golden_hoe,golden_pickaxe,golden_shovel,iron_axe,iron_hoe,iron_pickaxe,iron_shovel,netherite_axe,netherite_hoe,netherite_pickaxe,netherite_shovel,stone_axe,stone_hoe,stone_pickaxe,stone_shovel,wooden_axe,wooden_hoe,wooden_pickaxe,wooden_shovel",
            "copper_axe,copper_spear,copper_sword,diamond_axe,diamond_spear,diamond_sword,golden_axe,golden_spear,golden_sword,iron_axe,iron_spear,iron_sword,mace,netherite_axe,netherite_spear,netherite_sword,stone_axe,stone_spear,stone_sword,wooden_axe,wooden_spear,wooden_sword",
            "chainmail_boots,copper_boots,diamond_boots,golden_boots,iron_boots,leather_boots,netherite_boots",
            "copper_sword,diamond_sword,golden_sword,iron_sword,netherite_sword,stone_sword,wooden_sword",
            "chainmail_leggings,copper_leggings,diamond_leggings,golden_leggings,iron_leggings,leather_leggings,netherite_leggings",
            "chainmail_boots,chainmail_chestplate,chainmail_helmet,chainmail_leggings,copper_boots,copper_chestplate,copper_helmet,copper_leggings,diamond_boots,diamond_chestplate,diamond_helmet,diamond_leggings,golden_boots,golden_chestplate,golden_helmet,golden_leggings,iron_boots,iron_chestplate,iron_helmet,iron_leggings,leather_boots,leather_chestplate,leather_helmet,leather_leggings,netherite_boots,netherite_chestplate,netherite_helmet,netherite_leggings,turtle_helmet",
            "bow,brush,carrot_on_a_stick,chainmail_boots,chainmail_chestplate,chainmail_helmet,chainmail_leggings,copper_axe,copper_boots,copper_chestplate,copper_helmet,copper_hoe,copper_leggings,copper_pickaxe,copper_shovel,copper_spear,copper_sword,crossbow,diamond_axe,diamond_boots,diamond_chestplate,diamond_helmet,diamond_hoe,diamond_leggings,diamond_pickaxe,diamond_shovel,diamond_spear,diamond_sword,elytra,fishing_rod,flint_and_steel,golden_axe,golden_boots,golden_chestplate,golden_helmet,golden_hoe,golden_leggings,golden_pickaxe,golden_shovel,golden_spear,golden_sword,iron_axe,iron_boots,iron_chestplate,iron_helmet,iron_hoe,iron_leggings,iron_pickaxe,iron_shovel,iron_spear,iron_sword,leather_boots,leather_chestplate,leather_helmet,leather_leggings,mace,netherite_axe,netherite_boots,netherite_chestplate,netherite_helmet,netherite_hoe,netherite_leggings,netherite_pickaxe,netherite_shovel,netherite_spear,netherite_sword,shears,shield,stone_axe,stone_hoe,stone_pickaxe,stone_shovel,stone_spear,stone_sword,trident,turtle_helmet,warped_fungus_on_a_stick,wooden_axe,wooden_hoe,wooden_pickaxe,wooden_shovel,wooden_spear,wooden_sword",
            "bow,brush,carrot_on_a_stick,carved_pumpkin,chainmail_boots,chainmail_chestplate,chainmail_helmet,chainmail_leggings,compass,copper_axe,copper_boots,copper_chestplate,copper_helmet,copper_hoe,copper_leggings,copper_pickaxe,copper_shovel,copper_spear,copper_sword,creeper_head,crossbow,diamond_axe,diamond_boots,diamond_chestplate,diamond_helmet,diamond_hoe,diamond_leggings,diamond_pickaxe,diamond_shovel,diamond_spear,diamond_sword,dragon_head,elytra,fishing_rod,flint_and_steel,golden_axe,golden_boots,golden_chestplate,golden_helmet,golden_hoe,golden_leggings,golden_pickaxe,golden_shovel,golden_spear,golden_sword,iron_axe,iron_boots,iron_chestplate,iron_helmet,iron_hoe,iron_leggings,iron_pickaxe,iron_shovel,iron_spear,iron_sword,leather_boots,leather_chestplate,leather_helmet,leather_leggings,mace,netherite_axe,netherite_boots,netherite_chestplate,netherite_helmet,netherite_hoe,netherite_leggings,netherite_pickaxe,netherite_shovel,netherite_spear,netherite_sword,piglin_head,player_head,shears,shield,skeleton_skull,stone_axe,stone_hoe,stone_pickaxe,stone_shovel,stone_spear,stone_sword,trident,turtle_helmet,warped_fungus_on_a_stick,wither_skeleton_skull,wooden_axe,wooden_hoe,wooden_pickaxe,wooden_shovel,wooden_spear,wooden_sword,zombie_head",
            "mace",
    };

    private static final String[] CONFLICTS = {
            "",
            "breach,density,impaling,sharpness,smite",
            "",
            "fire_protection,projectile_protection,protection",
            "bane_of_arthropods,density,impaling,sharpness,smite",
            "riptide",
            "bane_of_arthropods,breach,impaling,sharpness,smite",
            "frost_walker",
            "",
            "",
            "",
            "blast_protection,projectile_protection,protection",
            "",
            "silk_touch",
            "depth_strider",
            "bane_of_arthropods,breach,density,sharpness,smite",
            "mending",
            "",
            "",
            "riptide",
            "",
            "",
            "",
            "infinity",
            "piercing",
            "multishot",
            "",
            "blast_protection,fire_protection,protection",
            "blast_protection,fire_protection,projectile_protection",
            "",
            "",
            "",
            "channeling,loyalty",
            "bane_of_arthropods,breach,density,impaling,smite",
            "fortune",
            "bane_of_arthropods,breach,density,impaling,sharpness",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
    };

    private static final Map<String, Set<String>> SUPPORTED_BY_KEY = build(SUPPORTED);
    private static final Map<String, Set<String>> CONFLICTS_BY_KEY = build(CONFLICTS);

    private EnchantmentCompatData() {
    }

    private static Map<String, Set<String>> build(final String[] rows) {
        final Map<String, Set<String>> out = new HashMap<>();
        for (int i = 0; i < KEYS.length; i++) {
            final Set<String> values = new LinkedHashSet<>();
            final String row = rows[i];
            if (row != null && !row.isEmpty()) {
                for (final String part : row.split(",")) {
                    if (!part.isEmpty()) {
                        values.add(part);
                    }
                }
            }
            out.put(KEYS[i], Collections.unmodifiableSet(values));
        }
        return Collections.unmodifiableMap(out);
    }

    /** 规范 key（小写、无命名空间）。 */
    private static String keyOf(final String enchantmentName) {
        if (enchantmentName == null) {
            return "";
        }
        String key = enchantmentName.toLowerCase(Locale.ROOT);
        if (key.startsWith("minecraft:")) {
            key = key.substring("minecraft:".length());
        }
        return key;
    }

    /** 该附魔是否可作用于给定物品 id（小写、无命名空间，如 {@code diamond_sword}）。 */
    static boolean supports(final String enchantmentKey, final String itemId) {
        final Set<String> supported = SUPPORTED_BY_KEY.get(keyOf(enchantmentKey));
        return supported != null && supported.contains(itemId);
    }

    /** 两个附魔是否互斥（对称判定；数据表只读）。 */
    static boolean conflicts(final String firstKey, final String secondKey) {
        final String a = keyOf(firstKey);
        final String b = keyOf(secondKey);
        final Set<String> ca = CONFLICTS_BY_KEY.get(a);
        final Set<String> cb = CONFLICTS_BY_KEY.get(b);
        return (ca != null && ca.contains(b)) || (cb != null && cb.contains(a));
    }
}
