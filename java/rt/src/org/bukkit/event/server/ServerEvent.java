package org.bukkit.event.server;

import org.bukkit.event.Event;

/**
 * 服务端生命周期事件基类（真实 Paper API {@code ServerEvent}，签名逐字来自
 * {@code javap}：无参 + async 两个构造器，无字段）。
 */
public abstract class ServerEvent extends Event {

    public ServerEvent() {
        super();
    }

    public ServerEvent(final boolean async) {
        super(async);
    }
}
