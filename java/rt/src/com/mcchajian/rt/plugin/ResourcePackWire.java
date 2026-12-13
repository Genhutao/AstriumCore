package com.mcchajian.rt.plugin;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import net.kyori.adventure.text.Component;

import com.mcchajian.rt.chat.MessageWire;

/**
 * <b>资源包线缆编码器</b>：Bukkit {@code Player#setResourcePack} /
 * {@code addResourcePack} / {@code removeResourcePack(s)} 语义 → 774
 * （MC 1.21.11）clientbound PLAY 包 payload。<b>不加帧</b>，由
 * {@link ResourcePackBridge} 交给 {@code NativeBridge.sendPlayPacket}。
 *
 * <h2>包 ID / payload 布局（反汇编 + 真实 codec 实测，不是按记忆猜的）</h2>
 * 真值来源：{@code _testserver/versions/1.21.11/paper-1.21.11.jar}（Mojang 映射，
 * protocol=774），实测记录见 {@code build/tmp/p109/p109.txt}：
 * <pre>
 *   0x4F clientbound/minecraft:resource_pack_push
 *   0x4E clientbound/minecraft:resource_pack_pop
 *   （两者在 CONFIGURATION 状态另有 0x09/0x08；**PLAY 状态必须用 0x4F/0x4E**）
 * </pre>
 * {@code javap -c ClientboundResourcePackPushPacket}（真实 STREAM_CODEC）：
 * <pre>
 *   UUID(id) + String(url) + stringUtf8(40)(hash) + bool(required)
 *            + bool(prompt 存在) + [Component NBT]
 *   String = VarInt(UTF-8 字节数) + 标准 UTF-8（实测 emoji = F0 9F 98 80，
 *            不是 NBT 的 modified-UTF-8 / CESU-8）
 *   Component = 网络 NBT（与 System Chat 同一形态，见 MessageWire）
 * </pre>
 * 实测十六进制（{@code p109.txt}）：
 * <pre>
 *   push(url, hash="", required=false, 无 prompt)
 *     = &lt;uuid16&gt; 1E "http://.../pack.zip" 00 00 00
 *   push(hash=40 位 sha1hex, required=true, 无 prompt)
 *     = &lt;uuid16&gt; 1E "http://.../pack.zip" 28 "0123...4567" 01 00
 *   push(prompt="Join now")
 *     = &lt;uuid16&gt; 1E "http://.../pack.zip" 00 00 01 08 00 08 "Join now"
 *   pop(id) = 01 &lt;uuid16&gt; ;  pop(全部) = 00
 * </pre>
 * 注意：1.21.11 的 774 <b>不存在</b> {@code add_resource_pack} 包（Paper 早期版本
 * 的 {@code ClientboundAddResourcePackPacket} 已并入 push/pop；{@code listPackets}
 * 实测 PLAY 包表 139 项，只有 resource_pack_push/pop）。多包语义由 UUID 区分：
 * {@code addResourcePack} 与 {@code setResourcePack} 都走 push，区别只在 id 与
 * 调用方语义（add 不替换已有 pack，客户端按 id 并存）。
 *
 * <h2>语义对齐（逐条来自 CraftPlayer 真实实现）</h2>
 * <ul>
 *   <li>id 不能为 null（{@code "Resource pack ID cannot be null"}）；</li>
 *   <li>url 不能为 null（{@code "Resource pack URL cannot be null"}）；</li>
 *   <li>hash 字节数组若非 null 必须<b>恰好 20 字节</b>（SHA-1），编码为小写 hex
 *       （40 字符）；null → 空串（表示"客户端不校验"）；</li>
 *   <li>prompt 为 {@code null}/空串 → 不下发 prompt（{@code hasPrompt=false}）；</li>
 *   <li>vanilla 构造器限制 hash 字符串 ≤ 40 字符（超出 IAE）。</li>
 * </ul>
 *
 * <p><b>线程 / 分配</b>：纯函数、无状态、线程安全；每次调用按各段精确总长只分配
 * <b>1 个</b> {@code byte[]}（无扩容、无中间 copy；URL/hash 的 ASCII 快路径直接
 * 数长度，避免多一次 {@code getBytes} 的临时数组）。
 */
public final class ResourcePackWire {

    // ------------------------------------------------------------------
    // 774 clientbound PLAY 包 ID（实测，见类注释；不要按其它版本改）
    // ------------------------------------------------------------------

    /** {@code clientbound/minecraft:resource_pack_push}（PLAY 状态 0x4F）。 */
    public static final int PACKET_RESOURCE_PACK_PUSH = 0x4F;
    /** {@code clientbound/minecraft:resource_pack_pop}（PLAY 状态 0x4E）。 */
    public static final int PACKET_RESOURCE_PACK_POP = 0x4E;

    /** vanilla {@code ClientboundResourcePackPushPacket.MAX_HASH_LENGTH} = 40。 */
    public static final int MAX_HASH_CHARS = 40;
    /** SHA-1 摘要字节数（hash 字节数组的唯一合法长度）。 */
    public static final int SHA1_BYTES = 20;

    /** 单串 UTF-8 字节上限（vanilla STRING_UTF8 = 32767）。 */
    static final int MAX_STRING_BYTES = 0x7FFF;

    private ResourcePackWire() {
    }

    // ==================================================================
    // 顶层 payload 编码
    // ==================================================================

    /**
     * {@code resource_pack_push} payload：UUID + url + hash + required + 可选 prompt。
     *
     * @param id       资源包 ID（不可为 null；同一 id 的再次 push 会替换客户端现有同名包）
     * @param url      下载地址（不可为 null）
     * @param hashHex  已编码的 SHA-1 hex（null/空串 = 客户端不校验）；≤ 40 字符
     * @param required true = 客户端必须接受（否则踢出）
     * @param prompt   提示组件（null = 不下发 prompt）
     * @return payload（不含包 ID / 长度前缀）
     * @throws IllegalArgumentException id/url 为 null、hash 超长、字符串超长
     */
    public static byte[] push(final UUID id, final String url, final String hashHex,
                              final boolean required, final Component prompt) {
        if (id == null) {
            throw new IllegalArgumentException("Resource pack ID cannot be null");
        }
        if (url == null) {
            throw new IllegalArgumentException("Resource pack URL cannot be null");
        }
        final String hash = (hashHex == null) ? "" : hashHex;
        if (hash.length() > MAX_HASH_CHARS) {
            throw new IllegalArgumentException(
                    "Resource pack hash 长度必须 ≤ " + MAX_HASH_CHARS + "，实际 " + hash.length());
        }
        // ASCII 快路径：url/hash 几乎总是 ASCII，直接按 char 数算长度并写字节，
        // 省掉 urlBytes/hashBytes 两个临时数组（热路径 0 额外分配）。
        final int urlAscii = asciiLength(url);
        final byte[] urlBytes = (urlAscii >= 0) ? null : utf8(url, "url");
        final int urlLen = (urlAscii >= 0) ? urlAscii : urlBytes.length;
        final int hashAscii = asciiLength(hash);
        final byte[] hashBytes = (hashAscii >= 0) ? null : utf8(hash, "hash");
        final int hashLen = (hashAscii >= 0) ? hashAscii : hashBytes.length;
        final byte[] promptNbt = (prompt == null) ? null : MessageWire.componentNbt(prompt);

        int size = 16 + varintSize(urlLen) + urlLen + varintSize(hashLen) + hashLen + 1 + 1;
        if (promptNbt != null) {
            size += promptNbt.length;
        }

        final byte[] out = new byte[size];
        writeUuid(out, 0, id);
        int pos = 16;
        pos = writeVarInt(out, pos, urlLen);
        if (urlLen > 0) {
            if (urlBytes == null) {
                writeAscii(out, pos, url);
            } else {
                System.arraycopy(urlBytes, 0, out, pos, urlLen);
            }
            pos += urlLen;
        }
        pos = writeVarInt(out, pos, hashLen);
        if (hashLen > 0) {
            if (hashBytes == null) {
                writeAscii(out, pos, hash);
            } else {
                System.arraycopy(hashBytes, 0, out, pos, hashLen);
            }
            pos += hashLen;
        }
        out[pos++] = (byte) (required ? 1 : 0);
        if (promptNbt == null) {
            out[pos++] = 0;
        } else {
            out[pos++] = 1;
            System.arraycopy(promptNbt, 0, out, pos, promptNbt.length);
        }
        return out;
    }

    /**
     * {@code resource_pack_pop} payload：bool(有 id) + [UUID]。
     * <p>{@code id == null} → 客户端移除<b>全部</b>资源包（vanilla
     * {@code ClientboundResourcePackPopPacket(Optional.empty())}）。
     */
    public static byte[] pop(final UUID id) {
        if (id == null) {
            return new byte[] {0};
        }
        final byte[] out = new byte[17];
        out[0] = 1;
        writeUuid(out, 1, id);
        return out;
    }

    // ==================================================================
    // hash / hex 辅助（Bukkit 语义）
    // ==================================================================

    /**
     * 20 字节 SHA-1 → 小写 hex（40 字符）；{@code null} → 空串。
     *
     * @throws IllegalArgumentException 字节数组不是 20 字节（CraftPlayer 同款校验）
     */
    public static String sha1Hex(final byte[] sha1) {
        if (sha1 == null) {
            return "";
        }
        if (sha1.length != SHA1_BYTES) {
            throw new IllegalArgumentException(
                    "Resource pack hash should be 20 bytes long but was " + sha1.length);
        }
        final StringBuilder sb = new StringBuilder(sha1.length * 2);
        for (final byte b : sha1) {
            final int v = b & 0xFF;
            sb.append(HEX_LOWER[v >>> 4]).append(HEX_LOWER[v & 0x0F]);
        }
        return sb.toString();
    }

    /**
     * 小写/大写 hex（40 字符）→ 20 字节 SHA-1；null/空串 → {@code null}。
     *
     * <p>用于 {@code Server.setResourcePack(url, byte[] hash, ...)} 的"已编码 hex"
     * 入口（服务端 setter 需要把 hash 原样转给每个在线玩家）。不是 40 字符或含非
     * hex 字符时抛 {@link IllegalArgumentException}（不静默丢 hash）。
     */
    public static byte[] sha1Bytes(final String hex) {
        if (hex == null || hex.isEmpty()) {
            return null;
        }
        if (hex.length() != MAX_HASH_CHARS) {
            throw new IllegalArgumentException(
                    "Resource pack hash 必须是 " + MAX_HASH_CHARS + " 位 hex，实际 "
                            + hex.length() + " 位");
        }
        final byte[] out = new byte[SHA1_BYTES];
        for (int i = 0; i < SHA1_BYTES; i++) {
            final int hi = hexNibble(hex.charAt(i * 2));
            final int lo = hexNibble(hex.charAt(i * 2 + 1));
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static int hexNibble(final char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        throw new IllegalArgumentException("Resource pack hash 含非 hex 字符: '" + c + "'");
    }

    /** 紧凑 hex（无分隔符；自测/逐字节比对用）。 */
    public static String hexCompact(final byte[] payload) {
        if (payload == null) {
            return "null";
        }
        final StringBuilder sb = new StringBuilder(payload.length * 2);
        for (int i = 0; i < payload.length; i++) {
            final int v = payload[i] & 0xFF;
            sb.append(HEX_LOWER[v >>> 4]).append(HEX_LOWER[v & 0x0F]);
        }
        return sb.toString();
    }

    /** 诊断用：payload → 空格分隔的 hex（默认零输出路径不调用）。 */    public static String hex(final byte[] payload) {
        if (payload == null) {
            return "null";
        }
        final StringBuilder sb = new StringBuilder(payload.length * 3);
        for (int i = 0; i < payload.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            final int v = payload[i] & 0xFF;
            sb.append(HEX_LOWER[v >>> 4]).append(HEX_LOWER[v & 0x0F]);
        }
        return sb.toString();
    }

    // ==================================================================
    // 底层字节工具（精确长度、单次分配）
    // ==================================================================

    private static final char[] HEX_LOWER = "0123456789abcdef".toCharArray();

    /** 标准 UTF-8 编码 + 长度上限校验（url/hash 字段不用 modified-UTF-8，实测确认）。 */
    private static byte[] utf8(final String text, final String field) {
        final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STRING_BYTES) {
            throw new IllegalArgumentException("Resource pack " + field + " 的 UTF-8 长度 "
                    + bytes.length + " 超过上限 " + MAX_STRING_BYTES);
        }
        return bytes;
    }

    /** 全 ASCII 时返回 char 数（= UTF-8 字节数并校验上限），否则返回 -1（走 utf8 路径）。 */
    private static int asciiLength(final String text) {
        final int n = text.length();
        if (n > MAX_STRING_BYTES) {
            return -1;
        }
        for (int i = 0; i < n; i++) {
            if (text.charAt(i) >= 0x80) {
                return -1;
            }
        }
        return n;
    }

    /** 把全 ASCII 字符串逐 char 写成字节（调用方已保证 {@link #asciiLength} >= 0）。 */
    private static void writeAscii(final byte[] out, final int pos, final String text) {
        for (int i = 0; i < text.length(); i++) {
            out[pos + i] = (byte) text.charAt(i);
        }
    }

    private static int varintSize(final int value) {
        if (value < 0x80) {
            return 1;
        }
        if (value < 0x4000) {
            return 2;
        }
        if (value < 0x200000) {
            return 3;
        }
        if (value < 0x10000000) {
            return 4;
        }
        return 5;
    }

    private static int writeVarInt(final byte[] out, final int pos, int value) {
        int p = pos;
        while ((value & ~0x7F) != 0) {
            out[p++] = (byte) ((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out[p++] = (byte) value;
        return p;
    }

    private static void writeUuid(final byte[] out, final int pos, final UUID id) {
        final long msb = id.getMostSignificantBits();
        final long lsb = id.getLeastSignificantBits();
        writeLong(out, pos, msb);
        writeLong(out, pos + 8, lsb);
    }

    private static void writeLong(final byte[] out, final int pos, final long value) {
        out[pos] = (byte) (value >>> 56);
        out[pos + 1] = (byte) (value >>> 48);
        out[pos + 2] = (byte) (value >>> 40);
        out[pos + 3] = (byte) (value >>> 32);
        out[pos + 4] = (byte) (value >>> 24);
        out[pos + 5] = (byte) (value >>> 16);
        out[pos + 6] = (byte) (value >>> 8);
        out[pos + 7] = (byte) value;
    }
}
