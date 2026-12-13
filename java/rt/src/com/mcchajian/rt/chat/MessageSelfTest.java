package com.mcchajian.rt.chat;

import java.util.ArrayList;
import java.util.List;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

/**
 * P1-05 消息子系统的<b>可执行自测</b>（无测试框架依赖；{@code main} 直接跑）。
 *
 * <p>运行（独立进程，native 未注册 → 顺带覆盖"NOT WIRED 明确报错"路径）：
 * <pre>
 *   java -cp "java/rt/build/classes;&lt;deps-cp.txt&gt;" \
 *        com.mcchajian.rt.chat.MessageSelfTest
 * </pre>
 * 全部通过打印 {@code [msg-selftest] RESULT: PASS (n/n)} 且 exit 0；失败打印明细并 exit 1。
 *
 * <h2>判据来源（不是自证）</h2>
 * 期望字节全部来自 <b>paper-1.21.11.jar 真实 codec 实测</b>
 * （{@code build/tmp/msg-system/msg774.txt}，工具 {@code DumpMsg774.java}）：
 * <ul>
 *   <li>裸 TAG_String / 换行 / 中文 / emoji / 标题 / 动画 / 清除 / TabList 的 payload
 *       <b>逐字节</b>等于真实 codec 输出；</li>
 *   <li>Compound 形态（颜色/装饰/extra/translate）由本自测内置的<b>NBT 解码器</b>解析成
 *       规范化结构（键排序）后与真实 codec 的 SNBT 结构对比 —— NBT compound 是
 *       无序映射，客户端不关心键序，故按结构比较；</li>
 *   <li>极少量有意的形态差异单独断言并说明（如混合子节点统一升级为 Compound 列表，
 *       避免 NBT 异构列表；客户端解码结果等价）。</li>
 * </ul>
 *
 * <p>另有编码性能基准（{@code [msg-selftest] perf ...}）：{@code sendMessage} 稳态
 * 走 {@code systemChatPlain}，目标 ns/op 量级见输出。
 */
public final class MessageSelfTest {

    private static int total;
    private static int passed;
    private static final List<String> FAILURES = new ArrayList<String>();

    private MessageSelfTest() {
    }

    /** 自测入口。 */
    public static void main(final String[] args) {
        System.out.println("[msg-selftest] start");
        testPacketIds();
        testPlainSystemChat();
        testBareAndCompoundComponents();
        testStyles();
        testChildren();
        testTranslatable();
        testUnsupported();
        testTitlePackets();
        testComponentJson();
        testDeliveryFailureIsLoud();
        testUnicodeAndLimits();
        runPerf();
        System.out.println("[msg-selftest] RESULT: " + (passed == total ? "PASS" : "FAIL")
                + " (" + passed + "/" + total + ")");
        if (passed != total) {
            for (final String failure : FAILURES) {
                System.out.println("[msg-selftest] FAIL " + failure);
            }
            System.exit(1);
        }
    }

    // ==================================================================
    // 1) 包 ID（774 实测：msg774.txt 第 3~15 行）
    // ==================================================================

    private static void testPacketIds() {
        expect("packet.system_chat", 0x77, MessageWire.PACKET_SYSTEM_CHAT);
        expect("packet.set_title_text", 0x70, MessageWire.PACKET_SET_TITLE_TEXT);
        expect("packet.set_subtitle_text", 0x6E, MessageWire.PACKET_SET_SUBTITLE_TEXT);
        expect("packet.set_action_bar_text", 0x55, MessageWire.PACKET_SET_ACTION_BAR_TEXT);
        expect("packet.set_titles_animation", 0x71, MessageWire.PACKET_SET_TITLES_ANIMATION);
        expect("packet.clear_titles", 0x0E, MessageWire.PACKET_CLEAR_TITLES);
        expect("packet.tab_list", 0x78, MessageWire.PACKET_TAB_LIST);
    }

    // ==================================================================
    // 2) 纯文本快路径（真实 codec 逐字节冻结）
    // ==================================================================

    private static void testPlainSystemChat() {
        // c01: system_chat("Hello", overlay=false) = 08 00 05 48 65 6C 6C 6F 00
        expectHex("plain.hello", MessageWire.systemChatPlain("Hello", false),
                "08 00 05 48 65 6C 6C 6F 00");
        expectHex("plain.hello.overlay", MessageWire.systemChatPlain("Hello", true),
                "08 00 05 48 65 6C 6C 6F 01");
        // c07: literal("a\nb") = 08 00 03 61 0A 62 00
        expectHex("plain.newline", MessageWire.systemChatPlain("a\nb", false),
                "08 00 03 61 0A 62 00");
        // c08: empty() = 08 00 00 00
        expectHex("plain.empty", MessageWire.systemChatPlain("", false), "08 00 00 00");
        expectHex("plain.null", MessageWire.systemChatPlain(null, false), "08 00 00 00");
        // c19: 中文 "你好" = 08 00 06 E4 BD A0 E5 A5 BD 00（普通 UTF-8 与 modified 相同）
        expectHex("plain.cjk", MessageWire.systemChatPlain("\u4F60\u597D", false),
                "08 00 06 E4 BD A0 E5 A5 BD 00");
        // c20: emoji = 08 00 0C ED A0 BD ED B8 80 20 65 6D 6F 6A 69 00
        //      （modified UTF-8：代理对各 3 字节，CESU-8 形态）
        expectHex("plain.emoji", MessageWire.systemChatPlain("\uD83D\uDE00 emoji", false),
                "08 00 0C ED A0 BD ED B8 80 20 65 6D 6F 6A 69 00");
    }

    // ==================================================================
    // 3) 裸 TAG_String vs Compound 分派
    // ==================================================================

    private static void testBareAndCompoundComponents() {
        // Component.text("Hello") 无样式无子节点 → 与真实 codec 一致：裸 TAG_String
        expectHex("component.bare", MessageWire.componentNbt(Component.text("Hello")),
                "08 00 05 48 65 6C 6C 6F");
        // 标题/副标题/动作栏 payload 就是单个 Component NBT（真实 codec 实测相同）
        expectHex("component.same_as_system_chat_minus_overlay",
                MessageWire.systemChat(Component.text("Hello"), false),
                "08 00 05 48 65 6C 6C 6F 00");
        expectHex("component.empty", MessageWire.componentNbt(Component.empty()),
                "08 00 00");
        // 样式存在 → Compound：真实 codec t02 = {color:"red",text:"Hello"}
        expectCanonical("component.red",
                MessageWire.systemChat(Component.text("Hello", NamedTextColor.RED), false),
                "{color:\"red\",text:\"Hello\"}|false");
        // empty 带样式（c27/t?：{color:"red",text:""}）
        expectCanonical("component.empty.red",
                MessageWire.systemChat(Component.text("", NamedTextColor.RED), false),
                "{color:\"red\",text:\"\"}|false");
    }

    // ==================================================================
    // 4) 样式（颜色/装饰）—— 真实 codec t02~t05/t15
    // ==================================================================

    private static void testStyles() {
        expectCanonical("style.bold+italic", MessageWire.systemChat(
                Component.text("Hello").decorate(TextDecoration.BOLD).decorate(TextDecoration.ITALIC),
                false), "{bold:1b,italic:1b,text:\"Hello\"}|false");
        expectCanonical("style.underlined+strike+obf", MessageWire.systemChat(
                Component.text("Hello")
                        .decorate(TextDecoration.UNDERLINED)
                        .decorate(TextDecoration.STRIKETHROUGH)
                        .decorate(TextDecoration.OBFUSCATED), false),
                "{obfuscated:1b,strikethrough:1b,text:\"Hello\",underlined:1b}|false");
        expectCanonical("style.bold.false", MessageWire.systemChat(
                Component.text("Hello").decoration(TextDecoration.BOLD, false), false),
                "{bold:0b,text:\"Hello\"}|false");
        // c05: RGB 色 #ff0000
        expectCanonical("style.rgb", MessageWire.systemChat(
                Component.text("Hello", TextColor.color(0xFF0000)), false),
                "{color:\"#ff0000\",text:\"Hello\"}|false");
        // c18: 顶层 RED+bold + 子节点 italic
        expectCanonical("style.mixed", MessageWire.systemChat(
                Component.text("A", NamedTextColor.RED).decorate(TextDecoration.BOLD)
                        .append(Component.text("B").decorate(TextDecoration.ITALIC)), false),
                "{bold:1b,color:\"red\",extra:[{italic:1b,text:\"B\"}],text:\"A\"}|false");
    }

    // ==================================================================
    // 5) 子节点 extra（同型列表 / 混合升级）
    // ==================================================================

    private static void testChildren() {
        // 全部子节点为裸文本 → TAG_String 列表（真实 codec c23 形态；元素不带 tag 头）
        expectCanonical("children.all_bare", MessageWire.systemChat(
                Component.text("a").append(Component.text("b")), false),
                "{extra:[\"b\"],text:\"a\"}|false");
        // 混合子节点 → 统一升级 Compound 列表（客户端解码等价；避免 NBT 异构列表歧义）
        expectCanonical("children.mixed", MessageWire.systemChat(
                Component.text("a").append(Component.text("b"))
                        .append(Component.text("c", NamedTextColor.RED)), false),
                "{extra:[{text:\"b\"},{color:\"red\",text:\"c\"}],text:\"a\"}|false");
        // 空文本子节点（带样式 → Compound）也要能编码
        expectCanonical("children.empty_styled_child", MessageWire.systemChat(
                Component.text("a").append(Component.text("", NamedTextColor.RED)), false),
                "{extra:[{color:\"red\",text:\"\"}],text:\"a\"}|false");
        // 三层嵌套
        expectCanonical("children.nested", MessageWire.systemChat(
                Component.text("x").append(Component.text("y").append(Component.text("z"))), false),
                "{extra:[{extra:[\"z\"],text:\"y\"}],text:\"x\"}|false");
    }

    // ==================================================================
    // 6) translate（含 with/fallback）—— 真实 codec t08/t09
    // ==================================================================

    private static void testTranslatable() {
        expectCanonical("translate.with", MessageWire.systemChat(
                Component.translatable("chat.type.text", Component.text("Steve"),
                        Component.text("hi")), false),
                "{translate:\"chat.type.text\",with:[\"Steve\",\"hi\"]}|false");
        expectCanonical("translate.fallback", MessageWire.systemChat(
                Component.translatable("k").fallback("fb"), false),
                "{fallback:\"fb\",translate:\"k\"}|false");
        expectCanonical("translate.simple", MessageWire.systemChat(
                Component.translatable("multiplayer.disconnect.kicked"), false),
                "{translate:\"multiplayer.disconnect.kicked\"}|false");
    }

    // ==================================================================
    // 7) 明确不支持（不静默丢内容）
    // ==================================================================

    private static void testUnsupported() {
        expectThrows("unsupported.click", UnsupportedOperationException.class,
                new Runnable() {
                    @Override
                    public void run() {
                        MessageWire.systemChat(Component.text("x").clickEvent(
                                net.kyori.adventure.text.event.ClickEvent.openUrl(
                                        "https://example.com")), false);
                    }
                });
        expectThrows("unsupported.hover", UnsupportedOperationException.class,
                new Runnable() {
                    @Override
                    public void run() {
                        MessageWire.systemChat(Component.text("x").hoverEvent(
                                Component.text("tip")), false);
                    }
                });
        expectThrows("unsupported.keybind", UnsupportedOperationException.class,
                new Runnable() {
                    @Override
                    public void run() {
                        MessageWire.systemChat(Component.keybind("key.jump"), false);
                    }
                });
    }

    // ==================================================================
    // 8) 标题/动画/清除/TabList payload（真实 codec 逐字节冻结）
    // ==================================================================

    private static void testTitlePackets() {
        expectHex("title.payload", MessageWire.componentNbt(Component.text("Hello")),
                "08 00 05 48 65 6C 6C 6F");
        // set_titles_animation(10,70,20) = 00 00 00 0A 00 00 00 46 00 00 00 14（大端 i32！）
        expectHex("title.animation", MessageWire.titlesAnimation(10, 70, 20),
                "00 00 00 0A 00 00 00 46 00 00 00 14");
        expectHex("title.animation.zero", MessageWire.titlesAnimation(0, 0, 0),
                "00 00 00 00 00 00 00 00 00 00 00 00");
        expectHex("title.clear.true", MessageWire.clearTitles(true), "01");
        expectHex("title.clear.false", MessageWire.clearTitles(false), "00");
        // tab_list("H","F") = 08 00 01 48 08 00 01 46
        expectHex("tablist.payload", MessageWire.tabList(Component.text("H"), Component.text("F")),
                "08 00 01 48 08 00 01 46");
    }

    // ==================================================================
    // 9) Component → JSON（完整保真）+ 往返
    // ==================================================================

    private static void testComponentJson() {
        final Component original = Component.text("Hello", NamedTextColor.RED)
                .decorate(TextDecoration.BOLD)
                .append(Component.text("!"));
        final String json = ComponentJson.toJson(original);
        expectTrue("json.hasColor", json.contains("\"color\":\"red\""));
        expectTrue("json.hasBold", json.contains("\"bold\":true"));
        expectTrue("json.hasExtra", json.contains("\"extra\""));
        final Component roundTrip = ComponentJson.fromJson(json);
        expect("json.roundtrip", original, roundTrip);
        // JSON 保留 v1 线缆不支持的特性（hover）——两份表示能力差异是刻意的
        final Component withHover = Component.text("x").hoverEvent(Component.text("tip"));
        expectTrue("json.keepsHover",
                ComponentJson.toJson(withHover).contains("\"hover_event\"")
                        || ComponentJson.toJson(withHover).contains("hoverEvent"));
        expect("plain.text", "Hello!", ComponentJson.plain(original));
        expect("legacy.parse", "hello", ComponentJson.plain(
                MessageBridge.legacyComponent("\u00A7chello")));
        expect("legacy.altChar", "hello", ComponentJson.plain(
                MessageBridge.legacyComponent('&', "&ahello")));
        expectTrue("legacy.detected", MessageBridge.hasLegacyFormatting("\u00A7aYes"));
        expectTrue("legacy.notDetected", !MessageBridge.hasLegacyFormatting("plain"));
    }

    // ==================================================================
    // 10) 未接线时必须明确失败（独立进程里 native 未注册）
    // ==================================================================

    private static void testDeliveryFailureIsLoud() {
        if (MessageBridge.wired()) {
            // 在宿主内运行时 native 已注册：本用例不适用（不伪造结论）。
            System.out.println("[msg-selftest] skip delivery.notwired (running in host, native wired)");
            return;
        }
        expectTrue("notwired.capability", "NOT-WIRED".equals(MessageBridge.capabilityText()));
        expect("notwired.send.returns", -1, MessageBridge.sendSystemChat("hello"));
        expectTrue("notwired.stillFalse", !MessageBridge.wired());
    }

    // ==================================================================
    // 11) 边界：NBT 长度上限 / null / 增长写缓冲
    // ==================================================================

    private static void testUnicodeAndLimits() {
        // 65535 个 'a' = 65535 字节（u16 上限，允许）
        final StringBuilder max = new StringBuilder(65536);
        for (int i = 0; i < 65535; i++) {
            max.append('a');
        }
        final byte[] ok = MessageWire.systemChatPlain(max.toString(), false);
        expect("limit.max.length", 1 + 2 + 65535 + 1, ok.length);
        final int expectedLengthField = 65535;
        expect("limit.max.field", expectedLengthField, ((ok[1] & 0xFF) << 8) | (ok[2] & 0xFF));
        // 超过上限 → 明确抛错（vanilla writeUTF 同样失败）
        final StringBuilder tooLong = new StringBuilder(65537);
        for (int i = 0; i <= 65535; i++) {
            tooLong.append('a');
        }
        expectThrows("limit.overflow", IllegalArgumentException.class, new Runnable() {
            @Override
            public void run() {
                MessageWire.systemChatPlain(tooLong.toString(), false);
            }
        });
        // 增长写缓冲：大量子节点强制多次扩容，输出仍是合法 NBT（能被内置解码器读完）
        Component big = Component.text("root");
        for (int i = 0; i < 200; i++) {
            big = big.append(Component.text("child" + i, NamedTextColor.AQUA));
        }
        final NbtView view = NbtView.decode(MessageWire.componentNbt(big));
        expectTrue("limit.grow.compound", view.canonical.startsWith("{")
                && view.canonical.endsWith("}"));
    }

    // ==================================================================
    // 12) 编码性能基准（criterion: ns/op + 理论下限）
    // ==================================================================

    /** 阻止逃逸分析把 payload 分配完全消除（否则测出来是 0.4 ns 的假数字）。 */
    private static Object perfSink;

    private static void runPerf() {
        final String[] messages = new String[64];
        for (int i = 0; i < messages.length; i++) {
            messages[i] = "hello-" + i;
        }
        // 预热
        long sink = 0L;
        for (int i = 0; i < 400000; i++) {
            final byte[] warm = MessageWire.systemChatPlain(messages[i & 63], true);
            perfSink = warm;
            sink += warm[0] + warm[warm.length - 1];
        }
        final int iterations = 2000000;
        final long[] samples = new long[5];
        for (int round = 0; round < samples.length; round++) {
            final long start = System.nanoTime();
            for (int i = 0; i < iterations; i++) {
                final byte[] payload = MessageWire.systemChatPlain(messages[i & 63], true);
                perfSink = payload;
                sink += payload[0] + payload[payload.length - 1];
            }
            final long elapsed = System.nanoTime() - start;
            samples[round] = elapsed;
        }
        java.util.Arrays.sort(samples);
        final double nsPerOp = (double) samples[samples.length / 2] / (double) iterations;
        System.out.println("[msg-selftest] perf encode_plain_overlay ns_per_op="
                + format(nsPerOp) + " ops=" + iterations + " sink=" + (sink & 0xFFL));

        // Component 路径（带颜色）：Component.literal + 编码
        final Component colored = Component.text("hello", NamedTextColor.RED);
        final int iterations2 = 500000;
        for (int i = 0; i < 100000; i++) {
            final byte[] warm = MessageWire.systemChat(colored, true);
            perfSink = warm;
            sink += warm[0] + warm[warm.length - 1];
        }
        final long start2 = System.nanoTime();
        for (int i = 0; i < iterations2; i++) {
            final byte[] payload = MessageWire.systemChat(colored, true);
            perfSink = payload;
            sink += payload[0] + payload[payload.length - 1];
        }
        final long elapsed2 = System.nanoTime() - start2;
        System.out.println("[msg-selftest] perf encode_component_red ns_per_op="
                + format((double) elapsed2 / (double) iterations2)
                + " ops=" + iterations2 + " sink=" + (sink & 0xFFL)
                + " sinkKept=" + (perfSink != null));
    }

    private static String format(final double value) {
        final long scaled = Math.round(value * 100.0d);
        return (scaled / 100L) + "." + String.format("%02d", Math.abs(scaled % 100L));
    }

    // ==================================================================
    // 断言工具
    // ==================================================================

    private static void expect(final String what, final Object expected, final Object actual) {
        total++;
        if (expected == null ? actual == null : expected.equals(actual)) {
            passed++;
            return;
        }
        FAILURES.add(what + ": expected=" + expected + " actual=" + actual);
    }

    private static void expectTrue(final String what, final boolean condition) {
        expect(what, Boolean.TRUE, Boolean.valueOf(condition));
    }

    private static void expectHex(final String what, final byte[] actual, final String expectedHex) {
        total++;
        final String hex = toHex(actual);
        if (expectedHex.equals(hex)) {
            passed++;
            return;
        }
        FAILURES.add(what + ": expectedHex=[" + expectedHex + "] actualHex=[" + hex + "]");
    }

    /**
     * 断言 payload 的规范化 NBT 结构：{@code <canonical>|<overlay>}。
     * 用于 compound 形态（NBT 键序无语义，客户端按 key 解码）。
     */
    private static void expectCanonical(final String what, final byte[] payload,
                                        final String expected) {
        total++;
        final NbtView view = NbtView.decode(payload);
        final String actual = view.canonical + "|" + (view.trailingByte != 0);
        if (expected.equals(actual)) {
            passed++;
            return;
        }
        FAILURES.add(what + ": expected=[" + expected + "] actual=[" + actual + "]");
    }

    private static void expectThrows(final String what, final Class<? extends Throwable> type,
                                     final Runnable action) {
        total++;
        try {
            action.run();
        } catch (final Throwable thrown) {
            if (type.isInstance(thrown)) {
                passed++;
                return;
            }
            FAILURES.add(what + ": threw " + thrown.getClass().getName() + " (" + thrown.getMessage()
                    + "), expected " + type.getName());
            return;
        }
        FAILURES.add(what + ": did not throw " + type.getName());
    }

    private static String toHex(final byte[] bytes) {
        final StringBuilder sb = new StringBuilder(bytes.length * 3);
        for (int i = 0; i < bytes.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(String.format("%02X", bytes[i] & 0xFF));
        }
        return sb.toString();
    }

    // ==================================================================
    // 自测内置最小 NBT 解码器（解析 → 规范文本；排序键，便于与真实 codec 结构对比）
    // ==================================================================

    private static final class NbtView {

        String canonical;
        int trailingByte;

        static NbtView decode(final byte[] payload) {
            final NbtView view = new NbtView();
            final int[] pos = {0};
            view.canonical = readTag(payload, pos);
            view.trailingByte = (pos[0] < payload.length) ? (payload[pos[0]] & 0xFF) : 0;
            return view;
        }

        private static String readTag(final byte[] data, final int[] pos) {
            final int tag = data[pos[0]++] & 0xFF;
            return readTagBody(data, pos, tag);
        }

        /** 读一个 tag 的值（LIST/COMPOUND 递归；调用方已消费 tag 类型字节）。 */
        private static String readTagBody(final byte[] data, final int[] pos, final int tag) {
            switch (tag) {
                case 0x00:
                    return "END";
                case 0x01:
                    return (data[pos[0]++] & 0xFF) + "b";
                case 0x03:
                    return Integer.toString(readInt(data, pos));
                case 0x08:
                    return quote(readString(data, pos));
                case 0x09: {
                    final int elementType = data[pos[0]++] & 0xFF;
                    final int length = readInt(data, pos);
                    final StringBuilder sb = new StringBuilder("[");
                    for (int i = 0; i < length; i++) {
                        if (i > 0) {
                            sb.append(',');
                        }
                        sb.append(readTagBody(data, pos, elementType));
                    }
                    return sb.append(']').toString();
                }
                case 0x0A: {
                    final List<String> entries = new ArrayList<String>();
                    while (true) {
                        final int childType = data[pos[0]++] & 0xFF;
                        if (childType == 0x00) {
                            break;
                        }
                        final String name = readString(data, pos);
                        entries.add(name + ":" + readTagBody(data, pos, childType));
                    }
                    java.util.Collections.sort(entries);
                    final StringBuilder sb = new StringBuilder("{");
                    for (int i = 0; i < entries.size(); i++) {
                        if (i > 0) {
                            sb.append(',');
                        }
                        sb.append(entries.get(i));
                    }
                    return sb.append('}').toString();
                }
                default:
                    throw new IllegalArgumentException("unsupported NBT tag 0x"
                            + Integer.toHexString(tag));
            }
        }

        private static String readString(final byte[] data, final int[] pos) {
            final int length = ((data[pos[0]] & 0xFF) << 8) | (data[pos[0] + 1] & 0xFF);
            pos[0] += 2;
            final char[] chars = new char[length];
            int count = 0;
            int i = pos[0];
            final int end = i + length;
            while (i < end) {
                final int b = data[i++] & 0xFF;
                if (b < 0x80) {
                    chars[count++] = (char) b;
                } else if ((b & 0xE0) == 0xC0) {
                    chars[count++] = (char) (((b & 0x1F) << 6) | (data[i++] & 0x3F));
                } else {
                    chars[count++] = (char) (((b & 0x0F) << 12)
                            | ((data[i] & 0x3F) << 6) | (data[i + 1] & 0x3F));
                    i += 2;
                }
            }
            pos[0] = end;
            return new String(chars, 0, count);
        }

        private static int readInt(final byte[] data, final int[] pos) {
            final int value = ((data[pos[0]] & 0xFF) << 24) | ((data[pos[0] + 1] & 0xFF) << 16)
                    | ((data[pos[0] + 2] & 0xFF) << 8) | (data[pos[0] + 3] & 0xFF);
            pos[0] += 4;
            return value;
        }

        private static String quote(final String raw) {
            final StringBuilder sb = new StringBuilder(raw.length() + 2);
            sb.append('"');
            for (int i = 0; i < raw.length(); i++) {
                final char c = raw.charAt(i);
                if (c == '"' || c == '\\') {
                    sb.append('\\');
                }
                sb.append(c);
            }
            return sb.append('"').toString();
        }
    }
}
