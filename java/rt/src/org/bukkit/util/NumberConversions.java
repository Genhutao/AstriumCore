// ============================================================================
//  org.bukkit.util.NumberConversions —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（含 15 个方法）；实现逐方法对照 paper-api 字节码。
//  纯数值转换/校验，无运行期数据依赖。
// ============================================================================
package org.bukkit.util;

/**
 * 数值转换工具——<b>真实实现</b>（生成壳 15 个方法全部 UOE）。
 *
 * <p>语义与 paper-api 逐方法一致：
 * {@link #floor}/{@link #ceil} 用 double→int 截断 + 位运算修正（对 -0.0/NaN 与原实现同值），
 * {@link #toInt} 等转换失败（NumberFormatException/NullPointerException）返回 0。
 */
public final class NumberConversions {

    private NumberConversions() {
    }

    public static int floor(final double num) {
        final int floor = (int) num;
        return floor == num ? floor : floor - (int) (Double.doubleToRawLongBits(num) >>> 63);
    }

    public static int ceil(final double num) {
        final int ceil = (int) num;
        return ceil == num ? ceil : ceil + (int) ((~Double.doubleToRawLongBits(num)) >>> 63);
    }

    public static int round(final double num) {
        return floor(num + 0.5d);
    }

    public static double square(final double num) {
        return num * num;
    }

    public static int toInt(final Object obj) {
        if (obj instanceof Number) {
            return ((Number) obj).intValue();
        }
        try {
            return Integer.parseInt(obj.toString());
        } catch (final NumberFormatException | NullPointerException ex) {
            return 0;
        }
    }

    public static float toFloat(final Object obj) {
        if (obj instanceof Number) {
            return ((Number) obj).floatValue();
        }
        try {
            return Float.parseFloat(obj.toString());
        } catch (final NumberFormatException | NullPointerException ex) {
            return 0.0f;
        }
    }

    public static double toDouble(final Object obj) {
        if (obj instanceof Number) {
            return ((Number) obj).doubleValue();
        }
        try {
            return Double.parseDouble(obj.toString());
        } catch (final NumberFormatException | NullPointerException ex) {
            return 0.0d;
        }
    }

    public static long toLong(final Object obj) {
        if (obj instanceof Number) {
            return ((Number) obj).longValue();
        }
        try {
            return Long.parseLong(obj.toString());
        } catch (final NumberFormatException | NullPointerException ex) {
            return 0L;
        }
    }

    public static short toShort(final Object obj) {
        if (obj instanceof Number) {
            return ((Number) obj).shortValue();
        }
        try {
            return Short.parseShort(obj.toString());
        } catch (final NumberFormatException | NullPointerException ex) {
            return 0;
        }
    }

    public static byte toByte(final Object obj) {
        if (obj instanceof Number) {
            return ((Number) obj).byteValue();
        }
        try {
            return Byte.parseByte(obj.toString());
        } catch (final NumberFormatException | NullPointerException ex) {
            return 0;
        }
    }

    /** |x| ≤ Double.MAX_VALUE（NaN / ±Inf 返回 false，与 paper-api 字节码同语义）。 */
    public static boolean isFinite(final double d) {
        return Math.abs(d) <= Double.MAX_VALUE;
    }

    /** |x| ≤ Float.MAX_VALUE（NaN / ±Inf 返回 false）。 */
    public static boolean isFinite(final float f) {
        return Math.abs(f) <= Float.MAX_VALUE;
    }

    public static void checkFinite(final double d, final String message) {
        if (!isFinite(d)) {
            throw new IllegalArgumentException(message);
        }
    }

    public static void checkFinite(final float f, final String message) {
        if (!isFinite(f)) {
            throw new IllegalArgumentException(message);
        }
    }
}
