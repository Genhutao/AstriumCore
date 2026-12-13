package org.bukkit.command;

import java.util.UUID;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.audience.MessageType;
import net.kyori.adventure.chat.ChatType;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.identity.Identified;
import net.kyori.adventure.identity.Identity;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import org.bukkit.Server;
import org.bukkit.permissions.Permissible;

/**
 * task-124 起手写真实实现；P1-05（消息子系统）补齐 Adventure 全部消息入口的默认降级。
 *
 * <p>背景：生成壳把接口的 <b>default 方法</b>全部改成抛
 * {@code UnsupportedOperationException("stub")}，于是任何按 Adventure/Paper API
 * 编译的插件只要调用 {@code sender.sendMessage(Component)} 之类就会在运行期炸。
 * 本类只保留 Bukkit 的<b>真实语义</b>：
 * <ul>
 *   <li>抽象方法保持抽象（具体发送由 {@code McConsoleCommandSender}（stdout）/
 *       {@code McPlayer}（真实 clientbound 包，见 {@code MessageBridge}）等实现提供）；</li>
 *   <li><b>P1-05</b>：Adventure 的 {@code Audience} 消息入口（{@code Component} /
 *       {@code ComponentLike} / {@code Identified} / {@code Identity} /
 *       {@code MessageType} / {@code ChatType.Bound} / {@code SignedMessage}）全部
 *       默认降级到抽象 {@link #sendMessage(String)}，<b>不再静默 no-op</b>
 *       （Audience 的默认实现是空方法，插件会以为发出去了）；</li>
 *   <li>降级文本保留 legacy {@code §} 颜色码（{@link LegacyComponentSerializer#legacySection()}），
 *       控制台可见格式；玩家实现（{@code McPlayer}）会覆盖为<b>富文本</b>线缆编码
 *       （颜色/加粗/extra 等真实下发），这里的默认路径只服务于"非客户端发送者"；</li>
 *   <li>{@code sendRichMessage} 用 MiniMessage 解析后走同一路径；
 *       {@code sendPlainMessage} 直通；Bungee {@code BaseComponent} 用 legacy 文本降级；</li>
 *   <li>{@link Spigot} 是 Paper 的历史扩展点，保留同名内部类以维持二进制签名。</li>
 * </ul>
 *
 * <p><b>权限</b>：本接口继承 {@link Permissible}。运行时已有真实权限子系统：
 * {@code org.bukkit.permissions}（Permission 注册表 / PermissionDefault / 继承 / 附件）
 * + {@code com.mcchajian.rt.permission}（<b>ops.json</b> OP 数据源 + 内置 vanilla 命令权限表）。
 * 控制台按 Bukkit 固定语义恒有权限；玩家型发送者（如 {@code McPlayer}）的
 * {@code hasPermission}/{@code isOp} 委托给真实数据源，不再抛 UOE、也不假装"人人有权限"。
 */
public interface CommandSender extends Audience, Permissible {

    void sendMessage(String message);

    void sendMessage(String... message);

    void sendMessage(UUID sender, String message);

    void sendMessage(UUID sender, String... message);

    Server getServer();

    String getName();

    Spigot spigot();

    Component name();

    // ==================================================================
    // Adventure Audience 消息入口（P1-05：全部接通，不再静默 no-op）
    //
    // Audience 的这些方法默认实现是空方法；不覆写的话 `console.sendMessage(Component)`
    // 会"成功返回但什么都没发生"，属最有害的一类静默失败。这里统一降级到
    // sendMessage(String)（legacy § 文本），由具体实现的 String 路径真正落地。
    // ==================================================================

    /** Adventure 组件消息：保留 § 颜色码后走文本路径。 */
    @Override
    default void sendMessage(final Component message) {
        sendMessage(message == null
                ? "" : LegacyComponentSerializer.legacySection().serialize(message));
    }

    /** {@link ComponentLike} 入口。 */
    @Override
    default void sendMessage(final ComponentLike message) {
        sendMessage((message == null) ? null : message.asComponent());
    }

    /** 组件 + 消息类型：MessageType 只影响客户端聊天栏排版，文本路径无差别。 */
    @Override
    default void sendMessage(final Component message, final MessageType type) {
        sendMessage(message);
    }

    /** 组件 + 消息类型（{@link ComponentLike}）。 */
    @Override
    default void sendMessage(final ComponentLike message, final MessageType type) {
        sendMessage((message == null) ? null : message.asComponent());
    }

    /** Adventure 的组件消息入口（带发送者身份）。 */
    @Override
    default void sendMessage(final Identity source, final Component message, final MessageType type) {
        sendMessage(message);
    }

    /** 带身份 + 消息类型（{@link ComponentLike}）。 */
    @Override
    default void sendMessage(final Identity source, final ComponentLike message,
                             final MessageType type) {
        sendMessage((message == null) ? null : message.asComponent());
    }

    /** 带身份（{@link Identified}）。 */
    @Override
    default void sendMessage(final Identified source, final Component message) {
        sendMessage(message);
    }

    /** 带身份（{@link Identity}）。 */
    @Override
    default void sendMessage(final Identity source, final Component message) {
        sendMessage(message);
    }

    /** 带身份（{@link Identified} + {@link ComponentLike}）。 */
    @Override
    default void sendMessage(final Identified source, final ComponentLike message) {
        sendMessage((message == null) ? null : message.asComponent());
    }

    /** 带身份（{@link Identity} + {@link ComponentLike}）。 */
    @Override
    default void sendMessage(final Identity source, final ComponentLike message) {
        sendMessage((message == null) ? null : message.asComponent());
    }

    /** 带身份 + 消息类型（{@link Identified}）。 */
    @Override
    default void sendMessage(final Identified source, final Component message,
                             final MessageType type) {
        sendMessage(message);
    }

    /** 带身份 + 消息类型（{@link Identified} + {@link ComponentLike}）。 */
    @Override
    default void sendMessage(final Identified source, final ComponentLike message,
                             final MessageType type) {
        sendMessage((message == null) ? null : message.asComponent());
    }

    /** 组件 + {@link ChatType} 装饰：本运行时不发 disguised_chat，内容按普通消息送达。 */
    @Override
    default void sendMessage(final Component message, final ChatType.Bound boundChatType) {
        sendMessage(message);
    }

    /** 组件 + {@link ChatType}（{@link ComponentLike}）。 */
    @Override
    default void sendMessage(final ComponentLike message, final ChatType.Bound boundChatType) {
        sendMessage((message == null) ? null : message.asComponent());
    }

    /** 签名聊天：本运行时不校验/转发签名，发送其组件内容。 */
    @Override
    default void sendMessage(final SignedMessage message, final ChatType.Bound boundChatType) {
        if (message == null) {
            return;
        }
        final Component unsigned = message.unsignedContent();
        sendMessage(unsigned != null ? unsigned : Component.text(message.message()));
    }

    /** MiniMessage 富文本入口：解析成 {@link Component} 后走组件消息路径。 */
    default void sendRichMessage(final String message) {
        sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize(message));
    }

    /** MiniMessage 富文本（带 TagResolver）入口。 */
    default void sendRichMessage(final String message,
                                 final net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... resolvers) {
        sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                .deserialize(message, resolvers));
    }

    /** 纯文本入口（Adventure API）：与 {@link #sendMessage(String)} 同义。 */
    default void sendPlainMessage(final String message) {
        sendMessage(message);
    }

    /** Bungee 单条消息：降级为 legacy 文本。 */
    default void sendMessage(final net.md_5.bungee.api.chat.BaseComponent component) {
        if (component == null) {
            return;
        }
        sendMessage(component.toLegacyText());
    }

    /** Bungee 多条消息：按顺序拼接后降级为 legacy 文本。 */
    default void sendMessage(final net.md_5.bungee.api.chat.BaseComponent... components) {
        if (components == null || components.length == 0) {
            return;
        }
        final StringBuilder sb = new StringBuilder();
        for (final net.md_5.bungee.api.chat.BaseComponent component : components) {
            if (component != null) {
                sb.append(component.toLegacyText());
            }
        }
        sendMessage(sb.toString());
    }

    /**
     * Paper 的历史扩展点（{@code CommandSender#spigot()}）。
     *
     * <p>真实 Paper 在这里提供 Bungee 消息的重载；本实现保留同名内部类与
     * 构造器/方法签名以维持二进制兼容，行为统一降级到所属 sender。
     */
    class Spigot {

        /** 兼容生成壳的无参构造（无所属 sender 时调用方法会明确报错）。 */
        public Spigot() {
            this.sender = null;
        }

        public Spigot(final CommandSender sender) {
            this.sender = sender;
        }

        private final CommandSender sender;

        private CommandSender sender() {
            if (sender == null) {
                throw new IllegalStateException(
                        "CommandSender.Spigot: 无参构造的实例没有所属 sender（未实现：无 spigot 扩展上下文）");
            }
            return sender;
        }

        public void sendMessage(final net.md_5.bungee.api.chat.BaseComponent component) {
            sender().sendMessage(component);
        }

        public void sendMessage(final net.md_5.bungee.api.chat.BaseComponent... components) {
            sender().sendMessage(components);
        }

        public void sendMessage(final UUID sender, final net.md_5.bungee.api.chat.BaseComponent component) {
            sender().sendMessage(sender, component == null ? "" : component.toLegacyText());
        }

        public void sendMessage(final UUID sender, final net.md_5.bungee.api.chat.BaseComponent... components) {
            final StringBuilder sb = new StringBuilder();
            if (components != null) {
                for (final net.md_5.bungee.api.chat.BaseComponent component : components) {
                    if (component != null) {
                        sb.append(component.toLegacyText());
                    }
                }
            }
            sender().sendMessage(sender, sb.toString());
        }
    }
}
