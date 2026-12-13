package org.bukkit.event.player;

import java.util.LinkedHashSet;
import java.util.Set;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;

/**
 * 玩家命令预处理事件（{@code /} 开头的聊天/命令在进入命令分发前派发）。
 *
 * <p>真实签名逐字取自 Paper API
 * （{@code javap org.bukkit.event.player.PlayerCommandPreprocessEvent}）：
 * <pre>
 *   ctor(Player player, String message)
 *   ctor(Player player, String message, Set&lt;Player&gt; recipients)
 *   getMessage/setMessage（消息必须保留前导 '/'）、getRecipients、setPlayer
 * </pre>
 *
 * <p>语义与真实 Bukkit 一致：
 * <ul>
 *   <li>{@link #setMessage(String)} 若不以 {@code '/'} 开头（或为空）抛
 *       {@link IllegalArgumentException}；</li>
 *   <li>{@link #setPlayer(Player)} null 抛 {@link IllegalArgumentException}；</li>
 *   <li>取消（{@code setCancelled(true)}）→ 命令不执行、不回执。</li>
 * </ul>
 */
public class PlayerCommandPreprocessEvent extends PlayerEvent implements Cancellable {

    private String message;
    private final Set<Player> recipients;

    public PlayerCommandPreprocessEvent(final Player player, final String message) {
        this(player, message, new LinkedHashSet<Player>());
    }

    public PlayerCommandPreprocessEvent(final Player player, final String message,
                                        final Set<Player> recipients) {
        super(player);
        this.message = message;
        this.recipients = (recipients != null)
                ? recipients : new LinkedHashSet<Player>();
    }

    /** 命令文本（按真实 Bukkit 约定包含前导 '/'）。 */
    public String getMessage() {
        return message;
    }

    /**
     * 改写命令文本；必须以 '/' 开头（真实 Bukkit 校验）。
     *
     * @throws IllegalArgumentException 消息为 null/空/不以 '/' 开头
     */
    public void setMessage(final String message) {
        if (message == null || message.isEmpty() || message.charAt(0) != '/') {
            throw new IllegalArgumentException(
                    "PlayerCommandPreprocessEvent message must start with '/': " + message);
        }
        this.message = message;
    }

    /** 命令回执/预处理结果的接收者集合（真实 Bukkit 已废弃该字段，仍保留可变集合）。 */
    public Set<Player> getRecipients() {
        return recipients;
    }

    /**
     * 替换命令执行者。
     *
     * @throws IllegalArgumentException player 为 null
     */
    public void setPlayer(final Player player) {
        if (player == null) {
            throw new IllegalArgumentException("Cannot set player to null");
        }
        this.player = player;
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
