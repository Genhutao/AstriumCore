package com.mcchajian.rt.scoreboard;

import java.util.concurrent.atomic.AtomicLong;

import com.mcchajian.rt.chat.MessageBridge;

/**
 * <b>计分板 / Player Info（Tab 名）投递桥</b>：payload → 已有 Java → C++ PLAY 发包通道。
 *
 * <p>通道复用 {@link MessageBridge#send(int, byte[])}（P1-05 已实测的 0-JNI 能力探测 +
 * 1 JNI/包；本类不复制探测/未接线告警逻辑，只加计分板自己的统计与诊断开关）。
 *
 * <p>target 语义（C2 修复）：{@code 0} = 广播（主计分板 / {@code Server} 级语义）；
 * {@code >0} = 只发给 {@code PlaySlot::entity_id == target} 的连接（每玩家计分板
 * {@code Player#setScoreboard} 的 CraftScoreboardManager.setPlayerBoard 语义 = 逐条
 * {@code ServerPlayer.connection.send}，不广播）。{@link #sendTo} 是等价的 long 便捷入口。
 *
 * <p><b>默认零输出</b>（保证 43 行默认输出逐字不变）：
 * {@code -Dmcchajian.scoreboardStats=true} 开统计，
 * {@code -Dmcchajian.scoreboardDebug=true}（或 {@code MCCHAJIAN_SCOREBOARD_DEBUG=1}）
 * 逐包打印 {@code [scoreboard]}。
 *
 * <p><b>线程</b>：任意线程（native 侧逐连接 {@code write_mutex}）。
 */
public final class ScoreboardBridge {

    private static final boolean STATS =
            Boolean.parseBoolean(System.getProperty("mcchajian.scoreboardStats", "false"));
    private static final boolean DEBUG = debugRequested();

    private static final AtomicLong PACKETS_SENT = new AtomicLong();
    private static final AtomicLong CONNECTIONS_WRITTEN = new AtomicLong();
    private static final AtomicLong PACKETS_DROPPED = new AtomicLong();

    private ScoreboardBridge() {
    }

    /** 发包（payload 已编码；广播给所有 PLAY 连接 = 旧的 v1 语义）。 */
    public static int send(final int packetId, final byte[] payload) {
        return send(com.mcchajian.rt.chat.MessageBridge.TARGET_ALL, packetId, payload);
    }

    /**
     * L-P2-04：<b>定向</b>发包到某一个真实连接。
     *
     * <p>玩家私有计分板/Tab 显示名（{@code player.setScoreboard} / Tab 名）只属于该
     * 玩家自己：发给所有连接会让 Bob 的客户端收到 Alice 的 sidebar/显示名。
     *
     * @param target {@code 0} = 广播（合成回退玩家/主计分板的旧语义）；
     *               {@code >0} = 只发给 {@code PlaySlot::entity_id == target} 的连接
     */
    public static int send(final int target, final int packetId, final byte[] payload) {
        if (payload == null) {
            return -1;
        }
        final int written = (target > 0)
                ? MessageBridge.sendTo(target, packetId, payload)
                : MessageBridge.send(packetId, payload);
        if (STATS) {
            if (written > 0) {
                PACKETS_SENT.incrementAndGet();
                CONNECTIONS_WRITTEN.addAndGet(written);
            } else if (written < 0) {
                PACKETS_DROPPED.incrementAndGet();
            }
        }
        if (DEBUG) {
            System.err.println("[scoreboard] packet=0x" + Integer.toHexString(packetId)
                    + " target=" + target + " -> " + written + " conn(s) payload="
                    + payload.length + "B hex=" + ScoreboardWire.hex(payload));
        }
        return written;
    }

    /** L-P2-04：只发给 {@code entityId} 这一个连接的便捷入口（{@code <=0} = 广播）。 */
    public static int sendTo(final long entityId, final int packetId, final byte[] payload) {
        final int target = (entityId > 0L)
                ? (int) Math.min(entityId, Integer.MAX_VALUE)
                : com.mcchajian.rt.chat.MessageBridge.TARGET_ALL;
        return send(target, packetId, payload);
    }

    /** 已成功发出的包数（仅 stats 开时累计）。 */
    public static long packetsSent() {
        return PACKETS_SENT.get();
    }

    /** 已写出成功的连接次数。 */
    public static long connectionsWritten() {
        return CONNECTIONS_WRITTEN.get();
    }

    /** 未接线/编码失败导致丢弃的包数。 */
    public static long packetsDropped() {
        return PACKETS_DROPPED.get();
    }

    /** 发包通道是否可用（委托共享探测）。 */
    public static boolean wired() {
        return MessageBridge.wired();
    }

    private static boolean debugRequested() {
        if (Boolean.parseBoolean(System.getProperty("mcchajian.scoreboardDebug", "false"))) {
            return true;
        }
        final String env = System.getenv("MCCHAJIAN_SCOREBOARD_DEBUG");
        return env != null && (env.trim().equals("1") || Boolean.parseBoolean(env.trim()));
    }

    /** 自测用：重置统计。 */
    static void resetStatsForTest() {
        PACKETS_SENT.set(0L);
        CONNECTIONS_WRITTEN.set(0L);
        PACKETS_DROPPED.set(0L);
    }
}
