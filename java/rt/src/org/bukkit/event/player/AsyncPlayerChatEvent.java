package org.bukkit.event.player;

import java.util.LinkedHashSet;
import java.util.Set;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;

/**
 * 异步玩家聊天事件（legacy Bukkit API；Paper 1.21.11 仍支持）。
 *
 * <p>真实签名逐字取自 Paper API（{@code javap org.bukkit.event.player.AsyncPlayerChatEvent}）：
 * <pre>
 *   public class AsyncPlayerChatEvent extends PlayerEvent implements Cancellable
 *   ctor(boolean async, Player player, String message, Set&lt;Player&gt; recipients)
 *   getMessage/setMessage, getFormat/setFormat, getRecipients, isCancelled/setCancelled
 * </pre>
 *
 * <p>语义（与真实 Bukkit 一致）：
 * <ul>
 *   <li>{@link #isAsynchronous()} 恒为构造器传入的 {@code async}（本运行时派发时传
 *       {@code true}，即监听器在<b>连接/异步线程</b>被调用，与真实 Bukkit 异步聊天
 *       派发线程语义一致）；</li>
 *   <li>{@code setMessage(String)} 改写后由调用方按 {@code getFormat()} 合成广播行；</li>
 *   <li>{@code setCancelled(true)} → 不广播；</li>
 *   <li>{@code getRecipients().remove(p)} → 该玩家收不到本次广播；</li>
 *   <li>{@code setFormat(null)} 抛 {@link NullPointerException}；非法格式抛
 *       {@link java.util.IllegalFormatException}（真实 Bukkit 行为）。</li>
 * </ul>
 *
 * <p>与真实 Bukkit 的差异（明确记录，不伪造）：
 * <ul>
 *   <li>{@link #getHandlers()}/{@link #getHandlerList()} 抛
 *       {@link UnsupportedOperationException}：本运行时的派发由
 *       {@code org.bukkit.plugin.SimplePluginManager} 反射扫描 {@code @EventHandler}
 *       完成，尚未实现 {@code HandlerList/RegisteredListener}；</li>
 *   <li>构造器不校验 {@code recipients} 的 null（真实 Bukkit 用非空集合；本类对 null
 *       归一成空集，避免宿主断言崩溃）。</li>
 * </ul>
 */
public class AsyncPlayerChatEvent extends PlayerEvent implements Cancellable {

    /** 真实 Bukkit 默认格式（{@code java.util.Formatter} 两参：玩家名、消息）。 */
    public static final String DEFAULT_FORMAT = "%1$s: %2$s";

    private String message;
    private String format = DEFAULT_FORMAT;
    private final Set<Player> recipients;

    /**
     * @param async      是否异步（本运行时派发传 {@code true}）
     * @param player     发言玩家
     * @param message    原始消息（非 null）
     * @param recipients 广播接收者集合（可变；插件可增删）
     */
    public AsyncPlayerChatEvent(final boolean async, final Player player,
                                final String message, final Set<Player> recipients) {
        super(player, async);
        this.message = message;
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

    /** 当前广播格式（默认 {@value #DEFAULT_FORMAT}）。 */
    public String getFormat() {
        return format;
    }

    /**
     * 设置广播格式；与真实 Bukkit 一致：null 抛 NPE，非法格式抛
     * {@link java.util.IllegalFormatException}。
     */
    public void setFormat(final String format) {
        if (format == null) {
            throw new NullPointerException("format");
        }
        // 真实 Bukkit 用玩家名 + 消息做一次格式化来提前暴露非法格式。
        String.format(format, (player != null) ? player.getName() : "", "");
        this.format = format;
    }

    /** 广播接收者集合（可变；移除某 {@link Player} 即该玩家收不到）。 */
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
