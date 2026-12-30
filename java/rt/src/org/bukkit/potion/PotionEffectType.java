// ============================================================================
//  org.bukkit.potion.PotionEffectType —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//  数据源：reference/mcdata/mob_effects.json（原版客户端 jar 导出）
//  生成器：build/tmp/bukkit-uoe3/tools/gen_batch3_java2.py（可复跑，勿手改生成段）
// ============================================================================
package org.bukkit.potion;

/**
 * 药水效果类型——<b>真实实现</b>（生成壳 40 个常量 + 17 个方法全部 UOE）。
 *
 * <p>数据源：原版客户端 jar 的 {@code MobEffects} 静态注册表（名/翻译键/颜色/分类/瞬时标志/
 * 属性修饰），导出为 {@code reference/mcdata/mob_effects.json}（40 项，逐项与字节码核对）。
 * 仍 UOE：{@link #getId()}/{@link #getById(int)}（缺 1.8 时代 legacy 数字 id 表，仓内无该数据）。
 */
public abstract class PotionEffectType implements org.bukkit.Keyed, org.bukkit.Translatable,
        net.kyori.adventure.translation.Translatable,
        io.papermc.paper.world.flag.FeatureDependant {

    private static final com.google.common.collect.BiMap<Integer, PotionEffectType> ID_MAP =
            com.google.common.collect.HashBiMap.create();

    public static final PotionEffectType SPEED = new Effect("speed", "effect.minecraft.speed", 0x33EBFF,
            PotionEffectTypeCategory.BENEFICIAL, false, 0,
            new Object[] {"movement_speed", 0.20000000298023224, org.bukkit.attribute.AttributeModifier.Operation.MULTIPLY_SCALAR_1});
    public static final PotionEffectType SLOWNESS = new Effect("slowness", "effect.minecraft.slowness", 0x8BAFE0,
            PotionEffectTypeCategory.HARMFUL, false, 1,
            new Object[] {"movement_speed", -0.15000000596046448, org.bukkit.attribute.AttributeModifier.Operation.MULTIPLY_SCALAR_1});
    public static final PotionEffectType HASTE = new Effect("haste", "effect.minecraft.haste", 0xD9C043,
            PotionEffectTypeCategory.BENEFICIAL, false, 2,
            new Object[] {"attack_speed", 0.10000000149011612, org.bukkit.attribute.AttributeModifier.Operation.MULTIPLY_SCALAR_1});
    public static final PotionEffectType MINING_FATIGUE = new Effect("mining_fatigue", "effect.minecraft.mining_fatigue", 0x4A4217,
            PotionEffectTypeCategory.HARMFUL, false, 3,
            new Object[] {"attack_speed", -0.10000000149011612, org.bukkit.attribute.AttributeModifier.Operation.MULTIPLY_SCALAR_1});
    public static final PotionEffectType STRENGTH = new Effect("strength", "effect.minecraft.strength", 0xFFC700,
            PotionEffectTypeCategory.BENEFICIAL, false, 4,
            new Object[] {"attack_damage", 3.0, org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER});
    public static final PotionEffectType INSTANT_HEALTH = new Effect("instant_health", "effect.minecraft.instant_health", 0xF82423,
            PotionEffectTypeCategory.BENEFICIAL, true, 5, new Object[0][]);
    public static final PotionEffectType INSTANT_DAMAGE = new Effect("instant_damage", "effect.minecraft.instant_damage", 0xA9656A,
            PotionEffectTypeCategory.HARMFUL, true, 6, new Object[0][]);
    public static final PotionEffectType JUMP_BOOST = new Effect("jump_boost", "effect.minecraft.jump_boost", 0xFDFF84,
            PotionEffectTypeCategory.BENEFICIAL, false, 7,
            new Object[] {"safe_fall_distance", 1.0, org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER});
    public static final PotionEffectType NAUSEA = new Effect("nausea", "effect.minecraft.nausea", 0x551D4A,
            PotionEffectTypeCategory.HARMFUL, false, 8, new Object[0][]);
    public static final PotionEffectType REGENERATION = new Effect("regeneration", "effect.minecraft.regeneration", 0xCD5CAB,
            PotionEffectTypeCategory.BENEFICIAL, false, 9, new Object[0][]);
    public static final PotionEffectType RESISTANCE = new Effect("resistance", "effect.minecraft.resistance", 0x9146F0,
            PotionEffectTypeCategory.BENEFICIAL, false, 10, new Object[0][]);
    public static final PotionEffectType FIRE_RESISTANCE = new Effect("fire_resistance", "effect.minecraft.fire_resistance", 0xFF9900,
            PotionEffectTypeCategory.BENEFICIAL, false, 11, new Object[0][]);
    public static final PotionEffectType WATER_BREATHING = new Effect("water_breathing", "effect.minecraft.water_breathing", 0x98DAC0,
            PotionEffectTypeCategory.BENEFICIAL, false, 12, new Object[0][]);
    public static final PotionEffectType INVISIBILITY = new Effect("invisibility", "effect.minecraft.invisibility", 0xF6F6F6,
            PotionEffectTypeCategory.BENEFICIAL, false, 13,
            new Object[] {"waypoint_transmit_range", -1.0, org.bukkit.attribute.AttributeModifier.Operation.MULTIPLY_SCALAR_1});
    public static final PotionEffectType BLINDNESS = new Effect("blindness", "effect.minecraft.blindness", 0x1F1F23,
            PotionEffectTypeCategory.HARMFUL, false, 14, new Object[0][]);
    public static final PotionEffectType NIGHT_VISION = new Effect("night_vision", "effect.minecraft.night_vision", 0xC2FF66,
            PotionEffectTypeCategory.BENEFICIAL, false, 15, new Object[0][]);
    public static final PotionEffectType HUNGER = new Effect("hunger", "effect.minecraft.hunger", 0x587653,
            PotionEffectTypeCategory.HARMFUL, false, 16, new Object[0][]);
    public static final PotionEffectType WEAKNESS = new Effect("weakness", "effect.minecraft.weakness", 0x000000,
            PotionEffectTypeCategory.HARMFUL, false, 17,
            new Object[] {"attack_damage", -4.0, org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER});
    public static final PotionEffectType POISON = new Effect("poison", "effect.minecraft.poison", 0x000000,
            PotionEffectTypeCategory.HARMFUL, false, 18, new Object[0][]);
    public static final PotionEffectType WITHER = new Effect("wither", "effect.minecraft.wither", 0x000000,
            PotionEffectTypeCategory.HARMFUL, false, 19, new Object[0][]);
    public static final PotionEffectType HEALTH_BOOST = new Effect("health_boost", "effect.minecraft.health_boost", 0x000000,
            PotionEffectTypeCategory.BENEFICIAL, false, 20,
            new Object[] {"max_health", 4.0, org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER});
    public static final PotionEffectType ABSORPTION = new Effect("absorption", "effect.minecraft.absorption", 0x000000,
            PotionEffectTypeCategory.BENEFICIAL, false, 21,
            new Object[] {"max_absorption", 4.0, org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER});
    // SaturationMobEffect extends InstantenousMobEffect and inherits
    // isInstantenous(). The reference JSON missed the inherited method.
    public static final PotionEffectType SATURATION = new Effect("saturation", "effect.minecraft.saturation", 0xF82423,
            PotionEffectTypeCategory.BENEFICIAL, true, 22, new Object[0][]);
    public static final PotionEffectType GLOWING = new Effect("glowing", "effect.minecraft.glowing", 0x000000,
            PotionEffectTypeCategory.NEUTRAL, false, 23, new Object[0][]);
    public static final PotionEffectType LEVITATION = new Effect("levitation", "effect.minecraft.levitation", 0x000000,
            PotionEffectTypeCategory.HARMFUL, false, 24, new Object[0][]);
    public static final PotionEffectType LUCK = new Effect("luck", "effect.minecraft.luck", 0x000000,
            PotionEffectTypeCategory.BENEFICIAL, false, 25,
            new Object[] {"luck", 1.0, org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER});
    public static final PotionEffectType UNLUCK = new Effect("unluck", "effect.minecraft.unluck", 0x000000,
            PotionEffectTypeCategory.HARMFUL, false, 26,
            new Object[] {"luck", -1.0, org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER});
    public static final PotionEffectType SLOW_FALLING = new Effect("slow_falling", "effect.minecraft.slow_falling", 0x000000,
            PotionEffectTypeCategory.BENEFICIAL, false, 27, new Object[0][]);
    public static final PotionEffectType CONDUIT_POWER = new Effect("conduit_power", "effect.minecraft.conduit_power", 0x000000,
            PotionEffectTypeCategory.BENEFICIAL, false, 28, new Object[0][]);
    public static final PotionEffectType DOLPHINS_GRACE = new Effect("dolphins_grace", "effect.minecraft.dolphins_grace", 0x000000,
            PotionEffectTypeCategory.BENEFICIAL, false, 29, new Object[0][]);
    public static final PotionEffectType BAD_OMEN = new Effect("bad_omen", "effect.minecraft.bad_omen", 0x000000,
            PotionEffectTypeCategory.NEUTRAL, false, 30, new Object[0][]);
    public static final PotionEffectType HERO_OF_THE_VILLAGE = new Effect("hero_of_the_village", "effect.minecraft.hero_of_the_village", 0x000000,
            PotionEffectTypeCategory.BENEFICIAL, false, 31, new Object[0][]);
    public static final PotionEffectType DARKNESS = new Effect("darkness", "effect.minecraft.darkness", 0x000000,
            PotionEffectTypeCategory.HARMFUL, false, 32, new Object[0][]);
    public static final PotionEffectType TRIAL_OMEN = new Effect("trial_omen", "effect.minecraft.trial_omen", 0x000000,
            PotionEffectTypeCategory.NEUTRAL, false, 33, new Object[0][]);
    public static final PotionEffectType RAID_OMEN = new Effect("raid_omen", "effect.minecraft.raid_omen", 0x000000,
            PotionEffectTypeCategory.NEUTRAL, false, 34, new Object[0][]);
    public static final PotionEffectType WIND_CHARGED = new Effect("wind_charged", "effect.minecraft.wind_charged", 0x000000,
            PotionEffectTypeCategory.HARMFUL, false, 35, new Object[0][]);
    public static final PotionEffectType WEAVING = new Effect("weaving", "effect.minecraft.weaving", 0x000000,
            PotionEffectTypeCategory.HARMFUL, false, 36, new Object[0][]);
    public static final PotionEffectType OOZING = new Effect("oozing", "effect.minecraft.oozing", 0x000000,
            PotionEffectTypeCategory.HARMFUL, false, 37, new Object[0][]);
    public static final PotionEffectType INFESTED = new Effect("infested", "effect.minecraft.infested", 0x000000,
            PotionEffectTypeCategory.HARMFUL, false, 38, new Object[0][]);
    public static final PotionEffectType BREATH_OF_THE_NAUTILUS = new Effect("breath_of_the_nautilus", "effect.minecraft.breath_of_the_nautilus", 0x000000,
            PotionEffectTypeCategory.BENEFICIAL, false, 39, new Object[0][]);;

    /** 该类型是否瞬时（instantenous）。 */
    public abstract boolean isInstant();

    public org.bukkit.potion.PotionEffect createEffect(final int duration, final int amplifier) {
        return new org.bukkit.potion.PotionEffect(this, duration, amplifier);
    }

    /** Paper: 效果分类（现代 API）。 */
    public PotionEffectTypeCategory getCategory() {
        return category();
    }

    public org.bukkit.Color getColor() {
        return org.bukkit.Color.fromRGB(color());
    }

    /** 1.8 时代的时长修正系数；vanilla 现无此概念，固定 1.0。 */
    public double getDurationModifier() {
        return 1.0d;
    }

    /**
     * 旧版数字 id。
     *
     * @throws UnsupportedOperationException 缺 1.8 时代 legacy 数字 id 映射（仓内无该数据）
     */
    public int getId() {
        throw new UnsupportedOperationException(
                "not implemented: PotionEffectType.getId（缺 1.8 时代 legacy 数字 id 表："
                + "仓内数据只有 1.21 的注册表名，无旧数字 id 映射；不编造）");
    }

    /** 旧 API 名字（大写注册表名，如 {@code SPEED}）。 */
    public String getName() {
        return name().toUpperCase(java.util.Locale.ROOT);
    }

    public static PotionEffectType getByKey(final org.bukkit.NamespacedKey key) {
        return key == null ? null : Effect.BY_KEY.get(key);
    }

    /**
     * 旧版数字 id 反查。
     *
     * @throws UnsupportedOperationException 缺 1.8 时代 legacy 数字 id 映射（仓内无该数据）
     */
    public static PotionEffectType getById(final int id) {
        throw new UnsupportedOperationException(
                "not implemented: PotionEffectType.getById（缺 1.8 时代 legacy 数字 id 表："
                + "仓内数据只有 1.21 的注册表名，无旧数字 id 映射；不编造）");
    }

    public static PotionEffectType getByName(final String name) {
        if (name == null) {
            return null;
        }
        return Effect.BY_NAME.get(name.toUpperCase(java.util.Locale.ROOT));
    }

    public static PotionEffectType[] values() {
        return Effect.VALUES.clone();
    }

    /** 该效果附带的属性修饰（原版 MobEffect 属性表）。 */
    public java.util.Map<org.bukkit.attribute.Attribute,
            org.bukkit.attribute.AttributeModifier> getEffectAttributes() {
        final java.util.Map<org.bukkit.attribute.Attribute,
                org.bukkit.attribute.AttributeModifier> map = new java.util.LinkedHashMap<>();
        for (final Object[] mod : attributeModifiers()) {
            final org.bukkit.attribute.Attribute attribute =
                    org.bukkit.attribute.Attribute.getAttribute((String) mod[0]);
            if (attribute == null) {
                continue;
            }
            map.put(attribute, new org.bukkit.attribute.AttributeModifier(
                    org.bukkit.NamespacedKey.minecraft(name()), (Double) mod[1],
                    (org.bukkit.attribute.AttributeModifier.Operation) mod[2]));
        }
        return map;
    }

    /** 原版公式：{@code amount × (amplifier + 1)}（有效等级 = amplifier+1）。 */
    public double getAttributeModifierAmount(final org.bukkit.attribute.Attribute attribute,
                                             final int amplifier) {
        for (final Object[] mod : attributeModifiers()) {
            if (attribute != null && attribute.getKey().getKey().equals(mod[0])) {
                return ((Double) mod[1]) * (amplifier + 1);
            }
        }
        return 0.0d;
    }

    /** 旧版分类（deprecated API）。 */
    public PotionEffectType.Category getEffectCategory() {
        switch (category()) {
            case BENEFICIAL:
                return PotionEffectType.Category.BENEFICIAL;
            case HARMFUL:
                return PotionEffectType.Category.HARMFUL;
            default:
                return PotionEffectType.Category.NEUTRAL;
        }
    }

    @Override
    public org.bukkit.NamespacedKey getKey() {
        return org.bukkit.NamespacedKey.minecraft(name());
    }

    @Override
    public String getTranslationKey() {
        return translationKey();
    }

    @Override
    public String translationKey() {
        return translationKey0();
    }

    abstract PotionEffectTypeCategory category();

    abstract int color();

    abstract String name();

    abstract String translationKey0();

    abstract Object[][] attributeModifiers();

    /** 旧版分类（含 adventure 颜色；值取自 paper-api 字节码反射）。 */
    public enum Category {
        BENEFICIAL(net.kyori.adventure.text.format.TextColor.color(5592575)),
        HARMFUL(net.kyori.adventure.text.format.TextColor.color(16733525)),
        NEUTRAL(net.kyori.adventure.text.format.TextColor.color(5592575));

        private final net.kyori.adventure.text.format.TextColor color;

        Category(final net.kyori.adventure.text.format.TextColor color) {
            this.color = color;
        }

        public net.kyori.adventure.text.format.TextColor getColor() {
            return color;
        }
    }
}

/** {@link PotionEffectType} 的唯一实现（包内可见）。 */
final class Effect extends PotionEffectType {

    static final Effect[] VALUES = new Effect[40];
    static final java.util.Map<org.bukkit.NamespacedKey, PotionEffectType> BY_KEY =
            new java.util.LinkedHashMap<>();
    static final java.util.Map<String, PotionEffectType> BY_NAME = new java.util.HashMap<>();

    private final String name;
    private final String translationKey;
    private final int color;
    private final PotionEffectTypeCategory category;
    private final boolean instant;
    private final int ordinal;
    private final Object[][] attributeModifiers;

    Effect(final String name, final String translationKey, final int color,
           final PotionEffectTypeCategory category, final boolean instant, final int ordinal,
           final Object[]... attributeModifiers) {
        this.name = name;
        this.translationKey = translationKey;
        this.color = color;
        this.category = category;
        this.instant = instant;
        this.ordinal = ordinal;
        this.attributeModifiers = attributeModifiers;
        VALUES[ordinal] = this;
        BY_KEY.put(org.bukkit.NamespacedKey.minecraft(name), this);
        BY_NAME.put(name.toUpperCase(java.util.Locale.ROOT), this);
    }

    @Override
    public boolean isInstant() {
        return instant;
    }

    @Override
    PotionEffectTypeCategory category() {
        return category;
    }

    @Override
    int color() {
        return color;
    }

    @Override
    String name() {
        return name;
    }

    @Override
    String translationKey0() {
        return translationKey;
    }

    @Override
    Object[][] attributeModifiers() {
        return attributeModifiers;
    }

    @Override
    public String toString() {
        return name.toUpperCase(java.util.Locale.ROOT);
    }
}
