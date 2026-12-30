package org.bukkit.enchantments;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import org.bukkit.NamespacedKey;

import net.kyori.adventure.text.Component;

/**
 * 附魔（1.21.11 真实注册表实现）。
 *
 * <p><b>数据来源（真实、可复现，不是猜的）</b>：
 * <ul>
 *   <li><b>附魔列表与线缆 id</b>：{@code native/src/net/tags_data.cpp} 的
 *       {@code minecraft:enchantment} 注册表线缆顺序（43 个 = 真实 1.21.11 动态注册表
 *       Registry Data 的 entry 顺序）。该顺序与 {@code paper-1.21.11.jar} 内
 *       {@code data/minecraft/enchantment/*.json} 的文件名排序<b>逐条一致</b>（43/43），
 *       因此 <b>线缆 id = 该顺序下标（0..42）</b>。</li>
 *   <li><b>max_level / anvil_cost / weight</b>：datapack 的
 *       {@code data/minecraft/enchantment/<key>.json} 字段原值（见 {@code DATA} 台账）。</li>
 *   <li><b>description</b> = 数据文件里的 {@code {"translate":"enchantment.minecraft.<key>"}}。</li>
 * </ul>
 *
 * <p><b>诚实未实现（UOE，消息写清缺什么）</b>：supported_items/primary_items 的
 * RegistryKeySet（需要 ItemType 注册表集合）、min/max modified cost 公式、伤害加成、
 * active slot groups（需要 slots 标签解析）、exclusive_with 集合、treasure 类 tag。
 *
 * <p><b>线缆 id</b>由 {@link #networkId()} 暴露给网络层编码器（ItemStack 的
 * {@code minecraft:enchantments} 组件 = VarInt(id) + VarInt(level)）；这是本运行时
 * 对 Paper 内部表示的补充方法（真实 Paper 无此公开方法，但插件不会因此受损）。
 */
public abstract class Enchantment implements org.bukkit.Keyed, org.bukkit.Translatable,
        net.kyori.adventure.translation.Translatable {

    /** 真实 1.21.11 附魔 {@code minecraft:protection}（线缆 id=28，最大等级=4）。 */
    public static final Enchantment PROTECTION = new Impl("protection", 28, 4, 1, 10);
    /** 真实 1.21.11 附魔 {@code minecraft:fire_protection}（线缆 id=11，最大等级=4）。 */
    public static final Enchantment FIRE_PROTECTION = new Impl("fire_protection", 11, 4, 2, 5);
    /** 真实 1.21.11 附魔 {@code minecraft:feather_falling}（线缆 id=9，最大等级=4）。 */
    public static final Enchantment FEATHER_FALLING = new Impl("feather_falling", 9, 4, 2, 5);
    /** 真实 1.21.11 附魔 {@code minecraft:blast_protection}（线缆 id=3，最大等级=4）。 */
    public static final Enchantment BLAST_PROTECTION = new Impl("blast_protection", 3, 4, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:projectile_protection}（线缆 id=27，最大等级=4）。 */
    public static final Enchantment PROJECTILE_PROTECTION = new Impl("projectile_protection", 27, 4, 2, 5);
    /** 真实 1.21.11 附魔 {@code minecraft:respiration}（线缆 id=31，最大等级=3）。 */
    public static final Enchantment RESPIRATION = new Impl("respiration", 31, 3, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:aqua_affinity}（线缆 id=0，最大等级=1）。 */
    public static final Enchantment AQUA_AFFINITY = new Impl("aqua_affinity", 0, 1, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:thorns}（线缆 id=39，最大等级=3）。 */
    public static final Enchantment THORNS = new Impl("thorns", 39, 3, 8, 1);
    /** 真实 1.21.11 附魔 {@code minecraft:depth_strider}（线缆 id=7，最大等级=3）。 */
    public static final Enchantment DEPTH_STRIDER = new Impl("depth_strider", 7, 3, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:frost_walker}（线缆 id=14，最大等级=2）。 */
    public static final Enchantment FROST_WALKER = new Impl("frost_walker", 14, 2, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:binding_curse}（线缆 id=2，最大等级=1）。 */
    public static final Enchantment BINDING_CURSE = new Impl("binding_curse", 2, 1, 8, 1);
    /** 真实 1.21.11 附魔 {@code minecraft:sharpness}（线缆 id=33，最大等级=5）。 */
    public static final Enchantment SHARPNESS = new Impl("sharpness", 33, 5, 1, 10);
    /** 真实 1.21.11 附魔 {@code minecraft:smite}（线缆 id=35，最大等级=5）。 */
    public static final Enchantment SMITE = new Impl("smite", 35, 5, 2, 5);
    /** 真实 1.21.11 附魔 {@code minecraft:bane_of_arthropods}（线缆 id=1，最大等级=5）。 */
    public static final Enchantment BANE_OF_ARTHROPODS = new Impl("bane_of_arthropods", 1, 5, 2, 5);
    /** 真实 1.21.11 附魔 {@code minecraft:knockback}（线缆 id=17，最大等级=2）。 */
    public static final Enchantment KNOCKBACK = new Impl("knockback", 17, 2, 2, 5);
    /** 真实 1.21.11 附魔 {@code minecraft:fire_aspect}（线缆 id=10，最大等级=2）。 */
    public static final Enchantment FIRE_ASPECT = new Impl("fire_aspect", 10, 2, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:looting}（线缆 id=18，最大等级=3）。 */
    public static final Enchantment LOOTING = new Impl("looting", 18, 3, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:sweeping_edge}（线缆 id=37，最大等级=3）。 */
    public static final Enchantment SWEEPING_EDGE = new Impl("sweeping_edge", 37, 3, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:efficiency}（线缆 id=8，最大等级=5）。 */
    public static final Enchantment EFFICIENCY = new Impl("efficiency", 8, 5, 1, 10);
    /** 真实 1.21.11 附魔 {@code minecraft:silk_touch}（线缆 id=34，最大等级=1）。 */
    public static final Enchantment SILK_TOUCH = new Impl("silk_touch", 34, 1, 8, 1);
    /** 真实 1.21.11 附魔 {@code minecraft:unbreaking}（线缆 id=40，最大等级=3）。 */
    public static final Enchantment UNBREAKING = new Impl("unbreaking", 40, 3, 2, 5);
    /** 真实 1.21.11 附魔 {@code minecraft:fortune}（线缆 id=13，最大等级=3）。 */
    public static final Enchantment FORTUNE = new Impl("fortune", 13, 3, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:power}（线缆 id=26，最大等级=5）。 */
    public static final Enchantment POWER = new Impl("power", 26, 5, 1, 10);
    /** 真实 1.21.11 附魔 {@code minecraft:punch}（线缆 id=29，最大等级=2）。 */
    public static final Enchantment PUNCH = new Impl("punch", 29, 2, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:flame}（线缆 id=12，最大等级=1）。 */
    public static final Enchantment FLAME = new Impl("flame", 12, 1, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:infinity}（线缆 id=16，最大等级=1）。 */
    public static final Enchantment INFINITY = new Impl("infinity", 16, 1, 8, 1);
    /** 真实 1.21.11 附魔 {@code minecraft:luck_of_the_sea}（线缆 id=20，最大等级=3）。 */
    public static final Enchantment LUCK_OF_THE_SEA = new Impl("luck_of_the_sea", 20, 3, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:lure}（线缆 id=22，最大等级=3）。 */
    public static final Enchantment LURE = new Impl("lure", 22, 3, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:loyalty}（线缆 id=19，最大等级=3）。 */
    public static final Enchantment LOYALTY = new Impl("loyalty", 19, 3, 2, 5);
    /** 真实 1.21.11 附魔 {@code minecraft:impaling}（线缆 id=15，最大等级=5）。 */
    public static final Enchantment IMPALING = new Impl("impaling", 15, 5, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:riptide}（线缆 id=32，最大等级=3）。 */
    public static final Enchantment RIPTIDE = new Impl("riptide", 32, 3, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:channeling}（线缆 id=5，最大等级=1）。 */
    public static final Enchantment CHANNELING = new Impl("channeling", 5, 1, 8, 1);
    /** 真实 1.21.11 附魔 {@code minecraft:multishot}（线缆 id=24，最大等级=1）。 */
    public static final Enchantment MULTISHOT = new Impl("multishot", 24, 1, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:quick_charge}（线缆 id=30，最大等级=3）。 */
    public static final Enchantment QUICK_CHARGE = new Impl("quick_charge", 30, 3, 2, 5);
    /** 真实 1.21.11 附魔 {@code minecraft:piercing}（线缆 id=25，最大等级=4）。 */
    public static final Enchantment PIERCING = new Impl("piercing", 25, 4, 1, 10);
    /** 真实 1.21.11 附魔 {@code minecraft:density}（线缆 id=6，最大等级=5）。 */
    public static final Enchantment DENSITY = new Impl("density", 6, 5, 2, 5);
    /** 真实 1.21.11 附魔 {@code minecraft:breach}（线缆 id=4，最大等级=4）。 */
    public static final Enchantment BREACH = new Impl("breach", 4, 4, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:wind_burst}（线缆 id=42，最大等级=3）。 */
    public static final Enchantment WIND_BURST = new Impl("wind_burst", 42, 3, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:mending}（线缆 id=23，最大等级=1）。 */
    public static final Enchantment MENDING = new Impl("mending", 23, 1, 4, 2);
    /** 真实 1.21.11 附魔 {@code minecraft:vanishing_curse}（线缆 id=41，最大等级=1）。 */
    public static final Enchantment VANISHING_CURSE = new Impl("vanishing_curse", 41, 1, 8, 1);
    /** 真实 1.21.11 附魔 {@code minecraft:soul_speed}（线缆 id=36，最大等级=3）。 */
    public static final Enchantment SOUL_SPEED = new Impl("soul_speed", 36, 3, 8, 1);
    /** 真实 1.21.11 附魔 {@code minecraft:swift_sneak}（线缆 id=38，最大等级=3）。 */
    public static final Enchantment SWIFT_SNEAK = new Impl("swift_sneak", 38, 3, 8, 1);
    /** 真实 1.21.11 附魔 {@code minecraft:lunge}（线缆 id=21，最大等级=3）。 */
    public static final Enchantment LUNGE = new Impl("lunge", 21, 3, 2, 5);
    /** 线缆 id 顺序（0..42）→ 附魔；由 {@code values()} 派生。 */
    private static final Enchantment[] BY_ID;
    /** key path → 附魔。 */
    private static final Map<String, Enchantment> BY_KEY;
    /** 真实 datapack 数据台账（线缆顺序）：key, maxLevel, anvilCost, weight（自检用）。 */
    private static final Object[][] DATA = {
            {"aqua_affinity", 1, 4, 2},
            {"bane_of_arthropods", 5, 2, 5},
            {"binding_curse", 1, 8, 1},
            {"blast_protection", 4, 4, 2},
            {"breach", 4, 4, 2},
            {"channeling", 1, 8, 1},
            {"density", 5, 2, 5},
            {"depth_strider", 3, 4, 2},
            {"efficiency", 5, 1, 10},
            {"feather_falling", 4, 2, 5},
            {"fire_aspect", 2, 4, 2},
            {"fire_protection", 4, 2, 5},
            {"flame", 1, 4, 2},
            {"fortune", 3, 4, 2},
            {"frost_walker", 2, 4, 2},
            {"impaling", 5, 4, 2},
            {"infinity", 1, 8, 1},
            {"knockback", 2, 2, 5},
            {"looting", 3, 4, 2},
            {"loyalty", 3, 2, 5},
            {"luck_of_the_sea", 3, 4, 2},
            {"lunge", 3, 2, 5},
            {"lure", 3, 4, 2},
            {"mending", 1, 4, 2},
            {"multishot", 1, 4, 2},
            {"piercing", 4, 1, 10},
            {"power", 5, 1, 10},
            {"projectile_protection", 4, 2, 5},
            {"protection", 4, 1, 10},
            {"punch", 2, 4, 2},
            {"quick_charge", 3, 2, 5},
            {"respiration", 3, 4, 2},
            {"riptide", 3, 4, 2},
            {"sharpness", 5, 1, 10},
            {"silk_touch", 1, 8, 1},
            {"smite", 5, 2, 5},
            {"soul_speed", 3, 8, 1},
            {"sweeping_edge", 3, 4, 2},
            {"swift_sneak", 3, 8, 1},
            {"thorns", 3, 8, 1},
            {"unbreaking", 3, 2, 5},
            {"vanishing_curse", 1, 8, 1},
            {"wind_burst", 3, 4, 2},
    };

    /** 1.21 之前的 Bukkit 常量名 → 现 key path（真实别名，用于 getByName 兼容）。 */
    private static final Map<String, String> LEGACY_NAMES = new HashMap<>();

    static {
        final Enchantment[] values = {
                AQUA_AFFINITY,
                BANE_OF_ARTHROPODS,
                BINDING_CURSE,
                BLAST_PROTECTION,
                BREACH,
                CHANNELING,
                DENSITY,
                DEPTH_STRIDER,
                EFFICIENCY,
                FEATHER_FALLING,
                FIRE_ASPECT,
                FIRE_PROTECTION,
                FLAME,
                FORTUNE,
                FROST_WALKER,
                IMPALING,
                INFINITY,
                KNOCKBACK,
                LOOTING,
                LOYALTY,
                LUCK_OF_THE_SEA,
                LUNGE,
                LURE,
                MENDING,
                MULTISHOT,
                PIERCING,
                POWER,
                PROJECTILE_PROTECTION,
                PROTECTION,
                PUNCH,
                QUICK_CHARGE,
                RESPIRATION,
                RIPTIDE,
                SHARPNESS,
                SILK_TOUCH,
                SMITE,
                SOUL_SPEED,
                SWEEPING_EDGE,
                SWIFT_SNEAK,
                THORNS,
                UNBREAKING,
                VANISHING_CURSE,
                WIND_BURST
        };
        BY_ID = values;
        final Map<String, Enchantment> map = new LinkedHashMap<>(values.length * 2);
        for (final Enchantment enchantment : values) {
            map.put(enchantment.keyPath, enchantment);
        }
        BY_KEY = map;
        LEGACY_NAMES.put("PROTECTION_ENVIRONMENTAL", "protection");
        LEGACY_NAMES.put("PROTECTION_FIRE", "fire_protection");
        LEGACY_NAMES.put("PROTECTION_FALL", "feather_falling");
        LEGACY_NAMES.put("PROTECTION_EXPLOSIONS", "blast_protection");
        LEGACY_NAMES.put("PROTECTION_PROJECTILE", "projectile_protection");
        LEGACY_NAMES.put("OXYGEN", "respiration");
        LEGACY_NAMES.put("WATER_WORKER", "aqua_affinity");
        LEGACY_NAMES.put("THORNS", "thorns");
        LEGACY_NAMES.put("DEPTH_STRIDER", "depth_strider");
        LEGACY_NAMES.put("FROST_WALKER", "frost_walker");
        LEGACY_NAMES.put("BINDING_CURSE", "binding_curse");
        LEGACY_NAMES.put("DAMAGE_ALL", "sharpness");
        LEGACY_NAMES.put("DAMAGE_UNDEAD", "smite");
        LEGACY_NAMES.put("DAMAGE_ARTHROPODS", "bane_of_arthropods");
        LEGACY_NAMES.put("KNOCKBACK", "knockback");
        LEGACY_NAMES.put("FIRE_ASPECT", "fire_aspect");
        LEGACY_NAMES.put("LOOT_BONUS_MOBS", "looting");
        LEGACY_NAMES.put("SWEEPING_EDGE", "sweeping_edge");
        LEGACY_NAMES.put("DIG_SPEED", "efficiency");
        LEGACY_NAMES.put("SILK_TOUCH", "silk_touch");
        LEGACY_NAMES.put("DURABILITY", "unbreaking");
        LEGACY_NAMES.put("LOOT_BONUS_BLOCKS", "fortune");
        LEGACY_NAMES.put("ARROW_DAMAGE", "power");
        LEGACY_NAMES.put("ARROW_KNOCKBACK", "punch");
        LEGACY_NAMES.put("ARROW_FIRE", "flame");
        LEGACY_NAMES.put("ARROW_INFINITE", "infinity");
        LEGACY_NAMES.put("LUCK", "luck_of_the_sea");
        LEGACY_NAMES.put("LURE", "lure");
        LEGACY_NAMES.put("LOYALTY", "loyalty");
        LEGACY_NAMES.put("IMPALING", "impaling");
        LEGACY_NAMES.put("RIPTIDE", "riptide");
        LEGACY_NAMES.put("CHANNELING", "channeling");
        LEGACY_NAMES.put("MULTISHOT", "multishot");
        LEGACY_NAMES.put("QUICK_CHARGE", "quick_charge");
        LEGACY_NAMES.put("PIERCING", "piercing");
        LEGACY_NAMES.put("MENDING", "mending");
        LEGACY_NAMES.put("VANISHING_CURSE", "vanishing_curse");
        LEGACY_NAMES.put("SOUL_SPEED", "soul_speed");
        LEGACY_NAMES.put("SWIFT_SNEAK", "swift_sneak");
    }

    /** 本实例的 key path。 */
    private final String keyPath;
    /** 本实例的线缆 id（0..42；= 动态注册表 entry 顺序下标）。 */
    private final int networkId;
    /** 最大等级（真实 datapack 数据）。 */
    private final int maxLevel;
    /** 铁砧消耗（真实 datapack 数据）。 */
    private final int anvilCost;
    /** 权重（真实 datapack 数据）。 */
    private final int weight;

    /** 子类构造器（真实 API 允许子类化，但运行时只使用内部 {@link Impl}）。 */
    protected Enchantment() {
        throw new UnsupportedOperationException(
                "not implemented: Enchantment 子类构造（本运行时是 43 条真实静态注册表，"
                        + "不支持插件自定义附魔；真实 Paper 也拒绝注册 datapack 之外的附魔）");
    }

    private Enchantment(final String keyPath, final int networkId, final int maxLevel,
            final int anvilCost, final int weight) {
        this.keyPath = keyPath;
        this.networkId = networkId;
        this.maxLevel = maxLevel;
        this.anvilCost = anvilCost;
        this.weight = weight;
    }

    /**
     * 本附魔的线缆 id（{@code minecraft:enchantments} 组件里写入的 VarInt 值）。
     *
     * @return 0..42（真实 1.21.11 动态注册表 entry 顺序）
     */
    public final int networkId() {
        return networkId;
    }

    @Override
    public final NamespacedKey getKey() {
        return NamespacedKey.minecraft(keyPath);
    }

    @Override
    public final net.kyori.adventure.key.Key key() {
        return getKey();
    }

    @Override
    public final String translationKey() {
        return "enchantment.minecraft." + keyPath;
    }

    /** {@code org.bukkit.Translatable#getTranslationKey()}（真实 API 方法）。 */
    public String getTranslationKey() {
        return translationKey();
    }

    /** 真实 API：附魔名（本运行时 = key path，如 {@code sharpness}）。 */
    public String getName() {
        return keyPath;
    }

    public int getMaxLevel() {
        return maxLevel;
    }

    public int getStartLevel() {
        return 1;  // 1.21.11 附魔数据无 min_level 字段，原版起始等级恒为 1
    }

    public int getAnvilCost() {
        return anvilCost;
    }

    public int getWeight() {
        return weight;
    }

    /** 诅咒判定（真实语义：binding_curse / vanishing_curse 两条）。 */
    public boolean isCursed() {
        return keyPath.equals("binding_curse") || keyPath.equals("vanishing_curse");
    }

    public Component displayName(final int level) {
        return Component.translatable(translationKey())
                .append(Component.text(" "))
                .append(Component.translatable("enchantment.level." + level));
    }

    public Component description() {
        return Component.translatable(translationKey());
    }

    // ------------------------------------------------------------- 诚实未实现

    public org.bukkit.enchantments.EnchantmentTarget getItemTarget() {
        throw nie("getItemTarget", "需要 supported_items 的 ItemType 集合判定（ItemType 注册表未实现）");
    }

    public boolean isTreasure() {
        throw nie("isTreasure", "需要 minecraft:treasure 附魔 tag 数据（datapack tag 未接入运行期）");
    }

    public boolean conflictsWith(final Enchantment other) {
        return !com.mcchajian.rt.inventory.EnchantmentRules.compatible(networkId, other.networkId());
    }

    public boolean canEnchantItem(final org.bukkit.inventory.ItemStack stack) {
        return com.mcchajian.rt.inventory.EnchantmentRules.supported(networkId, stack);
    }

    public boolean isTradeable() {
        throw nie("isTradeable", "需要 minecraft:tradeable 附魔 tag 数据（datapack tag 未接入运行期）");
    }

    public boolean isDiscoverable() {
        throw nie("isDiscoverable", "需要 minecraft:in_enchanting_table 附魔 tag 数据（datapack tag 未接入运行期）");
    }

    public int getMinModifiedCost(final int level) {
        throw nie("getMinModifiedCost", "需要附魔 min_cost 公式（datapack 字段未接入运行期）");
    }

    public int getMaxModifiedCost(final int level) {
        throw nie("getMaxModifiedCost", "需要附魔 max_cost 公式（datapack 字段未接入运行期）");
    }

    public io.papermc.paper.enchantments.EnchantmentRarity getRarity() {
        throw nie("getRarity", "需要 Paper 的附魔稀有度映射数据（datapack 无 rarity 字段）");
    }

    public float getDamageIncrease(final int level, final org.bukkit.entity.EntityCategory category) {
        throw nie("getDamageIncrease(level,EntityCategory)",
                "需要附魔 effects 的 attack_damage 判定（datapack effects 未接入运行期）");
    }

    public float getDamageIncrease(final int level, final org.bukkit.entity.EntityType entityType) {
        throw nie("getDamageIncrease(level,EntityType)",
                "需要附魔 effects 的 attack_damage 判定（datapack effects 未接入运行期）");
    }

    public java.util.Set<org.bukkit.inventory.EquipmentSlotGroup> getActiveSlotGroups() {
        throw nie("getActiveSlotGroups", "需要附魔 slots 标签解析（datapack 字段未接入运行期）");
    }

    public io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.inventory.ItemType> getSupportedItems() {
        throw nie("getSupportedItems", "需要 ItemType 注册表与 RegistryKeySet 实现");
    }

    public io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.inventory.ItemType> getPrimaryItems() {
        throw nie("getPrimaryItems", "需要 ItemType 注册表与 RegistryKeySet 实现");
    }

    public io.papermc.paper.registry.set.RegistryKeySet<Enchantment> getExclusiveWith() {
        throw nie("getExclusiveWith", "需要 exclusive_set 附魔数据与 RegistryKeySet 实现");
    }

    private static UnsupportedOperationException nie(final String method, final String missing) {
        return new UnsupportedOperationException(
                "not implemented: Enchantment." + method + "（缺 " + missing + "）");
    }

    // ------------------------------------------------------------- 静态注册表

    /** 真实 1.21.11 的 43 个附魔（顺序 = 线缆 id 顺序）。 */
    public static Enchantment[] values() {
        return BY_ID.clone();
    }

    /** by key（{@code NamespacedKey}；未知返回 {@code null}，与真实 API 一致）。 */
    public static Enchantment getByKey(final NamespacedKey key) {
        if (key == null || !NamespacedKey.MINECRAFT.equals(key.getNamespace())) {
            return null;
        }
        return BY_KEY.get(key.getKey());
    }

    /**
     * by name：接受 key path（{@code sharpness}，大小写不敏感）与 legacy 常量名
     * （{@code DAMAGE_ALL}）。真实 1.21.11 的 legacy 常量已删除，但插件仍常用
     * {@code getByName("DAMAGE_ALL")}，这里用真实别名表映射。
     */
    public static Enchantment getByName(final String name) {
        if (name == null) {
            return null;
        }
        final Enchantment direct = BY_KEY.get(name.toLowerCase(Locale.ROOT));
        if (direct != null) {
            return direct;
        }
        final String mapped = LEGACY_NAMES.get(name.toUpperCase(Locale.ROOT));
        return mapped == null ? null : BY_KEY.get(mapped);
    }

    /** 唯一实现类（真实静态注册表实例；插件拿到的都是这些对象）。 */
    private static final class Impl extends Enchantment {
        Impl(final String keyPath, final int networkId, final int maxLevel, final int anvilCost,
                final int weight) {
            super(keyPath, networkId, maxLevel, anvilCost, weight);
        }
    }
}
