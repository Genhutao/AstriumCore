// ============================================================================
//  org.bukkit.map.MapCursor —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名 / 嵌套 Type 接口与 paper-api 完全一致（21 个方法 + 6 个构造器 +
//  Type 的 35 个常量与 5 个静态方法）；实现逐方法对照 paper-api 字节码。
//  Type 的字节值 = 原版 MapDecorationTypes 注册表顺序（由仓内真实客户端 jar
//  build/tmp/mcclient/.../1.21.11.jar 的 fms.class 静态初始化顺序逐项核对）。
// ============================================================================
package org.bukkit.map;

import java.util.Locale;

import com.google.common.base.Preconditions;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.util.OldEnum;

/**
 * 地图光标/图标——<b>真实实现</b>（生成壳 21 个方法 + Type 5 个静态方法全部 UOE）。
 *
 * <p>{@link Type} 是旧式枚举接口（{@link OldEnum}）：35 种原版地图装饰类型，
 * {@link Type#getValue()} 的字节值 = 原版注册表序号（player=0 … trial_chambers=34）。
 */
public final class MapCursor {

    private byte x;
    private byte y;
    private byte direction;
    private boolean visible;
    private Component caption;
    private Type type;

    public MapCursor(final byte x, final byte y, final byte direction, final byte type,
                     final boolean visible) {
        this(x, y, direction, type, visible, (String) null);
    }

    public MapCursor(final byte x, final byte y, final byte direction, final Type type,
                     final boolean visible) {
        this(x, y, direction, type, visible, (String) null);
    }

    public MapCursor(final byte x, final byte y, final byte direction, final byte type,
                     final boolean visible, final String caption) {
        this.x = x;
        this.y = y;
        setDirection(direction);
        setRawType(type);
        this.visible = visible;
        this.caption = caption == null ? null
                : LegacyComponentSerializer.legacySection().deserialize(caption);
    }

    public MapCursor(final byte x, final byte y, final byte direction, final byte type,
                     final boolean visible, final Component caption) {
        this.x = x;
        this.y = y;
        this.visible = visible;
        this.caption = caption;
        setDirection(direction);
        setRawType(type);
    }

    public MapCursor(final byte x, final byte y, final byte direction, final Type type,
                     final boolean visible, final Component caption) {
        this.x = x;
        this.y = y;
        this.visible = visible;
        this.caption = caption;
        setDirection(direction);
        setType(type);
    }

    public MapCursor(final byte x, final byte y, final byte direction, final Type type,
                     final boolean visible, final String caption) {
        this.x = x;
        this.y = y;
        setDirection(direction);
        this.type = type;
        this.visible = visible;
        this.caption = caption == null ? null
                : LegacyComponentSerializer.legacySection().deserialize(caption);
    }

    public byte getX() {
        return x;
    }

    public byte getY() {
        return y;
    }

    public byte getDirection() {
        return direction;
    }

    public Type getType() {
        return type;
    }

    public byte getRawType() {
        return type.getValue();
    }

    public boolean isVisible() {
        return visible;
    }

    public void setX(final byte x) {
        this.x = x;
    }

    public void setY(final byte y) {
        this.y = y;
    }

    public void setDirection(final byte direction) {
        Preconditions.checkArgument(direction >= 0 && direction <= 15,
                "direction must be between 0 and 15 but is %s", direction);
        this.direction = direction;
    }

    public void setType(final Type type) {
        this.type = type;
    }

    public void setRawType(final byte type) {
        final Type resolved = Type.byValue(type);
        Preconditions.checkArgument(resolved != null, "Unknown type by id %s", type);
        this.type = resolved;
    }

    public void setVisible(final boolean visible) {
        this.visible = visible;
    }

    public Component caption() {
        return caption;
    }

    public void caption(final Component caption) {
        this.caption = caption;
    }

    public String getCaption() {
        return caption == null ? null : LegacyComponentSerializer.legacySection().serialize(caption);
    }

    public void setCaption(final String caption) {
        this.caption = caption == null ? null
                : LegacyComponentSerializer.legacySection().deserialize(caption);
    }

    /**
     * 地图装饰类型（旧式枚举接口）。
     *
     * <p>常量顺序 / 字节值 = 原版 {@code MapDecorationTypes} 注册表顺序（真实客户端 jar
     * {@code fms.class} 静态初始化逐项核对）。{@link #values()} 按该注册表序返回。
     */
    public interface Type extends OldEnum<Type>, Keyed {

        Type BANNER_BLACK = MapCursorType.get("banner_black");
        Type BANNER_BLUE = MapCursorType.get("banner_blue");
        Type BANNER_BROWN = MapCursorType.get("banner_brown");
        Type BANNER_CYAN = MapCursorType.get("banner_cyan");
        Type BANNER_GRAY = MapCursorType.get("banner_gray");
        Type BANNER_GREEN = MapCursorType.get("banner_green");
        Type BANNER_LIGHT_BLUE = MapCursorType.get("banner_light_blue");
        Type BANNER_LIGHT_GRAY = MapCursorType.get("banner_light_gray");
        Type BANNER_LIME = MapCursorType.get("banner_lime");
        Type BANNER_MAGENTA = MapCursorType.get("banner_magenta");
        Type BANNER_ORANGE = MapCursorType.get("banner_orange");
        Type BANNER_PINK = MapCursorType.get("banner_pink");
        Type BANNER_PURPLE = MapCursorType.get("banner_purple");
        Type BANNER_RED = MapCursorType.get("banner_red");
        Type BANNER_WHITE = MapCursorType.get("banner_white");
        Type BANNER_YELLOW = MapCursorType.get("banner_yellow");
        Type BLUE_MARKER = MapCursorType.get("blue_marker");
        Type FRAME = MapCursorType.get("frame");
        Type JUNGLE_TEMPLE = MapCursorType.get("jungle_temple");
        Type MANSION = MapCursorType.get("mansion");
        Type MONUMENT = MapCursorType.get("monument");
        Type PLAYER = MapCursorType.get("player");
        Type PLAYER_OFF_LIMITS = MapCursorType.get("player_off_limits");
        Type PLAYER_OFF_MAP = MapCursorType.get("player_off_map");
        Type RED_MARKER = MapCursorType.get("red_marker");
        Type RED_X = MapCursorType.get("red_x");
        Type SWAMP_HUT = MapCursorType.get("swamp_hut");
        Type TARGET_POINT = MapCursorType.get("target_point");
        Type TARGET_X = MapCursorType.get("target_x");
        Type TRIAL_CHAMBERS = MapCursorType.get("trial_chambers");
        Type VILLAGE_DESERT = MapCursorType.get("village_desert");
        Type VILLAGE_PLAINS = MapCursorType.get("village_plains");
        Type VILLAGE_SAVANNA = MapCursorType.get("village_savanna");
        Type VILLAGE_SNOWY = MapCursorType.get("village_snowy");
        Type VILLAGE_TAIGA = MapCursorType.get("village_taiga");

        byte getValue();

        static Type getType(final String name) {
            return MapCursorType.get(name);
        }

        static Type byValue(final byte value) {
            for (final Type type : values()) {
                if (type.getValue() == value) {
                    return type;
                }
            }
            return null;
        }

        static Type valueOf(final String name) {
            final NamespacedKey key = NamespacedKey.fromString(name.toLowerCase(Locale.ROOT));
            final Type value = key == null ? null : MapCursorType.byKey(key);
            Preconditions.checkArgument(value != null, "No Type found with the name %s", name);
            return value;
        }

        static Type[] values() {
            return MapCursorType.values();
        }
    }
}

/**
 * {@link MapCursor.Type} 的实现（包内可见）：35 个常量按原版注册表顺序编号。
 */
final class MapCursorType implements MapCursor.Type {

    /** 原版 MapDecorationTypes 注册表顺序（字节值 = 下标）。 */
    private static final MapCursorType[] VALUES = {
        new MapCursorType("PLAYER", 0),
        new MapCursorType("FRAME", 1),
        new MapCursorType("RED_MARKER", 2),
        new MapCursorType("BLUE_MARKER", 3),
        new MapCursorType("TARGET_X", 4),
        new MapCursorType("TARGET_POINT", 5),
        new MapCursorType("PLAYER_OFF_MAP", 6),
        new MapCursorType("PLAYER_OFF_LIMITS", 7),
        new MapCursorType("MANSION", 8),
        new MapCursorType("MONUMENT", 9),
        new MapCursorType("BANNER_WHITE", 10),
        new MapCursorType("BANNER_ORANGE", 11),
        new MapCursorType("BANNER_MAGENTA", 12),
        new MapCursorType("BANNER_LIGHT_BLUE", 13),
        new MapCursorType("BANNER_YELLOW", 14),
        new MapCursorType("BANNER_LIME", 15),
        new MapCursorType("BANNER_PINK", 16),
        new MapCursorType("BANNER_GRAY", 17),
        new MapCursorType("BANNER_LIGHT_GRAY", 18),
        new MapCursorType("BANNER_CYAN", 19),
        new MapCursorType("BANNER_PURPLE", 20),
        new MapCursorType("BANNER_BLUE", 21),
        new MapCursorType("BANNER_BROWN", 22),
        new MapCursorType("BANNER_GREEN", 23),
        new MapCursorType("BANNER_RED", 24),
        new MapCursorType("BANNER_BLACK", 25),
        new MapCursorType("RED_X", 26),
        new MapCursorType("VILLAGE_DESERT", 27),
        new MapCursorType("VILLAGE_PLAINS", 28),
        new MapCursorType("VILLAGE_SAVANNA", 29),
        new MapCursorType("VILLAGE_SNOWY", 30),
        new MapCursorType("VILLAGE_TAIGA", 31),
        new MapCursorType("JUNGLE_TEMPLE", 32),
        new MapCursorType("SWAMP_HUT", 33),
        new MapCursorType("TRIAL_CHAMBERS", 34),
    };

    private final String name;
    private final byte value;
    private final NamespacedKey key;

    private MapCursorType(final String name, final int value) {
        this.name = name;
        this.value = (byte) value;
        this.key = NamespacedKey.minecraft(name.toLowerCase(Locale.ROOT));
    }

    /** 按 {@code name} 字段查（供接口常量的 {@code getType} 用）。 */
    static MapCursor.Type get(final String name) {
        for (final MapCursorType type : VALUES) {
            if (type.name.equalsIgnoreCase(name)) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown map cursor type: " + name);
    }

    static MapCursor.Type byKey(final NamespacedKey key) {
        for (final MapCursorType type : VALUES) {
            if (type.key.equals(key)) {
                return type;
            }
        }
        return null;
    }

    static MapCursor.Type[] values() {
        return VALUES.clone();
    }

    @Override
    public byte getValue() {
        return value;
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public int ordinal() {
        return value & 0xFF;
    }

    @Override
    public int compareTo(final MapCursor.Type other) {
        return Integer.compare(ordinal(), other.ordinal());
    }

    @Override
    public String toString() {
        return name;
    }
}
