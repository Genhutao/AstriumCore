package org.bukkit.util;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 轴对齐包围盒。单点包含测试在最小端闭合、最大端开放。
 * 盒子只在边界相触时不重叠，此时求交会抛出 IllegalArgumentException。
 */
public class BoundingBox implements Cloneable,
        org.bukkit.configuration.serialization.ConfigurationSerializable {

    private double minX = 0.0d;
    private double minY = 0.0d;
    private double minZ = 0.0d;
    private double maxX = 0.0d;
    private double maxY = 0.0d;
    private double maxZ = 0.0d;

    /** 全零盒子（Bukkit 历史遗留无参构造，语义即六个 0）。 */
    public BoundingBox() {
    }

    // ---------------------------------------------------------------- of(...)

    public static BoundingBox of(Vector first, Vector second) {
        require(first, "Corner1");
        require(second, "Corner2");
        return new BoundingBox(first.getX(), first.getY(), first.getZ(),
                second.getX(), second.getY(), second.getZ());
    }

    public static BoundingBox of(org.bukkit.Location first, org.bukkit.Location second) {
        require(first, "Corner1");
        require(second, "Corner2");
        if (!Objects.equals(first.getWorld(), second.getWorld())) {
            throw new IllegalArgumentException("Locations from different worlds!");
        }
        return new BoundingBox(first.getX(), first.getY(), first.getZ(),
                second.getX(), second.getY(), second.getZ());
    }

    public static BoundingBox of(org.bukkit.block.Block first, org.bukkit.block.Block second) {
        require(first, "Corner1");
        require(second, "Corner2");
        if (!Objects.equals(first.getWorld(), second.getWorld())) {
            throw new IllegalArgumentException("Blocks from different worlds!");
        }
        int x = first.getX(), y = first.getY(), z = first.getZ();
        int u = second.getX(), v = second.getY(), w = second.getZ();
        return new BoundingBox(Math.min(x, u), Math.min(y, v), Math.min(z, w),
                Math.max(x, u) + 1, Math.max(y, v) + 1, Math.max(z, w) + 1);
    }

    public static org.bukkit.util.BoundingBox of(final org.bukkit.block.Block p0) {
        require(p0, "Block");
        return new BoundingBox().resize(p0.getX(), p0.getY(), p0.getZ(),
                p0.getX() + 1, p0.getY() + 1, p0.getZ() + 1);
    }

    /** 中心 + 三个方向半长。 */
    public static org.bukkit.util.BoundingBox of(final org.bukkit.util.Vector p0,
                                                final double p1, final double p2, final double p3) {
        require(p0, "Center");
        return new BoundingBox().resize(
                p0.getX() - p1, p0.getY() - p2, p0.getZ() - p3,
                p0.getX() + p1, p0.getY() + p2, p0.getZ() + p3);
    }

    /** 中心（Location）+ 三个方向半长。 */
    public static org.bukkit.util.BoundingBox of(final org.bukkit.Location p0,
                                                final double p1, final double p2, final double p3) {
        require(p0, "Center");
        return new BoundingBox().resize(
                p0.getX() - p1, p0.getY() - p2, p0.getZ() - p3,
                p0.getX() + p1, p0.getY() + p2, p0.getZ() + p3);
    }

    // ---------------------------------------------------------------- 端点

    /**
     * 以六个端点构造（语义与 paper-api 一致：有限性校验 + min/max 归一化）。
     *
     * <p>paper-api 公开构造器 {@code BoundingBox(double,double,double,double,double,double)}：
     * 这里走同一条 {@link #resize} 路径，避免 Java 插件 {@code new BoundingBox(...)} 触发
     * {@code NoSuchMethodError}。
     */
    public BoundingBox(final double x1, final double y1, final double z1,
                       final double x2, final double y2, final double z2) {
        resize(x1, y1, z1, x2, y2, z2);
    }

    /** 就地重设六个端点（paper-api 语义：校验有限性，并按 min/max 归一化）。 */
    public org.bukkit.util.BoundingBox resize(final double x1, final double y1, final double z1,
                                             final double x2, final double y2, final double z2) {
        NumberConversions.checkFinite(x1, "x1 not finite");
        NumberConversions.checkFinite(y1, "y1 not finite");
        NumberConversions.checkFinite(z1, "z1 not finite");
        NumberConversions.checkFinite(x2, "x2 not finite");
        NumberConversions.checkFinite(y2, "y2 not finite");
        NumberConversions.checkFinite(z2, "z2 not finite");
        this.minX = Math.min(x1, x2);
        this.minY = Math.min(y1, y2);
        this.minZ = Math.min(z1, z2);
        this.maxX = Math.max(x1, x2);
        this.maxY = Math.max(y1, y2);
        this.maxZ = Math.max(z1, z2);
        return this;
    }

    public double getMinX() {
        return minX;
    }

    public double getMinY() {
        return minY;
    }

    public double getMinZ() {
        return minZ;
    }

    public org.bukkit.util.Vector getMin() {
        return new Vector(minX, minY, minZ);
    }

    public double getMaxX() {
        return maxX;
    }

    public double getMaxY() {
        return maxY;
    }

    public double getMaxZ() {
        return maxZ;
    }

    public org.bukkit.util.Vector getMax() {
        return new Vector(maxX, maxY, maxZ);
    }

    public double getWidthX() {
        return maxX - minX;
    }

    public double getWidthZ() {
        return maxZ - minZ;
    }

    public double getHeight() {
        return maxY - minY;
    }

    public double getVolume() {
        return getWidthX() * getHeight() * getWidthZ();
    }

    public double getCenterX() {
        return minX + getWidthX() * 0.5d;
    }

    public double getCenterY() {
        return minY + getHeight() * 0.5d;
    }

    public double getCenterZ() {
        return minZ + getWidthZ() * 0.5d;
    }

    public org.bukkit.util.Vector getCenter() {
        return new Vector(getCenterX(), getCenterY(), getCenterZ());
    }

    /** 从另一个盒子拷贝端点（返回 this）。 */
    public org.bukkit.util.BoundingBox copy(final org.bukkit.util.BoundingBox p0) {
        require(p0, "Other bounding box");
        return resize(p0.getMinX(), p0.getMinY(), p0.getMinZ(), p0.getMaxX(), p0.getMaxY(), p0.getMaxZ());
    }

    // ---------------------------------------------------------------- expand

    /** 独立改变六个面的外延。过度收缩时在原中心或先遇到的对侧面收拢。 */
    public BoundingBox expand(double negativeX, double negativeY, double negativeZ,
                              double positiveX, double positiveY, double positiveZ) {
        if (negativeX == 0 && negativeY == 0 && negativeZ == 0
                && positiveX == 0 && positiveY == 0 && positiveZ == 0) return this;
        double x1 = minX - negativeX, x2 = maxX + positiveX;
        double y1 = minY - negativeY, y2 = maxY + positiveY;
        double z1 = minZ - negativeZ, z2 = maxZ + positiveZ;
        if (x1 > x2) x1 = x2 = collapse(x2, getCenterX(), x1);
        if (y1 > y2) y1 = y2 = collapse(y2, getCenterY(), y1);
        if (z1 > z2) z1 = z2 = collapse(z2, getCenterZ(), z1);
        return resize(x1, y1, z1, x2, y2, z2);
    }

    private static double collapse(double lower, double center, double upper) {
        return lower >= center ? lower : upper <= center ? upper : center;
    }

    public BoundingBox expand(double x, double y, double z) {
        return expand(x, y, z, x, y, z);
    }

    public BoundingBox expand(Vector amounts) {
        require(amounts, "Expansion");
        return expand(amounts.getX(), amounts.getY(), amounts.getZ());
    }

    public BoundingBox expand(double amount) {
        return expand(amount, amount, amount, amount, amount, amount);
    }

    /** 方向选面，距离的正负控制扩张或收缩。 */
    public BoundingBox expand(double x, double y, double z, double distance) {
        if (distance == 0 || (x == 0 && y == 0 && z == 0)) return this;
        return expand(x < 0 ? -x * distance : 0, y < 0 ? -y * distance : 0, z < 0 ? -z * distance : 0,
                x > 0 ? x * distance : 0, y > 0 ? y * distance : 0, z > 0 ? z * distance : 0);
    }

    public BoundingBox expand(Vector direction, double distance) {
        require(direction, "Direction");
        return expand(direction.getX(), direction.getY(), direction.getZ(), distance);
    }

    public BoundingBox expand(org.bukkit.block.BlockFace face, double distance) {
        require(face, "Block face");
        return face == org.bukkit.block.BlockFace.SELF ? this : expand(face.getDirection(), distance);
    }

    public BoundingBox expandDirectional(double x, double y, double z) {
        return expand(x, y, z, 1);
    }

    public BoundingBox expandDirectional(Vector displacement) {
        require(displacement, "Expansion");
        return expand(displacement, 1);
    }

    // ---------------------------------------------------------------- union / intersection

    /** 并入一个点。 */
    public org.bukkit.util.BoundingBox union(final double p0, final double p1, final double p2) {
        if (p0 >= minX && p0 <= maxX && p1 >= minY && p1 <= maxY && p2 >= minZ && p2 <= maxZ) return this;
        return resize(Math.min(minX, p0), Math.min(minY, p1), Math.min(minZ, p2),
                Math.max(maxX, p0), Math.max(maxY, p1), Math.max(maxZ, p2));
    }

    public org.bukkit.util.BoundingBox union(final org.bukkit.util.Vector p0) {
        require(p0, "Position");
        return union(p0.getX(), p0.getY(), p0.getZ());
    }

    public org.bukkit.util.BoundingBox union(final org.bukkit.Location p0) {
        require(p0, "Position");
        return union(p0.getX(), p0.getY(), p0.getZ());
    }

    public org.bukkit.util.BoundingBox union(final org.bukkit.util.BoundingBox p0) {
        require(p0, "Other bounding box");
        if (contains(p0)) return this;
        return resize(Math.min(minX, p0.minX), Math.min(minY, p0.minY), Math.min(minZ, p0.minZ),
                Math.max(maxX, p0.maxX), Math.max(maxY, p0.maxY), Math.max(maxZ, p0.maxZ));
    }

    public BoundingBox intersection(BoundingBox other) {
        if (!overlaps(other)) throw new IllegalArgumentException("The bounding boxes do not overlap!");
        return resize(Math.max(minX, other.minX), Math.max(minY, other.minY), Math.max(minZ, other.minZ),
                Math.min(maxX, other.maxX), Math.min(maxY, other.maxY), Math.min(maxZ, other.maxZ));
    }

    // ---------------------------------------------------------------- shift

    public org.bukkit.util.BoundingBox shift(final double p0, final double p1, final double p2) {
        if (p0 == 0 && p1 == 0 && p2 == 0) return this;
        return resize(minX + p0, minY + p1, minZ + p2,
                maxX + p0, maxY + p1, maxZ + p2);
    }

    public org.bukkit.util.BoundingBox shift(final org.bukkit.util.Vector p0) {
        require(p0, "Shift");
        return shift(p0.getX(), p0.getY(), p0.getZ());
    }

    public org.bukkit.util.BoundingBox shift(final org.bukkit.Location p0) {
        require(p0, "Shift");
        return shift(p0.getX(), p0.getY(), p0.getZ());
    }

    // ---------------------------------------------------------------- overlaps

    /** 与另一个盒子是否有正体积交叠（贴面不算）。 */
    private boolean overlaps(final double p0, final double p1, final double p2,
                             final double p3, final double p4, final double p5) {
        return minX < p3 && maxX > p0
                && minY < p4 && maxY > p1
                && minZ < p5 && maxZ > p2;
    }

    public boolean overlaps(final org.bukkit.util.BoundingBox p0) {
        require(p0, "Other bounding box");
        return overlaps(p0.minX, p0.minY, p0.minZ, p0.maxX, p0.maxY, p0.maxZ);
    }

    /** 两向量围成的盒子与本盒是否有交叠。 */
    public boolean overlaps(final org.bukkit.util.Vector p0, final org.bukkit.util.Vector p1) {
        require(p0, "Min");
        require(p1, "Max");
        return overlaps(Math.min(p0.getX(), p1.getX()), Math.min(p0.getY(), p1.getY()),
                Math.min(p0.getZ(), p1.getZ()),
                Math.max(p0.getX(), p1.getX()), Math.max(p0.getY(), p1.getY()),
                Math.max(p0.getZ(), p1.getZ()));
    }

    // ---------------------------------------------------------------- contains

    /** 点是否在盒内（min 闭、max 开）。 */
    public boolean contains(final double p0, final double p1, final double p2) {
        return p0 >= minX && p0 < maxX
                && p1 >= minY && p1 < maxY
                && p2 >= minZ && p2 < maxZ;
    }

    public boolean contains(final org.bukkit.util.Vector p0) {
        require(p0, "Position");
        return contains(p0.getX(), p0.getY(), p0.getZ());
    }

    private boolean contains(final double p0, final double p1, final double p2,
                             final double p3, final double p4, final double p5) {
        return minX <= p0 && maxX >= p3
                && minY <= p1 && maxY >= p4
                && minZ <= p2 && maxZ >= p5;
    }

    public boolean contains(final org.bukkit.util.BoundingBox p0) {
        require(p0, "Other bounding box");
        return contains(p0.minX, p0.minY, p0.minZ, p0.maxX, p0.maxY, p0.maxZ);
    }

    public boolean contains(final org.bukkit.util.Vector p0, final org.bukkit.util.Vector p1) {
        require(p0, "Min");
        require(p1, "Max");
        return contains(Math.min(p0.getX(), p1.getX()), Math.min(p0.getY(), p1.getY()),
                Math.min(p0.getZ(), p1.getZ()),
                Math.max(p0.getX(), p1.getX()), Math.max(p0.getY(), p1.getY()),
                Math.max(p0.getZ(), p1.getZ()));
    }

    // ---------------------------------------------------------------- rayTrace

    /**
     * 射线检测（slab 法，语义逐行对照 paper-api 字节码）。
     *
     * <p>{@link org.bukkit.util.RayTraceResult} 已是手写真实类，这里返回真实的命中位置
     * 与命中面（与 CraftBukkit 同一算法：先求三轴近/远交点并取 max(min)/min(max)）。
     *
     * @param p0 射线起点
     * @param p1 射线方向（会归一化；零向量非法）
     * @param p2 最大距离（&lt; 0 返回 null）
     * @return 命中结果；未命中返回 null
     */
    public org.bukkit.util.RayTraceResult rayTrace(final org.bukkit.util.Vector p0,
                                                   final org.bukkit.util.Vector p1,
                                                   final double p2) {
        com.google.common.base.Preconditions.checkArgument(p0 != null, "Start is null!");
        p0.checkFinite();
        com.google.common.base.Preconditions.checkArgument(p1 != null, "Direction is null!");
        p1.checkFinite();
        com.google.common.base.Preconditions.checkArgument(p1.lengthSquared() > 0,
                "Direction's magnitude is 0!");
        if (p2 < 0.0d) {
            return null;
        }

        final double startX = p0.getX();
        final double startY = p0.getY();
        final double startZ = p0.getZ();

        final org.bukkit.util.Vector direction = p1.clone().normalizeZeros().normalize();
        final double dirX = direction.getX();
        final double dirY = direction.getY();
        final double dirZ = direction.getZ();
        final double invDirX = 1.0d / dirX;
        final double invDirY = 1.0d / dirY;
        final double invDirZ = 1.0d / dirZ;

        double tNear;
        double tFar;
        org.bukkit.block.BlockFace tNearFace;
        org.bukkit.block.BlockFace tFarFace;

        if (dirX >= 0.0d) {
            tNear = (minX - startX) * invDirX;
            tFar = (maxX - startX) * invDirX;
            tNearFace = org.bukkit.block.BlockFace.WEST;
            tFarFace = org.bukkit.block.BlockFace.EAST;
        } else {
            tNear = (maxX - startX) * invDirX;
            tFar = (minX - startX) * invDirX;
            tNearFace = org.bukkit.block.BlockFace.EAST;
            tFarFace = org.bukkit.block.BlockFace.WEST;
        }

        final double tNearY;
        final double tFarY;
        final org.bukkit.block.BlockFace nearYFace;
        final org.bukkit.block.BlockFace farYFace;
        if (dirY >= 0.0d) {
            tNearY = (minY - startY) * invDirY;
            tFarY = (maxY - startY) * invDirY;
            nearYFace = org.bukkit.block.BlockFace.DOWN;
            farYFace = org.bukkit.block.BlockFace.UP;
        } else {
            tNearY = (maxY - startY) * invDirY;
            tFarY = (minY - startY) * invDirY;
            nearYFace = org.bukkit.block.BlockFace.UP;
            farYFace = org.bukkit.block.BlockFace.DOWN;
        }

        if (tNear > tFarY || tFar < tNearY) {
            return null;
        }
        if (tNearY > tNear) {
            tNear = tNearY;
            tNearFace = nearYFace;
        }
        if (tFarY < tFar) {
            tFar = tFarY;
            tFarFace = farYFace;
        }

        final double tNearZ;
        final double tFarZ;
        final org.bukkit.block.BlockFace nearZFace;
        final org.bukkit.block.BlockFace farZFace;
        if (dirZ >= 0.0d) {
            tNearZ = (minZ - startZ) * invDirZ;
            tFarZ = (maxZ - startZ) * invDirZ;
            nearZFace = org.bukkit.block.BlockFace.NORTH;
            farZFace = org.bukkit.block.BlockFace.SOUTH;
        } else {
            tNearZ = (maxZ - startZ) * invDirZ;
            tFarZ = (minZ - startZ) * invDirZ;
            nearZFace = org.bukkit.block.BlockFace.SOUTH;
            farZFace = org.bukkit.block.BlockFace.NORTH;
        }

        if (tNear > tFarZ || tFar < tNearZ) {
            return null;
        }
        if (tNearZ > tNear) {
            tNear = tNearZ;
            tNearFace = nearZFace;
        }
        if (tFarZ < tFar) {
            tFar = tFarZ;
            tFarFace = farZFace;
        }

        if (tFar < 0.0d) {
            return null;
        }
        if (tNear > p2) {
            return null;
        }

        final double distance;
        final org.bukkit.block.BlockFace face;
        if (tNear < 0.0d) {
            distance = tFar;
            face = tFarFace;
        } else {
            distance = tNear;
            face = tNearFace;
        }

        final org.bukkit.util.Vector hitPosition = direction.multiply(distance).add(p0);
        return new org.bukkit.util.RayTraceResult(hitPosition, face);
    }

    // ---------------------------------------------------------------- Object

    @Override
    public int hashCode() {
        int hash = 1;
        hash = 31 * hash + Double.hashCode(maxX);
        hash = 31 * hash + Double.hashCode(maxY);
        hash = 31 * hash + Double.hashCode(maxZ);
        hash = 31 * hash + Double.hashCode(minX);
        hash = 31 * hash + Double.hashCode(minY);
        return 31 * hash + Double.hashCode(minZ);
    }

    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof BoundingBox)) {
            return false;
        }
        final BoundingBox other = (BoundingBox) obj;
        return Double.compare(minX, other.minX) == 0
                && Double.compare(minY, other.minY) == 0
                && Double.compare(minZ, other.minZ) == 0
                && Double.compare(maxX, other.maxX) == 0
                && Double.compare(maxY, other.maxY) == 0
                && Double.compare(maxZ, other.maxZ) == 0;
    }

    @Override
    public String toString() {
        return "BoundingBox [minX=" + minX + ", minY=" + minY + ", minZ=" + minZ
                + ", maxX=" + maxX + ", maxY=" + maxY + ", maxZ=" + maxZ + "]";
    }

    @Override
    public org.bukkit.util.BoundingBox clone() {
        try {
            return (BoundingBox) super.clone();
        } catch (CloneNotSupportedException impossible) {
            throw new AssertionError(impossible);
        }
    }

    // ---------------------------------------------------------------- 序列化

    @Override
    public Map<String, Object> serialize() {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("minX", minX);
        result.put("minY", minY);
        result.put("minZ", minZ);
        result.put("maxX", maxX);
        result.put("maxY", maxY);
        result.put("maxZ", maxZ);
        return result;
    }

    public static BoundingBox deserialize(Map<String, Object> values) {
        return new BoundingBox(number(values, "minX"), number(values, "minY"), number(values, "minZ"),
                number(values, "maxX"), number(values, "maxY"), number(values, "maxZ"));
    }

    private static double number(Map<String, Object> values, String key) {
        return ((Number) values.getOrDefault(key, 0.0d)).doubleValue();
    }

    private static void require(Object value, String argument) {
        if (value == null) throw new IllegalArgumentException(argument + " is null!");
    }
}
