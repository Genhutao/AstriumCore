package com.mcchajian.rt.plugin;

import java.util.concurrent.atomic.AtomicLong;

import com.mcchajian.rt.chat.MessageBridge;

/**
 * <b>资源包投递桥</b>：把 {@link ResourcePackWire} 编好的 774 PLAY payload 交给已有的
 * Java → C++ 发包通道（{@link com.mcchajian.rt.NativeBridge#sendPlayPacket}）。
 *
 * <p>唯一性：能力探测 / 未接线告警 / 连接计数<b>全部复用</b>
 * {@link MessageBridge#send(int, byte[])}（P1-05 已实测的通道：首次探测 1 次 JNI，
 * 之后每次 1 次 JNI），本类不再重复实现——只加资源包自己的统计与诊断开关：
 * <ul>
 *   <li>{@code -Dmcchajian.respackStats=true}：累计 {@link #pushes()} /
 *       {@link #pops()} / {@link #packetsSent()} / {@link #connectionsWritten()}；</li>
 *   <li>{@code -Dmcchajian.respackDebug=true}（或 {@code MCCHAJIAN_RESPACK_DEBUG=1}）：
 *       每次发包打印 {@code [respack] op=push packet=0x4F -> n conn(s) payload=..B}。
 *       默认零输出（保证 {@code mcchajian_host.exe 40 --fast} 的 43 行默认输出逐字不变）。</li>
 * </ul>
 *
 * <p><b>target 语义</b>（C1 修复）：{@code Player#setResourcePack / addResourcePack /
 * removeResourcePacks} 是「只发给这个玩家」的语义（CraftPlayer.handlePushResourcePack =
 * 该玩家的 {@code ServerPlayer.connection.send}）→ {@link #sendPushTo}/{@link #sendPopTo}
 * 按 {@code PlaySlot::entity_id} 定向。{@code target=0}（广播）只保留给
 * {@code Server#setResourcePack} 的逐玩家循环之外的回退与合成回退玩家。
 *
 * <p><b>线程</b>：任意线程（native 侧逐连接 {@code write_mutex}，帧边界安全）。
 * 返回值 = 实际写出连接数（0 = 当前无客户端，属正常状态；-1 = 未接线，已明确报错）。
 */
public final class ResourcePackBridge {

    /** 统计开关（默认关：热路径 0 原子操作）。 */
    private static final boolean STATS =
            Boolean.parseBoolean(System.getProperty("mcchajian.respackStats", "false"));
    /** 调试开关（默认关：默认输出逐字不变）。 */
    private static final boolean DEBUG = debugRequested();

    private static final AtomicLong PUSHES = new AtomicLong();
    private static final AtomicLong POPS = new AtomicLong();
    private static final AtomicLong PACKETS_SENT = new AtomicLong();
    private static final AtomicLong CONNECTIONS_WRITTEN = new AtomicLong();
    private static final AtomicLong PACKETS_DROPPED = new AtomicLong();

    private static volatile boolean warnedNull;

    private ResourcePackBridge() {
    }

    // ==================================================================
    // 投递
    // ==================================================================

    /**
     * 下发 {@code resource_pack_push}（广播：Server 级/合成回退玩家）。
     *
     * @param payload 已编码 payload（非 null）
     * @return 实际写出连接数；-1 = 未接线/编码错误（已明确报错，不伪造送达）
     */
    public static int sendPush(final byte[] payload) {
        return send(ResourcePackWire.PACKET_RESOURCE_PACK_PUSH, payload, true, 0L);
    }

    /**
     * 只发给 {@code entityId} 这一个连接的 {@code resource_pack_push}
     * （C1：{@code Player#setResourcePack} 的 Bukkit 语义 = 只该玩家）。
     *
     * @param entityId {@code PlaySlot::entity_id}；{@code <= 0} = 广播（合成回退玩家）
     * @param payload  已编码 payload（非 null）
     */
    public static int sendPushTo(final long entityId, final byte[] payload) {
        return send(ResourcePackWire.PACKET_RESOURCE_PACK_PUSH, payload, true, entityId);
    }

    /**
     * 下发 {@code resource_pack_pop}（广播：Server 级/合成回退玩家）。
     *
     * @param payload 已编码 payload（非 null）
     * @return 实际写出连接数；-1 = 未接线/编码错误
     */
    public static int sendPop(final byte[] payload) {
        return send(ResourcePackWire.PACKET_RESOURCE_PACK_POP, payload, false, 0L);
    }

    /** 只发给 {@code entityId} 的 {@code resource_pack_pop}（C1：移除也只针对该玩家）。 */
    public static int sendPopTo(final long entityId, final byte[] payload) {
        return send(ResourcePackWire.PACKET_RESOURCE_PACK_POP, payload, false, entityId);
    }

    /**
     * 只发给 {@code entityId} 的连接（通用定向入口；{@code <= 0} = 广播）。
     */
    public static int sendTo(final long entityId, final int packetId, final byte[] payload) {
        return MessageBridge.sendTo(entityId, packetId, payload);
    }

    private static int send(final int packetId, final byte[] payload, final boolean push,
                            final long entityId) {
        if (payload == null) {
            warnNullOnce();
            return -1;
        }
        // C1：有真实连接身份 → 只写该连接；<= 0 = 合成回退玩家（无连接）→ 旧广播语义。
        final int written = (entityId > 0L)
                ? MessageBridge.sendTo(entityId, packetId, payload)
                : MessageBridge.send(packetId, payload);
        if (push) {
            if (STATS) {
                PUSHES.incrementAndGet();
            }
        } else if (STATS) {
            POPS.incrementAndGet();
        }
        if (STATS) {
            if (written > 0) {
                PACKETS_SENT.incrementAndGet();
                CONNECTIONS_WRITTEN.addAndGet(written);
            } else if (written < 0) {
                PACKETS_DROPPED.incrementAndGet();
            }
        }
        if (DEBUG) {
            System.err.println("[respack] op=" + (push ? "push" : "pop") + " packet=0x"
                    + Integer.toHexString(packetId) + " target=" + entityId
                    + " -> " + written + " conn(s) payload="
                    + payload.length + "B hex=" + ResourcePackWire.hex(payload));
        }
        return written;
    }

    // ==================================================================
    // 诊断
    // ==================================================================

    /** 发包通道是否可用（委托 {@link MessageBridge#wired()}，共享一次探测）。 */
    public static boolean wired() {
        return MessageBridge.wired();
    }

    /** native 发包通道原文（诊断用；不要每 tick 调）。 */
    public static String capabilityText() {
        return MessageBridge.capabilityText();
    }

    /** push 调用次数（仅 stats 开时累计）。 */
    public static long pushes() {
        return PUSHES.get();
    }

    /** pop 调用次数（仅 stats 开时累计）。 */
    public static long pops() {
        return POPS.get();
    }

    /** 成功写出到至少一个连接的包数（0 连接不计）。 */
    public static long packetsSent() {
        return PACKETS_SENT.get();
    }

    /** 写出连接次数（一个包发 N 连接记 N）。 */
    public static long connectionsWritten() {
        return CONNECTIONS_WRITTEN.get();
    }

    /** 未接线/编码失败导致丢弃的包数。 */
    public static long packetsDropped() {
        return PACKETS_DROPPED.get();
    }

    private static boolean debugRequested() {
        if (Boolean.parseBoolean(System.getProperty("mcchajian.respackDebug", "false"))) {
            return true;
        }
        final String env = System.getenv("MCCHAJIAN_RESPACK_DEBUG");
        return env != null && (env.trim().equals("1") || Boolean.parseBoolean(env.trim()));
    }

    private static void warnNullOnce() {
        if (warnedNull) {
            return;
        }
        warnedNull = true;
        System.err.println("[respack] payload == null：资源包未下发（编码器不应返回 null）");
    }

    /** 自测用：重置统计（不影响宿主连接）。 */
    static void resetStatsForTest() {
        PUSHES.set(0L);
        POPS.set(0L);
        PACKETS_SENT.set(0L);
        CONNECTIONS_WRITTEN.set(0L);
        PACKETS_DROPPED.set(0L);
        warnedNull = false;
    }
}
