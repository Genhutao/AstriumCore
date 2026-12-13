package org.bukkit.event.player;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

/**
 * 玩家退出服务器事件（真实 Paper API
 * {@code org.bukkit.event.player.PlayerQuitEvent}，签名逐字来自 {@code javap}）。
 *
 * <p>不实现 {@link org.bukkit.event.Cancellable}（真实 Bukkit 不可取消）。
 * 由 {@code com.mcchajian.rt.event.PlayerEventDispatcher} 在 C++ 连接线程的
 * {@code PlayerRegistry.onLeave} upcall 之后、<b>tick 线程</b>派发（真实服务端
 * main thread 语义；玩家在事件期间仍然在线，{@code getPlayer().isOnline()} 为 true）。
 */
public class PlayerQuitEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    /** 退出原因（真实 Paper 1.20.6+ 新增字段；默认 DISCONNECTED）。 */
    public enum QuitReason {
        DISCONNECTED,
        KICKED,
        TIMED_OUT,
        ERRONEOUS_STATE
    }

    private Component quitMessage;
    private final QuitReason reason;

    /** 简化构造器（真实 Paper 仍保留；消息按 legacy 序列化）。 */
    public PlayerQuitEvent(final Player player, final String quitMessage) {
        this(player, Component.text((quitMessage != null) ? quitMessage : ""),
                QuitReason.DISCONNECTED);
    }

    /** 带退出原因的 String 重载。 */
    public PlayerQuitEvent(final Player player, final String quitMessage,
                           final QuitReason reason) {
        this(player, Component.text((quitMessage != null) ? quitMessage : ""), reason);
    }

    /** Adventure Component 构造器。 */
    public PlayerQuitEvent(final Player player, final Component quitMessage) {
        this(player, quitMessage, QuitReason.DISCONNECTED);
    }

    /** 完整构造器（真实 Bukkit 运行时使用）。 */
    public PlayerQuitEvent(final Player player, final Component quitMessage,
                           final QuitReason reason) {
        super(player);
        this.quitMessage = quitMessage;
        this.reason = (reason != null) ? reason : QuitReason.DISCONNECTED;
    }

    /** 退出消息（Adventure Component；可改写）。 */
    public Component quitMessage() {
        return quitMessage;
    }

    /** 改写退出消息。 */
    public void quitMessage(final Component quitMessage) {
        this.quitMessage = quitMessage;
    }

    /** 退出消息（legacy String 视图）。 */
    public String getQuitMessage() {
        return (quitMessage == null) ? null
                : LegacyComponentSerializer.legacySection().serialize(quitMessage);
    }

    /** 改写退出消息（legacy String；null → 空消息）。 */
    public void setQuitMessage(final String quitMessage) {
        this.quitMessage = Component.text((quitMessage != null) ? quitMessage : "");
    }

    /** 退出原因。 */
    public QuitReason getReason() {
        return reason;
    }

    /** 本事件的真实 HandlerList。 */
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    /** 静态入口。 */
    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
