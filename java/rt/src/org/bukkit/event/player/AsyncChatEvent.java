package org.bukkit.event.player;

import java.util.LinkedHashSet;
import java.util.Set;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;

/**
 * 现代（Adventure）玩家聊天事件：{@code Component} 消息 + 可替换渲染器 + 可变 viewers。
 *
 * <p><b>FQN 诚实声明（不伪造）</b>：真实 Paper 的现代聊天事件类是
 * {@code io.papermc.paper.event.player.AsyncChatEvent}（继承
 * {@code io.papermc.paper.event.player.AbstractChatEvent}），而本轮写域只覆盖
 * {@code org.bukkit.event.player/**}，{@code io/papermc/**} 不在允许修改范围。
 * 因此本类以 {@code org.bukkit.event.player.AsyncChatEvent} 提供<b>同语义</b>的
 * 应用侧契约（本运行时编译/派发它）；真实 Paper FQN 的生成壳仍是 athrow stub，
 * 无法实例化，故“按真实 Paper FQN 编译的插件”暂时收不到现代事件 —— 该差异已写进
 * 交付报告“遗留/native 接线点”，需要放宽写域到 {@code io/papermc/**} 才能消除。
 *
 * <p>API 语义（对齐 {@code AbstractChatEvent}）：
 * <ul>
 *   <li>{@link #message()}/{@link #message(Component)}：可改写消息（Adventure Component）；</li>
 *   <li>{@link #originalMessage()}：只读原始消息；</li>
 *   <li>{@link #renderer()} / {@link #renderer(import io.papermc.paper.chat.ChatRenderer)}：
 *       每个接收者渲染文本。默认渲染器输出 {@code "<name>: <message>"}（与 vanilla /
 *       legacy 格式一致）；viewer-aware 渲染器按接收者不同文本广播；</li>
 *   <li>{@link #viewers()}：可变 viewers 集合；移除某 viewer → 该玩家收不到；</li>
 *   <li>{@link #isCancelled()}/{@link #setCancelled(boolean)}：取消 → 不广播；</li>
 *   <li>{@link #signedMessage()}：本运行时不支持签名聊天，恒 {@code null}（真实
 *       Bukkit 也允许 null）。</li>
 * </ul>
 */
public class AsyncChatEvent extends PlayerEvent implements Cancellable {

    private final Set<Audience> viewers;
    private final Component originalMessage;
    private final SignedMessage signedMessage;
    private io.papermc.paper.chat.ChatRenderer renderer;
    private Component message;

    /**
     * 与真实 {@code AbstractChatEvent} 同构的构造器（供运行时派发器使用）。
     *
     * @param async           是否异步
     * @param player          发言玩家
     * @param viewers         初始 viewers（可为 null → 空集）
     * @param renderer        渲染器（null → 默认渲染器）
     * @param message         当前消息（Listener 可见/可改的 Component）
     * @param originalMessage 原始消息
     * @param signedMessage   签名消息（本运行时恒 null）
     */
    public AsyncChatEvent(final boolean async, final Player player, final Set<Audience> viewers,
                          final io.papermc.paper.chat.ChatRenderer renderer,
                          final Component message, final Component originalMessage,
                          final SignedMessage signedMessage) {
        super(player, async);
        this.viewers = (viewers != null)
                ? viewers : new LinkedHashSet<Audience>();
        this.renderer = (renderer != null)
                ? renderer : com.mcchajian.rt.chat.DefaultChatRenderer.INSTANCE;
        this.message = message;
        this.originalMessage = (originalMessage != null) ? originalMessage : message;
        this.signedMessage = signedMessage;
    }

    /** 可变 viewers 集合（真实 Paper 语义：移除 = 该接收者收不到）。 */
    public final Set<Audience> viewers() {
        return viewers;
    }

    /** 替换渲染器。 */
    public final void renderer(final io.papermc.paper.chat.ChatRenderer renderer) {
        if (renderer == null) {
            throw new NullPointerException("renderer");
        }
        this.renderer = renderer;
    }

    /** 当前渲染器（默认渲染器输出 {@code "<name>: <message>"}）。 */
    public final io.papermc.paper.chat.ChatRenderer renderer() {
        return renderer;
    }

    /** 当前消息。 */
    public final Component message() {
        return message;
    }

    /** 改写消息；传 null 表示“监听器主动丢弃本次聊天”（派发器按取消处理）。 */
    public final void message(final Component message) {
        this.message = message;
    }

    /** 原始消息（只读）。 */
    public final Component originalMessage() {
        return originalMessage;
    }

    /** 签名消息；本运行时无签名聊天，恒 {@code null}。 */
    public final SignedMessage signedMessage() {
        return signedMessage;
    }

    @Override
    public final boolean isCancelled() {
        return super.isCancelled();
    }

    @Override
    public final void setCancelled(final boolean cancel) {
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
