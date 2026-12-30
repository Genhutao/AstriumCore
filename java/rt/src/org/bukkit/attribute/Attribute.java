// ============================================================================
//  org.bukkit.attribute.Attribute —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//  数据源：reference/mcdata/attributes.json（原版客户端 jar 导出）
//  生成器：build/tmp/bukkit-uoe3/tools/gen_batch3_java.py（可复跑，勿手改生成段）
// ============================================================================
package org.bukkit.attribute;

/**
 * 属性——<b>真实实现</b>（生成壳 35 个常量 + 5 个方法全部 UOE）。
 *
 * <p>属性键与顺序来自 1.21.11 注册表。属性倾向按同版本服务端的实体属性定义加载。
 */
public interface Attribute extends org.bukkit.util.OldEnum<Attribute>, org.bukkit.Keyed,
        org.bukkit.Translatable, net.kyori.adventure.translation.Translatable {

    Attribute MAX_HEALTH = new Impl("max_health", "attribute.name.max_health", 0);
    Attribute FOLLOW_RANGE = new Impl("follow_range", "attribute.name.follow_range", 1);
    Attribute KNOCKBACK_RESISTANCE = new Impl("knockback_resistance", "attribute.name.knockback_resistance", 2);
    Attribute MOVEMENT_SPEED = new Impl("movement_speed", "attribute.name.movement_speed", 3);
    Attribute FLYING_SPEED = new Impl("flying_speed", "attribute.name.flying_speed", 4);
    Attribute ATTACK_DAMAGE = new Impl("attack_damage", "attribute.name.attack_damage", 5);
    Attribute ATTACK_KNOCKBACK = new Impl("attack_knockback", "attribute.name.attack_knockback", 6);
    Attribute ATTACK_SPEED = new Impl("attack_speed", "attribute.name.attack_speed", 7);
    Attribute ARMOR = new Impl("armor", "attribute.name.armor", 8);
    Attribute ARMOR_TOUGHNESS = new Impl("armor_toughness", "attribute.name.armor_toughness", 9);
    Attribute FALL_DAMAGE_MULTIPLIER = new Impl("fall_damage_multiplier", "attribute.name.fall_damage_multiplier", 10);
    Attribute LUCK = new Impl("luck", "attribute.name.luck", 11);
    Attribute MAX_ABSORPTION = new Impl("max_absorption", "attribute.name.max_absorption", 12);
    Attribute SAFE_FALL_DISTANCE = new Impl("safe_fall_distance", "attribute.name.safe_fall_distance", 13);
    Attribute SCALE = new Impl("scale", "attribute.name.scale", 14);
    Attribute STEP_HEIGHT = new Impl("step_height", "attribute.name.step_height", 15);
    Attribute GRAVITY = new Impl("gravity", "attribute.name.gravity", 16);
    Attribute JUMP_STRENGTH = new Impl("jump_strength", "attribute.name.jump_strength", 17);
    Attribute BURNING_TIME = new Impl("burning_time", "attribute.name.burning_time", 18);
    Attribute CAMERA_DISTANCE = new Impl("camera_distance", "attribute.name.camera_distance", 19);
    Attribute EXPLOSION_KNOCKBACK_RESISTANCE = new Impl("explosion_knockback_resistance", "attribute.name.explosion_knockback_resistance", 20);
    Attribute MOVEMENT_EFFICIENCY = new Impl("movement_efficiency", "attribute.name.movement_efficiency", 21);
    Attribute OXYGEN_BONUS = new Impl("oxygen_bonus", "attribute.name.oxygen_bonus", 22);
    Attribute WATER_MOVEMENT_EFFICIENCY = new Impl("water_movement_efficiency", "attribute.name.water_movement_efficiency", 23);
    Attribute TEMPT_RANGE = new Impl("tempt_range", "attribute.name.tempt_range", 24);
    Attribute BLOCK_INTERACTION_RANGE = new Impl("block_interaction_range", "attribute.name.block_interaction_range", 25);
    Attribute ENTITY_INTERACTION_RANGE = new Impl("entity_interaction_range", "attribute.name.entity_interaction_range", 26);
    Attribute BLOCK_BREAK_SPEED = new Impl("block_break_speed", "attribute.name.block_break_speed", 27);
    Attribute MINING_EFFICIENCY = new Impl("mining_efficiency", "attribute.name.mining_efficiency", 28);
    Attribute SNEAKING_SPEED = new Impl("sneaking_speed", "attribute.name.sneaking_speed", 29);
    Attribute SUBMERGED_MINING_SPEED = new Impl("submerged_mining_speed", "attribute.name.submerged_mining_speed", 30);
    Attribute SWEEPING_DAMAGE_RATIO = new Impl("sweeping_damage_ratio", "attribute.name.sweeping_damage_ratio", 31);
    Attribute SPAWN_REINFORCEMENTS = new Impl("spawn_reinforcements", "attribute.name.spawn_reinforcements", 32);
    Attribute WAYPOINT_TRANSMIT_RANGE = new Impl("waypoint_transmit_range", "attribute.name.waypoint_transmit_range", 33);
    Attribute WAYPOINT_RECEIVE_RANGE = new Impl("waypoint_receive_range", "attribute.name.waypoint_receive_range", 34);

    /** 属性的"正负性"（原版 Attribute.Sentiment）。 */
    enum Sentiment {
        POSITIVE, NEUTRAL, NEGATIVE;
    }

    Sentiment getSentiment();

    default org.bukkit.NamespacedKey getKey() {
        return org.bukkit.NamespacedKey.minecraft(name().toLowerCase(java.util.Locale.ROOT));
    }

    default String getTranslationKey() {
        return translationKey();
    }

    default String translationKey() {
        return "attribute.name." + getKey().getKey();
    }

    static Attribute getAttribute(final String name) {
        if (name == null) return null;
        String normalized = name.toLowerCase(java.util.Locale.ROOT);
        if (normalized.startsWith("minecraft:")) normalized = normalized.substring(10);
        return Impl.BY_NAME.get(normalized);
    }

    static Attribute valueOf(final String name) {
        final Attribute result = getAttribute(name);
        if (result == null) {
            throw new IllegalArgumentException("No attribute with the name " + name);
        }
        return result;
    }

    static Attribute[] values() {
        return Impl.VALUES.clone();
    }
}

/** {@link Attribute} 的唯一实现（包内可见）。 */
final class Impl implements Attribute {

    static final Impl[] VALUES = new Impl[35];
    static final java.util.Map<String, Attribute> BY_NAME = new java.util.HashMap<>();

    private final String name;
    private final String translationKey;
    private final String enumName;
    private final int ordinal;
    private final Attribute.Sentiment sentiment;
    private final org.bukkit.NamespacedKey key;

    Impl(final String name, final String translationKey, final int ordinal) {
        this.name = name;
        this.enumName = name.toUpperCase(java.util.Locale.ROOT);
        this.translationKey = translationKey;
        this.ordinal = ordinal;
        this.sentiment = Sentiment.valueOf(com.mcchajian.rt.entity.EntityDefaults.definition(name).sentiment());
        this.key = org.bukkit.NamespacedKey.minecraft(name);
        VALUES[ordinal] = this;
        BY_NAME.put(name, this);
    }

    @Override
    public org.bukkit.NamespacedKey getKey() { return key; }

    @Override
    public String name() {
        return enumName;
    }

    @Override
    public int ordinal() {
        return ordinal;
    }

    @Override
    public Attribute.Sentiment getSentiment() {
        return sentiment;
    }

    @Override
    public int compareTo(final Attribute other) {
        return Integer.compare(ordinal, other.ordinal());
    }

    @Override
    public String translationKey() {
        return translationKey;
    }

    @Override
    public String toString() {
        return name;
    }
}
