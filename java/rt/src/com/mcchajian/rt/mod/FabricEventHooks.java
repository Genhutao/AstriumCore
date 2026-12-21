package com.mcchajian.rt.mod;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * Fabric 事件派的 <b>宿主接线门面</b>（C-2 修复）：把真实宿主事件源（Bukkit join/quit、
 * tick、聊天、伤害、破块）接到 Fabric API 最小面的事件对象上。
 *
 * <h2>为什么需要门面</h2>
 * {@link FabricApiEvents} 只能"按类名字符串反射派发"；每个 tick 都要派发 2 次，反射
 * {@code Class.forName + getField + getMethod} 是 100+ ns/次，会拖累 tick。本类在模组初始化
 * 完成后把每个命名空间 API loader 的事件对象、{@code listenerCount()}、{@code invoker()}、
 * handler 方法一次性解析成 {@link MethodHandle} 并缓存：
 * <ul>
 *   <li><b>0 监听器</b>：只有 1 次 volatile 数组读 + 1 次 {@code listenerCount} 调用（≈10 ns），
 *       不做全量遍历、不反射；</li>
 *   <li><b>有监听器</b>：直接调用 invoker（生成代码的监听器循环，非反射），派发语义与
 *       Fabric 一致（boolean "allow" 事件按 {@code ALLOW = 全部监听器都返回 true} 聚合，
 *       0 监听器 = 允许）。</li>
 * </ul>
 *
 * <h2>派发点（复用 Bukkit 已真接线的同一处，不另起一套）</h2>
 * <table>
 *   <tr><td>{@code ServerPlayConnectionEvents.JOIN}</td><td>{@code PlayerEventDispatcher.pump}
 *       的 {@code pm.call(PlayerJoinEvent)} 之后</td></tr>
 *   <tr><td>{@code ServerPlayConnectionEvents.DISCONNECT}</td><td>同上（quit 分支）</td></tr>
 *   <tr><td>{@code ServerTickEvents.START_SERVER_TICK / END_SERVER_TICK}</td>
 *       <td>{@code Bootstrap.onTick} 头/尾（每 tick 两次静态调用）</td></tr>
 *   <tr><td>{@code ServerMessageEvents.ALLOW_CHAT_MESSAGE / CHAT_MESSAGE}</td>
 *       <td>{@code ChatBridge.ChatRequest.dispatch}（native 聊天桥的 tick 线程派发点）</td></tr>
 *   <tr><td>{@code ServerLivingEntityEvents.ALLOW_DAMAGE / AFTER_DAMAGE}</td>
 *       <td>{@code Bootstrap.dispatchEntityDamage}</td></tr>
 *   <tr><td>{@code PlayerBlockBreakEvents.BEFORE / AFTER}</td>
 *       <td>{@code Bootstrap} 破块派发（type=2 / type=3/5 两条路径）</td></tr>
 * </table>
 *
 * <h2>参数语义（诚实边界）</h2>
 * 宿主没有真实 {@code MinecraftServer} / {@code ServerPlayerEntity} 对象，派发时这些参数
 * 一律传 {@code null}（与既有 {@code SERVER_STARTED} 派发一致）；缺失的类型身份由
 * {@link NmsStubs} 按需合成，保证监听器注册（lambda/Proxy）不会 {@code NoClassDefFoundError}。
 * 监听器若对参数调用成员会得到明确的 {@code NoSuchMethodError}（不伪造对象）。
 */
public final class FabricEventHooks {

    /** 空表（默认启动路径：无模组 → 一个字节不生成、零输出、零反射）。 */
    private static final HookSet[] EMPTY = new HookSet[0];

    /** 第 100 轮：每个派发点首次监听器失败只打印一次（避免每 tick 刷屏）。 */
    private static final java.util.Set<String> WARNED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 每个命名空间 API loader 的已解析事件（{@link ModLoader} 在模组初始化后刷新）。 */
    private static volatile HookSet[] sets = EMPTY;

    /** 是否已至少解析成功一个事件（诊断；默认 false）。 */
    private static volatile boolean bound;

    /** 已解析事件总数（诊断/证据）。 */
    private static volatile int boundEvents;

    private FabricEventHooks() {
    }

    // ------------------------------------------------------------------ 装配

    /** 由 {@link ModLoader} 在 API loader 建好、模组初始化完成后调用（幂等）。 */
    static void refresh() {
        final Map<ShadowNamespace.Kind, FabricApiClassLoader> loaders = ModLoader.apiLoaders();
        if (loaders.isEmpty()) {
            sets = EMPTY;
            bound = false;
            boundEvents = 0;
            return;
        }
        final HookSet[] built = new HookSet[loaders.size()];
        int index = 0;
        int events = 0;
        for (Map.Entry<ShadowNamespace.Kind, FabricApiClassLoader> entry : loaders.entrySet()) {
            final HookSet set = new HookSet(entry.getKey().suffix(), entry.getValue(), events);
            events += set.bindAll();
            built[index++] = set;
        }
        sets = built;
        bound = events > 0;
        boundEvents = events;
    }

    /** 关闭/重置（{@link ModLoader#shutdownAll()} 调用；之后恢复默认零开销路径）。 */
    public static void reset() {
        WARNED.clear();
        sets = EMPTY;
        bound = false;
        boundEvents = 0;
    }

    /** 已解析的事件数（诊断）。 */
    public static int boundEventCount() {
        return boundEvents;
    }

    public static boolean isBound() {
        return bound;
    }

    /** 证据行：Fabric 事件面接线状态（只有真的加载了 Fabric 模组时才打印，默认 0 输出）。 */
    public static String describe() {
        final StringBuilder sb = new StringBuilder();
        for (HookSet set : sets) {
            if (sb.length() >= 0 && sb.length() > 0) {
                sb.append(',');
            }
            sb.append(set.describe());
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    // ------------------------------------------------------------------ 派发

    /**
     * 第 100 轮：事件监听器失败按派发点隔离（首次打印真实异常，后续同一派发点不刷屏）。
     * 兼容层宿主里部分事件参数仍是 null / 未建模对象（如 PlayerBlockBreakEvents 的 block
     * state、ServerStarted 的 creative-tab 重建）；单个模组监听器抛异常不应让宿主 tick 或
     * 其它模组的事件派发崩溃。异常如实记录，不伪造成功。
     */
    private static void hookFailed(final String where, final Throwable failure) {
        if (WARNED.add(where)) {
            System.out.println("[mod] WARN fabric-hook " + where + " listener failed: "
                    + describe(failure));
            if (System.getenv("MCCHAJIAN_CMD_DEBUG") != null) {
                failure.printStackTrace(System.out);
            }
        }
    }

    /** 每个 tick 开始时派发 {@code ServerTickEvents.START_SERVER_TICK}。 */
    public static void onTickStart(final long tick) {
        final HookSet[] current = sets;
        for (int i = 0; i < current.length; i++) {
            try {
                current[i].fireTick(true, tick);
            } catch (Throwable failure) {
                hookFailed("tick-start", failure);
            }
        }
    }

    /** 每个 tick 结束时派发 {@code ServerTickEvents.END_SERVER_TICK}。 */
    public static void onTickEnd(final long tick) {
        final HookSet[] current = sets;
        for (int i = 0; i < current.length; i++) {
            try {
                current[i].fireTick(false, tick);
            } catch (Throwable failure) {
                hookFailed("tick-end", failure);
            }
        }
    }

    /** 真实玩家进服（{@code PlayerJoinEvent} 派发之后调用；兼容旧无参调用）。 */
    public static void onJoin() {
        onJoin(null);
    }

    /**
     * 真实玩家进服：第 101 轮起支持传绑定 Bukkit 玩家，为 ServerPlayConnectionEvents.JOIN
     * 构造真实的 handler 参数（class_3244 壳，field_14140=getPlayer()=玩家壳）与 server 门面，
     * 不再让模组监听器读到 null handler。
     */
    public static void onJoin(final Object bukkitPlayer) {
        final HookSet[] current = sets;
        for (int i = 0; i < current.length; i++) {
            try {
                current[i].fireJoin(bukkitPlayer);
            } catch (Throwable failure) {
                hookFailed("join", failure);
            }
        }
    }

    /** 真实玩家退服（{@code PlayerQuitEvent} 派发之后调用；兼容旧无参调用）。 */
    public static void onQuit() {
        onQuit(null);
    }

    public static void onQuit(final Object bukkitPlayer) {
        final HookSet[] current = sets;
        for (int i = 0; i < current.length; i++) {
            try {
                current[i].fireQuit(bukkitPlayer);
            } catch (Throwable failure) {
                hookFailed("quit", failure);
            }
        }
    }

    /**
     * 聊天 "allow" 事件：{@code ServerMessageEvents.ALLOW_CHAT_MESSAGE}。
     *
     * @return {@code true} = 允许广播（没有监听器/全部监听器允许）；{@code false} = 有监听器拒绝
     */
    public static boolean allowChat(final String senderName, final String message) {
        final HookSet[] current = sets;
        boolean allowed = true;
        for (int i = 0; i < current.length; i++) {
            try {
                if (!current[i].fireAllowChat(senderName, message)) {
                    allowed = false;
                }
            } catch (Throwable failure) {
                hookFailed("allow-chat", failure);
            }
        }
        return allowed;
    }

    /** 聊天已经广播（{@code ServerMessageEvents.CHAT_MESSAGE}，只观察/不可取消）。 */
    public static void fireChatMessage(final String senderName, final String message) {
        final HookSet[] current = sets;
        for (int i = 0; i < current.length; i++) {
            try {
                current[i].fireChatMessage(senderName, message);
            } catch (Throwable failure) {
                hookFailed("chat-message", failure);
            }
        }
    }

    /**
     * 实体伤害 "allow" 事件：{@code ServerLivingEntityEvents.ALLOW_DAMAGE}。
     *
     * @return {@code true} = 允许结算（没有监听器/全部允许）；{@code false} = 拒绝（调用方回滚）
     */
    public static boolean allowDamage() {
        final HookSet[] current = sets;
        boolean allowed = true;
        for (int i = 0; i < current.length; i++) {
            try {
                if (!current[i].fireAllowDamage()) {
                    allowed = false;
                }
            } catch (Throwable failure) {
                hookFailed("allow-damage", failure);
            }
        }
        return allowed;
    }

    /** 伤害结算之后（{@code ServerLivingEntityEvents.AFTER_DAMAGE}）。 */
    public static void fireAfterDamage() {
        final HookSet[] current = sets;
        for (int i = 0; i < current.length; i++) {
            try {
                current[i].fireAfterDamage();
            } catch (Throwable failure) {
                hookFailed("after-damage", failure);
            }
        }
    }

    /**
     * 方块破坏 "allow" 事件：{@code PlayerBlockBreakEvents.BEFORE}。
     *
     * @return {@code true} = 允许破坏；{@code false} = 拒绝（调用方回滚）
     */
    public static boolean allowBlockBreak(final Object world, final Object player,
                                          final Object pos, final Object state,
                                          final Object blockEntity) {
        final HookSet[] current = sets;
        boolean allowed = true;
        for (int i = 0; i < current.length; i++) {
            try {
                if (!current[i].fireAllowBlockBreak(world, player, pos, state, blockEntity)) {
                    allowed = false;
                }
            } catch (Throwable failure) {
                hookFailed("allow-block-break", failure);
            }
        }
        return allowed;
    }

    /** 方块破坏已发生（{@code PlayerBlockBreakEvents.AFTER}；真实五参数）。 */
    public static void fireBlockBreakAfter(final Object world, final Object player,
                                           final Object pos, final Object state,
                                           final Object blockEntity) {
        final HookSet[] current = sets;
        for (int i = 0; i < current.length; i++) {
            try {
                current[i].fireBlockBreakAfter(world, player, pos, state, blockEntity);
            } catch (Throwable failure) {
                hookFailed("block-break-after", failure);
            }
        }
    }

    // ------------------------------------------------------------------ 一个命名空间的已解析事件

    /** 一个 API loader 上全部接线事件的 {@link MethodHandle} 快照。 */
    private static final class HookSet {

        private final String label;
        private final ClassLoader loader;
        private final int baseIndex;
        private String error;

        private Hook tickStart;
        private Hook tickEnd;
        private Hook join;
        private Hook quit;
        private Hook allowChat;
        private Hook chatMessage;
        private Hook allowDamage;
        private Hook afterDamage;
        private Hook allowBlockBreak;
        private Hook blockBreakAfter;

        HookSet(final String label, final ClassLoader loader, final int baseIndex) {
            this.label = label;
            this.loader = loader;
            this.baseIndex = baseIndex;
        }

        int bindAll() {
            int ok = 0;
            ok += bind("tick-start", "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents",
                    "START_SERVER_TICK", "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents$StartTick");
            ok += bind("tick-end", "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents",
                    "END_SERVER_TICK", "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents$EndTick");
            ok += bind("join", "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents",
                    "JOIN", "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents$Join");
            ok += bind("quit", "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents",
                    "DISCONNECT", "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents$Disconnect");
            ok += bind("allow-chat", "net.fabricmc.fabric.api.message.v1.ServerMessageEvents",
                    "ALLOW_CHAT_MESSAGE", "net.fabricmc.fabric.api.message.v1.ServerMessageEvents$AllowChatMessage");
            ok += bind("chat-message", "net.fabricmc.fabric.api.message.v1.ServerMessageEvents",
                    "CHAT_MESSAGE", "net.fabricmc.fabric.api.message.v1.ServerMessageEvents$ChatMessage");
            ok += bind("allow-damage", "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents",
                    "ALLOW_DAMAGE", "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents$AllowDamage");
            ok += bind("after-damage", "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents",
                    "AFTER_DAMAGE", "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents$AfterDamage");
            ok += bind("allow-break", "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents",
                    "BEFORE", "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents$Before");
            ok += bind("break-after", "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents",
                    "AFTER", "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents$After");
            return ok;
        }

        /** 解析并校验一个事件：字段非 null、handler 只有一个抽象方法、invoker 可直接调用。 */
        private int bind(final String what, final String eventClassDotted, final String fieldName,
                final String handlerDotted) {
            try {
                final Class<?> eventClass = Class.forName(eventClassDotted, true, loader);
                final Object event = eventClass.getField(fieldName).get(null);
                if (event == null) {
                    throw new IllegalStateException("事件字段未初始化 " + eventClassDotted + "#" + fieldName
                            + "（<clinit> 未生成）");
                }
                final Class<?> handlerType = Class.forName(handlerDotted, true, loader);
                final Method sam = singleAbstractMethod(handlerType);
                if (sam == null) {
                    throw new IllegalStateException("handler 没有抽象方法: " + handlerDotted);
                }
                // 第 100 轮：兼容真实 Fabric API ArrayBackedEvent（无 listenerCount；invoker 是
                // 模组工厂生成的 handler lambda，不实现本运行时生成的 FabricInvokerN）与生成
                // FabricEvent：监听器数缺失时退到 FabricApiEvents.listenerCount（读 handlers
                // 数组），handler MethodHandle 直接取 handler 接口的 SAM 方法（两者都实现该
                // 接口），这样 receiver 类型不再绑定生成 invoker 类。
                Method countMethod = null;
                try {
                    countMethod = event.getClass().getMethod("listenerCount");
                } catch (NoSuchMethodException ignored) {
                    // real Fabric ArrayBackedEvent; Hook falls back to FabricApiEvents.listenerCount
                }
                final Method invokerMethod = event.getClass().getMethod("invoker");
                sam.setAccessible(true);
                final MethodHandle count = countMethod == null
                        ? null : MethodHandles.lookup().unreflect(countMethod);
                final MethodHandle invokerGet = MethodHandles.lookup().unreflect(invokerMethod);
                final MethodHandle handler = MethodHandles.lookup().unreflect(sam);
                final Hook hook = new Hook(event, count, invokerGet, handler, sam);
                switch (what) {
                    case "tick-start":
                        tickStart = hook;
                        break;
                    case "tick-end":
                        tickEnd = hook;
                        break;
                    case "join":
                        join = hook;
                        break;
                    case "quit":
                        quit = hook;
                        break;
                    case "allow-chat":
                        allowChat = hook;
                        break;
                    case "chat-message":
                        chatMessage = hook;
                        break;
                    case "allow-damage":
                        allowDamage = hook;
                        break;
                    case "after-damage":
                        afterDamage = hook;
                        break;
                    case "allow-break":
                        allowBlockBreak = hook;
                        break;
                    case "break-after":
                        blockBreakAfter = hook;
                        break;
                    default:
                        throw new IllegalStateException("未知事件槽: " + what);
                }
                return 1;
            } catch (Throwable t) {
                if (error == null) {
                    error = what + ": " + FabricEventHooks.describe(t);
                }
                return 0;
            }
        }

        // ---------------------------------------------------------- 派发（0 监听器 = 1 次 int 调用即返回）

        void fireTick(final boolean start, final long tick) {
            final Hook hook = start ? tickStart : tickEnd;
            if (hook != null) {
                hook.dispatchServer();
            }
        }

        void fireJoin(final Object bukkitPlayer) {
            if (join != null) {
                join.dispatchConnection(bukkitPlayer);
            }
        }

        void fireQuit(final Object bukkitPlayer) {
            if (quit != null) {
                quit.dispatchConnection(bukkitPlayer);
            }
        }

        boolean fireAllowChat(final String senderName, final String message) {
            if (allowChat == null) {
                return true;
            }
            return allowChat.allowThreeNull();
        }

        void fireChatMessage(final String senderName, final String message) {
            if (chatMessage != null) {
                chatMessage.dispatchThreeNull();
            }
        }

        boolean fireAllowDamage() {
            if (allowDamage == null) {
                return true;
            }
            return allowDamage.allowDamage();
        }

        void fireAfterDamage() {
            if (afterDamage != null) {
                afterDamage.afterDamage();
            }
        }

        boolean fireAllowBlockBreak(final Object world, final Object player,
                                    final Object pos, final Object state,
                                    final Object blockEntity) {
            if (allowBlockBreak == null) {
                return true;
            }
            return allowBlockBreak.allowArguments(world, player, pos, state, blockEntity);
        }

        void fireBlockBreakAfter(final Object world, final Object player, final Object pos,
                                 final Object state, final Object blockEntity) {
            if (blockBreakAfter != null) {
                blockBreakAfter.dispatchArguments(world, player, pos, state, blockEntity);
            }
        }

        String describe() {
            return label + "(events=" + boundCount()
                    + (error == null ? "" : ", error=" + error) + ")";
        }

        private int boundCount() {
            int n = 0;
            for (Hook h : new Hook[] {tickStart, tickEnd, join, quit, allowChat, chatMessage,
                    allowDamage, afterDamage, allowBlockBreak, blockBreakAfter}) {
                if (h != null) {
                    n++;
                }
            }
            return n;
        }
    }

    /** 一个已解析事件：Event 实例 + 三个直接调用句柄（0 反射）。 */
    private static final class Hook {
        private final Object event;
        private final MethodHandle count;
        private final MethodHandle invoker;
        private final MethodHandle handler;
        private final Method sam;

        Hook(final Object event, final MethodHandle count, final MethodHandle invoker,
                final MethodHandle handler, final Method sam) {
            this.event = event;
            this.count = count;
            this.invoker = invoker;
            this.handler = handler;
            this.sam = sam;
        }

        /** 0 监听器时只花 1 次 listenerCount 调用（≈几 ns）；有监听器才取 invoker 调用。 */
        private Object invokerIfListening() {
            try {
                final int listeners = count != null
                        ? (int) (Integer) count.invoke(event)
                        : FabricApiEvents.listenerCount(event);
                if (listeners == 0) {
                    return null;
                }
                return invoker.invoke(event);
            } catch (Throwable failure) {
                throw rethrow(failure);
            }
        }

        void dispatchOneNull() {
            try {
                final Object inv = invokerIfListening();
                if (inv != null) {
                    // 直接 invoke(对象实参)：签名多态调用按 handler 句柄的 (参数...) 转换，
                    // null 可赋给任何引用参数；不用 invokeWithArguments(数组)（那会把
                    // 数组/List 当成单个实参 → ClassCastException，实测两次）。
                    handler.invoke(inv, (Object) null);
                }
            } catch (Throwable failure) {
                throw rethrow(failure);
            }
        }

        /**
         * 第 101 轮：ServerPlayConnectionEvents.JOIN/DISCONNECT 参数按 handler 接口签名填充：
         * class_3244 → 真实连接 handler 壳（field_14140 绑定进服玩家）；MinecraftServer →
         * 共享门面；PacketSender 仍为 null（宿主暂无出站 PacketSender 语义，如实保留）。
         */
        void dispatchConnection(final Object bukkitPlayer) {
            try {
                final Object inv = invokerIfListening();
                if (inv == null) {
                    return;
                }
                final Class<?>[] ptypes = sam.getParameterTypes();
                final java.util.List<Object> all = new java.util.ArrayList<Object>();
                all.add(inv);
                Object conn = null;
                for (Class<?> ptype : ptypes) {
                    final String name = ptype.getName();
                    if ("net.minecraft.class_3244".equals(name)) {
                        if (conn == null) {
                            conn = com.mcchajian.rt.mixin.RealShadowRuntime
                                    .connectionHandler(bukkitPlayer);
                        }
                        all.add(conn);
                    } else if ("net.minecraft.server.MinecraftServer".equals(name)) {
                        all.add(FabricApiEvents.serverFor(ptype));
                    } else {
                        all.add(null);
                    }
                }
                handler.invokeWithArguments(all);
            } catch (Throwable failure) {
                throw rethrow(failure);
            }
        }

        /** 第 100 轮：tick 事件单参数是 MinecraftServer；传入共享真实门面而不是 null。 */
        void dispatchServer() {
            try {
                final Object inv = invokerIfListening();
                if (inv == null) {
                    return;
                }
                Object arg = null;
                final int params = handler.type().parameterCount();
                if (params >= 2) {
                    arg = FabricApiEvents.serverFor(handler.type().parameterType(1));
                }
                handler.invoke(inv, arg);
            } catch (Throwable failure) {
                throw rethrow(failure);
            }
        }

        void dispatchTwoNull() {
            try {
                final Object inv = invokerIfListening();
                if (inv != null) {
                    handler.invoke(inv, (Object) null, (Object) null);
                }
            } catch (Throwable failure) {
                throw rethrow(failure);
            }
        }

        void dispatchThreeNull() {
            try {
                final Object inv = invokerIfListening();
                if (inv != null) {
                    handler.invoke(inv, (Object) null, (Object) null, (Object) null);
                }
            } catch (Throwable failure) {
                throw rethrow(failure);
            }
        }

        void dispatchFiveNull() {
            dispatchArguments(null, null, null, null, null);
        }

        /** 五参 void 事件（如 PlayerBlockBreakEvents.AFTER）：传入真实事件实参。 */
        void dispatchArguments(final Object a, final Object b, final Object c, final Object d,
                               final Object e) {
            try {
                final Object inv = invokerIfListening();
                if (inv != null) {
                    handler.invoke(inv, a, b, c, d, e);
                }
            } catch (Throwable failure) {
                throw rethrow(failure);
            }
        }

        /** boolean "allow"：0 监听器 = 允许（true）；否则返回 invoker 的聚合结果。 */
        boolean allowThreeNull() {
            try {
                final Object inv = invokerIfListening();
                if (inv == null) {
                    return true;
                }
                return (boolean) (Boolean) handler.invoke(inv, (Object) null, (Object) null,
                        (Object) null);
            } catch (Throwable failure) {
                throw rethrow(failure);
            }
        }

        boolean allowFiveNull() {
            return allowArguments(null, null, null, null, null);
        }

        /** 五参 boolean "allow" 事件（如 PlayerBlockBreakEvents.BEFORE）：传入真实事件实参。 */
        boolean allowArguments(final Object a, final Object b, final Object c, final Object d,
                               final Object e) {
            try {
                final Object inv = invokerIfListening();
                if (inv == null) {
                    return true;
                }
                return (boolean) (Boolean) handler.invoke(inv, a, b, c, d, e);
            } catch (Throwable failure) {
                throw rethrow(failure);
            }
        }

        boolean allowDamage() {
            try {
                final Object inv = invokerIfListening();
                if (inv == null) {
                    return true;
                }
                return (boolean) (Boolean) handler.invoke(inv, (Object) null, (Object) null,
                        Float.valueOf(0.0F));
            } catch (Throwable failure) {
                throw rethrow(failure);
            }
        }

        void afterDamage() {
            try {
                final Object inv = invokerIfListening();
                if (inv != null) {
                    handler.invoke(inv, (Object) null, (Object) null, Float.valueOf(0.0F),
                            Float.valueOf(0.0F), Boolean.FALSE);
                }
            } catch (Throwable failure) {
                throw rethrow(failure);
            }
        }
    }

    // 派发实参在 Hook 的方法里内联为 (Object) null / 装箱基本类型（无每 tick 分配）。

    // ------------------------------------------------------------------ 工具

    /** handler 接口里唯一的抽象方法（SAM）；不是 SAM 返回 null。 */
    private static Method singleAbstractMethod(final Class<?> handlerType) {
        Method found = null;
        int abstracts = 0;
        for (Method m : handlerType.getDeclaredMethods()) {
            if (m.isSynthetic() || java.lang.reflect.Modifier.isStatic(m.getModifiers())
                    || !java.lang.reflect.Modifier.isAbstract(m.getModifiers())) {
                continue;
            }
            found = m;
            abstracts++;
        }
        if (abstracts == 1) {
            return found;
        }
        // handler 可能把抽象方法声明在父接口：退化为"接口方法里第一个非 Object 的"。
        for (Method m : handlerType.getMethods()) {
            if (m.getDeclaringClass() != Object.class && java.lang.reflect.Modifier.isAbstract(m.getModifiers())) {
                return m;
            }
        }
        return null;
    }

    private static RuntimeException rethrow(final Throwable failure) {
        if (failure instanceof RuntimeException) {
            return (RuntimeException) failure;
        }
        return new IllegalStateException("Fabric API 事件派发失败: " + failure, failure);
    }

    private static String describe(final Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getClass().getName() + (cur.getMessage() == null ? "" : ": " + cur.getMessage());
    }
}
