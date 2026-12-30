package com.mcchajian.rt.entity;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.UnsafeAccess;

/**
 * P6c：{@link Entity} 的<b>真实类</b>实现（契约 {@code docs/contracts/entity-damage-v1.md} §1）。
 *
 * <p>P9-2（A-4 整改）：<b>血量/死亡状态已搬入 C++ 实体池</b>（契约
 * {@code docs/contracts/entity-pool-v1.md}）——本类不再持有 {@code health}/{@code dead}
 * 字段，只持有一个 {@code int slot}。{@link #getHealth()} / {@link #isDead()} 用
 * {@link UnsafeAccess} 直读宿主导出的池内存（<b>0 JNI</b>）；
 * {@link #setHealth(double)} / {@link #damage(double)} 走 {@link NativeBridge} 的 1 次 JNI
 * 写接口（低频可接受）。坐标<b>只读池</b>（{@code +8/+16/+24}，0 JNI）；B-6 整改后
 * Java 侧不再持有任何坐标副本，池不可用时与 {@link #getHealth()} 一样抛清晰异常。
 * 名字/UUID/类型/实体 id 仍在 Java 侧。
 *
 * <p><b>真实实现</b>（契约 §1 点名的七个方法 + 血量访问）：
 * <ul>
 *   <li>{@link #getLocation()}、{@link #getUniqueId()}、{@link #isDead()}、
 *       {@link #isValid()}、{@link #getType()}、{@link #getEntityId()}、
 *       {@link #remove()}；</li>
 *   <li>{@link #getHealth()} / {@link #setHealth(double)} / {@link #damage(double)}：
 *       伤害流程由驱动方（探针/监听器）调用，本类只做状态变更，不自己派发事件。</li>
 * </ul>
 *
 * <p><b>Task-121 返回值策略</b>（遵守 {@code docs/C++优先准则与搬运度矩阵.md} §9.2
 * 「永远禁止返回编造的值」，与 {@code McWorld} 同一口径）：
 * <ul>
 *   <li><b>能真实实现</b> → 读 C++ 实体池真实数据（坐标/血量/死亡，0 JNI），
 *       或读 Java 侧真实状态字段（速度/燃烧/自定义名/乘客/朝向/标签/元数据…）；</li>
 *   <li><b>不能实现</b> → 抛 {@link UnsupportedOperationException}（消息写明缺什么），
 *       不再返回"看起来合理但错误"的 null / 0 / false / 空集合；</li>
 *   <li><b>空集合/false 确实正确</b>（无客户端连接 ⇒ 无跟踪者、活体实体非空等）→
 *       保留并就地注释。</li>
 * </ul>
 * <p>尚未处理的桩方法仍列在 Task-121 报告待办里；本类现在覆盖接口（含全部父接口）的
 * 返回类型全部按上面三类之一处理。
 *
 * <p><b>限制</b>：无 AI、无碰撞、无寻路、无持久化、无网络连接；坐标/血量/死亡在 C++ 池里。
 * P22：战斗为「简化确定性」实现——有攻击判定/无敌帧/击退/死亡掉落记录，但无攻击冷却、
 * 无附魔/暴击/护甲/盾牌、无掉落 **Item 实体**（只记录数量，见 {@code combat.h}）。
 */
public class McEntity implements Entity {

    /** 同进程内递增的实体 id（{@link #getEntityId()}）。 */
    private static int nextId = 1;

    // ==================================================================
    // C++ 实体池布局（契约 entity-pool-v1 §2.1，冻结）
    //
    //   池基址 + slot * 48
    //     +0   u32 id          （0 = 空槽）
    //     +4   u32 type        （0=PLAYER, 1=ZOMBIE）
    //     +8   f64 x
    //     +16  f64 y
    //     +24  f64 z
    //     +32  f64 health
    //     +40  u32 dead        （0/1）
    //     +44  u32 reserved    （0）
    //
    // 基址由宿主在 JVM_Create 前写入环境变量 MCCHAJIAN_ENTITY_POOL（十进制）。
    //
    // P22（combat-sidecar-v1，只增不减）：战斗新字段（无敌帧/击退速度/下落距离/
    // 燃烧/免伤/上次伤害/伤害来源/掉落记录）**不进这 48 B 冻结槽**，而放在池基址
    // + 3,072 B 起的并行 SoA 侧车（native/src/bridge/combat.h，显式 magic+abi）；
    // 访问走 {@link CombatState}（0 JNI 直读直写）。
    // ==================================================================

    /** 每个槽的字节数（契约冻结）。 */
    private static final int SLOT_BYTES = 48;
    /** 槽内偏移：id（u32，0 = 空槽）。 */
    private static final int OFF_ID = 0;
    /** 槽内偏移：type（u32）。 */
    private static final int OFF_TYPE = 4;
    /** 槽内偏移：x（f64）。 */
    private static final int OFF_X = 8;
    /** 槽内偏移：y（f64）。 */
    private static final int OFF_Y = 16;
    /** 槽内偏移：z（f64）。 */
    private static final int OFF_Z = 24;
    /** 槽内偏移：health（f64）。 */
    private static final int OFF_HEALTH = 32;
    /** 槽内偏移：dead（u32）。 */
    private static final int OFF_DEAD = 40;
    /** 池容量（native entitypool.h MC_ENTITY_POOL_CAPACITY = 512）——仅用于合法性校验。 */
    private static final int POOL_CAPACITY = com.mcchajian.rt.Layout.ENTITY_POOL_CAPACITY;

    /**
     * 池基址（进程内稳定；0 = 环境变量缺失/非法，此时 {@link #POOL_BASE_ERROR} 说明原因）。
     *
     * <p>环境变量在 {@code JVM_Create} 之前由宿主写好，故类初始化时是稳定的；Java 侧缓存
     * 一次，避免每次读池都 {@code getenv}。
     */
    private static final long POOL_BASE;
    /** 池基址解析失败的原因（成功时为 {@code null}）。 */
    private static final String POOL_BASE_ERROR;

    static {
        long base = 0L;
        String error = null;
        final String raw = System.getenv("MCCHAJIAN_ENTITY_POOL");
        if (raw == null || raw.trim().isEmpty()) {
            error = "环境变量 MCCHAJIAN_ENTITY_POOL 未设置：C++ 实体池未就绪"
                    + "（宿主须在 JVM_Create 前导出池基址）";
        } else {
            try {
                base = Long.parseLong(raw.trim());
                if (base <= 0L) {
                    error = "MCCHAJIAN_ENTITY_POOL 非法（应为十进制正地址）: \"" + raw + "\"";
                    base = 0L;
                }
            } catch (NumberFormatException e) {
                error = "MCCHAJIAN_ENTITY_POOL 不是十进制 long: \"" + raw + "\"";
                base = 0L;
            }
        }
        POOL_BASE = base;
        POOL_BASE_ERROR = error;
    }

    private final String name;
    private final UUID uuid;
    private volatile EntityValues persistentValues;
    private final EntityType type;
    private final int entityId;
    /** P6d：所属世界（构造时注入，{@link #getWorld()} 与 {@link #getLocation()} 使用）。 */
    private final com.mcchajian.rt.bukkit.McWorld world;
    /** C++ 实体池槽号（由 {@link NativeBridge#entitySpawn} 分配；-1 仅表示构造非法）。 */
    private final int slot;
    /**
     * 本实体是否已被 {@link #remove()} 显式移除（槽已 {@code despawn} 归还池）。
     *
     * <p>despawn 会把整槽清零（id=0），故不能再靠池内 {@code dead} 位表达"已移除"；
     * 该标记保证 {@code remove() → isValid()==false} / {@code isDead()==true} 语义稳定，
     * 即使槽随后被其它 spawn 复用也不会翻转。
     */
    private boolean removed;

    // ==================================================================
    // Task-121 补：Java 侧实体可变状态（真实字段，不再是 null/0/false 占位）
    //
    // 语义边界：C++ 实体池 48B 槽（契约 entity-pool-v1 §2.1，冻结）只持有
    //   id/type/x/y/z/health/dead；Bukkit Entity 的其余可变状态（速度/燃烧/冻结/
    //   自定义名/无敌/发光/静音/乘客/朝向/计分板标签/元数据…）本来就不在池里，
    //   按同类 McWorld 的口径放在 Java 侧字段，getter 直接读字段、setter 写字段。
    //
    // P22（combat-sidecar-v1）：**战斗状态**（速度/下落距离/燃烧/免伤/无敌帧/
    //   上次伤害/伤害来源）已搬入 C++ 实体池之后的并行 SoA 侧车（combat.h），
    //   Java 用 {@link CombatState} 0-JNI 直读直写；因此下面不再有 velocity/
    //   fallDistance/fireTicks/invulnerable 的 Java 副本（避免双份真值分叉）。
    // ==================================================================

    /** 剩余冰冻 tick（0 = 未冰冻）。 */
    private int freezeTicks;
    /** 生成时的宿主 tick（{@link #getTicksLived()} 的基准，由 {@link NativeBridge#readTicks()} 提供）。 */
    private long spawnTick;
    /** 是否有重力。 */
    private boolean gravity = true;
    /** 是否禁用物理（no physics）。 */
    private boolean noPhysics;
    /** 是否持久化（不随区块卸载消失）。 */
    private boolean persistent;
    /** 是否参与 tick。 */
    private boolean ticking = true;
    /** 是否默认可见（no client ⇒ 仅状态位）。 */
    private boolean visibleByDefault = true;
    /** 是否发光（glowing 效果）。 */
    private boolean glowing;
    /** 是否静音（不播声音）。 */
    private boolean silent;
    /** 是否潜行（影响眼高/朝向语义）。 */
    private volatile boolean sneaking;
    /** 是否隐形（invisible 效果）。 */
    private boolean invisible;
    /** 是否被冻结（powder snow 冻结状态）。 */
    private boolean frozen;
    /** 冻结 tick 是否被锁定。 */
    private boolean freezeTickingLocked;
    /** 自定义名是否可见。 */
    private boolean customNameVisible;
    /** Adventure 视觉火焰三态（默认 FALSE = 真实初值）。 */
    private net.kyori.adventure.util.TriState visualFire = net.kyori.adventure.util.TriState.FALSE;
    /** 自定义名（String 视图；null = 未设置，是 Bukkit 语义的真实初值）。 */
    private String customName;
    /** 自定义名（Adventure Component 视图；与 {@link #customName} 共享语义）。 */
    private net.kyori.adventure.text.Component customNameComponent;
    /** 传送门冷却 tick。 */
    private int portalCooldown;
    /** 姿态（默认站立，是真实初值）。 */
    private volatile org.bukkit.entity.Pose pose = org.bukkit.entity.Pose.STANDING;
    /** 姿态是否被强制固定（setPose(pose, fixed) 写入）。 */
    private volatile boolean fixedPose;
    /** 最近一次伤害事件（null = 从未受伤，是真实初值）。 */
    private org.bukkit.event.entity.EntityDamageEvent lastDamageCause;
    /** 生成来源（{@link #spawn} 由 API 调用 → CUSTOM；池内无该字段，故留在 Java）。 */
    private org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason spawnReason;
    /** 生成原点（构造时池坐标快照；只读，供 {@link #getOrigin()}）。 */
    private final org.bukkit.Location origin;
    /** 计分板标签（有序集合，spawn 顺序稳定）。 */
    private final java.util.Set<String> scoreboardTags = new java.util.LinkedHashSet<>();
    /** 元数据表：key → 值列表（插件通过 {@link #setMetadata} 写入）。 */
    private final java.util.Map<String, java.util.List<org.bukkit.metadata.MetadataValue>> metadata =
            new java.util.LinkedHashMap<>();
    /** 乘客（本实体载着的实体，按 add 顺序）。 */
    private final java.util.List<org.bukkit.entity.Entity> passengers = new java.util.ArrayList<>();
    // The tick thread can move a rider while a connection thread leaves or changes
    // dimension. Both directions and the native passenger table use the same writer lock.
    protected static final Object PASSENGER_LOCK = new Object();
    /** 载具（本实体骑着的实体；null = 未骑乘，是真实初值）。 */
    private org.bukkit.entity.Entity vehicle;
    /** 朝向 yaw（度；世界约定 0=south、90=west）。 */
    private float yaw;
    /** 朝向 pitch（度）。 */
    private float pitch;
    private final EntityDefaults.Entry dimensions;

    /**
     * 绑定一个已在 C++ 池中占好槽的实体。
     *
     * <p>槽由 {@link #spawn(EntityType, double, double, double, double)} 或
     * {@link NativeBridge#entitySpawn} 分配；本构造器不再做任何血量计算。
     *
     * <p><b>B-6</b>：坐标只在池里。构造入参 {@code x/y/z} 仅用于与池内坐标做<b>交叉校验</b>
     * （防止 Java 侧副本与 C++ 池分叉），本类不保存它们。
     *
     * @param name      实体名（探针用 {@code E1}/{@code E2}）
     * @param type      {@link EntityType}（探针用 {@code PLAYER}/{@code ZOMBIE}）
     * @param x         期望的世界坐标 X（与池内 {@code +8} 逐位相等，否则抛异常）
     * @param y         期望的世界坐标 Y（与池内 {@code +16} 逐位相等，否则抛异常）
     * @param z         期望的世界坐标 Z（与池内 {@code +24} 逐位相等，否则抛异常）
     * @param slot      C++ 实体池槽号（{@code >= 0}）
     * @param world     P6d：所属世界（{@code Bootstrap} 注入的 {@code McWorld} 单例）
     * @throws IllegalStateException 池基址不可用（环境变量缺失/非法），或池内坐标与入参分叉
     */
    public McEntity(final String name, final EntityType type,
                    final double x, final double y, final double z, final int slot,
                    final com.mcchajian.rt.bukkit.McWorld world) {
        if (slot < 0 || slot >= POOL_CAPACITY) {
            throw new IllegalArgumentException("非法实体池槽号: " + slot);
        }
        // 契约：id==0 表示空槽——构造前 slot 必须已由 entitySpawn 占好。
        // 池不可用时这里直接抛清晰异常（与 getHealth 一致），不再静默退回 Java 坐标副本。
        final long base = requirePoolBase();
        if (idOf(base, slot) == 0) {
            throw new IllegalArgumentException("实体池槽为空槽（id=0）: " + slot);
        }
        // B-6：交叉校验池内坐标 == spawn 入参，Java 不保存坐标副本。
        final long address = slotAddress(base, slot);
        final double poolX = readDouble(address + OFF_X);
        final double poolY = readDouble(address + OFF_Y);
        final double poolZ = readDouble(address + OFF_Z);
        if (poolX != x || poolY != y || poolZ != z) {
            throw new IllegalStateException("实体池坐标与入参分叉: slot=" + slot
                    + " pool=(" + poolX + "," + poolY + "," + poolZ + ")"
                    + " arg=(" + x + "," + y + "," + z + ")");
        }
        this.name = name;
        this.type = type;
        // 名字派生 UUID：同进程两次运行结果一致（不含随机源），便于确定性比对。
        this.uuid = UUID.nameUUIDFromBytes(("McEntity:" + name).getBytes(StandardCharsets.UTF_8));
        this.entityId = nextId++;
        this.slot = slot;
        this.world = world;
        this.removed = false;
        // Task-121：Java 侧状态初值（真实初值，不是占位）。
        this.spawnTick = safeReadTicks();
        this.spawnReason = org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM;
        this.origin = new Location(world, poolX, poolY, poolZ);
        this.dimensions = EntityDefaults.forType(type == null ? EntityType.UNKNOWN : type);
        synchronized (LIVE) {
            LIVE.put(Integer.valueOf(slot), this);
        }
    }

    // ==================================================================
    // P5：活实体句柄登记表（slot → handle）
    //
    // 语义来源：C++ 实体池只存 id/type/x/y/z/health/dead（无 name/UUID/entityId），
    // 这三项本来就在 Java 侧（见类注释）。World.getEntities()/getPlayers() 需要把
    // 池里的"活槽"还原成 Bukkit Entity 句柄，故这里只登记"句柄"（不复制世界数据：
    // 坐标/血量/死亡仍每次 0-JNI 直读池）。
    // ==================================================================

    /** slot → 句柄；LinkedHashMap 保证 spawn 顺序稳定（快照输出可确定性比对）。 */
    private static final java.util.Map<Integer, McEntity> LIVE = new java.util.LinkedHashMap<>();
    private static final boolean DIAGNOSTIC_PLAYER = !com.mcchajian.rt.Bootstrap.diagnosticsDisabled();

    // A Java handle exists while LOGIN is still preparing inventory and the
    // first world. Only the published session belongs in live entity queries.
    // The synthetic player is retained for diagnostic commands and events.
    private static boolean published(McEntity entity) {
        if (!(entity instanceof com.mcchajian.rt.bukkit.McPlayer player)) return true;
        if (player.getNetworkEntityId() > 0) {
            return com.mcchajian.rt.player.PlayerRegistry.byName(player.getName()) == player;
        }
        return DIAGNOSTIC_PLAYER && player == com.mcchajian.rt.player.PlayerRegistry.fallback()
                && !com.mcchajian.rt.event.PlayerEventDispatcher.hasRealConnections();
    }

    /**
     * P5：{@code world} 内<b>有效</b>实体句柄快照（未 remove()、未 dead）。
     *
     * <p>语义来源：C++ 实体池 slot 表 + Java 侧句柄登记表；不创建新对象、不读盘、0 JNI
     * （dead 位读池内 48B 槽的 {@code +40}）。返回顺序 = spawn 顺序。
     *
     * @param world 目标世界（{@code ==} 比较；{@code null} 表示只取无世界上下文的句柄）
     * @return 句柄快照（可能是空列表；绝不 null）
     */
    public static java.util.List<McEntity> snapshotInWorld(
            final com.mcchajian.rt.bukkit.McWorld world) {
        final java.util.List<McEntity> out = new java.util.ArrayList<>();
        synchronized (LIVE) {
            for (final McEntity e : LIVE.values()) {
                if (e.removed || !published(e) || e.getWorld() != world) {
                    continue;
                }
                // 只列有效实体（dead 或已移除的不在世界活实体集合里）；池不可用时跳过而不是崩。
                boolean dead;
                try {
                    dead = e.isDead();
                } catch (IllegalStateException poolUnavailable) {
                    dead = false;
                }
                if (!dead) {
                    out.add(e);
                }
            }
        }
        return out;
    }

    /**
     * 在 C++ 实体池里 spawn 一个实体并返回槽号（{@code 1} 次 JNI）。
     *
     * @param type   实体类型
     * @param x      X
     * @param y      Y
     * @param z      Z
     * @param health 初始血量（钳制 {@code >= 0}，与旧 Java 构造器语义一致）
     * @return 槽号（{@code >= 0}）
     * @throws IllegalStateException 池满（{@code entitySpawn} 返回 {@code -1}）
     */
    public static int spawn(final EntityType type, final double x, final double y,
                            final double z, final double health) {
        final int slot = NativeBridge.entitySpawn(poolType(type), x, y, z,
                Math.max(0.0, health));
        if (slot < 0) {
            throw new IllegalStateException("C++ 实体池 spawn 失败：entitySpawn 返回 -1（池满）");
        }
        return slot;
    }

    /**
     * {@link EntityType} → 池 type（契约：{@code 0}=PLAYER、{@code 1}=ZOMBIE）。
     *
     * <p>其它类型当前不使用，统一映射为 {@code 2}（池只做最小状态，不区分具体种类）。
     */
    public static int poolType(final EntityType type) {
        if (type == EntityType.PLAYER) {
            return 0;
        }
        if (type == EntityType.ZOMBIE) {
            return 1;
        }
        return 2;
    }

    /** 池基址；不可用时抛清晰异常（只在真正需要读池的路径上调用）。 */
    private static long requirePoolBase() {
        if (POOL_BASE == 0L) {
            throw new IllegalStateException(POOL_BASE_ERROR);
        }
        return POOL_BASE;
    }

    /** 槽内绝对地址。 */
    private static long slotAddress(final long base, final int slot) {
        return base + (long) slot * SLOT_BYTES;
    }

    /** 读池内 f64（用 {@code getLong} 取原始位再重建：0 JNI，且不新增 UnsafeAccess 方法）。 */
    private static double readDouble(final long address) {
        return Double.longBitsToDouble(UnsafeAccess.getLong(address));
    }

    /**
     * 读池内 u32。
     *
     * <p>{@code UnsafeAccess.getInt} 在 {@code com.mcchajian.rt} 包内可见（本类在子包），
     * 故按小端把 {@code +40 dead(u32)} 与 {@code +44 reserved(u32)} 一起当 8 字节读，
     * 取低 32 位（x86-64 / MSVC 小端；槽内 +40 起 8 字节恰在 48 B 槽内，不越界）。
     */
    private static int readU32(final long address) {
        return (int) (UnsafeAccess.getLong(address) & 0xFFFFFFFFL);
    }

    /** 读槽内 id（u32，0 = 空槽）。 */
    private static int idOf(final long base, final int slot) {
        return readU32(slotAddress(base, slot) + OFF_ID);
    }

    /** Match the wire ID before and after sampling a native mob slot. */
    static boolean sampleMob(int slot, int id, double[] output) {
        if (id <= 0 || slot < 0 || slot >= POOL_CAPACITY || POOL_BASE == 0 || idOf(POOL_BASE, slot) != id) {
            return false;
        }
        long address = slotAddress(POOL_BASE, slot);
        double x = readDouble(address + OFF_X);
        double y = readDouble(address + OFF_Y);
        double z = readDouble(address + OFF_Z);
        double health = readDouble(address + OFF_HEALTH);
        if (readU32(address + OFF_DEAD) != 0 || idOf(POOL_BASE, slot) != id) return false;
        output[0] = x; output[1] = y; output[2] = z; output[3] = health;
        return true;
    }

    /**
     * 读宿主 tick（{@link NativeBridge#readTicks()}，桥头 {@code tick_index}）。
     *
     * <p>桥未就绪时返回 0（不静默降级成假状态：0 时 {@link #getTicksLived()} 为 0，
     * 与"刚生成"一致；宿主运行时桥一定可用）。
     */
    private static long safeReadTicks() {
        try {
            return NativeBridge.readTicks();
        } catch (RuntimeException bridgeUnavailable) {
            return 0L;
        }
    }

    /** 把 yaw 归一化到 {@code [-180, 180)}（{@link #getFacing()} 用）。 */
    private static float normalizeYaw(final float yaw) {
        float y = yaw % 360.0f;
        if (y >= 180.0f) {
            y -= 360.0f;
        } else if (y < -180.0f) {
            y += 360.0f;
        }
        return y;
    }

    public final double defaultEyeHeight() {
        return dimensions.eyeHeight();
    }

    // ------------------------------------------------------------------
    // 契约点名的真实实现
    // ------------------------------------------------------------------

    @Override
    public Location getLocation() {
        // P6d：返回注入的 McWorld（不再为 null）；坐标优先读 C++ 池（0 JNI）。
        return new Location(getWorld(), getX(), getY(), getZ(), getYaw(), getPitch());
    }

    @Override
    public Location getLocation(final Location from) {
        if (from == null) return null;
        from.setWorld(getWorld());
        from.setX(getX());
        from.setY(getY());
        from.setZ(getZ());
        from.setYaw(getYaw());
        from.setPitch(getPitch());
        return from;
    }

    @Override
    public UUID getUniqueId() {
        return uuid;
    }

    /**
     * 读池前的统一校验：池基址可用，且本实体未被 {@link #remove()} 释放槽。
     *
     * <p>B-6：不再存在"池不可用 → 退回 Java 坐标副本"的路径；池不可用时与
     * {@link #getHealth()} 一样抛 {@link IllegalStateException}（{@link #POOL_BASE_ERROR}）。
     *
     * @return 槽内绝对地址
     * @throws IllegalStateException 池不可用，或实体已 despawn（槽可能已被复用）
     */
    private long requireLiveSlotAddress() {
        if (removed) {
            throw new IllegalStateException("实体已移除（despawn）：槽 " + slot
                    + " 已归还池，坐标/血量不可再读");
        }
        return slotAddress(requirePoolBase(), slot);
    }

    /**
     * 是否死亡：<b>Unsafe 直读 C++ 池</b>的 {@code +40 dead(u32)}（<b>0 JNI</b>）。
     *
     * <p>{@link #remove()} 之后槽已 despawn（id=0、整槽清零），池内 dead 位不再表达
     * "已移除"；此时以 Java 侧 {@code removed} 标记为准返回 {@code true}（见 {@link #isValid()}）。
     */
    @Override
    public boolean isDead() {
        if (removed) {
            return true;
        }
        return readU32(requireLiveSlotAddress() + OFF_DEAD) != 0;
    }

    @Override
    public boolean isValid() {
        return !isDead();
    }

    @Override
    public EntityType getType() {
        return type;
    }

    @Override
    public int getEntityId() {
        return entityId;
    }

    /**
     * 移除实体：把槽 {@code despawn} 归还 C++ 池（槽泄漏整改 R1）。
     *
     * <p>despawn 后槽 id=0、整槽清零，后续 {@code entitySpawn} 可复用该槽；Java 侧
     * {@code removed} 标记保持 {@code remove() → isValid()==false}（且 {@code isDead()==true}）
     * 的语义不被槽复用翻转。1 次 JNI；幂等。
     */
    @Override
    public void remove() {
        synchronized (PASSENGER_LOCK) {
            if (removed) return;
            removed = true;
            detachPassengers();
        }
        // P5：从活实体表摘除（World.getEntities 快照立即不再包含本句柄）。
        synchronized (LIVE) {
            LIVE.remove(Integer.valueOf(slot), this);
        }
        NativeBridge.entityDespawn(slot);
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public double getX() {
        // B-6：坐标只读 C++ 池（池里已存 x/y/z，0 JNI）；Java 已无坐标副本。
        return readDouble(requireLiveSlotAddress() + OFF_X);
    }

    @Override
    public double getY() {
        return readDouble(requireLiveSlotAddress() + OFF_Y);
    }

    @Override
    public double getZ() {
        return readDouble(requireLiveSlotAddress() + OFF_Z);
    }

    // ------------------------------------------------------------------
    // 血量（契约 entity-pool-v1 §3：状态由 C++ 池持有；读 0 JNI，写 1 次 JNI）
    // ------------------------------------------------------------------

    /**
     * 当前血量：<b>Unsafe 直读 C++ 池</b>的 {@code +32 health(f64)}（<b>0 JNI</b>）。
     *
     * <p>Java 侧不再持有任何血量字段，也不做 {@code max/扣减/<=0} 计算。
     *
     * @throws IllegalStateException 池基址环境变量缺失（宿主未导出实体池），或实体已移除
     */
    public double getHealth() {
        return readDouble(requireLiveSlotAddress() + OFF_HEALTH);
    }

    /**
     * 直接设置血量（C++ 侧做 {@code max(0,h)}，{@code <=0} 置死亡）。
     *
     * <p>写路径：{@link NativeBridge#entitySetHealth(int, double)}（1 次 JNI）。
     *
     * @param health 新血量
     * @throws IllegalStateException 池不可用，或实体已移除
     */
    public void setHealth(final double health) {
        requireLiveSlotAddress();
        NativeBridge.entitySetHealth(slot, health);
    }

    /**
     * 扣血；{@code 0} 封底并置死亡标记，全部由 C++ 池结算（1 次 JNI）。只改状态，
     * <b>不</b>派发任何事件（{@code EntityDamageEvent}/{@code EntityDeathEvent} 的派发由驱动方负责）。
     *
     * <p>P6d：返回类型为 {@code void}，与 {@link org.bukkit.entity.Player#damage(double)}
     * 对齐（{@code McPlayer} 直接继承本方法实现该接口）；血量请用 {@link #getHealth()} 读取。
     *
     * @param amount 伤害量（C++ 侧只在 {@code >0} 且未死亡时结算）
     * @throws IllegalStateException 池不可用，或实体已移除
     */
    public void damage(final double amount) {
        requireLiveSlotAddress();
        NativeBridge.entityDamage(slot, amount);
    }

    /** C++ 实体池槽号（包内诊断/探针用；外部 API 请用 {@link #getEntityId()}）。 */
    int poolSlot() {
        return slot;
    }

    // ------------------------------------------------------------------
    // P22（combat-sidecar-v1）：真实战斗语义（攻击判定 / 无敌帧 / 击退 / 死亡掉落记录）
    //
    // 真值全部在 C++ 战斗侧车（combat.h）：hurt_until_tick / velocity / last_damage /
    // last_hurt_by_id / invulnerable / drop_count。Java 只做 0-JNI 直读直写 + 驱动
    // 既有 JNI 落点（entityDamage 的请求信箱）。事件派发仍留给驱动方（与 damage() 同策）。
    // ------------------------------------------------------------------

    /** 战斗读写的槽号校验：已移除实体拒绝（槽可能已被复用）。 */
    private int requireCombatSlot() {
        requireLiveSlotAddress();
        return slot;
    }

    /** 剩余无敌帧 tick（0 = 无无敌帧；对应 vanilla {@code hurt_time}）。 */
    public int getHurtTime() {
        return CombatState.hurtTime(requireCombatSlot());
    }

    /**
     * 剩余免伤 tick（LivingEntity API 的数据源）。
     *
     * <p>语义：C++ 存「受伤锁定的绝对 tick」，此处换算剩余值；{@code >0} 时
     * {@link #attackEntity} 会被 C++ 判为 {@link CombatState#RESULT_IMMUNE}。
     */
    public int getNoDamageTicks() {
        return getHurtTime();
    }

    /**
     * 设置剩余免伤 tick（从**当前宿主 tick** 起算；{@code <=0} 清除）。
     *
     * <p>只改无敌帧状态，不改血量、不派发事件；0 JNI。
     */
    public void setNoDamageTicks(final int ticks) {
        requireCombatSlot();
        CombatState.setNoDamageTicks(slot, ticks);
    }

    /** 上次受到的伤害值（0 = 从未受伤，是真实初值）。 */
    public double getLastDamage() {
        return CombatState.lastDamage(requireCombatSlot());
    }

    /** 设置"上次受到的伤害值"（不扣血；与 Bukkit {@code setLastDamage} 语义一致）。 */
    public void setLastDamage(final double damage) {
        requireCombatSlot();
        CombatState.setLastDamage(slot, damage);
    }

    /** 上次伤害来源的**池实体 id**（0 = 无）。 */
    public int getLastHurtByEntityId() {
        return CombatState.lastHurtByEntityId(requireCombatSlot());
    }

    /**
     * 上次伤害来源的实体句柄：按池实体 id 在活实体登记表里反查。
     *
     * @return 来源句柄；{@code null} = 从未受伤 / 来源已 despawn（真实语义，不编造）
     */
    public org.bukkit.entity.Entity getLastHurtByEntity() {
        final int id = getLastHurtByEntityId();
        if (id == 0) {
            return null;
        }
        synchronized (LIVE) {
            for (final McEntity e : LIVE.values()) {
                if (!e.removed && e.poolIdEquals(id)) {
                    return e;
                }
            }
        }
        return null;
    }

    /** 最近一次死亡记录的掉落数量（简版：只记录，不生成 Item 实体；见 combat.h 限制）。 */
    public int getDeathDropCount() {
        return CombatState.dropCount(requireCombatSlot());
    }

    /** 池内实体 id 是否等于 {@code id}（活实体才可读；已移除返回 false）。 */
    private boolean poolIdEquals(final int id) {
        try {
            return readU32(requireLiveSlotAddress() + OFF_ID) == id;
        } catch (IllegalStateException removedOrUnavailable) {
            return false;
        }
    }

    /**
     * 对目标发动一次攻击（<b>真实战斗语义</b>，由 C++ {@code mc_combat_attack} 结算）。
     *
     * <p>结算顺序（见 {@code native/src/bridge/combat.h}）：参数/槽有效性 → 免伤位 →
     * 无敌帧（{@code hurt_time > 0} 免疫）→ 击退（写目标速度）→ 扣血 → 死亡标记 +
     * 掉落数量记录。致死时目标 {@link #isDead()} 为 true（由 C++ 池置位）。
     *
     * <p><b>不派发事件</b>：与 {@link #damage(double)} 同策略，{@code EntityDamageEvent}/
     * {@code EntityDeathEvent} 由驱动方（探针/监听器）派发，避免递归。
     *
     * <p>传输：先 0-JNI 武装 C++ 侧车请求信箱，再调用既有 {@code entityDamage} JNI
     * （宿主 RegisterNatives 表在 host 写域，禁止新增 JNI 方法）。
     *
     * @param target 目标实体（必须是本运行时的 {@link McEntity}）
     * @param damage 伤害值（&lt;=0 / NaN → {@link CombatState#RESULT_BAD_PARAM}）
     * @return {@link CombatState#RESULT_*} 结果码
     * @throws IllegalArgumentException target 不是 McEntity / 参数槽非法
     * @throws IllegalStateException    池或战斗侧车不可用，或实体已移除
     */
    public int attackEntity(final org.bukkit.entity.Entity target, final double damage) {
        requireCombatSlot();
        if (!(target instanceof McEntity)) {
            throw new IllegalArgumentException("attackEntity: target 必须是本运行时的 McEntity（实际 "
                    + ((target == null) ? "null" : target.getClass().getName()) + "）");
        }
        final McEntity victim = (McEntity) target;
        final int victimSlot = victim.requireCombatSlot();
        CombatState.armAttack(slot);
        return NativeBridge.entityDamage(victimSlot, damage);
    }

    @Override
    public String toString() {
        if (removed) {
            return "McEntity{" + name + "," + type + ",removed}";
        }
        return "McEntity{" + name + "," + type + "," + getX() + "," + getY() + "," + getZ()
                + ",health=" + getHealth() + ",dead=" + isDead() + "}";
    }

    // ------------------------------------------------------------------
    // 其余 Entity 接口方法：安全默认（null/0/false/空集合，不抛异常）
    // ------------------------------------------------------------------    @Override
    public org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin p0) {
        throw new UnsupportedOperationException("not implemented: addAttachment（缺权限附件子系统：本运行时无 PermissionAttachment 存储与权限判定）");
    }

    @Override
    public org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin p0, int p1) {
        throw new UnsupportedOperationException("not implemented: addAttachment（缺权限附件子系统：本运行时无 PermissionAttachment 存储与权限判定）");
    }

    @Override
    public org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin p0, java.lang.String p1, boolean p2) {
        throw new UnsupportedOperationException("not implemented: addAttachment（缺权限附件子系统：本运行时无 PermissionAttachment 存储与权限判定）");
    }

    @Override
    public org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin p0, java.lang.String p1, boolean p2, int p3) {
        throw new UnsupportedOperationException("not implemented: addAttachment（缺权限附件子系统：本运行时无 PermissionAttachment 存储与权限判定）");
    }

    /** The native player transport overrides capacity and publication; ordinary entities stay local. */
    protected int passengerLimit() { return Integer.MAX_VALUE; }
    protected void publishPassengerState() {}
    protected boolean canRide() { return true; }

    private static Entity passengerTarget(Entity entity) {
        if (entity instanceof org.bukkit.entity.Player player && !(entity instanceof McEntity)) {
            return com.mcchajian.rt.command.builtin.CommandSupport.targetPlayer(player);
        }
        return entity;
    }

    private boolean attachPassenger(Entity requested, boolean replace) {
        final Entity passenger = passengerTarget(requested);
        if (passenger == null || passenger == this) return false;
        synchronized (PASSENGER_LOCK) {
            if (removed || !canRide()) return false;
            if (!replace && (passengers.size() >= passengerLimit() || passengers.contains(passenger))) return false;
            if (passenger instanceof McEntity rider) {
                if (rider.removed || !rider.canRide() || getWorld() != rider.getWorld()) return false;
                McEntity ancestor = this;
                int remaining = POOL_CAPACITY;
                while (ancestor != null) {
                    if (ancestor == rider || --remaining < 0) return false;
                    ancestor = ancestor.vehicle instanceof McEntity next ? next : null;
                }
                // Validate before removing the rider from its previous carrier. A
                // full vehicle or a proposed cycle must leave the old ride intact.
                if (rider.vehicle instanceof McEntity previous && previous != this) {
                    previous.removePassengerLocked(rider);
                }
            }
            if (replace) clearPassengersLocked();
            passengers.add(passenger);
            if (passenger instanceof McEntity rider) rider.vehicle = this;
            publishPassengerState();
            return true;
        }
    }

    private boolean removePassengerLocked(Entity passenger) {
        if (!passengers.remove(passenger)) return false;
        if (passenger instanceof McEntity rider && rider.vehicle == this) rider.vehicle = null;
        publishPassengerState();
        return true;
    }

    private boolean clearPassengersLocked() {
        if (passengers.isEmpty()) return false;
        for (Entity passenger : passengers) {
            if (passenger instanceof McEntity rider && rider.vehicle == this) rider.vehicle = null;
        }
        passengers.clear();
        return true;
    }

    /** Remove both incoming and outgoing links on a disconnect, despawn or world switch. */
    public final void detachPassengers() {
        synchronized (PASSENGER_LOCK) {
            leaveVehicleLocked();
            if (clearPassengersLocked()) publishPassengerState();
        }
    }

    @Override
    public boolean addPassenger(Entity passenger) {
        return attachPassenger(passenger, false);
    }

    @Override
    public boolean addScoreboardTag(java.lang.String p0) {
        if (p0 == null) {
            return false;
        }
        return this.scoreboardTags.add(p0);
    }

    @Override
    public net.kyori.adventure.text.event.HoverEvent<net.kyori.adventure.text.event.HoverEvent.ShowEntity> asHoverEvent() {
        throw new UnsupportedOperationException("not implemented: asHoverEvent（缺 Adventure HoverEvent.ShowEntity 构造支持：生成壳无真实实现）");
    }

    @Override
    public net.kyori.adventure.text.event.HoverEvent<net.kyori.adventure.text.event.HoverEvent.ShowEntity> asHoverEvent(java.util.function.UnaryOperator<net.kyori.adventure.text.event.HoverEvent.ShowEntity> p0) {
        throw new UnsupportedOperationException("not implemented: asHoverEvent（缺 Adventure HoverEvent.ShowEntity 构造支持：生成壳无真实实现）");
    }

    @Override
    public void broadcastHurtAnimation(java.util.Collection<org.bukkit.entity.Player> p0) {
    }

    @Override
    public void clearResourcePacks() {
    }

    @Override
    public void clearTitle() {
    }

    @Override
    public void closeDialog() {
    }

    @Override
    public boolean collidesAt(org.bukkit.Location p0) {
        throw new UnsupportedOperationException("not implemented: collidesAt（缺碰撞/物理子系统：native 无实体碰撞查询）");
    }

    @Override
    public org.bukkit.entity.Entity copy() {
        throw new UnsupportedOperationException("not implemented: copy（缺实体工厂/复制子系统：native 无实体复制接口）");
    }

    @Override
    public org.bukkit.entity.Entity copy(org.bukkit.Location p0) {
        throw new UnsupportedOperationException("not implemented: copy（缺实体工厂/复制子系统：native 无实体复制接口）");
    }

    @Override
    public org.bukkit.entity.EntitySnapshot createSnapshot() {
        throw new UnsupportedOperationException("not implemented: createSnapshot（缺 EntitySnapshot 实现）");
    }

    @Override
    public net.kyori.adventure.text.Component customName() {
        // 真实实现：Adventure 组件视图，未设置自定义名时为 null（Bukkit 语义真实初值）。
        return this.customNameComponent;
    }

    @Override
    public void customName(net.kyori.adventure.text.Component p0) {
        this.customNameComponent = p0;
        this.customName = (p0 == null) ? null : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(p0);
    }

    @Override
    public void deleteMessage(net.kyori.adventure.chat.SignedMessage.Signature p0) {
    }

    @Override
    public void deleteMessage(net.kyori.adventure.chat.SignedMessage p0) {
    }

    @Override
    public boolean eject() {
        synchronized (PASSENGER_LOCK) {
            if (!clearPassengersLocked()) return false;
            publishPassengerState();
            return true;
        }
    }

    @Override
    public net.kyori.adventure.audience.Audience filterAudience(java.util.function.Predicate<? super net.kyori.adventure.audience.Audience> p0) {
        throw new UnsupportedOperationException("not implemented: filterAudience（缺 Adventure Audience 子系统）");
    }

    @Override
    public void forEachAudience(java.util.function.Consumer<? super net.kyori.adventure.audience.Audience> p0) {
        throw new UnsupportedOperationException("not implemented: forEachAudience（缺多人/网络收发子系统：本实体无连接客户端）");
    }

    @Override
    public boolean fromMobSpawner() {
        return this.spawnReason == org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.SPAWNER;
    }

    @Override
    public <T> java.util.Optional<T> get(net.kyori.adventure.pointer.Pointer<T> p0) {
        throw new UnsupportedOperationException("not implemented: get（缺 Adventure Pointer 子系统）");
    }

    @Override
    public java.lang.String getAsString() {
        throw new UnsupportedOperationException("not implemented: getAsString（缺实体 NBT/快照序列化子系统）");
    }

    @Override
    public org.bukkit.util.BoundingBox getBoundingBox() {
        // 真实实现：BoundingBox 已手写真实（skip-runtime），尺寸取 self.width/height
        //（PLAYER/ZOMBIE 的 vanilla 尺寸；其它类型在此抛带原因的 UOE，不猜尺寸），
        // 世界坐标取 C++ 池（0 JNI）。
        final double w = getWidth();
        final double h = getHeight();
        final double px = getX();
        final double py = getY();
        final double pz = getZ();
        final double half = w * 0.5d;
        return new org.bukkit.util.BoundingBox()
                .resize(px - half, py, pz - half, px + half, py + h, pz + half);
    }

    @Override
    public org.bukkit.Chunk getChunk() {
        return getLocation().getChunk();
    }

    @Override
    public java.lang.String getCustomName() {
        return this.customName;
    }

    @Override
    public <T> T getData(io.papermc.paper.datacomponent.DataComponentType.Valued<T> p0) {
        throw new UnsupportedOperationException("not implemented: getData（缺 DataComponent 子系统：native/Java 均无物品组件表）");
    }

    @Override
    public <T> T getDataOrDefault(io.papermc.paper.datacomponent.DataComponentType.Valued<? extends T> p0, T p1) {
        throw new UnsupportedOperationException("not implemented: getDataOrDefault（缺 DataComponent 子系统：native/Java 均无物品组件表）");
    }

    @Override
    public java.util.Set<org.bukkit.permissions.PermissionAttachmentInfo> getEffectivePermissions() {
        throw new UnsupportedOperationException("not implemented: getEffectivePermissions（缺权限子系统：本运行时无权限计算）");
    }

    @Override
    public org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason getEntitySpawnReason() {
        return this.spawnReason;
    }

    @Override
    public org.bukkit.block.BlockFace getFacing() {
        final float y = normalizeYaw(getYaw());
        if (y >= -45.0f && y < 45.0f) {
            return org.bukkit.block.BlockFace.SOUTH;
        }
        if (y >= 45.0f && y < 135.0f) {
            return org.bukkit.block.BlockFace.WEST;
        }
        if (y >= -135.0f && y < -45.0f) {
            return org.bukkit.block.BlockFace.EAST;
        }
        return org.bukkit.block.BlockFace.NORTH;
    }

    @Override
    public float getFallDistance() {
        // P22：真实数据源 = C++ 战斗侧车（combat.h，0 JNI 直读）。
        return CombatState.fallDistance(requireCombatSlot());
    }

    @Override
    public int getFireTicks() {
        // P22：剩余燃烧 tick 由「fire_until 绝对 tick - 宿主 tick」换算（0 = 未燃烧）。
        return CombatState.fireTicks(requireCombatSlot());
    }

    @Override
    public int getFreezeTicks() {
        return this.freezeTicks;
    }

    @Override
    public double getHeight() {
        double value = dimensions.height();
        if (Double.isNaN(value)) throw new IllegalStateException("Unknown entity size");
        return value;
    }

    @Override
    public org.bukkit.event.entity.EntityDamageEvent getLastDamageCause() {
        return this.lastDamageCause;
    }

    @Override
    public int getMaxFireTicks() {
        throw new UnsupportedOperationException("not implemented: getMaxFireTicks（缺实体火免疫/最大燃烧 tick 数据表：全仓无该 vanilla 数据）");
    }

    @Override
    public int getMaxFreezeTicks() {
        throw new UnsupportedOperationException("not implemented: getMaxFreezeTicks（缺实体冻结上限数据表：全仓无该 vanilla 数据）");
    }

    @Override
    public java.util.List<org.bukkit.metadata.MetadataValue> getMetadata(java.lang.String p0) {
        final java.util.List<org.bukkit.metadata.MetadataValue> values = this.metadata.get(p0);
        return values == null
                ? java.util.Collections.<org.bukkit.metadata.MetadataValue>emptyList()
                : new java.util.ArrayList<>(values);
    }

    @Override
    public java.util.List<org.bukkit.entity.Entity> getNearbyEntities(double dx, double dy, double dz) {
        var world = getWorld();
        if (world == null) return new java.util.ArrayList<>();
        var body = getBoundingBox();
        var bounds = new org.bukkit.util.BoundingBox(
                body.getMinX() - dx, body.getMinY() - dy, body.getMinZ() - dz,
                body.getMaxX() + dx, body.getMaxY() + dy, body.getMaxZ() + dz);
        return new java.util.ArrayList<>(world.getNearbyEntities(bounds, other -> other != this));
    }

    @Override
    public <T> T getOrDefault(net.kyori.adventure.pointer.Pointer<T> p0, T p1) {
        throw new UnsupportedOperationException("not implemented: getOrDefault（缺 Adventure Pointer 子系统）");
    }

    @Override
    public <T> T getOrDefaultFrom(net.kyori.adventure.pointer.Pointer<T> p0, java.util.function.Supplier<? extends T> p1) {
        throw new UnsupportedOperationException("not implemented: getOrDefaultFrom（缺 Adventure Pointer 子系统）");
    }

    @Override
    public org.bukkit.Location getOrigin() {
        return this.origin.clone();
    }

    @Override
    public org.bukkit.entity.Entity getPassenger() {
        synchronized (PASSENGER_LOCK) {
            return passengers.isEmpty() ? null : passengers.get(0);
        }
    }

    @Override
    public java.util.List<org.bukkit.entity.Entity> getPassengers() {
        synchronized (PASSENGER_LOCK) { return new java.util.ArrayList<>(passengers); }
    }

    @Override
    public org.bukkit.persistence.PersistentDataContainer getPersistentDataContainer() {
        var state = persistentValues;
        if (state == null) {
            synchronized (this) {
                state = persistentValues;
                if (state == null) persistentValues = state = new EntityValues();
            }
        }
        return state.data();
    }

    protected final void restoreEntityValues(byte[] bytes) {
        persistentValues = new EntityValues(bytes);
    }

    protected final synchronized void reloadEntityValues(com.mcchajian.rt.inventory.Nbt.CompoundTag document) {
        if (persistentValues == null) persistentValues = new EntityValues();
        persistentValues.reload(document);
    }

    protected final byte[] savedEntityValues() {
        var state = persistentValues;
        return state == null ? null : state.changes();
    }

    @Override
    public org.bukkit.inventory.ItemStack getPickItemStack() {
        throw new UnsupportedOperationException("not implemented: getPickItemStack（缺物品实体/ItemStack 数据源：实体池不存物品栈）");
    }

    @Override
    public org.bukkit.block.PistonMoveReaction getPistonMoveReaction() {
        throw new UnsupportedOperationException("not implemented: getPistonMoveReaction（缺活塞推动反应数据表：blocks.json 无该字段）");
    }

    @Override
    public float getPitch() {
        return this.pitch;
    }

    @Override
    public int getPortalCooldown() {
        return this.portalCooldown;
    }

    @Override
    public org.bukkit.entity.Pose getPose() {
        return this.pose;
    }

    @Override
    public io.papermc.paper.threadedregions.scheduler.EntityScheduler getScheduler() {
        throw new UnsupportedOperationException("not implemented: getScheduler（缺 Paper 区域调度器：native tick 循环无 per-entity 调度队列）");
    }

    @Override
    public java.lang.String getScoreboardEntryName() {
        return this.customName != null ? this.customName : getName();
    }

    @Override
    public java.util.Set<java.lang.String> getScoreboardTags() {
        return new java.util.LinkedHashSet<>(this.scoreboardTags);
    }

    @Override
    public org.bukkit.Server getServer() {
        // 真实数据源：宿主注入的单例 Server（Bootstrap → Bukkit.setServer）。
        final org.bukkit.Server server = org.bukkit.Bukkit.getServer();
        if (server == null) {
            throw new IllegalStateException(
                    "not implemented: getServer（Bukkit Server 单例尚未注入：宿主未调用 Bukkit.setServer）");
        }
        return server;
    }

    @Override
    public org.bukkit.entity.SpawnCategory getSpawnCategory() {
        throw new UnsupportedOperationException("not implemented: getSpawnCategory（缺实体→SpawnCategory 数据表：SpawnCategory 枚举无 PLAYER 常量）");
    }

    @Override
    public org.bukkit.Sound getSwimHighSpeedSplashSound() {
        throw new UnsupportedOperationException("not implemented: getSwimHighSpeedSplashSound（缺实体音效表：Sound 常量按实体类型不同，native/数据仓无该表）");
    }

    @Override
    public org.bukkit.Sound getSwimSound() {
        throw new UnsupportedOperationException("not implemented: getSwimSound（缺实体音效表：Sound 常量按实体类型不同，native/数据仓无该表）");
    }

    @Override
    public org.bukkit.Sound getSwimSplashSound() {
        throw new UnsupportedOperationException("not implemented: getSwimSplashSound（缺实体音效表：Sound 常量按实体类型不同，native/数据仓无该表）");
    }

    @Override
    public int getTicksLived() {
        // 真实实现：宿主 tick 差（NativeBridge.readTicks() 由 C++ 桥头 tick_index 提供），
        // 不是 Java 侧自增计数器。
        final long now = safeReadTicks();
        final long lived = now - this.spawnTick;
        return (int) (lived < 0L ? 0L : lived);
    }

    @Override
    public java.util.Set<org.bukkit.entity.Player> getTrackedBy() {
        // 合理空集合：无客户端连接 → 没有跟踪本实体的玩家。
        return java.util.Collections.emptySet();
    }

    @Override
    public java.util.Set<org.bukkit.entity.Player> getTrackedPlayers() {
        // 合理空集合：无客户端连接 → 本实体没有需要跟踪的玩家。
        return java.util.Collections.emptySet();
    }

    @Override
    public org.bukkit.entity.Entity getVehicle() {
        synchronized (PASSENGER_LOCK) { return vehicle; }
    }

    /** Compatibility entry point for older command adapters. Never write a one-sided link. */
    public void bindVehicleForCommand(final Entity carrier) {
        if (carrier == null) leaveVehicle();
        else carrier.addPassenger(this);
    }

    @Override
    public org.bukkit.util.Vector getVelocity() {
        // P22：真实数据源 = C++ 战斗侧车（击退由 mc_combat_attack 写入，0 JNI 直读）。
        return CombatState.velocity(requireCombatSlot());
    }

    @Override
    public net.kyori.adventure.util.TriState getVisualFire() {
        return this.visualFire;
    }

    @Override
    public double getWidth() {
        double value = dimensions.width();
        if (Double.isNaN(value)) throw new IllegalStateException("Unknown entity size");
        return value;
    }

    @Override
    public org.bukkit.World getWorld() {
        // P6d：返回构造时注入的 McWorld 单例。
        return world;
    }

    @Override
    public float getYaw() {
        return this.yaw;
    }

    @Override
    public boolean hasData(io.papermc.paper.datacomponent.DataComponentType p0) {
        throw new UnsupportedOperationException("not implemented: hasData（缺 DataComponent 子系统：native/Java 均无物品组件表）");
    }

    @Override
    public boolean hasFixedPose() {
        // 真实实现：setPose(pose, fixed) 写入的 Java 侧状态位（默认 false = 未固定）。
        return this.fixedPose;
    }

    @Override
    public boolean hasGravity() {
        return this.gravity;
    }

    @Override
    public boolean hasMetadata(java.lang.String p0) {
        return this.metadata.containsKey(p0);
    }

    @Override
    public boolean hasNoPhysics() {
        return this.noPhysics;
    }

    @Override
    public boolean hasPermission(java.lang.String p0) {
        throw new UnsupportedOperationException("not implemented: hasPermission（缺权限子系统：本运行时无权限计算/OP 数据源）");
    }

    @Override
    public boolean hasPermission(org.bukkit.permissions.Permission p0) {
        throw new UnsupportedOperationException("not implemented: hasPermission（缺权限子系统：本运行时无权限计算/OP 数据源）");
    }

    @Override
    public void hideBossBar(net.kyori.adventure.bossbar.BossBar p0) {
    }

    @Override
    public boolean isCustomNameVisible() {
        return this.customNameVisible;
    }

    @Override
    public boolean isEmpty() {
        synchronized (PASSENGER_LOCK) { return passengers.isEmpty(); }
    }

    @Override
    public boolean isFreezeTickingLocked() {
        return this.freezeTickingLocked;
    }

    @Override
    public boolean isFrozen() {
        return this.frozen;
    }

    @Override
    public boolean isGlowing() {
        return this.glowing;
    }

    @Override
    public boolean isInBubbleColumn() {
        throw new UnsupportedOperationException("not implemented: isInBubbleColumn（缺流体判定接口：store 只有方块 state，无流体/气泡柱查询）");
    }

    @Override
    public boolean isInLava() {
        throw new UnsupportedOperationException("not implemented: isInLava（缺流体判定接口：store 只有方块 state，无流体查询）");
    }

    @Override
    public boolean isInPowderedSnow() {
        throw new UnsupportedOperationException("not implemented: isInPowderedSnow（缺流体判定接口：store 只有方块 state，无细雪/实体碰撞查询）");
    }

    @Override
    public boolean isInRain() {
        throw new UnsupportedOperationException("not implemented: isInRain（缺天气状态源：native 主循环未维护天气/降雨状态，未解析 level.dat）");
    }

    @Override
    public boolean isInWater() {
        throw new UnsupportedOperationException("not implemented: isInWater（缺流体判定接口：store 只有方块 state，无 waterlogged/流体查询）");
    }

    @Override
    public boolean isInWaterOrBubbleColumn() {
        throw new UnsupportedOperationException("not implemented: isInWaterOrBubbleColumn（缺流体判定接口：store 只有方块 state，无流体查询）");
    }

    @Override
    public boolean isInWaterOrRain() {
        throw new UnsupportedOperationException("not implemented: isInWaterOrRain（缺流体/天气数据源：native 无流体查询与天气状态）");
    }

    @Override
    public boolean isInWaterOrRainOrBubbleColumn() {
        throw new UnsupportedOperationException("not implemented: isInWaterOrRainOrBubbleColumn（缺流体/天气数据源：native 无流体查询与天气状态）");
    }

    @Override
    public boolean isInWorld() {
        // 真实实现：本句柄构造时注入了世界（McWorld 单例）即“在世界内”。
        return this.world != null;
    }

    @Override
    public boolean isInsideVehicle() {
        synchronized (PASSENGER_LOCK) { return vehicle != null; }
    }

    @Override
    public boolean isInvisible() {
        return this.invisible;
    }

    @Override
    public boolean isInvulnerable() {
        // P22：免伤位在 C++ 战斗侧车（mc_combat_attack 据此返回 MC_COMBAT_INVULNERABLE）。
        return CombatState.invulnerable(requireCombatSlot());
    }

    @Override
    public boolean isOnGround() {
        // Entity 接口只有 getter，没有 setter/物理写入者；池槽 48B 也无 onGround 位，
        // 返回 false 就是假值 → 明确 UOE（待 native 物理/碰撞子系统）。
        throw new UnsupportedOperationException("not implemented: isOnGround（缺物理/碰撞子系统：池槽无 onGround 位，Java 侧无物理写入者）");
    }

    @Override
    public boolean isOp() {
        throw new UnsupportedOperationException("not implemented: isOp（缺 OP 数据源：McServer 的 OP 列表同样是 UOE）");
    }

    @Override
    public boolean isPermissionSet(java.lang.String p0) {
        throw new UnsupportedOperationException("not implemented: isPermissionSet（缺权限子系统：本运行时无权限表）");
    }

    @Override
    public boolean isPermissionSet(org.bukkit.permissions.Permission p0) {
        throw new UnsupportedOperationException("not implemented: isPermissionSet（缺权限子系统：本运行时无权限表）");
    }

    @Override
    public boolean isPersistent() {
        return this.persistent;
    }

    @Override
    public boolean isSilent() {
        return this.silent;
    }

    @Override
    public boolean isSneaking() {
        return this.sneaking;
    }

    @Override
    public boolean isTicking() {
        return this.ticking;
    }

    @Override
    public boolean isTrackedBy(org.bukkit.entity.Player p0) {
        // 合理 false：本运行时没有客户端连接，实体不可能被任何玩家“跟踪/可见”。
        return false;
    }

    @Override
    public boolean isUnderWater() {
        throw new UnsupportedOperationException("not implemented: isUnderWater（缺流体判定接口：store 只有方块 state，无流体查询）");
    }

    @Override
    public boolean isVisibleByDefault() {
        return this.visibleByDefault;
    }

    @Override
    public boolean isVisualFire() {
        return this.visualFire != net.kyori.adventure.util.TriState.NOT_SET
                && this.visualFire == net.kyori.adventure.util.TriState.TRUE;
    }

    @Override
    public boolean leaveVehicle() {
        synchronized (PASSENGER_LOCK) { return leaveVehicleLocked(); }
    }

    private boolean leaveVehicleLocked() {
        if (vehicle == null) return false;
        if (vehicle instanceof McEntity carrier) carrier.removePassengerLocked(this);
        vehicle = null;
        return true;
    }

    @Override
    public void lockFreezeTicks(boolean p0) {
        this.freezeTickingLocked = p0;
    }

    @Override
    public void lookAt(double p0, double p1, double p2, io.papermc.paper.entity.LookAnchor p3) {
        final double dx = p0 - getX();
        final double dy = p1 - getY();
        final double dz = p2 - getZ();
        final double horiz = Math.sqrt(dx * dx + dz * dz);
        this.yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        this.pitch = (float) -Math.toDegrees(Math.atan2(dy, horiz));
    }

    @Override
    public void lookAt(io.papermc.paper.math.Position p0, io.papermc.paper.entity.LookAnchor p1) {
        lookAt(p0.x(), p0.y(), p0.z(), p1);
    }

    @Override
    public net.kyori.adventure.text.Component name() {
        return this.customNameComponent != null
                ? this.customNameComponent
                : net.kyori.adventure.text.Component.text(getName());
    }

    @Override
    public void openBook(net.kyori.adventure.inventory.Book.Builder p0) {
    }

    @Override
    public void openBook(net.kyori.adventure.inventory.Book p0) {
    }

    @Override
    public net.kyori.adventure.util.TriState permissionValue(java.lang.String p0) {
        throw new UnsupportedOperationException("not implemented: permissionValue（缺权限子系统：本运行时无权限表）");
    }

    @Override
    public net.kyori.adventure.util.TriState permissionValue(org.bukkit.permissions.Permission p0) {
        throw new UnsupportedOperationException("not implemented: permissionValue（缺权限子系统：本运行时无权限表）");
    }

    @Override
    public void playEffect(org.bukkit.EntityEffect p0) {
    }

    @Override
    public void playSound(net.kyori.adventure.sound.Sound p0) {
    }

    @Override
    public void playSound(net.kyori.adventure.sound.Sound p0, double p1, double p2, double p3) {
    }

    @Override
    public void playSound(net.kyori.adventure.sound.Sound p0, net.kyori.adventure.sound.Sound.Emitter p1) {
    }

    @Override
    public net.kyori.adventure.pointer.Pointers pointers() {
        throw new UnsupportedOperationException("not implemented: pointers（缺 Adventure Pointer 子系统）");
    }

    @Override
    public void recalculatePermissions() {
        throw new UnsupportedOperationException("not implemented: recalculatePermissions（缺权限子系统：本运行时无权限计算）");
    }

    @Override
    public void removeAttachment(org.bukkit.permissions.PermissionAttachment p0) {
        throw new UnsupportedOperationException("not implemented: removeAttachment（缺权限附件子系统）");
    }

    @Override
    public void removeMetadata(java.lang.String p0, org.bukkit.plugin.Plugin p1) {
        final java.util.List<org.bukkit.metadata.MetadataValue> values = this.metadata.get(p0);
        if (values == null) {
            return;
        }
        values.removeIf(v -> v != null && v.getOwningPlugin() == p1);
        if (values.isEmpty()) {
            this.metadata.remove(p0);
        }
    }

    @Override
    public boolean removePassenger(org.bukkit.entity.Entity p0) {
        Entity passenger = passengerTarget(p0);
        synchronized (PASSENGER_LOCK) { return removePassengerLocked(passenger); }
    }

    @Override
    public void removeResourcePacks(java.lang.Iterable<java.util.UUID> p0) {
    }

    @Override
    public void removeResourcePacks(java.util.UUID p0, java.util.UUID[] p1) {
    }

    @Override
    public void removeResourcePacks(net.kyori.adventure.resource.ResourcePackInfoLike p0, net.kyori.adventure.resource.ResourcePackInfoLike[] p1) {
    }

    @Override
    public void removeResourcePacks(net.kyori.adventure.resource.ResourcePackRequest p0) {
    }

    @Override
    public void removeResourcePacks(net.kyori.adventure.resource.ResourcePackRequestLike p0) {
    }

    @Override
    public boolean removeScoreboardTag(java.lang.String p0) {
        return p0 != null && this.scoreboardTags.remove(p0);
    }

    @Override
    public void resetTitle() {
    }

    @Override
    public void sendActionBar(net.kyori.adventure.text.Component p0) {
    }

    @Override
    public void sendActionBar(net.kyori.adventure.text.ComponentLike p0) {
    }

    @Override
    public void sendMessage(java.lang.String[] p0) {
    }

    @Override
    public void sendMessage(net.md_5.bungee.api.chat.BaseComponent[] p0) {
    }

    @Override
    public void sendMessage(java.lang.String p0) {
    }

    @Override
    public void sendMessage(java.util.UUID p0, java.lang.String[] p1) {
    }

    @Override
    public void sendMessage(java.util.UUID p0, java.lang.String p1) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.chat.SignedMessage p0, net.kyori.adventure.chat.ChatType.Bound p1) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identified p0, net.kyori.adventure.text.Component p1) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identified p0, net.kyori.adventure.text.Component p1, net.kyori.adventure.audience.MessageType p2) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identified p0, net.kyori.adventure.text.ComponentLike p1) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identified p0, net.kyori.adventure.text.ComponentLike p1, net.kyori.adventure.audience.MessageType p2) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identity p0, net.kyori.adventure.text.Component p1) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identity p0, net.kyori.adventure.text.Component p1, net.kyori.adventure.audience.MessageType p2) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identity p0, net.kyori.adventure.text.ComponentLike p1) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identity p0, net.kyori.adventure.text.ComponentLike p1, net.kyori.adventure.audience.MessageType p2) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.text.Component p0) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.text.Component p0, net.kyori.adventure.audience.MessageType p1) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.text.Component p0, net.kyori.adventure.chat.ChatType.Bound p1) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.text.ComponentLike p0) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.text.ComponentLike p0, net.kyori.adventure.audience.MessageType p1) {
    }

    @Override
    public void sendMessage(net.kyori.adventure.text.ComponentLike p0, net.kyori.adventure.chat.ChatType.Bound p1) {
    }

    @Override
    public void sendMessage(net.md_5.bungee.api.chat.BaseComponent p0) {
    }

    @Override
    public void sendPlainMessage(java.lang.String p0) {
    }

    @Override
    public void sendPlayerListFooter(net.kyori.adventure.text.Component p0) {
    }

    @Override
    public void sendPlayerListFooter(net.kyori.adventure.text.ComponentLike p0) {
    }

    @Override
    public void sendPlayerListHeader(net.kyori.adventure.text.Component p0) {
    }

    @Override
    public void sendPlayerListHeader(net.kyori.adventure.text.ComponentLike p0) {
    }

    @Override
    public void sendPlayerListHeaderAndFooter(net.kyori.adventure.text.Component p0, net.kyori.adventure.text.Component p1) {
    }

    @Override
    public void sendPlayerListHeaderAndFooter(net.kyori.adventure.text.ComponentLike p0, net.kyori.adventure.text.ComponentLike p1) {
    }

    @Override
    public void sendResourcePacks(net.kyori.adventure.resource.ResourcePackInfoLike p0, net.kyori.adventure.resource.ResourcePackInfoLike[] p1) {
    }

    @Override
    public void sendResourcePacks(net.kyori.adventure.resource.ResourcePackRequest p0) {
    }

    @Override
    public void sendResourcePacks(net.kyori.adventure.resource.ResourcePackRequestLike p0) {
    }

    @Override
    public void sendRichMessage(java.lang.String p0) {
    }

    @Override
    public void sendRichMessage(java.lang.String p0, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[] p1) {
    }

    @Override
    public <T> void sendTitlePart(net.kyori.adventure.title.TitlePart<T> p0, T p1) {
    }

    @Override
    public void setCustomName(java.lang.String p0) {
        this.customName = p0;
        this.customNameComponent = null;
    }

    @Override
    public void setCustomNameVisible(boolean p0) {
        this.customNameVisible = p0;
    }

    @Override
    public void setFallDistance(float p0) {
        // P22：写入 C++ 战斗侧车（0 JNI）。
        CombatState.setFallDistance(requireCombatSlot(), p0);
    }

    @Override
    public void setFireTicks(int p0) {
        // P22：写入「fire_until 绝对 tick」（0 JNI）；<=0 清除燃烧。
        CombatState.setFireTicks(requireCombatSlot(), p0);
    }

    @Override
    public void setFreezeTicks(int p0) {
        this.freezeTicks = Math.max(0, p0);
    }

    @Override
    public void setGlowing(boolean p0) {
        this.glowing = p0;
    }

    @Override
    public void setGravity(boolean p0) {
        this.gravity = p0;
    }

    @Override
    public void setInvisible(boolean p0) {
        this.invisible = p0;
    }

    @Override
    public void setInvulnerable(boolean p0) {
        // P22：写入 C++ 战斗侧车（0 JNI）；mc_combat_attack 会先查该位。
        CombatState.setInvulnerable(requireCombatSlot(), p0);
    }

    @Override
    public void setLastDamageCause(org.bukkit.event.entity.EntityDamageEvent p0) {
        this.lastDamageCause = p0;
    }

    @Override
    public void setMetadata(java.lang.String p0, org.bukkit.metadata.MetadataValue p1) {
        if (p0 == null || p1 == null) {
            throw new IllegalArgumentException("setMetadata: key/value 不能为 null");
        }
        this.metadata.computeIfAbsent(p0, k -> new java.util.ArrayList<>()).add(p1);
    }

    @Override
    public void setNoPhysics(boolean p0) {
        this.noPhysics = p0;
    }

    @Override
    public void setOp(boolean p0) {
        throw new UnsupportedOperationException("not implemented: setOp（缺 OP 数据源：McServer 的 OP 列表同样是 UOE）");
    }

    @Override
    public boolean setPassenger(org.bukkit.entity.Entity p0) {
        return attachPassenger(p0, true);
    }

    @Override
    public void setPersistent(boolean p0) {
        this.persistent = p0;
    }

    @Override
    public void setPortalCooldown(int p0) {
        this.portalCooldown = p0;
    }

    @Override
    public void setPose(org.bukkit.entity.Pose p0) {
        this.pose = (p0 == null) ? org.bukkit.entity.Pose.STANDING : p0;
    }

    @Override
    public void setPose(org.bukkit.entity.Pose p0, boolean p1) {
        // p1 = fixed：姿态是否被强制固定（Paper setPose(pose, fixed)，与重力无关）。
        this.pose = (p0 == null) ? org.bukkit.entity.Pose.STANDING : p0;
        this.fixedPose = p1;
    }

    @Override
    public void setRotation(float p0, float p1) {
        this.yaw = p0;
        this.pitch = p1;
    }

    @Override
    public void setSilent(boolean p0) {
        this.silent = p0;
    }

    @Override
    public void setSneaking(boolean p0) {
        this.sneaking = p0;
    }

    @Override
    public void setTicksLived(int p0) {
        // 真实实现：把 Java 侧年龄基准换算到宿主 tick（不小于 0）。
        this.spawnTick = safeReadTicks() - Math.max(0, p0);
    }

    @Override
    public void setVelocity(org.bukkit.util.Vector p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("setVelocity: vector 不能为 null");
        }
        // P22：写入 C++ 战斗侧车（0 JNI）；getVelocity 读同一份真值。
        CombatState.setVelocity(requireCombatSlot(), p0.getX(), p0.getY(), p0.getZ());
    }

    @Override
    public void setVisibleByDefault(boolean p0) {
        this.visibleByDefault = p0;
    }

    @Override
    public void setVisualFire(boolean p0) {
        this.visualFire = p0
                ? net.kyori.adventure.util.TriState.TRUE
                : net.kyori.adventure.util.TriState.FALSE;
    }

    @Override
    public void setVisualFire(net.kyori.adventure.util.TriState p0) {
        this.visualFire = (p0 == null) ? net.kyori.adventure.util.TriState.NOT_SET : p0;
    }

    @Override
    public void showBossBar(net.kyori.adventure.bossbar.BossBar p0) {
    }

    @Override
    public void showDialog(net.kyori.adventure.dialog.DialogLike p0) {
    }

    @Override
    public void showTitle(net.kyori.adventure.title.Title p0) {
    }

    @Override
    public boolean spawnAt(org.bukkit.Location p0) {
        throw new UnsupportedOperationException("not implemented: spawnAt（缺实体重新生成子系统：需要 native 坐标写接口与生成事件链）");
    }

    @Override
    public boolean spawnAt(org.bukkit.Location p0, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p1) {
        throw new UnsupportedOperationException("not implemented: spawnAt（缺实体重新生成子系统：需要 native 坐标写接口与生成事件链）");
    }

    @Override
    public org.bukkit.entity.Entity.Spigot spigot() {
        throw new UnsupportedOperationException("not implemented: spigot（缺 Entity.Spigot 实现：接口方法依赖未实现子系统）");
    }

    @Override
    public void stopSound(net.kyori.adventure.sound.Sound p0) {
    }

    @Override
    public void stopSound(net.kyori.adventure.sound.SoundStop p0) {
    }

    @Override
    public net.kyori.adventure.text.Component teamDisplayName() {
        throw new UnsupportedOperationException("not implemented: teamDisplayName（缺计分板队伍子系统：native/Java 均无记分板数据）");
    }

    @Override
    public boolean teleport(org.bukkit.Location p0) {
        throw new UnsupportedOperationException("not implemented: teleport（缺 native 实体坐标写接口：entity-pool 契约未导出 setPosition）");
    }

    @Override
    public boolean teleport(org.bukkit.Location p0, io.papermc.paper.entity.TeleportFlag[] p1) {
        throw new UnsupportedOperationException("not implemented: teleport（缺 native 实体坐标写接口：entity-pool 契约未导出 setPosition）");
    }

    @Override
    public boolean teleport(org.bukkit.Location p0, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause p1) {
        throw new UnsupportedOperationException("not implemented: teleport（缺 native 实体坐标写接口：entity-pool 契约未导出 setPosition）");
    }

    @Override
    public boolean teleport(org.bukkit.Location p0, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause p1, io.papermc.paper.entity.TeleportFlag[] p2) {
        throw new UnsupportedOperationException("not implemented: teleport（缺 native 实体坐标写接口：entity-pool 契约未导出 setPosition）");
    }

    @Override
    public boolean teleport(org.bukkit.entity.Entity p0) {
        throw new UnsupportedOperationException("not implemented: teleport（缺 native 实体坐标写接口：entity-pool 契约未导出 setPosition）");
    }

    @Override
    public boolean teleport(org.bukkit.entity.Entity p0, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause p1) {
        throw new UnsupportedOperationException("not implemented: teleport（缺 native 实体坐标写接口：entity-pool 契约未导出 setPosition）");
    }

    @Override
    public java.util.concurrent.CompletableFuture<java.lang.Boolean> teleportAsync(org.bukkit.Location p0) {
        throw new UnsupportedOperationException("not implemented: teleportAsync（缺实体坐标写接口/异步调度：native 无 per-entity 调度）");
    }

    @Override
    public java.util.concurrent.CompletableFuture<java.lang.Boolean> teleportAsync(org.bukkit.Location p0, io.papermc.paper.entity.TeleportFlag[] p1) {
        throw new UnsupportedOperationException("not implemented: teleportAsync（缺实体坐标写接口/异步调度：native 无 per-entity 调度）");
    }

    @Override
    public java.util.concurrent.CompletableFuture<java.lang.Boolean> teleportAsync(org.bukkit.Location p0, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause p1) {
        throw new UnsupportedOperationException("not implemented: teleportAsync（缺实体坐标写接口/异步调度：native 无 per-entity 调度）");
    }

    @Override
    public java.util.concurrent.CompletableFuture<java.lang.Boolean> teleportAsync(org.bukkit.Location p0, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause p1, io.papermc.paper.entity.TeleportFlag[] p2) {
        throw new UnsupportedOperationException("not implemented: teleportAsync（缺实体坐标写接口/异步调度：native 无 per-entity 调度）");
    }

    @Override
    public boolean wouldCollideUsing(org.bukkit.util.BoundingBox p0) {
        throw new UnsupportedOperationException("not implemented: wouldCollideUsing（缺碰撞箱子系统：native 无碰撞箱数据）");
    }

}
