package org.bukkit.plugin;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.bukkit.Server;
import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.Permission;

/**
 * 真实可用的最小 {@link PluginManager} 实现（契约 bukkit-event-subset-v1 §2）。
 *
 * <p>事件侧语义（Paper 1.21.11 / CraftBukkit 同款）：
 * <ul>
 *   <li>{@link #registerEvents(Listener, Plugin)} 扫描 public {@code @EventHandler} 方法，
 *       按"事件参数类型的注册类"（向上找声明了静态 {@code getHandlerList()} 的类）
 *       取得真实 {@link HandlerList}，构造 {@link RegisteredListener} 并登记；</li>
 *   <li>{@link #call(Event)} 直接遍历 {@code event.getHandlers().getRegisteredListeners()}
 *       的已 bake 有序数组（{@code LOWEST → MONITOR}，同优先级按注册顺序）；</li>
 *   <li>{@code ignoreCancelled} 由 {@link RegisteredListener#callEvent(Event)} 判断；</li>
 *   <li>已禁用插件的监听器跳过；监听器异常被捕获计 {@code exceptions}，不中断派发。</li>
 * </ul>
 *
 * <p>性能：排序只发生在 {@link HandlerList#bake()}（注册期一次）；派发热路径只读
 * volatile 数组，0 监听器时为空数组遍历（目标 ≤100 ns/事件）。
 */
public class SimplePluginManager implements PluginManager {
    /** B1：已见插件句柄（真实数据源：{@link #registerEvents(Listener, Plugin)} 传入的插件）。 */
    private final java.util.List<org.bukkit.plugin.Plugin> plugins =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * 一条已登记监听方法的诊断/注销记录。
     *
     * <p><b>派发真源不是本表</b>：真正的监听器登记在对应事件类的
     * {@link org.bukkit.event.HandlerList}（{@link org.bukkit.plugin.RegisteredListener}）；
     * 本表只保存"方法级"信息，供 {@link #listeners()} 计数、
     * {@link #countFor(Class)} 按事件类型统计、{@link #unregisterPluginListeners(Plugin)}
     * 精确定位要注销的 HandlerList 条目。
     */
    private static final class Registration {
        final Listener listener;
        /** 监听方法（{@code registerEvent} 路径为 {@code null}：插件自带 EventExecutor）。 */
        final Method method;
        final Plugin plugin;
        final Class<?> eventType;
        final HandlerList handlerList;
        final RegisteredListener registered;

        Registration(final Listener listener, final Method method, final Plugin plugin,
                     final Class<?> eventType, final HandlerList handlerList,
                     final RegisteredListener registered) {
            this.listener = listener;
            this.method = method;
            this.plugin = plugin;
            this.eventType = eventType;
            this.handlerList = handlerList;
            this.registered = registered;
        }
    }

    /** 已登记监听方法（与 HandlerList 里的 RegisteredListener 一一对应）。 */
    private final List<Registration> registrations = new ArrayList<>();

    // 计数用原子量：派发路径不再取监视器锁。计数精确性与可见性由原子读写保证，
    // `[bukkit]/[bukkit.json]` 数值语义与 HandlerList 改造前逐位一致。
    private final AtomicInteger dispatched = new AtomicInteger();
    private final AtomicInteger cancelled = new AtomicInteger();
    private final AtomicInteger exceptions = new AtomicInteger();

    public SimplePluginManager() {
        this(null);
    }

    public SimplePluginManager(Server server) {
        this.server = server;
        defaultPerms.put(Boolean.TRUE, new java.util.concurrent.CopyOnWriteArraySet<Permission>());
        defaultPerms.put(Boolean.FALSE, new java.util.concurrent.CopyOnWriteArraySet<Permission>());
        defSubs.put(Boolean.TRUE, new WeakHashMap<Permissible, Boolean>());
        defSubs.put(Boolean.FALSE, new WeakHashMap<Permissible, Boolean>());
        // 内置 vanilla 命令权限表（minecraft.command.* / bukkit.command.*）：
        // 让 Command.testPermission 对已知命令有真实默认值可查。
        com.mcchajian.rt.permission.BuiltinPermissions.registerTo(this);
    }

    private final Server server;

    // ==================================================================
    // 权限注册表（真实数据源：插件 addPermission + 内置命令权限表）
    //
    // 语义对齐 Bukkit SimplePluginManager：
    //  - permissions        : 小写权限名 → Permission
    //  - defaultPerms[op]   : 按"OP 状态下的默认值"分桶（供 PermissibleBase 重算）
    //  - permSubs           : 权限名 → 订阅该权限的 Permissible（Permission.getPermissibles）
    //  - defSubs[op]        : 按默认桶订阅的 Permissible
    // 用 WeakHashMap 持有订阅者，避免插件/玩家卸载后泄漏。
    // ==================================================================
    private final Map<String, Permission> permissions = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Boolean, Set<Permission>> defaultPerms = new LinkedHashMap<>(2);
    // Login and tick threads can subscribe concurrently. Never call back into
    // Permissible while holding this lock (recalculation subscribes again).
    private final Object subscriptionsLock = new Object();
    private final Map<String, Map<Permissible, Boolean>> permSubs = new HashMap<>();
    private final Map<Boolean, Map<Permissible, Boolean>> defSubs = new LinkedHashMap<>(2);

    /** 关联的服务器（可为 null）。 */
    public Server getServer() {
        return server;
    }

    // ==================================================================
    // 事件登记：真实 Bukkit 语义（按"注册类"的静态 getHandlerList() 找到 HandlerList，
    // 构造真实 RegisteredListener 并登记；不再维护第二套派发数组）
    // ==================================================================

    /** 加载器的兼容自动登记。显式调用 registerEvents 可多次登记，由插件决定。 */
    public synchronized void registerEventsIfAbsent(final Listener listener, final Plugin plugin) {
        for (final Registration registration : registrations) {
            if (registration.listener == listener && registration.plugin == plugin) {
                return;
            }
        }
        registerEvents(listener, plugin);
    }

    @Override
    public synchronized void registerEvents(Listener listener, Plugin plugin) {
        // B1：登记插件句柄（getPlugin/getPlugins/isPluginEnabled 的真实数据源）。
        if (plugin != null && !plugins.contains(plugin)) {
            plugins.add(plugin);
        }
        if (listener == null) {
            return;
        }
        boolean added = false;
        try {
            for (Method method : listener.getClass().getMethods()) {
                if (method.isBridge() || method.isSynthetic()) {
                    continue;
                }
                EventHandler handler = method.getAnnotation(EventHandler.class);
                if (handler == null) {
                    continue;
                }
                // 注册期解析一次：只接受"恰好 1 个 Event 子类参数"
                Class<?>[] params = method.getParameterTypes();
                if (params.length != 1 || !Event.class.isAssignableFrom(params[0])) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                } catch (RuntimeException ignored) {
                    // 公开方法一般可访问；失败则保留原状，调用时再计数异常
                }
                final Class<? extends Event> eventType =
                        params[0].asSubclass(Event.class);
                final HandlerList handlerList = handlerListOf(eventType);
                final MethodHandle handle = toHandle(method);
                final EventExecutor executor = new EventExecutor() {
                    @Override
                    public void execute(final Listener who, final Event event)
                            throws EventException {
                        // 真实 Bukkit 的 EventExecutor.create 语义：仅当"本监听方法声明的
                        // 事件类型"可接受该事件实例时才调用。这是共享 HandlerList 的父子事件
                        // （如 PlayerDeathEvent 与 EntityDeathEvent 共用父类列表）不会把
                        // 父类事件错投给子类监听方法的必要条件。
                        if (!eventType.isAssignableFrom(event.getClass())) {
                            return;
                        }
                        try {
                            if (handle != null) {
                                handle.invoke(who, event);
                            } else {
                                method.invoke(who, event);
                            }
                        } catch (InvocationTargetException ite) {
                            throw new EventException(
                                    (ite.getCause() != null) ? ite.getCause() : ite);
                        } catch (Throwable t) {
                            throw new EventException(t);
                        }
                    }
                };
                final RegisteredListener registered = new RegisteredListener(
                        listener, executor, handler.priority(), plugin, handler.ignoreCancelled());
                handlerList.register(registered);
                registrations.add(new Registration(listener, method, plugin, eventType,
                        handlerList, registered));
                added = true;
            }
        } finally {
            // R-1：即使扫描中途抛异常（）也必须发布已登记项——否则这批监听器会静默不派发。
            // HandlerList 的数组由 getRegisteredListeners() 惰性 bake，这里显式 bake 一次，
            // 让"注册后首派发"也走已排好序的数组（注册稀疏、派发密集）。
            if (added) {
                HandlerList.bakeAll();
            }
        }
    }

    /**
     * 按真实 Bukkit 语义解析事件参数类型的"注册类"：从该类型向上找
     * <b>声明了静态 {@code getHandlerList()}</b> 的父类；找到后调用它取得 HandlerList。
     *
     * @param eventType 监听方法参数的事件类型
     * @return 该事件类型对应的 HandlerList
     * @throws IllegalStateException 整条继承链都没有静态 getHandlerList（含生成壳 athrow 桩）
     */
    private static HandlerList handlerListOf(final Class<? extends Event> eventType) {
        rejectKnownUndispatchable(eventType);
        final Class<? extends Event> registrationClass = getRegistrationClass(eventType);
        try {
            final Method getter = registrationClass.getDeclaredMethod("getHandlerList");
            getter.setAccessible(true);
            final Object value = getter.invoke(null);
            if (!(value instanceof HandlerList)) {
                throw new IllegalStateException(
                        "HandlerList.getHandlerList() returned non-HandlerList for event "
                                + eventType.getName() + " (registration class "
                                + registrationClass.getName() + ")");
            }
            return (HandlerList) value;
        } catch (InvocationTargetException ite) {
            final Throwable cause = (ite.getCause() != null) ? ite.getCause() : ite;
            throw new IllegalStateException(
                    "无法注册监听器：事件类 " + eventType.getName()
                            + " 的 HandlerList 不可用（" + describe(cause) + "）；"
                            + "该事件类型目前没有真实事件源/HandlerList，属交付报告"
                            + "「事件否决清单」明确否决项", cause);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(
                    "无法注册监听器：事件类 " + eventType.getName()
                            + " 缺少可调用的静态 getHandlerList()（" + describe(ex) + "）", ex);
        }
    }

    /**
     * <b>明确否决清单</b>（注册即抛带原因的 {@link IllegalStateException}，绝不静默注册成功）。
     *
     * <p>判据：一个 Paper/Bukkit 事件类<b>自己没有声明静态 getHandlerList()</b>，说明它在真实
     * Paper 里靠父类共享 HandlerList；而本运行时的父类 HandlerList 可能"能注册"但
     * <b>永远没有事件源</b>（native/Java 侧行为子系统不存在）→ 若照真实 Bukkit 的
     * "向父类找列表"语义放行，插件会"注册成功、永不回调"，正是要消灭的静默失效。
     * 因此对 Bukkit/Paper 命名空间下的事件类，<b>只有自己声明 HandlerList 的才允许注册</b>；
     * 插件自定义事件（非 Bukkit 命名空间）仍按真实 Bukkit 语义走父类列表。
     *
     * <p>插件的自定义事件类（例如 {@code com.example.MyEvent extends Event} 且自带
     * {@code getHandlerList()}）不受影响。
     */
    private static void rejectKnownUndispatchable(final Class<? extends Event> eventType) {
        final String name = eventType.getName();
        // 已废弃的同步聊天事件：本运行时聊天派发只有 AsyncPlayerChatEvent / AsyncChatEvent
        // （真正的"有监听才同步补发 PlayerChatEvent"接线点在 chat 子系统，不在本任务写域），
        // 因此注册它必然永不回调 → 明确否决，不静默。
        if ("org.bukkit.event.player.PlayerChatEvent".equals(name)) {
            throw new IllegalStateException(
                    "无法注册监听器：事件类 " + name + " 在本运行时被明确否决（该事件没有事件源）。"
                            + "本运行时的真实聊天事件是 AsyncPlayerChatEvent / AsyncChatEvent；"
                            + "缺的接线：CraftBukkit 的「有监听时在主线程补发同步 PlayerChatEvent」"
                            + "（接线点在 chat 子系统，不在本任务写域）。");
        }
        final boolean bukkitNamespace = name.startsWith("org.bukkit.event.")
                || name.startsWith("io.papermc.")
                || name.startsWith("org.spigotmc.")
                || name.startsWith("com.destroystokyo.");
        if (!bukkitNamespace) {
            return; // 插件自定义事件：按真实 Bukkit 语义允许（向父类找列表）
        }
        if (declaresHandlerList(eventType)) {
            return; // 自己声明了 HandlerList：交给 handlerListOf 调静态方法（生成壳会在那里抛）
        }
        throw new IllegalStateException(
                "无法注册监听器：事件类 " + name + " 在本运行时被明确否决（该事件没有事件源）。"
                        + "真实 Paper 该类与父类共享 HandlerList，照真实语义注册成功也不会被回调；"
                        + "为避免静默失效，本运行时注册期直接拒绝。缺的子系统："
                        + rejectionReason(name)
                        + "。可派发事件清单见交付报告「事件否决清单」/「新增派发事件」。");
    }

    /** 该类是否<b>自己声明</b>了静态 {@code getHandlerList()}（不查父类）。 */
    private static boolean declaresHandlerList(final Class<? extends Event> eventType) {
        try {
            eventType.getDeclaredMethod("getHandlerList");
            return true;
        } catch (NoSuchMethodException ex) {
            return false;
        }
    }

    /** 否决原因（诚实写明"缺什么子系统"；未列出的按通用原因）。 */
    private static String rejectionReason(final String eventName) {
        if (eventName.contains("ChunkLoad") || eventName.contains("ChunkUnload")
                || eventName.contains("ChunkPopulate") || eventName.contains("EntitiesLoad")
                || eventName.contains("EntitiesUnload")) {
            return "缺 chunk ticket/按需区块加载子系统（世界只有启动期预载区块，见报告 §3.F）";
        }
        if (eventName.contains("StructureGrow") || eventName.contains("StructureGenerate")
                || eventName.contains("AsyncStructure")) {
            return "缺结构生成/世界生成子系统（无 worldgen）";
        }
        if (eventName.contains("WorldInit") || eventName.contains("WorldLoad")
                && eventName.contains("paper")) {
            return "缺多世界管理系统（本运行时只有单 McWorld 生命周期）";
        }
        if (eventName.contains("InventoryClick") || eventName.contains("InventoryOpen")
                || eventName.contains("InventoryClose") || eventName.contains("InventoryDrag")
                || eventName.contains("PrepareAnvil") || eventName.contains("CraftItem")) {
            return "缺容器点击协议 + InventoryView 实现（native 未处理 serverbound Container Click；"
                    + "InventoryBridge 只承载玩家背包同步）";
        }
        if (eventName.contains("PlayerDeath") || eventName.contains("PlayerRespawn")
                || eventName.contains("PlayerKick") || eventName.contains("PlayerLogin")
                || eventName.contains("PlayerAdvancement")) {
            return "缺玩家生命/伤害/重生的服务端状态机（native 无玩家生命源）";
        }
        if (eventName.contains("EntityDamageByEntity") || eventName.contains("EntityTarget")
                || eventName.contains("ProjectileHit")) {
            return "缺实体战斗/攻击协议来源（native 未处理 serverbound Attack/Interact Entity）";
        }
        if (eventName.contains("PlayerItemHeld") || eventName.contains("PlayerDropItem")
                || eventName.contains("PlayerSwapHand")) {
            return "缺物品栏事件源接线（InventoryBridge 的 held-slot 路径不在本任务写域）";
        }
        return "缺该事件的事件产生源（native/Java 行为子系统未实现，属报告 §3.A 的 450+ 种"
                + "仅注册的生成壳事件）";
    }

    /** 真实 Bukkit {@code getRegistrationClass} 语义（向父类找静态 getHandlerList）。 */
    private static Class<? extends Event> getRegistrationClass(
            final Class<? extends Event> clazz) {
        try {
            clazz.getDeclaredMethod("getHandlerList");
            return clazz;
        } catch (NoSuchMethodException ex) {
            final Class<?> superclass = clazz.getSuperclass();
            if (superclass != null && !superclass.equals(Event.class)
                    && Event.class.isAssignableFrom(superclass)) {
                return getRegistrationClass(superclass.asSubclass(Event.class));
            }
            throw new IllegalStateException(
                    "无法为事件 " + clazz.getName() + " 找到 HandlerList"
                            + "（真实 Bukkit 要求每个事件类（或其父类）有静态 getHandlerList 方法）");
        }
    }

    /** 尽力把方法变成 {@link MethodHandle}；不可访问等情况下返回 null（回退反射调用）。 */
    private static MethodHandle toHandle(final Method method) {
        try {
            return MethodHandles.lookup().unreflect(method);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ==================================================================
    // P1-09：单插件 enable/disable 的真实实现
    //
    // 真实 Bukkit 的 disablePlugin 只调 onDisable、**不注销**已 registerEvents 的监听器，
    // 本运行时要做「disable → enable 真的重新注册」，故在 disable 时按插件身份**精确注销**
    // HandlerList 里的登记项、在 enable 时重新扫描 @EventHandler；这是可观测、可断言的
    // 对称语义，且不改变派发热路径（仍是 HandlerList 已 bake 的数组 + 只读）。
    // ==================================================================

    /**
     * 注销 {@code plugin} 登记的全部监听方法（只动它自己的 handler，不碰其它插件）。
     *
     * @return 被移除的监听方法数
     */
    public synchronized int unregisterPluginListeners(final Plugin plugin) {
        if (plugin == null) {
            return 0;
        }
        int removed = 0;
        for (int i = registrations.size() - 1; i >= 0; i--) {
            final Registration registration = registrations.get(i);
            if (registration.plugin == plugin
                    || (registration.plugin != null && registration.plugin.equals(plugin))) {
                registration.handlerList.unregister(registration.registered);
                registrations.remove(i);
                removed++;
            }
        }
        return removed;
    }

    /** 该插件当前登记的监听方法数（诊断/日志用）。 */
    public synchronized int listenerCountForPlugin(final Plugin plugin) {
        if (plugin == null) {
            return 0;
        }
        int n = 0;
        for (int i = 0; i < registrations.size(); i++) {
            final Registration registration = registrations.get(i);
            if (registration.plugin == plugin
                    || (registration.plugin != null && registration.plugin.equals(plugin))) {
                n++;
            }
        }
        return n;
    }

    /**
     * 清空已登记的插件句柄（{@code Server.reload()} 重载插件前调用；监听器由
     * {@link #unregisterPluginListeners(Plugin)} 负责，本方法不碰事件登记）。
     */
    public synchronized void clearPluginHandles() {
        plugins.clear();
    }

    /** 已登记的监听方法数。 */
    public synchronized int listeners() {
        return registrations.size();
    }

    /**
     * 参数类型是 {@code eventType} 子类的已登记监听方法数（按事件类型统计）。
     *
     * <p>供 {@code McPluginManager#listenersFor} 与 {@code EntityProbe} 的
     * {@code [entity.json] listeners} 字段使用（P6c）；本类不放公开的同名 API，
     * 以免把运行时诊断面混进 Bukkit 契约面。
     *
     * @param eventType 事件类型
     * @return 参数类型是 {@code eventType} 子类的监听方法数
     */
    protected synchronized int countFor(final Class<?> eventType) {
        int n = 0;
        for (int i = 0; i < registrations.size(); i++) {
            if (eventType.isAssignableFrom(registrations.get(i).eventType)) {
                n++;
            }
        }
        return n;
    }

    /**
     * 同步派发一个事件到所有匹配的监听方法（真实 Bukkit {@code callEvent} 语义）。
     *
     * <p>派发源 = {@code event.getHandlers().getRegisteredListeners()} 的<b>已 bake 有序数组</b>
     * （{@code LOWEST → MONITOR}，同优先级按注册顺序）；派发热路径不再排序、不再做类型过滤
     * ——监听器在注册时已按"注册类"进了正确的 HandlerList，子类事件自然继承父类列表。
     * 已取消 → {@code cancelled} 计数；监听器异常 → {@code exceptions} 计数，不中断派发。
     */
    public void call(Event event) {
        if (event == null) {
            return;
        }
        dispatched.incrementAndGet();
        final RegisteredListener[] listeners;
        try {
            listeners = event.getHandlers().getRegisteredListeners();
        } catch (Throwable noHandlers) {
            // 生成壳事件类（无真实 HandlerList）被派发：明确计异常，绝不静默跳过。
            exceptions.incrementAndGet();
            return;
        }
        for (int i = 0; i < listeners.length; i++) {
            final RegisteredListener registration = listeners[i];
            final Plugin owner = registration.getPlugin();
            // 真实 Bukkit：已禁用插件的监听器不派发（disablePlugin 不注销的语义靠此保证）。
            if (owner != null && !owner.isEnabled()) {
                continue;
            }
            try {
                registration.callEvent(event);
            } catch (Throwable t) {
                final int count = exceptions.incrementAndGet();
                // 真实 Bukkit 会打印监听器异常；这里限前 3 次到 stderr（默认 gate 场景
                // exceptions=0 → 零输出，不影响 43 行基线；排障时可见根因）。
                if (count <= 3) {
                    System.err.println("[bukkit] listener exception in event "
                            + event.getClass().getName() + " (" + describe(t) + ")");
                    t.printStackTrace(System.err);
                }
            }
        }
        if (event.isCancelled()) {
            cancelled.incrementAndGet();
        }
    }

    /** 已派发事件数（每次 {@link #call(Event)} 计 1）。 */
    public int dispatched() {
        return dispatched.get();
    }

    /** 派发结束时处于取消状态的事件数。 */
    public int cancelled() {
        return cancelled.get();
    }

    /** 被捕获的监听器异常数。 */
    public int exceptions() {
        return exceptions.get();
    }

    /** 统一异常描述（避免 null message）。 */
    private static String describe(final Throwable t) {
        if (t == null) {
            return "null";
        }
        final String message = t.getMessage();
        return (message != null && !message.isEmpty())
                ? (t.getClass().getSimpleName() + ": " + message)
                : t.getClass().getName();
    }

    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    public  void registerInterface(java.lang.Class<? extends org.bukkit.plugin.PluginLoader> p0) throws java.lang.IllegalArgumentException {
        throw new UnsupportedOperationException(
                "not implemented: SimplePluginManager.registerInterface（缺插件加载器注册实现）");
    }
    public  org.bukkit.plugin.Plugin[] loadPlugins(java.io.File p0) {
        // task-123：真实加载 —— C++ 扫描出 manifest，Java 侧 URLClassLoader 加载
        // （实现见 com.mcchajian.rt.plugin.PluginLoader；classloading 属 JVM 专属动作）。
        return com.mcchajian.rt.plugin.PluginLoader.loadPlugins(this, getServer(), p0);
    }
    public  org.bukkit.plugin.Plugin[] loadPlugins(java.io.File p0, java.util.List<java.io.File> p1) {
        if (p1 == null || p1.isEmpty()) {
            return loadPlugins(p0);
        }
        final java.util.List<org.bukkit.plugin.Plugin> out = new java.util.ArrayList<>();
        for (final java.io.File f : p1) {
            out.add(loadPluginUnchecked(f));
        }
        return out.toArray(new org.bukkit.plugin.Plugin[0]);
    }
    public  org.bukkit.plugin.Plugin[] loadPlugins(java.io.File[] p0) {
        if (p0 == null) {
            return new org.bukkit.plugin.Plugin[0];
        }
        final java.util.List<org.bukkit.plugin.Plugin> out = new java.util.ArrayList<>();
        for (final java.io.File f : p0) {
            out.add(loadPluginUnchecked(f));
        }
        return out.toArray(new org.bukkit.plugin.Plugin[0]);
    }
    /** loadPlugin 的免检包装：生成壳异常类构造器是 stub（无法安全构造），统一转运行时异常。 */
    private org.bukkit.plugin.Plugin loadPluginUnchecked(final java.io.File f) {
        try {
            return loadPlugin(f);
        } catch (org.bukkit.plugin.InvalidPluginException | org.bukkit.plugin.UnknownDependencyException ex) {
            throw new IllegalStateException("插件加载失败: " + f + ": " + ex, ex);
        }
    }
    public  org.bukkit.plugin.Plugin loadPlugin(java.io.File p0) throws org.bukkit.plugin.InvalidPluginException, org.bukkit.plugin.UnknownDependencyException {
        // task-123：元数据来自 C++ manifest（Java 不重复解析 plugin.yml）。
        // 加载失败以明确的运行时异常抛出（生成壳异常类的构造器是 stub，无法安全构造，
        // 见 PluginLoader 顶部说明），绝不静默返回 null。
        return com.mcchajian.rt.plugin.PluginLoader.loadPlugin(this, getServer(), p0);
    }
    public  org.bukkit.plugin.Plugin getPlugin(java.lang.String p0) {
        if (p0 == null) { return null; }
        for (final org.bukkit.plugin.Plugin pl : plugins) {
            if (p0.equals(pl.getName())) { return pl; }
        }
        return null;
    }
    public  org.bukkit.plugin.Plugin[] getPlugins() {
        return plugins.toArray(new org.bukkit.plugin.Plugin[0]);
    }
    public  boolean isPluginEnabled(java.lang.String p0) {
        final org.bukkit.plugin.Plugin pl = getPlugin(p0);
        return pl != null && pl.isEnabled();
    }
    public  boolean isPluginEnabled(org.bukkit.plugin.Plugin p0) {
        return p0 != null && p0.isEnabled();
    }
    public  void enablePlugin(org.bukkit.plugin.Plugin p0) {
        // P1-09：真实单插件 enable。
        // Bukkit 语义：已启用 → no-op（幂等）；否则置 enabled=true → onEnable
        // → 兼容自动登记。状态/生命周期真源在 PluginLoader
        // （插件是它 classload 的；非它加载的实例走通用回退，见 PluginLoader.enable）。
        if (p0 == null) {
            return;
        }
        if (p0.isEnabled()) {
            return;
        }
        if (!plugins.contains(p0)) {
            plugins.add(p0);
        }
        com.mcchajian.rt.plugin.PluginLoader.enable(this, p0);
    }
    public  void disablePlugins() {
        // task-123：逆序 onDisable（真实加载器记录加载顺序；未加载任何插件时零输出）。
        com.mcchajian.rt.plugin.PluginLoader.disableAll();
    }
    public  void disablePlugin(org.bukkit.plugin.Plugin p0) {
        // P1-09：真实单插件 disable（与 enablePlugin 对称）。
        // Bukkit 语义：已禁用 → no-op；否则取消调度任务 → 注销监听器 → onDisable。
        if (p0 == null) {
            return;
        }
        if (!p0.isEnabled()) {
            return;
        }
        com.mcchajian.rt.plugin.PluginLoader.disable(this, p0);
    }
    public  void clearPlugins() {
        com.mcchajian.rt.plugin.PluginLoader.disableAll();
        plugins.clear();
    }
    public  void callEvent(org.bukkit.event.Event p0) {
        call(p0);
    }
    /**
     * 按事件类型 + 插件自带 {@link EventExecutor} 登记（真实 Bukkit 语义；
     * 等价于 {@code registerEvent(event, listener, priority, executor, plugin, false)}）。
     */
    public synchronized void registerEvent(
            final java.lang.Class<? extends Event> event,
            final Listener listener, final EventPriority priority,
            final EventExecutor executor, final Plugin plugin) {
        registerEvent(event, listener, priority, executor, plugin, false);
    }

    /**
     * 按事件类型 + 插件自带 executor 登记（真实 Bukkit 第 6 参数为 ignoreCancelled）。
     *
     * <p>真实语义：按 {@code event} 的"注册类"找到 {@link HandlerList}，构造
     * {@link RegisteredListener} 登记；插件给的 executor 原样使用（异常由
     * {@link #call(Event)} 统一捕获计数）。
     *
     * @throws IllegalStateException 事件类没有可用的静态 getHandlerList（生成壳事件）
     */
    public synchronized void registerEvent(
            final java.lang.Class<? extends Event> event,
            final Listener listener, final EventPriority priority,
            final EventExecutor executor, final Plugin plugin, final boolean ignoreCancelled) {
        if (event == null || listener == null || priority == null || executor == null) {
            throw new IllegalArgumentException(
                    "registerEvent: event/listener/priority/executor 均不能为 null");
        }
        if (plugin != null && !plugins.contains(plugin)) {
            plugins.add(plugin);
        }
        final HandlerList handlerList = handlerListOf(event);
        final RegisteredListener registered =
                new RegisteredListener(listener, executor, priority, plugin, ignoreCancelled);
        handlerList.register(registered);
        registrations.add(new Registration(listener, null, plugin, event, handlerList,
                registered));
        handlerList.bake();
    }
    @Override
    public Permission getPermission(final java.lang.String name) {
        if (name == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        final Permission direct = permissions.get(name);
        if (direct != null) return direct;
        final String canonical = name.toLowerCase(Locale.ROOT);
        return canonical == name ? null : permissions.get(canonical);
    }

    @Override
    public void addPermission(final Permission perm) {
        addPermission(perm, true);
    }

    /**
     * 注册权限（{@code dirty=false} 时暂不触发订阅者重算）。
     *
     * <p>注：当前 {@link PluginManager} 接口由 codegen 生成，尚未声明该重载，
     * 因此这里不加 {@code @Override}（方法仍为 public，与 Bukkit 二进制签名一致）。
     */
    public void addPermission(final Permission perm, final boolean dirty) {
        if (perm == null) {
            throw new IllegalArgumentException("Permission cannot be null");
        }
        final String name = perm.getName().toLowerCase(Locale.ROOT);
        if (permissions.putIfAbsent(name, perm) != null) {
            throw new IllegalArgumentException("The permission " + name + " is already defined!");
        }
        // 默认桶按"该 OP 状态下默认值是否为 true"登记：
        //   bucket[true]  = getValue(true)==true 的权限
        //   bucket[false] = getValue(false)==true 的权限
        // （NOT_OP 只进 bucket[false]，FALSE 两个都不进，TRUE/OP 见各自取值）
        if (perm.getDefault().getValue(true)) {
            defaultPerms.get(Boolean.TRUE).add(perm);
        }
        if (perm.getDefault().getValue(false)) {
            defaultPerms.get(Boolean.FALSE).add(perm);
        }
        if (dirty) {
            dirtyPermissibles();
        } else {
            com.mcchajian.rt.command.CommandRegistry.permissionDefaultsChanged();
        }
    }

    @Override
    public Set<Permission> getDefaultPermissions(final boolean op) {
        return Collections.unmodifiableSet(defaultPerms.get(Boolean.valueOf(op)));
    }

    @Override
    public void removePermission(final Permission perm) {
        if (perm == null) {
            throw new IllegalArgumentException("Permission cannot be null");
        }
        removePermission(perm.getName());
    }

    @Override
    public void removePermission(final java.lang.String name) {
        if (name == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        Permission removed = permissions.remove(name.toLowerCase(Locale.ROOT));
        if (removed != null) {
            defaultPerms.get(Boolean.TRUE).remove(removed);
            defaultPerms.get(Boolean.FALSE).remove(removed);
            dirtyPermissibles();
        }
    }

    @Override
    public void recalculatePermissionDefaults(final Permission perm) {
        if (perm == null) {
            return;
        }
        final String name = perm.getName().toLowerCase(Locale.ROOT);
        if (permissions.get(name) != perm) {
            return;
        }
        defaultPerms.get(Boolean.TRUE).remove(perm);
        defaultPerms.get(Boolean.FALSE).remove(perm);
        if (perm.getDefault().getValue(true)) {
            defaultPerms.get(Boolean.TRUE).add(perm);
        }
        if (perm.getDefault().getValue(false)) {
            defaultPerms.get(Boolean.FALSE).add(perm);
        }
        dirtyPermissibles();
    }

    /**
     * 通知所有订阅了默认权限的 {@link Permissible} 重算。
     *
     * <p>注：当前 {@link PluginManager} 接口未声明该方法，故不加 {@code @Override}。
     */
    public void dirtyPermissibles() {
        com.mcchajian.rt.command.CommandRegistry.permissionDefaultsChanged();
        // 快照：重算过程中订阅表可能被再次写入（WeakHashMap），不能边迭代边改。
        // 两个 OP 桶的订阅者都要重算（NOT_OP/TRUE 等非 OP 用户同样受影响）。
        final java.util.List<Permissible> targets = new ArrayList<>();
        targets.addAll(getDefaultPermSubscriptions(true));
        targets.addAll(getDefaultPermSubscriptions(false));
        for (final Permissible perm : targets) {
            perm.recalculatePermissions();
        }
    }

    @Override
    public void subscribeToPermission(final java.lang.String permission, final Permissible permissible) {
        if (permission == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        if (permissible == null) {
            throw new IllegalArgumentException("Permissible cannot be null");
        }
        final String name = permission.toLowerCase(Locale.ROOT);
        synchronized (subscriptionsLock) {
            Map<Permissible, Boolean> map = permSubs.get(name);
            if (map == null) {
                map = new WeakHashMap<>();
                permSubs.put(name, map);
            }
            map.put(permissible, Boolean.TRUE);
        }
    }

    @Override
    public void unsubscribeFromPermission(final java.lang.String permission, final Permissible permissible) {
        if (permission == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        final String name = permission.toLowerCase(Locale.ROOT);
        synchronized (subscriptionsLock) {
            final Map<Permissible, Boolean> map = permSubs.get(name);
            if (map == null) {
                return;
            }
            map.remove(permissible);
            if (map.isEmpty()) {
                permSubs.remove(name);
            }
        }
    }

    @Override
    public Set<Permissible> getPermissionSubscriptions(final java.lang.String permission) {
        if (permission == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        synchronized (subscriptionsLock) {
            final Map<Permissible, Boolean> map = permSubs.get(permission.toLowerCase(Locale.ROOT));
            // 返回快照（而非活 keySet）：订阅者重算时会 unsubscribe/subscribe 同一 WeakHashMap，
            // 边迭代边改会 ConcurrentModificationException（Bukkit 原实现的隐患）。
            return (map == null) ? Collections.<Permissible>emptySet()
                    : new HashSet<>(map.keySet());
        }
    }

    @Override
    public void subscribeToDefaultPerms(final boolean op, final Permissible permissible) {
        if (permissible == null) {
            throw new IllegalArgumentException("Permissible cannot be null");
        }
        synchronized (subscriptionsLock) {
            Map<Permissible, Boolean> map = defSubs.get(Boolean.valueOf(op));
            if (map == null) {
                map = new WeakHashMap<>();
                defSubs.put(Boolean.valueOf(op), map);
            }
            map.put(permissible, Boolean.TRUE);
        }
    }

    @Override
    public void unsubscribeFromDefaultPerms(final boolean op, final Permissible permissible) {
        synchronized (subscriptionsLock) {
            final Map<Permissible, Boolean> map = defSubs.get(Boolean.valueOf(op));
            if (map == null) {
                return;
            }
            map.remove(permissible);
        }
    }

    @Override
    public Set<Permissible> getDefaultPermSubscriptions(final boolean op) {
        synchronized (subscriptionsLock) {
            final Map<Permissible, Boolean> map = defSubs.get(Boolean.valueOf(op));
            return (map == null) ? Collections.<Permissible>emptySet()
                    : new HashSet<>(map.keySet());
        }
    }

    @Override
    public Set<Permission> getPermissions() {
        return Collections.unmodifiableSet(new HashSet<>(permissions.values()));
    }
    public  boolean isTransitiveDepend(org.bukkit.plugin.PluginDescriptionFile p0, org.bukkit.plugin.PluginDescriptionFile p1) {
        // task-123：依赖图传递闭包（数据源 = C++ manifest 的 depend 字段）。
        return com.mcchajian.rt.plugin.PluginLoader.isTransitiveDepend(p0, p1);
    }
    public  boolean useTimings() {
        throw new UnsupportedOperationException(
                "not implemented: SimplePluginManager.useTimings（缺 timings 系统实现）");
    }
    public  void useTimings(boolean p0) {
        throw new UnsupportedOperationException(
                "not implemented: SimplePluginManager.useTimings（缺 timings 系统实现）");
    }
    public  void clearPermissions() {
        permissions.clear();
        defaultPerms.get(Boolean.TRUE).clear();
        defaultPerms.get(Boolean.FALSE).clear();
        dirtyPermissibles();
    }
    public  boolean isTransitiveDependency(io.papermc.paper.plugin.configuration.PluginMeta p0, io.papermc.paper.plugin.configuration.PluginMeta p1) {
        if (p0 == null || p1 == null) {
            return false;
        }
        return com.mcchajian.rt.plugin.PluginLoader.isTransitiveDepend(p0.getName(), p1.getName());
    }
    public  void overridePermissionManager(org.bukkit.plugin.Plugin p0, io.papermc.paper.plugin.PermissionManager p1) {
        throw new UnsupportedOperationException(
                "not implemented: SimplePluginManager.overridePermissionManager"
                        + "（缺 per-plugin PermissionManager：Paper 的插件级权限视图未实现，"
                        + "不等于缺权限系统——全局注册表/订阅表已真实可用）");
    }
    public  void addPermissions(java.util.List<org.bukkit.permissions.Permission> p0) {
        if (p0 == null) {
            return;
        }
        for (final Permission permission : p0) {
            if (permission != null && getPermission(permission.getName()) == null) {
                addPermission(permission);
            }
        }
    }

}