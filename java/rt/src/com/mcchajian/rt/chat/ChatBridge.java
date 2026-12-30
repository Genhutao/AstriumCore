package com.mcchajian.rt.chat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.bukkit.plugin.SimplePluginManager;

import com.mcchajian.rt.bukkit.BukkitBridge;

/**
 * 聊天事件桥：<b>native 唯一接线点</b>（Java 侧已就绪；C++ 侧尚未接线，见交付报告）。
 *
 * <p><b>为什么不是事件环</b>：桥事件环记录固定 32B（{@code type/a/b/reserved}，见
 * {@code native/include/mcchajian/bridge/abi.h}），<b>装不下聊天文本</b>（协议上限
 * 256 字符），也没有字符串共享区；命令环是 Java→C++ 方向的 32B 通知环。故聊天
 * 请求/结果走与 {@code com.mcchajian.rt.inventory.InventoryBridge} <b>完全相同的、
 * 已被 native/src/net/acceptor.cpp 使用的</b>“连接线程 JNI attach → 调 Java 静态方法”
 * 通道：0 新共享内存、0 ABI 变更。
 *
 * <p><b>线程模型（v1，重要）</b>：真实 Bukkit 在<b>异步聊天线程</b>派发
 * {@code AsyncPlayerChatEvent}；本运行时把事件派发固定在 <b>tick 线程</b>：
 * <ol>
 *   <li>native 连接线程调用 {@link #handleChat}/{@link #handleCommandPreprocess}
 *       → 请求入队 → 阻塞等待（上限 {@value #TIMEOUT_MS} ms）；</li>
 *   <li>{@code Bootstrap.onTick} 在 tick 线程调用 {@link #processPending(int)}
 *       → {@link ChatDispatcher} 派发真实 Bukkit 事件 → 结果回填 → 唤醒连接线程；</li>
 *   <li>连接线程拿到协议串 → C++ 按结果广播（取消则不广播）。</li>
 * </ol>
 * 这样做的原因：本运行时的 Java→C++ 直写通知环是<b>单生产者（tick 线程）</b>契约
 * （{@code docs/contracts/cmd-ring-v1.md} §2），若在连接线程派发插件事件、插件又写
 * 世界就会破坏单生产者假设。代价是聊天显示延迟 ≤1 tick（50 ms），且事件
 * {@code isAsynchronous()} 仍为 true（真实 Bukkit 也允许监听器被异步调用；
 * 本运行时实际在 tick 线程回调 = 文档化差异，不影响功能）。
 *
 * <p>tick 循环未运行（例如 {@code 40 --fast} 跑完且无 hold 窗口）时请求会超时，
 * 本类返回 {@code "2"}，C++ 保持改造前行为（原样广播），不会丢消息、不会假派发。
 *
 * <p><b>native 接线契约（v1，逐字实现即可）</b>：
 * <pre>
 * // 在 acceptor.cpp 里（与 InventoryJni 同模式）：
 * cls = FindClass("com/mcchajian/rt/chat/ChatBridge")
 * handleChat  = GetStaticMethodID(cls, "handleChat",
 *                 "(JLjava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;")
 * handleCommandPreprocess = GetStaticMethodID(cls, "handleCommandPreprocess",
 *                 "(JLjava/lang/String;Ljava/lang/String;)Ljava/lang/String;")
 *
 * // 1) 普通聊天（handle_play_chat，广播前）：
 * String reply = CallStaticObjectMethod(cls, handleChat,
 *                 senderEntityId, senderName, chat.message, recipientsCsv);
 * // 2) "/" 命令文本（handle_play_chat_command_text 入口前）：
 * String cmdReply = CallStaticObjectMethod(cls, handleCommandPreprocess,
 *                 senderEntityId, senderName, commandText);
 * </pre>
 *
 * <p><b>输入</b>：
 * <ul>
 *   <li>{@code recipientsCsv}：{@code "<entityId>:<name>;<entityId>:<name>;..."}，
 *       entityId = {@code PlaySlot::entity_id}（稳定唯一），name = {@code PlaySlot::name}
 *       （Minecraft 名字字符集 {@code [A-Za-z0-9_]}，不会撞分隔符）；空串 = 无接收者；
 *       某项格式非法 → 本方法返回 {@code "2"}（调用方回退旧行为），不静默丢接收者。</li>
 * </ul>
 *
 * <p><b>输出协议（UTF-8 单串；按前两个 {@code ':'} 切分，其后内容原样）</b>：
 * <pre>
 *   "0"                     事件被取消 / 消息被丢弃 → 不广播（命令：不执行）
 *   "2"                     运行时未就绪 / 超时 / 参数非法 → 调用方保持改造前行为
 *                           （普通聊天：原样广播 "&lt;name&gt;: &lt;message&gt;"；命令：原样执行）
 *   "1:&lt;maskHex&gt;:&lt;line&gt;"      统一广播文本；line = 完整 System Chat 文本
 *                           （含发送者名，可能含 ':'，取第二个 ':' 之后的全部内容）；
 *                           maskHex = 接收者位掩码的十六进制（无 0x），
 *                           bit i ↔ recipientsCsv 第 i 项置位则发送
 *   "4:&lt;maskHex&gt;:&lt;rec&gt;;&lt;rec&gt;..." 逐接收者文本（viewer-aware 渲染器）：
 *                           rec = "&lt;index&gt;:&lt;escapedText&gt;"，index = recipientsCsv 下标；
 *                           escapedText 的转义表：%25='%'、%3B=';'、%3A=':'、
 *                           %0A='\n'、%0D='\r'（其它字符原样）
 *   "3:&lt;command&gt;"           仅 handleCommandPreprocess：不取消，生效命令文本
 *                           command 保留前导 '/'，可被插件改写
 * </pre>
 *
 * <p>接收者上限 63（位掩码 64 位）；超过时返回 {@code "2"} 由 native 回退旧广播，
 * 不截断、不伪造“已过滤”。
 */
public final class ChatBridge {

    /** 协议：取消/丢弃。 */
    public static final String REPLY_CANCELLED = "0";
    /** 协议：运行时未就绪 / 超时 / 参数非法 → 调用方保持旧行为。 */
    public static final String REPLY_NOT_READY = "2";
    /** 协议：统一文本广播。 */
    public static final String REPLY_BROADCAST = "1";
    /** 协议：逐接收者文本广播（viewer-aware 渲染器）。 */
    public static final String REPLY_BROADCAST_PER_VIEWER = "4";
    /** 协议：命令预处理结果（不取消）。 */
    public static final String REPLY_COMMAND = "3";

    /** 连接线程等待 tick 线程派发的上限（毫秒）；超时即回退旧行为。 */
    static final long TIMEOUT_MS = 500L;
    /** 超时后“已被消费者取走”时再等一点拿回结果的上限（毫秒）。 */
    static final long LATE_GRACE_MS = 100L;
    /** 未处理请求上限（防止 tick 长时间未运行导致无界堆积）。 */
    static final int MAX_PENDING = 256;
    /** 每个 tick 最多处理的聊天请求数（限流；聊天频率低，16 足够）。 */
    static final int TICK_BATCH = 16;

    /** 待派发请求队列（native 连接线程生产，tick 线程消费）。 */
    private static final ConcurrentLinkedQueue<Pending> PENDING =
            new ConcurrentLinkedQueue<Pending>();
    /** 队列长度（含正在等待的请求）。 */
    private static final AtomicInteger PENDING_COUNT = new AtomicInteger();

    private ChatBridge() {
    }

    /**
     * 派发普通聊天（AsyncPlayerChatEvent → AsyncChatEvent）——<b>native JNI 入口</b>。
     *
     * @param senderId      发送者 {@code PlaySlot::entity_id}
     * @param senderName    发送者真实玩家名
     * @param message       原始聊天文本
     * @param recipientsCsv 接收者 CSV（见类注释）
     * @return 协议串（见类注释）；tick 线程未运行/超时返回 {@code "2"}
     */
    public static String handleChat(final long senderId, final String senderName,
                                    final String message, final String recipientsCsv) {
        if (BukkitBridge.pluginManager() == null || message == null || senderName == null) {
            return REPLY_NOT_READY;
        }
        return submit(new ChatRequest(senderId, senderName, message, recipientsCsv));
    }

    /**
     * 派发 {@code PlayerCommandPreprocessEvent}——<b>native JNI 入口</b>。
     *
     * @param senderId   发送者 {@code PlaySlot::entity_id}
     * @param senderName 发送者真实玩家名
     * @param command    命令文本（可带或不带前导 '/'）
     * @return 协议串：{@code "0"}=取消；{@code "2"}=未就绪/超时（执行原命令）；
     *         {@code "3:<command>"}=生效命令文本
     */
    public static String handleCommandPreprocess(final long senderId, final String senderName,
                                                 final String command) {
        if (BukkitBridge.pluginManager() == null || command == null || senderName == null) {
            return REPLY_NOT_READY;
        }
        return submit(new CommandRequest(senderId, senderName, command));
    }

    /**
     * 由 {@code Bootstrap.onTick} 在 <b>tick 线程</b>调用：派发本 tick 积压的聊天请求
     * （最多 {@value #TICK_BATCH} 条；已超时的请求直接丢弃，避免“原生已回退、
     * 事件又迟到派发”的重复副作用）。
     *
     * @return 本 tick 处理（含超时丢弃）的请求数
     */
    public static int processPending() {
        final SimplePluginManager pm = BukkitBridge.pluginManager();
        if (pm == null || PENDING.isEmpty()) {
            return 0;
        }
        int processed = 0;
        for (int i = 0; i < TICK_BATCH; i++) {
            final Pending pending = PENDING.poll();
            if (pending == null) {
                break;
            }
            PENDING_COUNT.updateAndGet(v -> (v > 0) ? (v - 1) : 0);
            try {
                com.mcchajian.rt.event.PlayerEventDispatcher.beforeNetworkAction();
                if (pending.expired()) {
                    // 连接线程已超时回退旧行为：不再派发，避免重复副作用。
                    pending.reply = REPLY_NOT_READY;
                } else {
                    pending.reply = pending.dispatch(pm);
                }
            } catch (Throwable t) {
                pending.reply = REPLY_NOT_READY;
                logOnce("[chat] tick dispatch failed: " + describe(t)
                        + " -> fallback to legacy behavior");
            } finally {
                pending.latch.countDown();
            }
            processed++;
        }
        return processed;
    }

    /** 当前未处理请求数（诊断/自测）。 */
    static int pendingCount() {
        return PENDING_COUNT.get();
    }

    /** 清空未处理请求（自测/关闭用；已超时的请求由生产者自行回退）。 */
    static void clearPending() {
        Pending p;
        while ((p = PENDING.poll()) != null) {
            PENDING_COUNT.updateAndGet(v -> (v > 0) ? (v - 1) : 0);
            p.reply = REPLY_NOT_READY;
            p.latch.countDown();
        }
    }

    // ------------------------------------------------------------------
    // 请求排队 / 超时
    // ------------------------------------------------------------------

    private abstract static class Pending {

        final CountDownLatch latch = new CountDownLatch(1);
        final long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
        volatile String reply = REPLY_NOT_READY;

        final boolean expired() {
            return System.nanoTime() > deadlineNanos;
        }

        abstract String dispatch(SimplePluginManager pm);
    }

    private static final class ChatRequest extends Pending {

        private final long senderId;
        private final String senderName;
        private final String message;
        private final String recipientsCsv;

        ChatRequest(final long senderId, final String senderName, final String message,
                    final String recipientsCsv) {
            this.senderId = senderId;
            this.senderName = senderName;
            this.message = message;
            this.recipientsCsv = recipientsCsv;
        }

        @Override
        String dispatch(final SimplePluginManager pm) {
            final List<ChatDispatcher.Recipient> recipients;
            try {
                recipients = parseRecipients(recipientsCsv);
            } catch (RuntimeException badCsv) {
                logOnce("[chat] recipients CSV rejected: " + badCsv.getMessage()
                        + " -> fallback to legacy broadcast");
                return REPLY_NOT_READY;
            }
            if (recipients.size() > 63) {
                logOnce("[chat] recipients=" + recipients.size()
                        + " exceeds 63-bit mask -> fallback to legacy broadcast");
                return REPLY_NOT_READY;
            }
            // Fabric：ServerMessageEvents.ALLOW_CHAT_MESSAGE（真实可取消语义 —— 任一监听器
            // 返回 false → 消息不广播、不发 S2C；0 监听器 = 允许）。无 Fabric 模组时
            // FabricEventHooks 的 sets 是空数组，1 次 volatile 读即返回 true。
            if (!com.mcchajian.rt.mod.FabricEventHooks.allowChat(senderName, message)) {
                return REPLY_CANCELLED;
            }
            final ChatDispatcher.Outcome outcome = ChatDispatcher.dispatch(
                    pm, senderId, senderName, message, recipients);
            // Fabric：ServerMessageEvents.CHAT_MESSAGE（只观察，不可取消）—— 在真实广播
            // 结果确定之后派发；被 Bukkit/Fabric 取消的消息不派发。
            if (outcome != null && !outcome.cancelled) {
                com.mcchajian.rt.mod.FabricEventHooks.fireChatMessage(senderName, message);
            }
            return encode(outcome, recipients);
        }
    }

    private static final class CommandRequest extends Pending {

        private final long senderId;
        private final String senderName;
        private final String command;

        CommandRequest(final long senderId, final String senderName, final String command) {
            this.senderId = senderId;
            this.senderName = senderName;
            this.command = command;
        }

        @Override
        String dispatch(final SimplePluginManager pm) {
            final ChatDispatcher.CommandOutcome outcome = ChatDispatcher.preprocessCommand(
                    pm, senderId, senderName, command);
            if (outcome.cancelled) {
                return REPLY_CANCELLED;
            }
            return REPLY_COMMAND + ":" + outcome.message;
        }
    }

    /** 入队并阻塞等待 tick 线程处理；超时返回 {@code "2"}（调用方回退旧行为）。 */
    private static String submit(final Pending pending) {
        // 先入队再计数：避免 tick 线程在“计数已加、请求未入队”的窗口里 poll 到空。
        PENDING.add(pending);
        if (PENDING_COUNT.incrementAndGet() > MAX_PENDING) {
            if (PENDING.remove(pending)) {
                PENDING_COUNT.decrementAndGet();
            }
            logOnce("[chat] pending queue full (" + MAX_PENDING
                    + ") -> fallback to legacy behavior");
            return REPLY_NOT_READY;
        }
        try {
            if (pending.latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                return pending.reply;
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        // 超时：若还留在队列里 = 没有被 tick 线程取走 → 撤回并回退。
        if (PENDING.remove(pending)) {
            PENDING_COUNT.decrementAndGet();
            return REPLY_NOT_READY;
        }
        // 已被取走（正在派发）：再给一点宽限拿结果；拿不到也回退。
        try {
            if (pending.latch.await(LATE_GRACE_MS, TimeUnit.MILLISECONDS)) {
                return pending.reply;
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        return REPLY_NOT_READY;
    }

    // ------------------------------------------------------------------
    // 协议编解码（包内自测直接覆盖）
    // ------------------------------------------------------------------

    /** 解析接收者 CSV；任何格式错误抛 {@link IllegalArgumentException}。 */
    static List<ChatDispatcher.Recipient> parseRecipients(final String csv) {
        if (csv == null || csv.isEmpty()) {
            return Collections.emptyList();
        }
        final List<ChatDispatcher.Recipient> out = new ArrayList<ChatDispatcher.Recipient>();
        for (final String item : csv.split(";", -1)) {
            if (item.isEmpty()) {
                continue;
            }
            final int colon = item.indexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("bad recipient item: " + item);
            }
            final long id = Long.parseLong(item.substring(0, colon));
            final String name = item.substring(colon + 1);
            out.add(new ChatDispatcher.Recipient(id, name));
        }
        return out;
    }

    /** 把派发结果编码成协议串。 */
    static String encode(final ChatDispatcher.Outcome outcome,
                         final List<ChatDispatcher.Recipient> recipients) {
        if (outcome == null || outcome.cancelled) {
            return REPLY_CANCELLED;
        }
        final String maskHex = Long.toHexString(outcome.mask);
        if (!outcome.perRecipient) {
            return REPLY_BROADCAST + ":" + maskHex + ":" + outcome.uniformLine;
        }
        final StringBuilder sb = new StringBuilder();
        sb.append(REPLY_BROADCAST_PER_VIEWER).append(':').append(maskHex).append(':');
        boolean firstRecord = true;
        for (int i = 0; i < recipients.size(); i++) {
            final String text = outcome.perRecipientLines.get(recipients.get(i).id);
            if (text == null) {
                continue; // 该接收者已被移除（掩码对应位为 0）
            }
            if (!firstRecord) {
                sb.append(';');
            }
            firstRecord = false;
            sb.append(i).append(':').append(escapeField(text));
        }
        return sb.toString();
    }

    /** 协议字段转义（仅用于 {@code "4:"} 的逐接收者文本）。 */
    static String escapeField(final String text) {
        if (text == null) {
            return "";
        }
        final StringBuilder sb = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            switch (c) {
                case '%':
                    sb.append("%25");
                    break;
                case ';':
                    sb.append("%3B");
                    break;
                case ':':
                    sb.append("%3A");
                    break;
                case '\n':
                    sb.append("%0A");
                    break;
                case '\r':
                    sb.append("%0D");
                    break;
                default:
                    sb.append(c);
                    break;
            }
        }
        return sb.toString();
    }

    /** 诊断：是否已有插件管理器（即 Bootstrap.start 已完成）。 */
    public static boolean isReady() {
        return BukkitBridge.pluginManager() != null;
    }

    private static volatile boolean warned = false;

    private static void logOnce(final String message) {
        if (!warned) {
            warned = true;
            System.out.println(message);
        }
    }

    private static String describe(final Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        final String msg = cur.getMessage();
        return (msg != null && !msg.isEmpty()) ? msg : cur.getClass().getName();
    }
}
