// ============================================================================
//  org.bukkit.FireworkEffect —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名 / 嵌套 Builder / 嵌套 Type 与 paper-api 完全一致（26 个方法）；
//  实现逐方法对照 paper-api 字节码（不可变值对象 + ImmutableList + 序列化）。
//  数据来源：org.bukkit.Color（手写真实类）；Type 的形状名是原版固定枚举名。
// ============================================================================
package org.bukkit;

import java.util.List;
import java.util.Map;

import com.google.common.base.Preconditions;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import net.kyori.adventure.translation.Translatable;
import net.kyori.adventure.util.Index;

/**
 * 烟火效果——<b>真实实现</b>（生成壳 11 个方法 + 嵌套 Builder 13 个 + Type 2 个全部 UOE）。
 *
 * <p>不可变值对象：{@link Builder} 累积 flicker/trail/颜色/淡出色/形状后
 * {@link Builder#build()} 生成 {@link ImmutableList} 快照；{@link #serialize()} 输出
 * Bukkit 配置格式（flicker/trail/colors/fade-colors/type）。
 */
public final class FireworkEffect implements org.bukkit.configuration.serialization.ConfigurationSerializable {

    private static final String FLICKER = "flicker";
    private static final String TRAIL = "trail";
    private static final String COLORS = "colors";
    private static final String FADE_COLORS = "fade-colors";
    private static final String TYPE = "type";

    private final boolean flicker;
    private final boolean trail;
    private final ImmutableList<Color> colors;
    private final ImmutableList<Color> fadeColors;
    private final Type type;
    private String string;

    FireworkEffect(final boolean flicker, final boolean trail,
                   final ImmutableList<Color> colors, final ImmutableList<Color> fadeColors,
                   final Type type) {
        this.flicker = flicker;
        this.trail = trail;
        this.colors = colors;
        this.fadeColors = fadeColors;
        this.type = type;
    }

    public static Builder builder() {
        return new Builder();
    }

    public boolean hasFlicker() {
        return flicker;
    }

    public boolean hasTrail() {
        return trail;
    }

    public List<Color> getColors() {
        return colors;
    }

    public List<Color> getFadeColors() {
        return fadeColors;
    }

    public Type getType() {
        return type;
    }

    public static org.bukkit.configuration.serialization.ConfigurationSerializable deserialize(
            final Map<String, Object> map) {
        final Type type = Type.valueOf((String) map.get(TYPE));
        return builder()
                .flicker((Boolean) map.get(FLICKER))
                .trail((Boolean) map.get(TRAIL))
                .withColor((Iterable<?>) map.get(COLORS))
                .withFade((Iterable<?>) map.get(FADE_COLORS))
                .with(type)
                .build();
    }

    @Override
    public Map<String, Object> serialize() {
        return ImmutableMap.of(
                FLICKER, flicker,
                TRAIL, trail,
                COLORS, colors,
                FADE_COLORS, fadeColors,
                TYPE, type.name());
    }

    @Override
    public String toString() {
        String result = string;
        if (result == null) {
            result = string = "FireworkEffect:" + serialize();
        }
        return result;
    }

    @Override
    public int hashCode() {
        int hash = 31;
        hash = 31 * hash + (flicker ? 1231 : 1237);
        hash = 31 * hash + (trail ? 1231 : 1237);
        hash = 31 * hash + type.hashCode();
        hash = 31 * hash + colors.hashCode();
        hash = 31 * hash + fadeColors.hashCode();
        return hash;
    }

    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof FireworkEffect)) {
            return false;
        }
        final FireworkEffect other = (FireworkEffect) obj;
        return flicker == other.flicker && trail == other.trail && type == other.type
                && colors.equals(other.colors) && fadeColors.equals(other.fadeColors);
    }

    /** 效果形状（原版 firework_star.shape 固定枚举）。 */
    public enum Type implements Translatable {
        BALL("small_ball"),
        BALL_LARGE("large_ball"),
        STAR("star"),
        BURST("burst"),
        CREEPER("creeper");

        public static final Index<String, Type> NAMES = Index.create(Type.class, type -> type.name);

        private final String name;

        Type(final String name) {
            this.name = name;
        }

        @Override
        public String translationKey() {
            return "item.minecraft.firework_star.shape." + name;
        }
    }

    /** 效果构造器（真实实现）。 */
    public static final class Builder {
        boolean flicker;
        boolean trail;
        final ImmutableList.Builder<Color> colors;
        ImmutableList.Builder<Color> fadeColors;
        Type type;

        Builder() {
            this.flicker = false;
            this.trail = false;
            this.colors = ImmutableList.builder();
            this.fadeColors = null;
            this.type = Type.BALL;
        }

        public Builder with(final Type type) throws IllegalArgumentException {
            Preconditions.checkArgument(type != null, "Cannot have null type");
            this.type = type;
            return this;
        }

        public Builder withFlicker() {
            this.flicker = true;
            return this;
        }

        public Builder flicker(final boolean flicker) {
            this.flicker = flicker;
            return this;
        }

        public Builder withTrail() {
            this.trail = true;
            return this;
        }

        public Builder trail(final boolean trail) {
            this.trail = trail;
            return this;
        }

        public Builder withColor(final Color color) throws IllegalArgumentException {
            Preconditions.checkArgument(color != null, "Cannot have null color");
            this.colors.add(color);
            return this;
        }

        public Builder withColor(final Color... colors) throws IllegalArgumentException {
            Preconditions.checkArgument(colors != null, "Cannot have null colors");
            if (colors.length == 0) {
                return this;
            }
            final ImmutableList.Builder<Color> list = this.colors;
            for (final Color color : colors) {
                Preconditions.checkArgument(color != null, "Color cannot be null");
                list.add(color);
            }
            return this;
        }

        public Builder withColor(final Iterable<?> colors) throws IllegalArgumentException {
            Preconditions.checkArgument(colors != null, "Cannot have null colors");
            final ImmutableList.Builder<Color> list = this.colors;
            for (final Object obj : colors) {
                if (!(obj instanceof Color)) {
                    throw new IllegalArgumentException(obj + " is not a Color in " + colors);
                }
                list.add((Color) obj);
            }
            return this;
        }

        public Builder withFade(final Color color) throws IllegalArgumentException {
            Preconditions.checkArgument(color != null, "Cannot have null color");
            if (fadeColors == null) {
                fadeColors = ImmutableList.builder();
            }
            fadeColors.add(color);
            return this;
        }

        public Builder withFade(final Color... colors) throws IllegalArgumentException {
            Preconditions.checkArgument(colors != null, "Cannot have null colors");
            if (colors.length == 0) {
                return this;
            }
            ImmutableList.Builder<Color> list = this.fadeColors;
            if (list == null) {
                list = this.fadeColors = ImmutableList.builder();
            }
            for (final Color color : colors) {
                Preconditions.checkArgument(color != null, "Color cannot be null");
                list.add(color);
            }
            return this;
        }

        public Builder withFade(final Iterable<?> colors) throws IllegalArgumentException {
            Preconditions.checkArgument(colors != null, "Cannot have null colors");
            ImmutableList.Builder<Color> list = this.fadeColors;
            if (list == null) {
                list = this.fadeColors = ImmutableList.builder();
            }
            for (final Object obj : colors) {
                if (!(obj instanceof Color)) {
                    throw new IllegalArgumentException(obj + " is not a Color in " + colors);
                }
                list.add((Color) obj);
            }
            return this;
        }

        public FireworkEffect build() {
            return new FireworkEffect(
                    flicker,
                    trail,
                    colors.build(),
                    fadeColors == null ? ImmutableList.of() : fadeColors.build(),
                    type);
        }
    }
}
