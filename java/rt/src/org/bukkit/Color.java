// ============================================================================
//  org.bukkit.Color —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//  公开签名 / 枚举常量顺序与 paper-api 一致；纯固定数据/纯数学，无新子系统。
// ============================================================================
package org.bukkit;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * RGB(A) 颜色值——<b>真实实现</b>（生成壳 27 个方法全部 UOE）。
 *
 * <p>纯整型数学 + 固定命名颜色常量（Bukkit 公开 API 的固定值），无运行期数据依赖。
 * {@link #mixDyes} / {@link #mixColors} 按纸面公式逐通道平均。
 */
public final class Color implements org.bukkit.configuration.serialization.ConfigurationSerializable {

    private static final int BIT_MASK = 255;
    private static final int DEFAULT_ALPHA = 255;

    public static final org.bukkit.Color WHITE = fromRGB(0xFFFFFF);
    public static final org.bukkit.Color SILVER = fromRGB(0xC0C0C0);
    public static final org.bukkit.Color GRAY = fromRGB(0x808080);
    public static final org.bukkit.Color BLACK = fromRGB(0x000000);
    public static final org.bukkit.Color RED = fromRGB(0xFF0000);
    public static final org.bukkit.Color MAROON = fromRGB(0x800000);
    public static final org.bukkit.Color YELLOW = fromRGB(0xFFFF00);
    public static final org.bukkit.Color OLIVE = fromRGB(0x808000);
    public static final org.bukkit.Color LIME = fromRGB(0x00FF00);
    public static final org.bukkit.Color GREEN = fromRGB(0x008000);
    public static final org.bukkit.Color AQUA = fromRGB(0x00FFFF);
    public static final org.bukkit.Color TEAL = fromRGB(0x008080);
    public static final org.bukkit.Color BLUE = fromRGB(0x0000FF);
    public static final org.bukkit.Color NAVY = fromRGB(0x000080);
    public static final org.bukkit.Color FUCHSIA = fromRGB(0xFF00FF);
    public static final org.bukkit.Color PURPLE = fromRGB(0x800080);
    public static final org.bukkit.Color ORANGE = fromRGB(0xFFA500);

    private final byte alpha;
    private final byte red;
    private final byte green;
    private final byte blue;

    /** 全零（透明黑）颜色（Bukkit 历史遗留无参构造）。 */
    public Color() {
        this(DEFAULT_ALPHA, 0, 0, 0);
    }

    private Color(final int alpha, final int red, final int green, final int blue) {
        if (!isValid(alpha) || !isValid(red) || !isValid(green) || !isValid(blue)) {
            throw new IllegalArgumentException("Alpha, red, green, and blue values must be between 0 and 255. "
                    + "(A: " + alpha + " R: " + red + " G: " + green + " B: " + blue + ")");
        }
        this.alpha = (byte) alpha;
        this.red = (byte) red;
        this.green = (byte) green;
        this.blue = (byte) blue;
    }

    private static boolean isValid(final int value) {
        return value >= 0 && value <= BIT_MASK;
    }

    public static org.bukkit.Color fromARGB(final int p0, final int p1, final int p2, final int p3)
            throws java.lang.IllegalArgumentException {
        return new Color(p0, p1, p2, p3);
    }

    public static org.bukkit.Color fromRGB(final int p0, final int p1, final int p2)
            throws java.lang.IllegalArgumentException {
        return fromARGB(DEFAULT_ALPHA, p0, p1, p2);
    }

    /** 字节序 BGR 输入（与 fromRGB 的参数顺序相反）。 */
    public static org.bukkit.Color fromBGR(final int p0, final int p1, final int p2)
            throws java.lang.IllegalArgumentException {
        return fromRGB(p2, p1, p0);
    }

    public static org.bukkit.Color fromRGB(final int p0) throws java.lang.IllegalArgumentException {
        return fromRGB((p0 >> 16) & BIT_MASK, (p0 >> 8) & BIT_MASK, p0 & BIT_MASK);
    }

    public static org.bukkit.Color fromARGB(final int p0) {
        return fromARGB((p0 >> 24) & BIT_MASK, (p0 >> 16) & BIT_MASK, (p0 >> 8) & BIT_MASK,
                p0 & BIT_MASK);
    }

    public static org.bukkit.Color fromBGR(final int p0) throws java.lang.IllegalArgumentException {
        return fromBGR((p0 >> 16) & BIT_MASK, (p0 >> 8) & BIT_MASK, p0 & BIT_MASK);
    }

    public int getAlpha() {
        return alpha & BIT_MASK;
    }

    public org.bukkit.Color setAlpha(final int p0) {
        return new Color(p0, getRed(), getGreen(), getBlue());
    }

    public int getRed() {
        return red & BIT_MASK;
    }

    public org.bukkit.Color setRed(final int p0) {
        return new Color(getAlpha(), p0, getGreen(), getBlue());
    }

    public int getGreen() {
        return green & BIT_MASK;
    }

    public org.bukkit.Color setGreen(final int p0) {
        return new Color(getAlpha(), getRed(), p0, getBlue());
    }

    public int getBlue() {
        return blue & BIT_MASK;
    }

    public org.bukkit.Color setBlue(final int p0) {
        return new Color(getAlpha(), getRed(), getGreen(), p0);
    }

    public int asRGB() {
        return getRed() << 16 | getGreen() << 8 | getBlue();
    }

    public int asARGB() {
        return getAlpha() << 24 | getRed() << 16 | getGreen() << 8 | getBlue();
    }

    public int asBGR() {
        return getBlue() << 16 | getGreen() << 8 | getRed();
    }

    /** 按 {@link DyeColor} 对应颜色逐通道平均（纸面公式）。 */
    public org.bukkit.Color mixDyes(final org.bukkit.DyeColor[] p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("colors cannot be null");
        }
        final org.bukkit.Color[] colors = new org.bukkit.Color[p0.length];
        for (int i = 0; i < p0.length; i++) {
            if (p0[i] == null) {
                throw new IllegalArgumentException("color cannot be null");
            }
            colors[i] = p0[i].getColor();
        }
        return mixColors(colors);
    }

    /** 逐通道平均（含 alpha；空数组非法）。 */
    public org.bukkit.Color mixColors(final org.bukkit.Color[] p0) {
        if (p0 == null || p0.length == 0) {
            throw new IllegalArgumentException("colors cannot be null or empty");
        }
        int totalAlpha = 0;
        int totalRed = 0;
        int totalGreen = 0;
        int totalBlue = 0;
        for (final org.bukkit.Color color : p0) {
            if (color == null) {
                throw new IllegalArgumentException("color cannot be null");
            }
            totalAlpha += color.getAlpha();
            totalRed += color.getRed();
            totalGreen += color.getGreen();
            totalBlue += color.getBlue();
        }
        final int n = p0.length;
        return fromARGB(totalAlpha / n, totalRed / n, totalGreen / n, totalBlue / n);
    }

    @Override
    public boolean equals(final Object p0) {
        if (this == p0) {
            return true;
        }
        if (!(p0 instanceof Color)) {
            return false;
        }
        final Color other = (Color) p0;
        return getAlpha() == other.getAlpha() && getRed() == other.getRed()
                && getGreen() == other.getGreen() && getBlue() == other.getBlue();
    }

    @Override
    public int hashCode() {
        return asARGB();
    }

    @Override
    public Map<String, Object> serialize() {
        final Map<String, Object> result = new LinkedHashMap<>(4);
        result.put("RED", getRed());
        result.put("BLUE", getBlue());
        result.put("GREEN", getGreen());
        result.put("ALPHA", getAlpha());
        return result;
    }

    public static org.bukkit.Color deserialize(final Map<String, Object> p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("args == null");
        }
        return new Color(asInt("ALPHA", p0, DEFAULT_ALPHA), asInt("RED", p0),
                asInt("GREEN", p0), asInt("BLUE", p0));
    }

    private static int asInt(final String p0, final Map<String, Object> p1) {
        if (!p1.containsKey(p0)) {
            throw new IllegalArgumentException("Could not find " + p0 + " in " + p1);
        }
        return asInt(p0, p1, null);
    }

    private static int asInt(final String p0, final Map<String, Object> p1, final Object p2) {
        final Object value = p1.getOrDefault(p0, p2);
        if (!(value instanceof Number)) {
            throw new IllegalArgumentException(
                    "Could not convert " + p0 + " to int: " + value + " is not a number");
        }
        return ((Number) value).intValue();
    }

    @Override
    public String toString() {
        return "Color:[argb0x" + Integer.toHexString(asARGB()) + "]";
    }
}
