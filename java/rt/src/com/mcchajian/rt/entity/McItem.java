package com.mcchajian.rt.entity;

import com.mcchajian.rt.bukkit.EntityExposure;

import java.util.UUID;

import org.bukkit.Location;
import org.bukkit.entity.Item;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.UnsafeAccess;
import com.mcchajian.rt.inventory.ItemComponentCodec;
import com.mcchajian.rt.inventory.ItemMetaImpl;
import com.mcchajian.rt.inventory.ItemRegistryIds;

/**
 * P1-10：{@link org.bukkit.entity.Item} 的<b>真实类</b>实现（掉落物实体）。
 *
 * <p>真值全部在 C++ 的 ITEMDROP 并行 SoA 侧车（{@code native/src/bridge/itemdrop.h}）：
 * core 槽（48 B，与冻结实体池槽同布局）存 wire entity id / 坐标 / 血量 / 死亡；
 * extra 槽（64 B）存 itemId / count / pickupDelay / age / 速度 / flags。
 * Java 侧用 {@link com.mcchajian.rt.UnsafeAccess} <b>0 JNI</b> 直读直写。
 *
 * <p>玩法计算归属（C++优先准则）：
 * <ul>
 *   <li><b>C++</b>：重力/落地碰撞、合并、5 分钟超时、虚空回收、拾取判定
 *       （{@code mc_itemdrop_spawn/tick/pickup}，见 itemdrop.cpp）；</li>
 *   <li><b>Java</b>：本类只做 Bukkit API 的字段映射 + {@code collectItem} 这一个
 *       "进背包"事务（背包系统本来就在 Java 运行时）；不重复实现物理/合并。</li>
 * </ul>
 *
 * <p><b>限制（写下来，不冒充 vanilla）</b>：不占冻结实体池的 64 槽（改走独立的
 * 128 槽 ITEMDROP 表，见 itemdrop.h）；物品组件（DataComponentPatch）<b>已实现</b>：
 * {@link #spawn} 把 ItemStack 的组件补丁写进侧车 nbt 列，网络层 0x61 Set Entity Data
 * 携带它，拾取 upcall 再解码还原（B2）；owner 按玩家 UUID 限制拾取，thrower 只记录来源；生物拾取路径
 * 未实现（只有玩家拾取）；世界查询按实际维度和已加载区块列出已发布槽位。
 */
public class McItem implements Item {

    // ==================================================================
    // C++ 掉落物侧车布局（native/src/bridge/itemdrop.h；契约 ITEMDROP v4）
    //
    // 布局（进程内稳定；宿主在 JVM_Create 前把侧车基址写进环境变量
    // MCCHAJIAN_ITEMDROP，十进制）：
    //   sidecar + 0       header（128 B；magic 内存字节 "ITEMDROP"、abi=3）
    //   sidecar + 128     core[128]  × 48 B —— **与冻结实体池槽逐字节同布局**
    //                     (+0 id / +4 type / +8 x / +16 y / +24 z / +32 health /
    //                      +40 dead / +44 reserved)
    //   sidecar + 6272    extra[128] × 64 B（itemId/count/pickupDelay/age/速度/NBT…）
    //   sidecar + nbt_offset nbt[4096][4096]（stride/offset 从 header 读；存组件补丁字节）
    //
    // 为什么掉落物不占冻结实体池的 64 槽：掉落物数量经常 >64，塞进池会静默丢失；
    // 详见 itemdrop.h 文件头（"新表"方案）。本类的 {@code ITEM_BASE} 指向 **core[0]**，
    // 而 core 槽与冻结实体池槽**逐字节同布局**（id/type/x/y/z/health/dead），
    // 因此坐标/血量/死亡访问器直接复用 48B 槽的 0 JNI 直读写法。
    // ==================================================================

    /** 侧车 magic（内存字节 "ITEMDROP"；版本号在紧随其后的 abi 字段）。 */
    private static final long ITEMDROP_MAGIC = 0x504F52444D455449L;
    private static final long ITEMDROP_ABI = com.mcchajian.rt.Layout.ITEMDROP_ABI;
    /** 每个 core 槽的字节数（与 entity-pool-v1 的冻结槽布局一致）。 */
    private static final int SLOT_BYTES = 48;
    /** core 槽内偏移（与冻结池槽一致）。 */
    private static final int OFF_ID = 0;
    private static final int OFF_TYPE = 4;
    private static final int OFF_X = 8;
    private static final int OFF_Y = 16;
    private static final int OFF_Z = 24;
    private static final int OFF_HEALTH = 32;
    private static final int OFF_DEAD = 40;
    /** extra 槽内偏移（stride 由 header 给出，当前 64）。 */
    private static final int OFF_ITEM_ID = 0;
    private static final int OFF_COUNT = 4;
    private static final int OFF_PICKUP_DELAY = 8;
    private static final int OFF_AGE = 12;
    private static final int OFF_VX = 16;
    private static final int OFF_VY = 24;
    private static final int OFF_VZ = 32;
    private static final int OFF_FALL = 40;
    private static final int OFF_NBT_LEN = 48;
    private static final int OFF_FLAGS = 52;
    private static final int OFF_FIRE = 56;
    private static final int OFF_THROWER = 60;
    /** header 偏移。 */
    private static final int OFF_H_ABI = 8;
    private static final int OFF_H_CAPACITY = 16;
    private static final int OFF_H_CORE_STRIDE = 24;
    private static final int OFF_H_EXTRA_OFFSET = 32;
    private static final int OFF_H_EXTRA_STRIDE = 40;
    private static final int OFF_H_NBT_OFFSET = 48;
    private static final int OFF_H_NBT_STRIDE = 56;
    private static final int OFF_H_NEXT_ENTITY_ID = 64;
    private static final int OFF_H_SPAWNED = 72;
    /** core.id 的"正在认领"哨兵（0 之外唯一不允许作为真实 id 的值）。 */
    private static final int CLAIM_SENTINEL = -1;
    /** extra.flags 位（与 itemdrop.h 的 MC_ITEMDROP_FLAG_* 一一对应）。 */
    private static final int FLAG_ON_GROUND = 1;
    private static final int FLAG_UNLIMITED_LIFETIME = 1 << 1;
    private static final int FLAG_NO_PLAYER_PICKUP = 1 << 2;
    private static final int FLAG_NO_MOB_PICKUP = 1 << 3;
    private static final int FLAG_NO_AGE = 1 << 4;
    private static final int FLAG_WITHER_REWARD = 1 << 5;
    private static final int WITHER_BONUS_TICKS = 6000;
    /** 桥内实体类型分类（entitypool.h：mc_entity_type_item = 2）。 */
    private static final int ENTITY_TYPE_ITEM = 2;
    /** vanilla ItemEntity 默认值（与 itemdrop.h 常量一致）。 */
    private static final double DEFAULT_ITEM_HEALTH = 5.0d;
    private static final int DEFAULT_PICKUP_DELAY = 10;

    /** 侧车基址（0 = 环境变量缺失/非法，原因见 {@link #ITEM_BASE_ERROR}）。 */
    private static final long SIDECAR_BASE;
    /** core[0] 基址（基类 48B 槽访问器用它）。 */
    private static final long ITEM_BASE;
    /** extra[0] / nbt[0][0] 基址。 */
    private static final long ITEM_EXTRA_BASE;
    private static final long ITEM_NBT_BASE;
    /** 活跃位图基址（NBT 区之后，4096 位 = 512 B；header 给出 nbt offset/stride）。 */
    private static final long ITEM_ACTIVE_BASE;
    /** 容量 / 扩展槽步长（从 header 读，避免 Java 侧再硬编码一份真值）。 */
    private static final int ITEM_CAPACITY;
    private static final int EXTRA_STRIDE;
    /**
     * nbt 槽步长（从 header 读；C++ ITEMDROP ABI v3 当前为 4096 B/槽）。
     *
     * <p>注意：Java 写侧车 nbt 列时必须用**这个步长**，否则 slot&gt;0 的
     * 补丁会写进别的槽的 nbt 区。
     */
    private static final int NBT_STRIDE;
    // Must match mc::drops::kMaxPatchBytes. Only large patches enter the native pool.
    private static final int MAX_PATCH_BYTES = 1024 * 1024;
    /** 基址/布局校验失败的原因（成功时为 {@code null}）。 */
    private static final String ITEM_BASE_ERROR;

    static {
        long base = 0L;
        long coreBase = 0L;
        long extraBase = 0L;
        long nbtBase = 0L;
        int capacity = 0;
        int extraStride = 0;
        int nbtStride = 0;
        String error = null;
        final String raw = System.getenv("MCCHAJIAN_ITEMDROP");
        if (raw == null || raw.trim().isEmpty()) {
            error = "环境变量 MCCHAJIAN_ITEMDROP 未设置：C++ 掉落物侧车未就绪"
                    + "（宿主须在 JVM_Create 前导出侧车基址）";
        } else {
            try {
                base = Long.parseLong(raw.trim());
                if (base <= 0L) {
                    error = "MCCHAJIAN_ITEMDROP 非法（应为十进制正地址）: \"" + raw + "\"";
                    base = 0L;
                }
            } catch (NumberFormatException e) {
                error = "MCCHAJIAN_ITEMDROP 不是十进制 long: \"" + raw + "\"";
                base = 0L;
            }
        }
        if (error == null) {
            final long magic = UnsafeAccess.getLong(base);
            if (magic != ITEMDROP_MAGIC) {
                error = "ITEMDROP 侧车 magic 不符：0x" + Long.toHexString(magic)
                        + "（期望 \"ITEMDROP\"）；C++ 侧未初始化或布局版本不匹配";
            } else {
                final long abi = UnsafeAccess.getLong(base + OFF_H_ABI);
                if (abi != ITEMDROP_ABI) {
                    error = "ITEMDROP 侧车 abi=" + abi + " 与 Java 侧 " + ITEMDROP_ABI
                            + " 不匹配（布局变更必须两端同步）";
                } else {
                    capacity = (int) UnsafeAccess.getLong(base + OFF_H_CAPACITY);
                    extraStride = (int) UnsafeAccess.getLong(base + OFF_H_EXTRA_STRIDE);
                    nbtStride = (int) UnsafeAccess.getLong(base + OFF_H_NBT_STRIDE);
                    if (capacity <= 0 || extraStride < 64 || nbtStride <= 0) {
                        error = "ITEMDROP 侧车 header 布局非法（capacity=" + capacity
                                + " extra_stride=" + extraStride + " nbt_stride=" + nbtStride
                                + "）";
                    } else if (capacity != com.mcchajian.rt.Layout.ITEMDROP_CAPACITY
                            || nbtStride != com.mcchajian.rt.Layout.ITEMDROP_NBT_STRIDE
                            || extraStride != com.mcchajian.rt.Layout.ITEMDROP_EXTRA_STRIDE) {
                        error = "ITEMDROP 侧车布局与生成的 Layout 不一致（capacity=" + capacity
                                + " nbt_stride=" + nbtStride + " extra_stride=" + extraStride
                                + "）；请重新运行 tools/layout/gen_layout.py 并重建两端";
                    } else {
                        coreBase = base + 128L;
                        extraBase = base + UnsafeAccess.getLong(base + OFF_H_EXTRA_OFFSET);
                        nbtBase = base + UnsafeAccess.getLong(base + OFF_H_NBT_OFFSET);
                    }
                }
            }
        }
        SIDECAR_BASE = base;
        ITEM_BASE = coreBase;
        ITEM_EXTRA_BASE = extraBase;
        ITEM_NBT_BASE = nbtBase;
        ITEM_ACTIVE_BASE = nbtBase + (long) capacity * nbtStride;
        ITEM_CAPACITY = capacity;
        EXTRA_STRIDE = extraStride;
        NBT_STRIDE = nbtStride;
        ITEM_BASE_ERROR = error;
    }

    private final String name;
    private final UUID uuid;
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
    private volatile boolean removed;
    /** The packet, hopper and pickup readers ignore this row until its id is published. */
    private volatile boolean staged;
    private ItemStack stagedStack;
    /** Only present during a primary-thread pickup. Preview quantities never touch the sidecar. */
    private ItemPickup pickup;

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
    private boolean sneaking;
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
    private org.bukkit.entity.Pose pose = org.bukkit.entity.Pose.STANDING;
    /** 姿态是否被强制固定（setPose(pose, fixed) 写入）。 */
    private boolean fixedPose;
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
    /** 载具（本实体骑着的实体；null = 未骑乘，是真实初值）。 */
    private org.bukkit.entity.Entity vehicle;
    /** 朝向 yaw（度；世界约定 0=south、90=west）。 */
    private float yaw;
    /** 朝向 pitch（度）。 */
    private float pitch;
    /** 实体尺寸：宽/高/眼高（方块）；NaN = 该类型无尺寸数据（getter 抛 UOE）。 */
    private final double width;
    /** 实体高度。 */
    private final double height;
    /** 实体眼高。 */
    private final double eyeHeight;

    /**
     * 绑定一个已在 C++ ITEMDROP 侧车里占好槽的掉落物实体。
     *
     * <p>槽由 {@link #spawn(ItemStack, Location, com.mcchajian.rt.bukkit.McWorld)}
     * （0 JNI：Java 直接 CAS 认领槽 + 写字段）占好；wire entity id 与 C++ 侧一致
     * （同一个自增分配器）。坐标/血量/死亡后续都读侧车 core 槽（0 JNI）。
     *
     * @param itemSlot     ITEMDROP 表槽号（{@code 0..ITEM_CAPACITY-1}）
     * @param wireEntityId C++ 侧分配的 wire entity id（≥1）
     * @param x            生成坐标 X（仅用于 {@link #getOrigin()} 快照）
     * @param y            生成坐标 Y
     * @param z            生成坐标 Z
     * @param world        所属世界（Bootstrap 注入的 McWorld 单例）
     * @throws IllegalStateException 侧车基址/布局不可用
     */
    McItem(final int itemSlot, final int wireEntityId, final double x, final double y,
           final double z, final com.mcchajian.rt.bukkit.McWorld world) {
        this(itemSlot, wireEntityId, x, y, z, world, null, false);
    }

    private McItem(final int itemSlot, final int wireEntityId, final double x, final double y,
                   final double z, final com.mcchajian.rt.bukkit.McWorld world, final UUID owner,
                   final boolean staged) {
        if (itemSlot < 0 || itemSlot >= ITEM_CAPACITY) {
            throw new IllegalArgumentException("非法掉落物槽号: " + itemSlot);
        }
        if (ITEM_BASE == 0L) {
            throw new IllegalStateException(ITEM_BASE_ERROR);
        }
        this.name = "item#" + wireEntityId;
        this.type = EntityType.ITEM;
        // Keep plugin identity identical to the Add Entity packet's UUID.
        this.uuid = WireEntityUuid.ITEM.encode(wireEntityId);
        this.ownerUuid = owner;
        this.staged = staged;
        this.entityId = wireEntityId;
        this.slot = itemSlot;
        this.world = world;
        this.removed = false;
        // Task-121：Java 侧状态初值（真实初值，不是占位）。
        this.spawnReason = org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM;
        this.origin = new Location(world, x, y, z);
        // vanilla ItemEntity 尺寸 0.25 × 0.25（纸面值），眼高 0.2125。
        this.width = 0.25d;
        this.height = 0.25d;
        this.eyeHeight = 0.2125d;
        // P5：登记到活实体表（槽 → 句柄），供 World 快照/自测用。
        synchronized (LIVE) {
            LIVE.put(Integer.valueOf(itemSlot), this);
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
    private static final java.util.Map<Integer, McItem> LIVE = new java.util.LinkedHashMap<>();

    public static java.util.List<McItem> snapshotInWorld(com.mcchajian.rt.bukkit.McWorld world) {
        return snapshot(world, 0);
    }

    /** A synthetic UUID carries the entire positive wire ID. Match both halves. */
    public static McItem byUuid(com.mcchajian.rt.bukkit.McWorld world, UUID uuid) {
        int id = WireEntityUuid.ITEM.decode(uuid);
        if (id == 0) return null;
        var found = snapshot(world, id);
        return found.isEmpty() ? null : found.getFirst();
    }

    private static java.util.List<McItem> snapshot(com.mcchajian.rt.bukkit.McWorld world, int wanted) {
        if (ITEM_BASE == 0L) return java.util.List.of();
        if (world != null && com.mcchajian.rt.store.StoreView.isAttached()) {
            if (com.mcchajian.rt.bukkit.BukkitBridge.pluginManager() != null && !org.bukkit.Bukkit.isPrimaryThread()) {
                throw new IllegalStateException("Cannot query item entities outside the primary thread");
            }
            try {
                long[] rows = com.mcchajian.rt.NativeBridge.itemDropSnapshot(world.dimensionId(), wanted);
                if (rows == null || rows.length == 0) return java.util.List.of();
                var result = new java.util.ArrayList<McItem>(rows.length / 2);
                for (int i = 0; i < rows.length;) {
                    long key = rows[i++], flags = rows[i++];
                    int slot = (int) key, id = (int) (key >>> 32);
                    boolean owned = (flags & 1) != 0;
                    int owner = i;
                    if (owned) i += 2;
                    if (slot < 0 || slot >= ITEM_CAPACITY || id <= 0 || i > rows.length) {
                        throw new IllegalStateException("Invalid item snapshot");
                    }
                    McItem handle;
                    synchronized (LIVE) {
                        long core = coreAddress(slot);
                        // Never rebind a handle that belongs to an older generation.
                        if (AtomicInt.getVolatile(core + OFF_ID) != id) continue;
                        handle = LIVE.get(slot);
                        if (handle == null || handle.entityId != id || handle.removed || handle.world != world) {
                            UUID pickup = owned ? new UUID(rows[owner], rows[owner + 1]) : null;
                            handle = new McItem(slot, id, readDouble(core + OFF_X),
                                    readDouble(core + OFF_Y), readDouble(core + OFF_Z), world, pickup, false);
                            int thrower = (int) (flags >>> 1);
                            if (thrower > 0) {
                                var player = com.mcchajian.rt.player.PlayerRegistry.get(thrower);
                                if (player != null) handle.throwerUuid = player.getUniqueId();
                            }
                        }
                    }
                    if (!handle.staged && handle.isValid()) result.add(handle);
                }
                return result;
            } catch (UnsatisfiedLinkError olderHost) {
                // Older hosts have no row query. Only Java-created handles are known.
            }
        }
        var result = new java.util.ArrayList<McItem>();
        synchronized (LIVE) {
            for (McItem item : LIVE.values()) {
                if (item.world == world && !item.staged && (wanted == 0 || item.entityId == wanted)
                        && item.isValid()) result.add(item);
            }
        }
        return result;
    }

    public static McItem spawn(final ItemStack stack, final Location location,
                               final com.mcchajian.rt.bukkit.McWorld world) {
        return spawn(stack, location, world, DEFAULT_PICKUP_DELAY);
    }

    /**
     * 生成一个掉落物实体（<b>0 次 JNI</b>）：CAS 认领 ITEMDROP 槽 → 从 C++ 共享
     * 自增分配器取 wire entity id → 直写 core/extra 字段 → 以 volatile 写 id 发布。
     * 之后由 C++ 的 {@code mc_itemdrop_tick} 推进重力/落地/合并/超时，
     * {@code mc_itemdrop_pickup} 负责拾取（回 Java 背包）。
     *
     * <p><b>不伪造</b>：空物品栈 / 无 location / Material 无网络物品 id / 表满
     * 一律抛清晰异常，绝不返回"看起来掉了但实际不存在"的句柄。
     *
     * @param stack       物品栈（数量 = 该实体携带数量；跨 64 的多份由 C++/调用方拆分）
     * @param location    生成位置
     * @param world       所属世界（可为 null：仅表示无世界上下文）
     * @param pickupDelay 拾取延迟（tick，0 = 立即可拾取）
     * @return 真实 {@link McItem} 句柄
     */
    public static McItem spawn(final ItemStack stack, final Location location,
                               final com.mcchajian.rt.bukkit.McWorld world,
                               final int pickupDelay) {
        return spawnInDimension(stack, location, world, pickupDelay, world == null ? 0 : world.dimensionId());
    }

    /** Tag a non-overworld row while it is still private to its producer. */
    public static McItem spawnInDimension(final ItemStack stack, final Location location,
                               final com.mcchajian.rt.bukkit.McWorld world,
                               final int pickupDelay, final int dimension) {
        return spawnInDimension(stack, location, world, pickupDelay, dimension, null);
    }

    public static McItem spawnInDimension(final ItemStack stack, final Location location,
                               final com.mcchajian.rt.bukkit.McWorld world,
                               final int pickupDelay, final int dimension, final UUID owner) {
        return spawnPrepared(stack, location, world, pickupDelay, dimension, owner, null, null);
    }

    /**
     * Reserve capacity and encode components before allowing an inventory debit.
     * The callback receives a private handle. A veto or an exception frees the
     * row, so even a hopper ticking concurrently cannot see a cancelled drop.
     */
    public static McItem spawnPrepared(final ItemStack stack, final Location location,
                               final com.mcchajian.rt.bukkit.McWorld world,
                               final int pickupDelay, final int dimension, final UUID owner,
                               final java.util.function.Predicate<McItem> prepare,
                               final java.util.function.BooleanSupplier commit) {
        return spawnPrepared(stack, location, world, pickupDelay, dimension, owner, prepare, commit, 0);
    }

    /** Publish the extra lifetime before any player or hopper can claim the drop. */
    public static McItem spawnWitherReward(ItemStack stack, Location position,
                                          com.mcchajian.rt.bukkit.McWorld world, int dimension) {
        if (stack == null || stack.isModItem() || stack.getType() != org.bukkit.Material.NETHER_STAR)
            throw new IllegalArgumentException("Expected a Wither star");
        return spawnPrepared(stack, position, world, 10, dimension, null, null, null, FLAG_WITHER_REWARD);
    }

    private static McItem spawnPrepared(final ItemStack stack, final Location location,
                               final com.mcchajian.rt.bukkit.McWorld world,
                               final int pickupDelay, final int dimension, final UUID owner,
                               final java.util.function.Predicate<McItem> prepare,
                               final java.util.function.BooleanSupplier commit, int initialFlags) {
        if (ITEM_BASE == 0L) {
            throw new IllegalStateException(ITEM_BASE_ERROR);
        }
        final var target = world != null && world.dimensionId() == dimension ? world
                : com.mcchajian.rt.bukkit.BukkitBridge.world(dimension);
        if (target == null) throw new IllegalArgumentException("Missing item world " + dimension);
        if (stack == null || stack.isEmpty()) {
            throw new IllegalArgumentException("掉落物物品栈为空（空栈不生成实体）");
        }
        if (location == null) {
            throw new IllegalArgumentException("dropItem 需要 Location（无位置就没有实体）");
        }
        final int itemId;
        if (stack.isModItem()) {
            // 模组物品：网络 item id 取运行时 id（与 /give、背包同步、拾取同一来源）。
            final int runtimeId = stack.getModItemRuntimeId() > 0
                    ? stack.getModItemRuntimeId()
                    : com.mcchajian.rt.inventory.ModItemRegistry.runtimeIdFor(
                            stack.getModItemId());
            if (runtimeId <= 0) {
                throw new IllegalArgumentException(
                        "模组物品无运行时 item id（无法编码进 Item 实体）: "
                                + stack.getModItemId());
            }
            itemId = runtimeId;
        } else {
            final org.bukkit.Material material = stack.getType();
            itemId = ItemRegistryIds.idOf(material);
            if (itemId <= 0) {
                throw new IllegalArgumentException("Material 无网络物品 id（无法编码进 Item 实体）: "
                        + material);
            }
        }
        final int count = Math.max(1, stack.getAmount());
        // 先在**认领槽之前**编码组件补丁。编码失败（超 MAX_PATCH_BYTES / 组件不支持）时
        // 直接抛出，不占槽、不分配 id —— 绝不生成"看起来掉了但组件已被悄悄丢弃"的实体。
        final byte[] componentPatch = encodeSidecarPatch(stack);
        final int slot = claimSlot();
        if (slot < 0) {
            throw new IllegalStateException("掉落物表已满（" + ITEM_CAPACITY
                    + " 个存活实体）；不丢弃物品，调用方应处理背压");
        }
        final int wireId = allocEntityId();
        final long core = coreAddress(slot);
        final long extra = extraAddress(slot);
        // extra（SoA 扩展数据）
        UnsafeAccess.putInt(extra + OFF_ITEM_ID, itemId);
        UnsafeAccess.putInt(extra + OFF_COUNT, count);
        UnsafeAccess.putInt(extra + OFF_PICKUP_DELAY, Math.max(0, pickupDelay));
        UnsafeAccess.putInt(extra + OFF_AGE, 0);
        UnsafeAccess.putLong(extra + OFF_VX, 0L);
        UnsafeAccess.putLong(extra + OFF_VY, 0L);
        UnsafeAccess.putLong(extra + OFF_VZ, 0L);
        UnsafeAccess.putLong(extra + OFF_FALL, 0L);
        UnsafeAccess.putInt(extra + OFF_FLAGS, initialFlags);
        UnsafeAccess.putInt(extra + OFF_FIRE, 0);
        UnsafeAccess.putInt(extra + OFF_THROWER, 0);
        // core（与冻结池槽同布局；id 最后发布）
        UnsafeAccess.putInt(core + OFF_TYPE, ENTITY_TYPE_ITEM);
        UnsafeAccess.putLong(core + OFF_X, Double.doubleToRawLongBits(location.getX()));
        UnsafeAccess.putLong(core + OFF_Y, Double.doubleToRawLongBits(location.getY()));
        UnsafeAccess.putLong(core + OFF_Z, Double.doubleToRawLongBits(location.getZ()));
        UnsafeAccess.putLong(core + OFF_HEALTH,
                Double.doubleToRawLongBits(DEFAULT_ITEM_HEALTH));
        UnsafeAccess.putInt(core + OFF_DEAD, 0);
        try {
            writeSidecarPatch(slot, CLAIM_SENTINEL, componentPatch);
            if (dimension != 0 && !com.mcchajian.rt.NativeBridge.itemDropDimension(slot, wireId, dimension)) {
                throw new IllegalStateException("Invalid item dimension or slot: " + dimension + "/" + slot);
            }
            if (owner != null && !com.mcchajian.rt.NativeBridge.itemDropOwner(slot, wireId, true,
                    true, owner.getMostSignificantBits(), owner.getLeastSignificantBits())) {
                throw new IllegalStateException("Cannot reserve pickup target for item " + wireId);
            }
        } catch (RuntimeException | Error failure) {
            releaseSlot(slot);
            throw failure;
        }
        McItem handle = null;
        boolean published = false;
        try {
            handle = new McItem(slot, wireId, location.getX(), location.getY(), location.getZ(),
                    target, owner, true);
            synchronized (handle) {
                if (prepare != null) {
                    // During the callback Item#getItemStack is a mutable mirror.
                    // Encode its final value before the last fallible operation (the debit).
                    handle.stagedStack = stack.clone();
                    if (!prepare.test(handle) || !handle.isValid()) return null;
                    if (handle.stagedStack.isEmpty()) return null;
                    // Also refresh when setItemStack followed by mutation restored the
                    // original value. The staged mirror is authoritative until publish.
                    handle.setItemStack(handle.stagedStack);
                    handle.stagedStack = null;
                }
                if (commit != null && !commit.getAsBoolean()) return null;
                AtomicInt.putVolatile(core + OFF_ID, wireId);
                handle.staged = false;
                published = true;
                return handle;
            }
        } finally {
            if (!published) {
                if (handle == null) releaseSlot(slot);
                else handle.remove();
            }
        }
    }

    // ------------------------------------------------------------------
    // B2：ItemStack 组件补丁 ↔ C++ 侧车 nbt 列（小组件 0 JNI 直写）
    //
    // 线缆/真值格式：ItemComponentCodec 编码出来的 **DataComponentPatch 字节本体**
    // （不含 count/item_id）。C++ 网络层 0x61 Set Entity Data 把它原样追加在
    // ItemStack(count+itemId) 之后；拾取 upcall 再把同一段字节传回 Java 解码。
    // ------------------------------------------------------------------

    /**
     * 把物品栈的组件补丁编码成侧车 nbt 字节。
     *
     * @param stack 物品栈（不能为空）
     * @return 补丁字节；无任何组件时返回 {@code null}（侧车 nbt_len=0，与改动前逐字节一致）
     * @throws IllegalArgumentException 补丁超过 {@link #MAX_PATCH_BYTES}（显式失败，绝不截断）
     * @throws UnsupportedOperationException 物品带有本运行时编码器不支持的组件（显式失败）
     */
    private static byte[] encodeSidecarPatch(final ItemStack stack) {
        final org.bukkit.inventory.meta.ItemMeta itemMeta = stack.getItemMeta();
        if (!(itemMeta instanceof ItemMetaImpl)) {
            throw new IllegalArgumentException("掉落物组件编码需要 ItemMetaImpl，实际 "
                    + ((itemMeta == null) ? "null" : itemMeta.getClass().getName()));
        }
        final ItemMetaImpl meta = (ItemMetaImpl) itemMeta;
        // Legacy stacks up to 64 retain their existing representation. A
        // larger row is safe only when the component on the wire allows it.
        if (stack.getAmount() > 64 && (!meta.hasMaxStackSize() || stack.getAmount() > meta.getMaxStackSize())) {
            throw new IllegalArgumentException("Oversized item entity requires an explicit max_stack_size");
        }
        if (meta.isEmpty()) {
            return null;
        }
        final byte[] patch = ItemComponentCodec.encodePatch(meta);
        if (patch.length == 0
                || (patch.length == ItemComponentCodec.EMPTY_PATCH.length
                    && java.util.Arrays.equals(patch, ItemComponentCodec.EMPTY_PATCH))) {
            return null;
        }
        if (patch.length > MAX_PATCH_BYTES) {
            throw new IllegalArgumentException("掉落物组件补丁 " + patch.length + " B 超过上限 "
                    + MAX_PATCH_BYTES + " B（拒绝截断：截断会让组件解码失败/静默丢组件）");
        }
        return patch;
    }

    /** A runtime item number is never stable across changes to the installed mods. */
    private static String savedDropKey(int id) {
        return com.mcchajian.rt.inventory.ModItemRegistry.nameOf(id);
    }

    private static int savedDropId(String key) {
        // Loading a world must not register arbitrary item names from that world.
        return com.mcchajian.rt.inventory.ModItemRegistry.runtimeIdFor(key);
    }

    /** Validate a persisted wire patch before native code publishes any restored entity. */
    public static boolean validateSavedPatch(final byte[] patch) {
        return validateSavedStack(patch, 1);
    }

    public static boolean validateSavedStack(final byte[] patch, int count) {
        if (count < 1 || count > 99 || patch == null || patch.length < 2 || patch.length > MAX_PATCH_BYTES ||
                patch[0] < 0 || patch[0] > 32 || patch[1] != 0) return false;
        try {
            // The runtime emits only the component types handled by this codec.
            // Preserve the original bytes after validation rather than resynthesizing metadata.
            var meta = ItemComponentCodec.decodePatch(patch);
            return count <= 64 || meta.hasMaxStackSize() && meta.getMaxStackSize() >= count;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    /** 写侧车 nbt 槽 + nbt_len（{@code patch == null} → 清空 nbt_len）。 */
    private static void writeSidecarPatch(final int slot, final int expectedId, final byte[] patch) {
        final long extra = extraAddress(slot);
        if ((patch != null && patch.length > NBT_STRIDE) || UnsafeAccess.getInt(extra + OFF_NBT_LEN) > NBT_STRIDE) {
            // Large -> inline replacement releases the old charge only after a
            // successful write. A failed reservation must leave the old item intact.
            if (!com.mcchajian.rt.NativeBridge.itemDropPatch(slot, expectedId, patch, true)) {
                throw new IllegalStateException("Cannot reserve item components for slot " + slot);
            }
            return;
        }
        if (patch == null || patch.length == 0) {
            UnsafeAccess.putInt(extra + OFF_NBT_LEN, 0);
            return;
        }
        final long nbt = ITEM_NBT_BASE + (long) slot * NBT_STRIDE;
        // UnsafeAccess 只暴露 get/putShort、get/putInt、get/putLong（无 byte 原语）：
        // 这里按 4 字节字写，最多多写 3 个尾字节（仍在单槽 stride 内，nbt_len 之外的
        // 字节没有任何读者）。
        for (int i = 0; i < patch.length; i += 4) {
            final int n = Math.min(4, patch.length - i);
            int word = 0;
            for (int b = 0; b < n; ++b) {
                word |= (patch[i + b] & 0xFF) << (8 * b);
            }
            UnsafeAccess.putInt(nbt + i, word);
        }
        UnsafeAccess.putInt(extra + OFF_NBT_LEN, patch.length);
    }

    /** 读侧车 nbt 槽（返回 {@code null} = 无补丁）。 */
    private static byte[] readSidecarPatch(final int slot, int expectedId) {
        final int len = UnsafeAccess.getInt(extraAddress(slot) + OFF_NBT_LEN);
        if (len <= 0) {
            return null;
        }
        if (len > MAX_PATCH_BYTES) throw new IllegalStateException("Invalid item component size " + len);
        final byte[] patch = new byte[len];
        if (len > NBT_STRIDE) {
            if (!com.mcchajian.rt.NativeBridge.itemDropPatch(slot, expectedId, patch, false)) {
                throw new IllegalStateException("Missing item components for slot " + slot);
            }
            return patch;
        }
        final long nbt = ITEM_NBT_BASE + (long) slot * NBT_STRIDE;
        for (int i = 0; i < len; i += 4) {
            final int word = UnsafeAccess.getInt(nbt + i);
            final int n = Math.min(4, len - i);
            for (int b = 0; b < n; ++b) {
                patch[i + b] = (byte) (word >>> (8 * b));
            }
        }
        return patch;
    }

    /** 认领一个空槽（CAS 0 → 哨兵）；返回槽号，-1 = 表满。 */
    private static int claimSlot() {
        for (int word = 0; word < (ITEM_CAPACITY + 63) / 64; word++) {
            long free = ~UnsafeAccess.getLongVolatile(ITEM_ACTIVE_BASE + word * 8L);
            while (free != 0) {
                int slot = word * 64 + Long.numberOfTrailingZeros(free);
                if (slot >= ITEM_CAPACITY) return -1;
                free &= free - 1;
                if (AtomicInt.casInt(coreAddress(slot) + OFF_ID, 0, CLAIM_SENTINEL)) {
                    setActiveBit(slot);
                    return slot;
                }
            }
        }
        return -1;
    }

    /** 从 C++ 共享自增分配器取 wire entity id（与实体池同一 id 空间，跳过 0/哨兵）。 */
    private static int allocEntityId() {
        final long address = SIDECAR_BASE + OFF_H_NEXT_ENTITY_ID; // 低 32 位 = 计数器
        for (;;) {
            final int cur = AtomicInt.getVolatile(address);
            int next = cur + 1;
            // ID 1 belongs to the first PLAY session. The same CAS in itemdrop.h
            // serves native drops, pool entities, XP and later players.
            if (next < 2 || next == Integer.MAX_VALUE) next = 2;
            if (AtomicInt.casInt(address, cur, next)) {
                return next;
            }
        }
    }

    /** 释放槽（拾取/超时由 C++ 做；Java 侧的 remove() 也走这里）。 */
    private static void releaseSlot(final int slot) {
        if (slot < 0 || slot >= ITEM_CAPACITY) {
            return;
        }
        final long core = coreAddress(slot);
        final long extra = extraAddress(slot);
        if (UnsafeAccess.getInt(extra + OFF_NBT_LEN) > NBT_STRIDE) {
            writeSidecarPatch(slot, CLAIM_SENTINEL, null);
        }
        for (int off = 0; off < EXTRA_STRIDE; off += 8) {
            UnsafeAccess.putLong(extra + off, 0L);
        }
        UnsafeAccess.putLong(core + OFF_HEALTH, 0L);
        UnsafeAccess.putInt(core + OFF_DEAD, 1);
        // Keep the claim until the bitmap is clean. Otherwise a second producer
        // could reactivate this slot before this release clears its active bit.
        clearActiveBit(slot);
        AtomicInt.putVolatile(core + OFF_ID, 0);
    }

    /** 置活跃位（64 位字 CAS 循环；与 C++ 的 fetch_or 等价）。 */
    private static void setActiveBit(final int slot) {
        final long address = ITEM_ACTIVE_BASE + (long) (slot >>> 6) * 8L;
        final long bit = 1L << (slot & 63);
        for (;;) {
            final long cur = UnsafeAccess.getLongVolatile(address);
            if ((cur & bit) != 0L) {
                return;
            }
            if (AtomicLong.casLong(address, cur, cur | bit)) {
                return;
            }
        }
    }

    /** Clear while still owning the claim sentinel. */
    private static void clearActiveBit(final int slot) {
        final long address = ITEM_ACTIVE_BASE + (long) (slot >>> 6) * 8L;
        final long bit = 1L << (slot & 63);
        for (;;) {
            final long cur = UnsafeAccess.getLongVolatile(address);
            if ((cur & bit) == 0L) {
                return;
            }
            if (AtomicLong.casLong(address, cur, cur & ~bit)) {
                return;
            }
        }
    }

    private static long coreAddress(final int slot) {
        return ITEM_BASE + (long) slot * SLOT_BYTES;
    }

    private static long extraAddress(final int slot) {
        return ITEM_EXTRA_BASE + (long) slot * EXTRA_STRIDE;
    }

    /** 读侧车槽前的校验：侧车可用且本句柄未 remove()。 */
    private boolean ownsSlot() {
        return !removed && AtomicInt.getVolatile(coreAddress(slot) + OFF_ID)
                == (staged ? CLAIM_SENTINEL : entityId);
    }

    private int requireItemSlot() {
        if (!ownsSlot()) {
            throw new IllegalStateException("掉落物已移除（侧车槽已释放）: slot=" + slot);
        }
        if (ITEM_BASE == 0L) {
            throw new IllegalStateException(ITEM_BASE_ERROR);
        }
        return slot;
    }

    /** 侧车 core 槽地址（坐标/血量/死亡/entity id 直读直写用）。 */
    private long requireLiveItemAddress() {
        return coreAddress(requireItemSlot());
    }

    // ==================================================================
    // 0-JNI 原子 int 原语（UnsafeAccess 只提供普通读写；槽认领/实体 id 取号需要 CAS）
    // ==================================================================

    /** Unsafe 的 getIntVolatile / putIntVolatile / compareAndSwapInt 三个句柄。 */
    private static final class AtomicInt {
        private static final Object UNSAFE;
        private static final java.lang.invoke.MethodHandle GET_VOL;
        private static final java.lang.invoke.MethodHandle PUT_VOL;
        private static final java.lang.invoke.MethodHandle CAS;

        static {
            Object unsafe = null;
            java.lang.invoke.MethodHandle getVol = null;
            java.lang.invoke.MethodHandle putVol = null;
            java.lang.invoke.MethodHandle cas = null;
            try {
                final Class<?> uc = Class.forName("sun.misc.Unsafe");
                final java.lang.reflect.Field f = uc.getDeclaredField("theUnsafe");
                f.setAccessible(true);
                unsafe = f.get(null);
                final java.lang.invoke.MethodHandles.Lookup lookup =
                        java.lang.invoke.MethodHandles.lookup();
                getVol = lookup.unreflect(
                        uc.getMethod("getIntVolatile", Object.class, long.class)).bindTo(unsafe);
                putVol = lookup.unreflect(
                        uc.getMethod("putIntVolatile", Object.class, long.class, int.class))
                        .bindTo(unsafe);
                cas = lookup.unreflect(
                        uc.getMethod("compareAndSwapInt", Object.class, long.class, int.class,
                                int.class)).bindTo(unsafe);
            } catch (Throwable t) {
                unsafe = null;
            }
            UNSAFE = unsafe;
            GET_VOL = getVol;
            PUT_VOL = putVol;
            CAS = cas;
        }

        static int getVolatile(final long address) {
            ensure();
            try {
                return (int) GET_VOL.invokeExact((Object) null, address);
            } catch (Throwable t) {
                throw new IllegalStateException("Unsafe.getIntVolatile 失败", t);
            }
        }

        static void putVolatile(final long address, final int value) {
            ensure();
            try {
                PUT_VOL.invokeExact((Object) null, address, value);
            } catch (Throwable t) {
                throw new IllegalStateException("Unsafe.putIntVolatile 失败", t);
            }
        }

        static boolean casInt(final long address, final int expect, final int update) {
            ensure();
            try {
                return (boolean) CAS.invokeExact((Object) null, address, expect, update);
            } catch (Throwable t) {
                throw new IllegalStateException("Unsafe.compareAndSwapInt 失败", t);
            }
        }

        private static void ensure() {
            if (UNSAFE == null) {
                throw new IllegalStateException(
                        "sun.misc.Unsafe 原子原语不可用：掉落物槽认领/实体 id 取号无法进行");
            }
        }
    }
    /** Unsafe 的 64 位 CAS（活跃位图与 C++ 共享，必须原子 RMW）。 */
    private static final class AtomicLong {
        private static final Object UNSAFE;
        private static final java.lang.invoke.MethodHandle CAS;

        static {
            Object unsafe = null;
            java.lang.invoke.MethodHandle cas = null;
            try {
                final Class<?> uc = Class.forName("sun.misc.Unsafe");
                final java.lang.reflect.Field f = uc.getDeclaredField("theUnsafe");
                f.setAccessible(true);
                unsafe = f.get(null);
                cas = java.lang.invoke.MethodHandles.lookup()
                        .unreflect(uc.getMethod("compareAndSwapLong", Object.class, long.class,
                                long.class, long.class)).bindTo(unsafe);
            } catch (Throwable t) {
                unsafe = null;
            }
            UNSAFE = unsafe;
            CAS = cas;
        }

        static boolean casLong(final long address, final long expect, final long update) {
            if (UNSAFE == null) {
                throw new IllegalStateException("sun.misc.Unsafe.compareAndSwapLong 不可用："
                        + "掉落物活跃位图无法与 C++ 同步");
            }
            try {
                return (boolean) CAS.invokeExact((Object) null, address, expect, update);
            } catch (Throwable t) {
                throw new IllegalStateException("Unsafe.compareAndSwapLong 失败", t);
            }
        }
    }

    /** 侧车 core[0] 基址；不可用时抛清晰异常（只在真正需要读槽的路径上调用）。 */
    private static long requirePoolBase() {
        if (ITEM_BASE == 0L) {
            throw new IllegalStateException(ITEM_BASE_ERROR);
        }
        return ITEM_BASE;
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

    /**
     * 实体尺寸表（{@code {宽, 高, 眼高}}，方块）。
     *
     * <p><b>数据源</b>：vanilla 1.21 实体尺寸（Player 0.6×1.8、眼高 1.62；
     * Zombie 0.6×1.95、眼高 1.74）。只列实体池可生成的两种类型；其余类型返回
     * {@code null}，对应 getter 抛带原因的 UOE，<b>不猜尺寸</b>。
     */
    private static double[] dimensionsOf(final EntityType type) {
        if (type == EntityType.PLAYER) {
            return new double[] {0.6d, 1.8d, 1.62d};
        }
        if (type == EntityType.ZOMBIE) {
            return new double[] {0.6d, 1.95d, 1.74d};
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 契约点名的真实实现
    // ------------------------------------------------------------------

    @Override
    public Location getLocation() {
        // P6d：返回注入的 McWorld（不再为 null）；坐标优先读 C++ 池（0 JNI）。
        return new Location(world, getX(), getY(), getZ());
    }

    @Override
    public Location getLocation(final Location from) {
        return new Location(world, getX(), getY(), getZ());
    }

    @Override
    public UUID getUniqueId() {
        return uuid;
    }

    /**
     * 读池前的统一校验：池基址可用，且本实体未被 {@link #remove()} 释放槽。
     *
     * <p>B-6：不再存在"池不可用 → 退回 Java 坐标副本"的路径；池不可用时与
     * {@link #getHealth()} 一样抛 {@link IllegalStateException}（{@link #ITEM_BASE_ERROR}）。
     *
     * @return 槽内绝对地址
     * @throws IllegalStateException 池不可用，或实体已 despawn（槽可能已被复用）
     */
    private long requireLiveSlotAddress() {
        if (!ownsSlot()) {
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
        return !ownsSlot() || readU32(coreAddress(slot) + OFF_DEAD) != 0;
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
    public synchronized void remove() {
        if (removed) return;
        final boolean release = staged || AtomicInt.casInt(coreAddress(slot) + OFF_ID, entityId, CLAIM_SENTINEL);
        removed = true; // 先置标记：即使槽随后被复用，本句柄也不再 valid
        synchronized (LIVE) {
            LIVE.remove(Integer.valueOf(slot), this);
        }
        if (release) releaseSlot(slot);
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
    public int getHealth() {
        // paper Item.getHealth() 返回 int（物品实体耐久=5）；真值在 C++ 侧车 core.health。
        return (int) Math.round(readDouble(requireLiveItemAddress() + OFF_HEALTH));
    }
    /**
     * 直接设置血量（C++ 侧做 {@code max(0,h)}，{@code <=0} 置死亡）。
     *
     * <p>写路径：{@link NativeBridge#entitySetHealth(int, double)}（1 次 JNI）。
     *
     * @param health 新血量
     * @throws IllegalStateException 池不可用，或实体已移除
     */
    public void setHealth(final int health) {
        final long address = requireLiveItemAddress();
        final int clamped = Math.max(0, health);
        UnsafeAccess.putLong(address + OFF_HEALTH, Double.doubleToRawLongBits(clamped));
        UnsafeAccess.putInt(address + OFF_DEAD, (clamped > 0) ? 0 : 1);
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
        if (!(amount > 0.0)) {
            return;
        }
        final long address = requireLiveItemAddress();
        final double hp = readDouble(address + OFF_HEALTH) - amount;
        if (hp <= 0.0) {
            UnsafeAccess.putLong(address + OFF_HEALTH, 0L);
            UnsafeAccess.putInt(address + OFF_DEAD, 1);
        } else {
            UnsafeAccess.putLong(address + OFF_HEALTH, Double.doubleToRawLongBits(hp));
        }
    }
    // ==================================================================
    // P1-10：Bukkit org.bukkit.entity.Item 的真实实现（真值全在 C++ ITEMDROP 侧车）
    //
    // 与"掉落物实体子系统"的边界（不伪造）：
    //   · itemId / count / pickupDelay / age / 速度 / flags 都在 C++ 侧车 extra 槽，
    //     Java 只做 0 JNI 直读直写；物理/合并/超时/拾取判定都在 C++（itemdrop.cpp）。
    //   · 物品组件（DataComponentPatch）**已实现（B2）**：C++ 侧车 nbt 列存的是补丁
    //     字节本体（单槽 4096 B 上限）；网络层 0x61 Set
    //     Entity Data 直接携带它，拾取 upcall 传回 Java 后由
    //     ItemComponentCodec.decodePatch 还原子组件。没有组件时 nbt_len=0（线缆 0,0）。
    // ==================================================================

    /** 掉落物专属的 Java 侧可变状态（C++ 侧车没有的 Bukkit 附加字段）。 */
    private boolean invulnerableItem;
    private volatile java.util.UUID ownerUuid;
    private java.util.UUID throwerUuid;
    private net.kyori.adventure.util.TriState frictionState =
            net.kyori.adventure.util.TriState.NOT_SET;

    /** ITEMDROP 表槽号（包内诊断/自测用；外部 API 请用 {@link #getEntityId()}）。 */
    int poolSlot() {
        return slot;
    }

    // ------------------------------------------------------------------
    // org.bukkit.entity.Item
    // ------------------------------------------------------------------

    /**
     * 实体携带的物品栈（Material + 数量 + 组件）。
     *
     * <p>语义来源：C++ 侧车的 {@code item_id}（网络物品 registry id）与 {@code count}，
     * 0 JNI。数量在 C++ 合并/拾取时会被改写，这里每次读的都是**当前真值**；
     * 组件来自同一槽的 nbt 列（{@link ItemComponentCodec#decodePatch}）。
     *
     * @throws IllegalStateException 侧车槽不可用，或组件补丁解码失败（显式失败，
     *         绝不悄悄返回"名字/附魔被丢掉"的白板物品）
     */
    @Override
    public ItemStack getItemStack() {
        final int itemSlot = requireItemSlot();
        if (stagedStack != null) return stagedStack;
        if (pickup != null && pickup.view != null) return pickup.view;
        final long extra = extraAddress(itemSlot);
        final int itemId = UnsafeAccess.getInt(extra + OFF_ITEM_ID);
        final int count = UnsafeAccess.getInt(extra + OFF_COUNT);
        if (itemId <= 0 || count <= 0) {
            return new ItemStack(org.bukkit.Material.AIR);
        }
        if (com.mcchajian.rt.inventory.ModItemRegistry.isRuntimeId(itemId)) {
            String name = com.mcchajian.rt.inventory.ModItemRegistry.nameOf(itemId);
            if (name != null) return ItemStack.modItem(name, itemId, count);
        }
        final org.bukkit.Material material = materialOfItemId(itemId);
        if (material == null) {
            throw new IllegalStateException("网络物品 id 无对应 Material: " + itemId
                    + "（物品注册表未生成该 id；不能返回假物品）");
        }
        final ItemStack stack = new ItemStack(material, count);
        final byte[] patch = readSidecarPatch(itemSlot, staged ? CLAIM_SENTINEL : entityId);
        if (patch != null) {
            final ItemMetaImpl meta;
            try {
                meta = ItemComponentCodec.decodePatch(patch);
            } catch (RuntimeException decodeFailure) {
                throw new IllegalStateException("掉落物组件补丁解码失败（slot=" + itemSlot
                        + " len=" + patch.length + "）：" + decodeFailure, decodeFailure);
            }
            if (!meta.isEmpty()) {
                stack.setItemMeta(meta);
            }
        }
        return stack;
    }

    /**
     * 替换实体携带的物品（内联组件直接写入 C++ 侧车）。
     *
     * <p>组件补丁与 item_id/count **同一事务**更新：先编码（失败则不写任何字段），
     * 成功预留组件后再写 item_id/count。
     *
     * @throws IllegalArgumentException 物品栈为空 / Material 无网络物品 id /
     *         组件补丁超过 {@link #MAX_PATCH_BYTES}（显式失败，不截断）
     */
    @Override
    public void setItemStack(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            throw new IllegalArgumentException("setItemStack: 物品栈为空（Item 实体必须携带物品）");
        }
        final int itemId = stack.isModItem()
                ? (stack.getModItemRuntimeId() > 0 ? stack.getModItemRuntimeId()
                        : com.mcchajian.rt.inventory.ModItemRegistry.runtimeIdFor(stack.getModItemId()))
                : ItemRegistryIds.idOf(stack.getType());
        if (itemId <= 0) {
            throw new IllegalArgumentException("setItemStack: Material 无网络物品 id: "
                    + stack.getType());
        }
        final byte[] componentPatch = encodeSidecarPatch(stack);
        final int itemSlot = requireItemSlot();
        final long extra = extraAddress(itemSlot);
        writeSidecarPatch(itemSlot, staged ? CLAIM_SENTINEL : entityId, componentPatch);
        if (UnsafeAccess.getInt(extra + OFF_ITEM_ID) != itemId) clearWitherBonus(extra);
        UnsafeAccess.putInt(extra + OFF_ITEM_ID, itemId);
        UnsafeAccess.putInt(extra + OFF_COUNT, Math.max(1, stack.getAmount()));
        if (staged) stagedStack = stack.clone();
        if (pickup != null) pickup.replaced(stack);
    }

    /** 剩余拾取延迟（tick；0 = 可拾取）。真值在 C++ 侧车（每 tick 递减）。 */
    @Override
    public int getPickupDelay() {
        return UnsafeAccess.getInt(extraAddress(requireItemSlot()) + OFF_PICKUP_DELAY);
    }

    /** 设置拾取延迟（tick；负数视为 0）。写 C++ 侧车，0 JNI。 */
    @Override
    public void setPickupDelay(final int delay) {
        UnsafeAccess.putInt(extraAddress(requireItemSlot()) + OFF_PICKUP_DELAY,
                Math.max(0, delay));
    }

    /** 是否永不过期（C++ tick 侧的 flags bit1；写入后 C++ 就不再按 6000 tick 回收）。 */
    @Override
    public void setUnlimitedLifetime(final boolean unlimited) {
        final long extra = extraAddress(requireItemSlot());
        int flags = UnsafeAccess.getInt(extra + OFF_FLAGS);
        flags = unlimited ? (flags | FLAG_UNLIMITED_LIFETIME)
                          : (flags & ~FLAG_UNLIMITED_LIFETIME);
        UnsafeAccess.putInt(extra + OFF_FLAGS, flags);
    }

    /** @see #setUnlimitedLifetime(boolean) */
    @Override
    public boolean isUnlimitedLifetime() {
        return (UnsafeAccess.getInt(extraAddress(requireItemSlot()) + OFF_FLAGS)
                & FLAG_UNLIMITED_LIFETIME) != 0;
    }

    /** 是否会被时间流逝回收（= !unlimited）。 */
    @Override
    public boolean willAge() {
        final int flags = UnsafeAccess.getInt(extraAddress(requireItemSlot()) + OFF_FLAGS);
        return (flags & (FLAG_UNLIMITED_LIFETIME | FLAG_NO_AGE)) == 0;
    }

    @Override
    public void setWillAge(final boolean willAge) {
        final long extra = extraAddress(requireItemSlot());
        int flags = UnsafeAccess.getInt(extra + OFF_FLAGS);
        flags = willAge ? (flags & ~FLAG_NO_AGE) : (flags | FLAG_NO_AGE);
        UnsafeAccess.putInt(extra + OFF_FLAGS, flags);
    }

    /** Owner affects player pickup only. The thrower identifies who created the item. */
    @Override
    public synchronized void setOwner(final java.util.UUID owner) {
        requireLiveSlotAddress();
        if (!com.mcchajian.rt.NativeBridge.itemDropOwner(slot, entityId, staged, owner != null,
                owner == null ? 0 : owner.getMostSignificantBits(),
                owner == null ? 0 : owner.getLeastSignificantBits())) {
            throw new IllegalStateException("Item no longer live: " + entityId);
        }
        this.ownerUuid = owner;
    }

    @Override
    public java.util.UUID getOwner() {
        return this.ownerUuid;
    }

    /** 投掷者（同步真实玩家的 wire entity id，不参与拾取判定）。 */
    @Override
    public void setThrower(final java.util.UUID thrower) {
        final var player = thrower == null ? null : com.mcchajian.rt.player.PlayerRegistry.byUuid(thrower);
        UnsafeAccess.putInt(extraAddress(requireItemSlot()) + OFF_THROWER, player == null ? 0 : player.getEntityId());
        this.throwerUuid = thrower;
    }

    @Override
    public java.util.UUID getThrower() {
        return this.throwerUuid;
    }

    /** 是否允许生物拾取（C++ pickup 目前只有玩家路径；该位仍被维护成真实状态）。 */
    @Override
    public boolean canMobPickup() {
        return (UnsafeAccess.getInt(extraAddress(requireItemSlot()) + OFF_FLAGS)
                & FLAG_NO_MOB_PICKUP) == 0;
    }

    @Override
    public void setCanMobPickup(final boolean canPickup) {
        setFlag(FLAG_NO_MOB_PICKUP, !canPickup);
    }

    /** 是否允许玩家拾取（C++ {@code mc_itemdrop_pickup} 会跳过该位为 0 的实体）。 */
    @Override
    public boolean canPlayerPickup() {
        return (UnsafeAccess.getInt(extraAddress(requireItemSlot()) + OFF_FLAGS)
                & FLAG_NO_PLAYER_PICKUP) == 0;
    }

    @Override
    public void setCanPlayerPickup(final boolean canPickup) {
        setFlag(FLAG_NO_PLAYER_PICKUP, !canPickup);
    }

    /** 物理摩擦（paper Frictional）：null 语义由 TriState 表达；本运行时物理在 C++，仅记录状态。 */
    @Override
    public net.kyori.adventure.util.TriState getFrictionState() {
        return this.frictionState;
    }

    @Override
    public void setFrictionState(final net.kyori.adventure.util.TriState state) {
        this.frictionState = (state == null) ? net.kyori.adventure.util.TriState.NOT_SET
                                             : state;
    }

    private void setFlag(final int flag, final boolean on) {
        final long extra = extraAddress(requireItemSlot());
        int flags = UnsafeAccess.getInt(extra + OFF_FLAGS);
        flags = on ? (flags | flag) : (flags & ~flag);
        UnsafeAccess.putInt(extra + OFF_FLAGS, flags);
    }

    // ------------------------------------------------------------------
    // 物品 id ↔ Material（0 JNI，纯 Java 数据表；与背包系统同一份 ItemRegistryIds）
    // ------------------------------------------------------------------

    /** network item id → Material 的反查表（首次使用时构建一次，约 1505 次二分）。 */
    private static volatile org.bukkit.Material[] materialById;

    /**
     * network item id → Bukkit Material；无映射返回 {@code null}（调用方必须明确处理，
     * 绝不猜成 STONE）。
     */
    static org.bukkit.Material materialOfItemId(final int itemId) {
        if (itemId <= 0) {
            return null;
        }
        org.bukkit.Material[] table = materialById;
        if (table == null) {
            final org.bukkit.Material[] built =
                    new org.bukkit.Material[ItemRegistryIds.COUNT + 1];
            for (final org.bukkit.Material material : org.bukkit.Material.values()) {
                final int id = ItemRegistryIds.idOf(material);
                if (id > 0 && id < built.length && built[id] == null) {
                    built[id] = material;
                }
            }
            table = built;
            materialById = built;
        }
        return (itemId < table.length) ? table[itemId] : null;
    }

    /**
     * <b>拾取事务的 Java 落点</b>（C++ {@code mc_itemdrop_pickup} 经 JNI 调用）：
     * 把 {@code count} 件 {@code itemId} 放进 <b>{@code playerEntityId} 这个玩家自己的</b>
     * 背包，返回**实际放入件数**。
     *
     * <p><b>身份路由（审计 P0 修复）</b>：拾取是"由某玩家触发"的操作，必须按 upcall
     * 携带的 {@code entity_id} 路由到该玩家的 {@code PlayerInventoryImpl} —— 使用
     * {@link com.mcchajian.rt.inventory.InventoryBridge#inventoryOf(int)}，
     * <b>不再使用 {@code InventoryBridge.current()}</b>（那是"最近登记玩家"的单例语义，
     * 多玩家时会把 A 捡的物品写进 B 背包，且断线后还会写离线玩家背包）。
     *
     * <p><b>返回码（跨语言边界，与 C++ 侧一致）</b>：
     * <ul>
     *   <li>{@code >= 0}：实际放入件数（{@code 0} = 背包满，C++ 把物品留在原地）；</li>
     *   <li>{@code -1}：通道/内部异常（C++ 视为通道失败，物品不销毁）；</li>
     *   <li>{@code -2}：该 entity id <b>没有已登记背包</b>（{@code inventoryOf} 返回
     *       {@code null}）→ 明确"未放入"，C++ 把物品留在原地，<b>不凭空消失</b>。</li>
     * </ul>
     * 因此本方法永远不会"吞掉"物品。
     *
     * @param playerEntityId 拾取者的网络实体 id（{@code PlaySlot::entity_id}，C++ 现读
     *                       实体池槽；{@code <= 0} 仅保留给合成玩家的兼容调用）
     * @param itemId         网络物品 registry id
     * @param count          件数
     * @return 实际放入件数（语义见上）
     */
    public static int collectItem(final int playerEntityId, final int itemId, final int count) {
        // 三参兼容入口：旧的"无组件"调用语义 = 四参 patch=null。
        return collectItem(playerEntityId, itemId, count, null);
    }

    private static McItem forEvent(int slot, int id, com.mcchajian.rt.bukkit.McWorld level) {
        if (level == null || id <= 0 || slot < 0 || slot >= ITEM_CAPACITY) return null;
        McItem item;
        synchronized (LIVE) {
            item = LIVE.get(slot);
        }
        if (item == null || item.entityId != id || item.world != level || item.removed) {
            // Native drops (including restored rows) need a real, generation-bound handle.
            var found = snapshot(level, id);
            if (found.isEmpty()) return null;
            item = found.getFirst();
        }
        return item.slot == slot && !item.staged && item.ownsSlot() ? item : null;
    }

    /** Return an explicit max_stack_size, zero for the item prototype, or -1 for an unsafe patch. */
    public static int dropStackLimit(int slot, int id) {
        if (ITEM_BASE == 0L || slot < 0 || slot >= ITEM_CAPACITY || id <= 0
                || AtomicInt.getVolatile(coreAddress(slot) + OFF_ID) != id) return -1;
        try {
            byte[] patch = readSidecarPatch(slot, id);
            if (patch == null) return 0;
            var meta = ItemComponentCodec.decodePatch(patch);
            return meta.hasMaxStackSize() ? meta.getMaxStackSize() : 0;
        } catch (RuntimeException invalid) {
            return -1;
        }
    }

    public static int dropEventMask() {
        if (com.mcchajian.rt.bukkit.BukkitBridge.pluginManager() == null || !org.bukkit.Bukkit.isPrimaryThread()) {
            return 0;
        }
        int mask = 0;
        if (org.bukkit.event.entity.ItemMergeEvent.getHandlerList().getRegisteredListeners().length != 0) mask |= 1;
        if (org.bukkit.event.entity.ItemDespawnEvent.getHandlerList().getRegisteredListeners().length != 0) mask |= 2;
        return mask;
    }

    public static boolean allowDropMerge(int from, int fromId, int to, int toId, int dimension) {
        var level = com.mcchajian.rt.bukkit.BukkitBridge.world(dimension);
        var source = forEvent(from, fromId, level);
        var target = forEvent(to, toId, level);
        if (source == null || target == null || source == target || !org.bukkit.Bukkit.isPrimaryThread()) return false;
        var event = new org.bukkit.event.entity.ItemMergeEvent(source, target);
        com.mcchajian.rt.bukkit.BukkitBridge.pluginManager().call(event);
        return !event.isCancelled() && source.isValid() && target.isValid();
    }

    public static boolean allowDropExpiry(int slot, int id, int dimension) {
        var item = forEvent(slot, id, com.mcchajian.rt.bukkit.BukkitBridge.world(dimension));
        if (item == null || !org.bukkit.Bukkit.isPrimaryThread()) return false;
        var event = new org.bukkit.event.entity.ItemDespawnEvent(item, item.getLocation());
        com.mcchajian.rt.bukkit.BukkitBridge.pluginManager().call(event);
        return !event.isCancelled() && item.isValid();
    }

    /**
     * Native live-drop path. The low word is the inventory credit, the high word
     * controls the optional take animation separately. Legacy callers retain
     * collectItem, which is also the fast path when there are no listeners.
     */
    public static long collectItemFromDrop(int playerEntityId, int slot, int entityId,
                                            int itemId, int count, byte[] patch, double rangeSquared) {
        if (com.mcchajian.rt.bukkit.BukkitBridge.pluginManager() == null || !ItemPickup.listening()) {
            int added = collectItem(playerEntityId, itemId, count, patch);
            return ItemPickup.result(added, Math.max(0, added));
        }
        if (!org.bukkit.Bukkit.isPrimaryThread()) return 0;
        final var picker = com.mcchajian.rt.player.PlayerRegistry.get(playerEntityId);
        if (picker == null || !(picker.getWorld() instanceof com.mcchajian.rt.bukkit.McWorld level)) {
            return ItemPickup.result(-2, 0);
        }
        var item = forEvent(slot, entityId, level);
        if (item == null || item.pickup != null) return 0;
        var inventory = com.mcchajian.rt.inventory.InventoryBridge.inventoryOf(playerEntityId);
        if (inventory == null) return ItemPickup.result(-2, 0);
        item.pickup = new ItemPickup(item, picker, inventory, playerEntityId, rangeSquared);
        try {
            return item.pickup.transfer();
        } finally {
            item.pickup = null;
        }
    }

    /**
     * <b>拾取事务（带组件）</b>：四参重载，JNI 描述符 {@code (III[B)I}。
     *
     * <p>native `itemdrop.cpp` 的 {@code GetStaticMethodID(j.cls, "collectItem",
     * "(III[B)I")} 按这个签名查找本方法（描述符必须 {@code javap -s} 导出后对齐，
     * 禁止手写）。C++ 判定完范围/延迟/数量后，把侧车 nbt 列的
     * {@code DataComponentPatch} 字节传进来；这里用
     * {@link ItemComponentCodec#decodePatch(byte[])} 还原 {@link ItemMetaImpl}，
     * 再构造带组件的 {@link ItemStack} 入包 —— 保证「掉落 → 拾取」后
     * custom_name/lore/enchantments 等组件不丢。
     *
     * <p><b>不静默失败</b>：补丁解码失败抛出的运行时异常被下面的 catch 转成返回
     * {@code -1} 并打一行明确日志；C++ 收到 -1 会保留物品（不会凭空消失）。
     *
     * @param playerEntityId 拾取者的网络实体 id（{@code PlaySlot::entity_id}）
     * @param itemId         网络物品 registry id
     * @param count          件数
     * @param componentPatch DataComponentPatch 字节（null/空 = 无组件）
     */
    public static int collectItem(final int playerEntityId, final int itemId, final int count,
                                  final byte[] componentPatch) {
        try {
            if (itemId <= 0 || count <= 0) {
                return 0;
            }
            // round 142：死亡玩家不拾取（health <= 0）。返回 0 = 未放入，native 保留物品；
            // 重生后若仍在拾取范围内再正常拾取。此前死亡玩家站在掉落物上会立刻捡回，
            // 使 keepInventory=false 的死亡掉落形同虚设（且 0x14/0x12 回写背包）。
            final com.mcchajian.rt.bukkit.McPlayer picker =
                    com.mcchajian.rt.player.PlayerRegistry.get(playerEntityId);
            if (picker != null) {
                try {
                    if (picker.getHealth() <= 0.0d || picker.getGameMode() == org.bukkit.GameMode.SPECTATOR
                            || !picker.getCanPickupItems()) {
                        return 0;
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    // 实体池不可用（纯 JVM 自检）：不拦截
                }
            }
            if (com.mcchajian.rt.inventory.ModItemRegistry.isRuntimeId(itemId)) {
                // 模组物品拾取：按运行时 item id 重建模组物品栈（无组件；组件 patch 忽略）。
                final String modId = com.mcchajian.rt.inventory.ModItemRegistry.nameOf(itemId);
                if (modId == null) {
                    return 0;
                }
                final ItemStack modStack = ItemStack.modItem(modId, itemId, count);
                final com.mcchajian.rt.inventory.PlayerInventoryImpl inventory =
                        com.mcchajian.rt.inventory.InventoryBridge.inventoryOf(playerEntityId);
                if (inventory == null) {
                    com.mcchajian.rt.inventory.InventoryBridge.tracePickupRoute(
                            playerEntityId, itemId, count, -2, org.bukkit.Material.AIR);
                    return -2;
                }
                final int modRemaining = inventory.giveToStorage(modStack);
                final int modPlaced = Math.max(0, count - modRemaining);
                com.mcchajian.rt.inventory.InventoryBridge.tracePickupRoute(
                        playerEntityId, itemId, count, modPlaced, org.bukkit.Material.AIR);
                return modPlaced;
            }
            final org.bukkit.Material material = materialOfItemId(itemId);
            if (material == null || material == org.bukkit.Material.AIR) {
                return 0;
            }
            final ItemStack stack = new ItemStack(material, count);
            if (componentPatch != null && componentPatch.length > 0) {
                final ItemMetaImpl meta = ItemComponentCodec.decodePatch(componentPatch);
                if (!meta.isEmpty()) {
                    stack.setItemMeta(meta);
                }
            }
            final com.mcchajian.rt.inventory.PlayerInventoryImpl inventory =
                    com.mcchajian.rt.inventory.InventoryBridge.inventoryOf(playerEntityId);
            if (inventory == null) {
                // 没有该玩家的背包：明确"未放入"（-2）。C++ 侧据此把物品留在地上。
                // 绝不再回退到 current()/默认背包 —— 那正是 P0 串台的入口。
                com.mcchajian.rt.inventory.InventoryBridge.tracePickupRoute(
                        playerEntityId, itemId, count, -2, material);
                return -2;
            }
            final int remaining = inventory.giveToStorage(stack);
            final int placed = Math.max(0, count - remaining);
            // 诊断（默认关闭，MCCHAJIAN_PICKUP_TRACE=1 时打印）：upcall 身份 + 实际放入件数
            // + 所有已登记玩家背包的该材料总量（多客户端验收贴数字用，不参与任何逻辑）。
            com.mcchajian.rt.inventory.InventoryBridge.tracePickupRoute(
                    playerEntityId, itemId, count, placed, material);
            return placed;
        } catch (RuntimeException failure) {
            System.out.println("[itemdrop] collectItem(playerEntityId=" + playerEntityId
                    + ", itemId=" + itemId + ", count=" + count
                    + ", patchLen=" + ((componentPatch == null) ? 0 : componentPatch.length)
                    + ") failed: " + failure);
            return -1;
        }
    }

    // ------------------------------------------------------------------
    // 自测（opt-in；由 C++ MCCHAJIAN_ITEMDROP_SELFTEST 的后台线程经 JNI 调用）
    // ------------------------------------------------------------------

    /** 自测期间创建的物品句柄（selftestFinal 复核其状态）。 */
    private static final java.util.List<Item> SELFTEST_ITEMS = new java.util.ArrayList<>();

    /** 自测就绪探针（C++ 后台自测线程轮询用）：1 = McWorld 与玩家背包都已注册。 */
    public static int ready() {
        try {
            final boolean world = com.mcchajian.rt.bukkit.BukkitBridge.world() != null;
            // 诊断探针，不参与任何玩家触发路径的路由：只判断"是否至少有一个默认背包
            // 实例可用"。合成玩家（entityId=0）启动时注册的就是它；真实连接按
            // entity_id 走 InventoryBridge.inventoryOf()，与这里无关。
            final boolean inventory =
                    com.mcchajian.rt.inventory.InventoryBridge.current() != null;
            return (world && inventory) ? 1 : 0;
        } catch (RuntimeException notReady) {
            return 0;
        }
    }

    /**
     * 自测专用：把默认背包实例临时登记到 {@code entityId}（供 C++ 自测线程生成的
     * 玩家实体做 {@code mc_itemdrop_pickup} 路由验证）。
     *
     * <p>只在 {@code MCCHAJIAN_ITEMDROP_SELFTEST=1} 的自测进程里调用；生产网络路径
     * 的真实玩家背包由 {@code McPlayer} 构造时 {@code registerForPlayer} 登记，
     * 不经过本方法。这里用到 {@code current()} 是"合成玩家 entityId=0 兼容路径"的
     * 显式延续，不是拾取路由。
     *
     * @return 1 = 已登记；0 = 无默认背包/entityId 非法
     */
    public static int selftestBindPlayerInventory(final int entityId) {
        if (entityId <= 0) {
            return 0;
        }
        final com.mcchajian.rt.inventory.PlayerInventoryImpl inventory =
                com.mcchajian.rt.inventory.InventoryBridge.current();
        if (inventory == null) {
            return 0;
        }
        com.mcchajian.rt.inventory.InventoryBridge.registerForPlayer(entityId, inventory);
        return 1;
    }

    /** 自测专用：注销 {@link #selftestBindPlayerInventory(int)} 的临时登记（幂等）。 */
    public static int selftestUnbindPlayerInventory(final int entityId) {
        com.mcchajian.rt.inventory.InventoryBridge.unregisterForPlayer(entityId);
        return 1;
    }

    /**
     * 自测专用：空 upcall 基准（供 C++ 侧测"纯 JNI attach/detach + 一次静态调用"的
     * 理论下限；不参与任何业务路径，默认运行不会被调用）。
     */
    public static int selftestNoop() {
        return 1;
    }

    /** Java 侧 API 自测：World.dropItem 真实生成 + Item 各 getter/setter 断言。 */
    public static String selftestDrop() {
        final StringBuilder out = new StringBuilder();
        try {
            final com.mcchajian.rt.bukkit.McWorld world =
                    com.mcchajian.rt.bukkit.BukkitBridge.world();
            if (world == null) {
                return "[itemdrop-java] SKIP: no McWorld instance";
            }
            final Location at = new Location(world, 8.5, 90.0, 8.5);
            final Item a = world.dropItem(at, new ItemStack(org.bukkit.Material.STONE, 1));
            final Item b = world.dropItem(at, new ItemStack(org.bukkit.Material.STONE, 1));
            SELFTEST_ITEMS.clear();
            SELFTEST_ITEMS.add(a);
            SELFTEST_ITEMS.add(b);
            out.append("[itemdrop-java] dropItem ok a.id=").append(a.getEntityId())
                    .append(" b.id=").append(b.getEntityId())
                    .append(" a.isValid=").append(a.isValid()).append('\n');
            out.append("[itemdrop-java] a.getItemStack=").append(a.getItemStack())
                    .append(" a.getPickupDelay=").append(a.getPickupDelay())
                    .append(" a.getType=").append(a.getType()).append('\n');
            a.setItemStack(new ItemStack(org.bukkit.Material.DIRT, 3));
            out.append("[itemdrop-java] setItemStack(DIRT x3) -> ")
                    .append(a.getItemStack()).append('\n');
            a.setItemStack(new ItemStack(org.bukkit.Material.STONE, 1));
            a.setPickupDelay(4);
            out.append("[itemdrop-java] setPickupDelay(4) -> ").append(a.getPickupDelay())
                    .append('\n');
            a.setUnlimitedLifetime(true);
            out.append("[itemdrop-java] setUnlimitedLifetime(true) -> ")
                    .append(a.isUnlimitedLifetime()).append(" willAge=").append(a.willAge())
                    .append('\n');
            a.setUnlimitedLifetime(false);
            a.setCanPlayerPickup(true);
            out.append("[itemdrop-java] a.getLocation=").append(a.getLocation().getX())
                    .append(',').append(a.getLocation().getY()).append(',')
                    .append(a.getLocation().getZ()).append('\n');
            final boolean ok = a.isValid() && b.isValid()
                    && a.getItemStack().getType() == org.bukkit.Material.STONE
                    && a.getItemStack().getAmount() == 1
                    && b.getPickupDelay() == DEFAULT_PICKUP_DELAY;
            out.append("[itemdrop-java] selftestDrop ok=").append(ok ? 1 : 0).append('\n');
            return out.toString();
        } catch (RuntimeException failure) {
            return "[itemdrop-java] selftestDrop FAIL: " + failure + "\n";
        }
    }

    /** 背包概览（拾取前后对照用；ASCII；自测诊断专用，不参与拾取路由）。 */
    public static String selftestInventory() {
        try {
            // 诊断：只展示默认（合成玩家）背包实例；真实连接的背包请用
            // InventoryBridge.inventoryOf(entityId) / inventorySummary(entityId)。
            final com.mcchajian.rt.inventory.PlayerInventoryImpl inventory =
                    com.mcchajian.rt.inventory.InventoryBridge.current();
            if (inventory == null) {
                return "[itemdrop-java] inventory=<not registered>";
            }
            return "[itemdrop-java] inventory " + inventory.describe();
        } catch (RuntimeException failure) {
            return "[itemdrop-java] inventory FAIL: " + failure;
        }
    }

    /** 拾取后复核：物品实体应已消失（isValid=false / isDead=true）。 */
    public static String selftestFinal() {
        final StringBuilder out = new StringBuilder();
        int alive = 0;
        synchronized (SELFTEST_ITEMS) {
            for (final Item item : SELFTEST_ITEMS) {
                final boolean valid;
                try {
                    valid = item.isValid();
                } catch (IllegalStateException removed) {
                    out.append("[itemdrop-java] item ").append(item.getEntityId())
                            .append(" removed(slot freed) isDead=true\n");
                    continue;
                }
                if (valid) {
                    ++alive;
                }
                out.append("[itemdrop-java] item ").append(item.getEntityId())
                        .append(" isValid=").append(valid)
                        .append(" isDead=").append(item.isDead())
                        .append(" stack=").append(item.getItemStack()).append('\n');
            }
        }
        out.append("[itemdrop-java] selftestFinal alive=").append(alive).append('\n');
        return out.toString();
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

    @Override
    public boolean addPassenger(org.bukkit.entity.Entity p0) {
        if (p0 == null || p0 == this || this.passengers.contains(p0)) {
            return false;
        }
        this.passengers.add(p0);
        return true;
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
        final boolean had = !this.passengers.isEmpty();
        this.passengers.clear();
        return had;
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
        return (float) readDouble(extraAddress(requireItemSlot()) + OFF_FALL);
    }
    @Override
    public int getFireTicks() {
        return UnsafeAccess.getInt(extraAddress(requireItemSlot()) + OFF_FIRE);
    }
    @Override
    public int getFreezeTicks() {
        return this.freezeTicks;
    }

    @Override
    public double getHeight() {
        if (Double.isNaN(this.height)) {
            throw new UnsupportedOperationException("not implemented: getHeight（缺实体尺寸表：仅 PLAYER/ZOMBIE 有 vanilla 尺寸数据）");
        }
        return this.height;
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
        return this.passengers.isEmpty() ? null : this.passengers.get(0);
    }

    @Override
    public java.util.List<org.bukkit.entity.Entity> getPassengers() {
        return new java.util.ArrayList<>(this.passengers);
    }

    @Override
    public org.bukkit.persistence.PersistentDataContainer getPersistentDataContainer() {
        throw new UnsupportedOperationException("not implemented: getPersistentDataContainer（缺 PersistentDataContainer 实现）");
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
        // 掉落物存活 tick = C++ tick 侧车维护的 age_ticks（不是 Java 自增计数）。
        return UnsafeAccess.getInt(extraAddress(requireItemSlot()) + OFF_AGE);
    }
    @Override
    public java.util.Set<org.bukkit.entity.Player> getTrackedBy() {
        if (staged || world == null || !isValid()) return java.util.Set.of();
        if (com.mcchajian.rt.bukkit.BukkitBridge.pluginManager() != null && !org.bukkit.Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Item tracking queries require the primary thread");
        }
        final int[] ids;
        try {
            ids = com.mcchajian.rt.NativeBridge.itemDropTrackers(world.dimensionId(), entityId);
        } catch (UnsatisfiedLinkError olderHost) {
            return java.util.Set.of();
        }
        if (ids == null || ids.length == 0) return java.util.Set.of();
        var viewers = new java.util.LinkedHashSet<org.bukkit.entity.Player>();
        for (int id : ids) {
            var player = com.mcchajian.rt.player.PlayerRegistry.get(id);
            if (player != null && player.getWorld() == world && player.isOnline()) viewers.add(player);
        }
        return java.util.Collections.unmodifiableSet(viewers);
    }

    @Override
    public java.util.Set<org.bukkit.entity.Player> getTrackedPlayers() {
        return getTrackedBy();
    }

    @Override
    public org.bukkit.entity.Entity getVehicle() {
        return this.vehicle;
    }

    @Override
    public org.bukkit.util.Vector getVelocity() {
        final long extra = extraAddress(requireItemSlot());
        return new org.bukkit.util.Vector(readDouble(extra + OFF_VX),
                readDouble(extra + OFF_VY), readDouble(extra + OFF_VZ));
    }
    @Override
    public net.kyori.adventure.util.TriState getVisualFire() {
        return this.visualFire;
    }

    @Override
    public double getWidth() {
        if (Double.isNaN(this.width)) {
            throw new UnsupportedOperationException("not implemented: getWidth（缺实体尺寸表：仅 PLAYER/ZOMBIE 有 vanilla 尺寸数据）");
        }
        return this.width;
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
        // 合理 false：活体实体没有可清空的物品内容（Item/ExperienceOrb 才可能空）。
        return false;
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
        return EntityExposure.BUBBLE_COLUMN.test(this, eyeHeight);
    }

    @Override
    public boolean isInLava() {
        return EntityExposure.LAVA.test(this, eyeHeight);
    }

    @Override
    public boolean isInPowderedSnow() {
        return EntityExposure.POWDER_SNOW.test(this, eyeHeight);
    }

    @Override
    public boolean isInRain() {
        return EntityExposure.RAIN.test(this, eyeHeight);
    }

    @Override
    public boolean isInWater() {
        return EntityExposure.WATER.test(this, eyeHeight);
    }

    @Override
    public boolean isInWaterOrBubbleColumn() {
        return EntityExposure.WATER.test(this, eyeHeight);
    }

    @Override
    public boolean isInWaterOrRain() {
        return EntityExposure.WATER_OR_RAIN.test(this, eyeHeight);
    }

    @Override
    public boolean isInWaterOrRainOrBubbleColumn() {
        return EntityExposure.WATER_OR_RAIN.test(this, eyeHeight);
    }

    @Override
    public boolean isInWorld() {
        return world != null && !staged && isValid()
                && (!com.mcchajian.rt.store.StoreView.isAttached()
                    || world.isChunkLoaded((int) Math.floor(getX()) >> 4, (int) Math.floor(getZ()) >> 4));
    }

    @Override
    public boolean isInsideVehicle() {
        return this.vehicle != null;
    }

    @Override
    public boolean isInvisible() {
        return this.invisible;
    }

    @Override
    public boolean isInvulnerable() {
        return this.invulnerableItem;
    }
    @Override
    public boolean isOnGround() {
        // P1-10：真值 = C++ ITEMDROP 侧车 extra.flags 的 ON_GROUND 位（C++ 物理每 tick 维护）。
        return (UnsafeAccess.getInt(extraAddress(requireItemSlot()) + OFF_FLAGS)
                & FLAG_ON_GROUND) != 0;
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
        return this.ticking && isInWorld();
    }

    @Override
    public boolean isTrackedBy(org.bukkit.entity.Player player) {
        return player != null && getTrackedBy().contains(player);
    }

    @Override
    public boolean isUnderWater() {
        return EntityExposure.UNDER_WATER.test(this, eyeHeight);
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
        if (this.vehicle == null) {
            return false;
        }
        this.vehicle = null;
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
        return this.passengers.remove(p0);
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
        UnsafeAccess.putLong(extraAddress(requireItemSlot()) + OFF_FALL,
                Double.doubleToRawLongBits((double) p0));
    }
    @Override
    public void setFireTicks(int p0) {
        UnsafeAccess.putInt(extraAddress(requireItemSlot()) + OFF_FIRE, Math.max(0, p0));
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
        this.invulnerableItem = p0;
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
        if (p0 == null || p0 == this) {
            return false;
        }
        this.passengers.clear();
        this.passengers.add(p0);
        return true;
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
        if (p0 < 1) throw new IllegalArgumentException("Ticks lived must be positive");
        final long extra = extraAddress(requireItemSlot());
        clearWitherBonus(extra);
        UnsafeAccess.putInt(extra + OFF_AGE, p0);
    }

    private static void clearWitherBonus(long extra) {
        int flags = UnsafeAccess.getInt(extra + OFF_FLAGS);
        if ((flags & FLAG_WITHER_REWARD) != 0)
            UnsafeAccess.putInt(extra + OFF_FLAGS, flags & ~FLAG_WITHER_REWARD);
    }

    /** Item NBT tracks the despawn clock, distinct from the entity tick count. */
    public int despawnAge() {
        final long extra = extraAddress(requireItemSlot());
        int flags = UnsafeAccess.getInt(extra + OFF_FLAGS);
        if ((flags & FLAG_UNLIMITED_LIFETIME) != 0) return Short.MIN_VALUE;
        return UnsafeAccess.getInt(extra + OFF_AGE) - ((flags & FLAG_WITHER_REWARD) != 0 ? WITHER_BONUS_TICKS : 0);
    }

    @Override
    public void setVelocity(org.bukkit.util.Vector p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("setVelocity: vector 不能为 null");
        }
        if (!(Double.isFinite(p0.getX()) && Double.isFinite(p0.getY()) && Double.isFinite(p0.getZ()))) {
            throw new IllegalArgumentException("Item velocity must be finite");
        }
        final long extra = extraAddress(requireItemSlot());
        UnsafeAccess.putLong(extra + OFF_VX, Double.doubleToRawLongBits(p0.getX()));
        UnsafeAccess.putLong(extra + OFF_VY, Double.doubleToRawLongBits(p0.getY()));
        UnsafeAccess.putLong(extra + OFF_VZ, Double.doubleToRawLongBits(p0.getZ()));
        // 写入速度 = 恢复动态物理（清 on_ground，下一 tick C++ 接管重力/碰撞）。
        final int flags = UnsafeAccess.getInt(extra + OFF_FLAGS) & ~FLAG_ON_GROUND;
        UnsafeAccess.putInt(extra + OFF_FLAGS, flags);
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
