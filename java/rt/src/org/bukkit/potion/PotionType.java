// ============================================================================
//  org.bukkit.potion.PotionType —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//  数据源：reference/mcdata/potions.json（原版客户端 jar 导出）
//  生成器：build/tmp/bukkit-uoe3/tools/gen_batch3_java2.py（可复跑，勿手改生成段）
// ============================================================================
package org.bukkit.potion;

/**
 * 药水类型——<b>真实实现</b>（生成壳 46 个常量 + 7 个方法 + 1 个嵌套接口全部 UOE）。
 *
 * <p>数据源：原版客户端 jar 的 {@code Potions} 静态注册表（每种药水的效果实例
 * = 效果类型 + 时长 + 等级），导出为 {@code reference/mcdata/potions.json}（46 项）。
 * {@code isUpgradeable/isExtendable/getMaxLevel} 通过查找以当前注册键为基础的
 * {@code strong_}/{@code long_} 变种判断。药效本身的放大等级不代表可以继续升级。
 */
public enum PotionType implements org.bukkit.Keyed,
        io.papermc.paper.world.flag.FeatureDependant {

    AWKWARD("minecraft:awkward", new Object[0][], 0, false, false, 0),
    FIRE_RESISTANCE("minecraft:fire_resistance", new Object[][] {new Object[] {"fire_resistance", 3600, 0}}, 1, false, true, 1),
    HARMING("minecraft:harming", new Object[][] {new Object[] {"instant_damage", 1, 0}}, 2, true, false, 1),
    HEALING("minecraft:healing", new Object[][] {new Object[] {"instant_health", 1, 0}}, 2, true, false, 1),
    INFESTED("minecraft:infested", new Object[][] {new Object[] {"infested", 3600, 0}}, 1, false, false, 1),
    INVISIBILITY("minecraft:invisibility", new Object[][] {new Object[] {"invisibility", 3600, 0}}, 1, false, true, 1),
    LEAPING("minecraft:leaping", new Object[][] {new Object[] {"jump_boost", 3600, 0}}, 2, true, true, 1),
    LONG_FIRE_RESISTANCE("minecraft:long_fire_resistance", new Object[][] {new Object[] {"fire_resistance", 9600, 0}}, 1, false, true, 1),
    LONG_INVISIBILITY("minecraft:long_invisibility", new Object[][] {new Object[] {"invisibility", 9600, 0}}, 1, false, true, 1),
    LONG_LEAPING("minecraft:long_leaping", new Object[][] {new Object[] {"jump_boost", 9600, 0}}, 2, true, true, 1),
    LONG_NIGHT_VISION("minecraft:long_night_vision", new Object[][] {new Object[] {"night_vision", 9600, 0}}, 1, false, true, 1),
    LONG_POISON("minecraft:long_poison", new Object[][] {new Object[] {"poison", 1800, 0}}, 2, true, true, 1),
    LONG_REGENERATION("minecraft:long_regeneration", new Object[][] {new Object[] {"regeneration", 1800, 0}}, 2, true, true, 1),
    LONG_SLOW_FALLING("minecraft:long_slow_falling", new Object[][] {new Object[] {"slow_falling", 4800, 0}}, 1, false, true, 1),
    LONG_SLOWNESS("minecraft:long_slowness", new Object[][] {new Object[] {"slowness", 4800, 0}}, 4, true, true, 1),
    LONG_STRENGTH("minecraft:long_strength", new Object[][] {new Object[] {"strength", 9600, 0}}, 1, false, true, 1),
    LONG_SWIFTNESS("minecraft:long_swiftness", new Object[][] {new Object[] {"speed", 9600, 0}}, 2, true, true, 1),
    LONG_TURTLE_MASTER("minecraft:long_turtle_master", new Object[][] {new Object[] {"slowness", 800, 3}, new Object[] {"resistance", 800, 2}}, 6, true, true, 1),
    LONG_WATER_BREATHING("minecraft:long_water_breathing", new Object[][] {new Object[] {"water_breathing", 9600, 0}}, 1, false, true, 1),
    LONG_WEAKNESS("minecraft:long_weakness", new Object[][] {new Object[] {"weakness", 4800, 0}}, 1, false, true, 1),
    LUCK("minecraft:luck", new Object[][] {new Object[] {"luck", 6000, 0}}, 1, false, false, 1),
    MUNDANE("minecraft:mundane", new Object[0][], 0, false, false, 0),
    NIGHT_VISION("minecraft:night_vision", new Object[][] {new Object[] {"night_vision", 3600, 0}}, 1, false, true, 1),
    OOZING("minecraft:oozing", new Object[][] {new Object[] {"oozing", 3600, 0}}, 1, false, false, 1),
    POISON("minecraft:poison", new Object[][] {new Object[] {"poison", 900, 0}}, 2, true, true, 1),
    REGENERATION("minecraft:regeneration", new Object[][] {new Object[] {"regeneration", 900, 0}}, 2, true, true, 1),
    SLOW_FALLING("minecraft:slow_falling", new Object[][] {new Object[] {"slow_falling", 1800, 0}}, 1, false, false, 1),
    SLOWNESS("minecraft:slowness", new Object[][] {new Object[] {"slowness", 1800, 0}}, 4, true, true, 1),
    STRENGTH("minecraft:strength", new Object[][] {new Object[] {"strength", 3600, 0}}, 1, false, false, 1),
    STRONG_HARMING("minecraft:strong_harming", new Object[][] {new Object[] {"instant_damage", 1, 1}}, 2, true, false, 1),
    STRONG_HEALING("minecraft:strong_healing", new Object[][] {new Object[] {"instant_health", 1, 1}}, 2, true, false, 1),
    STRONG_LEAPING("minecraft:strong_leaping", new Object[][] {new Object[] {"jump_boost", 1800, 1}}, 2, true, true, 1),
    STRONG_POISON("minecraft:strong_poison", new Object[][] {new Object[] {"poison", 432, 1}}, 2, true, true, 1),
    STRONG_REGENERATION("minecraft:strong_regeneration", new Object[][] {new Object[] {"regeneration", 450, 1}}, 2, true, true, 1),
    STRONG_SLOWNESS("minecraft:strong_slowness", new Object[][] {new Object[] {"slowness", 400, 3}}, 4, true, true, 1),
    STRONG_STRENGTH("minecraft:strong_strength", new Object[][] {new Object[] {"strength", 1800, 1}}, 2, true, false, 1),
    STRONG_SWIFTNESS("minecraft:strong_swiftness", new Object[][] {new Object[] {"speed", 1800, 1}}, 2, true, true, 1),
    STRONG_TURTLE_MASTER("minecraft:strong_turtle_master", new Object[][] {new Object[] {"slowness", 400, 5}, new Object[] {"resistance", 400, 3}}, 6, true, true, 1),
    SWIFTNESS("minecraft:swiftness", new Object[][] {new Object[] {"speed", 3600, 0}}, 2, true, true, 1),
    THICK("minecraft:thick", new Object[0][], 0, false, false, 0),
    TURTLE_MASTER("minecraft:turtle_master", new Object[][] {new Object[] {"slowness", 400, 3}, new Object[] {"resistance", 400, 2}}, 6, true, true, 1),
    WATER("minecraft:water", new Object[0][], 0, false, false, 0),
    WATER_BREATHING("minecraft:water_breathing", new Object[][] {new Object[] {"water_breathing", 3600, 0}}, 1, false, true, 1),
    WEAKNESS("minecraft:weakness", new Object[][] {new Object[] {"weakness", 1800, 0}}, 1, false, false, 1),
    WEAVING("minecraft:weaving", new Object[][] {new Object[] {"weaving", 3600, 0}}, 1, false, false, 1),
    WIND_CHARGED("minecraft:wind_charged", new Object[][] {new Object[] {"wind_charged", 3600, 0}}, 1, false, false, 1);

    private final String keyString;
    private final Object[][] effectData;
    private volatile java.util.List<PotionEffect> effects;

    // Keep the generated registry rows intact. Their historical group flags
    // are not Paper's key-based variant tests (notably strength and weakness).
    PotionType(final String keyString, final Object[][] effectData, final int ignoredLevel,
               final boolean ignoredUpgrade, final boolean ignoredExtend, final int ignoredFirst) {
        this.keyString = keyString;
        this.effectData = effectData;
    }

    private static final class Variants {
        static final java.util.Set<PotionType> STRONG = bases("STRONG_");
        static final java.util.Set<PotionType> LONG = bases("LONG_");

        static java.util.Set<PotionType> bases(String prefix) {
            var types = java.util.EnumSet.noneOf(PotionType.class);
            for (var type : values()) {
                if (type.name().startsWith(prefix)) types.add(valueOf(type.name().substring(prefix.length())));
            }
            return types;
        }
    }

    /** 主效果类型（无效果药水返回 {@code null}）。 */
    public PotionEffectType getEffectType() {
        final java.util.List<PotionEffect> effects = getPotionEffects();
        return effects.isEmpty() ? null : effects.get(0).getType();
    }

    public java.util.List<PotionEffect> getPotionEffects() {
        var existing = effects;
        if (existing != null) return existing;
        final java.util.List<PotionEffect> list = new java.util.ArrayList<>(effectData.length);
        for (final Object[] e : effectData) {
            final PotionEffectType type = PotionEffectType.getByKey(
                    org.bukkit.NamespacedKey.fromString("minecraft:" + e[0]));
            if (type == null) {
                continue;
            }
            list.add(new PotionEffect(type, (Integer) e[1], (Integer) e[2], false, true, true));
        }
        return effects = java.util.List.copyOf(list);
    }

    public boolean isInstant() {
        final PotionEffectType type = getEffectType();
        return type != null && type.isInstant();
    }

    public boolean isUpgradeable() {
        return Variants.STRONG.contains(this);
    }

    public boolean isExtendable() {
        return Variants.LONG.contains(this);
    }

    public int getMaxLevel() {
        return isUpgradeable() ? 2 : 1;
    }

    public static PotionType getByEffect(final PotionEffectType effectType) {
        if (effectType == null) {
            return null;
        }
        for (final PotionType type : values()) {
            if (type.name().startsWith("LONG_") || type.name().startsWith("STRONG_")) {
                continue;
            }
            for (final PotionEffect effect : type.getPotionEffects()) {
                if (effect.getType().equals(effectType)) {
                    return type;
                }
            }
        }
        return null;
    }

    @Override
    public org.bukkit.NamespacedKey getKey() {
        return org.bukkit.NamespacedKey.fromString(keyString);
    }

    /** 上游内部数据接口（生成壳同签名；本实现直接内联数据，不单独实例化）。 */
    public interface InternalPotionData {
        PotionEffectType getEffectType();

        java.util.List<PotionEffect> getPotionEffects();

        boolean isInstant();

        boolean isUpgradeable();

        boolean isExtendable();

        int getMaxLevel();
    }
}
