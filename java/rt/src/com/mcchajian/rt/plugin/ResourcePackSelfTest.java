package com.mcchajian.rt.plugin;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

/**
 * P1-09 资源包线缆自测（可独立运行；不进默认启动路径）。
 *
 * <p>运行：
 * <pre>
 * CP="java/rt/build/classes;tools/codegen/gen-api-classes;$(cat tools/codegen/deps-cp.txt)"
 * java -cp "$CP" com.mcchajian.rt.plugin.ResourcePackSelfTest
 * </pre>
 *
 * <p>断言来源 = {@code build/tmp/p109/p109.txt}（paper-1.21.11.jar 真实
 * {@code ClientboundResourcePackPushPacket/ResourcePackPopPacket.STREAM_CODEC} 实测
 * 编码）。这里只断言线缆字节；真实客户端收包在 {@code probe_respack.py} 里做。
 *
 * <p>性能：测 {@link ResourcePackWire#push}/{@link ResourcePackWire#pop} 的
 * ns/op 与每次分配字节数（编码是热路径上的唯一 Java 侧成本）。
 */
public final class ResourcePackSelfTest {

    private static int passed;
    private static int failed;

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final String URL = "http://127.0.0.1:8000/pack.zip";
    private static final String URL_EMOJI = "http://127.0.0.1/\uD83D\uDE00.zip";
    private static final String HASH40 = "0123456789ABCDEF0123456789ABCDEF01234567";

    // p109.txt 实测 golden（逐字节）
    private static final String GOLDEN_PUSH_NO_PROMPT =
            "000000000000000000000000000000C1"
                    + "1E687474703A2F2F3132372E302E302E313A383030302F7061636B2E7A6970"
                    + "000000";
    private static final String GOLDEN_PUSH_HASH_REQUIRED =
            "000000000000000000000000000000C1"
                    + "1E687474703A2F2F3132372E302E302E313A383030302F7061636B2E7A6970"
                    + "283031323334353637383941424344454630313233343536373839414243444546"
                    + "3031323334353637"
                    + "0100";
    private static final String GOLDEN_PUSH_PROMPT =
            "000000000000000000000000000000C1"
                    + "1E687474703A2F2F3132372E302E302E313A383030302F7061636B2E7A6970"
                    + "0000"
                    + "01"
                    + "0800084A6F696E206E6F77";
    private static final String GOLDEN_POP_ID =
            "01000000000000000000000000000000C1";
    private static final String GOLDEN_POP_ALL = "00";
    private static final String GOLDEN_PUSH_EMOJI =
            "000000000000000000000000000000C1"
                    + "19687474703A2F2F3132372E302E302E312FF09F98802E7A6970"
                    + "000000";

    private ResourcePackSelfTest() {
    }

    public static void main(final String[] args) throws Exception {
        testPushGolden();
        testPopGolden();
        testHash();
        testValidation();
        testPromptStyles();
        testEmoji();
        testLongUrl();
        bench();

        System.out.printf("[respack.selftest] RESULT: %s (%d/%d)%n",
                (failed == 0) ? "PASS" : "FAIL", passed, passed + failed);
        if (failed != 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ 断言

    private static void check(final boolean ok, final String what, final String detail) {
        if (ok) {
            passed++;
            System.out.println("[respack.selftest] PASS " + what + ((detail == null) ? ""
                    : ("  " + detail)));
        } else {
            failed++;
            System.out.println("[respack.selftest] FAIL " + what + "-" + detail);
        }
    }

    private static void testPushGolden() {
        final String noPrompt = ResourcePackWire.hexCompact(ResourcePackWire.push(
                ID, URL, "", false, null));
        check(noPrompt.equalsIgnoreCase(GOLDEN_PUSH_NO_PROMPT), "push(url, hash=\"\", required=false)",
                "hex=" + noPrompt);
        final String hashRequired = ResourcePackWire.hexCompact(ResourcePackWire.push(
                ID, URL, HASH40, true, null));
        check(hashRequired.equalsIgnoreCase(GOLDEN_PUSH_HASH_REQUIRED), "push(hash=40hex, required=true)",
                "hex=" + hashRequired);
        final String prompt = ResourcePackWire.hexCompact(ResourcePackWire.push(
                ID, URL, "", false, Component.text("Join now")));
        check(prompt.equalsIgnoreCase(GOLDEN_PUSH_PROMPT), "push(prompt=literal(Join now))",
                "hex=" + prompt);
        final byte[] noPromptPayload = ResourcePackWire.push(ID, URL, "", false, null);
        check(noPromptPayload.length == 50, "push(no prompt) 固定 50B（无提示不下发）",
                "len=" + noPromptPayload.length);
    }

    private static void testPopGolden() {
        final String popId = ResourcePackWire.hexCompact(ResourcePackWire.pop(ID));
        check(popId.equalsIgnoreCase(GOLDEN_POP_ID), "pop(id)", "hex=" + popId);
        final String popAll = ResourcePackWire.hexCompact(ResourcePackWire.pop(null));
        check(popAll.equals(GOLDEN_POP_ALL), "pop(null) = 移除全部", "hex=" + popAll);
    }

    private static void testHash() {
        final byte[] sha1 = new byte[20];
        for (int i = 0; i < 20; i++) {
            sha1[i] = (byte) ((i * 13) & 0xFF);
        }
        final String hex = ResourcePackWire.sha1Hex(sha1);
        check(hex.length() == 40, "sha1Hex 长度 40", "hex=" + hex);
        check(hex.equals(hex.toLowerCase()), "sha1Hex 小写", "hex=" + hex);
        check(ResourcePackWire.sha1Hex(null).isEmpty(), "sha1Hex(null) = \"\"", "");
        final byte[] roundTrip = ResourcePackWire.sha1Bytes(hex);
        check(java.util.Arrays.equals(roundTrip, sha1), "sha1Bytes 往返相等", "");
        check(ResourcePackWire.sha1Bytes(null) == null, "sha1Bytes(null) = null", "");
        check(ResourcePackWire.sha1Bytes("") == null, "sha1Bytes(\"\") = null", "");
        try {
            ResourcePackWire.sha1Hex(new byte[19]);
            check(false, "sha1Hex(19B) 必须 IAE", "");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("20 bytes"), "sha1Hex(19B) IAE",
                    expected.getMessage());
        }
        try {
            ResourcePackWire.sha1Bytes("xyz");
            check(false, "sha1Bytes(非40位) 必须 IAE", "");
        } catch (IllegalArgumentException expected) {
            check(true, "sha1Bytes(非40位) IAE", expected.getMessage());
        }
    }

    private static void testValidation() {
        try {
            ResourcePackWire.push(null, URL, "", false, null);
            check(false, "push(id=null) 必须 IAE", "");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("ID cannot be null"), "push(id=null) IAE",
                    expected.getMessage());
        }
        try {
            ResourcePackWire.push(ID, null, "", false, null);
            check(false, "push(url=null) 必须 IAE", "");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("URL cannot be null"), "push(url=null) IAE",
                    expected.getMessage());
        }
        try {
            ResourcePackWire.push(ID, URL, "0123456789" + "0123456789" + "0123456789"
                    + "0123456789" + "0", false, null);
            check(false, "push(hash>40) 必须 IAE", "");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("40"), "push(hash>40) IAE",
                    expected.getMessage());
        }
    }

    private static void testPromptStyles() {
        // NBT 字段顺序与 vanilla 不同（vanilla 按字母序；MessageWire 按"内容在前、
        // 样式在后"），但 NBT compound 按字段名解析，语义等价。这里断言结构完整：
        // 含 color=red、bold=1、text 三个字段，且裸文本 prompt 与 golden 逐字节相等
        // （上面已断言）。真实客户端收到的效果由 probe_respack.py 断言。
        final Component styled = Component.text("Please accept")
                .color(NamedTextColor.RED).decorate(TextDecoration.BOLD);
        final byte[] payload = ResourcePackWire.push(ID, URL, "", true, styled);
        final String hex = ResourcePackWire.hexCompact(payload);
        check(hex.contains("0003726564"), "styled prompt 含 color=red", "hex=" + hex);
        check(hex.contains("626f6c6401"), "styled prompt 含 bold=1", "");
        check(hex.contains("74657874"), "styled prompt 含 text 字段", "");
        check(payload[47] == 0 && payload[48] == 1 && payload[49] == 1,
                "hash=空/required=true/有 prompt 三连标志", "47..49=" + payload[47] + "/"
                        + payload[48] + "/" + payload[49]);
    }

    private static void testEmoji() {
        final String hex = ResourcePackWire.hexCompact(ResourcePackWire.push(
                ID, URL_EMOJI, "", false, null));
        check(hex.equalsIgnoreCase(GOLDEN_PUSH_EMOJI), "url 含 emoji 用标准 UTF-8（非 CESU-8）",
                "hex=" + hex);
    }

    private static void testLongUrl() {
        final StringBuilder longUrl = new StringBuilder("http://127.0.0.1:8000/");
        for (int i = 0; i < 200; i++) {
            longUrl.append('a');
        }
        longUrl.append(".zip");
        final byte[] payload = ResourcePackWire.push(ID, longUrl.toString(), "", false, null);
        // uuid16 + varint(2 字节) + url(215) + hash varint(1) + 0 + bool(1) + bool(1)
        check(payload.length == 16 + 2 + longUrl.length() + 1 + 1 + 1,
                "长 url varint 长度 = 2 字节、精确总长", "len=" + payload.length);
    }

    // ------------------------------------------------------------------ 性能

    private static void bench() {
        final String url = "http://127.0.0.1:8000/pack.zip";
        final Component prompt = Component.text("Join the server!").color(NamedTextColor.GOLD);
        final String hash = "7a4b9c0d1e2f30415263748596a7b8c9d0e1f203";
        final int warmup = 200_000;
        final int iterations = 2_000_000;

        long sink = 0L;
        for (int i = 0; i < warmup; i++) {
            sink += ResourcePackWire.push(ID, url, hash, true, prompt).length;
        }
        final long t0 = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            sink += ResourcePackWire.push(ID, url, hash, true, prompt).length;
        }
        final long elapsed = System.nanoTime() - t0;
        if (sink == 42L) {
            System.out.println("[respack.selftest] sink=" + sink);
        }
        final double nsPerOp = (double) elapsed / iterations;
        System.out.printf("[respack.selftest] bench push(with prompt) ns_per_op=%.2f "
                + "iters=%d payload_bytes=%d%n", nsPerOp, iterations,
                ResourcePackWire.push(ID, url, hash, true, prompt).length);

        long sink2 = 0L;
        for (int i = 0; i < warmup; i++) {
            sink2 += ResourcePackWire.push(ID, url, hash, false, null).length;
        }
        final long t1 = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            sink2 += ResourcePackWire.push(ID, url, hash, false, null).length;
        }
        final long elapsed2 = System.nanoTime() - t1;
        if (sink2 == 42L) {
            System.out.println("[respack.selftest] sink2=" + sink2);
        }
        System.out.printf("[respack.selftest] bench push(no prompt) ns_per_op=%.2f iters=%d%n",
                (double) elapsed2 / iterations, iterations);

        long sink3 = 0L;
        for (int i = 0; i < warmup * 5; i++) {
            sink3 += ResourcePackWire.pop(ID).length;
        }
        final long t2 = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            sink3 += ResourcePackWire.pop(ID).length;
        }
        final long elapsed3 = System.nanoTime() - t2;
        if (sink3 == 42L) {
            System.out.println("[respack.selftest] sink3=" + sink3);
        }
        System.out.printf("[respack.selftest] bench pop ns_per_op=%.2f iters=%d%n",
                (double) elapsed3 / iterations, iterations);

        // 每次编码的堆分配量（唯一真源：单次精确分配 payload；无中间数组/无扩容）。
        final long allocStart = allocatedBytes();
        long sink4 = 0L;
        for (int i = 0; i < 1_000_000; i++) {
            sink4 += ResourcePackWire.push(ID, url, hash, true, null).length;
        }
        final long allocDelta = allocatedBytes() - allocStart;
        if (sink4 == 42L) {
            System.out.println("[respack.selftest] sink4=" + sink4);
        }
        System.out.printf("[respack.selftest] bench push(no prompt) alloc_bytes_per_op=%.1f "
                + "(payload=%dB)%n", (double) allocDelta / 1_000_000.0,
                ResourcePackWire.push(ID, url, hash, true, null).length);
    }

    /** 当前线程累计分配字节（HotSpot com.sun.management.ThreadMXBean）。 */
    private static long allocatedBytes() {
        try {
            final java.lang.management.ThreadMXBean mx =
                    java.lang.management.ManagementFactory.getThreadMXBean();
            if (mx instanceof com.sun.management.ThreadMXBean) {
                return ((com.sun.management.ThreadMXBean) mx)
                        .getCurrentThreadAllocatedBytes();
            }
        } catch (Throwable ignored) {
            // 非 HotSpot 环境：返回 -1（本自测只在宿主 JDK21 上跑）
        }
        return -1L;
    }
}
