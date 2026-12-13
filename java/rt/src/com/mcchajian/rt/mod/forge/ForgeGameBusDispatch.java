package com.mcchajian.rt.mod.forge;

import java.util.concurrent.atomic.AtomicLong;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.EventBus;
import net.minecraftforge.eventbus.api.IEventBus;

/**
 * <b>Forge 游戏事件派发实现</b>（懒加载隔离层：只由 {@link ForgeGameEvents} 在
 * Forge 运行时激活后首次调用时类加载）——宿主真实事件源 → {@code MinecraftForge.EVENT_BUS}。
 *
 * <p>设计要点（对应审计报告 C-6"游戏总线零 post"的修复）：</p>
 * <ul>
 *   <li><b>一处派发 → 两个订阅者</b>：join/quit/break/place/chat/damage/world-load 的宿主
 *       派发点（{@code PlayerEventDispatcher.pump}、{@code Bootstrap.dispatchXxx}、
 *       {@code ChatDispatcher.dispatch}）在调用 Bukkit {@code pm.call()} 的同一个函数里
 *       调本门面 → Forge {@code MinecraftForge.EVENT_BUS}。两个平台订阅者由同一事件源派发，
 *       而不是各造一份事件。</li>
 *   <li><b>只在有订阅者时 post</b>：{@link #hasGameSubscribers()} 是 1 次 volatile 读；
 *       无订阅者时连事件对象都不构造。每 tick 的 {@code ServerTickEvent} 额外走
 *       {@link #postServerTick} 的类型级检查（{@code hasListenersFor}），
 *       所以"该类型没人订阅"时每 tick 零分配。</li>
 *   <li><b>异常语义对齐 FML</b>：监听器抛异常不静默吞掉 —— 记录一行 stderr 后向上抛，
 *       让 mod 明确失败（真实 Forge 的失败语义）。</li>
 *   <li><b>取消语义</b>：{@code BreakEvent}/{@code EntityPlaceEvent} 可取消；返回值交给
 *       宿主派发点与 Bukkit 的 {@code isCancelled()} 合并（任一端取消 → 同一回滚路径）。</li>
 * </ul>
 *
 * <p><b>线程</b>：与 Bukkit 派发点同一线程（tick 线程），单生产者写世界契约不变。</p>
 */
public final class ForgeGameBusDispatch {

    private static final AtomicLong POSTED = new AtomicLong();
    private static final AtomicLong SKIPPED = new AtomicLong();
    private static final AtomicLong ERRORS = new AtomicLong();

    /** 命令选择集名（避免宿主直接引用 {@code net.minecraftforge.event.RegisterCommandsEvent}）。 */
    public static final String COMMAND_SELECTION_DEDICATED = "DEDICATED";

    private ForgeGameBusDispatch() {
    }

    /** 游戏总线是否有任何 Forge 订阅者（零订阅者快路径；1 次 volatile 读）。 */
    public static boolean hasGameSubscribers() {
        final IEventBus bus = MinecraftForge.EVENT_BUS;
        return bus instanceof EventBus && ((EventBus) bus).hasListeners();
    }

    /** 游戏总线是否可能收到该事件类型（用于每 tick 的高频事件，避免无谓构造）。 */
    public static boolean hasSubscriptionFor(final Class<? extends net.minecraftforge.eventbus.api.Event> type) {
        final IEventBus bus = MinecraftForge.EVENT_BUS;
        return bus instanceof EventBus && ((EventBus) bus).hasListenersFor(type);
    }

    /**
     * post 一个游戏事件（无匹配订阅者时返回 0，且不遍历监听链）。
     *
     * @param event 事件（null 忽略）
     * @return 实际收到事件的 Forge 监听器数
     */
    public static int post(final net.minecraftforge.eventbus.api.Event event) {
        if (event == null) {
            return 0;
        }
        final IEventBus bus = MinecraftForge.EVENT_BUS;
        if (!(bus instanceof EventBus)) {
            SKIPPED.incrementAndGet();
            return 0;
        }
        final EventBus forgeBus = (EventBus) bus;
        try {
            final int invoked = forgeBus.postAndCountIfListening(event);
            if (invoked > 0) {
                POSTED.incrementAndGet();
            } else {
                SKIPPED.incrementAndGet();
            }
            return invoked;
        } catch (RuntimeException failure) {
            ERRORS.incrementAndGet();
            System.err.println("[forge] game-event dispatch failed: "
                    + event.getClass().getName() + ": " + failure);
            throw failure;
        }
    }

    // ------------------------------------------------------------- 11 域派发入口

    /** 域 1：玩家加入（真实 Forge {@code PlayerLoggedInEvent}）。 */
    public static void postPlayerLoggedIn(final Object player, final String username) {
        if (!hasGameSubscribers()) {
            return;  // 零订阅者快路径：不构造事件对象
        }
        post(new PlayerEvent.PlayerLoggedInEvent(player, username));
    }

    /** 域 2：玩家离开（真实 Forge {@code PlayerLoggedOutEvent}）。 */
    public static void postPlayerLoggedOut(final Object player, final String username) {
        if (!hasGameSubscribers()) {
            return;
        }
        post(new PlayerEvent.PlayerLoggedOutEvent(player, username));
    }

    /** 域 9：玩家重生（真实 Forge {@code PlayerRespawnEvent}）。 */
    public static void postPlayerRespawn(final Object player, final String username,
                                         final boolean enderPearl) {
        if (!hasGameSubscribers()) {
            return;
        }
        post(new PlayerEvent.PlayerRespawnEvent(player, username, enderPearl));
    }

    /**
     * 域 3：方块破坏（真实 Forge {@code BlockEvent.BreakEvent}，可取消）。
     *
     * @return true = Forge 监听器取消了本次破坏（宿主与 Bukkit 取消合并处理）
     */
    public static boolean postBlockBreak(final Object level, final int x, final int y, final int z,
                                         final int state, final Object player, final String username) {
        if (!hasGameSubscribers()) {
            return false;  // 零订阅者快路径：不构造事件对象、不进入总线
        }
        final BlockEvent.BreakEvent event =
                new BlockEvent.BreakEvent(level, x, y, z, state, player, username);
        post(event);
        return event.isCanceled();
    }

    /**
     * 域 4：方块放置（真实 Forge {@code BlockEvent.EntityPlaceEvent}，可取消）。
     *
     * @return true = Forge 监听器取消了本次放置
     */
    public static boolean postBlockPlace(final Object level, final int x, final int y, final int z,
                                         final int placedState, final int replacedState,
                                         final Object entity, final String username) {
        if (!hasGameSubscribers()) {
            return false;
        }
        final BlockEvent.EntityPlaceEvent event =
                new BlockEvent.EntityPlaceEvent(level, x, y, z, placedState, replacedState,
                        entity, username);
        post(event);
        return event.isCanceled();
    }

    /**
     * 域 5：聊天（真实 Forge {@code ServerChatEvent}，不可取消、可改写）。
     *
     * @return 监听器改写后的文本（无订阅者/未改写时就是入参；监听器置 null = 丢弃本次聊天）
     */
    public static String postServerChat(final Object player, final String username,
                                        final String message) {
        if (!hasGameSubscribers()) {
            return message;  // 无 Forge 订阅者：文本原样透传（不构造事件）
        }
        final ServerChatEvent event = new ServerChatEvent(player, username, message);
        post(event);
        return event.getMessage();
    }

    /** 域 6：命令注册（真实 Forge {@code RegisterCommandsEvent}，每次启动一次）。 */
    public static void postRegisterCommands(final Object dispatcher, final String selection,
                                            final int commandCount) {
        if (!hasGameSubscribers()) {
            return;
        }
        post(new RegisterCommandsEvent(dispatcher, selection, commandCount));
    }

    /**
     * 域 7：服务端 tick（真实 Forge {@code TickEvent.ServerTickEvent}）。
     *
     * <p>性能契约：先查"该类型是否有订阅者"，没有则<b>连事件对象都不构造</b>；
     * 因此默认运行（无 Forge mod）每 tick 只有两次无分配的类型检查。</p>
     */
    public static void postServerTick(final boolean start, final long tick) {
        // 形参用 boolean 而不是 TickEvent.Phase：宿主的调用描述符不能引用
        // net.minecraftforge 类型，否则默认启动会在类解析时把 TickEvent/Phase 一起加载。
        if (!hasSubscriptionFor(TickEvent.ServerTickEvent.class)) {
            SKIPPED.incrementAndGet();
            return;
        }
        post(new TickEvent.ServerTickEvent(
                start ? TickEvent.Phase.START : TickEvent.Phase.END, tick));
    }

    /** 域 8：实体伤害（真实 Forge {@code LivingDamageEvent}，不可取消、可观察）。 */
    public static float postLivingDamage(final Object entity, final String entityName,
                                         final float amount, final Object source,
                                         final String sourceName) {
        if (!hasGameSubscribers()) {
            return amount;
        }
        final LivingDamageEvent event =
                new LivingDamageEvent(entity, entityName, amount, source, sourceName);
        post(event);
        return event.getAmount();
    }

    /** 域 10：世界加载（真实 Forge {@code LevelEvent.Load}）。 */
    public static void postLevelLoad(final Object level, final String levelName) {
        if (!hasGameSubscribers()) {
            return;
        }
        post(new LevelEvent.Load(level, levelName));
    }

    /** 诊断串（探针/汇总用；默认运行不打印；未激活时不加载任何 Forge 类）。 */
    public static String describe() {
        return "posted=" + POSTED.get() + " skipped=" + SKIPPED.get()
                + " errors=" + ERRORS.get() + " subscribers=" + hasGameSubscribers()
                + " listeners=" + listenerCount();
    }

    private static int listenerCount() {
        final IEventBus bus = MinecraftForge.EVENT_BUS;
        return bus instanceof EventBus ? ((EventBus) bus).listenerCount() : 0;
    }
}
