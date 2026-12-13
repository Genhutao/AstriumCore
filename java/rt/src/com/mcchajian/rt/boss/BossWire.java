package com.mcchajian.rt.boss;

import java.util.UUID;

import net.kyori.adventure.text.Component;

import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;

import com.mcchajian.rt.chat.MessageWire;

/**
 * <b>BossBar 线缆编码器</b>：Bukkit {@code BossBar} 语义 → 774
 * {@code clientbound/minecraft:boss_event}（0x09）payload。<b>不改字节、不加帧</b>，
 * 由 {@link BossBridge} 交给 {@code NativeBridge.sendPlayPacket}。
 *
 * <h2>包 ID / payload 布局（反汇编 + 真实 codec 实测，不是按记忆猜的）</h2>
 * 真值来源：{@code _testserver/versions/1.21.11/paper-1.21.11.jar}（Mojang 映射，
 * protocol=774），记录见 {@code build/tmp/p108/p108.txt}：
 * <pre>
 *   javap -c ClientboundBossEventPacket#write（字节布局）
 *     UUID(id) + VarInt(operation ordinal) + operation payload
 *   javap -c ClientboundBossEventPacket$OperationType（ordinal 冻结）
 *     ADD=0, REMOVE=1, UPDATE_PROGRESS=2, UPDATE_NAME=3, UPDATE_STYLE=4, UPDATE_PROPERTIES=5
 *   Operation payload（各 Operation#write 反汇编）：
 *     ADD               = Component NBT(name) + float(progress) + VarInt(color) + VarInt(overlay) + u8(flags)
 *     REMOVE            = （空）
 *     UPDATE_PROGRESS   = float(progress)
 *     UPDATE_NAME       = Component NBT(name)
 *     UPDATE_STYLE      = VarInt(color) + VarInt(overlay)
 *     UPDATE_PROPERTIES = u8(flags)
 *   encodeProperties(boolean,boolean,boolean)：bit0=darken, bit1=playMusic, bit2=createFog
 * </pre>
 * 实测十六进制（{@code p108.txt} 的 "boss_event (0x09) payloads" 段）：
 * <pre>
 *   add(RED,PROGRESS,0.5,flags=0)   = &lt;uuid16&gt; 00 08 00 05 "Hello" 3F000000 02 00 00
 *   remove                          = &lt;uuid16&gt; 01
 *   update_progress(0.25)           = &lt;uuid16&gt; 02 3E800000
 *   update_name("Boss")             = &lt;uuid16&gt; 03 08 00 04 "Boss"
 *   update_style(GREEN,NOTCHED_6)   = &lt;uuid16&gt; 04 03 01
 *   update_properties(1,0,1)        = &lt;uuid16&gt; 05 05
 * </pre>
 * {@code BarColor} 枚举序数 = vanilla {@code BossEvent$BossBarColor} 序数
 * （PINK=0,BLUE=1,RED=2,GREEN=3,YELLOW=4,PURPLE=5,WHITE=6；两侧枚举顺序一致，见类注释）；
 * {@code BarStyle} 序数 = vanilla {@code BossEvent$BossBarOverlay} 序数
 * （SOLID=0,SEGMENTED_6=1,SEGMENTED_10=2,SEGMENTED_12=3,SEGMENTED_20=4）。
 *
 * <p><b>Component 编码</b>：复用 {@link MessageWire#componentNbt(Component)}（774 网络 NBT
 * 的唯一真源，含裸 TAG_String 压缩/样式/extra/translate）。本类不复制 NBT 逻辑。
 *
 * <p><b>线程 / 分配</strong>：纯函数、无状态、线程安全；每次调用按元素直接算出
 * 精确总长并只分配 1 个 {@code byte[]}（无扩容、无中间 copy）。
 */
public final class BossWire {

    /** {@code clientbound/minecraft:boss_event}（774）。 */
    public static final int PACKET_BOSS_EVENT = 0x09;

    /** 操作类型（vanilla {@code OperationType} 序数，反汇编冻结）。 */
    public static final int OP_ADD = 0;
    public static final int OP_REMOVE = 1;
    public static final int OP_UPDATE_PROGRESS = 2;
    public static final int OP_UPDATE_NAME = 3;
    public static final int OP_UPDATE_STYLE = 4;
    public static final int OP_UPDATE_PROPERTIES = 5;

    /** flags 位（vanilla {@code encodeProperties}）。 */
    public static final int FLAG_DARKEN_SKY = 1;
    public static final int FLAG_PLAY_BOSS_MUSIC = 2;
    public static final int FLAG_CREATE_FOG = 4;

    private BossWire() {
    }

    // ==================================================================
    // 编码
    // ==================================================================

    /** ADD：UUID + Component NBT + float progress + VarInt color + VarInt overlay + u8 flags。 */
    public static byte[] add(final UUID id, final Component title, final float progress,
                             final BarColor color, final BarStyle style, final int flags) {
        final byte[] name = MessageWire.componentNbt(title);
        final int size = 16 + 1 + name.length + 4 + 1 + 1 + 1;
        final byte[] out = new byte[size];
        writeUuid(out, 0, id);
        int pos = 16;
        out[pos++] = (byte) OP_ADD;
        System.arraycopy(name, 0, out, pos, name.length);
        pos += name.length;
        pos = writeFloat(out, pos, progress);
        out[pos++] = (byte) ordinalOf(color);
        out[pos++] = (byte) ordinalOf(style);
        out[pos++] = (byte) flags;
        return out;
    }

    /** REMOVE：UUID + VarInt op。 */
    public static byte[] remove(final UUID id) {
        final byte[] out = new byte[17];
        writeUuid(out, 0, id);
        out[16] = (byte) OP_REMOVE;
        return out;
    }

    /** UPDATE_PROGRESS：UUID + VarInt op + float progress。 */
    public static byte[] updateProgress(final UUID id, final float progress) {
        final byte[] out = new byte[21];
        writeUuid(out, 0, id);
        out[16] = (byte) OP_UPDATE_PROGRESS;
        writeFloat(out, 17, progress);
        return out;
    }

    /** UPDATE_NAME：UUID + VarInt op + Component NBT。 */
    public static byte[] updateName(final UUID id, final Component title) {
        final byte[] name = MessageWire.componentNbt(title);
        final byte[] out = new byte[16 + 1 + name.length];
        writeUuid(out, 0, id);
        out[16] = (byte) OP_UPDATE_NAME;
        System.arraycopy(name, 0, out, 17, name.length);
        return out;
    }

    /** UPDATE_STYLE：UUID + VarInt op + VarInt color + VarInt overlay。 */
    public static byte[] updateStyle(final UUID id, final BarColor color, final BarStyle style) {
        final byte[] out = new byte[19];
        writeUuid(out, 0, id);
        out[16] = (byte) OP_UPDATE_STYLE;
        out[17] = (byte) ordinalOf(color);
        out[18] = (byte) ordinalOf(style);
        return out;
    }

    /** UPDATE_PROPERTIES：UUID + VarInt op + u8 flags。 */
    public static byte[] updateProperties(final UUID id, final int flags) {
        final byte[] out = new byte[18];
        writeUuid(out, 0, id);
        out[16] = (byte) OP_UPDATE_PROPERTIES;
        out[17] = (byte) flags;
        return out;
    }

    // ==================================================================
    // 语义辅助：Bukkit 枚举 → 线缆序数 / flags
    // ==================================================================

    /** {@code BarFlag[] → flags 位}（null/含 null 元素按"未设置"忽略）。 */
    public static int flagsOf(final BarFlag... flags) {
        int bits = 0;
        if (flags == null) {
            return bits;
        }
        for (final BarFlag flag : flags) {
            if (flag != null) {
                bits |= flagBit(flag);
            }
        }
        return bits;
    }

    /** 单 flag → bits。 */
    public static int flagBit(final BarFlag flag) {
        if (flag == null) {
            return 0;
        }
        switch (flag) {
            case DARKEN_SKY:
                return FLAG_DARKEN_SKY;
            case PLAY_BOSS_MUSIC:
                return FLAG_PLAY_BOSS_MUSIC;
            case CREATE_FOG:
                return FLAG_CREATE_FOG;
            default:
                throw new IllegalArgumentException("BossWire: 未知 BarFlag " + flag);
        }
    }

    /**
     * {@code BarColor} 线缆序数。
     *
     * <p>与 vanilla {@code BossEvent$BossBarColor} 的枚举序数一致（CraftBossBar 的
     * {@code convertColor} 就是 {@code valueOf(name)}，无独立映射表）；这里显式写死
     * 而不是 {@code ordinal()}，避免 paper-api 枚举顺序变化时静默错位（顺序不符即抛错）。
     */
    public static int ordinalOf(final BarColor color) {
        if (color == null) {
            throw new IllegalArgumentException("BossWire: color == null（Bukkit 契约要求非 null）");
        }
        switch (color) {
            case PINK:
                return 0;
            case BLUE:
                return 1;
            case RED:
                return 2;
            case GREEN:
                return 3;
            case YELLOW:
                return 4;
            case PURPLE:
                return 5;
            case WHITE:
                return 6;
            default:
                throw new IllegalArgumentException("BossWire: 未知 BarColor " + color);
        }
    }

    /** {@code BarStyle} → vanilla {@code BossBarOverlay} 序数（顺序显式写死，理由同上）。 */
    public static int ordinalOf(final BarStyle style) {
        if (style == null) {
            throw new IllegalArgumentException("BossWire: style == null（Bukkit 契约要求非 null）");
        }
        switch (style) {
            case SOLID:
                return 0;
            case SEGMENTED_6:
                return 1;
            case SEGMENTED_10:
                return 2;
            case SEGMENTED_12:
                return 3;
            case SEGMENTED_20:
                return 4;
            default:
                throw new IllegalArgumentException("BossWire: 未知 BarStyle " + style);
        }
    }

    // ==================================================================
    // 原语
    // ==================================================================

    /** UUID → 16 字节大端（两段 8 字节：mostSigBits 在前；vanilla writeUUID 同序）。 */
    public static void writeUuid(final byte[] out, final int offset, final UUID id) {
        if (id == null) {
            throw new IllegalArgumentException("BossWire: UUID == null");
        }
        long most = id.getMostSignificantBits();
        long least = id.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) {
            out[offset + i] = (byte) (most >>> ((7 - i) * 8));
            out[offset + 8 + i] = (byte) (least >>> ((7 - i) * 8));
        }
    }

    /** 大端 IEEE-754 float（vanilla {@code writeFloat} = 4 字节大端，不是 VarInt）。 */
    public static int writeFloat(final byte[] out, final int offset, final float value) {
        final int bits = Float.floatToRawIntBits(value);
        out[offset] = (byte) (bits >>> 24);
        out[offset + 1] = (byte) (bits >>> 16);
        out[offset + 2] = (byte) (bits >>> 8);
        out[offset + 3] = (byte) bits;
        return offset + 4;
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
            appendHexByte(sb, payload[i] & 0xFF);
        }
        return sb.toString();
    }

    /** 单字节 → 两位大写十六进制。 */
    public static void appendHexByte(final StringBuilder sb, final int value) {
        final int high = value >>> 4;
        final int low = value & 0xF;
        sb.append((char) (high < 10 ? '0' + high : 'A' + high - 10));
        sb.append((char) (low < 10 ? '0' + low : 'A' + low - 10));
    }
}
