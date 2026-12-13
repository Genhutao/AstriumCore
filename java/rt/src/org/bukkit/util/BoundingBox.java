package org.bukkit.util;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 轴对齐包围盒（AABB）——<b>真实实现</b>，取代生成器的 {@code BoundingBox} 壳
 * （生成壳 57 个方法全部 {@code throw UOE("stub")}）。
 *
 * <p>全部为纯几何运算：坐标读入 / 写出、扩张（expand）、并集（union）、交集
 * （intersection）、包含（contains）、重叠（overlaps）、平移（shift）、序列化，
 * 以及 slab 法射线检测 {@link #rayTrace(Vector, Vector, double)}（返回真实的
 * {@link org.bukkit.util.RayTraceResult}）。没有任何数据依赖，A 类直接真实实现。
 *
 * <p>语义对齐 Paper API {@code org.bukkit.util.BoundingBox}：
 * <ul>
 *   <li>{@code contains} 的 min 端为闭区间、max 端为开区间（与 Bukkit 一致）；</li>
 *   <li>{@code intersects}/{@code overlaps} 要求体积>0 的交叠（贴面不算）；</li>
 *   <li>{@code intersection} 无交叠时返回 {@code null}。</li>
 * </ul>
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

    /** 由两个顶点构造（自动取 min/max 端点）。 */
    public static org.bukkit.util.BoundingBox of(final org.bukkit.util.Vector p0,
                                                final org.bukkit.util.Vector p1) {
        Objects.requireNonNull(p0, "min");
        Objects.requireNonNull(p1, "max");
        return new BoundingBox().resize(
                Math.min(p0.getX(), p1.getX()), Math.min(p0.getY(), p1.getY()),
                Math.min(p0.getZ(), p1.getZ()),
                Math.max(p0.getX(), p1.getX()), Math.max(p0.getY(), p1.getY()),
                Math.max(p0.getZ(), p1.getZ()));
    }

    /** 由两个位置构造（世界不同非法）。 */
    public static org.bukkit.util.BoundingBox of(final org.bukkit.Location p0,
                                                final org.bukkit.Location p1) {
        Objects.requireNonNull(p0, "min");
        Objects.requireNonNull(p1, "max");
        if (p0.getWorld() != null && p1.getWorld() != null && p0.getWorld() != p1.getWorld()) {
            throw new IllegalArgumentException("Locations must be in the same world");
        }
        return of(new Vector(p0.getX(), p0.getY(), p0.getZ()),
                new Vector(p1.getX(), p1.getY(), p1.getZ()));
    }

    /** 由两个方块构造（取方块<em>整格</em>范围）。 */
    public static org.bukkit.util.BoundingBox of(final org.bukkit.block.Block p0,
                                                final org.bukkit.block.Block p1) {
        Objects.requireNonNull(p0, "min");
        Objects.requireNonNull(p1, "max");
        return new BoundingBox().resize(
                Math.min(p0.getX(), p1.getX()), Math.min(p0.getY(), p1.getY()),
                Math.min(p0.getZ(), p1.getZ()),
                Math.max(p0.getX(), p1.getX()) + 1.0d,
                Math.max(p0.getY(), p1.getY()) + 1.0d,
                Math.max(p0.getZ(), p1.getZ()) + 1.0d);
    }

    /** 单个方块整格范围。 */
    public static org.bukkit.util.BoundingBox of(final org.bukkit.block.Block p0) {
        Objects.requireNonNull(p0, "block");
        return new BoundingBox().resize(p0.getX(), p0.getY(), p0.getZ(),
                p0.getX() + 1.0d, p0.getY() + 1.0d, p0.getZ() + 1.0d);
    }

    /** 中心 + 三个方向半长。 */
    public static org.bukkit.util.BoundingBox of(final org.bukkit.util.Vector p0,
                                                final double p1, final double p2, final double p3) {
        Objects.requireNonNull(p0, "center");
        return new BoundingBox().resize(
                p0.getX() - p1, p0.getY() - p2, p0.getZ() - p3,
                p0.getX() + p1, p0.getY() + p2, p0.getZ() + p3);
    }

    /** 中心（Location）+ 三个方向半长。 */
    public static org.bukkit.util.BoundingBox of(final org.bukkit.Location p0,
                                                final double p1, final double p2, final double p3) {
        Objects.requireNonNull(p0, "center");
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
        return (minX + maxX) * 0.5d;
    }

    public double getCenterY() {
        return (minY + maxY) * 0.5d;
    }

    public double getCenterZ() {
        return (minZ + maxZ) * 0.5d;
    }

    public org.bukkit.util.Vector getCenter() {
        return new Vector(getCenterX(), getCenterY(), getCenterZ());
    }

    /** 从另一个盒子拷贝端点（返回 this）。 */
    public org.bukkit.util.BoundingBox copy(final org.bukkit.util.BoundingBox p0) {
        Objects.requireNonNull(p0, "other");
        return resize(p0.minX, p0.minY, p0.minZ, p0.maxX, p0.maxY, p0.maxZ);
    }

    // ---------------------------------------------------------------- expand

    /** 以 (x,y,z) 为中心，各轴分别向外扩张 dx/dy/dz。 */
    public org.bukkit.util.BoundingBox expand(final double p0, final double p1, final double p2,
                                              final double p3, final double p4, final double p5) {
        return resize(p0 - p3, p1 - p4, p2 - p5, p0 + p3, p1 + p4, p2 + p5);
    }

    /** 以当前中心为原点各轴扩张给定半长。 */
    public org.bukkit.util.BoundingBox expand(final double p0, final double p1, final double p2) {
        return expand(getCenterX(), getCenterY(), getCenterZ(), p0, p1, p2);
    }

    /** 以当前中心为原点各轴等量扩张。 */
    public org.bukkit.util.BoundingBox expand(final org.bukkit.util.Vector p0) {
        Objects.requireNonNull(p0, "direction");
        return expand(p0.getX(), p0.getY(), p0.getZ());
    }

    /** 各轴等量扩张（中心不动）。 */
    public org.bukkit.util.BoundingBox expand(final double p0) {
        return expand(p0, p0, p0, p0, p0, p0);
    }

    /** 以 (x,y,z) 为中心各轴等量扩张。 */
    public org.bukkit.util.BoundingBox expand(final double p0, final double p1, final double p2,
                                              final double p3) {
        return expand(p0, p1, p2, p3, p3, p3);
    }

    /** 以当前中心为原点、按方向向量各轴扩张。 */
    public org.bukkit.util.BoundingBox expand(final org.bukkit.util.Vector p0, final double p1) {
        Objects.requireNonNull(p0, "direction");
        return expand(p0.getX(), p0.getY(), p0.getZ(), p1, p1, p1);
    }

    /** 沿方块朝向扩张（BlockFace 的 (modX,modY,modZ) × 量）。 */
    public org.bukkit.util.BoundingBox expand(final org.bukkit.block.BlockFace p0, final double p1) {
        Objects.requireNonNull(p0, "face");
        final int[] mod = blockFaceMod(p0);
        return expand(mod[0] * p1, mod[1] * p1, mod[2] * p1);
    }

    /**
     * 沿方向扩张：负分量只动 min 端、正分量只动 max 端（与 Bukkit 一致）。
     */
    public org.bukkit.util.BoundingBox expandDirectional(final double p0, final double p1,
                                                         final double p2) {
        return resize(minX + Math.min(p0, 0.0d), minY + Math.min(p1, 0.0d),
                minZ + Math.min(p2, 0.0d),
                maxX + Math.max(p0, 0.0d), maxY + Math.max(p1, 0.0d),
                maxZ + Math.max(p2, 0.0d));
    }

    public org.bukkit.util.BoundingBox expandDirectional(final org.bukkit.util.Vector p0) {
        Objects.requireNonNull(p0, "direction");
        return expandDirectional(p0.getX(), p0.getY(), p0.getZ());
    }

    // ---------------------------------------------------------------- union / intersection

    /** 并入一个点。 */
    public org.bukkit.util.BoundingBox union(final double p0, final double p1, final double p2) {
        return resize(Math.min(minX, p0), Math.min(minY, p1), Math.min(minZ, p2),
                Math.max(maxX, p0), Math.max(maxY, p1), Math.max(maxZ, p2));
    }

    public org.bukkit.util.BoundingBox union(final org.bukkit.util.Vector p0) {
        Objects.requireNonNull(p0, "position");
        return union(p0.getX(), p0.getY(), p0.getZ());
    }

    public org.bukkit.util.BoundingBox union(final org.bukkit.Location p0) {
        Objects.requireNonNull(p0, "position");
        return union(p0.getX(), p0.getY(), p0.getZ());
    }

    public org.bukkit.util.BoundingBox union(final org.bukkit.util.BoundingBox p0) {
        Objects.requireNonNull(p0, "other");
        return resize(Math.min(minX, p0.minX), Math.min(minY, p0.minY), Math.min(minZ, p0.minZ),
                Math.max(maxX, p0.maxX), Math.max(maxY, p0.maxY), Math.max(maxZ, p0.maxZ));
    }

    /** 交集；无交叠返回 {@code null}（Bukkit 语义）。 */
    public org.bukkit.util.BoundingBox intersection(final org.bukkit.util.BoundingBox p0) {
        Objects.requireNonNull(p0, "other");
        final double nMinX = Math.max(minX, p0.minX);
        final double nMinY = Math.max(minY, p0.minY);
        final double nMinZ = Math.max(minZ, p0.minZ);
        final double nMaxX = Math.min(maxX, p0.maxX);
        final double nMaxY = Math.min(maxY, p0.maxY);
        final double nMaxZ = Math.min(maxZ, p0.maxZ);
        if (nMinX >= nMaxX || nMinY >= nMaxY || nMinZ >= nMaxZ) {
            return null;
        }
        return resize(nMinX, nMinY, nMinZ, nMaxX, nMaxY, nMaxZ);
    }

    // ---------------------------------------------------------------- shift

    public org.bukkit.util.BoundingBox shift(final double p0, final double p1, final double p2) {
        return resize(minX + p0, minY + p1, minZ + p2,
                maxX + p0, maxY + p1, maxZ + p2);
    }

    public org.bukkit.util.BoundingBox shift(final org.bukkit.util.Vector p0) {
        Objects.requireNonNull(p0, "shift");
        return shift(p0.getX(), p0.getY(), p0.getZ());
    }

    public org.bukkit.util.BoundingBox shift(final org.bukkit.Location p0) {
        Objects.requireNonNull(p0, "shift");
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
        if (p0 == null) {
            return false;
        }
        return overlaps(p0.minX, p0.minY, p0.minZ, p0.maxX, p0.maxY, p0.maxZ);
    }

    /** 两向量围成的盒子与本盒是否有交叠。 */
    public boolean overlaps(final org.bukkit.util.Vector p0, final org.bukkit.util.Vector p1) {
        Objects.requireNonNull(p0, "min");
        Objects.requireNonNull(p1, "max");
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
        Objects.requireNonNull(p0, "position");
        return contains(p0.getX(), p0.getY(), p0.getZ());
    }

    private boolean contains(final double p0, final double p1, final double p2,
                             final double p3, final double p4, final double p5) {
        return minX <= p0 && maxX >= p3
                && minY <= p1 && maxY >= p4
                && minZ <= p2 && maxZ >= p5;
    }

    public boolean contains(final org.bukkit.util.BoundingBox p0) {
        if (p0 == null) {
            return false;
        }
        return contains(p0.minX, p0.minY, p0.minZ, p0.maxX, p0.maxY, p0.maxZ);
    }

    public boolean contains(final org.bukkit.util.Vector p0, final org.bukkit.util.Vector p1) {
        Objects.requireNonNull(p0, "min");
        Objects.requireNonNull(p1, "max");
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
        int hash = 7;
        hash = 79 * hash + Double.hashCode(minX);
        hash = 79 * hash + Double.hashCode(minY);
        hash = 79 * hash + Double.hashCode(minZ);
        hash = 79 * hash + Double.hashCode(maxX);
        hash = 79 * hash + Double.hashCode(maxY);
        hash = 79 * hash + Double.hashCode(maxZ);
        return hash;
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
        return "BoundingBox{minX=" + minX + ", minY=" + minY + ", minZ=" + minZ
                + ", maxX=" + maxX + ", maxY=" + maxY + ", maxZ=" + maxZ + "}";
    }

    @Override
    public org.bukkit.util.BoundingBox clone() {
        return new BoundingBox().resize(minX, minY, minZ, maxX, maxY, maxZ);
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

    /** 反序列化（缺失/非数字字段按 0.0，Bukkit 配置容错语义）。 */
    public static org.bukkit.util.BoundingBox deserialize(final Map<String, Object> p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("args == null");
        }
        final BoundingBox box = new BoundingBox();
        return box.resize(numOf(p0.get("minX")), numOf(p0.get("minY")), numOf(p0.get("minZ")),
                numOf(p0.get("maxX")), numOf(p0.get("maxY")), numOf(p0.get("maxZ")));
    }

    private static double numOf(final Object value) {
        return value instanceof Number ? ((Number) value).doubleValue() : 0.0d;
    }

    /**
     * BlockFace → (modX,modY,modZ)：直接取 {@link org.bukkit.block.BlockFace} 的真实冻结偏移
     * （该枚举已是手写真实实现，对角位 = 两基向量相加，可为 ±2）。
     */
    private static int[] blockFaceMod(final org.bukkit.block.BlockFace face) {
        return new int[] {face.getModX(), face.getModY(), face.getModZ()};
    }
}
