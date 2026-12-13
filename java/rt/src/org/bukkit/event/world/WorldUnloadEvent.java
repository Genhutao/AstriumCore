package org.bukkit.event.world;

import org.bukkit.World;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/**
 * 世界卸载事件（真实 Paper API {@code WorldUnloadEvent}，签名逐字来自 {@code javap}）；
 * 实现 {@link Cancellable}。
 *
 * <p>事件源（真实生命周期）：{@code Bootstrap.shutdown} 在进程销毁前派发一次；
 * 只在存在监听器时派发。取消语义暴露给插件；本运行时 v1 在 shutdown 时无多世界，
 * 取消不改变进程退出（明确记录在交付报告）。
 */
public class WorldUnloadEvent extends WorldEvent implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private boolean cancelled;

    public WorldUnloadEvent(final World world) {
        super(world);
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(final boolean cancel) {
        this.cancelled = cancel;
    }

    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
