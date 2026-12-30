package com.mcchajian.rt;

/**
 * 桥事件环（P4b）Java 侧消费者。契约：{@code docs/contracts/events-v1.md}（已冻结）。
 *
 * <p>事件记录 32B：{@code type(0) a(8) b(16) reserved(24)}；环容量 {@code event_capacity}
 * 为 2 的幂，下标 {@code seq & (cap-1)}。记录区起始于 {@code base + event_offset}。
 *
 * <p>生产者（C++）每写入一条后 release 发布 {@code events_pushed}（偏移 24）；本类
 * 每 tick 用 acquire 读取 {@code events_pushed}，消费区间 {@code [events_consumed, pushed)}
 * 内的记录，最后把 {@code events_consumed}（偏移 104 = reserved[1]）release 发布为已消费水位，
 * 保证不重复消费、不丢失（除非生产者因环满丢弃，累计在 {@code events_dropped}=112）。
 *
 * <p>全程只用 {@link UnsafeAccess} 直读，0 次 JNI；不分配（复用调用方传入的缓冲）。
 */
public final class EventRing {

    private EventRing() {
    }

    /** 事件类型：每次 {@code begin_tick} 后推入一条，{@code a=tick}，{@code b=世界哈希低 64}。 */
    public static final long EV_TICK  = 1L;
    /** 事件类型：{@code begin_tick} 内每应用一条覆盖层记录推入一条，{@code a=方块 index}，{@code b=新 stateId}。 */
    public static final long EV_BLOCK = 2L;
    /**
     * 事件类型（P8b-2 生产者 / P8b-3 Java 消费）：{@code a=真实坐标位打包}，
     * {@code b=新 stateId}，{@code reserved=应用前旧 stateId}。
     *
     * <p>位打包见 {@code docs/contracts/store-event-v1.md} §1：
     * {@code a = x | (z<<6) | ((y+64)<<12)}，{@code x/z ∈ [0,64)}，{@code y ∈ [-64,320)}。
     * 与 {@link #EV_BLOCK} 的 64³ 假坐标不同，{@code y} 占 9 位（位 12..20）。
     */
    public static final long EV_BLOCK2 = 3L;
    /**
     * 事件类型（P1-14）：<b>网络放块</b>（serverbound {@code use_item_on 0x3F}）专用，
     * 用于在 Java 侧派发真实 Bukkit {@code BlockPlaceEvent}。
     *
     * <p>**append-only**：记录仍 32 B，低 16 位字段与 {@link #EV_BLOCK2} 完全同义，
     * 新字段只追加在高位：
     * <pre>
     *   a        : 坐标位打包（与 EV_BLOCK2 逐位相同）
     *   b        : 新 state（0..15）
     *              | item registry id（16..31；0xFFFF = 未知）
     *              | face（32..34；Direction 0..5）
     *              | item_remaining（35..46；扣 1 后剩余数量，入包前数量 = +1）
     *   reserved : 旧 state（0..15）
     *              | entity_id（16..47；玩家网络实体 id i32，0xFFFFFFFF = 未知）
     * </pre>
     * 不改变 ABI 版本：旧消费者读到 type=4 按未知类型跳过，绝不会误读 type=3。
     */
    public static final long EV_BLOCK_PLACE = 4L;

    /**
     * 事件类型（P0-坐标修复，2026-12-11）：{@link #EV_BLOCK2} 的**宽坐标**版本。
     *
     * <p>type 3 的 {@code a} 只用了 x:6 / z:6 / y+64:9 位（{@code x&63}、{@code z&63}），
     * 真实坐标被截断到 0..63（P0 数据完整性缺陷：x/z≥64 的插件事件坐标错位、取消回滚
     * 打错格）。本 type 复用 {@code a}（本来就是 u64）做三轴全宽打包：
     * <pre>
     *   a[0..25]  : x，26 位有符号补码（±33,554,432，覆盖 MC 世界 ±29,999,999）
     *   a[26..51] : z，同上
     *   a[52..60] : (y+64)，9 位（y ∈ [-64,319]）
     *   a[61]     : 来源标记（1 = 网络破块，0 = store 写入/覆盖层 commit）
     *   a[62..63] : 保留（0）
     *   b         : 同 type 3（新 state）；reserved 低 16 位 = 应用前旧 state
     * </pre>
     * 与 {@code native/include/mcchajian/bridge/abi.h} 的 {@code mc_bridge_pack_block_pos}
     * 逐位一致（契约 {@code docs/contracts/event-dual-decode-v1.md} §1）。
     */
    public static final long EV_BLOCK2_WIDE = 5L;

    /**
     * 事件类型（P0-坐标修复）：{@link #EV_BLOCK_PLACE} 的宽坐标版本。
     * {@code a} 位布局同 {@link #EV_BLOCK2_WIDE}；{@code b}/{@code reserved} 字段与
     * type 4 完全相同（物品 id / 面 / 扣 1 后余量 / 玩家 entity id 位布局不变）。
     */
    public static final long EV_BLOCK_PLACE_WIDE = 6L;

    /**
     * 事件类型（事件生产者修复，2026-12-11）：<b>真实客户端攻击实体</b>的伤害事件
     * （serverbound {@code Use Entity 0x19}, mouse=attack）。C++ 网络层在 tick 线程用
     * {@code mc_combat_attack} 结算后推入本事件，Java 派发真实 Bukkit
     * {@code EntityDamageEvent}（可取消：取消 → JNI 回滚 C++ 结算的血量/死亡位）。
     *
     * <p>记录布局（append-only 新 type；记录仍 32B、ABI v1 逐字节不变）：
     * <pre>
     *   a        : 受害者网络实体 id（0..31，i32）
     *              | 攻击者网络实体 id（32..63，i32）
     *   b        : 伤害值千分位（0..31；1000 = 1.0 点伤害）
     *              | 结算结果（32..33：0 = HIT 存活，1 = KILL 致死）
     *   reserved : 事件前血量千分位（0..31；取消时回滚到这个血量）
     *              | 保留（32..63 = 0）
     * </pre>
     */
    public static final long EV_ENTITY_DAMAGE = 7L;

    /** EV_ENTITY_DAMAGE.a 低 32 位：受害者网络实体 id。 */
    static final long DMG_VICTIM_MASK = 0xFFFFFFFFL;
    /** EV_ENTITY_DAMAGE.a 高 32 位：攻击者网络实体 id。 */
    static final int  DMG_ATTACKER_SHIFT = 32;
    /** EV_ENTITY_DAMAGE.b 位 32..33：结算结果（1 = 本次致死）。 */
    static final int  DMG_KILLED_SHIFT = 32;
    /** EV_ENTITY_DAMAGE.b 低 32 位：伤害值千分位。 */
    static final long DMG_MILLI_MASK = 0xFFFFFFFFL;
    /** EV_ENTITY_DAMAGE.reserved 低 32 位：事件前血量千分位。 */
    static final long DMG_HEALTH_MASK = 0xFFFFFFFFL;

    /** 宽坐标 a 的字段位宽/位移（与 C++ 侧单点定义一致）。 */
    static final long POS_AXIS_MASK = 0x3FFFFFFL;  // 26 位
    static final int  POS_Z_SHIFT = 26;
    static final int  POS_Y_SHIFT = 52;
    static final long POS_Y_MASK = 0x1FFL;         // 9 位
    static final long POS_FLAG_NETWORK = 0x2000000000000000L;  // a[61]

    /** 宽坐标解码：x（26 位有符号补码；与 C++ mc_bridge_unpack_block_x 一致）。 */
    public static int decodeX(final long a) {
        final long u = a & POS_AXIS_MASK;
        return (u & 0x2000000L) != 0L ? (int) (u - 0x4000000L) : (int) u;
    }

    /** 宽坐标解码：z。 */
    public static int decodeZ(final long a) {
        return decodeX(a >>> POS_Z_SHIFT);
    }

    /** 宽坐标解码：y（自带 +64 偏移）。 */
    public static int decodeY(final long a) {
        return (int) ((a >>> POS_Y_SHIFT) & POS_Y_MASK) - 64;
    }

    /** 宽坐标来源标记：true = 网络破块（serverbound STOP_DESTROY）。 */
    public static boolean isNetworkOrigin(final long a) {
        return (a & POS_FLAG_NETWORK) != 0L;
    }

    /**
     * EV_BLOCK2 / EV_BLOCK2_WIDE 的 {@code reserved} 高 16..47 位：此次破块的玩家网络
     * 实体 id（append-only 扩展；低 16 位仍是应用前旧 state）。
     *
     * @return &gt;0 = 真实玩家网络实体 id；0（或负数）= 未知（legacy store 写入/覆盖层
     *         commit 无连接上下文）→ 调用方回退旧启发式，不伪造身份
     */
    public static int blockBreakActorEntityId(final long reserved) {
        return (int) ((reserved >>> 16) & DMG_VICTIM_MASK);
    }

    /** Network EV_BLOCK2_WIDE / EV_BLOCK_PLACE_WIDE, reserved[48..49].
     * Read the source world even when the actor has moved since publication. */
    public static int blockDimension(final long reserved) {
        return (int) ((reserved >>> 48) & 3L);
    }

    /** EV_ENTITY_DAMAGE: 受害者网络实体 id（{@code a} 低 32 位）。 */
    public static int damageVictimEntityId(final long a) {
        return (int) (a & DMG_VICTIM_MASK);
    }

    /** EV_ENTITY_DAMAGE: 攻击者网络实体 id（{@code a} 高 32 位）。 */
    public static int damageAttackerEntityId(final long a) {
        return (int) ((a >>> DMG_ATTACKER_SHIFT) & DMG_VICTIM_MASK);
    }

    /** EV_ENTITY_DAMAGE: 伤害值（{@code b} 低 32 位千分位 → double）。 */
    public static double damageAmount(final long b) {
        return (double) (b & DMG_MILLI_MASK) / 1000.0;
    }

    /** EV_ENTITY_DAMAGE: 本次是否致死（{@code b} 位 32..33）。 */
    public static boolean damageWasKilled(final long b) {
        return ((b >>> DMG_KILLED_SHIFT) & 0x3L) != 0L;
    }

    /** EV_ENTITY_DAMAGE: 事件前血量（{@code reserved} 低 32 位千分位 → double）。 */
    public static double damageHealthBefore(final long reserved) {
        return (double) (reserved & DMG_HEALTH_MASK) / 1000.0;
    }

    /** 事件记录大小（字节）。 */
    static final long RECORD_BYTES = 32L;
    /** 记录内字段偏移。 */
    static final long REC_TYPE = 0L;
    static final long REC_A    = 8L;
    static final long REC_B    = 16L;
    /** 记录内 reserved 字段（偏移 24）：EV_BLOCK 承载应用前旧 state（events-v2 §2）。 */
    static final long REC_RESERVED = 24L;

    /** 桥基址；0 表示未初始化。 */
    private static long base = 0L;

    /**
     * 绑定桥基址（{@code Bootstrap.start} 调用）。重复调用幂等。
     *
     * @param bridgeBase 宿主映射的桥内存基址
     */
    public static synchronized void init(long bridgeBase) {
        base = bridgeBase;
    }

    /** 是否已绑定桥基址。 */
    public static boolean isReady() {
        return base != 0L;
    }

    /**
     * 消费至多 {@code max} 条事件，写入 {@code out}（每条占 3 个 long：type、a、b）。
     *
     * <p>读取 {@code events_pushed}（acquire）后按 seq 递增从 {@code events_consumed} 起读，
     * 消费完把 {@code events_consumed} 推进到新的水位（release 发布）。
     *
     * @param out 输出缓冲，至少 {@code max*3} 个元素
     * @param max 本次最多消费的记录条数
     * @return 实际写入 {@code out} 的记录条数（0 表示当前无新事件）
     */
    public static int drain(long[] out, int max) {
        final long b = base;
        if (b == 0L || out == null || max <= 0) {
            return 0;
        }
        final long pushed   = UnsafeAccess.getLongVolatile(b + BridgeLayout.EVENTS_PUSHED);
        final long consumed = UnsafeAccess.getLongVolatile(b + BridgeLayout.EVENTS_CONSUMED);
        if (pushed <= consumed) {
            return 0;
        }
        final long cap = UnsafeAccess.getLong(b + BridgeLayout.EVENT_CAPACITY);
        if (cap <= 0L) {
            return 0;
        }
        final long off  = UnsafeAccess.getLong(b + BridgeLayout.EVENT_OFFSET);
        final long mask = cap - 1L;

        long avail = pushed - consumed;
        int n = (avail < (long) max) ? (int) avail : max;
        if ((long) n * 3 > out.length) {
            n = out.length / 3;
        }
        if (n <= 0) {
            return 0;
        }

        for (int i = 0; i < n; i++) {
            final long seq = consumed + i;
            final long rec = b + off + ((seq & mask) * RECORD_BYTES);
            final int o = i * 3;
            out[o]     = UnsafeAccess.getLong(rec + REC_TYPE);
            out[o + 1] = UnsafeAccess.getLong(rec + REC_A);
            out[o + 2] = UnsafeAccess.getLong(rec + REC_B);
        }

        // 消费完再 release 发布新的 events_consumed（= consumed + n）
        UnsafeAccess.putLongVolatile(b + BridgeLayout.EVENTS_CONSUMED, consumed + n);
        return n;
    }

    /**
     * 与 {@link #drain(long[], int)} 相同，但每条记录写出 <b>4</b> 个 long：
     * {@code type、a、b、reserved}。用于 events-v2 的 EV_BLOCK 读取前值（旧 state）。
     *
     * @param out 输出缓冲，至少 {@code max*4} 个元素
     * @param max 本次最多消费的记录条数
     * @return 实际写入 {@code out} 的记录条数（0 表示当前无新事件）
     */
    public static int drainRecords(long[] out, int max) {
        final long b = base;
        if (b == 0L || out == null || max <= 0) {
            return 0;
        }
        final long pushed   = UnsafeAccess.getLongVolatile(b + BridgeLayout.EVENTS_PUSHED);
        final long consumed = UnsafeAccess.getLongVolatile(b + BridgeLayout.EVENTS_CONSUMED);
        if (pushed <= consumed) {
            return 0;
        }
        final long cap = UnsafeAccess.getLong(b + BridgeLayout.EVENT_CAPACITY);
        if (cap <= 0L) {
            return 0;
        }
        final long off  = UnsafeAccess.getLong(b + BridgeLayout.EVENT_OFFSET);
        final long mask = cap - 1L;

        long avail = pushed - consumed;
        int n = (avail < (long) max) ? (int) avail : max;
        if ((long) n * 4 > out.length) {
            n = out.length / 4;
        }
        if (n <= 0) {
            return 0;
        }

        for (int i = 0; i < n; i++) {
            final long seq = consumed + i;
            final long rec = b + off + ((seq & mask) * RECORD_BYTES);
            final int o = i * 4;
            out[o]     = UnsafeAccess.getLong(rec + REC_TYPE);
            out[o + 1] = UnsafeAccess.getLong(rec + REC_A);
            out[o + 2] = UnsafeAccess.getLong(rec + REC_B);
            out[o + 3] = UnsafeAccess.getLong(rec + REC_RESERVED);
        }

        // 消费完再 release 发布新的 events_consumed（= consumed + n）
        UnsafeAccess.putLongVolatile(b + BridgeLayout.EVENTS_CONSUMED, consumed + n);
        return n;
    }

    /** 累计丢包数（{@code events_dropped}，偏移 112）。未初始化返回 0。 */
    public static long dropped() {
        final long b = base;
        if (b == 0L) {
            return 0L;
        }
        return UnsafeAccess.getLongVolatile(b + BridgeLayout.EVENTS_DROPPED);
    }

    /** 当前已消费水位（{@code events_consumed}，诊断用）。 */
    public static long consumed() {
        final long b = base;
        if (b == 0L) {
            return 0L;
        }
        return UnsafeAccess.getLongVolatile(b + BridgeLayout.EVENTS_CONSUMED);
    }

    /** 当前已推入水位（{@code events_pushed}，诊断用）。 */
    public static long pushed() {
        final long b = base;
        if (b == 0L) {
            return 0L;
        }
        return UnsafeAccess.getLongVolatile(b + BridgeLayout.EVENTS_PUSHED);
    }
}
