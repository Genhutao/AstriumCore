package org.bukkit.event.server;

import org.bukkit.event.HandlerList;

/**
 * 服务端装载完成事件（真实 Paper API {@code ServerLoadEvent}，签名逐字来自
 * {@code javap}；构造器 {@code (LoadType)}，枚举 {@code STARTUP / RELOAD}）。
 *
 * <p>事件源（真实生命周期）：{@code Bootstrap.start} 在能力注册表（插件/模组）
 * 全部激活、插件 onEnable 完成之后派发一次 {@code STARTUP}；{@code Server.reload()}
 * 路径（若发生）派发 {@code RELOAD}。只在存在监听器时派发。
 */
public class ServerLoadEvent extends ServerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    /** 装载类型（真实 Paper API 同名枚举）。 */
    public enum LoadType {
        STARTUP,
        RELOAD
    }

    private final LoadType type;

    public ServerLoadEvent(final LoadType type) {
        this.type = (type != null) ? type : LoadType.STARTUP;
    }

    /** 本次装载类型。 */
    public LoadType getType() {
        return type;
    }

    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
