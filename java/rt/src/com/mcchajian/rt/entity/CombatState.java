package com.mcchajian.rt.entity;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.UnsafeAccess;

/**
 * 战斗侧车（{@code combat-sidecar-v1}）Java 侧 0-JNI 视图。
 *
 * <p><b>布局来源</b>：C++ {@code native/src/bridge/combat.h}（权威定义 + 编译期
 * {@code static_assert}）。实体池槽 48 B 是冻结契约，战斗新字段**不进槽**，而放在
 * 实体池基址之后的并行 SoA 侧车：
 *
 * <pre>
 * 实体池基址 + 0     … 64 × 48 = 3,072 B   （冻结槽，逐字节不变）
 * 实体池基址 + 3072  … 战斗侧车（magic/abi + 64 × 80 B）
 * </pre>
 *
 * <p><b>基址</b>：复用宿主在 {@code JVM_Create} 前导出的环境变量
 * {@code MCCHAJIAN_ENTITY_POOL}（十进制）——与 {@link McEntity} 同一基址，
 * 因此不需要任何新的环境变量 / JNI 注册。
 *
 * <p><b>版本校验</b>：首次使用前校验 {@code magic==0x314D5441424D4F43}、
 * {@code abi==1}、{@code slot_capacity==64}、{@code slot_stride==80}；不匹配时
 * 抛 {@link IllegalStateException} 写明"布局版本不匹配"（绝不按旧布局静默猜读）。
 *
 * <p><b>tick 来源</b>：{@link NativeBridge#unsafeTicks()}（桥头 {@code tick_index}，
 * 0 JNI）。无敌帧以「受伤锁定到的绝对 tick」存储，剩余无敌帧 = {@code max(0, until-now)}；
 * 故无需宿主每 tick 调用推进。
 *
 * <p><b>攻击请求信箱</b>：{@link #armAttack(int)} 先写 {@code request_attacker/request_seq}
 * （0 JNI），随后调用方执行既有的 {@code NativeBridge.entityDamage(target, damage)}；
 * C++ 的 JNI 落点会 claim 该请求并走 {@code mc_combat_attack} 完整战斗语义。
 * 见 {@code combat.h} 第 4 条（为什么不新增 JNI）。
 */
public final class CombatState {

    private CombatState() {
    }

    // ==================================================================
    // 布局常量（与 combat.h 逐字节一致；改动必须 abi+1 并同步两侧）
    // ==================================================================

    /** sidecar 相对实体池基址的偏移：512 槽 × 48 B。 */
    static final int SIDECAR_OFFSET = com.mcchajian.rt.Layout.COMBAT_SIDECAR_OFFSET;
    /** sidecar 头字节数。 */
    static final int HEADER_BYTES = com.mcchajian.rt.Layout.COMBAT_HEADER_BYTES;
    /** 每槽战斗 SoA 字节数。 */
    static final int SLOT_STRIDE = com.mcchajian.rt.Layout.COMBAT_SLOT_STRIDE;
    /** 与实体池一致的槽数。 */
    static final int CAPACITY = com.mcchajian.rt.Layout.COMBAT_CAPACITY;

    /** magic：小端字节 "COMBATM1"（与 combat.h {@code MC_COMBAT_MAGIC} 一致）。 */
    static final long MAGIC = 0x314D5441424D4F43L;
    /** 布局版本（与 combat.h {@code MC_COMBAT_ABI} 一致）。 */
    static final long ABI = com.mcchajian.rt.Layout.COMBAT_ABI;

    // 头部偏移
    private static final int H_MAGIC = 0;
    private static final int H_ABI = 8;
    private static final int H_CAPACITY = 16;
    private static final int H_STRIDE = 24;
    private static final int H_DEATHS_TOTAL = 32;
    private static final int H_LAST_DEATH_TICK = 40;
    private static final int H_ATTACK_COUNT = 48;
    private static final int H_HURT_TICKS_DEFAULT = 56;
    private static final int H_LAST_DEATH_VICTIM = 64;
    private static final int H_LAST_DEATH_KILLER = 68;
    private static final int H_LAST_DEATH_DROPS = 72;
    private static final int H_LAST_RESULT = 76;
    private static final int H_REQUEST_SEQ = 80;
    private static final int H_REQUEST_ATTACKER = 84;
    private static final int H_REQUEST_ACK = 88;

    // 每槽偏移（相对槽首地址）
    private static final int S_HURT_UNTIL = 0;
    private static final int S_FIRE_UNTIL = 8;
    private static final int S_LAST_DAMAGE = 16;
    private static final int S_VX = 24;
    private static final int S_VY = 32;
    private static final int S_VZ = 40;
    private static final int S_FALL_DISTANCE = 48;
    private static final int S_LAST_HURT_BY = 56;
    private static final int S_INVULNERABLE = 60;
    private static final int S_DROP_COUNT = 64;

    /** 攻击结算返回码（与 combat.h {@code MC_COMBAT_*} 一致）。 */
    public static final int RESULT_HIT = 0;
    public static final int RESULT_KILL = 1;
    public static final int RESULT_IMMUNE = 2;
    public static final int RESULT_INVULNERABLE = 3;
    public static final int RESULT_DEAD = 4;
    public static final int RESULT_BAD_PARAM = 5;

    /** 默认无敌帧（tick），与 combat.h {@code MC_COMBAT_HURT_TICKS} 一致。 */
    static final int HURT_TICKS = 10;

    // ==================================================================
    // 基址解析（与 McEntity.POOL_BASE 同一环境变量；失败只记录原因，不抛类初始化错）
    // ==================================================================

    private static final long POOL_BASE;
    private static final String BASE_ERROR;

    static {
        long base = 0L;
        String error = null;
        final String raw = System.getenv("MCCHAJIAN_ENTITY_POOL");
        if (raw == null || raw.trim().isEmpty()) {
            error = "环境变量 MCCHAJIAN_ENTITY_POOL 未设置：C++ 实体池/战斗侧车未就绪"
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
        BASE_ERROR = error;
    }

    /** 侧车基址（POOL_BASE + 3072）；池未就绪时抛清晰异常。 */
    private static long base() {
        if (POOL_BASE == 0L) {
            throw new IllegalStateException(BASE_ERROR);
        }
        return POOL_BASE + SIDECAR_OFFSET;
    }

    /**
     * 校验 sidecar 头（magic/abi/capacity/stride）后返回基址。
     *
     * <p>每次读写前调用（一次 4 个 8 字节直读，可忽略）；不匹配时抛
     * {@link IllegalStateException} 并给出两侧版本值（绝不静默降级）。
     */
    private static long ready() {
        final long b = base();
        final long magic = UnsafeAccess.getLong(b + H_MAGIC);
        final long abi = UnsafeAccess.getLong(b + H_ABI);
        final long cap = UnsafeAccess.getLong(b + H_CAPACITY);
        final long stride = UnsafeAccess.getLong(b + H_STRIDE);
        if (magic != MAGIC || abi != ABI || cap != CAPACITY || stride != SLOT_STRIDE) {
            throw new IllegalStateException("战斗侧车布局版本不匹配: magic=0x"
                    + Long.toHexString(magic) + "（期望 0x" + Long.toHexString(MAGIC)
                    + "） abi=" + abi + "（期望 " + ABI + "） capacity=" + cap
                    + "（期望 " + CAPACITY + "） stride=" + stride
                    + "（期望 " + SLOT_STRIDE + "）；C++/Java 两侧布局常量必须同步");
        }
        return b;
    }

    /** 槽首绝对地址（含槽号合法性检查）。 */
    private static long slotAddress(final long base, final int slot) {
        if (slot < 0 || slot >= CAPACITY) {
            throw new IllegalArgumentException("非法实体池槽号: " + slot);
        }
        return base + HEADER_BYTES + (long) slot * SLOT_STRIDE;
    }

    /** 宿主当前 tick（桥头 tick_index，0 JNI；桥未就绪时 NativeBridge 会抛清晰异常）。 */
    public static long nowTick() {
        return NativeBridge.unsafeTicks();
    }

    // ==================================================================
    // 读取（0 JNI）
    // ==================================================================

    /** 速度（m/tick）→ Bukkit Vector（每次返回新对象，调用方可变）。 */
    public static org.bukkit.util.Vector velocity(final int slot) {
        final long addr = slotAddress(ready(), slot);
        return new org.bukkit.util.Vector(
                UnsafeAccess.getDouble(addr + S_VX),
                UnsafeAccess.getDouble(addr + S_VY),
                UnsafeAccess.getDouble(addr + S_VZ));
    }

    /** 下落距离（方块）。 */
    public static float fallDistance(final int slot) {
        return (float) UnsafeAccess.getDouble(slotAddress(ready(), slot) + S_FALL_DISTANCE);
    }

    /** 剩余燃烧 tick（0 = 未燃烧；按绝对 fire_until tick 换算）。 */
    public static int fireTicks(final int slot) {
        final long addr = slotAddress(ready(), slot);
        final long until = UnsafeAccess.getLong(addr + S_FIRE_UNTIL);
        final long now = nowTick();
        if (until <= now) {
            return 0;
        }
        final long remain = until - now;
        return (remain > Integer.MAX_VALUE) ? Integer.MAX_VALUE : (int) remain;
    }

    /** 是否免伤。 */
    public static boolean invulnerable(final int slot) {
        return UnsafeAccess.getInt(slotAddress(ready(), slot) + S_INVULNERABLE) != 0;
    }

    /** 上次受到的伤害值（0 = 从未受伤，是真实初值）。 */
    public static double lastDamage(final int slot) {
        return UnsafeAccess.getDouble(slotAddress(ready(), slot) + S_LAST_DAMAGE);
    }

    /** 上次伤害来源的池实体 id（0 = 无）。 */
    public static int lastHurtByEntityId(final int slot) {
        return UnsafeAccess.getInt(slotAddress(ready(), slot) + S_LAST_HURT_BY);
    }

    /** 剩余无敌帧 tick（0 = 无无敌帧）。 */
    public static int hurtTime(final int slot) {
        final long addr = slotAddress(ready(), slot);
        final long until = UnsafeAccess.getLong(addr + S_HURT_UNTIL);
        final long now = nowTick();
        if (until <= now) {
            return 0;
        }
        final long remain = until - now;
        return (remain > Integer.MAX_VALUE) ? Integer.MAX_VALUE : (int) remain;
    }

    /** 最近一次死亡记录的掉落数量（简版：只记录，不生成 Item 实体）。 */
    public static int dropCount(final int slot) {
        return UnsafeAccess.getInt(slotAddress(ready(), slot) + S_DROP_COUNT);
    }

    /** 累计死亡次数（C++ 记录）。 */
    public static long deathsTotal() {
        return UnsafeAccess.getLong(ready() + H_DEATHS_TOTAL);
    }

    /** 最近一次死亡的掉落记录数量（0xFFFFFFFF 槽号表示"从未"仅用于 victim/killer）。 */
    public static int lastDeathDrops() {
        return UnsafeAccess.getInt(ready() + H_LAST_DEATH_DROPS);
    }

    /** 最近一次死亡的宿主 tick。 */
    public static long lastDeathTick() {
        return UnsafeAccess.getLong(ready() + H_LAST_DEATH_TICK);
    }

    /** 累计成功结算的攻击次数。 */
    public static long attackCount() {
        return UnsafeAccess.getLong(ready() + H_ATTACK_COUNT);
    }

    /** 最近一次 mc_combat_attack 返回码（C++ 写；诊断用）。 */
    public static int lastResult() {
        return UnsafeAccess.getInt(ready() + H_LAST_RESULT);
    }

    // ==================================================================
    // 写入（0 JNI；Bukkit setter 的真实数据源）
    // ==================================================================

    /** 设置速度（击退可由 {@code mc_combat_attack} 写入，也可由 API 直接设置）。 */
    public static void setVelocity(final int slot, final double x, final double y,
                                   final double z) {
        final long addr = slotAddress(ready(), slot);
        UnsafeAccess.putDouble(addr + S_VX, x);
        UnsafeAccess.putDouble(addr + S_VY, y);
        UnsafeAccess.putDouble(addr + S_VZ, z);
    }

    /** 设置下落距离。 */
    public static void setFallDistance(final int slot, final float distance) {
        UnsafeAccess.putDouble(slotAddress(ready(), slot) + S_FALL_DISTANCE, distance);
    }

    /**
     * 设置剩余燃烧 tick。
     *
     * <p>简化：{@code ticks < 0} 按 0（不燃烧）处理；vanilla 的"-1 = 无限燃烧"未实现
     * （无火焰伤害结算子系统，见 combat.h 限制）。
     */
    public static void setFireTicks(final int slot, final int ticks) {
        final long addr = slotAddress(ready(), slot);
        final long until = (ticks <= 0) ? 0L : nowTick() + ticks;
        UnsafeAccess.putLong(addr + S_FIRE_UNTIL, until);
    }

    /** 设置免伤位。 */
    public static void setInvulnerable(final int slot, final boolean value) {
        UnsafeAccess.putInt(slotAddress(ready(), slot) + S_INVULNERABLE, value ? 1 : 0);
    }

    /** 设置"上次伤害值"（Bukkit {@code setLastDamage}）。 */
    public static void setLastDamage(final int slot, final double damage) {
        UnsafeAccess.putDouble(slotAddress(ready(), slot) + S_LAST_DAMAGE, damage);
    }

    /** 把无敌帧设为从**当前 tick** 起 {@code ticks} 个 tick（&lt;=0 清除）。 */
    public static void setNoDamageTicks(final int slot, final int ticks) {
        final long addr = slotAddress(ready(), slot);
        final long until = (ticks <= 0) ? 0L : nowTick() + ticks;
        UnsafeAccess.putLong(addr + S_HURT_UNTIL, until);
    }

    // ==================================================================
    // 攻击请求信箱（Java 写 / C++ 在 mc_jni_entityDamage 内 claim）
    // ==================================================================

    /**
     * 武装一次攻击请求（0 JNI）：写 {@code request_attacker}，再推进 {@code request_seq}。
     *
     * <p>调用方随后必须**立即**调用 {@code NativeBridge.entityDamage(targetSlot, damage)}
     * （同线程），C++ 会 claim 该请求并执行 {@code mc_combat_attack}；请求按
     * seq/ack 单调消费，陈旧请求不会劫持后续普通 damage。
     */
    public static void armAttack(final int attackerSlot) {
        if (attackerSlot < 0 || attackerSlot >= CAPACITY) {
            throw new IllegalArgumentException("非法攻击者槽号: " + attackerSlot);
        }
        final long b = ready();
        // 先写参数、最后发布序号（JNI 下调用同线程，x86-TSO 下前序普通写不会越过）。
        UnsafeAccess.putInt(b + H_REQUEST_ATTACKER, attackerSlot);
        UnsafeAccess.putInt(b + H_REQUEST_SEQ, UnsafeAccess.getInt(b + H_REQUEST_SEQ) + 1);
    }
}
