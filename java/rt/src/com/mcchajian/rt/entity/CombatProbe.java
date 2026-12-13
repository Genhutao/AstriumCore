package com.mcchajian.rt.entity;

import java.util.Locale;

import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.event.Event;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;

import com.mcchajian.rt.bukkit.McPluginManager;
import com.mcchajian.rt.bukkit.McWorld;

/**
 * P22（combat-sidecar-v1）实体战斗探针 —— <b>opt-in</b>，只由环境变量门控触发：
 *
 * <pre>
 *   MCCHAJIAN_COMBAT_PROBE=1  mcchajian_host.exe 40
 * </pre>
 *
 * <p><b>默认输出零变化</b>：不设该环境变量时 {@link #enabled()} 为 false，
 * {@link EntityProbe#run} 不会调用本类，默认运行（p6c 基线）逐字不变。
 *
 * <p><b>实测的完整战斗流程</b>（真值全部来自 C++ 战斗侧车 {@code combat.h}，非 Java 预测）：
 * <ol>
 *   <li><b>伤害</b>：C1 攻击 C2（damage=10）→ C2 health 20→10；</li>
 *   <li><b>无敌帧</b>：同 tick 立即再攻击 → C++ 返回 {@code RESULT_IMMUNE(2)}，血量/速度不变；</li>
 *   <li><b>击退</b>：attack1 后 C2 速度非零（方向 C1→C2、强度随距离衰减）——贴实测值；</li>
 *   <li><b>死亡</b>：C3（5 血）一击致死 → {@code isDead()=true}、派发 {@code EntityDeathEvent}；</li>
 *   <li><b>等无敌帧过期再攻击</b>：tick 7 受伤 → hurt_until=tick17；JVM 收尾（宿主 tick 40，
 *       已过 33 tick）再攻击 C2 → 生效 10→0 死亡 + 派发死亡事件。</li>
 * </ol>
 *
 * <p><b>为什么"等 tick"放在 JVM 收尾钩子</b>：{@code Bootstrap} 只在 tick 7 调用一次
 * {@link EntityProbe#run}（本任务禁改 Bootstrap / 宿主）；收尾钩子在宿主全部 tick 跑完后
 * 运行（tick=40），因此能拿到"已过 10 tick"的真实宿主 tick，且全程单线程、无并发竞态。
 * 这是<b>真实 tick 推进</b>，不是伪造等待。
 *
 * <p><b>为什么攻击能进 C++ 而不加 JNI 方法</b>：宿主 RegisterNatives 表在
 * {@code native/src/host}（本任务禁改）。{@link McEntity#attackEntity} 先 0-JNI 武装
 * 侧车请求信箱，再调用既有 {@code entityDamage} JNI；C++ 落点 claim 请求后执行
 * {@code mc_combat_attack}（见 {@code combat.h} 第 4 条）。
 *
 * <p><b>事件</b>：为使"伤害事件派发"与 C++ 结算并存而不被 DemoPlugin 既有监听器二次扣血，
 * C2/C3 使用 {@link ProbeEntity}（{@link McEntity#damage} 记数但不再扣血）；事件仍是真实
 * 派发（{@code McPluginManager.call}），监听器行可在输出里看到。
 */
public final class CombatProbe {

    /** 环境变量名（opt-in 开关）。 */
    public static final String ENV = "MCCHAJIAN_COMBAT_PROBE";

    private static final double FULL_HEALTH = 20.0;
    private static final double LOW_HEALTH = 5.0;
    private static final double HIT_DAMAGE = 10.0;

    /** opt-in 判定缓存。 */
    private static boolean enabledFlag;
    /** tick 7 只跑一次。 */
    private static boolean ran;

    /** 实测结果（收尾钩子里的 [combat.json] 只报这些真实值）。 */
    private static int result1 = -1;
    private static int result2 = -1;
    private static int result3 = -1;
    private static int resultWait = -1;
    private static int deathEvents = 0;
    private static int dropsTotal = 0;

    private CombatProbe() {
    }

    /** opt-in 判定：{@code MCCHAJIAN_COMBAT_PROBE=1} 时为真（默认 false ⇒ 输出零变化）。 */
    public static boolean enabled() {
        if (enabledFlag) {
            return true;
        }
        final String raw = System.getenv(ENV);
        enabledFlag = (raw != null && "1".equals(raw.trim()));
        return enabledFlag;
    }

    /**
     * 跑一遍完整战斗流程（tick 7，同步；"等无敌帧过期"的第二段挂在 JVM 收尾钩子上）。
     *
     * @param pm    派发 Bukkit 事件用的插件管理器（可为 null ⇒ 只合成实体、跳过事件派发）
     * @param world 注入给实体的 {@link McWorld} 单例
     */
    public static void run(final McPluginManager pm, final McWorld world) {
        if (ran) {
            return;
        }
        ran = true;

        final ProbeEntity c1 = spawn("C1", EntityType.PLAYER, 20.0, 64.0, 20.0, FULL_HEALTH, world);
        final ProbeEntity c2 = spawn("C2", EntityType.ZOMBIE, 22.0, 64.0, 20.0, FULL_HEALTH, world);
        final ProbeEntity c3 = spawn("C3", EntityType.ZOMBIE, 24.0, 64.0, 20.0, LOW_HEALTH, world);

        final long startTick = CombatState.nowTick();
        System.out.println("[combat] spawned=3 attacker=C1 targets=[C2,C3] tick=" + startTick
                + " layout=magic:ok,abi:" + CombatState.ABI + ",stride:" + CombatState.SLOT_STRIDE
                + ",sidecar_offset:" + CombatState.SIDECAR_OFFSET
                + ",sidecar_bytes:" + (CombatState.HEADER_BYTES
                        + CombatState.CAPACITY * CombatState.SLOT_STRIDE));

        // ---- 1) C1 攻击 C2（damage=10）：20 → 10 ----
        final EntityDamageEvent dmg1 = damageEvent(c2);
        dispatch(pm, dmg1);
        final double before1 = c2.getHealth();
        result1 = c1.attackEntity(c2, HIT_DAMAGE);
        final double after1 = c2.getHealth();
        final org.bukkit.util.Vector v1 = c2.getVelocity();
        final int hurt1 = c2.getHurtTime();
        System.out.println("[combat] attack1 target=C2 damage=" + num(HIT_DAMAGE)
                + " result=" + result1 + " health=" + num(before1) + "->" + num(after1)
                + " hurt_time=" + hurt1
                + " vx=" + num3(v1.getX()) + " vy=" + num3(v1.getY())
                + " vz=" + num3(v1.getZ())
                + " speed=" + num3(v1.length()));

        // ---- 2) 同 tick 立即再攻击：无敌帧免疫，血量/速度都不变 ----
        final org.bukkit.util.Vector vPrev = c2.getVelocity();
        result2 = c1.attackEntity(c2, HIT_DAMAGE);
        final org.bukkit.util.Vector v2 = c2.getVelocity();
        final boolean knockbackFrozen = (v2.getX() == vPrev.getX())
                && (v2.getY() == vPrev.getY()) && (v2.getZ() == vPrev.getZ());
        System.out.println("[combat] attack2 target=C2 damage=" + num(HIT_DAMAGE)
                + " result=" + result2
                + " immune=" + (result2 == CombatState.RESULT_IMMUNE ? 1 : 0)
                + " health=" + num(c2.getHealth())
                + " hurt_time=" + c2.getHurtTime()
                + " velocity_unchanged=" + (knockbackFrozen ? 1 : 0));

        // ---- 2b) 免伤位优先于无敌帧（C++ 先查 invulnerable 再查 hurt_time）----
        c2.setInvulnerable(true);
        final int resultInvuln = c1.attackEntity(c2, HIT_DAMAGE);
        c2.setInvulnerable(false);
        System.out.println("[combat] attack2b target=C2 invulnerable=1 result=" + resultInvuln
                + " expect=" + CombatState.RESULT_INVULNERABLE
                + " health=" + num(c2.getHealth()) + "(未扣血)");

        // ---- 3) C3（5 血）一击致死：isDead + EntityDeathEvent ----
        final EntityDamageEvent dmg3 = damageEvent(c3);
        dispatch(pm, dmg3);
        final double before3 = c3.getHealth();
        result3 = c1.attackEntity(c3, HIT_DAMAGE);
        final boolean dead3 = c3.isDead();
        final int drops3 = c3.getDeathDropCount();
        dropsTotal += drops3;
        final EntityDeathEvent death3 = new EntityDeathEvent(c3);
        if (dispatch(pm, death3)) {
            ++deathEvents;
        }
        System.out.println("[combat] death1 target=C3 damage=" + num(HIT_DAMAGE)
                + " result=" + result3 + " health=" + num(before3) + "->" + num(c3.getHealth())
                + " dead=" + (dead3 ? 1 : 0)
                + " death_event_cancelled=" + (death3.isCancelled() ? 1 : 0)
                + " drops=" + drops3);

        // ---- 5) 开销基准（真机实测；仅 opt-in 时输出）----
        final long flowAttacks = CombatState.attackCount(); // 基准会污染计数器 → 先记录主流程真实值
        runBench(c1, world);

        // ---- 6) 等无敌帧过期：挂 JVM 收尾钩子（宿主 tick 已到 40）----
        final long hurtUntil = startTick + hurt1;
        System.out.println("[combat] wait start_tick=" + startTick + " hurt_until_tick=" + hurtUntil
                + " hurt_ticks=" + CombatState.HURT_TICKS);
        registerShutdownPhase(pm, c1, c2, startTick, hurtUntil, flowAttacks);
    }

    /**
     * 第二段：JVM 收尾时（宿主 tick 已远超 hurt_until_tick）对 C2 再攻击一次并派发死亡事件。
     *
     * <p>真实 tick 推进：宿主在 JVM 销毁前已跑完 {@code --ticks} 个 tick（默认 40），
     * 收尾钩子从桥头读到的是真实 tick。
     */
    private static void registerShutdownPhase(final McPluginManager pm, final ProbeEntity c1,
                                              final ProbeEntity c2, final long startTick,
                                              final long hurtUntil, final long flowAttacks) {
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        final long now = CombatState.nowTick();
                        final int hurtTime = c2.getHurtTime();
                        final double before = c2.getHealth();
                        resultWait = c1.attackEntity(c2, HIT_DAMAGE);
                        final boolean dead = c2.isDead();
                        final int drops = c2.getDeathDropCount();
                        dropsTotal += drops;
                        System.out.println("[combat] attack3 target=C2 tick=" + now
                                + " elapsed=" + (now - startTick) + " hurt_until_tick=" + hurtUntil
                                + " hurt_time=" + hurtTime + " result=" + resultWait
                                + " health=" + num(before) + "->" + num(c2.getHealth())
                                + " dead=" + (dead ? 1 : 0));
                        // 只有真的死了才派发死亡事件（不伪造事件/不伪造计数）。
                        if (dead) {
                            final EntityDeathEvent death = new EntityDeathEvent(c2);
                            if (dispatch(pm, death)) {
                                ++deathEvents;
                            }
                            System.out.println("[combat] death2 target=C2 dead=1"
                                    + " death_event_cancelled=" + (death.isCancelled() ? 1 : 0)
                                    + " drops=" + drops);
                        } else {
                            System.out.println("[combat] death2 dead=0 death_event=skipped"
                                    + "（目标仍存活：无敌帧未过期，未派发 EntityDeathEvent）");
                        }
                        System.out.printf(Locale.ROOT,
                                "[combat.json] {\"attacks\":3,\"immune\":%d,\"killed\":%d,"
                                        + "\"death_events\":%d,\"drops\":%d,"
                                        + "\"deaths_total\":%d,\"flow_attack_count\":%d}%n",
                                (result2 == CombatState.RESULT_IMMUNE ? 1 : 0),
                                (result3 == CombatState.RESULT_KILL ? 1 : 0)
                                        + (resultWait == CombatState.RESULT_KILL ? 1 : 0),
                                deathEvents, dropsTotal,
                                CombatState.deathsTotal(),
                                flowAttacks + ((resultWait == CombatState.RESULT_KILL
                                        || resultWait == CombatState.RESULT_HIT) ? 1L : 0L));
                    } catch (Throwable t) {
                        System.out.println("[combat] shutdown-phase failed: "
                                + t.getClass().getName() + ": " + t.getMessage());
                    }
                }
            }, "combat-probe-shutdown"));
        } catch (Throwable t) {
            System.out.println("[combat] shutdown hook register failed: "
                    + t.getClass().getName() + ": " + t.getMessage());
        }
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 开销基准（真机实测，仅 opt-in 输出）。
     *
     * <p>三条路径都走**同一条 JNI 下行**（{@code NativeBridge.entityDamage}），区别只在
     * C++ 落点：{@code mc_entity_damage}（旧基线）vs {@code mc_combat_attack}（攻击信箱
     * claim + 完整战斗结算）。因此：
     * <ul>
     *   <li>{@code legacy_ns_per_op} = JNI 下行 + 旧扣血（基线）；</li>
     *   <li>{@code combat_ns_per_op} = JNI 下行 + 请求信箱 + {@code mc_combat_attack}
     *       （含无敌帧检查/击退/掉落记录）；</li>
     *   <li>{@code sidecar_reset_ns_per_op} = Java 0-JNI 清无敌帧的开销（基准循环里为
     *       让每次攻击都走"已过无敌帧"的完整路径而加，不是攻击本身的开销）。</li>
     * </ul>
     * 净战斗逻辑开销 ≈ {@code combat - legacy - sidecar_reset}。
     */
    private static void runBench(final ProbeEntity attacker, final McWorld world) {
        final ProbeEntity dummy = spawn("C5", EntityType.ZOMBIE, 26.0, 64.0, 20.0, 1.0e9, world);
        final int n = 300_000;
        final int warmup = 20_000;
        final int dummySlot = dummy.poolSlot();

        // 1) 旧 mc_entity_damage 基线（JNI + 扣血；无需清状态，血量 10 亿）
        for (int i = 0; i < warmup; ++i) {
            com.mcchajian.rt.NativeBridge.entityDamage(dummySlot, 0.001d);
        }
        final long l0 = System.nanoTime();
        for (int i = 0; i < n; ++i) {
            com.mcchajian.rt.NativeBridge.entityDamage(dummySlot, 0.001d);
        }
        final long l1 = System.nanoTime();

        // 2) 侧车清无敌帧（纯 Java 0-JNI 写，测基准自身的额外开销）
        for (int i = 0; i < warmup; ++i) {
            dummy.setNoDamageTicks(0);
        }
        final long r0 = System.nanoTime();
        for (int i = 0; i < n; ++i) {
            dummy.setNoDamageTicks(0);
        }
        final long r1 = System.nanoTime();

        // 3) mc_combat_attack（每次都清无敌帧 ⇒ 每次走完整结算路径）
        for (int i = 0; i < warmup; ++i) {
            dummy.setNoDamageTicks(0);
            attacker.attackEntity(dummy, 0.001d);
        }
        final long c0 = System.nanoTime();
        for (int i = 0; i < n; ++i) {
            dummy.setNoDamageTicks(0);
            attacker.attackEntity(dummy, 0.001d);
        }
        final long c1 = System.nanoTime();

        final double legacy = (l1 - l0) / (double) n;
        final double reset = (r1 - r0) / (double) n;
        final double combat = (c1 - c0) / (double) n;
        System.out.printf(Locale.ROOT,
                "[combat] bench ops=%d legacy_ns_per_op=%.2f sidecar_reset_ns_per_op=%.2f "
                        + "combat_ns_per_op=%.2f net_combat_logic_ns_per_op=%.2f%n",
                n, legacy, reset, combat, combat - legacy - reset);
    }

    /** 合成一个实体（C++ 池 spawn + Java 句柄；血量与池内值交叉校验）。 */
    private static ProbeEntity spawn(final String name, final EntityType type,
                                     final double x, final double y, final double z,
                                     final double health, final McWorld world) {
        final int slot = McEntity.spawn(type, x, y, z, health);
        return new ProbeEntity(name, type, x, y, z, slot, health, world);
    }

    /** 合成一次伤害事件（因果 ENTITY_ATTACK）。 */
    private static EntityDamageEvent damageEvent(final Entity entity) {
        return new EntityDamageEvent(entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, HIT_DAMAGE);
    }

    /** 同步派发事件（{@code pm == null} 时跳过；不编造 dispatched 计数）。 */
    private static boolean dispatch(final McPluginManager pm, final Event event) {
        if (pm == null) {
            return false;
        }
        pm.call(event);
        return true;
    }

    /** 数值文本（整数值不带小数点；与冻结的 [entity] 行同口径）。 */
    static String num(final double value) {
        return EntityProbe.num(value);
    }

    /** 速度类数值文本（固定 3 位小数；消掉 double 尾数噪声，值本身不四舍五入存储）。 */
    static String num3(final double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    /**
     * 探针实体：真实 {@link McEntity}（坐标/血量/战斗状态都在 C++ 池/侧车），
     * 只把 {@link McEntity#damage(double)} 改为"记数但不重复扣血"。
     *
     * <p>原因：{@link EntityDamageEvent} 会派发给 DemoPlugin 的既有监听器，该监听器对
     * {@code instanceof McEntity} 的实体会调用 {@code damage(getFinalDamage())} 完成扣血
     * （p6c 契约的既定分工）。本探针的攻击由 C++ {@code mc_combat_attack} 结算，若再让
     * 监听器扣一次就是双倍伤害；故这里用真实子类挡住这条既有监听器路径——事件派发、
     * 监听器执行、取消语义仍然真实。
     */
    private static final class ProbeEntity extends McEntity {
        /** 被 DemoPlugin 监听器调用 damage 的次数（证据：事件桥真的接到了该实体）。 */
        private int listenerDamageCalls;

        ProbeEntity(final String name, final EntityType type, final double x, final double y,
                    final double z, final int slot, final double health, final McWorld world) {
            super(name, type, x, y, z, slot, world);
            if (this.getHealth() != health) {
                throw new IllegalStateException("实体池 health 与入参分叉: " + this.getHealth()
                        + " != " + health);
            }
        }

        @Override
        public void damage(final double amount) {
            // 不扣血（战斗结算已由 C++ mc_combat_attack 完成）；只记证据次数。
            ++listenerDamageCalls;
        }
    }
}
