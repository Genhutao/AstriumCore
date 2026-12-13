package org.bukkit.event;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;

/**
 * 事件监听器注册表（<b>真实实现</b>，语义逐条对齐 Paper 1.21.11 的
 * {@code org.bukkit.event.HandlerList}）。
 *
 * <p>签名来源（铁律：不猜）：{@code javap -p -cp
 * reference/api/paper-api-1.21.11-R0.1-20260511.115010-91.jar
 * org.bukkit.event.HandlerList}；行为来源：同一 jar 的 {@code javap -p -c}（构造器 /
 * bake / register / unregister / getRegisteredListeners 的字节码骨架）+ Bukkit 的
 * {@code SimplePluginManager.registerEvents} 语义（按"注册类"找到静态
 * {@code getHandlerList()}，再 {@link #register(RegisteredListener)}）。
 *
 * <h2>语义要点</h2>
 * <ul>
 *   <li><b>优先级分槽</b>：每个 {@link EventPriority} 一个 {@link ArrayList}；
 *       {@link #bake()} 按 {@link EnumMap} 的自然序（= {@code LOWEST → MONITOR}）
 *       把各槽顺序拼接成一个 {@link RegisteredListener} 数组；同槽内按注册顺序。
 *       因此派发顺序<b>不需要每次排序</b>——排序只发生在 bake（注册稀疏、一次）。</li>
 *   <li><b>惰性 bake</b>：{@code register/unregister} 把 {@code handlers} 置 null（缓存失效），
 *       {@link #getRegisteredListeners()} 在 null 时 bake 一次，之后派发热路径只读
 *       {@code volatile} 数组（0 监听器时数组为空，派发 &lt; 100 ns）。</li>
 *   <li><b>ignoreCancelled</b> 不在本类判断：它由
 *       {@link RegisteredListener#callEvent(Event)} 按真实 Bukkit 语义处理。</li>
 *   <li>{@link #register(RegisteredListener)} 对"同一监听器重复注册到同一优先级"抛
 *       {@link IllegalStateException}（真实 Bukkit 行为）。</li>
 *   <li>{@link #unregister(Plugin)} / {@link #unregister(Listener)} 用
 *       {@code equals} 匹配（真实 Bukkit 行为）。</li>
 *   <li>{@code allLists} 收录<b>所有</b>创建的实例（真实 Paper 构造器行为；
 *       Paper 还用 StackWalker 把事件类的 FQN 记进 {@code EVENT_TYPES} 诊断集合，
 *       本实现同样复刻，见 {@link #resolveOwner()}）。</li>
 * </ul>
 *
 * <p><b>线程模型</b>：注册/注销在插件加载期（主线程）发生，与派发互斥由
 * {@code register/unregister/bake} 的 {@code synchronized} 保证；派发路径只读
 * volatile 数组快照，无锁、零分配。
 */
public class HandlerList {

    /** 已 bake 的有序数组（{@code null} = 需要重新 bake）。 */
    private volatile RegisteredListener[] handlers;

    /** 按优先级分槽；总在构造器里填满 6 个槽（派发时无需判空）。 */
    private final EnumMap<EventPriority, ArrayList<RegisteredListener>> handlerslots;

    /** 全部 HandlerList 实例（{@link #bakeAll()} / {@link #unregisterAll()} 的遍历源）。 */
    private static final ArrayList<HandlerList> allLists = new ArrayList<>();

    /** 事件类 FQN 诊断集合（Paper 同款；仅诊断，不影响派发语义）。 */
    private static final Set<String> EVENT_TYPES = ConcurrentHashMap.newKeySet();

    public HandlerList() {
        this.handlers = null;
        this.handlerslots = new EnumMap<>(EventPriority.class);
        for (final EventPriority priority : EventPriority.values()) {
            this.handlerslots.put(priority, new ArrayList<RegisteredListener>(2));
        }
        // Paper 语义：每个事件类的静态 HANDLER_LIST 都在 <clinit> 里构造，
        // 全部实例登记进 allLists（bakeAll / unregisterAll 的依据）。
        synchronized (allLists) {
            allLists.add(this);
        }
        resolveOwner();
    }

    /**
     * 复刻 Paper 的 StackWalker 诊断：把"构造本 list 的事件类"FQN 记入
     * {@link #EVENT_TYPES}。异常/无事件类调用方时静默跳过（不影响语义）。
     */
    private static void resolveOwner() {
        try {
            final StackWalker walker = StackWalker.getInstance(
                    EnumSet.of(StackWalker.Option.RETAIN_CLASS_REFERENCE), 4);
            final Optional<Class<?>> owner = walker.walk(frames -> frames
                    .map(StackWalker.StackFrame::getDeclaringClass)
                    .filter(Event.class::isAssignableFrom)
                    .findFirst());
            owner.ifPresent(clazz -> EVENT_TYPES.add(clazz.getName()));
        } catch (Throwable ignored) {
            // StackWalker 在极端受限的安全管理器/JVM 下可能不可用：仅诊断信息缺失。
        }
    }

    /** bake 所有已登记的 HandlerList（插件加载完成后由插件管理器显式调用）。 */
    public static void bakeAll() {
        synchronized (allLists) {
            for (final HandlerList handlerList : allLists) {
                handlerList.bake();
            }
        }
    }

    /** 清空所有 HandlerList 的登记（真实 Bukkit：清槽 + 失效数组缓存）。 */
    public static void unregisterAll() {
        synchronized (allLists) {
            for (final HandlerList handlerList : allLists) {
                synchronized (handlerList) {
                    for (final List<RegisteredListener> listeners : handlerList.handlerslots.values()) {
                        listeners.clear();
                    }
                    handlerList.handlers = null;
                }
            }
        }
    }

    /** 注销某插件的全部监听器（所有 HandlerList）。 */
    public static void unregisterAll(final Plugin plugin) {
        synchronized (allLists) {
            for (final HandlerList handlerList : allLists) {
                handlerList.unregister(plugin);
            }
        }
    }

    /** 注销某监听器实体的全部登记（所有 HandlerList）。 */
    public static void unregisterAll(final Listener listener) {
        synchronized (allLists) {
            for (final HandlerList handlerList : allLists) {
                handlerList.unregister(listener);
            }
        }
    }

    /** 登记一个已构造的 {@link RegisteredListener}（同一优先级重复登记抛 ISE）。 */
    public synchronized void register(final RegisteredListener listener) {
        final ArrayList<RegisteredListener> slot = handlerslots.get(listener.getPriority());
        if (slot.contains(listener)) {
            throw new IllegalStateException("This listener is already registered to priority "
                    + listener.getPriority().toString());
        }
        handlers = null;
        slot.add(listener);
    }

    /** 批量登记（逐条 {@link #register(RegisteredListener)}）。 */
    public void registerAll(final Collection<RegisteredListener> listeners) {
        for (final RegisteredListener listener : listeners) {
            register(listener);
        }
    }

    /** 注销指定登记项；未登记时 no-op（真实 Bukkit：只有真的移除才失效数组缓存）。 */
    public synchronized void unregister(final RegisteredListener listener) {
        final ArrayList<RegisteredListener> slot = handlerslots.get(listener.getPriority());
        if (slot.remove(listener)) {
            handlers = null;
        }
    }

    /** 注销某插件登记的监听器（{@link Plugin#equals(Object)} 匹配，真实 Bukkit 行为）。 */
    public synchronized void unregister(final Plugin plugin) {
        boolean changed = false;
        for (final List<RegisteredListener> slot : handlerslots.values()) {
            for (final java.util.Iterator<RegisteredListener> it = slot.iterator(); it.hasNext();) {
                final RegisteredListener listener = it.next();
                if (listener.getPlugin().equals(plugin)) {
                    it.remove();
                    changed = true;
                }
            }
        }
        if (changed) {
            handlers = null;
        }
    }

    /** 注销某监听器实体登记的监听器（{@link Listener#equals(Object)} 匹配）。 */
    public synchronized void unregister(final Listener listener) {
        boolean changed = false;
        for (final List<RegisteredListener> slot : handlerslots.values()) {
            for (final java.util.Iterator<RegisteredListener> it = slot.iterator(); it.hasNext();) {
                final RegisteredListener registered = it.next();
                if (registered.getListener().equals(listener)) {
                    it.remove();
                    changed = true;
                }
            }
        }
        if (changed) {
            handlers = null;
        }
    }

    /**
     * 把分槽登记摊平为有序数组（{@code LOWEST → MONITOR}，槽内按注册顺序）。
     *
     * <p>已 bake 则 no-op（幂等）；重复 register/unregister 会让数组失效并触发下一次 bake。
     */
    public synchronized void bake() {
        if (handlers != null) {
            return;
        }
        final List<RegisteredListener> entries = new ArrayList<>(8);
        for (final Map.Entry<EventPriority, ArrayList<RegisteredListener>> entry
                : handlerslots.entrySet()) {
            entries.addAll(entry.getValue());
        }
        handlers = entries.toArray(new RegisteredListener[entries.size()]);
    }

    /**
     * 派发用的有序数组快照（未 bake 时先 bake）。
     *
     * <p>热路径：一次 volatile 读 + 返回（0 监听器时为空数组，不分配、不排序）。
     */
    public RegisteredListener[] getRegisteredListeners() {
        RegisteredListener[] current;
        while ((current = handlers) == null) {
            bake();
        }
        return current;
    }

    /** 某插件登记的全部监听器（所有 HandlerList 汇总；真实 Bukkit 同签名同语义）。 */
    public static ArrayList<RegisteredListener> getRegisteredListeners(final Plugin plugin) {
        final ArrayList<RegisteredListener> result = new ArrayList<>();
        synchronized (allLists) {
            for (final HandlerList handlerList : allLists) {
                synchronized (handlerList) {
                    for (final List<RegisteredListener> slot : handlerList.handlerslots.values()) {
                        for (final RegisteredListener listener : slot) {
                            if (listener.getPlugin().equals(plugin)) {
                                result.add(listener);
                            }
                        }
                    }
                }
            }
        }
        return result;
    }

    /** 全部 HandlerList 实例副本（真实 Bukkit 同签名同语义）。 */
    public static ArrayList<HandlerList> getHandlerLists() {
        synchronized (allLists) {
            return new ArrayList<>(allLists);
        }
    }
}
