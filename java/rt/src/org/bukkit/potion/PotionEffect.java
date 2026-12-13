// ============================================================================
//  org.bukkit.potion.PotionEffect —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（7 构造器 + 24 方法）；实现逐方法对照 paper-api
//  字节码；数据源 = PotionEffectType（手写真实实现，从原版客户端 jar 导出）。
// ============================================================================
package org.bukkit.potion;

import java.util.Map;

import com.google.common.collect.ImmutableMap;
import org.bukkit.Color;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.LivingEntity;

/**
 * 药水效果（类型 + 时长 + 等级 + 可见性标志）——<b>真实实现</b>（生成壳 25 个方法全部 UOE）。
 *
 * <p>不可变值对象：所有 {@code withXxx} 返回新实例；{@link #serialize()} 输出 Bukkit
 * 配置格式（effect/duration/amplifier/ambient/has-particles/has-icon[/hidden_effect]），
 * {@code PotionEffect(Map)} 按 paper-api 同语义反序列化（缺失键用 paper-api 默认值）。
 * {@link #apply(LivingEntity)} 真实委托 {@code livingEntity.addPotionEffect(this)}。
 */
public class PotionEffect implements org.bukkit.configuration.serialization.ConfigurationSerializable {

    public static final int INFINITE_DURATION = -1;

    private static final String HIDDEN_EFFECT = "hidden_effect";
    private static final String AMPLIFIER = "amplifier";
    private static final String DURATION = "duration";
    private static final String TYPE = "effect";
    private static final String AMBIENT = "ambient";
    private static final String PARTICLES = "has-particles";
    private static final String ICON = "has-icon";

    private final int amplifier;
    private final int duration;
    private final PotionEffectType type;
    private final boolean ambient;
    private final boolean particles;
    private final boolean icon;
    private final PotionEffect hiddenEffect;

    public PotionEffect(final PotionEffectType type, final int duration, final int amplifier,
                        final boolean ambient, final boolean particles, final boolean icon,
                        final PotionEffect hiddenEffect) {
        this.type = type;
        this.duration = duration;
        this.amplifier = amplifier;
        this.ambient = ambient;
        this.particles = particles;
        this.icon = icon;
        this.hiddenEffect = hiddenEffect;
    }

    public PotionEffect(final PotionEffectType type, final int duration, final int amplifier,
                        final boolean ambient, final boolean particles, final boolean icon) {
        this(type, duration, amplifier, ambient, particles, icon, null);
    }

    public PotionEffect(final PotionEffectType type, final int duration, final int amplifier,
                        final boolean ambient, final boolean particles) {
        this(type, duration, amplifier, ambient, particles, particles);
    }

    public PotionEffect(final PotionEffectType type, final int duration, final int amplifier,
                        final boolean ambient) {
        this(type, duration, amplifier, ambient, true);
    }

    public PotionEffect(final PotionEffectType type, final int duration, final int amplifier) {
        this(type, duration, amplifier, true);
    }

    public PotionEffect(final PotionEffectType type, final int duration) {
        this(type, duration, 0);
    }

    public PotionEffect(final Map<String, Object> map) {
        this(getEffectType(map), getInt(map, DURATION), getInt(map, AMPLIFIER),
                getBool(map, AMBIENT, false),
                getBool(map, PARTICLES, true),
                getBool(map, ICON, getBool(map, PARTICLES, true)),
                (PotionEffect) map.get(HIDDEN_EFFECT));
    }

    private static PotionEffectType getEffectType(final Map<?, ?> map) {
        final Object raw = map.get(TYPE);
        if (raw == null) {
            throw new IllegalArgumentException("Map does not contain effect");
        }
        final PotionEffectType type;
        if (raw instanceof PotionEffectType) {
            type = (PotionEffectType) raw;
        } else {
            final NamespacedKey key = NamespacedKey.fromString(String.valueOf(raw));
            type = key == null ? null : PotionEffectType.getByKey(key);
            if (type == null) {
                throw new IllegalArgumentException(String.valueOf(raw) + " does not contain effect");
            }
        }
        return type;
    }

    private static int getInt(final Map<?, ?> map, final Object key) {
        final Object raw = map.get(key);
        if (!(raw instanceof Number)) {
            throw new IllegalArgumentException(String.valueOf(map) + " does not contain " + key);
        }
        return ((Number) raw).intValue();
    }

    private static boolean getBool(final Map<?, ?> map, final Object key,
                                   final boolean defaultValue) {
        final Object raw = map.get(key);
        if (raw == null) {
            return defaultValue;
        }
        if (!(raw instanceof Boolean)) {
            throw new IllegalArgumentException(String.valueOf(map) + " does not contain " + key);
        }
        return ((Boolean) raw).booleanValue();
    }

    public PotionEffect withType(final PotionEffectType type) {
        return new PotionEffect(type, duration, amplifier, ambient, particles, icon);
    }

    public PotionEffect withDuration(final int duration) {
        return new PotionEffect(type, duration, amplifier, ambient, particles, icon);
    }

    public PotionEffect withAmplifier(final int amplifier) {
        return new PotionEffect(type, duration, amplifier, ambient, particles, icon);
    }

    public PotionEffect withAmbient(final boolean ambient) {
        return new PotionEffect(type, duration, amplifier, ambient, particles, icon);
    }

    public PotionEffect withParticles(final boolean particles) {
        return new PotionEffect(type, duration, amplifier, ambient, particles, icon);
    }

    public PotionEffect withIcon(final boolean icon) {
        return new PotionEffect(type, duration, amplifier, ambient, particles, icon);
    }

    public PotionEffect getHiddenPotionEffect() {
        return hiddenEffect;
    }

    @Override
    public Map<String, Object> serialize() {
        final ImmutableMap.Builder<String, Object> builder = ImmutableMap.builder();
        builder.put(TYPE, type.getKey().toString());
        builder.put(DURATION, duration);
        builder.put(AMPLIFIER, amplifier);
        builder.put(AMBIENT, ambient);
        builder.put(PARTICLES, particles);
        builder.put(ICON, icon);
        if (hiddenEffect != null) {
            builder.put(HIDDEN_EFFECT, hiddenEffect);
        }
        return builder.build();
    }

    public boolean apply(final LivingEntity entity) {
        return entity.addPotionEffect(this);
    }

    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof PotionEffect)) {
            return false;
        }
        final PotionEffect other = (PotionEffect) obj;
        return type.equals(other.type) && amplifier == other.amplifier
                && duration == other.duration && ambient == other.ambient
                && particles == other.particles && icon == other.icon
                && java.util.Objects.equals(hiddenEffect, other.hiddenEffect);
    }

    public int getAmplifier() {
        return amplifier;
    }

    public int getDuration() {
        return duration;
    }

    public boolean isInfinite() {
        return duration == INFINITE_DURATION;
    }

    public boolean isShorterThan(final PotionEffect other) {
        if (isInfinite()) {
            return false;
        }
        return duration < other.duration || other.isInfinite();
    }

    public PotionEffectType getType() {
        return type;
    }

    public boolean isAmbient() {
        return ambient;
    }

    public boolean hasParticles() {
        return particles;
    }

    /**
     * 药水颜色。
     *
     * <p>paper-api 1.21.11 的 {@code PotionEffect#getColor()} 本身就 {@code return null}
     * （颜色迁到 {@link PotionEffectType#getColor()}），这里与 paper-api 字节码逐指令一致。
     */
    public Color getColor() {
        return null;
    }

    public boolean hasIcon() {
        return icon;
    }

    @Override
    public int hashCode() {
        int hash = 1;
        hash = 31 * hash + type.hashCode();
        hash = 31 * hash + amplifier;
        hash = 31 * hash + duration;
        hash = hash ^ (572662306 >> (ambient ? 1 : -1));
        hash = hash ^ (572662306 >> (particles ? 1 : -1));
        hash = hash ^ (572662306 >> (icon ? 1 : -1));
        hash = 31 * hash + java.util.Objects.hashCode(hiddenEffect);
        return hash;
    }

    @Override
    public String toString() {
        return "PotionEffect{amplifier=" + amplifier
                + ", duration=" + duration
                + ", type=" + type
                + ", ambient=" + ambient
                + ", particles=" + particles
                + ", icon=" + icon
                + ", hiddenEffect=" + hiddenEffect + '}';
    }
}
