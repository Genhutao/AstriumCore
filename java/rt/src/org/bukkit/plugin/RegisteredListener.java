package org.bukkit.plugin;

import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * 一条真实登记的事件监听器（签名逐字取自 Paper 1.21.11：
 * {@code javap -p -cp reference/api/paper-api-*.jar org.bukkit.plugin.RegisteredListener}）。
 *
 * <p>语义（对齐 CraftBukkit 的 {@code RegisteredListener}）：
 * <ul>
 *   <li>由插件管理器在 {@code registerEvents}/{@code registerEvent} 时构造，
 *       携带 listener + executor + priority + plugin + ignoreCancelled；</li>
 *   <li>{@link #callEvent(Event)}：事件是 {@link Cancellable} 且已取消且
 *       {@code ignoreCancelled=true} → <b>跳过</b>（不调用 executor）；否则
 *       {@code executor.execute(listener, event)}；</li>
 *   <li>异常由 executor 包装/由调用方（插件管理器）统一捕获计数，本类不吞异常；</li>
 *   <li>不覆盖 {@code equals}/{@code hashCode}（真实 Bukkit 为身份语义，HandlerList
 *       的重复登记检测依赖它）。</li>
 * </ul>
 */
public class RegisteredListener {

    private final Listener listener;
    private final EventPriority priority;
    private final Plugin plugin;
    private final EventExecutor executor;
    private final boolean ignoreCancelled;

    /**
     * @param listener        监听器实体（注册者）
     * @param executor        实际调用监听方法的执行器
     * @param priority        派发优先级
     * @param plugin          监听器所属插件（{@code null} = 无归属，仍可派发）
     * @param ignoreCancelled 事件已取消时是否跳过本监听器
     */
    public RegisteredListener(final Listener listener, final EventExecutor executor,
                              final EventPriority priority, final Plugin plugin,
                              final boolean ignoreCancelled) {
        this.listener = listener;
        this.executor = executor;
        this.priority = priority;
        this.plugin = plugin;
        this.ignoreCancelled = ignoreCancelled;
    }

    /** 监听器实体。 */
    public Listener getListener() {
        return listener;
    }

    /** 监听器所属插件。 */
    public Plugin getPlugin() {
        return plugin;
    }

    /** 派发优先级。 */
    public EventPriority getPriority() {
        return priority;
    }

    /**
     * 调用该监听器（真实 Bukkit 语义：已取消 + ignoreCancelled → 跳过）。
     *
     * @throws EventException executor 抛出的事件异常（原样传播）
     */
    public void callEvent(final Event event) throws EventException {
        if (event instanceof Cancellable && event.isCancelled() && ignoreCancelled) {
            return;
        }
        executor.execute(listener, event);
    }

    /** 是否忽略已取消事件。 */
    public boolean isIgnoringCancelled() {
        return ignoreCancelled;
    }

    /** 实际执行器。 */
    public EventExecutor getExecutor() {
        return executor;
    }

    @Override
    public String toString() {
        return "RegisteredListener[" + "listener=" + listener
                + ", priority=" + priority
                + ", plugin=" + ((plugin != null) ? plugin.getName() : "null")
                + ", ignoreCancelled=" + ignoreCancelled + "]";
    }
}
