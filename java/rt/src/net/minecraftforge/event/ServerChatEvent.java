package net.minecraftforge.event;

import net.minecraftforge.eventbus.api.Event;

/**
 * 服务端聊天事件（真实 Forge 类名 {@code net.minecraftforge.event.ServerChatEvent}）。
 *
 * <p>真实语义：<b>不可取消</b>（取消聊天在 Forge 侧需另接 {@code ServerChatEvent} 的旧版
 * 语义或 Capability；本实现如实对齐 {@code isCancelable() == false}），
 * 监听器通过 {@link #setMessage(String)} 改写广播文本 —— 宿主会把改写后的文本交给
 * 下游发送路径（与 Bukkit {@code AsyncPlayerChatEvent#setMessage} 同一个派发点，
 * 即"一处派发 → 两个订阅者"）。</p>
 */
public class ServerChatEvent extends Event {

    private final Object player;
    private final String username;
    private String message;
    private Object component;

    public ServerChatEvent(final Object player, final String username, final String message) {
        this.player = player;
        this.username = (username != null) ? username : nameOf(player);
        this.message = message;
    }

    /** 发送者（真实 McPlayer；见类注释）。 */
    public Object getPlayer() {
        return player;
    }

    /** 发送者用户名（真实 Forge 同签名）。 */
    public String getUsername() {
        return username;
    }

    /** 当前聊天文本（真实 Forge 同签名）。 */
    public String getMessage() {
        return message;
    }

    /** 改写聊天文本（真实 Forge 同签名；宿主采用最后一次写回值）。 */
    public void setMessage(final String message) {
        this.message = message;
    }

    /** 组件视图（真实 Forge 返回 Component；本实现以 Object 承载，null = 未设置）。 */
    public Object getComponent() {
        return component;
    }

    public void setComponent(final Object component) {
        this.component = component;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{player=" + username
                + ", message=" + message + "}";
    }

    private static String nameOf(final Object player) {
        if (player instanceof org.bukkit.entity.Player) {
            final String name = ((org.bukkit.entity.Player) player).getName();
            return (name != null) ? name : "unknown";
        }
        return (player != null) ? String.valueOf(player) : "unknown";
    }
}
