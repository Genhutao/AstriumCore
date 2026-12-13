package org.bukkit.event.player;

import java.util.LinkedHashSet;
import java.util.Set;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;

/**
 * 已废弃的同步玩家聊天事件（legacy Bukkit API）。
 *
 * <p>真实 Paper API 仍保留该类（{@code javap org.bukkit.event.player.PlayerChatEvent}），
 * 本类按真实签名手写实现；运行时的聊天派发主路径是
 * {@link AsyncPlayerChatEvent}（且 {@link #isAsynchronous()} 为 {@code false}），
 * 本类只保证“类存在且 getter/setter/cancel/recipients 语义真实”，供仍引用它的
 * 老插件编译/链接，不被静默丢弃。
 *
 * <p>{@code getHandlers()/getHandlerList()} 与 {@link AsyncPlayerChatEvent} 一致
 * 抛 {@link UnsupportedOperationException}（缺 HandlerList 子系统）。
 */
@Deprecated
public class PlayerChatEvent extends PlayerEvent implements Cancellable {

    /** 真实 Bukkit 默认格式（同 {@link AsyncPlayerChatEvent#DEFAULT_FORMAT}）。 */
    public static final String DEFAULT_FORMAT = AsyncPlayerChatEvent.DEFAULT_FORMAT;

    private String message;
    private String format = DEFAULT_FORMAT;
    private final Set<Player> recipients;

    /** 简化构造器：接收者集合为空集。 */
    public PlayerChatEvent(final Player player, final String message) {
        this(player, message, DEFAULT_FORMAT,
                new LinkedHashSet<Player>());
    }

    public PlayerChatEvent(final Player player, final String message,
                           final String format, final Set<Player> recipients) {
        super(player);
        this.message = message;
        this.format = (format != null) ? format : DEFAULT_FORMAT;
        this.recipients = (recipients != null)
                ? recipients : new LinkedHashSet<Player>();
    }

    /** 当前消息（监听器可改）。 */
    public String getMessage() {
        return message;
    }

    /** 改写广播消息。 */
    public void setMessage(final String message) {
        this.message = message;
    }

    /**
     * 改事件的玩家（真实 Bukkit 允许监听器替换发言者）。
     *
     * @param player 新玩家；null 抛 {@link IllegalArgumentException}（真实行为）
     */
    public void setPlayer(final Player player) {
        if (player == null) {
            throw new IllegalArgumentException("Cannot set player to null");
        }
        this.player = player;
    }

    /** 当前广播格式。 */
    public String getFormat() {
        return format;
    }

    /** 设置广播格式（null 归一为默认格式，避免宿主崩溃）。 */
    public void setFormat(final String format) {
        this.format = (format != null) ? format : DEFAULT_FORMAT;
    }

    /** 广播接收者集合（可变）。 */
    public Set<Player> getRecipients() {
        return recipients;
    }

    @Override
    public boolean isCancelled() {
        return super.isCancelled();
    }

    @Override
    public void setCancelled(final boolean cancel) {
        super.setCancelled(cancel);
    }

    /** 未实现 {@code HandlerList}（同 {@link AsyncPlayerChatEvent#getHandlers()}）。 */
    private static final org.bukkit.event.HandlerList HANDLERS =
            new org.bukkit.event.HandlerList();

    /** 本事件的真实 HandlerList（真实 Bukkit：每个事件类一个静态单例）。 */
    public org.bukkit.event.HandlerList getHandlers() {
        return HANDLERS;
    }

    /** 静态入口（插件管理器按"注册类"取列表；真实 Bukkit 同签名同语义）。 */
    public static org.bukkit.event.HandlerList getHandlerList() {
        return HANDLERS;
    }
}
