package com.mcchajian.rt.chat;

import java.util.List;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

/**
 * <b>消息线缆编码器</b>：Adventure {@link Component} → 774（MC 1.21.11）clientbound
 * PLAY 包 payload。消息子系统的<b>唯一编码真源</b>（single source of truth）。
 *
 * <p><b>为什么线缆编码在 Java 侧（0x77 单一权威，修复 conflict T3）</b>：
 * Adventure {@code Component} 的序列化语义（样式/子节点/translatable/click 等）本来
 * 就只存在于 Java 侧；native 侧只保留「加帧 + 写到连接」的
 * {@code play_send_encoded_packet} 直通（见
 * {@link com.mcchajian.rt.NativeBridge#sendPlayPacket}），Adventure 语义 → NBT 的映射
 * 全部集中在本类。native 的 {@code append_play_system_chat} 不再自己拼 0x77 payload，
 * 而是**经 JNI 调本类的 {@link #systemChatCompoundUtf8(byte[], boolean)}** 取 payload
 * （Compound 形态 + legacy {@code §} 解析，见该方法注释）
 * （见 {@code native/src/net/play_state.cpp}），因此同一语义不会散落两处。
 * 唯一例外是 native 在「JVM 完全不可用」时的一条**明确标注的降级**（只用于无 JVM 的
 * 错误路径，正常宿主运行永不触发）。
 * payload 不含包 ID / 长度前缀。
 *
 * <h2>包 ID 与 payload 布局（实测，不是按记忆猜的）</h2>
 * 来源：{@code _testserver/versions/1.21.11/paper-1.21.11.jar}（Mojang 映射，protocol=774）
 * 的 {@code GameProtocols.details().listPackets} + 真实 {@code STREAM_CODEC} 编解码，
 * 实测记录见 {@code build/tmp/msg-system/msg774.txt}（工具 {@code DumpMsg774.java}）。
 * <pre>
 *   0x77 system_chat        Component NBT + bool(overlay)
 *   0x70 set_title_text     Component NBT
 *   0x6E set_subtitle_text  Component NBT
 *   0x55 set_action_bar_text Component NBT
 *   0x71 set_titles_animation int32(fadeInTicks) + int32(stayTicks) + int32(fadeOutTicks)
 *                           （**大端 i32，不是 VarInt** —— 实测 10/70/20 = 00 00 00 0A ...）
 *   0x0E clear_titles       bool(resetTimes)
 *   0x78 tab_list           Component NBT(header) + Component NBT(footer)
 * </pre>
 *
 * <h2>Component NBT 形态（实测冻结，见 msg774.txt 的 t01~t15）</h2>
 * <pre>
 *   纯文本无样式无子节点   → 裸 TAG_String：08 + u16(modified-UTF8 字节数) + bytes
 *   其它                   → TAG_Compound：0A + (字段)+ 00
 *   字段：text / translate / fallback / with（translatable 参数列表）
 *         color("red" 或 "#rrggbb")、bold/italic/underlined/strikethrough/obfuscated
 *         （TAG_Byte 1/0）、insertion、font
 *         extra（子组件列表；子节点全为裸文本 → TAG_String 列表，否则 TAG_Compound 列表）
 *   字符串一律 **Java modified UTF-8**（emoji 编码为 CESU-8 代理对，实测 c20）。
 * </pre>
 *
 * <h2>支持范围（v1）</h2>
 * <ul>
 *   <li><b>支持</b>：文本内容、{@code color}（命名色 / RGB）、bold/italic/underlined/
 *       strikethrough/obfuscated、{@code extra}（{@link Component#children()}）、换行、
 *       {@code translate}（含 {@code with} 参数与 {@code fallback}）、{@code insertion}、
 *       {@code font}；{@code sendMessage(String)} 的 {@code §} legacy 颜色码（由
 *       {@code LegacyComponentSerializer} 先转 Component）。</li>
 *   <li><b>不支持（明确抛 {@link UnsupportedOperationException}，不静默丢内容）</b>：
 *       {@code click_event}/{@code hover_event}（悬停/点击事件）、{@code shadow_color}、
 *       以及非文本内容组件（keybind/score/selector/nbt/virtual）。异常信息带具体
 *       组件类型/样式名，便于定位；后续可按需补齐（NBT 侧 schema 同样有实测记录）。</li>
 * </ul>
 *
 * <p><b>线程</b>：纯函数、无状态、线程安全；每次调用只分配一个精确大小的 {@code byte[]}。
 * <b>长度上限</b>：NBT 字符串长度字段是 u16，单串 modified-UTF-8 不得超过 65535 字节
 * （vanilla {@code DataOutput.writeUTF} 同样会抛错），超限抛 {@link IllegalArgumentException}。
 */
public final class MessageWire {

    // ------------------------------------------------------------------
    // 774 clientbound PLAY 包 ID（实测，见类注释；**不要**按其它版本改）
    // ------------------------------------------------------------------

    /** {@code clientbound/minecraft:system_chat}（聊天栏 / 动作栏 overlay）。 */
    public static final int PACKET_SYSTEM_CHAT = 0x77;
    /** {@code clientbound/minecraft:set_title_text}。 */
    public static final int PACKET_SET_TITLE_TEXT = 0x70;
    /** {@code clientbound/minecraft:set_subtitle_text}。 */
    public static final int PACKET_SET_SUBTITLE_TEXT = 0x6E;
    /** {@code clientbound/minecraft:set_action_bar_text}。 */
    public static final int PACKET_SET_ACTION_BAR_TEXT = 0x55;
    /** {@code clientbound/minecraft:set_titles_animation}。 */
    public static final int PACKET_SET_TITLES_ANIMATION = 0x71;
    /** {@code clientbound/minecraft:clear_titles}。 */
    public static final int PACKET_CLEAR_TITLES = 0x0E;
    /** {@code clientbound/minecraft:tab_list}（PlayerList header/footer）。 */
    public static final int PACKET_TAB_LIST = 0x78;

    // ------------------------------------------------------------------
    // NBT tag 类型字节
    // ------------------------------------------------------------------

    private static final int TAG_END = 0x00;
    private static final int TAG_BYTE = 0x01;
    private static final int TAG_INT = 0x03;
    private static final int TAG_STRING = 0x08;
    private static final int TAG_LIST = 0x09;
    private static final int TAG_COMPOUND = 0x0A;

    /** NBT 字符串长度上限（u16，单位 = modified-UTF-8 字节）。 */
    static final int MAX_NBT_STRING_BYTES = 0xFFFF;

    private MessageWire() {
    }

    // ==================================================================
    // 顶层 payload 编码
    // ==================================================================

    /**
     * System Chat(0x77) payload：<b>纯文本快路径</b>（裸 TAG_String，无样式开销）。
     *
     * <p>与普通 {@code Component.literal(text)} 的线缆字节逐字一致（实测 c01），
     * 但没有 Component 对象/样式遍历，是 {@code sendMessage} 的稳态路径。
     *
     * @param text    文本（按字面发送；不解析 {@code §}）
     * @param overlay true = 动作栏（overlay）语义
     * @return payload（NBT + overlay bool；不含包 ID / 长度前缀）
     */
    public static byte[] systemChatPlain(final String text, final boolean overlay) {
        final String safe = (text != null) ? text : "";
        final int utfLength = modifiedUtf8Length(safe);
        if (utfLength > MAX_NBT_STRING_BYTES) {
            throw tooLong("system_chat 文本", utfLength);
        }
        final byte[] out = new byte[1 + 2 + utfLength + 1];
        out[0] = (byte) TAG_STRING;
        out[1] = (byte) (utfLength >>> 8);
        out[2] = (byte) utfLength;
        writeModifiedUtf8(out, 3, safe);
        out[3 + utfLength] = overlay ? (byte) 1 : (byte) 0;
        return out;
    }

    /**
     * System Chat(0x77) payload：<b>纯文本 TAG_String 形态</b>（vanilla codec 对裸文本的
     * 线缆形态；native 的权威入口现为 {@link #systemChatCompoundUtf8}）。
     *
     * <p>为什么用 {@code byte[]} 参数而不是 {@code String}：native 侧持有的文本是
     * 标准 UTF-8 字节串（可能含 4 字节补充字符）；JNI {@code NewStringUTF} 的入参是
     * Java modified UTF-8，直接传标准 UTF-8 的 4 字节序列不可靠。这里按标准 UTF-8
     * 解码，再由本类统一的 modified-UTF-8 编码器写 NBT —— 与 native 侧旧实现
     * 逐字节一致（含 emoji 的 CESU-8 代理对）。
     *
     * @param utf8    文本的 UTF-8 字节（null → 空文本）
     * @param overlay true = 动作栏（overlay）语义
     * @return payload（NBT + overlay bool；不含包 ID / 长度前缀）
     */
    public static byte[] systemChatPlainUtf8(final byte[] utf8, final boolean overlay) {
        final String text = (utf8 == null)
                ? "" : new String(utf8, java.nio.charset.StandardCharsets.UTF_8);
        return systemChatPlain(text, overlay);
    }

    /**
     * System Chat(0x77) payload：<b>native JNI 权威入口（Compound 形态 + legacy {@code §} 解析）</b>。
     *
     * <p><b>为什么 native 走这条而不是 {@link #systemChatPlainUtf8}（修复字段结构差异）</b>：
     * <ul>
     *   <li><b>强制 Compound</b>：顶层恒为 {@code TAG_Compound}（{@code 0A} 开头）。实测
     *       Paper 1.21.11 的 system_chat 回传全部是 Compound（{@code build/tmp/fullbot/run7}
     *       paper 端点 28/28 = {@code 770a}，ours 端点 7/7 = {@code 7708} → 报告 §2.1
     *       第 1 条「{@code .content} 类型不同」）。裸 {@code TAG_String} 本身是**合法**
     *       Component（所以旧形态客户端能显示、不报协议错误），但字段结构与 Paper 不一致。</li>
     *   <li><b>解析 legacy {@code §} 码</b>：native 传入的是插件命令回执的纯文本
     *       （{@code CommandBridge → CapturingCommandSender → C++ 回执行}），插件常把颜色/
     *       格式写成 {@code §6}/{@code §l}。按 Bukkit {@code sendMessage(String)} 语义先经
     *       {@link LegacyComponentSerializer#legacySection()} 转 Component，再把样式写进
     *       Compound（否则客户端把 {@code §6} 当字面文本显示、样式全部丢失）。</li>
     * </ul>
     *
     * <p>为什么用 {@code byte[]} 参数：同 {@link #systemChatPlainUtf8}（native 侧持标准
     * UTF-8；JNI {@code NewStringUTF} 的 modified UTF-8 入参对 4 字节补充字符不可靠）。
     *
     * @param utf8    文本的 UTF-8 字节（null → 空文本）
     * @param overlay true = 动作栏（overlay）语义
     * @return payload（Compound NBT + overlay bool；不含包 ID / 长度前缀）
     */
    public static byte[] systemChatCompoundUtf8(final byte[] utf8, final boolean overlay) {
        final String text = (utf8 == null)
                ? "" : new String(utf8, java.nio.charset.StandardCharsets.UTF_8);
        final Component component =
                LegacyComponentSerializer.legacySection().deserialize(text);
        final NbtWriter writer = new NbtWriter(text.length() + 16);
        writeComponentCompoundValue(writer, component);
        writer.u8(overlay ? 1 : 0);
        return writer.toByteArray();
    }

    /**
     * System Chat(0x77) payload：任意受支持 {@link Component}（样式/子节点 → NBT compound）。
     *
     * @param component 组件（null → 空文本）
     * @param overlay   true = 动作栏（overlay）语义
     * @return payload（NBT + overlay bool）
     * @throws UnsupportedOperationException 组件含 v1 不支持的样式/内容（见类注释）
     */
    public static byte[] systemChat(final Component component, final boolean overlay) {
        final NbtWriter writer = new NbtWriter(32);
        writeComponentValue(writer, (component != null) ? component : Component.empty());
        writer.u8(overlay ? 1 : 0);
        return writer.toByteArray();
    }

    /**
     * 单个 {@link Component} 的 NBT payload（Set Title Text / Set Subtitle Text /
     * Set Action Bar Text 的 payload 就是这个字节串）。
     */
    public static byte[] componentNbt(final Component component) {
        final NbtWriter writer = new NbtWriter(32);
        writeComponentValue(writer, (component != null) ? component : Component.empty());
        return writer.toByteArray();
    }

    /** Front of a client-only sign, using the same anonymous NBT components as chat. */
    public static byte[] signTextNbt(List<Component> lines, String color, boolean glowing) {
        if (lines == null || lines.size() != 4) throw new IllegalArgumentException("Expected four sign lines");
        NbtWriter writer = new NbtWriter(160);
        writer.u8(TAG_COMPOUND);
        writer.u8(TAG_COMPOUND);
        writeNbtName(writer, "front_text");
        writeComponentList(writer, "messages", lines);
        writer.namedString(TAG_STRING, "color", color);
        writer.u8(TAG_BYTE);
        writeNbtName(writer, "has_glowing_text");
        writer.u8(glowing ? 1 : 0);
        writer.u8(TAG_END);
        writer.u8(TAG_END);
        return writer.toByteArray();
    }

    /**
     * Tab List(0x78) payload：header + footer 两个 Component NBT 顺序拼接。
     */
    public static byte[] tabList(final Component header, final Component footer) {
        final NbtWriter writer = new NbtWriter(48);
        writeComponentValue(writer, (header != null) ? header : Component.empty());
        writeComponentValue(writer, (footer != null) ? footer : Component.empty());
        return writer.toByteArray();
    }

    /**
     * Set Titles Animation(0x71) payload：3 × 大端 int32（**不是 VarInt**）。
     *
     * @param fadeInTicks  淡入 tick（-1 = 客户端保持当前值？本运行时只发非负值）
     * @param stayTicks    停留 tick
     * @param fadeOutTicks 淡出 tick
     */
    public static byte[] titlesAnimation(final int fadeInTicks, final int stayTicks,
                                         final int fadeOutTicks) {
        final byte[] out = new byte[12];
        putInt(out, 0, fadeInTicks);
        putInt(out, 4, stayTicks);
        putInt(out, 8, fadeOutTicks);
        return out;
    }

    /** Clear Titles(0x0E) payload：bool(resetTimes)。 */
    public static byte[] clearTitles(final boolean resetTimes) {
        return new byte[] {(byte) (resetTimes ? 1 : 0)};
    }

    // ==================================================================
    // Component → NBT
    // ==================================================================

    /**
     * 写一个"作为值出现"的 Component：可能裸 TAG_String，也可能是 TAG_Compound。
     *
     * <p>裸 TAG_String 条件 = 文本组件 + 空样式 + 无子节点（实测 c01；这也是 vanilla
     * 编码最常见形态，省一层 compound）。
     */
    private static void writeComponentValue(final NbtWriter writer, final Component component) {
        if (isBareText(component)) {
            writer.u8(TAG_STRING);
            writeStringData(writer, ((TextComponent) component).content(), "text");
            return;
        }
        writer.u8(TAG_COMPOUND);
        writeComponentCompoundBody(writer, component);
    }

    /**
     * 写一个<b>强制 Compound</b> 形态的 Component（顶层恒为 {@code 0A + body + 00}）。
     *
     * <p>与 {@link #writeComponentValue} 的唯一区别：裸文本组件**不**降级成
     * {@code TAG_String} —— 用于 system_chat 与 Paper 的字段结构对齐
     * （见 {@link #systemChatCompoundUtf8}）。样式/子节点编码仍走
     * {@link #writeComponentCompoundBody}，因此颜色/粗体等不会丢。
     */
    private static void writeComponentCompoundValue(final NbtWriter writer,
                                                    final Component component) {
        writer.u8(TAG_COMPOUND);
        writeComponentCompoundBody(writer, component);
    }

    /** 文本组件 + 空样式 + 无子节点 = 可压成裸 TAG_String。 */
    private static boolean isBareText(final Component component) {
        return component instanceof TextComponent
                && component.style().isEmpty()
                && component.children().isEmpty();
    }

    /**
     * 写 Compound 的 body（不含 0x0A 头，含 0x00 尾）。
     *
     * <p>用于：① 顶层 compound；② TAG_Compound 列表的元素（列表元素不带 tag 头）。
     */
    private static void writeComponentCompoundBody(final NbtWriter writer,
                                                   final Component component) {
        // ---- 内容（字段互斥：text / translate；其余内容类型 v1 明确不支持）----
        if (component instanceof TextComponent) {
            writer.namedString(TAG_STRING, "text", ((TextComponent) component).content());
        } else if (component instanceof TranslatableComponent) {
            final TranslatableComponent translatable = (TranslatableComponent) component;
            writer.namedString(TAG_STRING, "translate", translatable.key());
            final String fallback = translatable.fallback();
            if (fallback != null) {
                writer.namedString(TAG_STRING, "fallback", fallback);
            }
            final List<Component> args = translatable.args();
            if (!args.isEmpty()) {
                writeComponentList(writer, "with", args);
            }
        } else {
            throw new UnsupportedOperationException(
                    "MessageWire: 不支持的组件内容类型 " + component.getClass().getName()
                    + "（v1 支持 text/translatable；keybind/score/selector/nbt/virtual 尚未实现；"
                    + "见 MessageWire 类注释「支持范围」）");
        }

        // ---- 样式 ----
        writeStyle(writer, component.style());

        // ---- 子节点：extra 列表 ----
        final List<Component> children = component.children();
        if (!children.isEmpty()) {
            writeComponentList(writer, "extra", children);
        }

        writer.u8(TAG_END);
    }

    /**
     * 写组件列表（{@code extra} / {@code with}）。
     *
     * <p>NBT List 必须同型：全部子节点都能压成裸字符串 → TAG_String 列表（实测 c23：
     * {@code extra:[""]}）；否则**全部**升级成 TAG_Compound 元素（裸文本子节点包一层
     * {@code {text:"..."}}）。两者客户端解码结果完全等价，且避免 NBT 异构列表歧义。
     */
    private static void writeComponentList(final NbtWriter writer, final String name,
                                           final List<Component> components) {
        boolean allBare = true;
        for (int i = 0; i < components.size(); i++) {
            if (!isBareText(components.get(i))) {
                allBare = false;
                break;
            }
        }
        writer.u8(TAG_LIST);
        writeNbtName(writer, name);
        if (allBare) {
            writer.u8(TAG_STRING);
            writer.i32(components.size());
            for (int i = 0; i < components.size(); i++) {
                writeStringData(writer, ((TextComponent) components.get(i)).content(), "extra");
            }
            return;
        }
        writer.u8(TAG_COMPOUND);
        writer.i32(components.size());
        for (int i = 0; i < components.size(); i++) {
            final Component child = components.get(i);
            if (isBareText(child)) {
                // 裸文本必须升级成 compound 才能进 TAG_Compound 列表（无 tag 头）。
                writer.namedString(TAG_STRING, "text", ((TextComponent) child).content());
                writer.u8(TAG_END);
            } else {
                writeComponentCompoundBody(writer, child);
            }
        }
    }

    /** 样式 → NBT 字段（只写"已设置"的字段；未设置 = 客户端默认值）。 */
    private static void writeStyle(final NbtWriter writer, final Style style) {
        if (style.isEmpty()) {
            return;
        }
        final TextColor color = style.color();
        if (color != null) {
            writer.namedString(TAG_STRING, "color", colorString(color));
        }
        writeDecoration(writer, "bold", style.decoration(TextDecoration.BOLD));
        writeDecoration(writer, "italic", style.decoration(TextDecoration.ITALIC));
        writeDecoration(writer, "underlined", style.decoration(TextDecoration.UNDERLINED));
        writeDecoration(writer, "strikethrough", style.decoration(TextDecoration.STRIKETHROUGH));
        writeDecoration(writer, "obfuscated", style.decoration(TextDecoration.OBFUSCATED));
        final String insertion = style.insertion();
        if (insertion != null) {
            writer.namedString(TAG_STRING, "insertion", insertion);
        }
        final Key font = style.font();
        if (font != null) {
            writer.namedString(TAG_STRING, "font", font.asString());
        }
        // click/hover 见类注释「不支持」：静默丢弃会把交互语义变成"看着一样但点不动"，
        // 属伪造，故明确抛错。
        if (style.clickEvent() != null) {
            throw new UnsupportedOperationException(
                    "MessageWire: 不支持 clickEvent（v1 未实现 click_event NBT 编码；见类注释「支持范围」）");
        }
        if (style.hoverEvent() != null) {
            throw new UnsupportedOperationException(
                    "MessageWire: 不支持 hoverEvent（v1 未实现 hover_event NBT 编码；见类注释「支持范围」）");
        }
    }

    /** 三态装饰 → TAG_Byte（NOT_SET 不写；true=1b；false=0b，实测 t15）。 */
    private static void writeDecoration(final NbtWriter writer, final String name,
                                        final TextDecoration.State state) {
        if (state == TextDecoration.State.NOT_SET) {
            return;
        }
        writer.u8(TAG_BYTE);
        writeNbtName(writer, name);
        writer.u8(state == TextDecoration.State.TRUE ? 1 : 0);
    }

    /** 颜色：命名色写名字（"red"）；RGB 写 {@code #rrggbb}（实测 t02/c05）。 */
    private static String colorString(final TextColor color) {
        if (color instanceof NamedTextColor) {
            final String name = NamedTextColor.NAMES.key((NamedTextColor) color);
            if (name != null) {
                return name;
            }
        }
        final int value = color.value() & 0xFFFFFF;
        final char[] out = {'#', '0', '0', '0', '0', '0', '0'};
        for (int i = 6; i >= 1; i--) {
            final int nibble = value >>> ((6 - i) * 4) & 0xF;
            out[i] = (char) (nibble < 10 ? ('0' + nibble) : ('a' + nibble - 10));
        }
        return new String(out);
    }

    // ==================================================================
    // NBT 基础写操作
    // ==================================================================

    /** 写"名字"：u16(modified-UTF8 长度) + bytes。 */
    private static void writeNbtName(final NbtWriter writer, final String name) {
        writeStringData(writer, name, "字段名");
    }

    /** 写 NBT 字符串数据：u16 长度 + Java modified UTF-8。 */
    private static void writeStringData(final NbtWriter writer, final String value,
                                        final String what) {
        final String safe = (value != null) ? value : "";
        final int length = modifiedUtf8Length(safe);
        if (length > MAX_NBT_STRING_BYTES) {
            throw tooLong(what, length);
        }
        writer.u16(length);
        writer.modifiedUtf8(safe);
    }

    private static IllegalArgumentException tooLong(final String what, final int bytes) {
        return new IllegalArgumentException(
                "MessageWire: " + what + " 的 NBT 字符串长度 " + bytes
                + " 字节超过 u16 上限 " + MAX_NBT_STRING_BYTES
                + "（vanilla DataOutput.writeUTF 同样会失败；请缩短文本或拆成多个 Component）");
    }

    /** Java modified-UTF-8 字节长度（surrogate 各 3 字节；NUL 2 字节）。 */
    static int modifiedUtf8Length(final String value) {
        int length = 0;
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            if (c >= 0x0001 && c <= 0x007F) {
                length += 1;
            } else if (c <= 0x07FF) {
                length += 2;
            } else {
                length += 3;
            }
        }
        return length;
    }

    /** 把 modified UTF-8 写进数组（调用方已按 {@link #modifiedUtf8Length} 预留空间）。 */
    static int writeModifiedUtf8(final byte[] out, final int offset, final String value) {
        int pos = offset;
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            if (c >= 0x0001 && c <= 0x007F) {
                out[pos++] = (byte) c;
            } else if (c <= 0x07FF) {
                out[pos++] = (byte) (0xC0 | (c >> 6));
                out[pos++] = (byte) (0x80 | (c & 0x3F));
            } else {
                out[pos++] = (byte) (0xE0 | (c >> 12));
                out[pos++] = (byte) (0x80 | ((c >> 6) & 0x3F));
                out[pos++] = (byte) (0x80 | (c & 0x3F));
            }
        }
        return pos - offset;
    }

    private static void putInt(final byte[] out, final int offset, final int value) {
        out[offset] = (byte) (value >>> 24);
        out[offset + 1] = (byte) (value >>> 16);
        out[offset + 2] = (byte) (value >>> 8);
        out[offset + 3] = (byte) value;
    }

    // ==================================================================
    // 774 包级原语（**不是** NBT）：P1-08 BossBar/计分板复用
    //
    // 774 起 {@code FriendlyByteBuf.writeUtf} = VarInt(UTF-8 字节数) + 标准 UTF-8
    // （与 NBT 内的 Java modified-UTF-8 不同：这里不做 CESU-8 代理对编码）。
    // 实测见 {@code build/tmp/p108/p108.txt}：objective 名 "obj" = {@code 03 6F 62 6A}。
    //
    // 这些方法<b>零分配</b>：调用方先按 {@link #varIntSize}/{@link #utf8Size}
    // 算出精确总长并一次分配 payload，再线性写入（热路径无扩容/无 copy）。
    // ==================================================================

    /** 协议内 String 的字节上限（{@code readUtf()} 默认 32767；超出客户端会拒包）。 */
    public static final int MAX_PACKET_STRING_BYTES = 32767;

    /** 协议 VarInt（0..2^31-1）字节数：1~5；负数按二进制补码同样编成 5 字节。 */
    public static int varIntSize(final int value) {
        // 无符号右移：负数（如 score=-7）协议上仍按补码写满 5 字节（实测 F9 FF FF FF 0F）
        if ((value & 0xFFFFFF80) == 0) {
            return 1;
        }
        if ((value & 0xFFFFC000) == 0) {
            return 2;
        }
        if ((value & 0xFFE00000) == 0) {
            return 3;
        }
        if ((value & 0xF0000000) == 0) {
            return 4;
        }
        return 5;
    }

    /**
     * 写协议 VarInt（小端 7-bit 打包，末字节置 0x80）。
     *
     * @return 写入后的新偏移（{@code offset + varIntSize(value)}）
     */
    public static int writeVarInt(final byte[] out, final int offset, final int value) {
        int pos = offset;
        int v = value;
        while ((v & 0xFFFFFF80) != 0) {
            out[pos++] = (byte) ((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out[pos++] = (byte) v;
        return pos;
    }

    /**
     * 标准 UTF-8 字节数（与 Netty {@code ByteBufUtil.utf8Bytes} 一致）：
     * 代理对合并成 1 个码点（4 字节）；孤立代理按 {@code '?'} 计 1 字节（不做非法编码）。
     */
    public static int utf8Size(final String value) {
        int length = 0;
        final int n = value.length();
        for (int i = 0; i < n; i++) {
            final char c = value.charAt(i);
            if (c < 0x80) {
                length += 1;
            } else if (c < 0x800) {
                length += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < n
                    && Character.isLowSurrogate(value.charAt(i + 1))) {
                length += 4;
                i++;
            } else if (Character.isSurrogate(c)) {
                length += 1; // 孤立代理 → '?'（与 Netty writeUtf8 的替换行为一致）
            } else {
                length += 3;
            }
        }
        return length;
    }

    /**
     * 写协议 String：VarInt(UTF-8 字节数) + 标准 UTF-8。
     *
     * @param maxBytes 长度上限（超出抛 {@link IllegalArgumentException}，不静默截断）
     * @return 写入后的新偏移
     */
    public static int writeUtf8(final byte[] out, final int offset, final String value,
                                final int maxBytes) {
        final String safe = (value != null) ? value : "";
        final int length = utf8Size(safe);
        if (length > maxBytes) {
            throw new IllegalArgumentException(
                    "MessageWire: 协议字符串长度 " + length + " 字节超过上限 " + maxBytes
                    + "（vanilla writeUtf 同样会拒绝；请缩短名字/条目）");
        }
        int pos = writeVarInt(out, offset, length);
        final int n = safe.length();
        for (int i = 0; i < n; i++) {
            final char c = safe.charAt(i);
            if (c < 0x80) {
                out[pos++] = (byte) c;
            } else if (c < 0x800) {
                out[pos++] = (byte) (0xC0 | (c >> 6));
                out[pos++] = (byte) (0x80 | (c & 0x3F));
            } else if (Character.isHighSurrogate(c) && i + 1 < n
                    && Character.isLowSurrogate(safe.charAt(i + 1))) {
                final int codePoint = Character.toCodePoint(c, safe.charAt(++i));
                out[pos++] = (byte) (0xF0 | (codePoint >> 18));
                out[pos++] = (byte) (0x80 | ((codePoint >> 12) & 0x3F));
                out[pos++] = (byte) (0x80 | ((codePoint >> 6) & 0x3F));
                out[pos++] = (byte) (0x80 | (codePoint & 0x3F));
            } else if (Character.isSurrogate(c)) {
                out[pos++] = (byte) '?';
            } else {
                out[pos++] = (byte) (0xE0 | (c >> 12));
                out[pos++] = (byte) (0x80 | ((c >> 6) & 0x3F));
                out[pos++] = (byte) (0x80 | (c & 0x3F));
            }
        }
        return pos;
    }

    // ==================================================================
    // 可增长 NBT 写缓冲（无第三方依赖；一次精确 copy 出 byte[]）
    // ==================================================================

    /** 最小可增长写缓冲：只提供 NBT 用到的原语，尾部按需扩容（1.5× + 精确下限）。 */
    static final class NbtWriter {

        private byte[] buffer;
        private int size;

        NbtWriter(final int initialCapacity) {
            this.buffer = new byte[Math.max(16, initialCapacity)];
        }

        void u8(final int value) {
            ensure(1);
            buffer[size++] = (byte) value;
        }

        void u16(final int value) {
            ensure(2);
            buffer[size++] = (byte) (value >>> 8);
            buffer[size++] = (byte) value;
        }

        void i32(final int value) {
            ensure(4);
            buffer[size++] = (byte) (value >>> 24);
            buffer[size++] = (byte) (value >>> 16);
            buffer[size++] = (byte) (value >>> 8);
            buffer[size++] = (byte) value;
        }

        void modifiedUtf8(final String value) {
            final int length = modifiedUtf8Length(value);
            ensure(length);
            size += writeModifiedUtf8(buffer, size, value);
        }

        /** TAG 头 + 名字 + 字符串值（最常见的一条字段，省一次 ensure）。 */
        void namedString(final int tag, final String name, final String value) {
            final String safeName = (name != null) ? name : "";
            final String safeValue = (value != null) ? value : "";
            final int nameLength = modifiedUtf8Length(safeName);
            final int valueLength = modifiedUtf8Length(safeValue);
            if (nameLength > MAX_NBT_STRING_BYTES) throw tooLong("name", nameLength);
            if (valueLength > MAX_NBT_STRING_BYTES) throw tooLong(safeName, valueLength);
            ensure(1 + 2 + nameLength + 2 + valueLength);
            u8(tag);
            u16(nameLength);
            size += writeModifiedUtf8(buffer, size, safeName);
            u16(valueLength);
            size += writeModifiedUtf8(buffer, size, safeValue);
        }

        private void ensure(final int extra) {
            final int needed = size + extra;
            if (needed <= buffer.length) {
                return;
            }
            int capacity = buffer.length + (buffer.length >> 1);
            if (capacity < needed) {
                capacity = needed;
            }
            final byte[] grown = new byte[capacity];
            System.arraycopy(buffer, 0, grown, 0, size);
            buffer = grown;
        }

        byte[] toByteArray() {
            final byte[] out = new byte[size];
            System.arraycopy(buffer, 0, out, 0, size);
            return out;
        }

        int size() {
            return size;
        }
    }
}
