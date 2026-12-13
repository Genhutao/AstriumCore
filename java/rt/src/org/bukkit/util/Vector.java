package org.bukkit.util;

import java.util.Map;

/**
 * 三维向量（真实实现，取代生成器的 {@code Vector} 壳）。
 *
 * <p>构造器、算术（add/subtract/multiply/divide/cross/dot）、长度/距离、
 * 归一化、旋转、相等/克隆、JOML 互转、序列化全部真实实现，链式 API 保持
 * （修改自身的方法返回 {@code this}）。
 *
 * <p><b>限制</b>：无。{@link #toBlockVector()} 依赖的 {@code BlockVector} 已是手写真实类。
 */
public class Vector implements Cloneable,
        org.bukkit.configuration.serialization.ConfigurationSerializable {

    static final double EPSILON = 1.0E-6d;

    private static java.util.Random random = new java.util.Random();

    protected double x;
    protected double y;
    protected double z;

    public Vector() {
        this(0.0d, 0.0d, 0.0d);
    }

    public Vector(final int x, final int y, final int z) {
        this((double) x, (double) y, (double) z);
    }

    public Vector(final double x, final double y, final double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public Vector(final float x, final float y, final float z) {
        this((double) x, (double) y, (double) z);
    }

    // ---------------------------------------------------------------- 算术（原地，返回 this）

    public Vector add(final Vector vec) {
        x += vec.x;
        y += vec.y;
        z += vec.z;
        return this;
    }

    public Vector subtract(final Vector vec) {
        x -= vec.x;
        y -= vec.y;
        z -= vec.z;
        return this;
    }

    public Vector multiply(final Vector vec) {
        x *= vec.x;
        y *= vec.y;
        z *= vec.z;
        return this;
    }

    public Vector divide(final Vector vec) {
        x /= vec.x;
        y /= vec.y;
        z /= vec.z;
        return this;
    }

    /** 把本向量设为 {@code vec} 的分量（原地覆盖）。 */
    public Vector copy(final Vector vec) {
        x = vec.x;
        y = vec.y;
        z = vec.z;
        return this;
    }

    public Vector multiply(final int m) {
        x *= m;
        y *= m;
        z *= m;
        return this;
    }

    public Vector multiply(final double m) {
        x *= m;
        y *= m;
        z *= m;
        return this;
    }

    public Vector multiply(final float m) {
        x *= m;
        y *= m;
        z *= m;
        return this;
    }

    public double dot(final Vector vec) {
        return x * vec.x + y * vec.y + z * vec.z;
    }

    /** 叉积（原地修改本向量）。 */
    public Vector crossProduct(final Vector vec) {
        final double newX = y * vec.z - vec.y * z;
        final double newY = z * vec.x - vec.z * x;
        final double newZ = x * vec.y - vec.x * y;
        x = newX;
        y = newY;
        z = newZ;
        return this;
    }

    /** 叉积（新向量，不修改自身）。 */
    public Vector getCrossProduct(final Vector vec) {
        final double newX = y * vec.z - vec.y * z;
        final double newY = z * vec.x - vec.z * x;
        final double newZ = x * vec.y - vec.x * y;
        return new Vector(newX, newY, newZ);
    }

    // ---------------------------------------------------------------- 度量

    public double length() {
        return Math.sqrt(lengthSquared());
    }

    public double lengthSquared() {
        return x * x + y * y + z * z;
    }

    public double distance(final Vector vec) {
        return Math.sqrt(distanceSquared(vec));
    }

    public double distanceSquared(final Vector vec) {
        final double dx = x - vec.x;
        final double dy = y - vec.y;
        final double dz = z - vec.z;
        return dx * dx + dy * dy + dz * dz;
    }

    /** 两向量夹角（弧度，Paper 语义）：cos = dot/(|a||b|)，夹到 [-1,1] 后 acos。 */
    public float angle(final Vector vec) {
        double cosine = dot(vec) / (length() * vec.length());
        // 与 Paper 的 Doubles.constrainToRange(cosine, -1, 1) 等价（NaN 保持 NaN）
        cosine = Math.max(-1.0d, Math.min(1.0d, cosine));
        return (float) Math.acos(cosine);
    }

    /** 与 {@code vec} 的中点（原地修改本向量）。 */
    public Vector midpoint(final Vector vec) {
        x = (x + vec.x) / 2.0d;
        y = (y + vec.y) / 2.0d;
        z = (z + vec.z) / 2.0d;
        return this;
    }

    /** 与 {@code vec} 的中点（新向量，不修改自身）。 */
    public Vector getMidpoint(final Vector vec) {
        return new Vector((x + vec.x) / 2.0d, (y + vec.y) / 2.0d, (z + vec.z) / 2.0d);
    }

    // ---------------------------------------------------------------- 归一化

    /** 归一化（原地）；与 Paper 一致：直接除以长度（零向量得到 NaN，不做特殊分支）。 */
    public Vector normalize() {
        final double length = length();
        x /= length;
        y /= length;
        z /= length;
        return this;
    }

    /** 把 -0.0 归一到 0.0（Paper 的包内工具方法）。 */
    Vector normalizeZeros() {
        if (x == 0.0d) {
            x = 0.0d;
        }
        if (y == 0.0d) {
            y = 0.0d;
        }
        if (z == 0.0d) {
            z = 0.0d;
        }
        return this;
    }

    /** 置零（原地）。 */
    public Vector zero() {
        x = 0.0d;
        y = 0.0d;
        z = 0.0d;
        return this;
    }

    public boolean isZero() {
        return x == 0.0d && y == 0.0d && z == 0.0d;
    }

    public boolean isNormalized() {
        return Math.abs(lengthSquared() - 1.0d) < EPSILON;
    }

    // ---------------------------------------------------------------- 范围判定

    /** 是否在轴对齐包围盒内（含边界）。 */
    public boolean isInAABB(final Vector min, final Vector max) {
        return x >= min.x && x <= max.x && y >= min.y && y <= max.y && z >= min.z && z <= max.z;
    }

    /** 是否在以 {@code origin} 为心、半径 {@code radius} 的球内（含边界）。 */
    public boolean isInSphere(final Vector origin, final double radius) {
        return (Math.pow(x - origin.x, 2) + Math.pow(y - origin.y, 2) + Math.pow(z - origin.z, 2)) <= (radius * radius);
    }

    // ---------------------------------------------------------------- 旋转（右手系，角度为弧度）

    public Vector rotateAroundX(final double angle) {
        final double cos = Math.cos(angle);
        final double sin = Math.sin(angle);
        // 右手系绕 X 轴主动旋转： y' = y cos - z sin, z' = y sin + z cos
        final double newY = y * cos - z * sin;
        final double newZ = y * sin + z * cos;
        y = newY;
        z = newZ;
        return this;
    }

    public Vector rotateAroundY(final double angle) {
        final double cos = Math.cos(angle);
        final double sin = Math.sin(angle);
        // 右手系绕 Y 轴主动旋转： x' = x cos + z sin, z' = -x sin + z cos
        final double newX = x * cos + z * sin;
        final double newZ = z * cos - x * sin;
        x = newX;
        z = newZ;
        return this;
    }

    public Vector rotateAroundZ(final double angle) {
        final double cos = Math.cos(angle);
        final double sin = Math.sin(angle);
        // 右手系绕 Z 轴主动旋转： x' = x cos - y sin, y' = x sin + y cos
        final double newX = x * cos - y * sin;
        final double newY = x * sin + y * cos;
        x = newX;
        y = newY;
        return this;
    }

    /**
     * 绕过原点的轴旋转（原地）：非单位轴会先被归一化，再走
     * {@link #rotateAroundNonUnitAxis(Vector, double)}（Paper 语义）。
     *
     * @throws IllegalArgumentException 轴为 null
     */
    public Vector rotateAroundAxis(final Vector axis, final double angle) throws IllegalArgumentException {
        if (axis == null) {
            throw new IllegalArgumentException("The provided axis vector was null");
        }
        final Vector unit = axis.isNormalized() ? axis : axis.clone().normalize();
        return rotateAroundNonUnitAxis(unit, angle);
    }

    /**
     * 绕过原点的任意轴旋转（Rodrigues 公式；原地，**不归一化**，Paper 语义）。
     *
     * @throws IllegalArgumentException 轴为 null
     */
    public Vector rotateAroundNonUnitAxis(final Vector axis, final double angle) throws IllegalArgumentException {
        if (axis == null) {
            throw new IllegalArgumentException("The provided axis vector was null");
        }
        final double vx = x;
        final double vy = y;
        final double vz = z;
        final double ax = axis.getX();
        final double ay = axis.getY();
        final double az = axis.getZ();
        final double cos = Math.cos(angle);
        final double sin = Math.sin(angle);
        final double dot = dot(axis);
        x = ax * dot * (1.0d - cos) + vx * cos + (ay * vz - az * vy) * sin;
        y = ay * dot * (1.0d - cos) + vy * cos + (az * vx - ax * vz) * sin;
        z = az * dot * (1.0d - cos) + vz * cos + (ax * vy - ay * vx) * sin;
        return this;
    }

    // ---------------------------------------------------------------- 分量访问

    public double getX() {
        return x;
    }

    public int getBlockX() {
        return (int) Math.floor(x);
    }

    public double getY() {
        return y;
    }

    public int getBlockY() {
        return (int) Math.floor(y);
    }

    public double getZ() {
        return z;
    }

    public int getBlockZ() {
        return (int) Math.floor(z);
    }

    public Vector setX(final int x) {
        this.x = x;
        return this;
    }

    public Vector setX(final double x) {
        this.x = x;
        return this;
    }

    public Vector setX(final float x) {
        this.x = x;
        return this;
    }

    public Vector setY(final int y) {
        this.y = y;
        return this;
    }

    public Vector setY(final double y) {
        this.y = y;
        return this;
    }

    public Vector setY(final float y) {
        this.y = y;
        return this;
    }

    public Vector setZ(final int z) {
        this.z = z;
        return this;
    }

    public Vector setZ(final double z) {
        this.z = z;
        return this;
    }

    public Vector setZ(final float z) {
        this.z = z;
        return this;
    }

    // ---------------------------------------------------------------- Object 语义

    /** 与 Paper 一致：分量差 < epsilon 且运行期类相同（子类不相等）。 */
    @Override
    public boolean equals(final Object obj) {
        if (!(obj instanceof Vector)) {
            return false;
        }
        final Vector other = (Vector) obj;
        return Math.abs(x - other.x) < EPSILON
                && Math.abs(y - other.y) < EPSILON
                && Math.abs(z - other.z) < EPSILON
                && getClass().equals(obj.getClass());
    }

    @Override
    public int hashCode() {
        int hash = 7;
        hash = 79 * hash + (int) (Double.doubleToLongBits(x) ^ (Double.doubleToLongBits(x) >>> 32));
        hash = 79 * hash + (int) (Double.doubleToLongBits(y) ^ (Double.doubleToLongBits(y) >>> 32));
        hash = 79 * hash + (int) (Double.doubleToLongBits(z) ^ (Double.doubleToLongBits(z) >>> 32));
        return hash;
    }

    @Override
    public Vector clone() {
        try {
            // 与 paper-api 一致：走 Object.clone 保留运行期类型（BlockVector / 插件子类
            // 的 clone() 依赖这一语义；用 new Vector(...) 会退化成基类）。
            return (Vector) super.clone();
        } catch (final CloneNotSupportedException ex) {
            throw new Error(ex);
        }
    }

    /** 与 Paper 一致：{@code x,y,z}（逗号分隔，无花括号）。 */
    @Override
    public String toString() {
        return x + "," + y + "," + z;
    }

    // ---------------------------------------------------------------- 位置/坐标互转

    public org.bukkit.Location toLocation(final org.bukkit.World world) {
        return new org.bukkit.Location(world, x, y, z);
    }

    public org.bukkit.Location toLocation(final org.bukkit.World world, final float yaw, final float pitch) {
        return new org.bukkit.Location(world, x, y, z, yaw, pitch);
    }

    /** 转整数格点向量（真实实现：{@link BlockVector} 已是手写真实类）。 */
    public BlockVector toBlockVector() {
        return new BlockVector(this);
    }

    public org.joml.Vector3f toVector3f() {
        return new org.joml.Vector3f((float) x, (float) y, (float) z);
    }

    public org.joml.Vector3d toVector3d() {
        return new org.joml.Vector3d(x, y, z);
    }

    public org.joml.Vector3i toVector3i(final int roundingMode) {
        return new org.joml.Vector3i(x, y, z, roundingMode);
    }

    /** 与 Paper 一致：默认 {@link org.joml.RoundingMode#FLOOR}（mode=2）。 */
    public org.joml.Vector3i toVector3i() {
        return toVector3i(org.joml.RoundingMode.FLOOR);
    }

    // ---------------------------------------------------------------- 有限性/静态工具

    public void checkFinite() throws IllegalArgumentException {
        if (!Double.isFinite(x)) {
            throw new IllegalArgumentException("x not finite");
        }
        if (!Double.isFinite(y)) {
            throw new IllegalArgumentException("y not finite");
        }
        if (!Double.isFinite(z)) {
            throw new IllegalArgumentException("z not finite");
        }
    }

    public static double getEpsilon() {
        return EPSILON;
    }

    public static Vector getMinimum(final Vector v1, final Vector v2) {
        return new Vector(Math.min(v1.x, v2.x), Math.min(v1.y, v2.y), Math.min(v1.z, v2.z));
    }

    public static Vector getMaximum(final Vector v1, final Vector v2) {
        return new Vector(Math.max(v1.x, v2.x), Math.max(v1.y, v2.y), Math.max(v1.z, v2.z));
    }

    /** 分量 ∈ [0, 1) 的随机向量。 */
    public static Vector getRandom() {
        return new Vector(random.nextDouble(), random.nextDouble(), random.nextDouble());
    }

    public static Vector fromJOML(final org.joml.Vector3f vec) {
        return new Vector(vec.x, vec.y, vec.z);
    }

    public static Vector fromJOML(final org.joml.Vector3d vec) {
        return new Vector(vec.x, vec.y, vec.z);
    }

    public static Vector fromJOML(final org.joml.Vector3i vec) {
        return new Vector(vec.x, vec.y, vec.z);
    }

    public static Vector fromJOML(final org.joml.Vector3fc vec) {
        return new Vector(vec.x(), vec.y(), vec.z());
    }

    public static Vector fromJOML(final org.joml.Vector3dc vec) {
        return new Vector(vec.x(), vec.y(), vec.z());
    }

    public static Vector fromJOML(final org.joml.Vector3ic vec) {
        return new Vector(vec.x(), vec.y(), vec.z());
    }

    // ---------------------------------------------------------------- 序列化

    @Override
    public Map<String, Object> serialize() {
        final Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("x", Double.valueOf(x));
        result.put("y", Double.valueOf(y));
        result.put("z", Double.valueOf(z));
        return result;
    }

    /** 与 Paper 一致：缺失键按 0.0（数值按 Number 读取，比 Paper 的强转 Double 更宽容）。 */
    public static Vector deserialize(final Map<String, Object> args) {
        if (args == null) {
            throw new IllegalArgumentException("Cannot deserialize null map");
        }
        return new Vector(num(args.get("x")), num(args.get("y")), num(args.get("z")));
    }

    private static double num(final Object value) {
        return (value instanceof Number) ? ((Number) value).doubleValue() : 0.0d;
    }
}
