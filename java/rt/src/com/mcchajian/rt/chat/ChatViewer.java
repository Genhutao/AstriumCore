package com.mcchajian.rt.chat;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;

import org.bukkit.entity.Player;

/**
 * 聊天事件的 viewership 句柄（{@link Audience}）：包装一个连接级
 * {@link ChatPlayer}，用同一连接键做身份比较。
 *
 * <p>用途：{@link org.bukkit.event.player.AsyncChatEvent#viewers()} 的类型是
 * {@code Set<Audience>}；真实 Paper 里 “viewer” 就是收件玩家。本运行时把每个接收者
 * 包装成一个 {@code ChatViewer}，从而：
 * <ul>
 *   <li>{@code viewers().remove(viewer)} / {@code viewers().remove(player)}（同一连接键）
 *       都生效；</li>
 *   <li>{@link #player()} 取回真实 {@link Player} 句柄。</li>
 * </ul>
 *
 * <p>{@code sendMessage(...)} 抛 {@link UnsupportedOperationException}：Java 侧没有
 * 网络写通道，不静默丢消息、也不假装已发送。
 */
public final class ChatViewer implements Audience, ChatParticipant {

    private final ChatPlayer player;

    private ChatViewer(final ChatPlayer player) {
        this.player = player;
    }

    /**
     * 用连接级 Player 句柄构造 viewer。
     *
     * @param player {@link ChatPlayer} 产生的句柄（实现 {@link ChatParticipant}）
     * @return viewer；若非连接级聊天句柄返回 {@code null}（不做编造）
     */
    public static ChatViewer of(final Player player) {
        if (player instanceof ChatParticipant) {
            final ChatParticipant p = (ChatParticipant) player;
            return new ChatViewer(ChatPlayer.wrap(p.chatId(), p.participantName()));
        }
        return null;
    }

    /** 真实 Player 句柄。 */
    public Player player() {
        return player.asPlayer();
    }

    /** 玩家名（真实值）。 */
    public String getName() {
        return player.participantName();
    }

    @Override
    public long chatId() {
        return player.chatId();
    }

    @Override
    public String participantName() {
        return player.participantName();
    }

    @Override
    public void sendMessage(final Component message) {
        throw noNetwork();
    }

    @Override
    public void sendMessage(final ComponentLike message) {
        throw noNetwork();
    }

    private static UnsupportedOperationException noNetwork() {
        return new UnsupportedOperationException(
                "not implemented: ChatViewer.sendMessage"
                        + "（缺 Java→网络发送通道：聊天广播由 C++ System Chat 统一发送）");
    }

    @Override
    public boolean equals(final Object other) {
        return other instanceof ChatParticipant && ((ChatParticipant) other).chatId() == chatId();
    }

    @Override
    public int hashCode() {
        return Long.hashCode(chatId());
    }

    @Override
    public String toString() {
        return "viewer:" + player.toString();
    }
}
