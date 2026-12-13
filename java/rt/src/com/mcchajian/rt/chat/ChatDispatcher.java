package com.mcchajian.rt.chat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;

import io.papermc.paper.chat.ChatRenderer;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.player.AsyncChatEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.plugin.SimplePluginManager;

import com.mcchajian.rt.bukkit.McPluginManager;

/**
 * 聊天事件派发管线（真实事件派发，不伪造）。
 *
 * <p>调用链（native 接线后）：
 * <pre>
 *  C++ acceptor handle_play_chat
 *    → JNI com.mcchajian.rt.chat.ChatBridge.handleChat(senderId, senderName, message, recipientsCsv)
 *      → {@link #dispatch(...)}：构造并派发真实 Bukkit 事件
 *        · {@link AsyncPlayerChatEvent}（legacy）→ 取消/改写/recipients 过滤
 *        · 若未取消 → {@link AsyncChatEvent}（现代，仅当有监听器）→ message/renderer/viewers
 *      → {@link Outcome}（广播文本 + 接收者掩码）
 *    → JNI 返回协议串 → C++ 按结果广播 System Chat（取消则不广播）
 * </pre>
 *
 * <p>派发线程：与真实 Bukkit 一致，{@code AsyncPlayerChatEvent/AsyncChatEvent} 的
 * {@code isAsynchronous()==true}，在连接线程（异步线程）里派发；{@code
 * PlayerCommandPreprocessEvent} 是非异步事件，本运行时也在连接线程派发（文档化差异：
 * 真实 Bukkit 在服务器主线程派发命令事件）。
 *
 * <p><b>无监听器时的行为</b>：仍构造/派发事件（计数与真实 Bukkit 一致），但消息、格式、
 * 接收者集合均不变 → 广播文本与改造前 {@code "<name>: <message>"} 逐字一致。
 */
public final class ChatDispatcher {

    private ChatDispatcher() {
    }

    /** 一个聊天接收者（native 传入的真实连接身份）。 */
    public static final class Recipient {

        /** C++ {@code PlaySlot::entity_id}（身份键）。 */
        public final long id;
        /** 真实玩家名。 */
        public final String name;

        public Recipient(final long id, final String name) {
            this.id = id;
            this.name = (name == null) ? "" : name;
        }
    }

    /** 派发结果：广播文本 + 接收者掩码（bit i = 第 i 个接收者是否收到）。 */
    public static final class Outcome {

        /** 事件被取消：不广播。 */
        public final boolean cancelled;
        /** true = 每个接收者文本不同（viewer-aware 渲染器）。 */
        public final boolean perRecipient;
        /** 统一广播文本（{@link #perRecipient} 为 false 时有效）。 */
        public final String uniformLine;
        /** 逐接收者文本，key = 接收者连接键（{@link #perRecipient} 为 true 时有效）。 */
        public final Map<Long, String> perRecipientLines;
        /** 接收者位掩码（按传入 recipients 顺序；bit i = 第 i 个接收者）。 */
        public final long mask;

        private Outcome(final boolean cancelled, final boolean perRecipient,
                        final String uniformLine, final Map<Long, String> perRecipientLines,
                        final long mask) {
            this.cancelled = cancelled;
            this.perRecipient = perRecipient;
            this.uniformLine = uniformLine;
            this.perRecipientLines = perRecipientLines;
            this.mask = mask;
        }

        static Outcome cancelled() {
            return new Outcome(true, false, null,
                    Collections.<Long, String>emptyMap(), 0L);
        }

        static Outcome uniform(final long mask, final String line) {
            return new Outcome(false, false, (line != null) ? line : "",
                    Collections.<Long, String>emptyMap(), mask);
        }

        static Outcome perRecipient(final long mask, final Map<Long, String> lines) {
            return new Outcome(false, true, null, lines, mask);
        }
    }

    /**
     * 派发一次聊天。
     *
     * @param pm         插件管理器（非 null；调用方负责未就绪时回退）
     * @param senderId   发送者连接键（C++ {@code PlaySlot::entity_id}）
     * @param senderName 发送者真实玩家名
     * @param message    原始消息（非 null）
     * @param recipients 接收者列表（含发送者自己；native 全量快照）
     * @return 派发结果（取消/统一文本/逐接收者文本 + 掩码）
     */
    public static Outcome dispatch(final SimplePluginManager pm, final long senderId,
                                   final String senderName, final String message,
                                   final List<Recipient> recipients) {
        final List<Recipient> safeRecipients = (recipients != null)
                ? recipients : Collections.<Recipient>emptyList();
        final String safeName = (senderName != null) ? senderName : "";
        final String safeMessage = (message != null) ? message : "";

        // 每个连接键一个真实 Player 句柄（发送者与接收者共用同一实例，集合语义正确）。
        final Map<Long, Player> handles = new LinkedHashMap<Long, Player>();
        final List<Player> recipientPlayers = new ArrayList<Player>(safeRecipients.size());
        for (final Recipient r : safeRecipients) {
            Player p = handles.get(r.id);
            if (p == null) {
                p = ChatPlayer.create(r.id, r.name);
                handles.put(r.id, p);
            }
            recipientPlayers.add(p);
        }
        Player sender = handles.get(senderId);
        if (sender == null) {
            sender = ChatPlayer.create(senderId, safeName);
            handles.put(senderId, sender);
        }

        // ---- 1) legacy AsyncPlayerChatEvent（真实 Bukkit 优先派发）----
        final Set<Player> legacyRecipients = new LinkedHashSet<Player>(recipientPlayers);
        final AsyncPlayerChatEvent legacy =
                new AsyncPlayerChatEvent(true, sender, safeMessage, legacyRecipients);
        pm.call(legacy);
        if (legacy.isCancelled()) {
            return Outcome.cancelled();
        }
        String text = legacy.getMessage();
        if (text == null) {
            // 真实 Bukkit 在消息为 null 时无法合成广播行；按“丢弃”处理并记录语义。
            return Outcome.cancelled();
        }
        // 一处派发 → 两个订阅者：同一次真实聊天也 post 到 Forge 游戏总线
        // （ServerChatEvent 不可取消、可改写；监听器置 null = 丢弃，与 Bukkit 侧一致）。
        // 无 Forge 订阅者时门面内部 1 次 volatile 读直接返回，不构造事件对象。
        text = com.mcchajian.rt.mod.forge.ForgeGameEvents.postServerChat(
                sender, sender.getName(), text);
        if (text == null) {
            return Outcome.cancelled();
        }
        String line;
        try {
            line = String.format(legacy.getFormat(), sender.getName(), text);
        } catch (RuntimeException badFormat) {
            // setFormat 已验证格式；兜底用默认格式，绝不因格式异常丢消息。
            line = safeName + ": " + text;
        }

        // ---- 2) 现代 AsyncChatEvent（仅当存在监听器；无监听器不构造，保持零副作用）----
        final boolean modern = hasListeners(pm, AsyncChatEvent.class);
        long mask = 0L;
        if (!modern) {
            for (int i = 0; i < recipientPlayers.size(); i++) {
                if (legacyRecipients.contains(recipientPlayers.get(i))) {
                    mask |= (1L << i);
                }
            }
            return Outcome.uniform(mask, line);
        }

        final List<ChatViewer> viewers = new ArrayList<ChatViewer>(recipientPlayers.size());
        final Set<Audience> viewerSet = new LinkedHashSet<Audience>();
        for (final Player p : recipientPlayers) {
            final ChatViewer v = ChatViewer.of(p);
            viewers.add(v);
            if (v != null) {
                viewerSet.add(v);
            }
        }
        final Component original = Component.text(text);
        final AsyncChatEvent chat = new AsyncChatEvent(
                true, sender, viewerSet, DefaultChatRenderer.INSTANCE,
                original, Component.text(safeMessage), null);
        pm.call(chat);
        if (chat.isCancelled()) {
            return Outcome.cancelled();
        }
        final Component out = chat.message();
        if (out == null) {
            // Paper 语义：监听器把 message 置 null = 丢弃本次聊天。
            return Outcome.cancelled();
        }

        final ChatRenderer renderer = chat.renderer();
        final Component sourceName = Component.text(sender.getName());
        final Map<Long, String> lines = new LinkedHashMap<Long, String>();
        boolean uniform = true;
        String first = null;
        for (int i = 0; i < recipientPlayers.size(); i++) {
            final Player p = recipientPlayers.get(i);
            final ChatViewer v = viewers.get(i);
            if (v == null || !legacyRecipients.contains(p) || !viewerSet.contains(v)) {
                continue; // legacy recipients 或 viewers 任一侧被移除 → 不收
            }
            mask |= (1L << i);
            String rendered;
            try {
                rendered = DefaultChatRenderer.plain(
                        renderer.render(sender, sourceName, out, v));
            } catch (Throwable rendererFailure) {
                // 渲染器异常（插件 bug）：按默认渲染兜底，不让聊天线程崩溃/丢消息。
                rendered = DefaultChatRenderer.plain(
                        DefaultChatRenderer.INSTANCE.render(sender, sourceName, out, v));
            }
            lines.put(safeRecipients.get(i).id, rendered);
            if (first == null) {
                first = rendered;
            } else if (uniform && !first.equals(rendered)) {
                uniform = false;
            }
        }
        if (uniform) {
            return Outcome.uniform(mask, (first != null) ? first : line);
        }
        return Outcome.perRecipient(mask, lines);
    }

    /**
     * 派发 {@link PlayerCommandPreprocessEvent}（{@code /} 开头的聊天/命令）。
     *
     * @param pm         插件管理器（非 null）
     * @param senderId   发送者连接键
     * @param senderName 发送者玩家名
     * @param command    命令文本（可带或不带前导 '/'）
     * @return 派发结果：cancelled=true → 不执行；否则 {@link CommandOutcome#message} 为
     *         生效命令文本（含前导 '/'）
     */
    public static CommandOutcome preprocessCommand(final SimplePluginManager pm,
                                                   final long senderId, final String senderName,
                                                   final String command) {
        String cmd = (command != null) ? command : "";
        if (!cmd.startsWith("/")) {
            cmd = "/" + cmd;
        }
        final Player sender = ChatPlayer.create(senderId,
                (senderName != null) ? senderName : "");
        final PlayerCommandPreprocessEvent event =
                new PlayerCommandPreprocessEvent(sender, cmd);
        pm.call(event);
        if (event.isCancelled()) {
            return new CommandOutcome(true, cmd);
        }
        final String rewritten = event.getMessage();
        return new CommandOutcome(false, (rewritten != null) ? rewritten : cmd);
    }

    /** 命令预处理结果。 */
    public static final class CommandOutcome {

        /** 是否被插件取消。 */
        public final boolean cancelled;
        /** 生效命令文本（含前导 '/'）。 */
        public final String message;

        CommandOutcome(final boolean cancelled, final String message) {
            this.cancelled = cancelled;
            this.message = message;
        }
    }

    /**
     * 该事件类型是否存在可接收的监听器。
     *
     * <p>{@link McPluginManager} 提供按类型精确计数；其它 {@link SimplePluginManager}
     * 只能退化为“任意监听器数 &gt; 0”（仍由 {@code pm.call} 做类型过滤，语义安全）。
     */
    private static boolean hasListeners(final SimplePluginManager pm,
                                        final Class<? extends Event> type) {
        if (pm == null) {
            return false;
        }
        if (pm instanceof McPluginManager) {
            return ((McPluginManager) pm).listenersFor(type) > 0;
        }
        return pm.listeners() > 0;
    }
}
