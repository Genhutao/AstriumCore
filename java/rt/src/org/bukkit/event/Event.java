package org.bukkit.event;

/**
 * 最小 Bukkit 事件基类（契约：{@code docs/contracts/bukkit-event-subset-v1.md}）。
 *
 * <p>v1 只提供取消标志：监听器可 {@link #setCancelled(boolean)}，宿主据此决定是否回写世界。
 * 真实 Bukkit 中取消能力由 {@link Cancellable} 声明，这里把实现下沉到基类，便于
 * {@code BlockBreakEvent implements Cancellable} 直接复用。
 */
public abstract class Event {

    private final boolean async;
    private volatile boolean cancelled;

    protected Event() {
        this(false);
    }

    protected Event(boolean async) {
        this.async = async;
    }

    /** 是否异步事件（v1 仅保存标志，不改变派发线程语义）。 */
    public boolean isAsynchronous() {
        return async;
    }

    /** 事件名（诊断用）。 */
    public String getEventName() {
        return getClass().getSimpleName();
    }

    /** 当前是否被监听器取消。 */
    public boolean isCancelled() {
        return cancelled;
    }

    /** 设置取消状态；对实现了 {@link Cancellable} 的事件真实生效。 */
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }







    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    /**
     * 交互事件的"用/不用"返回值（真实 Paper API 的 {@code Event.Result}，
     * {@code javap 'org.bukkit.event.Event$Result'}：{@code DENY/DEFAULT/ALLOW}）。
     *
     * <p>paper-api 里它是 {@code Event} 的嵌套枚举；本运行时此前缺该类
     * （报告 §3「6 个真实缺失类」之一），{@code PlayerInteractEvent} 需要它，
     * 因此在手写 {@code Event} 里内联同名同常量的枚举（二进制名
     * {@code org.bukkit.event.Event$Result} 完全一致）。
     */
    public enum Result {
        DENY,
        DEFAULT,
        ALLOW
    }

    public  boolean callEvent() {
        final org.bukkit.plugin.SimplePluginManager pm =
                com.mcchajian.rt.bukkit.BukkitBridge.pluginManager();
        if (pm == null) {
            throw new IllegalStateException("no plugin manager installed");
        }
        pm.call(this);
        return !isCancelled();
    }
    /**
     * 本事件类型的 {@link org.bukkit.event.HandlerList}。
     *
     * <p>真实 Bukkit 的 {@code Event#getHandlers()} 是抽象方法，由每个具体事件类返回其
     * 静态 {@code HANDLER_LIST}。本运行时只对手写实现的事件类（join/quit/move/
     * interact/break/place/damage/death/chat/command/world/server 生命周期…）提供真实
     * HandlerList；生成壳事件类仍是 athrow 桩，调用此处会得到**带原因的明确否决**
     * （而不是静默不派发），否决清单见交付报告。
     */
    public org.bukkit.event.HandlerList getHandlers() {
        throw new UnsupportedOperationException(
                "not implemented: Event.getHandlers for " + getClass().getName()
                        + "（该类仍是生成壳事件：没有真实 HandlerList。可派发事件清单见"
                        + "交付报告「事件否决清单」；本事件类当前无事件产生源）");
    }

}
