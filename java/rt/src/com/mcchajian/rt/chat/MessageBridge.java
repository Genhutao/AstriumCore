package com.mcchajian.rt.chat;

import java.util.concurrent.atomic.AtomicLong;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import com.mcchajian.rt.NativeBridge;

/**
 * <b>Java → 客户端 消息投递桥</b>（P1-05 核心）。
 *
 * <p>把 {@link MessageWire} 编码好的 774 clientbound PLAY payload 交给 native 直通
 * （{@link NativeBridge#sendPlayPacket}），native 只做「加帧 + 写到连接」：
 * <pre>
 *   插件 player.sendMessage(...) / Bukkit.broadcastMessage(...)
 *     → McPlayer.sendMessage(...)                    （Bukkit/Adventure 语义）
 *       → MessageWire.*（Component → 774 NBT payload，字节级实测冻结）
 *         → MessageBridge.send(packetId, payload)    （能力探测 + 诊断 + 错误上报）
 *           → NativeBridge.sendPlayPacket(0, id, payload)   （1 次 JNI）
 *             → C++ play_send_encoded_packet()       （加帧 + 逐连接写 socket）
 * </pre>
 *
 * <h2>target 语义（为什么 v1 一律 0 = 广播）</h2>
 * 本运行时 Java 侧只有<b>一个</b>合成玩家句柄（{@code McPlayer}，见
 * {@code McServer#getOnlinePlayers()}），它没有 per-connection 身份（L-P2-04 遗留：
 * 单 Java 玩家 ↔ 多网络连接共享）。因此 Bukkit 语义里的"这个玩家" = 当前逻辑在线
 * 玩家 = 所有 PLAY 连接：{@code target=0} 广播与 {@code getOnlinePlayers()} 的语义
 * 自洽。等 L-P2-04 把 {@code McPlayer} 池化并绑定 {@code PlaySlot::entity_id} 后，
 * 只需把本类的 target 从 0 换成真实 entityId，上层 API 不变（{@link #sendTo} 已就绪）。
 *
 * <h2>线程</h2>
 * 单向异步：不做请求/应答、不等 tick（与 {@link ChatBridge} 的"连接线程阻塞等
 * tick 线程派发"完全不同）。可从 tick 线程/异步线程调用；native 侧逐连接
 * {@code write_mutex} → 帧边界安全。返回值 = 实际写出的连接数（0 = 当前无客户端，
 * 属正常状态，不是错误）。
 *
 * <h2>未接线 / 失败语义（不伪造）</h2>
 * <ul>
 *   <li>宿主未绑定 {@code sendPlayPacket} → 首次调用捕获 {@link UnsatisfiedLinkError}
 *       并<b>明确报错一次</b>（{@code [chat] ... NOT WIRED}），返回 {@code -1}，绝不假装送达；</li>
 *   <li>编码不支持的组件（见 {@link MessageWire} 类注释）→ {@link UnsupportedOperationException}
 *       原样上抛（带具体组件类型）；</li>
 *   <li>成功且无客户端（返回 0）→ 静默（这是正常状态；DEBUG 模式下打诊断行）。</li>
 * </ul>
 *
 * <h2>诊断开关（默认全关，保证默认输出逐字不变）</h2>
 * <ul>
 *   <li>{@code -Dmcchajian.chatStats=true}：累计 {@link #packetsSent()}/{@link #connectionsWritten()}/{@link #dropsNotWired()}；</li>
 *   <li>{@code -Dmcchajian.chatDebug=true}（或环境变量 {@code MCCHAJIAN_CHAT_DEBUG=1}）：
 *       每条消息打印 {@code [chat] <packet> -> <n> conn(s) <json>}。</li>
 * </ul>
 */
public final class MessageBridge {

    /** 能力探测：未探测。 */
    private static final int CAP_UNKNOWN = 0;
    /** 能力探测：已绑定。 */
    private static final int CAP_WIRED = 1;
    /** 能力探测：宿主未绑定（老宿主）。 */
    private static final int CAP_MISSING = 2;

    /** 探测用空 payload：native 侧 {@code payload_len == 0} 直接返回 0（不写任何帧）。 */
    private static final byte[] PROBE_PAYLOAD = new byte[0];

    /** 默认 target：0 = 所有 PLAY 连接（v1 语义，见类注释）。 */
    public static final int TARGET_ALL = 0;

    private static volatile int capability = CAP_UNKNOWN;

    /** 统计开关（默认关：热路径 0 原子操作）。 */
    private static final boolean STATS =
            Boolean.parseBoolean(System.getProperty("mcchajian.chatStats", "false"));
    /** 调试日志开关（默认关：默认输出逐字不变）。 */
    private static final boolean DEBUG = debugRequested();

    private static final AtomicLong PACKETS_SENT = new AtomicLong();
    private static final AtomicLong CONNECTIONS_WRITTEN = new AtomicLong();
    private static final AtomicLong DROPS_NOT_WIRED = new AtomicLong();

    private static volatile boolean warnedNotWired;
    private static volatile boolean warnedNativeError;

    private MessageBridge() {
    }

    // ==================================================================
    // 能力 / 诊断
    // ==================================================================

    /**
     * native 发包通道是否可用（首次调用做一次 JNI 探测，之后读缓存）。
     *
     * <p>探测方式：调用 {@code sendPlayPacket(0, 0x77, new byte[0])} —— payload 为空
     * 时 native 直接返回 0、不写任何帧，因此探测本身无副作用。
     */
    public static boolean wired() {
        final int cached = capability;
        if (cached == CAP_WIRED) {
            return true;
        }
        if (cached == CAP_MISSING) {
            return false;
        }
        synchronized (MessageBridge.class) {
            if (capability == CAP_WIRED) {
                return true;
            }
            if (capability == CAP_MISSING) {
                return false;
            }
            try {
                NativeBridge.sendPlayPacket(TARGET_ALL, MessageWire.PACKET_SYSTEM_CHAT, PROBE_PAYLOAD);
                capability = CAP_WIRED;
                return true;
            } catch (UnsatisfiedLinkError notWired) {
                capability = CAP_MISSING;
                logNotWiredOnce(notWired);
                return false;
            }
        }
    }

    /** 已发出的包数（仅 {@code -Dmcchajian.chatStats=true} 时累计）。 */
    public static long packetsSent() {
        return PACKETS_SENT.get();
    }

    /** 已写出成功的连接次数（一个包发给 N 个连接记 N；仅 stats 开时累计）。 */
    public static long connectionsWritten() {
        return CONNECTIONS_WRITTEN.get();
    }

    /** 未接线导致的丢弃数（仅 stats 开时累计）。 */
    public static long dropsNotWired() {
        return DROPS_NOT_WIRED.get();
    }

    /** 诊断用："{@code wired}" / "{@code NOT-WIRED}" / "{@code unknown}"。 */
    public static String capabilityText() {
        switch (capability) {
            case CAP_WIRED:
                return "wired";
            case CAP_MISSING:
                return "NOT-WIRED";
            default:
                return "unknown";
        }
    }

    // ==================================================================
    // 高层投递 API（McPlayer / Bukkit 广播复用）
    // ==================================================================

    /**
     * 聊天栏消息（纯文本，按字面发送；不解析 {@code §}）。
     *
     * @return 实际写出连接数；{@code -1} = 未接线（已明确报错）
     */
    public static int sendSystemChat(final String plainText) {
        return send(MessageWire.PACKET_SYSTEM_CHAT, MessageWire.systemChatPlain(plainText, false));
    }

    /**
     * 聊天栏消息（{@link Component}；样式/extra 经 {@link MessageWire} 编码）。
     *
     * @return 实际写出连接数；{@code -1} = 未接线
     * @throws UnsupportedOperationException 组件含 v1 不支持的样式/内容
     */
    public static int sendSystemChat(final Component component) {
        return sendSystemChat(component, false);
    }

    /**
     * System Chat：{@code overlay=true} 即客户端动作栏（与玩家聊天栏同一包）。
     *
     * <p>动作栏有独立包 {@link #sendActionBar(Component)}（0x55，会替换而不是叠加）；
     * 本方法保留给"overlay 语义的 system chat"这一协议能力。
     */
    public static int sendSystemChat(final Component component, final boolean overlay) {
        return send(MessageWire.PACKET_SYSTEM_CHAT, MessageWire.systemChat(component, overlay));
    }

    /** 标题（Set Title Text 0x70）。 */
    public static int sendTitle(final Component title) {
        return send(MessageWire.PACKET_SET_TITLE_TEXT, MessageWire.componentNbt(title));
    }

    /** 副标题（Set Subtitle Text 0x6E）。 */
    public static int sendSubtitle(final Component subtitle) {
        return send(MessageWire.PACKET_SET_SUBTITLE_TEXT, MessageWire.componentNbt(subtitle));
    }

    /** 动作栏（Set Action Bar Text 0x55）。 */
    public static int sendActionBar(final Component actionBar) {
        return send(MessageWire.PACKET_SET_ACTION_BAR_TEXT, MessageWire.componentNbt(actionBar));
    }

    /** 标题淡入/停留/淡出（Set Titles Animation 0x71；单位 tick）。 */
    public static int sendTitlesAnimation(final int fadeInTicks, final int stayTicks,
                                          final int fadeOutTicks) {
        return send(MessageWire.PACKET_SET_TITLES_ANIMATION,
                MessageWire.titlesAnimation(fadeInTicks, stayTicks, fadeOutTicks));
    }

    /** 清除标题（Clear Titles 0x0E；{@code resetTimes} 同时恢复默认时长）。 */
    public static int clearTitles(final boolean resetTimes) {
        return send(MessageWire.PACKET_CLEAR_TITLES, MessageWire.clearTitles(resetTimes));
    }

    /** PlayerList 头/尾（Tab List 0x78；header+footer 一次发）。 */
    public static int sendTabList(final Component header, final Component footer) {
        return send(MessageWire.PACKET_TAB_LIST, MessageWire.tabList(header, footer));
    }

    // ==================================================================
    // 指定连接投递（L-P2-04 就绪后可直接使用；v1 上层 API 不用）
    // ==================================================================

    /**
     * 只发给 {@code PlaySlot::entity_id == entityId} 的连接。
     *
     * <p>v1 上层不用：Java 侧 {@code McPlayer} 尚无真实 per-connection 身份
     * （见类注释）。保留公开 API 以免 L-P2-04 就绪后改签名。
     */
    public static int sendTo(final long entityId, final int packetId, final byte[] payload) {
        return send((entityId > 0L) ? (int) Math.min(entityId, Integer.MAX_VALUE) : TARGET_ALL,
                packetId, payload);
    }

    // ==================================================================
    // 常用 Component 构造（Bukkit 语义降级/升级的唯一入口）
    // ==================================================================

    /**
     * {@code §} legacy 颜色码 → Component（{@link LegacyComponentSerializer#legacySection()}）。
     *
     * <p>对应 Bukkit {@code sendMessage(String)} / {@code sendTitle(String,String)} /
     * {@code sendActionBar(String)} 的既有语义（{@code §a} 等被视为格式码）。
     */
    public static Component legacyComponent(final String message) {
        return LegacyComponentSerializer.legacySection().deserialize(
                (message != null) ? message : "");
    }

    /**
     * 自定义格式字符（{@code alternateChar}）legacy → Component。
     *
     * <p>对应 Bukkit {@code sendActionBar(char alternateChar, String message)}。
     */
    public static Component legacyComponent(final char alternateChar, final String message) {
        return LegacyComponentSerializer.builder().character(alternateChar)
                .useUnusualXRepeatedCharacterHexFormat()
                .build()
                .deserialize((message != null) ? message : "");
    }

    /** MiniMessage 富文本 → Component（{@code sendRichMessage}）。 */
    public static Component miniMessage(final String message) {
        return MiniMessage.miniMessage().deserialize((message != null) ? message : "");
    }

    /** MiniMessage + TagResolver → Component（{@code sendRichMessage(String, TagResolver...)}）。 */
    public static Component miniMessage(final String message,
                                        final net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... resolvers) {
        return MiniMessage.miniMessage().deserialize((message != null) ? message : "", resolvers);
    }

    /**
     * 字符串是否含 legacy 格式字符（决定走"裸文本快路径"还是"legacy → Component"）。
     *
     * <p>Bukkit 语义：{@code sendMessage(String)} 的 {@code '§'} 是格式码，需要先转
     * Component；没有 {@code '§'} 时直接走裸 NBT 字面量快路径（字节与
     * {@code Component.literal(text)} 一致，但省掉 Component 构造/样式遍历）。
     */
    public static boolean hasLegacyFormatting(final String message) {
        return message != null && message.indexOf('\u00A7') >= 0;
    }

    // ==================================================================
    // 核心：一次投递
    // ==================================================================

    /**
     * 投递一个已编码 payload。
     *
     * @param packetId 774 PLAY clientbound 包 ID
     * @param payload  已编码包体（不含包 ID/长度）
     * @return 实际写出连接数（0 = 无客户端/连接已关）；{@code -1} = 未接线
     */
    public static int send(final int packetId, final byte[] payload) {
        return send(TARGET_ALL, packetId, payload);
    }

    private static int send(final int target, final int packetId, final byte[] payload) {
        // 快路径：一次 volatile 读；未探测时才进入同步探测（每个进程一次）。
        if (capability != CAP_WIRED && !wired()) {
            if (STATS) {
                DROPS_NOT_WIRED.incrementAndGet();
            }
            if (DEBUG) {
                debug("DROP not-wired packet=0x" + Integer.toHexString(packetId)
                        + " payload=" + payload.length + "B");
            }
            return -1;
        }
        final int written;
        try {
            written = NativeBridge.sendPlayPacket(target, packetId, payload);
        } catch (UnsatisfiedLinkError notWired) {
            capability = CAP_MISSING;
            logNotWiredOnce(notWired);
            if (STATS) {
                DROPS_NOT_WIRED.incrementAndGet();
            }
            return -1;
        }
        if (written < 0) {
            logNativeErrorOnce(packetId, written);
            return written;
        }
        if (STATS) {
            PACKETS_SENT.incrementAndGet();
            CONNECTIONS_WRITTEN.addAndGet(written);
        }
        if (DEBUG) {
            debug("send packet=0x" + Integer.toHexString(packetId) + " target=" + target
                    + " -> " + written + " conn(s), payload=" + payload.length + "B");
        }
        return written;
    }

    // ==================================================================
    // 日志（默认零输出；只在不变量被破坏时打 stderr）
    // ==================================================================

    private static boolean debugRequested() {
        if (Boolean.parseBoolean(System.getProperty("mcchajian.chatDebug", "false"))) {
            return true;
        }
        final String env = System.getenv("MCCHAJIAN_CHAT_DEBUG");
        return env != null && (env.trim().equals("1") || Boolean.parseBoolean(env.trim()));
    }

    private static void debug(final String message) {
        System.err.println("[chat] " + message);
    }

    /** 未接线：只报一次（既有"NOT WIRED 只记一次"惯例），且不静默。 */
    private static void logNotWiredOnce(final Throwable cause) {
        if (warnedNotWired) {
            return;
        }
        warnedNotWired = true;
        final String detail = (cause == null || cause.getMessage() == null)
                ? "NativeBridge.sendPlayPacket 未注册" : cause.getMessage();
        System.err.println("[chat] player messages NOT WIRED: " + detail
                + " —— 客户端消息未送达（不伪造送达）；需宿主绑定 NativeBridge.sendPlayPacket");
    }

    /** native 返回 -1（参数/编码错误）：只报一次，避免刷屏；不吞掉后续正常投递。 */
    private static void logNativeErrorOnce(final int packetId, final int code) {
        if (warnedNativeError) {
            return;
        }
        warnedNativeError = true;
        System.err.println("[chat] sendPlayPacket rejected packet=0x"
                + Integer.toHexString(packetId) + " code=" + code
                + "（native 侧参数校验失败；本条及后续消息可能未送达）");
    }

    /** 自测用：重置能力探测与统计（不影响宿主连接）。 */
    static void resetForTest() {
        capability = CAP_UNKNOWN;
        warnedNotWired = false;
        warnedNativeError = false;
        PACKETS_SENT.set(0L);
        CONNECTIONS_WRITTEN.set(0L);
        DROPS_NOT_WIRED.set(0L);
    }
}
