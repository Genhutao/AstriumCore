package com.mcchajian.rt.command;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.command.SimpleCommandMap;

/**
 * 一次 Tab 补全的完整结果（候选 + 替换区间），并可编码为 774 的
 * <b>Clientbound Command Suggestions</b> payload。
 *
 * <p><b>协议依据（不是猜的）</b>：{@code _testserver/versions/1.21.11/paper-1.21.11.jar}
 * 的 {@code GameProtocols.details().listPackets} 实测（protocol=774，
 * {@code build/tmp/tab-complete/ids_result.txt}）：
 * <pre>
 *   clientbound 0x0F  clientbound/minecraft:command_suggestions
 *   serverbound 0x0E  serverbound/minecraft:command_suggestion
 * </pre>
 * payload 布局由 {@code javap -p -c} 反汇编 + 真实 {@code STREAM_CODEC} 编码回读确认
 * （{@code build/tmp/tab-complete/suggest_wire.txt} / {@code suggest_golden.txt}）：
 * <pre>
 *   clientbound Command Suggestions payload =
 *       VarInt  id          （原样回显 serverbound 请求的 id）
 *       VarInt  start       （替换区间起点，相对请求里的原始文本，含前导 '/' 的偏移）
 *       VarInt  length      （替换区间长度）
 *       VarInt  count       （ByteBufCodecs.list() = VarInt 个数）
 *       count × Entry       Entry = String text（VarInt 字节长 + UTF-8，上限 32767 字符）
 *                                   + bool hasTooltip
 *                                   + [tooltip Component 的 NBT 形态]
 *   serverbound Command Suggestion payload = VarInt id + String text（readUtf(2048)）
 * </pre>
 * 纯文本 tooltip 的 NBT 形态 = {@code 0x08 TAG_String + u16 长度 + modified UTF-8}
 * （与 native 侧 System Chat 的 Component 编码同一形态，实测 golden bytes：
 * {@code 07 08 01 01 08 73 75 72 76 69 76 61 6C 01 08 00 0D "Survival mode"}）。
 *
 * <p>本类只负责<b>编码 payload</b>（不含 packet id 与帧长度）：native 侧在
 * serverbound 0x0E 到达时取本 payload，前缀 {@code VarInt(0x0F)}、外层再按帧长
 * 打包发送即可。接线点见 {@link CommandBridge} 的类注释。
 *
 * <p>线程安全：不可变对象。
 */
public final class CommandSuggestions {

    /** 一次补全最多返回的候选数（与 {@link TabCompletion#DEFAULT_LIMIT} 一致）。 */
    public static final int DEFAULT_LIMIT = TabCompletion.DEFAULT_LIMIT;

    /** {@code ByteBufCodecs.STRING_UTF8} 的上限（字符数，vanilla writeUtf 默认 32767）。 */
    private static final int MAX_TEXT_CHARS = 32767;
    /** vanilla {@code writeUtf} 的字节上限 = 字符上限 × 3。 */
    private static final int MAX_TEXT_BYTES = MAX_TEXT_CHARS * 3;

    /** 一条候选（{@code text} 非空；{@code tooltip} 可为 null = 无 tooltip）。 */
    public static final class Suggestion {
        private final String text;
        private final String tooltip;

        public Suggestion(final String text, final String tooltip) {
            if (text == null || text.isEmpty()) {
                throw new IllegalArgumentException("CommandSuggestions.Suggestion: text 不能为空");
            }
            this.text = text;
            this.tooltip = tooltip;
        }

        /** 候选文本（客户端会用它在 start/length 区间替换输入）。 */
        public String text() {
            return text;
        }

        /** 纯文本 tooltip（null = 不带 tooltip）。 */
        public String tooltip() {
            return tooltip;
        }

        @Override
        public String toString() {
            return (tooltip == null) ? text : (text + "{" + tooltip + "}");
        }
    }

    private final int start;
    private final int length;
    private final List<Suggestion> suggestions;

    private CommandSuggestions(final int start, final int length,
                               final List<Suggestion> suggestions) {
        this.start = start;
        this.length = length;
        this.suggestions = suggestions;
    }

    // ------------------------------------------------------------ 计算

    /**
     * 用进程唯一命令表计算补全（网络层入口的数据源）。
     *
     * @param sender 发送者（决定插件补全器的权限过滤）
     * @param text serverbound 请求里的原始文本（可带前导 '/'）
     * @return 补全结果（永不为 null；未知命令 → 空候选）
     */
    public static CommandSuggestions compute(final CommandSender sender, final String text) {
        return compute(sender, text, CommandRegistry.commandMap());
    }

    /**
     * 用指定命令表计算补全（单测/独立命令表用）。
     *
     * @param sender 发送者
     * @param text 原始文本
     * @param map 命令表（null = 只补内置命令名/参数）
     * @return 补全结果
     */
    public static CommandSuggestions compute(final CommandSender sender, final String text,
                                             final SimpleCommandMap map) {
        final TabCompletion.Result result = TabCompletion.complete(sender, text, null, map);
        final List<Suggestion> list = new ArrayList<>(result.candidates.size());
        for (final String candidate : result.candidates) {
            list.add(new Suggestion(candidate, null));
        }
        return new CommandSuggestions(result.start, result.length,
                Collections.unmodifiableList(list));
    }

    /**
     * 直接构造结果（包内可见；单测/协议 golden bytes 比对用）。
     *
     * @param start 替换区间起点
     * @param length 替换区间长度
     * @param suggestions 候选（不可变副本）
     * @return 结果
     */
    static CommandSuggestions of(final int start, final int length,
                                 final List<Suggestion> suggestions) {
        return new CommandSuggestions(start, length,
                Collections.unmodifiableList(new ArrayList<>(suggestions)));
    }

    /**
     * 空候选结果（失败兜底用：区间与正常补全一致，count=0 —— 客户端会清空建议，
     * 不会插入错误文本）。
     *
     * @param text 原始文本
     * @return 空候选结果
     */
    public static CommandSuggestions empty(final String text) {
        final int[] range = TabCompletion.range(text);
        return new CommandSuggestions(range[0], range[1], Collections.<Suggestion>emptyList());
    }

    // ------------------------------------------------------------ 访问器

    /** 替换区间起点（相对原始输入文本，含前导 '/' 的偏移）。 */
    public int start() {
        return start;
    }

    /** 替换区间长度（正在补全的 token 长度；末尾空格时为 0）。 */
    public int length() {
        return length;
    }

    /** 候选（不可变；可能为空）。 */
    public List<Suggestion> suggestions() {
        return suggestions;
    }

    /** 候选纯文本（不可变；与 {@link #suggestions()} 一一对应）。 */
    public List<String> texts() {
        final List<String> out = new ArrayList<>(suggestions.size());
        for (final Suggestion suggestion : suggestions) {
            out.add(suggestion.text());
        }
        return Collections.unmodifiableList(out);
    }

    // ------------------------------------------------------------ 编码

    /**
     * 编码 {@code Clientbound Command Suggestions} 的 payload（不含 packet id/帧长度）。
     *
     * @param requestId 回显的 serverbound 请求 id
     * @return payload 字节（UTF-8 / VarInt，可直接作为 0x0F 包 payload）
     */
    public byte[] payload(final int requestId) {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream(64 + suggestions.size() * 24);
        writeVarInt(bytes, requestId);
        writeVarInt(bytes, start);
        writeVarInt(bytes, length);
        writeVarInt(bytes, suggestions.size());
        for (final Suggestion suggestion : suggestions) {
            writeString(bytes, suggestion.text());
            final String tooltip = suggestion.tooltip();
            if (tooltip == null || tooltip.isEmpty()) {
                bytes.write(0);  // Optional.empty() = 单字节 false
            } else {
                bytes.write(1);
                writeComponentLiteral(bytes, tooltip);
            }
        }
        return bytes.toByteArray();
    }

    /** 协议 VarInt（7 bit/字节，小端续位；负数按 5 字节补零语义）。 */
    static void writeVarInt(final ByteArrayOutputStream out, final int value) {
        int remaining = value;
        do {
            int current = remaining & 0x7F;
            remaining >>>= 7;
            if (remaining != 0) {
                current |= 0x80;
            }
            out.write(current);
        } while (remaining != 0);
    }

    /** {@code ByteBufCodecs.STRING_UTF8}：VarInt 字节长 + UTF-8（按 vanilla writeUtf 上限截断）。 */
    private static void writeString(final ByteArrayOutputStream out, final String value) {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        String safe = value;
        if (safe.length() > MAX_TEXT_CHARS || utf8.length > MAX_TEXT_BYTES) {
            safe = truncateUtf8(value, MAX_TEXT_CHARS, MAX_TEXT_BYTES);
            utf8 = safe.getBytes(StandardCharsets.UTF_8);
        }
        writeVarInt(out, utf8.length);
        out.writeBytes(utf8);
    }

    /**
     * 把纯文本 Component 编成网络 NBT 的 {@code TAG_String}：
     * {@code 0x08 + u16 长度 + modified UTF-8}（{@code DataOutputStream.writeUTF} 正是该形态）。
     */
    private static void writeComponentLiteral(final ByteArrayOutputStream out,
                                              final String literal) {
        out.writeBytes(encodeTextComponent(literal));
    }

    /** TAG_String 编码；超过 modified UTF-8 的 u16 上限时按字符减半重试（不写半截字节）。 */
    private static byte[] encodeTextComponent(final String literal) {
        String candidate = (literal.length() > MAX_TEXT_CHARS)
                ? literal.substring(0, MAX_TEXT_CHARS) : literal;
        for (int attempt = 0; attempt < 32; attempt++) {
            final ByteArrayOutputStream nbt = new ByteArrayOutputStream(candidate.length() + 3);
            final DataOutputStream data = new DataOutputStream(nbt);
            try {
                data.writeByte(0x08);  // NBT TAG_String
                data.writeUTF(candidate);
                return nbt.toByteArray();
            } catch (final IOException ex) {
                final int next = candidate.length() / 2;
                if (next <= 0) {
                    break;
                }
                candidate = candidate.substring(0, next);
            }
        }
        return new byte[] {0x08, 0x00, 0x00};  // 空字符串 TAG_String
    }

    /** 按"字符数 + UTF-8 字节数"双上限截断（不切开代理对/字节序列）。 */
    private static String truncateUtf8(final String value, final int maxChars,
                                       final int maxBytes) {
        final int chars = Math.min(value.length(), maxChars);
        int end = 0;
        int used = 0;
        while (end < chars) {
            final int codePoint = value.codePointAt(end);
            final int encoded = new String(Character.toChars(codePoint))
                    .getBytes(StandardCharsets.UTF_8).length;
            if (used + encoded > maxBytes) {
                break;
            }
            used += encoded;
            end += Character.charCount(codePoint);
        }
        return value.substring(0, end);
    }

    @Override
    public String toString() {
        return "CommandSuggestions{start=" + start + ", length=" + length
                + ", suggestions=" + suggestions + "}";
    }
}
