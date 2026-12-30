package com.mcchajian.rt.event;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

import net.kyori.adventure.text.Component;

import org.bukkit.Location;

import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.player.PlayerRegistry;

import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.SimplePluginManager;

/**
 * <b>真实玩家生命周期事件派发器</b>（C++ 连接线程 upcall → Java 派发）。
 *
 * <h2>为什么 join/quit 走队列、而 move 同步派发</h2>
 * C++ 在<b>真实网络时间点</b>回调 Java（{@code PlayerRegistry.onJoin/onMove/onLeave}，
 * 连接线程）；而本运行时的世界写入契约是<b>单生产者 tick 线程</b>
 * （{@code WorldView}/{@code StoreView} 的直写环 + 通知环都是 tick 线程独占）。
 * 插件监听器又常在 {@code PlayerJoinEvent} 里写世界；若在连接线程直接派发，就会与
 * tick 线程并发写世界（违反契约、可能丢写）。因此 {@link PlayerJoinEvent} /
 * {@link PlayerQuitEvent} 只做<b>无锁入队</b>，由 {@code Bootstrap.onTick} 在 tick
 * 线程 {@link #pump(SimplePluginManager)}：
 * <ul>
 *   <li>{@link PlayerJoinEvent} —— C++ 玩家进 PLAY 的真实 upcall（每连接一次，含真实 name/uuid/坐标）；</li>
 *   <li>{@link PlayerQuitEvent} —— C++ 断线 upcall（玩家在事件期间仍在线，派发后由
 *       {@code PlayerRegistry.onLeave} 置离线）。</li>
 * </ul>
 *
 * <h2>{@link PlayerMoveEvent}：必须同步派发 + 取消必须可回滚（P1 修复）</h2>
 * 审计 §1.11：旧实现在 tick 线程 {@code pump()} 派发 move，<b>派发后不检查
 * {@code isCancelled()}</b>，而坐标早已写进 C++ 实体池 —— 插件
 * {@code PlayerMoveEvent#setCancelled(true)}（防走查/区域禁足的通行写法）<b>静默失效</b>。
 * 修复采用<b>权威语义</b>（与 CraftBukkit {@code ServerGamePacketListenerImpl.handleMovePlayer}
 * 一致）：<b>在移动包处理路径上同步派发</b>，派发结果（是否取消）返回给调用方
 * {@code PlayerRegistry.onMove}；取消时调用方立即用 {@code from} 回写实体池坐标，
 * C++ 再把服务端位置回退并下发 {@code Teleport Entity(0x7B)} 回拉客户端。
 * 正常路径每移动包一次派发（真实服务端同为每移动包一次），不再按 tick 合并。
 *
 * <h2>线程模型</h2>
 * join/quit：连接线程 {@code ConcurrentLinkedQueue.offer}（无锁、O(1)、不阻塞网络），
 * tick 线程 drain + 派发，队列空时开销为 1 次 volatile 读 + 1 次 isEmpty。
 * move：连接线程同步调用 {@link SimplePluginManager#call} —— 派发源是已 bake 的
 * volatile {@code RegisteredListener[]}（{@code SimplePluginManager} 的派发热路径
 * 不做排序/不加锁），不经过 tick 线程；因此取消结果能在<b>同一个移动包</b>内生效。
 */
public final class PlayerEventDispatcher {

    /** 待派发 join（FIFO；进服顺序）。 */
    private static final ConcurrentLinkedQueue<JoinRecord> JOINS = new ConcurrentLinkedQueue<>();
    /** 待派发 quit（FIFO；退服顺序）。 */
    private static final ConcurrentLinkedQueue<QuitRecord> QUITS = new ConcurrentLinkedQueue<>();

    /** 事件系统就绪后的插件管理器（{@code Bootstrap.start} 绑定；volatile 单次读）。 */
    private static volatile SimplePluginManager boundManager;

    /** 已入队 join 数（诊断）。 */
    private static final AtomicLong JOIN_QUEUED = new AtomicLong();
    /** 已派发 join 数（诊断）。 */
    private static final AtomicLong JOIN_DISPATCHED = new AtomicLong();
    /** 已派发 quit 数（诊断）。 */
    private static final AtomicLong QUIT_DISPATCHED = new AtomicLong();
    /** 已派发 move 数（诊断）。 */
    private static final AtomicLong MOVE_DISPATCHED = new AtomicLong();
    /** 被插件取消的 move 数（诊断；每次取消都应伴随实体池回滚 + 0x7B 回拉）。 */
    private static final AtomicLong MOVE_CANCELLED = new AtomicLong();

    private PlayerEventDispatcher() {
    }

    // ==================================================================
    // 事件系统绑定（Bootstrap.start 在创建 SimplePluginManager 后调用）
    // ==================================================================

    /**
     * 绑定插件管理器（幂等；{@code null} 忽略）。move 事件在连接线程同步派发，
     * 因此需要在任何真实连接进入 PLAY 之前完成绑定。
     *
     * @param pm 真实插件管理器
     */
    public static void bind(final SimplePluginManager pm) {
        if (pm != null) {
            boundManager = pm;
        }
    }

    // ==================================================================
    // C++ 连接线程入口
    // ==================================================================

    /**
     * 真实玩家进入 PLAY（{@code PlayerRegistry.onJoin} 建好该连接自己的 {@link McPlayer}
     * 之后调用）。
     *
     * @param player 该连接的真实玩家句柄
     */
    public static void onJoin(final McPlayer player) {
        if (player == null) {
            return;
        }
        final String name = player.getName();
        JOINS.offer(new JoinRecord(player,
                Component.text(((name != null) ? name : "<unknown>") + " joined the game")));
        JOIN_QUEUED.incrementAndGet();
    }

    /**
     * 真实玩家断线（{@code PlayerRegistry.onLeave} 移除注册表之前调用；玩家在事件期间
     * 仍是 online 状态）。
     *
     * @param player 该连接的真实玩家句柄
     */
    public static void onQuit(final McPlayer player) {
        if (player != null) enqueueQuit(player, null);
    }

    public static void enqueueQuit(final McPlayer player, final java.util.concurrent.CountDownLatch saved) {
        final String name = player.getName();
        QUITS.offer(new QuitRecord(player,
                Component.text(((name != null) ? name : "<unknown>") + " left the game"), saved));
    }

    /**
     * 真实移动（{@code PlayerRegistry.onMove} 在写 C++ 实体池之后、同一连接线程同步调用）。
     *
     * <p>{@code from} 是<b>写前</b>位置；{@code to} 取 {@code player.getLocation()}（写后
     * 的服务端权威位置，NaN 朝向已按"保持原值"语义归一）。派发结果直接返回：
     * {@code true} = 插件取消，调用方必须立即把实体池坐标回写 {@code from}（并在 C++ 侧
     * 回退服务端位置 + 发 0x7B 回拉客户端）。
     *
     * @param player 玩家句柄（{@code null} = 无事件可派发，按"未取消"返回）
     * @param from   移动前位置（{@code null} = 无快照，按"未取消"返回）
     * @return {@code true} = 插件取消了本次移动
     */
    public static boolean dispatchMove(final McPlayer player, final Location from) {
        if (player == null || from == null) {
            return false;
        }
        final SimplePluginManager pm = boundManager;
        if (pm == null) {
            // 事件系统未就绪（无插件可取消）：明确返回"未取消"，不伪造派发。
            return false;
        }
        // to 必须带真实朝向：McPlayer#getLocation() 只填 x/y/z（yaw/pitch 为 0），
        // 直接用它会让 PlayerMoveEvent#getTo().getYaw() 失真（朝向事件语义错误）。
        final Location to = new Location(player.getWorld(),
                player.getX(), player.getY(), player.getZ(),
                player.getYaw(), player.getPitch());
        final PlayerMoveEvent event = new PlayerMoveEvent(player, from, to);
        pm.call(event);
        MOVE_DISPATCHED.incrementAndGet();
        if (event.isCancelled()) {
            MOVE_CANCELLED.incrementAndGet();
            return true;
        }
        return false;
    }

    // ==================================================================
    // tick 线程入口（Bootstrap.onTick 调用；同步派发 join/quit）
    // ==================================================================

    /**
     * 在 tick 线程派发全部待处理 join/quit（join → quit 顺序；各自保留 FIFO）。
     * move 不在此处：见 {@link #dispatchMove(McPlayer, Location)}（连接线程同步派发，
     * 取消必须在同一移动包内生效）。
     *
     * @param pm 真实插件管理器（{@code null} = 未启动，丢弃本批，不抛异常）
     */
    public static void pump(final SimplePluginManager pm) {
        if (pm == null) {
            JOINS.clear();
            QuitRecord quit;
            while ((quit = QUITS.poll()) != null) quit.complete();
            return;
        }
        bind(pm);
        // join：进服顺序派发（真实 PlayerJoinEvent 在玩家加入到在线列表后派发）。
        JoinRecord join;
        while ((join = JOINS.poll()) != null) {
            final PlayerJoinEvent event = new PlayerJoinEvent(join.player);
            event.joinMessage(join.message);
            pm.call(event);
            // 一处派发 → 两个订阅者：同一真实 join 事件源也 post 到 Forge 游戏总线
            // （无 Forge 订阅者时内部 1 次 volatile 读直接返回，零构造）。
            com.mcchajian.rt.mod.forge.ForgeGameEvents.postPlayerLoggedIn(
                    join.player, join.player.getName());
            // Fabric：ServerPlayConnectionEvents.JOIN —— 复用同一个真实 join 派发点
            // （不另起一套；无 Fabric 模组时 sets 为空数组，1 次 volatile 读即返回）。
            com.mcchajian.rt.mod.FabricEventHooks.onJoin(join.player);
            JOIN_DISPATCHED.incrementAndGet();
        }
        // quit：退服顺序派发（玩家仍 online；PlayerRegistry.onLeave 在入队后才置离线）。
        QuitRecord quit;
        while ((quit = QUITS.poll()) != null) {
            try {
                final PlayerQuitEvent event =
                        new PlayerQuitEvent(quit.player, quit.message, PlayerQuitEvent.QuitReason.DISCONNECTED);
                pm.call(event);
                // 一处派发 → 两个订阅者：同一真实 quit 事件源也 post 到 Forge 游戏总线。
                com.mcchajian.rt.mod.forge.ForgeGameEvents.postPlayerLoggedOut(
                        quit.player, quit.player.getName());
                // Fabric：ServerPlayConnectionEvents.DISCONNECT（同一个真实 quit 派发点）。
                com.mcchajian.rt.mod.FabricEventHooks.onQuit(quit.player);
                QUIT_DISPATCHED.incrementAndGet();
            } finally {
                quit.complete();
            }
        }
    }

    /** 当前待派发队列表（join/quit）是否为空（诊断/探针用）。 */
    public static void finishPending() {
        pump(boundManager);
    }

    public static boolean isEmpty() {
        return JOINS.isEmpty() && QUITS.isEmpty();
    }

    /**
     * 是否已经出现过<b>真实连接</b>（进服入队或退服派发，或注册表里有真实在线玩家）。
     *
     * <p>用途：{@code Bootstrap.onTick} 的 tick0 合成 join 只在"完全无连接"的基线场景
     * 允许发生 —— 一旦有真实连接（哪怕还在队列里），就绝不伪造 join 事件。</p>
     *
     * @return true = 存在真实连接
     */
    public static boolean hasRealConnections() {
        return JOIN_QUEUED.get() > 0L || QUIT_DISPATCHED.get() > 0L
                || PlayerRegistry.hasRealPlayers();
    }

    /** 诊断计数：{@code queued_join=... dispatched_join=... dispatched_move=... dispatched_quit=...}。 */
    public static String describe() {
        return "queued_join=" + JOIN_QUEUED.get()
                + " dispatched_join=" + JOIN_DISPATCHED.get()
                + " dispatched_move=" + MOVE_DISPATCHED.get()
                + " dispatched_quit=" + QUIT_DISPATCHED.get()
                + " move_cancelled=" + MOVE_CANCELLED.get()
                + " online=" + PlayerRegistry.onlineCount();
    }

    // ---- 入队记录（小对象分配只发生在真实网络事件点；默认无连接 = 0 分配） ----

    private static final class JoinRecord {
        final McPlayer player;
        final Component message;

        JoinRecord(final McPlayer player, final Component message) {
            this.player = player;
            this.message = message;
        }
    }

    private static final class QuitRecord {
        final McPlayer player;
        final Component message;

        final java.util.concurrent.CountDownLatch saved;

        QuitRecord(final McPlayer player, final Component message, final java.util.concurrent.CountDownLatch saved) {
            this.player = player;
            this.message = message;
            this.saved = saved;
        }

        void complete() {
            try {
                com.mcchajian.rt.bukkit.PlayerSleep.detach(player);
            } finally {
                if (saved != null) saved.countDown();
            }
        }
    }
}
