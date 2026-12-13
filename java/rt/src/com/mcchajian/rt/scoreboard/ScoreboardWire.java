package com.mcchajian.rt.scoreboard;

import java.util.Collection;

import net.kyori.adventure.text.Component;

import com.mcchajian.rt.chat.MessageWire;

/**
 * <b>计分板线缆编码器</b>：Bukkit {@code Scoreboard}/{@code Objective}/{@code Team}/{@code Score}
 * 语义 → 774 clientbound PLAY payload。<b>不加帧、不发包</b>（发送见 {@link ScoreboardBridge}）。
 *
 * <h2>包 ID / payload 布局（反汇编 + 真实 codec 实测，不是按记忆猜的）</h2>
 * 真值来源：{@code _testserver/versions/1.21.11/paper-1.21.11.jar}（Mojang 映射，
 * protocol=774）；包 ID 来自 {@code GameProtocols.details().listPackets}，payload 来自真实
 * {@code STREAM_CODEC} 编码 + 同 codec 回读（零剩余字节），记录见
 * {@code build/tmp/p108/p108.txt}。
 * <pre>
 *   0x68 set_objective        String(name) + u8(method 0=add/1=remove/2=change)
 *                             + [method 0/2] Component NBT(displayName)
 *                               + VarInt(renderType 0=INTEGER/1=HEARTS) + u8(0 = 无 numberFormat)
 *   0x60 set_display_objective VarInt(slot ordinal) + String(objectiveName)
 *                             slot: 0=LIST 1=SIDEBAR 2=BELOW_NAME 3..18=TEAM_BLACK..TEAM_WHITE
 *   0x6C set_score            String(owner) + String(objectiveName) + VarInt(score)
 *                             + u8(0 = 无 display Component) + u8(0 = 无 numberFormat)
 *   0x4D reset_score          String(owner) + Optional&lt;String&gt;(objectiveName)  [0x00=全清]
 *   0x6B set_player_team      String(name) + u8(method 0=add/1=remove/2=modify/3=join/4=leave)
 *                             + [method 0/2] Parameters{ Component NBT(displayName),
 *                                 u8(options bit0=friendlyFire bit1=seeFriendlyInvisibles),
 *                                 VarInt(nametagVisibility 0..3), VarInt(collisionRule 0..3),
 *                                 VarInt(color ChatFormatting ordinal), Component NBT(prefix),
 *                                 Component NBT(suffix) }
 *                             + [method 0/3/4] VarInt(count) + count × String(entry)
 * </pre>
 * 与 Java 侧 {@code MessageWire} 的分工：所有 {@code Component NBT} 一律走
 * {@link MessageWire#componentNbt(Component)}（774 NBT 的唯一真源）；
 * 包级 String/VarInt 走 {@link MessageWire#writeUtf8}/{@link MessageWire#writeVarInt}。
 *
 * <p><b>字符串上限</b>：与 CraftScoreboard 一致用 32767 字符（实测该版本
 * {@code writeUtf} 长度前缀是 VarInt）；超过抛 {@link IllegalArgumentException}（不截断）。
 *
 * <p><b>线程 / 分配</b>：纯函数、无状态、线程安全；按元素精确算长 + 一次分配。
 */
public final class ScoreboardWire {

    /** {@code clientbound/minecraft:set_objective}（774）。 */
    public static final int PACKET_SET_OBJECTIVE = 0x68;
    /** {@code clientbound/minecraft:set_display_objective}（774）。 */
    public static final int PACKET_SET_DISPLAY_OBJECTIVE = 0x60;
    /** {@code clientbound/minecraft:set_score}（774）。 */
    public static final int PACKET_SET_SCORE = 0x6C;
    /** {@code clientbound/minecraft:reset_score}（774）。 */
    public static final int PACKET_RESET_SCORE = 0x4D;
    /** {@code clientbound/minecraft:set_player_team}（774）。 */
    public static final int PACKET_SET_PLAYER_TEAM = 0x6B;

    /** objective method（vanilla {@code ClientboundSetObjectivePacket.METHOD_*}）。 */
    public static final int OBJECTIVE_ADD = 0;
    public static final int OBJECTIVE_REMOVE = 1;
    public static final int OBJECTIVE_CHANGE = 2;

    /** team method（vanilla {@code ClientboundSetPlayerTeamPacket} 的 method 0..4）。 */
    public static final int TEAM_METHOD_ADD = 0;
    public static final int TEAM_METHOD_REMOVE = 1;
    public static final int TEAM_METHOD_MODIFY = 2;
    public static final int TEAM_METHOD_JOIN = 3;
    public static final int TEAM_METHOD_LEAVE = 4;

    /** vanilla 字符串长度上限（CraftScoreboard/Team 的 {@code sipush 32767} 校验）。 */
    public static final int MAX_STRING_CHARS = 32767;
    /** 线缆 String 的 UTF-8 字节上限（协议 {@code readUtf} 默认值）。 */
    public static final int MAX_STRING_BYTES = MessageWire.MAX_PACKET_STRING_BYTES;

    private ScoreboardWire() {
    }

    // ==================================================================
    // 0x68 set_objective
    // ==================================================================

    /** ADD/CHANGE：name + method + Component NBT + VarInt(renderType) + u8(0 = 无 numberFormat)。 */
    public static byte[] objective(final String name, final int method, final Component displayName,
                                   final int renderTypeOrdinal) {
        checkName(name, "objective");
        final byte[] display = MessageWire.componentNbt(displayName);
        final int nameBytes = MessageWire.utf8Size(name);
        final int size = MessageWire.varIntSize(nameBytes) + nameBytes + 1
                + display.length + MessageWire.varIntSize(renderTypeOrdinal) + 1;
        final byte[] out = new byte[size];
        int pos = MessageWire.writeUtf8(out, 0, name, MAX_STRING_BYTES);
        out[pos++] = (byte) method;
        System.arraycopy(display, 0, out, pos, display.length);
        pos += display.length;
        pos = MessageWire.writeVarInt(out, pos, renderTypeOrdinal);
        out[pos] = 0; // Optional NumberFormat.empty（paper 的 NumberFormat 子系统未实现 → 不伪造）
        return out;
    }

    /** REMOVE：name + method(1)。 */
    public static byte[] objectiveRemove(final String name) {
        checkName(name, "objective");
        final int nameBytes = MessageWire.utf8Size(name);
        final byte[] out = new byte[MessageWire.varIntSize(nameBytes) + nameBytes + 1];
        final int pos = MessageWire.writeUtf8(out, 0, name, MAX_STRING_BYTES);
        out[pos] = (byte) OBJECTIVE_REMOVE;
        return out;
    }

    // ==================================================================
    // 0x60 set_display_objective
    // ==================================================================

    /** slot + objectiveName（{@code objectiveName == null} = 清槽，vanilla 用空串）。 */
    public static byte[] displayObjective(final int slotOrdinal, final String objectiveName) {
        final String name = (objectiveName != null) ? objectiveName : "";
        checkName(name, "objective");
        final int nameBytes = MessageWire.utf8Size(name);
        final byte[] out = new byte[MessageWire.varIntSize(slotOrdinal) + MessageWire.varIntSize(nameBytes)
                + nameBytes];
        int pos = MessageWire.writeVarInt(out, 0, slotOrdinal);
        pos = MessageWire.writeUtf8(out, pos, name, MAX_STRING_BYTES);
        return out;
    }

    // ==================================================================
    // 0x6C set_score / 0x4D reset_score
    // ==================================================================

    /**
     * owner + objective + VarInt(score) + Optional&lt;Component&gt;(customName)
     * + u8(0 = 无 numberFormat)。
     *
     * @param customName 分数自定义显示文本（{@code null} = 不显示自定义名，客户端显示数字）
     */
    public static byte[] score(final String owner, final String objectiveName, final int value,
                               final Component customName) {
        checkEntry(owner);
        checkName(objectiveName, "objective");
        final byte[] display = (customName == null) ? null : MessageWire.componentNbt(customName);
        final int ownerBytes = MessageWire.utf8Size(owner);
        final int objectiveBytes = MessageWire.utf8Size(objectiveName);
        final int size = MessageWire.varIntSize(ownerBytes) + ownerBytes
                + MessageWire.varIntSize(objectiveBytes) + objectiveBytes
                + MessageWire.varIntSize(value)
                + ((display == null) ? 1 : 1 + display.length)
                + 1;
        final byte[] out = new byte[size];
        int pos = MessageWire.writeUtf8(out, 0, owner, MAX_STRING_BYTES);
        pos = MessageWire.writeUtf8(out, pos, objectiveName, MAX_STRING_BYTES);
        pos = MessageWire.writeVarInt(out, pos, value);
        if (display == null) {
            out[pos++] = 0; // Optional<Component>.empty
        } else {
            out[pos++] = 1;
            System.arraycopy(display, 0, out, pos, display.length);
            pos += display.length;
        }
        out[pos] = 0;   // Optional<NumberFormat>.empty
        return out;
    }

    /** owner + Optional objectiveName（{@code null} = 清该 owner 的所有分数）。 */
    public static byte[] resetScore(final String owner, final String objectiveName) {
        checkEntry(owner);
        final int ownerBytes = MessageWire.utf8Size(owner);
        if (objectiveName == null) {
            final byte[] out = new byte[MessageWire.varIntSize(ownerBytes) + ownerBytes + 1];
            final int pos = MessageWire.writeUtf8(out, 0, owner, MAX_STRING_BYTES);
            out[pos] = 0;
            return out;
        }
        checkName(objectiveName, "objective");
        final int objectiveBytes = MessageWire.utf8Size(objectiveName);
        final byte[] out = new byte[MessageWire.varIntSize(ownerBytes) + ownerBytes + 1
                + MessageWire.varIntSize(objectiveBytes) + objectiveBytes];
        int pos = MessageWire.writeUtf8(out, 0, owner, MAX_STRING_BYTES);
        out[pos++] = 1; // Optional 存在
        pos = MessageWire.writeUtf8(out, pos, objectiveName, MAX_STRING_BYTES);
        return out;
    }

    // ==================================================================
    // 0x6B set_player_team
    // ==================================================================

    /** ADD 或 MODIFY：name + method + Parameters + (ADD 时)空成员表。 */
    public static byte[] teamUpsert(final String teamName, final boolean add,
                                    final TeamParameters parameters) {
        checkName(teamName, "team");
        if (parameters == null) {
            throw new IllegalArgumentException("parameters == null");
        }
        final byte[] display = MessageWire.componentNbt(parameters.displayName);
        final byte[] prefix = MessageWire.componentNbt(parameters.prefix);
        final byte[] suffix = MessageWire.componentNbt(parameters.suffix);
        final int nameBytes = MessageWire.utf8Size(teamName);
        final int size = MessageWire.varIntSize(nameBytes) + nameBytes + 1
                + display.length + 1
                + MessageWire.varIntSize(parameters.nametagVisibilityOrdinal)
                + MessageWire.varIntSize(parameters.collisionRuleOrdinal)
                + MessageWire.varIntSize(parameters.colorOrdinal)
                + prefix.length + suffix.length
                + (add ? 1 : 0); // ADD 必须带（空）成员表
        final byte[] out = new byte[size];
        int pos = MessageWire.writeUtf8(out, 0, teamName, MAX_STRING_BYTES);
        out[pos++] = (byte) (add ? TEAM_METHOD_ADD : TEAM_METHOD_MODIFY);
        System.arraycopy(display, 0, out, pos, display.length);
        pos += display.length;
        out[pos++] = (byte) parameters.optionsBits;
        pos = MessageWire.writeVarInt(out, pos, parameters.nametagVisibilityOrdinal);
        pos = MessageWire.writeVarInt(out, pos, parameters.collisionRuleOrdinal);
        pos = MessageWire.writeVarInt(out, pos, parameters.colorOrdinal);
        System.arraycopy(prefix, 0, out, pos, prefix.length);
        pos += prefix.length;
        System.arraycopy(suffix, 0, out, pos, suffix.length);
        pos += suffix.length;
        if (add) {
            out[pos] = 0; // VarInt count = 0
        }
        return out;
    }

    /** REMOVE：name + method(1)。 */
    public static byte[] teamRemove(final String teamName) {
        checkName(teamName, "team");
        final int nameBytes = MessageWire.utf8Size(teamName);
        final byte[] out = new byte[MessageWire.varIntSize(nameBytes) + nameBytes + 1];
        final int pos = MessageWire.writeUtf8(out, 0, teamName, MAX_STRING_BYTES);
        out[pos] = (byte) TEAM_METHOD_REMOVE;
        return out;
    }

    /** JOIN/LEAVE：name + method + VarInt(count) + count × String(entry)。 */
    public static byte[] teamEntries(final String teamName, final boolean join,
                                     final Collection<String> entries) {
        checkName(teamName, "team");
        if (entries == null) {
            throw new IllegalArgumentException("entries == null");
        }
        final int nameBytes = MessageWire.utf8Size(teamName);
        final int count = entries.size();
        int entryBytes = 0;
        for (final String entry : entries) {
            checkEntry(entry);
            entryBytes += MessageWire.varIntSize(MessageWire.utf8Size(entry))
                    + MessageWire.utf8Size(entry);
        }
        final byte[] out = new byte[MessageWire.varIntSize(nameBytes) + nameBytes + 1
                + MessageWire.varIntSize(count) + entryBytes];
        int pos = MessageWire.writeUtf8(out, 0, teamName, MAX_STRING_BYTES);
        out[pos++] = (byte) (join ? TEAM_METHOD_JOIN : TEAM_METHOD_LEAVE);
        pos = MessageWire.writeVarInt(out, pos, count);
        for (final String entry : entries) {
            pos = MessageWire.writeUtf8(out, pos, entry, MAX_STRING_BYTES);
        }
        return out;
    }

    // ==================================================================
    // 校验
    // ==================================================================

    static void checkName(final String name, final String what) {
        if (name == null) {
            throw new IllegalArgumentException(what + " name cannot be null");
        }
        if (name.length() > MAX_STRING_CHARS) {
            throw new IllegalArgumentException(
                    "The " + what + " name '" + name + "' is longer than the limit of "
                    + MAX_STRING_CHARS + " characters (" + name.length() + ")");
        }
    }

    static void checkEntry(final String entry) {
        if (entry == null) {
            throw new IllegalArgumentException("Entry cannot be null");
        }
        if (entry.length() > MAX_STRING_CHARS) {
            throw new IllegalArgumentException(
                    "Entry '" + entry + "' is longer than the limit of " + MAX_STRING_CHARS
                    + " characters (" + entry.length() + ")");
        }
    }

    // ==================================================================
    // 诊断
    // ==================================================================

    /** payload → 空格分隔大写十六进制（诊断/证据用）。 */
    public static String hex(final byte[] payload) {
        if (payload == null) {
            return "<null>";
        }
        final StringBuilder sb = new StringBuilder(payload.length * 3);
        for (int i = 0; i < payload.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            final int v = payload[i] & 0xFF;
            final int high = v >>> 4;
            final int low = v & 0xF;
            sb.append((char) (high < 10 ? '0' + high : 'A' + high - 10));
            sb.append((char) (low < 10 ? '0' + low : 'A' + low - 10));
        }
        return sb.toString();
    }
}
