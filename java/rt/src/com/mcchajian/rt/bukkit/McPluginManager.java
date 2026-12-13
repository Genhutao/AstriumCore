package com.mcchajian.rt.bukkit;

import org.bukkit.Server;
import org.bukkit.event.Event;
import org.bukkit.plugin.SimplePluginManager;

/**
 * P6a：按<b>事件类型</b>派发的 {@link org.bukkit.plugin.PluginManager} 实现。
 *
 * <p>历史：P5b 的 {@code SimplePluginManager} 会把事件派发给<b>所有</b>已登记方法，
 * 不校验方法参数的 Event 子类是否与事件类型兼容；P6a 引入第二个、参数类型不同的
 * 监听器后，错配的 {@code Method.invoke} 会抛 {@code IllegalArgumentException}
 * 被计为监听器异常（应为 0）。当时为了不改动 {@code org/bukkit/**}，本类覆盖了
 * {@code registerEvents / call / listeners / dispatched / cancelled / exceptions}。
 *
 * <p>P9b-3（task-68）起，基类本身已经做到「注册期按 {@code (priority, order)}
 * 二分插入有序化 + 注册期缓存实参类型 {@code eventType} + 可选的 {@code MethodHandle}
 * + 注册期发布 {@code volatile} 有序数组快照（派发路径零分配、零排序、零
 * {@code getParameterTypes()}）+ 原子计数」。因此本类<b>不再覆盖任何派发/注册/计数方法</b>，
 * 只保留 P6c 的按事件类型统计 {@link #listenersFor(Class)}（{@code EntityProbe} 打印
 * {@code [entity.json] listeners} 用），避免与基类维护两份等价实现而漂移。
 */
public final class McPluginManager extends SimplePluginManager {

    public McPluginManager() {
        super();
    }

    public McPluginManager(Server server) {
        super(server);
    }

    /**
     * P6c：<b>按事件类型</b>统计能接收该事件的已登记监听方法数。
     *
     * <p>供 {@code EntityProbe} 打印 {@code [entity.json]} 的 {@code listeners} 字段用：
     * 该字段要的是"本流程涉及的监听器数"，而不是全插件的 {@link #listeners()}，
     * 且必须是<b>实测</b>值（不硬编码 2）。
     *
     * @param eventType 事件类型
     * @return 参数类型是 {@code eventType} 子类的监听方法数
     */
    public synchronized int listenersFor(final Class<? extends Event> eventType) {
        return countFor(eventType);
    }
}