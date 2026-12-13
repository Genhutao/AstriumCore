package org.bukkit.event;

/** 可被监听器取消的事件（与真实 Bukkit API 同名同签名）。 */
public interface Cancellable {

    boolean isCancelled();

    void setCancelled(boolean cancel);
}
