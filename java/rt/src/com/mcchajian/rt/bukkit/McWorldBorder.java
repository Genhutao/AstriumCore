package com.mcchajian.rt.bukkit;

import java.io.IOException;
import java.nio.file.Path;

/**
 * P1-14：{@link org.bukkit.WorldBorder} 的<b>真实实现</b>（取代 {@code McWorld.getWorldBorder}
 * 的 UOE，以及 {@code createWorldBorder} 缺子系统）。
 *
 * <p>契约来源（逐字节实测，不是自洽猜测）：
 * <ul>
 *   <li>包 ID：774（MC 1.21.11）PLAY clientbound 注册表实测 ——
 *       {@code initialize_border=0x2A}、{@code set_border_center=0x56}、
 *       {@code set_border_lerp_size=0x57}、{@code set_border_size=0x58}、
 *       {@code set_border_warning_delay=0x59}、
 *       {@code set_border_warning_distance=0x5A}
 *       （{@code build/tmp/world-border/border774.txt}，由真实
 *       {@code Clientbound*Packet.STREAM_CODEC} 编码得到）；</li>
 *   <li>payload 布局：真实 codec 反汇编逐字段确认（{@link Wire} 的注释与
 *       {@code build/tmp/world-border/BorderCodecCompare.java} 的逐字节对拍）。</li>
 * </ul>
 *
 * <p><b>状态权威在 Java（本类字段）</b>：每次写操作先更新状态，再按 vanilla
 * {@code BorderChangeListener} 的同一语义广播对应包（客户端渲染与
 * {@code getSize()/getCenter()} 读同一份状态）。{@code damagePerBlock/safeZone}
 * 是服务端伤害规则，vanilla 不向客户端同步（无对应包），只改本类字段。
 *
 * <p><b>lerp 时钟</b>：vanilla 用 game tick 推进 {@code MovingBorderExtent}；本实现用
 * 宿主 Java tick 序号（{@code McScheduler#getCurrentTick()}，每 tick 由
 * {@code Bootstrap.onTick} 推进，volatile 读）作为同一时钟，因此
 * {@code getSize()/getLerpTime()} 与客户端动画、与 vanilla 语义一致（不是墙上时间近似）。
 *
 * <p><b>初始边界</b>：真实连接进 PLAY 后的首个 Java tick 由 {@link #joinSyncTick()}
 * 广播一次 {@code InitializeBorder}（无连接时 {@code sendPlayPacket} 写出 0 字节、
 * 零网络流量；写出成功后不再重复）。边界后续变更由各 setter 广播。
 * 逐连接（多玩家）的 initialize 需要 C++ 玩家进服 upcall（{@code PlayerRegistry.onJoin}
 * 的 native 接线，属 native 写域），本类已提供 {@link #sendInitialTo(int)} 供其一行接入。
 *
 * <p><b>持久化</b>：构造时读真实存档 —— 1.21.11 的
 * {@code <world>/data/world_border.dat}（SavedData，键 {@code center_x/size/...}），
 * 回退到旧版 {@code level.dat} 的 {@code Data.Border*} 键；两者都没有时用 vanilla
 * {@code WorldBorder.Settings.DEFAULT}（实测值，见 {@link #DEFAULT_SIZE}）。
 * {@link #save()} 在存盘检查点写入实时边长与剩余 tick；setter 和 tick 路径不访问磁盘。
 *
 * <p><b>性能</b>：热路径 = 状态更新 + 一次 payload 组装 + 1 次
 * {@code NativeBridge.sendPlayPacket}（无反射、无日志、无阻塞等待）；{@code InitializeBorder}
 * 的 payload 按状态缓存（连接出现前每 tick 的重试不重复组装/分配）。
 */
public final class McWorldBorder implements org.bukkit.WorldBorder {

    // ==================================================================
    //  774 clientbound 包 ID（真实注册表实测；不含长度前缀）
    // ==================================================================

    /** {@code clientbound/minecraft:initialize_border}（774）。 */
    public static final int PACKET_INITIALIZE_BORDER = 0x2A;
    /** {@code clientbound/minecraft:set_border_center}（774）。 */
    public static final int PACKET_SET_BORDER_CENTER = 0x56;
    /** {@code clientbound/minecraft:set_border_lerp_size}（774）。 */
    public static final int PACKET_SET_BORDER_LERP_SIZE = 0x57;
    /** {@code clientbound/minecraft:set_border_size}（774）。 */
    public static final int PACKET_SET_BORDER_SIZE = 0x58;
    /** {@code clientbound/minecraft:set_border_warning_delay}（774，值 = 警告时间 tick）。 */
    public static final int PACKET_SET_BORDER_WARNING_DELAY = 0x59;
    /** {@code clientbound/minecraft:set_border_warning_distance}（774，值 = 警告距离块）。 */
    public static final int PACKET_SET_BORDER_WARNING_DISTANCE = 0x5A;

    // ==================================================================
    //  vanilla 默认值（真实 codec/反汇编实测，不是估猜）
    //
    //  数据源：net.minecraft.world.level.border.WorldBorder$Settings.DEFAULT 的
    //  <clinit>（center 0/0, damagePerBlock 0.2, safeZone 5.0, warningBlocks 5,
    //  warningTime 300, size 5.9999968E7, lerpTime 0, lerpTarget 0）+ 服务器世界存档
    //  _testserver/world/data/world_border.dat 的实际内容（与本类默认逐项一致）。
    //  注意：任务书写的"默认 size=29999984"实为 MAX_CENTER_COORDINATE/默认
    //  absoluteMaxSize；真实默认 size 是 5.9999968E7（WbDefaults 探针 + codec 对拍）。
    // ==================================================================

    /** 默认边长（= 最大边长；vanilla {@code WorldBorder.MAX_SIZE}）。 */
    public static final double DEFAULT_SIZE = 5.9999968E7;
    /** 最大可设置边长（CraftWorldBorder {@code getMaxSize()}）。 */
    public static final double MAX_SIZE = 5.9999968E7;
    /** 最大中心坐标绝对值（vanilla {@code MAX_CENTER_COORDINATE}）。 */
    public static final double MAX_CENTER_COORDINATE = 2.9999984E7;
    /** 默认绝对最大尺寸（同时是边界坐标的 clamp 上界）。 */
    public static final int DEFAULT_ABSOLUTE_MAX_SIZE = 29999984;
    /** 默认警告距离（块）。 */
    public static final int DEFAULT_WARNING_BLOCKS = 5;
    /** 默认警告时间（tick；= 15 秒，vanilla {@code Settings.DEFAULT}）。 */
    public static final int DEFAULT_WARNING_TIME_TICKS = 300;
    /** 默认边界外伤害缓冲（块，vanilla {@code safeZone}）。 */
    public static final double DEFAULT_SAFE_ZONE = 5.0d;
    /** 默认每超出一块的伤害。 */
    public static final double DEFAULT_DAMAGE_PER_BLOCK = 0.2d;

    /** 1 tick = 50 ms（Paper {@code io.papermc.paper.util.Tick}）。 */
    private static final long MILLIS_PER_TICK = 50L;

    // ==================================================================
    //  状态（volatile 读；复合写由 {@link #lock} 串行化）
    // ==================================================================

    /** 边界所属世界（构造参数，永不为 null）。 */
    private final McWorld world;
    /** 状态锁：串行化写操作 + 发包顺序（读热路径不取锁）。 */
    private final Object lock = new Object();
    /** Serializes checkpoints without holding the state lock during filesystem operations. */
    private final Object saveLock = new Object();
    private final Path savedDataFile;
    /** Last persisted checkpoint. Accessed under saveLock after construction. */
    private WorldBorderSavedData.Settings savedSettings;

    private volatile double centerX;
    private volatile double centerZ;
    /** 非 lerp 时的边长；lerp 期间 = 起点边长（插值结果由 {@link #getSize()} 计算）。 */
    private volatile double size;
    /** lerp 目标边长（非 lerp 时 == {@link #size}）。 */
    private volatile double lerpTarget;
    /** lerp 起点边长。 */
    private volatile double lerpFrom;
    /** lerp 开始的 Java tick。 */
    private volatile long lerpStartTick;
    /** lerp 总时长（tick）；0 = 非 lerp。 */
    private volatile long lerpTotalTicks;
    private volatile int absoluteMaxSize;
    private volatile int warningBlocks;
    private volatile int warningTimeTicks;
    private volatile double damagePerBlock;
    private volatile double safeZone;

    /** {@code InitializeBorder} payload 缓存（任何状态变更即失效；连接出现前每 tick 复用）。 */
    private volatile byte[] initializePayload;
    /** 本实例是否已成功广播过初始边界（Bootstrap 重复 start 时由构造器复位）。 */
    private static volatile boolean initialSyncDone;

    /**
     * native 发包绑定状态：0 = 未探测，1 = 已绑定，2 = 未绑定（纯 JVM 自检）。
     * 未绑定时写操作只更新 Java 侧状态（{@code sendPlayPacket} 抛
     * {@link UnsatisfiedLinkError} 属纯 JVM 场景，不向插件抛错）。
     */
    private static volatile int sendState;

    // ==================================================================
    //  构造 / 默认值 / 持久化
    // ==================================================================

    /**
     * 用真实存档设置（若有）或 vanilla 默认值创建世界边界。
     *
     * @param world 所属世界（{@code Bootstrap} 的唯一 {@link McWorld} 单例）
     */
    McWorldBorder(final McWorld world) {
        if (world == null) {
            throw new IllegalArgumentException("world cannot be null");
        }
        this.world = world;
        initialSyncDone = false;
        initializePayload = null;

        savedDataFile = WorldBorderSavedData.configuredFile();
        final WorldBorderSavedData.Settings modern = WorldBorderSavedData.read(savedDataFile);
        final double[] legacy = modern == null ? McWorld.levelDatBorderSettings() : null;
        final WorldBorderSavedData.Settings initial = modern != null ? modern : legacySettings(legacy);
        centerX = initial.centerX();
        centerZ = initial.centerZ();
        size = initial.size();
        lerpTotalTicks = Math.max(0L, initial.remainingTicks());
        lerpFrom = size;
        // Vanilla applies size alone when there is no remaining transition.
        lerpTarget = lerpTotalTicks == 0L ? size : initial.target();
        lerpStartTick = currentTick();
        absoluteMaxSize = (int) savedNumber(legacy, 5, DEFAULT_ABSOLUTE_MAX_SIZE);
        warningBlocks = initial.warningDistance();
        warningTimeTicks = initial.warningTimeTicks();
        damagePerBlock = initial.damageAmount();
        safeZone = initial.damageBuffer();
        savedSettings = modern;
    }

    private static WorldBorderSavedData.Settings legacySettings(final double[] values) {
        final double size = savedNumber(values, 2, DEFAULT_SIZE);
        final double target = savedNumber(values, 3, size);
        return new WorldBorderSavedData.Settings(savedNumber(values, 0, 0.0d), savedNumber(values, 1, 0.0d),
                size, target > 0.0d ? target : size, (long) savedNumber(values, 4, 0.0d),
                (int) savedNumber(values, 6, DEFAULT_WARNING_BLOCKS),
                (int) savedNumber(values, 7, DEFAULT_WARNING_TIME_TICKS),
                savedNumber(values, 8, DEFAULT_DAMAGE_PER_BLOCK), savedNumber(values, 9, DEFAULT_SAFE_ZONE));
    }

    private static double savedNumber(final double[] values, final int index, final double fallback) {
        return values == null || Double.isNaN(values[index]) ? fallback : values[index];
    }

    /**
     * Checkpoints the live border as vanilla SavedData. Synthetic worlds without a configured
     * path skip persistence. Call from explicit world save and orderly shutdown.
     *
     * @throws IllegalStateException if the configured world border file could not be saved
     */
    public void save() {
        if (savedDataFile == null) {
            return;
        }
        synchronized (saveLock) {
            final WorldBorderSavedData.Settings checkpoint;
            synchronized (lock) {
                final long tick = currentTick();
                final double checkpointSize = interpolatedSize(tick);
                final long remainingTicks = remainingTicks(tick);
                checkpoint = new WorldBorderSavedData.Settings(centerX, centerZ, checkpointSize,
                        lerpTarget, remainingTicks, warningBlocks, warningTimeTicks, damagePerBlock, safeZone);
            }
            if (checkpoint.equals(savedSettings)) {
                return;
            }
            try {
                WorldBorderSavedData.write(savedDataFile, checkpoint);
            } catch (IOException | SecurityException ex) {
                throw new IllegalStateException("Failed to save world border to " + savedDataFile, ex);
            }
            savedSettings = checkpoint;
        }
    }

    // ==================================================================
    //  初始边界（真实连接出现时自动同步）
    // ==================================================================

    /**
     * 由 {@code Bootstrap.onTick} 每 tick 调用（tick 线程；首连接前零网络流量）。
     *
     * <p>不使用 {@code Bootstrap} 之外的地方：它保证「真实连接进 PLAY 后的首个 tick 自动
     * 收到 InitializeBorder」。无连接时 {@code sendPlayPacket} 返回 0（不写 socket），
     * 因此本调用在空载时只有 1 次 JNI + 1 次缓存 payload 读取。
     */
    public static void joinSyncTick() {
        if (initialSyncDone) {
            return;   // 已同步（稳态热路径：1 次 volatile 读）
        }
        final McWorld world = BukkitBridge.world();
        if (world == null) {
            return;
        }
        final org.bukkit.WorldBorder border = world.getWorldBorder();
        if (!(border instanceof McWorldBorder)) {
            return;
        }
        if (((McWorldBorder) border).sendInitial() > 0) {
            initialSyncDone = true;
        }
    }

    /** 初始边界是否已成功下发（诊断/证据用）。 */
    public static boolean initialSyncDone() {
        return initialSyncDone;
    }

    /**
     * 立即把当前边界状态作为 {@code InitializeBorder(0x2A)} 广播给所有 PLAY 连接。
     *
     * @return 实际写出的连接数（0 = 当前没有连接）
     */
    public int sendInitial() {
        final byte[] payload = initialPayload();
        return send(PACKET_INITIALIZE_BORDER, payload);
    }

    /**
     * 把当前边界状态作为 {@code InitializeBorder(0x2A)} 单发给指定网络实体
     * （{@code target = PlaySlot::entity_id}）。供逐连接进服接线使用。
     *
     * @param entityId 网络实体 id（{@code <= 0} 返回 0）
     * @return 实际写出的连接数（0/1）
     */
    public int sendInitialTo(final int entityId) {
        if (entityId <= 0) {
            return 0;
        }
        return sendTo(entityId, PACKET_INITIALIZE_BORDER, initialPayload());
    }

    /**
     * 逐连接进 PLAY 的 JNI 入口（C++ 连接线程在 {@code register_play_player()} 之后调用）：
     * 给该网络实体**单独**发 {@code InitializeBorder(0x2A)}，并把进程级兜底标志置位
     * （{@link #joinSyncTick()} 的"无连接时每 tick 重试"只作为纯 JVM 场景的兜底，
     * 真实宿主里每连接都已由本入口覆盖）。
     *
     * @param entityId 网络实体 id（{@code PlaySlot::entity_id}；{@code <=0} 返回 0）
     * @return 实际写出的连接数（0/1）
     */
    public static int sendInitialToPlayer(final int entityId) {
        if (entityId <= 0) {
            return 0;
        }
        final McWorld world = BukkitBridge.world();
        if (world == null) {
            return 0;
        }
        final org.bukkit.WorldBorder border = world.getWorldBorder();
        if (!(border instanceof McWorldBorder)) {
            return 0;
        }
        final int sent = ((McWorldBorder) border).sendInitialTo(entityId);
        if (sent > 0) {
            // 阻止 tick 兜底路径对**同一批**连接重复广播（逐连接已覆盖）。
            initialSyncDone = true;
        }
        return sent;
    }

    /** 当前状态的 InitializeBorder payload（无 lerp 时缓存，避免每 tick 重新组装）。 */
    private byte[] initialPayload() {
        final byte[] cached = initializePayload;
        if (cached != null && lerpTotalTicks <= 0L) {
            return cached;   // lerp 进行中时剩余时间每 tick 变化，缓存只在静止态有效
        }
        final byte[] built = Wire.encodeInitialize(centerX, centerZ, getSize(), getLerpTarget(),
                getLerpTime(), absoluteMaxSize, warningBlocks, warningTimeTicks);
        if (lerpTotalTicks <= 0L) {
            initializePayload = built;
        }
        return built;
    }

    // ==================================================================
    //  org.bukkit.WorldBorder
    // ==================================================================

    @Override
    public McWorld getWorld() {
        return world;
    }

    @Override
    public void reset() {
        final byte[] payload;
        synchronized (lock) {
            centerX = 0.0d;
            centerZ = 0.0d;
            size = DEFAULT_SIZE;
            lerpTarget = DEFAULT_SIZE;
            lerpFrom = DEFAULT_SIZE;
            lerpTotalTicks = 0L;
            lerpStartTick = 0L;
            absoluteMaxSize = DEFAULT_ABSOLUTE_MAX_SIZE;
            warningBlocks = DEFAULT_WARNING_BLOCKS;
            warningTimeTicks = DEFAULT_WARNING_TIME_TICKS;
            damagePerBlock = DEFAULT_DAMAGE_PER_BLOCK;
            safeZone = DEFAULT_SAFE_ZONE;
            initializePayload = null;
            payload = Wire.encodeInitialize(centerX, centerZ, size, lerpTarget, 0L,
                    absoluteMaxSize, warningBlocks, warningTimeTicks);
        }
        send(PACKET_INITIALIZE_BORDER, payload);
    }

    @Override
    public double getSize() {
        final long total = lerpTotalTicks;
        if (total <= 0L) {
            return size;   // 稳态：1 次 volatile 读
        }
        synchronized (lock) {
            return interpolatedSize();
        }
    }

    @Override
    public void setSize(final double newSize) {
        checkArgument(newSize >= 1.0d && newSize <= getMaxSize(),
                "newSize must be between 1.0D and %s", Double.valueOf(getMaxSize()));
        final byte[] payload;
        synchronized (lock) {
            size = newSize;
            lerpFrom = newSize;
            lerpTarget = newSize;
            lerpTotalTicks = 0L;
            lerpStartTick = 0L;
            initializePayload = null;
            payload = Wire.encodeSize(newSize);
        }
        send(PACKET_SET_BORDER_SIZE, payload);
    }

    @Override
    public void changeSize(final double newSize, final long ticks) {
        checkArgument(ticks >= 0L && ticks <= Integer.MAX_VALUE,
                "ticks must be between 0-%s", Integer.valueOf(Integer.MAX_VALUE));
        checkArgument(newSize >= 1.0d && newSize <= getMaxSize(),
                "newSize must be between 1.0D and %s", Double.valueOf(getMaxSize()));
        final byte[] payload;
        synchronized (lock) {
            final double from = interpolatedSize();
            if (ticks > 0L) {
                lerpFrom = from;
                size = from;
                lerpTarget = newSize;
                lerpStartTick = currentTick();
                lerpTotalTicks = ticks;
                payload = Wire.encodeLerpSize(from, newSize, ticks);
            } else {
                size = newSize;
                lerpFrom = newSize;
                lerpTarget = newSize;
                lerpTotalTicks = 0L;
                lerpStartTick = 0L;
                payload = Wire.encodeSize(newSize);
            }
            initializePayload = null;
        }
        send(ticks > 0L ? PACKET_SET_BORDER_LERP_SIZE : PACKET_SET_BORDER_SIZE, payload);
    }

    @Override
    public org.bukkit.Location getCenter() {
        return new org.bukkit.Location(world, centerX, 0.0d, centerZ);
    }

    @Override
    public void setCenter(final double x, final double z) {
        checkArgument(Math.abs(x) <= getMaxCenterCoordinate(),
                "x coordinate cannot be outside +- %s",
                Double.valueOf(getMaxCenterCoordinate()));
        checkArgument(Math.abs(z) <= getMaxCenterCoordinate(),
                "z coordinate cannot be outside +- %s",
                Double.valueOf(getMaxCenterCoordinate()));
        final byte[] payload;
        synchronized (lock) {
            centerX = x;
            centerZ = z;
            initializePayload = null;
            payload = Wire.encodeCenter(x, z);
        }
        send(PACKET_SET_BORDER_CENTER, payload);
    }

    @Override
    public void setCenter(final org.bukkit.Location location) {
        setCenter(location.getX(), location.getZ());
    }

    @Override
    public double getDamageBuffer() {
        return safeZone;
    }

    @Override
    public void setDamageBuffer(final double blocks) {
        synchronized (lock) {
            safeZone = blocks;
            initializePayload = null;
        }
        // vanilla 不向客户端同步 safeZone（无对应 clientbound 包）：只改服务端规则字段。
    }

    @Override
    public double getDamageAmount() {
        return damagePerBlock;
    }

    @Override
    public void setDamageAmount(final double damage) {
        synchronized (lock) {
            damagePerBlock = damage;
            initializePayload = null;
        }
        // 同上：damagePerBlock 是服务端伤害规则，不走客户端包。
    }

    @Override
    public int getWarningTimeTicks() {
        return warningTimeTicks;
    }

    @Override
    public void setWarningTimeTicks(final int ticks) {
        checkArgument(ticks >= 0, "ticks cannot be lower than 0");
        final byte[] payload;
        synchronized (lock) {
            warningTimeTicks = ticks;
            initializePayload = null;
            payload = Wire.encodeVarInt(ticks);
        }
        send(PACKET_SET_BORDER_WARNING_DELAY, payload);
    }

    @Override
    public int getWarningDistance() {
        return warningBlocks;
    }

    @Override
    public void setWarningDistance(final int blocks) {
        final byte[] payload;
        synchronized (lock) {
            warningBlocks = blocks;
            initializePayload = null;
            payload = Wire.encodeVarInt(blocks);
        }
        send(PACKET_SET_BORDER_WARNING_DISTANCE, payload);
    }

    @Override
    public boolean isInside(final org.bukkit.Location location) {
        checkArgument(location != null, "location cannot be null");
        final org.bukkit.World locationWorld = location.getWorld();
        if (locationWorld != null && locationWorld != world) {
            return false;   // CraftWorldBorder: 不同世界直接 false
        }
        final double minX = minX();
        final double maxX = maxX();
        final double minZ = minZ();
        final double maxZ = maxZ();
        final double x = Math.floor(location.getX());
        final double z = Math.floor(location.getZ());
        return x >= minX && x < maxX && z >= minZ && z < maxZ;
    }

    /**
     * 实体中心点是否在边界内（非 Bukkit API 的便捷重载；与
     * {@link #isInside(org.bukkit.Location)} 同一判定，坐标取实体真实位置）。
     *
     * @param entity 实体（{@code null} 抛 IllegalArgumentException）
     * @return 在边界内为 true；实体不属于本世界为 false
     */
    public boolean isInside(final org.bukkit.entity.Entity entity) {
        checkArgument(entity != null, "entity cannot be null");
        return isInside(entity.getLocation());
    }

    @Override
    public double getMaxSize() {
        return MAX_SIZE;
    }

    @Override
    public double getMaxCenterCoordinate() {
        return MAX_CENTER_COORDINATE;
    }

    // ==================================================================
    //  lerp 语义（与 vanilla MovingBorderExtent 同式）
    // ==================================================================

    /** 当前 tick 序号（{@code McScheduler} 由 Bootstrap 每 tick 推进；启动前 -1 视为 0）。 */
    private static long currentTick() {
        final long tick = com.mcchajian.rt.scheduler.McScheduler.instance().getCurrentTick();
        return (tick < 0L) ? 0L : tick;
    }

    /** 当前插值边长；lerp 完成时就地收敛到目标值（调用方须持 {@link #lock}）。 */
    private double interpolatedSize() {
        return interpolatedSize(currentTick());
    }

    private double interpolatedSize(final long tick) {
        final long total = lerpTotalTicks;
        if (total <= 0L) {
            return size;
        }
        final long elapsed = tick - lerpStartTick;
        if (elapsed >= total) {
            // 收敛：之后的读就是稳态 1 次 volatile 读。
            size = lerpTarget;
            lerpFrom = lerpTarget;
            lerpTotalTicks = 0L;
            lerpStartTick = 0L;
            initializePayload = null;
            return lerpTarget;
        }
        if (elapsed <= 0L) {
            return lerpFrom;
        }
        final double progress = (double) elapsed / (double) total;
        return lerpFrom + (lerpTarget - lerpFrom) * progress;
    }

    /** 当前 lerp 目标（非 lerp 时 = 边长；同 vanilla {@code BorderExtent#getLerpTarget()}）。 */
    public double getLerpTarget() {
        final long total = lerpTotalTicks;
        return (total <= 0L) ? size : lerpTarget;
    }

    /** 剩余 lerp 时间（tick；非 lerp 时 0；同 vanilla {@code getLerpTime()} 的剩余语义）。 */
    public long getLerpTime() {
        return remainingTicks(currentTick());
    }

    private long remainingTicks(final long tick) {
        final long total = lerpTotalTicks;
        if (total <= 0L) {
            return 0L;
        }
        final long elapsed = tick - lerpStartTick;
        return Math.max(0L, total - Math.max(0L, elapsed));
    }

    // ==================================================================
    //  边界盒（vanilla getMinX/getMaxX：以 absoluteMaxSize 夹取）
    // ==================================================================

    private double minX() {
        return clampCoordinate(centerX - getSize() / 2.0d);
    }

    private double maxX() {
        return clampCoordinate(centerX + getSize() / 2.0d);
    }

    private double minZ() {
        return clampCoordinate(centerZ - getSize() / 2.0d);
    }

    private double maxZ() {
        return clampCoordinate(centerZ + getSize() / 2.0d);
    }

    private double clampCoordinate(final double value) {
        final double limit = absoluteMaxSize;
        return (value < -limit) ? -limit : ((value > limit) ? limit : value);
    }

    // ==================================================================
    //  发包
    // ==================================================================

    /** 广播（{@code target=0}）；返回写出连接数。 */
    private static int send(final int packetId, final byte[] payload) {
        return sendTo(0, packetId, payload);
    }

    /**
     * 1 次 JNI 发包（{@code target=0} 广播 / {@code >0} 指定网络实体 id）。
     *
     * <p>纯 JVM（无宿主 RegisterNatives）首次调用捕获 {@link UnsatisfiedLinkError} 并标记
     * 未绑定：此后只改 Java 状态（自检场景），不向插件抛错；宿主运行时这条分支永不进入。
     */
    private static int sendTo(final int target, final int packetId, final byte[] payload) {
        if (sendState == 2) {
            return 0;
        }
        try {
            final int written = com.mcchajian.rt.NativeBridge.sendPlayPacket(
                    target, packetId, payload);
            if (sendState == 0) {
                sendState = 1;
            }
            return written;
        } catch (UnsatisfiedLinkError unbound) {
            sendState = 2;   // 纯 JVM 自检：Java 状态仍真实，只是没有网络连接可写
            return 0;
        }
    }

    /** 参数校验（文案与 CraftWorldBorder 的 Guava Preconditions 逐字一致）。 */
    private static void checkArgument(final boolean condition, final String template,
                                      final Object... args) {
        if (!condition) {
            throw new IllegalArgumentException(String.format(java.util.Locale.ROOT, template, args));
        }
    }

    // ==================================================================
    //  774 线缆编码（payload = 包体，不含包 ID / 长度前缀）
    //
    //  与真实 codec 逐字段对拍（build/tmp/world-border/BorderCodecCompare.java）：
    //    InitializeBorder   = f64 centerX | f64 centerZ | f64 oldSize | f64 newSize |
    //                         VarLong lerpTime | VarInt absoluteMaxSize |
    //                         VarInt warningBlocks | VarInt warningTime
    //    SetBorderCenter    = f64 x | f64 z
    //    SetBorderSize      = f64 size（= getLerpTarget）
    //    SetBorderLerpSize  = f64 oldSize | f64 newSize | VarLong lerpTime
    //    WarningDelay       = VarInt warningTime（tick）
    //    WarningDistance    = VarInt warningBlocks
    //  （全部为 FriendlyByteBuf.writeDouble / writeVarLong / writeVarInt 的等价编码。）
    // ==================================================================

    /** 内部线缆编码器（public 仅为验收基准/自检可直接测"组装"这一段的 ns/op）。 */
    public static final class Wire {

        /** {@code InitializeBorder} 固定字段字节数（4 × f64）。 */
        private static final int INIT_FIXED = 32;

        private Wire() {
        }

        /** 编码 {@code InitializeBorder} payload。 */
        public static byte[] encodeInitialize(final double centerX, final double centerZ,
                                              final double oldSize, final double newSize,
                                              final long lerpTime, final int absoluteMaxSize,
                                              final int warningBlocks, final int warningTime) {
            final int length = INIT_FIXED + varLongLength(lerpTime) + varIntLength(absoluteMaxSize)
                    + varIntLength(warningBlocks) + varIntLength(warningTime);
            final byte[] out = new byte[length];
            putDouble(out, 0, centerX);
            putDouble(out, 8, centerZ);
            putDouble(out, 16, oldSize);
            putDouble(out, 24, newSize);
            int p = INIT_FIXED;
            p = putVarLong(out, p, lerpTime);
            p = putVarInt(out, p, absoluteMaxSize);
            p = putVarInt(out, p, warningBlocks);
            putVarInt(out, p, warningTime);
            return out;
        }

        /** 编码 {@code SetBorderCenter} payload（2 × f64）。 */
        public static byte[] encodeCenter(final double x, final double z) {
            final byte[] out = new byte[16];
            putDouble(out, 0, x);
            putDouble(out, 8, z);
            return out;
        }

        /** 编码 {@code SetBorderSize} payload（f64）。 */
        public static byte[] encodeSize(final double size) {
            final byte[] out = new byte[8];
            putDouble(out, 0, size);
            return out;
        }

        /** 编码 {@code SetBorderLerpSize} payload（2 × f64 + VarLong）。 */
        public static byte[] encodeLerpSize(final double oldSize, final double newSize,
                                            final long lerpTime) {
            final byte[] out = new byte[16 + varLongLength(lerpTime)];
            putDouble(out, 0, oldSize);
            putDouble(out, 8, newSize);
            putVarLong(out, 16, lerpTime);
            return out;
        }

        /** 编码单 VarInt payload（warning delay/distance 用）。 */
        public static byte[] encodeVarInt(final int value) {
            final byte[] out = new byte[varIntLength(value)];
            putVarInt(out, 0, value);
            return out;
        }

        /** VarInt 编码长度（值与 vanilla {@code FriendlyByteBuf.writeVarInt} 等价）。 */
        public static int varIntLength(final int value) {
            // 有符号 VarInt：负数按 32 位补码走 5 字节（writeVarInt 同）。
            if (value < 0) {
                return 5;
            }
            if (value < 1 << 7) {
                return 1;
            }
            if (value < 1 << 14) {
                return 2;
            }
            if (value < 1 << 21) {
                return 3;
            }
            if (value < 1 << 28) {
                return 4;
            }
            return 5;
        }

        /** VarLong 编码长度（值与 vanilla {@code FriendlyByteBuf.writeVarLong} 等价）。 */
        public static int varLongLength(final long value) {
            if (value < 0L) {
                return 10;
            }
            if (value < 1L << 7) {
                return 1;
            }
            if (value < 1L << 14) {
                return 2;
            }
            if (value < 1L << 21) {
                return 3;
            }
            if (value < 1L << 28) {
                return 4;
            }
            if (value < 1L << 35) {
                return 5;
            }
            if (value < 1L << 42) {
                return 6;
            }
            if (value < 1L << 49) {
                return 7;
            }
            if (value < 1L << 56) {
                return 8;
            }
            return 9;
        }

        private static void putDouble(final byte[] out, final int offset, final double value) {
            final long bits = Double.doubleToRawLongBits(value);
            out[offset] = (byte) (bits >>> 56);
            out[offset + 1] = (byte) (bits >>> 48);
            out[offset + 2] = (byte) (bits >>> 40);
            out[offset + 3] = (byte) (bits >>> 32);
            out[offset + 4] = (byte) (bits >>> 24);
            out[offset + 5] = (byte) (bits >>> 16);
            out[offset + 6] = (byte) (bits >>> 8);
            out[offset + 7] = (byte) bits;
        }

        private static int putVarInt(final byte[] out, int p, int value) {
            while ((value & 0xFFFFFF80) != 0) {
                out[p++] = (byte) ((value & 0x7F) | 0x80);
                value >>>= 7;
            }
            out[p++] = (byte) value;
            return p;
        }

        private static int putVarLong(final byte[] out, int p, long value) {
            while ((value & 0xFFFFFFFFFFFFFF80L) != 0L) {
                out[p++] = (byte) ((int) (value & 0x7FL) | 0x80);
                value >>>= 7;
            }
            out[p++] = (byte) value;
            return p;
        }
    }
}
