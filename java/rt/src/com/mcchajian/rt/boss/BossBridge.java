package com.mcchajian.rt.boss;

import java.util.concurrent.atomic.AtomicLong;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.chat.MessageBridge;

/**
 * <b>BossBar 投递桥</b>：把 {@link BossWire} 编好的 0x09 payload 交给已有的 Java → C++
 * PLAY 发包通道（{@link com.mcchajian.rt.NativeBridge#sendPlayPacket}）。
 *
 * <p>唯一性：能力探测/未接线告警/连接计数<b>全部复用</b>
 * {@link MessageBridge#send(int, byte[])}（P1-05 已实测的通道，0 JNI 探测、1 次 JNI/包），
 * 本类不再重复实现——只加 BossBar 自己的统计与诊断开关：
 * <ul>
 *   <li>{@code -Dmcchajian.bossStats=true}：累计 {@link #barsCreated()} /
 *       {@link #packetsSent()} / {@link #connectionsWritten()}；</li>
 *   <li>{@code -Dmcchajian.bossDebug=true}（或 {@code MCCHAJIAN_BOSS_DEBUG=1}）：
 *       每次发包打印 {@code [boss] op=... payload=...B hex=...}（**默认零输出**，
 *       保证 {@code mcchajian_host.exe 40 --fast} 的 43 行默认输出逐字不变）。</li>
 * </ul>
 *
 * <p><b>target 语义</b>：与 {@link MessageBridge} 一致，v1 一律 {@code target=0}
 * （广播）。理由：Java 侧只有 1 个合成 {@code McPlayer} 句柄（无 per-connection 身份），
 * 「发给这个玩家」= 所有 PLAY 连接。等 L-P2-04 池化后只需在此换 target。
 *
 * <p><b>线程</b>：任意线程（native 侧逐连接 {@code write_mutex}，帧边界安全）。
 * 返回值 = 实际写出的连接数（0 = 当前无客户端，属正常状态；-1 = 未接线，已明确报错）。
 */
public final class BossBridge {

    /** 统计开关（默认关：热路径 0 原子操作）。 */
    private static final boolean STATS =
            Boolean.parseBoolean(System.getProperty("mcchajian.bossStats", "false"));
    /** 调试开关（默认关：默认输出逐字不变）。 */
    private static final boolean DEBUG = debugRequested();

    private static final AtomicLong BARS_CREATED = new AtomicLong();
    private static final AtomicLong PACKETS_SENT = new AtomicLong();
    private static final AtomicLong CONNECTIONS_WRITTEN = new AtomicLong();
    private static final AtomicLong PACKETS_DROPPED = new AtomicLong();

    private static volatile boolean warnedNull;

    private BossBridge() {
    }

    /** 发包（payload 已编码，广播给所有 PLAY 连接 = 旧的 v1 语义）。 */
    public static int send(final int operation, final byte[] payload) {
        return send(MessageBridge.TARGET_ALL, operation, payload);
    }

    /**
     * L-P2-04：<b>定向</b>发包到某一个真实连接。
     *
     * <p>BossBar 的可见性由「哪些玩家在本 bar 的玩家集合里」决定（Bukkit
     * {@code BossBar#addPlayer}）：发给所有连接会让 Bob 看到 Alice 的 BossBar。
     *
     * @param target {@code 0} = 广播（合成回退玩家/无 per-connection 身份时的旧语义）；
     *               {@code >0} = 只发给 {@code PlaySlot::entity_id == target} 的连接
     */
    public static int send(final int target, final int operation, final byte[] payload) {
        if (payload == null) {
            warnNullOnce();
            return -1;
        }
        final int written = (target > 0)
                ? MessageBridge.sendTo(target, BossWire.PACKET_BOSS_EVENT, payload)
                : MessageBridge.send(BossWire.PACKET_BOSS_EVENT, payload);
        if (STATS) {
            if (written > 0) {
                PACKETS_SENT.incrementAndGet();
                CONNECTIONS_WRITTEN.addAndGet(written);
            } else if (written < 0) {
                PACKETS_DROPPED.incrementAndGet();
            }
        }
        if (DEBUG) {
            System.err.println("[boss] op=" + operation + " packet=0x09 -> " + written
                    + " conn(s) payload=" + payload.length + "B hex=" + BossWire.hex(payload));
        }
        return written;
    }

    /** 创建计数（{@code Server.createBossBar} 调用一次 +1；仅 stats 开时累计）。 */
    static void noteCreated() {
        if (STATS) {
            BARS_CREATED.incrementAndGet();
        }
    }

    /** 已创建的 BossBar 数（仅 {@code -Dmcchajian.bossStats=true} 时有效）。 */
    public static long barsCreated() {
        return BARS_CREATED.get();
    }

    /** 统计/诊断开关（{@code -Dmcchajian.bossStats=true}；默认关，默认输出不变）。 */
    public static boolean statsEnabled() {
        return STATS;
    }

    /** 已成功发出的 BossBar 包数。 */
    public static long packetsSent() {
        return PACKETS_SENT.get();
    }

    /** 已写出成功的连接次数（一个包发 N 连接记 N）。 */
    public static long connectionsWritten() {
        return CONNECTIONS_WRITTEN.get();
    }

    /** 未接线/编码失败导致丢弃的包数。 */
    public static long packetsDropped() {
        return PACKETS_DROPPED.get();
    }

    /** 发包通道是否可用（委托 {@link MessageBridge#wired()}，共享一次探测）。 */
    public static boolean wired() {
        return MessageBridge.wired();
    }

    /** native 发包通道原文（诊断用；不要每 tick 调）。 */
    public static String capabilityText() {
        return MessageBridge.capabilityText();
    }

    private static boolean debugRequested() {
        if (Boolean.parseBoolean(System.getProperty("mcchajian.bossDebug", "false"))) {
            return true;
        }
        final String env = System.getenv("MCCHAJIAN_BOSS_DEBUG");
        return env != null && (env.trim().equals("1") || Boolean.parseBoolean(env.trim()));
    }

    /** payload=null 属编程错误（不静默）：只报一次，避免刷屏。 */
    private static void warnNullOnce() {
        if (warnedNull) {
            return;
        }
        warnedNull = true;
        System.err.println("[boss] payload == null：BossBar 包未发送（编码器不应返回 null）");
    }

    /** 自测用：重置统计（不影响宿主连接）。 */
    static void resetStatsForTest() {
        BARS_CREATED.set(0L);
        PACKETS_SENT.set(0L);
        CONNECTIONS_WRITTEN.set(0L);
        PACKETS_DROPPED.set(0L);
        warnedNull = false;
    }

    /** 自测用：直通 native（绕过 MessageBridge 的统计，测"纯 JNI + native 加帧"下限）。 */
    static int sendRaw(final int packetId, final byte[] payload) {
        return NativeBridge.sendPlayPacket(0, packetId, payload);
    }
}
