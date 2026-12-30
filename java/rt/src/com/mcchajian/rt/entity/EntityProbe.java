package com.mcchajian.rt.entity;

import java.util.Locale;

import org.bukkit.entity.EntityType;
import org.bukkit.event.Event;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McPluginManager;

/**
 * P6c：实体 + 打击流程探针（契约 {@code docs/contracts/entity-damage-v1.md} §2/§3）。
 *
 * <p>由 {@code Bootstrap} 在 <b>tick 7</b>（{@code drainEvents()} 之后）调用一次：
 * C++ 世界没有实体源，故在 Java 侧合成两个实体（{@link McEntity}）并跑一遍
 * 伤害/死亡闭环：
 * <pre>
 * E1: fire EntityDamageEvent(amount=10) → Demo 取消 → 不扣血，health 保持 20
 * E2: fire EntityDamageEvent(amount=10) → 不取消 → 扣血 20→10
 * E2: fire second EntityDamageEvent(amount=10) → 不取消 → 扣血 10→0 → fire EntityDeathEvent
 * </pre>
 *
 * <p><b>谁扣血</b>：契约 §3 的三条 {@code [demo] damage/death} 行由 {@code DemoPlugin}
 * 的 {@code @EventHandler} 打印，且取消/不取消两条路径都要报告<b>扣血后</b>的血量；
 * 因此扣血动作放在监听器内完成（越过后才能报 {@code health=10}），本探针只负责
 * 合成实体、派发事件、读终态。{@link McEntity#damage(double)} 自身不派发事件，
 * 所以监听器里扣血不会递归。
 *
 * <p><b>结构化计数</b>（契约 v1.1）：{@code [entity]} 汇总行之后紧追加一行
 * <pre>
 * [entity.json] {"spawned":2,"dispatched":4,"listeners":2,"cancelled":1,"dead":1}
 * </pre>
 * 手写拼串、字段顺序固定，与 {@code [bukkit.json]} 同风格。字段全部是<b>实测</b>值：
 * {@code dispatched} 数本探针真正走过的 {@code pm.call()} 次数，
 * {@code listeners} 由 {@link McPluginManager#listenersFor(Class)} 按事件类型实测，
 * {@code cancelled} 数派发后处于取消状态的事件数，{@code dead} 数死亡实体数。
 */
public final class EntityProbe {

    /** 合成实体的初始血量（契约 §1：血量 20）。 */
    private static final double FULL_HEALTH = 20.0;
    /** 每次打击的伤害量（契约 §2：amount=10）。 */
    private static final double HIT_DAMAGE = 10.0;
    /** E1 名字：Demo 监听器据此取消（契约 §2）。 */
    public static final String E1_NAME = "E1";
    /** E2 名字（会被打到 0 血并触发死亡事件）。 */
    public static final String E2_NAME = "E2";

    /** 实体池未就绪（{@code entitySpawn} 返回 -1）时的最大重试次数（含首次；R2 快速失败）。 */
    private static final int SPAWN_MAX_ATTEMPTS = 3;
    /** 重试间隔（毫秒）：池满不可恢复，最多再等 2 次，绝不静默挂 15 分钟。 */
    private static final long SPAWN_RETRY_MILLIS = 1_000L;

    private EntityProbe() {
    }

    /**
     * 跑一遍契约 §2 的打击流程，打印 {@code [entity]} 首末两行与 {@code [entity.json]}。
     *
     * @param pm 派发 Bukkit 事件用的插件管理器（{@code Bootstrap} 的真实实例；可为
     *           {@code null}，此时只合成实体、不派发事件，绝不抛异常）
     * @param world P6d：注入给 {@link McEntity} 的 {@code McWorld} 单例（{@link McEntity#getWorld()}/
     *              {@link McEntity#getLocation()} 的 world 均取此值；{@code null} 时退回 null）
     */
    public static void run(final McPluginManager pm, final com.mcchajian.rt.bukkit.McWorld world) {
        // P9-2：E1/E2 由 C++ 实体池 spawn（1 次 JNI）拿到 slot，血量状态全在池里。
        final McEntity e1 = new McEntity(E1_NAME, EntityType.PLAYER, 10.0, 64.0, 10.0,
                spawnSlot(EntityType.PLAYER, 10.0, 64.0, 10.0, FULL_HEALTH), world);
        try {
            final McEntity e2 = new McEntity(E2_NAME, EntityType.ZOMBIE, 12.0, 64.0, 12.0,
                    spawnSlot(EntityType.ZOMBIE, 12.0, 64.0, 12.0, FULL_HEALTH), world);
            try {
                exercise(pm, world, e1, e2);
            } finally {
                e2.remove();
            }
        } finally {
            // Event probes are complete. Release both the LIVE entry and the
            // native slot, including after an exception or cancelled death.
            e1.remove();
        }
    }

    private static void exercise(McPluginManager pm, com.mcchajian.rt.bukkit.McWorld world,
                                 McEntity e1, McEntity e2) {
        final McEntity[] spawned = {e1, e2};
        System.out.println("[entity] spawned=" + spawned.length
                + " e1=" + num(e1.getHealth()) + " e2=" + num(e2.getHealth()));

        int dispatched = 0;
        int cancelled = 0;

        // E1：Demo 监听器取消 → 不扣血（health 保持 20）。
        final EntityDamageEvent d1 = damageEvent(e1);
        if (dispatch(pm, d1)) {
            dispatched++;
        }
        if (d1.isCancelled()) {
            cancelled++;
        }
        // E2：第一次命中 → 20→10。
        final EntityDamageEvent d2 = damageEvent(e2);
        if (dispatch(pm, d2)) {
            dispatched++;
        }
        if (d2.isCancelled()) {
            cancelled++;
        }
        // E2：第二次命中 → 10→0（致死该击不另打 damage 行，由 death 行报告 health=0）。
        final EntityDamageEvent d3 = damageEvent(e2);
        if (dispatch(pm, d3)) {
            dispatched++;
        }
        if (d3.isCancelled()) {
            cancelled++;
        }
        // 血量归零 → 合成并派发死亡事件。
        final EntityDeathEvent death = new EntityDeathEvent(e2);
        if (e2.isDead()) {
            if (dispatch(pm, death)) {
                dispatched++;
            }
            if (death.isCancelled()) {
                cancelled++;
            }
        }

        int dead = 0;
        for (McEntity entity : spawned) {
            if (entity.isDead()) {
                dead++;
            }
        }
        System.out.println("[entity] final e1=" + num(e1.getHealth()) + " e2=" + num(e2.getHealth())
                + " dead=" + dead);

        // 契约 v1.1：结构化计数行（手写拼串，字段顺序固定：spawned, dispatched, listeners, cancelled, dead）。
        final int listeners = (pm != null)
                ? pm.listenersFor(EntityDamageEvent.class) + pm.listenersFor(EntityDeathEvent.class)
                : 0;
        System.out.printf(Locale.ROOT,
                "[entity.json] {\"spawned\":%d,\"dispatched\":%d,\"listeners\":%d,\"cancelled\":%d,\"dead\":%d}%n",
                spawned.length, dispatched, listeners, cancelled, dead);

        // P22（combat-sidecar-v1）：战斗探针是 **opt-in**（MCCHAJIAN_COMBAT_PROBE=1）。
        // 默认不设该环境变量 → 这里是一个布尔判断，输出与 p6c 冻结基线逐字不变。
        if (CombatProbe.enabled()) {
            CombatProbe.run(pm, world);
        }
    }

    /**
     * 在 C++ 实体池 spawn 一个实体并返回槽号。
     *
     * <p>R2 快速失败：{@link NativeBridge#entitySpawn} 返回 {@code -1}（池满/池未就绪）时
     * 最多尝试 {@value #SPAWN_MAX_ATTEMPTS} 次、间隔 {@value #SPAWN_RETRY_MILLIS} 毫秒；
     * 仍失败则打印 {@code [entity] spawn failed} 并抛 {@link IllegalStateException}
     * （宿主 upcall 捕获后以非 0 退出），<b>不再静默重试 15 分钟</b>。
     *
     * @param type   实体类型
     * @param x      X
     * @param y      Y
     * @param z      Z
     * @param health 初始血量
     * @return 池槽号（{@code >= 0}）
     * @throws IllegalStateException 连续 {@value #SPAWN_MAX_ATTEMPTS} 次 spawn 失败（池满）
     */
    private static int spawnSlot(final EntityType type, final double x, final double y,
                                 final double z, final double health) {
        final int poolType = McEntity.poolType(type);
        final double initialHealth = Math.max(0.0, health);
        int slot = -1;
        for (int attempt = 1; attempt <= SPAWN_MAX_ATTEMPTS; attempt++) {
            slot = NativeBridge.entitySpawn(poolType, x, y, z, initialHealth);
            if (slot >= 0) {
                return slot;
            }
            if (attempt < SPAWN_MAX_ATTEMPTS) {
                try {
                    Thread.sleep(SPAWN_RETRY_MILLIS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        // 快速失败：池满不可恢复，明确报错并让宿主以非 0 退出（绝不静默继续）。
        System.out.println("[entity] spawn failed");
        throw new IllegalStateException("C++ 实体池 spawn 失败：entitySpawn 连续 "
                + SPAWN_MAX_ATTEMPTS + " 次返回 -1（池满或池未就绪）");
    }

    /** 合成一次 {@link EntityDamageEvent}（因果 CUSTOM，量 {@link #HIT_DAMAGE}）。 */
    private static EntityDamageEvent damageEvent(final McEntity entity) {
        return new EntityDamageEvent(entity, EntityDamageEvent.DamageCause.CUSTOM, HIT_DAMAGE);
    }

    /**
     * 同步派发一个 Bukkit 事件。
     *
     * @return 是否真的派发（{@code pm == null} 时返回 {@code false}，用于实测计数）
     */
    private static boolean dispatch(final McPluginManager pm, final Event event) {
        if (pm == null) {
            return false;
        }
        pm.call(event);
        return true;
    }

    /**
     * 血量/伤害量的文本形式：整数值不带小数点（{@code 20} 而非 {@code 20.0}），
     * 与冻结的 {@code [entity]} 行逐字一致。
     *
     * @param value 数值
     * @return 文本
     */
    public static String num(final double value) {
        if (value == Math.rint(value) && !Double.isInfinite(value)) {
            return Long.toString((long) value);
        }
        return Double.toString(value);
    }
}