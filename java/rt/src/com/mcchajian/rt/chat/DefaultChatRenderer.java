package com.mcchajian.rt.chat;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import io.papermc.paper.chat.ChatRenderer;

import org.bukkit.entity.Player;

/**
 * 默认聊天渲染器：输出 {@code "<玩家名>: <消息>"}（与 legacy
 * {@code AsyncPlayerChatEvent.DEFAULT_FORMAT} 及 vanilla 聊天显示一致）。
 *
 * <p>真实 Paper 的默认渲染器是 {@code ChatRenderer.defaultRenderer()}（生成壳为
 * athrow stub，无法调用）；本实现按真实默认<b>可观察行为</b>（纯文本形式）手写，
 * 用于 {@link org.bukkit.event.player.AsyncChatEvent} 的默认值。
 */
public final class DefaultChatRenderer implements ChatRenderer {

    /** 共享实例（无状态）。 */
    public static final DefaultChatRenderer INSTANCE = new DefaultChatRenderer();

    private DefaultChatRenderer() {
    }

    @Override
    public Component render(final Player source, final Component sourceDisplayName,
                            final Component message, final net.kyori.adventure.audience.Audience viewer) {
        return Component.text().append(sourceDisplayName).append(Component.text(": "))
                .append(message).build();
    }

    /** 把渲染结果转成广播用的纯文本（System Chat 的 text 载荷）。 */
    public static String plain(final Component component) {
        if (component == null) {
            return "";
        }
        return PlainTextComponentSerializer.plainText().serialize(component);
    }
}
