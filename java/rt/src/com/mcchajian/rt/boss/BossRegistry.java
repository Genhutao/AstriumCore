package com.mcchajian.rt.boss;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.NamespacedKey;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.boss.KeyedBossBar;
import org.bukkit.entity.Player;

/**
 * BossBar 注册表（进程级单例）：{@code Server#createBossBar} /
 * {@code createBossBar(NamespacedKey, ...)} / {@code getBossBars} / {@code getBossBar}
 * / {@code removeBossBar} 的真源。
 *
 * <p>语义对齐 vanilla {@code CustomBossEvents}：
 * <ul>
 *   <li>无名（{@code String} 标题）创建 = 不受服务端追踪（只被插件引用）；</li>
 *   <li>带 key 创建 = 进注册表；同 key 再建 = <b>抛</b> {@link IllegalArgumentException}
 *       （vanilla 会拒绝重复 id，不静默覆盖）；</li>
 *   <li>{@code removeBossBar(key)} = 向当前玩家发 REMOVE + 从注册表移除 + 返回是否删到；</li>
 *   <li>{@code getBossBars()} = 注册表快照迭代器（只含 keyed）。</li>
 * </ul>
 *
 * <p><b>activeBossBars</b>（{@code Player#activeBossBars()}）：遍历所有<b>仍被引用</b>
 * 的 bar（{@code WeakReference}，避免不删除的无名 bar 泄漏内存），筛出玩家所在者。
 *
 * <p><b>线程</b>：注册表用 {@link ConcurrentHashMap} + 每次读取快照，任意线程安全；
 * 单个 bar 的状态由插件线程独占（与 CraftBossBar 契约一致）。
 */
public final class BossRegistry {

    private static final BossRegistry INSTANCE = new BossRegistry();

    /** keyed bars（注册表真源）。 */
    private final Map<NamespacedKey, McKeyedBossBar> keyed = new ConcurrentHashMap<>();
    /** 所有 bar 的弱引用（activeBossBars 用；不阻止 GC）。 */
    private final List<WeakReference<McBossBar>> all = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** P-perf4-H5：GC 后自动入队的弱引用（供 drainGcQueue 清理，避免表无界增长）。 */
    private final ReferenceQueue<McBossBar> gcQueue = new ReferenceQueue<>();

    private BossRegistry() {
    }

    /** 进程级单例（= vanilla 的 CustomBossEvents 单例）。 */
    public static BossRegistry instance() {
        return INSTANCE;
    }

    // ==================================================================
    // 创建
    // ==================================================================

    /** {@code Server#createBossBar(String, BarColor, BarStyle, BarFlag...)}。 */
    public BossBar create(final String title, final BarColor color, final BarStyle style,
                          final BarFlag... flags) {
        if (color == null) {
            throw new IllegalArgumentException("color is null");
        }
        if (style == null) {
            throw new IllegalArgumentException("style is null");
        }
        final McBossBar bar = new McBossBar(title, color, style, flags);
        track(bar);
        return bar;
    }

    /** {@code Server#createBossBar(NamespacedKey, String, BarColor, BarStyle, BarFlag...)}。 */
    public KeyedBossBar createKeyed(final NamespacedKey key, final String title,
                                    final BarColor color, final BarStyle style,
                                    final BarFlag... flags) {
        if (key == null) {
            throw new IllegalArgumentException("key is null");
        }
        final McKeyedBossBar bar = new McKeyedBossBar(key, title, color, style, flags);
        final McKeyedBossBar previous = keyed.putIfAbsent(key, bar);
        if (previous != null) {
            throw new IllegalArgumentException(
                    "BossBar 已存在（同名 key 不允许重复注册，vanilla CustomBossEvents 同样拒绝）: "
                    + key);
        }
        track(bar);
        return bar;
    }

    private void track(final McBossBar bar) {
        drainGcQueue();
        BossBridge.noteCreated();
        all.add(new WeakReference<>(bar, gcQueue));
    }

    /**
     * P-perf4-H5：从弱引用表移除一个已结束生命周期的 bar（removeBossBar → release 路径）。
     *
     * <p>原实现只在 {@link #activeBossBars} 里清理，插件若从不调用该 API，
     * 每次 create/remove 都会在 {@code all} 里留下一个 ~40B 的 WeakReference（无界增长）。
     * 这里按 <b>identity</b> 移除（WeakReference.equals = 引用同一对象），不依赖 bar 的 equals。
     */
    void untrack(final McBossBar bar) {
        if (bar == null) {
            return;
        }
        for (final WeakReference<McBossBar> ref : all) {
            if (ref.get() == bar) {
                all.remove(ref);
            }
        }
    }

    /** P-perf4-H5：清掉已被 GC 的弱引用（不依赖是否有人调用 activeBossBars）。 */
    private void drainGcQueue() {
        Reference<? extends McBossBar> ref;
        while ((ref = gcQueue.poll()) != null) {
            all.remove(ref);
        }
    }

    // ==================================================================
    // 注册表查询
    // ==================================================================

    /** {@code Server#getBossBars()}：keyed bars 的稳定快照迭代器。 */
    public Iterator<KeyedBossBar> bossBars() {
        final List<KeyedBossBar> snapshot = new ArrayList<>(keyed.size());
        for (final McKeyedBossBar bar : keyed.values()) {
            snapshot.add(bar);
        }
        return snapshot.iterator();
    }

    /** {@code Server#getBossBar(NamespacedKey)}；不存在返回 {@code null}（Bukkit 契约）。 */
    public KeyedBossBar bossBar(final NamespacedKey key) {
        return (key == null) ? null : keyed.get(key);
    }

    /** {@code Server#removeBossBar(NamespacedKey)}：删到返回 true（删完发 REMOVE）。 */
    public boolean removeBossBar(final NamespacedKey key) {
        drainGcQueue();
        if (key == null) {
            return false;
        }
        final McKeyedBossBar removed = keyed.remove(key);
        if (removed == null) {
            return false;
        }
        removed.release();  // release → untrack（P-perf4-H5：立刻从弱引用表移除）
        return true;
    }

    /**
     * 真实玩家断线清理（{@code PlayerRegistry.onLeave} 调用）。
     *
     * <p>语义（Paper {@code CraftBossBar}/{@code ServerBossEvent}）：玩家退服后不再
     * 属于任何 BossBar 的玩家集合；原实现只有插件显式 {@code removePlayer}/{@code
     * removeBossBar} 才会移除，离线玩家句柄会一直留在集合里 —— 之后每次 setTitle/
     * setProgress 都对失效 entity_id 发包（小泄漏 + 语义错误）。
     *
     * <p>遍历所有仍被引用的 bar（含 keyed 与无名；{@code all} 弱引用表覆盖两者），
     * 按网络 entity_id 移除该玩家的引用。不发 REMOVE 包：连接已断，发包无意义
     * （native 侧对失效 entity_id 返回 0），状态清理才是目的。
     *
     * @param entityId 网络实体 id（{@code PlaySlot::entity_id}；{@code <=0} 直接返回 0）
     * @return 从各 bar 玩家集合中移除的总引用数
     */
    public int onPlayerLeave(final int entityId) {
        if (entityId <= 0) {
            return 0;
        }
        drainGcQueue();
        int removed = 0;
        for (final WeakReference<McBossBar> ref : all) {
            final McBossBar bar = ref.get();
            if (bar == null) {
                all.remove(ref);
                continue;
            }
            removed += bar.onPlayerLeave(entityId);
        }
        return removed;
    }

    /**
     * 真实连接进服重放（{@code PlayerRegistry.onJoin} 调用；fix-ui-packets）。
     *
     * <p><b>为什么需要</b>：宿主在无连接时会创建一个合成回退 {@link org.bukkit.entity.Player}
     * （{@code PlayerRegistry.fallback()}）。插件在 {@code onEnable}/首 tick 里
     * {@code createBossBar(...).addPlayer(fallback)} 时，ADD 包在<b>还没有任何 PLAY 连接</b>
     * 时发出（native 写出 0 连接），而这条 bar 的玩家集合此后只含回退句柄；真实客户端
     * 进服后集合里没有它 → 永远收不到 ADD（BossBar 不显示，直到插件重新 addPlayer）。
     *
     * <p>本方法在<b>真实连接进入 PLAY 的那个时刻</b>（每次连接 1 次，低频路径）把所有
     * 「可见且玩家集合含回退句柄」的 bar 各自重放一条定向 ADD（{@code target = 该连接
     * entityId}，不广播给其他连接）。只重放不加集合：后续 setTitle/setProgress 仍按既有
     * 语义投递（回退句柄 → 广播），不改变正常单连接行为逐字不变。
     *
     * <p><b>性能</b>：只在连接进服时走 1 次，O(活跃 bar 数)（通常 0–3），非 tick 热路径；
     * 无锁（弱引用表 + 每 bar 一次 JNI），不进默认 43 行输出。
     *
     * @param player 刚注册的真实 {@link com.mcchajian.rt.bukkit.McPlayer}
     * @return 重放的 bar 数（0 = 无需重放，属正常状态）
     */
    public int onPlayerJoin(final Player player) {
        if (player == null) {
            return 0;
        }
        if (!(player instanceof com.mcchajian.rt.bukkit.McPlayer)) {
            return 0;  // 非网络玩家句柄：没有定向连接可发
        }
        final int entityId = ((com.mcchajian.rt.bukkit.McPlayer) player).getNetworkEntityId();
        if (entityId <= 0) {
            return 0;  // 还没绑定连接：native 侧无槽可写，重放无意义
        }
        final Player fallback = com.mcchajian.rt.player.PlayerRegistry.fallback();
        if (fallback == null || fallback == player) {
            return 0;
        }
        drainGcQueue();
        int replayed = 0;
        for (final WeakReference<McBossBar> ref : all) {
            final McBossBar bar = ref.get();
            if (bar == null) {
                all.remove(ref);
                continue;
            }
            // 只补「创建于回退句柄阶段」的 bar：集合里含回退玩家 = 它的 ADD 早于本连接。
            if (bar.contains(fallback) && bar.replayAddTo(player)) {
                replayed++;
            }
        }
        return replayed;
    }

    /**
     * {@code Player#activeBossBars()}：该玩家所在的所有未 GC 的 bar（快照）。
     *
     * <p>弱引用表在本次调用时清理已 GC 的引用（O(n) 但 n = 活跃 bar 数，很小）。
     */
    public Iterable<? extends BossBar> activeBossBars(final Player player) {
        drainGcQueue();
        if (player == null) {
            return java.util.Collections.emptyList();
        }
        final List<BossBar> out = new ArrayList<>();
        for (final WeakReference<McBossBar> ref : all) {
            final McBossBar bar = ref.get();
            if (bar == null) {
                all.remove(ref);
                continue;
            }
            if (bar.contains(player)) {
                out.add(bar);
            }
        }
        return java.util.Collections.unmodifiableList(out);
    }

    /** 当前仍存活（未 GC）的 bar 数（诊断/自测用）。 */
    public int liveBars() {
        drainGcQueue();
        int live = 0;
        for (final WeakReference<McBossBar> ref : all) {
            if (ref.get() != null) {
                live++;
            }
        }
        return live;
    }

    /** 注册表中的 keyed bar 数（诊断/自测用）。 */
    public int keyedBars() {
        return keyed.size();
    }

    private static void checkKey(final NamespacedKey key) {
        Objects.requireNonNull(key, "key");
    }
}
