// ============================================================================
//  org.bukkit.util.EulerAngle —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（含 (double,double,double) 受检构造器与 ZERO 常量）；
//  实现逐方法对照 paper-api 字节码（不可变值对象：setX/setY/setZ/add 返回新实例）。
// ============================================================================
package org.bukkit.util;

/**
 * 欧拉角（yaw/pitch/roll）——<b>真实实现</b>（生成壳 11 个方法全部 UOE）。
 *
 * <p>不可变值对象：{@link #setX}/{@link #setY}/{@link #setZ}/{@link #add} 均返回新实例，
 * {@link #subtract} 按 {@code add(-x,-y,-z)} 实现（与 paper-api 字节码一致）。
 */
public class EulerAngle {

    /** 全零欧拉角。 */
    public static final EulerAngle ZERO = new EulerAngle(0.0d, 0.0d, 0.0d);

    private final double x;
    private final double y;
    private final double z;

    public EulerAngle(final double x, final double y, final double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public double getX() {
        return x;
    }

    public double getY() {
        return y;
    }

    public double getZ() {
        return z;
    }

    public EulerAngle setX(final double x) {
        return new EulerAngle(x, this.y, this.z);
    }

    public EulerAngle setY(final double y) {
        return new EulerAngle(this.x, y, this.z);
    }

    public EulerAngle setZ(final double z) {
        return new EulerAngle(this.x, this.y, z);
    }

    public EulerAngle add(final double x, final double y, final double z) {
        return new EulerAngle(this.x + x, this.y + y, this.z + z);
    }

    public EulerAngle subtract(final double x, final double y, final double z) {
        return add(-x, -y, -z);
    }

    @Override
    public boolean equals(final Object other) {
        if (this == other) {
            return true;
        }
        if (other == null || getClass() != other.getClass()) {
            return false;
        }
        final EulerAngle that = (EulerAngle) other;
        return Double.compare(that.x, x) == 0
                && Double.compare(that.y, y) == 0
                && Double.compare(that.z, z) == 0;
    }

    @Override
    public int hashCode() {
        int hash = 1;
        long bits = Double.doubleToLongBits(x);
        hash = 31 * hash + (int) (bits ^ (bits >>> 32));
        bits = Double.doubleToLongBits(y);
        hash = 31 * hash + (int) (bits ^ (bits >>> 32));
        bits = Double.doubleToLongBits(z);
        hash = 31 * hash + (int) (bits ^ (bits >>> 32));
        return hash;
    }
}
