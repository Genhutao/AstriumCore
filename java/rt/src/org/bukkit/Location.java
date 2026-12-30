package org.bukkit;

/**
 * 三维坐标（真实实现，契约：{@code docs/contracts/bukkit-event-subset-v3.md}）。
 *
 * <p>取代生成器输出的 {@code Location} 壳（那个壳的构造器直接抛
 * {@link UnsupportedOperationException}，无法实例化）。公开签名与真实 Bukkit
 * 保持一致：{@link #getX()} 返回 {@code double}，{@link #getBlockX()} 返回
 * {@code int}，避免插件二进制不兼容。
 *
 * <p><b>限制</b>：{@link World} 仍是生成的大接口（宿主未提供实现），因此
 * {@link #getWorld()} 允许返回 {@code null}；坐标运算本身不依赖世界对象。
 */
public class Location implements Cloneable, org.bukkit.configuration.serialization.ConfigurationSerializable,
        io.papermc.paper.math.FinePosition {
    /** 配置反序列化：Number → double（缺失/非数字按 0.0，即 Bukkit 默认值语义）。 */
    private static double numOf(final Object value) {
        return (value instanceof Number) ? ((Number) value).doubleValue() : 0.0d;
    }


    private World world;
    private double x;
    private double y;
    private double z;
    private float yaw;
    private float pitch;

    /**
     * 以坐标构造（yaw/pitch 为 0）。
     *
     * @param world 所在世界，可为 {@code null}
     */
    public Location(World world, double x, double y, double z) {
        this(world, x, y, z, 0.0f, 0.0f);
    }

    /**
     * 以坐标与朝向构造。
     *
     * @param world 所在世界，可为 {@code null}
     */
    public Location(World world, double x, double y, double z, float yaw, float pitch) {
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.pitch = pitch;
    }

    /** 所在世界；可能为 {@code null}。 */
    public World getWorld() {
        return world;
    }

    public void setWorld(World world) {
        this.world = world;
    }

    public double getX() {
        return x;
    }

    public void setX(double x) {
        this.x = x;
    }

    public double getY() {
        return y;
    }

    public void setY(double y) {
        this.y = y;
    }

    public double getZ() {
        return z;
    }

    public void setZ(double z) {
        this.z = z;
    }

    public int getBlockX() {
        return (int) Math.floor(x);
    }

    public int getBlockY() {
        return (int) Math.floor(y);
    }

    public int getBlockZ() {
        return (int) Math.floor(z);
    }

    public float getYaw() {
        return yaw;
    }

    public void setYaw(float yaw) {
        this.yaw = yaw;
    }

    public float getPitch() {
        return pitch;
    }

    public void setPitch(float pitch) {
        this.pitch = pitch;
    }

    /** 加上偏移量并返回自身。 */
    public Location add(double x, double y, double z) {
        this.x += x;
        this.y += y;
        this.z += z;
        return this;
    }

    /** 减去偏移量并返回自身。 */
    public Location subtract(double x, double y, double z) {
        this.x -= x;
        this.y -= y;
        this.z -= z;
        return this;
    }

    /** 各分量乘以 {@code m} 并返回自身。 */
    public Location multiply(double m) {
        this.x *= m;
        this.y *= m;
        this.z *= m;
        return this;
    }

    /** 归零并返回自身。 */
    public Location zero() {
        this.x = 0.0d;
        this.y = 0.0d;
        this.z = 0.0d;
        return this;
    }

    /** 到另一点的距离。 */
    public double distance(Location o) {
        return Math.sqrt(distanceSquared(o));
    }

    /** 到另一点的距离平方。 */
    public double distanceSquared(Location o) {
        if (o == null) {
            throw new IllegalArgumentException("Cannot measure distance to a null location");
        }
        if ((o.getWorld() == null) != (getWorld() == null)) {
            throw new IllegalArgumentException("Cannot measure distance to a null world");
        }
        if (o.getWorld() != null && o.getWorld() != getWorld()) {
            throw new IllegalArgumentException("Cannot measure distance between worlds");
        }
        return square(x - o.x) + square(y - o.y) + square(z - o.z);
    }

    private static double square(double d) {
        return d * d;
    }

    @Override
    public Location clone() {
        try {
            return (Location) super.clone();
        } catch (CloneNotSupportedException ex) {
            throw new AssertionError(ex);
        }
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof Location)) {
            return false;
        }
        Location other = (Location) obj;
        return Double.compare(x, other.x) == 0
                && Double.compare(y, other.y) == 0
                && Double.compare(z, other.z) == 0
                && Float.compare(yaw, other.yaw) == 0
                && Float.compare(pitch, other.pitch) == 0
                && (world == null ? other.world == null : world.equals(other.world));
    }

    @Override
    public int hashCode() {
        int hash = 3;
        hash = 19 * hash + (world != null ? world.hashCode() : 0);
        hash = 19 * hash + Double.hashCode(x);
        hash = 19 * hash + Double.hashCode(y);
        hash = 19 * hash + Double.hashCode(z);
        hash = 19 * hash + Float.hashCode(yaw);
        hash = 19 * hash + Float.hashCode(pitch);
        return hash;
    }

    @Override
    public String toString() {
        return "Location{world=" + (world == null ? "null" : world.getName())
                + ",x=" + x + ",y=" + y + ",z=" + z
                + ",pitch=" + pitch + ",yaw=" + yaw + "}";
    }









    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    public  boolean isWorldLoaded() {
        final World value = getWorld();
        return value != null && org.bukkit.Bukkit.getWorld(value.getUID()) == value;
    }
    public  org.bukkit.Chunk getChunk() {
        return requireWorld("getChunk").getChunkAt(getBlockX() >> 4, getBlockZ() >> 4);
    }
    public  org.bukkit.block.Block getBlock() {
        final World w = getWorld();
        if (w == null) {
            throw new IllegalStateException("Cannot get block for a null world");
        }
        return w.getBlockAt(getBlockX(), getBlockY(), getBlockZ());
    }
    /** 朝向单位向量（由 yaw/pitch 计算，与 Bukkit 公式一致）。 */
    public  org.bukkit.util.Vector getDirection() {
        final double yawRad = Math.toRadians(yaw);
        final double pitchRad = Math.toRadians(pitch);
        final double cosPitch = Math.cos(pitchRad);
        return new org.bukkit.util.Vector(
                -Math.sin(yawRad) * cosPitch,
                -Math.sin(pitchRad),
                Math.cos(yawRad) * cosPitch);
    }
    /** 由朝向向量反算 yaw/pitch（零向量非法）。 */
    public  org.bukkit.Location setDirection(org.bukkit.util.Vector p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("direction cannot be null");
        }
        if (p0.isZero()) {
            throw new IllegalArgumentException("direction cannot be the zero vector");
        }
        final double xz = Math.sqrt(p0.getX() * p0.getX() + p0.getZ() * p0.getZ());
        yaw = (float) Math.toDegrees(Math.atan2(-p0.getX(), p0.getZ()));
        pitch = (float) Math.toDegrees(Math.atan2(-p0.getY(), xz));
        return this;
    }
    public  org.bukkit.Location add(org.bukkit.Location p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("Cannot add Locations of differing worlds");
        }
        if (p0.getWorld() != null && p0.getWorld() != getWorld()) {
            throw new IllegalArgumentException("Cannot add Locations of differing worlds");
        }
        return add(p0.getX(), p0.getY(), p0.getZ());
    }
    public  org.bukkit.Location add(org.bukkit.util.Vector p0) {
        return add(p0.getX(), p0.getY(), p0.getZ());
    }
    public  org.bukkit.Location addRotation(float p0, float p1) {
        yaw += p0; pitch += p1; return this;
    }
    public  org.bukkit.Location addRotation(io.papermc.paper.math.Rotation p0) {
        throw new UnsupportedOperationException(
                "not implemented: Location.addRotation（缺 Rotation 实现）");
    }
    public  io.papermc.paper.math.Rotation getRotation() {
        throw new UnsupportedOperationException(
                "not implemented: Location.getRotation（缺 Rotation 实现）");
    }
    public  org.bukkit.Location subtract(org.bukkit.Location p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("Cannot subtract Locations of differing worlds");
        }
        if (p0.getWorld() != null && p0.getWorld() != getWorld()) {
            throw new IllegalArgumentException("Cannot subtract Locations of differing worlds");
        }
        return subtract(p0.getX(), p0.getY(), p0.getZ());
    }
    public  org.bukkit.Location subtract(org.bukkit.util.Vector p0) {
        return subtract(p0.getX(), p0.getY(), p0.getZ());
    }
    public  org.bukkit.Location subtractRotation(float p0, float p1) {
        yaw -= p0; pitch -= p1; return this;
    }
    public  org.bukkit.Location subtractRotation(io.papermc.paper.math.Rotation p0) {
        throw new UnsupportedOperationException(
                "not implemented: Location.subtractRotation（缺 Rotation 实现）");
    }
    public  double length() {
        return Math.sqrt(x * x + y * y + z * z);
    }
    public  double lengthSquared() {
        return x * x + y * y + z * z;
    }
    public  boolean isChunkLoaded() {
        return requireWorld("isChunkLoaded").isChunkLoaded(getBlockX() >> 4, getBlockZ() >> 4);
    }
    public  boolean isGenerated() {
        throw new UnsupportedOperationException(
                "not implemented: Location.isGenerated（缺区块生成状态数据源）");
    }
    public  org.bukkit.Location set(double p0, double p1, double p2) {
        setX(p0); setY(p1); setZ(p2); return this;
    }
    public  org.bukkit.Location setRotation(float p0, float p1) {
        setYaw(p0); setPitch(p1); return this;
    }
    public  org.bukkit.Location setRotation(io.papermc.paper.math.Rotation p0) {
        throw new UnsupportedOperationException(
                "not implemented: Location.setRotation（缺 Rotation 实现）");
    }
    public  org.bukkit.Location add(org.bukkit.Location p0, double p1, double p2, double p3) {
        if (p0 == null) {
            throw new IllegalArgumentException("Cannot add Locations of differing worlds");
        }
        if (p0.getWorld() != null && p0.getWorld() != getWorld()) {
            throw new IllegalArgumentException("Cannot add Locations of differing worlds");
        }
        return add(p0.getX() + p1, p0.getY() + p2, p0.getZ() + p3);
    }
    public  org.bukkit.Location subtract(org.bukkit.Location p0, double p1, double p2, double p3) {
        if (p0 == null) {
            throw new IllegalArgumentException("Cannot subtract Locations of differing worlds");
        }
        if (p0.getWorld() != null && p0.getWorld() != getWorld()) {
            throw new IllegalArgumentException("Cannot subtract Locations of differing worlds");
        }
        return subtract(p0.getX() + p1, p0.getY() + p2, p0.getZ() + p3);
    }
    public  org.bukkit.Location toBlockLocation() {
        setX(getBlockX()); setY(getBlockY()); setZ(getBlockZ()); return this;
    }
    public  long toBlockKey() {
        return org.bukkit.block.Block.getBlockKey(getBlockX(), getBlockY(), getBlockZ());
    }
    public  org.bukkit.Location toCenterLocation() {
        setX(getBlockX() + 0.5d); setY(getBlockY() + 0.5d); setZ(getBlockZ() + 0.5d); return this;
    }
    public  org.bukkit.Location toHighestLocation() {
        return toHighestLocation(org.bukkit.HeightMap.WORLD_SURFACE);
    }
    public  org.bukkit.Location toHighestLocation(org.bukkit.HeightMap p0) {
        // Bukkit 语义（javap 逐字节核对 paper-api）：clone 后 setY(world.getHighestBlockYAt(this, map))
        final org.bukkit.World w = getWorld();
        if (w == null) {
            throw new IllegalStateException("Cannot get highest location for a null world");
        }
        final org.bukkit.Location copy = clone();
        copy.setY((double) w.getHighestBlockYAt(this, p0));
        return copy;
    }
    public  boolean createExplosion(float p0) {
        throw new UnsupportedOperationException(
                "not implemented: Location.createExplosion（缺爆炸系统实现：native 无爆炸/方块破坏结算）");
    }
    public  boolean createExplosion(float p0, boolean p1) {
        throw new UnsupportedOperationException(
                "not implemented: Location.createExplosion（缺爆炸系统实现：native 无爆炸/方块破坏结算）");
    }
    public  boolean createExplosion(float p0, boolean p1, boolean p2) {
        throw new UnsupportedOperationException(
                "not implemented: Location.createExplosion（缺爆炸系统实现：native 无爆炸/方块破坏结算）");
    }
    public  boolean createExplosion(org.bukkit.entity.Entity p0, float p1) {
        throw new UnsupportedOperationException(
                "not implemented: Location.createExplosion（缺爆炸系统实现：native 无爆炸/方块破坏结算）");
    }
    public  boolean createExplosion(org.bukkit.entity.Entity p0, float p1, boolean p2) {
        throw new UnsupportedOperationException(
                "not implemented: Location.createExplosion（缺爆炸系统实现：native 无爆炸/方块破坏结算）");
    }
    public  boolean createExplosion(org.bukkit.entity.Entity p0, float p1, boolean p2, boolean p3) {
        throw new UnsupportedOperationException(
                "not implemented: Location.createExplosion（缺爆炸系统实现：native 无爆炸/方块破坏结算）");
    }
    public  java.util.Collection<org.bukkit.entity.Entity> getNearbyEntities(double p0, double p1, double p2) {
        // 真实实现：委托 World 的活实体快照包围盒查询（C++ 实体池真实坐标）
        return requireWorld("getNearbyEntities").getNearbyEntities(this, p0, p1, p2);
    }
    public  java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(double p0) {
        return requireWorld("getNearbyLivingEntities").getNearbyLivingEntities(this, p0);
    }
    public  java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(double p0, double p1) {
        return requireWorld("getNearbyLivingEntities").getNearbyLivingEntities(this, p0, p1);
    }
    public  java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(double p0, double p1, double p2) {
        return requireWorld("getNearbyLivingEntities").getNearbyLivingEntities(this, p0, p1, p2);
    }
    public  java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(double p0, java.util.function.Predicate<? super org.bukkit.entity.LivingEntity> p1) {
        return requireWorld("getNearbyLivingEntities").getNearbyLivingEntities(this, p0, p1);
    }
    public  java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(double p0, double p1, java.util.function.Predicate<? super org.bukkit.entity.LivingEntity> p2) {
        return requireWorld("getNearbyLivingEntities").getNearbyLivingEntities(this, p0, p1, p2);
    }
    public  java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(double p0, double p1, double p2, java.util.function.Predicate<? super org.bukkit.entity.LivingEntity> p3) {
        return requireWorld("getNearbyLivingEntities").getNearbyLivingEntities(this, p0, p1, p2, p3);
    }
    public  java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(double p0) {
        return requireWorld("getNearbyPlayers").getNearbyPlayers(this, p0);
    }
    public  java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(double p0, double p1) {
        return requireWorld("getNearbyPlayers").getNearbyPlayers(this, p0, p1);
    }
    public  java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(double p0, double p1, double p2) {
        return requireWorld("getNearbyPlayers").getNearbyPlayers(this, p0, p1, p2);
    }
    public  java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(double p0, java.util.function.Predicate<? super org.bukkit.entity.Player> p1) {
        return requireWorld("getNearbyPlayers").getNearbyPlayers(this, p0, p1);
    }
    public  java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(double p0, double p1, java.util.function.Predicate<? super org.bukkit.entity.Player> p2) {
        return requireWorld("getNearbyPlayers").getNearbyPlayers(this, p0, p1, p2);
    }
    public  java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(double p0, double p1, double p2, java.util.function.Predicate<? super org.bukkit.entity.Player> p3) {
        return requireWorld("getNearbyPlayers").getNearbyPlayers(this, p0, p1, p2, p3);
    }
    public  <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, double p1) {
        return requireWorld("getNearbyEntitiesByType").getNearbyEntitiesByType(p0, this, p1);
    }
    public  <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, double p1, double p2) {
        return requireWorld("getNearbyEntitiesByType").getNearbyEntitiesByType(p0, this, p1, p2);
    }
    public  <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, double p1, double p2, double p3) {
        return requireWorld("getNearbyEntitiesByType").getNearbyEntitiesByType(p0, this, p1, p2, p3);
    }
    public  <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, double p1, java.util.function.Predicate<? super T> p2) {
        return requireWorld("getNearbyEntitiesByType").getNearbyEntitiesByType(p0, this, p1, p2);
    }
    public  <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, double p1, double p2, java.util.function.Predicate<? super T> p3) {
        return requireWorld("getNearbyEntitiesByType").getNearbyEntitiesByType(p0, this, p1, p2, p3);
    }
    public  <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, double p1, double p2, double p3, java.util.function.Predicate<? super T> p4) {
        return requireWorld("getNearbyEntitiesByType").getNearbyEntitiesByType(p0, this, p1, p2, p3, p4);
    }

    /** 需要世界上下文的查询：world=null 时按 Bukkit 语义抛 IllegalStateException。 */
    private World requireWorld(final String method) {
        final World w = getWorld();
        if (w == null) {
            throw new IllegalStateException("Cannot " + method + " with a null world");
        }
        return w;
    }

    public  org.bukkit.util.Vector toVector() {
        return new org.bukkit.util.Vector(x, y, z);
    }
    public  void checkFinite() throws java.lang.IllegalArgumentException {
        if (!isFinite()) {
            throw new IllegalArgumentException("Location is not finite: " + this);
        }
    }
    public static  int locToBlock(double p0) {
        return (int) Math.floor(p0);
    }
    public  java.util.Map<java.lang.String, java.lang.Object> serialize() {
        final java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        if (world != null) {
            result.put("world", world.getName());
        }
        result.put("x", x);
        result.put("y", y);
        result.put("z", z);
        result.put("pitch", pitch);
        result.put("yaw", yaw);
        return result;
    }
    public static  org.bukkit.Location deserialize(java.util.Map<java.lang.String, java.lang.Object> p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("args == null");
        }
        final Object rawWorld = p0.get("world");
        final String worldName = (rawWorld instanceof String) ? (String) rawWorld : null;
        World w = null;
        final com.mcchajian.rt.bukkit.McWorld mw = com.mcchajian.rt.bukkit.BukkitBridge.world();
        if (mw != null && (worldName == null || worldName.equals(mw.getName()))) {
            w = mw;
        }
        final double dx = numOf(p0.get("x"));
        final double dy = numOf(p0.get("y"));
        final double dz = numOf(p0.get("z"));
        final float yaw = (float) numOf(p0.get("yaw"));
        final float pitch = (float) numOf(p0.get("pitch"));
        return new Location(w, dx, dy, dz, yaw, pitch);
    }
    public static  float normalizeYaw(float p0) {
        float yaw = p0 % 360.0f;
        if (yaw >= 180.0f) {
            yaw -= 360.0f;
        } else if (yaw < -180.0f) {
            yaw += 360.0f;
        }
        return yaw;
    }
    public static  float normalizePitch(float p0) {
        if (p0 > 90.0f) {
            return 90.0f;
        } else if (p0 < -90.0f) {
            return -90.0f;
        }
        return p0;
    }
    public  double x() {
        return x;
    }
    public  double y() {
        return y;
    }
    public  double z() {
        return z;
    }
    public  boolean isFinite() {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }
    public  org.bukkit.Location toLocation(org.bukkit.World p0) {
        return new Location(p0, x, y, z, yaw, pitch);
    }

}
