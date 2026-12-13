package com.mcchajian.rt.scoreboard;

import java.util.UUID;

import net.kyori.adventure.text.Component;

import com.mcchajian.rt.chat.MessageWire;

/**
 * <b>Tab 列表显示名线缆编码器</b>：{@code Player#setPlayerListName(String)} →
 * 774 {@code clientbound/minecraft:player_info_update}（0x44）。
 *
 * <h2>为什么是 Player Info Update 而不是 Tab List</h2>
 * {@code 0x78 tab_list} 只有 header/footer（见 {@link MessageWire#tabList}）；单个玩家的
 * Tab 名是 {@code PlayerInfoUpdate} 的 {@code UPDATE_DISPLAY_NAME} 动作（vanilla
 * {@code ServerPlayer#setTabListName} → {@code ClientboundPlayerInfoUpdatePacket}）。
 *
 * <h2>payload 布局（反汇编 + 真实 codec 实测）</h2>
 * <pre>
 *   VarInt(actions bitset) + VarInt(count) + count × ( UUID + [按 action 顺序的字段] )
 *   actions 序数（{@code ClientboundPlayerInfoUpdatePacket$Action} 枚举）：
 *     ADD_PLAYER=0, INITIALIZE_CHAT=1, UPDATE_GAME_MODE=2, UPDATE_LISTED=3,
 *     UPDATE_LATENCY=4, UPDATE_DISPLAY_NAME=5, UPDATE_LIST_ORDER=6, UPDATE_HAT=7
 *   bitset = Σ 1&lt;&lt;ordinal（{@code writeEnumSet} = VarInt 位图；实测 UPDATE_DISPLAY_NAME
 *   → 0x20，UPDATE_LISTED → 0x08）
 *   UPDATE_DISPLAY_NAME 的单条目字段 = Optional&lt;Component&gt;（0x01 + NBT / 0x00 = 清空）
 * </pre>
 * 实测（{@code build/tmp/p108/p108.txt}）：
 * {@code 20 01 <uuid16> 01 08 00 0B "[VIP] Steve"}。
 *
 * <p><b>线程 / 分配</b>：纯函数、无状态、线程安全；一次精确分配。
 */
public final class PlayerInfoWire {

    /** {@code clientbound/minecraft:player_info_update}（774）。 */
    public static final int PACKET_PLAYER_INFO_UPDATE = 0x44;
    /** {@code clientbound/minecraft:player_info_remove}（774）。 */
    public static final int PACKET_PLAYER_INFO_REMOVE = 0x43;

    /** {@code Action.UPDATE_DISPLAY_NAME} 序数。 */
    public static final int ACTION_UPDATE_DISPLAY_NAME = 5;
    /** {@code Action.UPDATE_LISTED} 序数。 */
    public static final int ACTION_UPDATE_LISTED = 3;

    private PlayerInfoWire() {
    }

    /**
     * 单个玩家的 Tab 显示名（{@code UPDATE_DISPLAY_NAME}）。
     *
     * @param playerId 玩家 UUID（Tab 条目的 profileId）
     * @param displayName {@code null} = 清除自定义名（回落真实名字）
     */
    public static byte[] updateDisplayName(final UUID playerId, final Component displayName) {
        if (playerId == null) {
            throw new IllegalArgumentException("playerId == null");
        }
        final byte[] component = (displayName == null) ? null : MessageWire.componentNbt(displayName);
        final int size = MessageWire.varIntSize(1 << ACTION_UPDATE_DISPLAY_NAME) + 1 + 16
                + ((component == null) ? 1 : 1 + component.length);
        final byte[] out = new byte[size];
        int pos = MessageWire.writeVarInt(out, 0, 1 << ACTION_UPDATE_DISPLAY_NAME);
        out[pos++] = 1; // VarInt count = 1
        pos = writeUuid(out, pos, playerId);
        if (component == null) {
            out[pos] = 0;
            return out;
        }
        out[pos++] = 1;
        System.arraycopy(component, 0, out, pos, component.length);
        return out;
    }

    /** UUID → 16 字节大端（与 {@code FriendlyByteBuf.writeUUID} 同序）。 */
    static int writeUuid(final byte[] out, final int offset, final UUID id) {
        final long most = id.getMostSignificantBits();
        final long least = id.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) {
            out[offset + i] = (byte) (most >>> ((7 - i) * 8));
            out[offset + 8 + i] = (byte) (least >>> ((7 - i) * 8));
        }
        return offset + 16;
    }

    /**
     * 离线模式玩家 UUID（= vanilla/本仓 native 的 {@code mc_net_offline_uuid}）。
     *
     * <p>算法逐字一致：{@code UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(UTF_8))}
     * ——MD5 + 版本位 3 + RFC 4122 变体。证据：{@code native/src/net/login.cpp}
     * {@code mc_net_offline_uuid}（{@code kOfflinePrefix = "OfflinePlayer:"}，
     * {@code out[6]=(out[6]&0x0F)|0x30}，{@code out[8]=(out[8]&0x3F)|0x80}）。
     *
     * <p><b>为什么需要它</b>：C++ 侧 {@code player_info_update} 的 ADD_PLAYER 条目 UUID
     * 就是登录名的离线 UUID（{@code slot->uuid}）。Java 侧要发 UPDATE_DISPLAY_NAME
     * 命中同一个 Tab 条目，就必须算出同一 UUID。
     *
     * @throws IllegalArgumentException name 为空
     */
    public static UUID offlineUuid(final String name) {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("name 不能为空");
        }
        return UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
