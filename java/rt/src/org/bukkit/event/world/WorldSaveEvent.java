package org.bukkit.event.world;

import org.bukkit.World;
import org.bukkit.event.HandlerList;

/**
 * 世界保存事件（真实 Paper API {@code WorldSaveEvent}，签名逐字来自 {@code javap}）。
 *
 * <p>事件源（真实生命周期）：{@code Bootstrap.shutdown} 在世界收尾写回之前派发一次
 * （宿主销毁前最后一个 tick 之后）；只在存在监听器时派发。
 */
public class WorldSaveEvent extends WorldEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    public WorldSaveEvent(final World world) {
        super(world);
    }

    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
