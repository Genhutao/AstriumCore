package org.bukkit.event.world;

import org.bukkit.World;
import org.bukkit.event.HandlerList;

/**
 * 世界装载完成事件（真实 Paper API {@code WorldLoadEvent}，签名逐字来自 {@code javap}）。
 *
 * <p>事件源（真实生命周期）：{@code Bootstrap.start} 在世界数据真正就绪
 * （{@code WorldView.init} / {@code StoreView.init} 成功，含真实存档挂载）之后派发一次；
 * 无世界数据（{@code WorldView} 初始化失败）时不派发（不伪造"已装载"）。
 * 只在存在监听器时派发（无监听器派发不可观测，且保持默认 43 行/计数基线不变）。
 */
public class WorldLoadEvent extends WorldEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    public WorldLoadEvent(final World world) {
        super(world);
    }

    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
