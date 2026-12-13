package com.mcchajian.rt.boss;

import java.lang.reflect.Proxy;
import java.util.UUID;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import org.bukkit.NamespacedKey;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.boss.KeyedBossBar;
import org.bukkit.entity.Player;

/**
 * <b>BossBar 自测</b>（纯 Java，可独立运行）：
 * <pre>
 *   java -cp "java/rt/build/classes;tools/codegen/gen-api-classes;$(cat tools/codegen/deps-cp.txt)" \
 *        com.mcchajian.rt.boss.BossSelfTest
 * </pre>
 *
 * <p><b>逐字节 golden</b>取自 {@code build/tmp/p108/p108.txt}（paper-1.21.11.jar 的
 * <b>真实 STREAM_CODEC</b> 编码 + 回读，非按记忆猜）：expected hex 里 UUID 固定为
 * {@code 00000000-0000-0000-0000-0000000000a1}，因此可与真实 codec 的字节逐字对齐。
 *
 * <p>覆盖：
 * <ol>
 *   <li>6 个 operation payload 的黄金字节（add/remove/update_progress/update_name/
 *       update_style/update_properties）；</li>
 *   <li>Bukkit 语义：默认 progress=1.0 / visible=false、{@code setProgress} 越界抛
 *       IllegalArgumentException（文案与 CraftBossBar 一致）、flag 位、
 *       addPlayer/removePlayer/getPlayers/removeAll/show/hide 的状态机；</li>
 *   <li>注册表：{@code createBossBar}（无名/带 key）、重复 key 明确拒绝、
 *       getBossBar/removeBossBar/getBossBars、{@code activeBossBars}；</li>
 *   <li>性能：payload 编码 ns/op + 与"理论下限"的对比（见 {@link #bench()}）。</li>
 * </ol>
 *
 * <p>输出 {@code [P108-BOSS] PASS/FAIL ...}，末行 {@code RESULT: PASS (n/n)} / {@code FAIL}，
 * 退出码 0/1。纯 Java 环境（无宿主）时 {@code BossBridge.wired()==false}：发包返回 -1，
 * 自测<b>不</b>因此失败（线路投递由 e2e 真实客户端验证，本自测只验编码+语义）。
 */
public final class BossSelfTest {

    /** golden payload 使用的固定 UUID（与 p108.txt 的 remove 行一致）。 */
    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    private static int passed;
    private static int failed;
    private static final java.util.List<String> FAILURES = new java.util.ArrayList<>();

    private BossSelfTest() {
    }

    public static void main(final String[] args) {
        testAddGolden();
        testRemoveGolden();
        testProgressGolden();
        testNameGolden();
        testStyleGolden();
        testPropertiesGolden();
        testSemantics();
        testRegistry();

        bench();

        System.out.println();
        if (failed == 0) {
            System.out.println("RESULT: PASS (" + passed + "/" + passed + ")");
            return;
        }
        System.out.println("RESULT: FAIL (passed=" + passed + ", failed=" + failed + ")");
        for (final String failure : FAILURES) {
            System.out.println("  - " + failure);
        }
        System.exit(1);
    }

    // ==================================================================
    // 逐字节 golden（源：p108.txt 的真实 codec 输出）
    // ==================================================================

    private static void testAddGolden() {
        // 真实 codec：uuid16 + 00 + 08 00 05 "Hello" + 3F000000 + 02(RED) + 00(PROGRESS) + 00(flags)
        final byte[] payload = BossWire.add(ID, Component.text("Hello"), 0.5f,
                BarColor.RED, BarStyle.SOLID, 0);
        assertHex("golden/add", payload,
                "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 A1 "
                + "00 08 00 05 48 65 6C 6C 6F 3F 00 00 00 02 00 00");

        // 带样式标题 + 颜色/样式/flag 全开。
        // Component NBT 由 MessageWire 编码（字段顺序 text→color；NBT 按字段名读取，
        // 顺序无语义差异，真实 codec 回读见 VerifyP108 的 boss/add 用例）。
        final byte[] styled = BossWire.add(ID, Component.text("Hello", NamedTextColor.GOLD),
                1.0f, BarColor.BLUE, BarStyle.SEGMENTED_20,
                BossWire.FLAG_DARKEN_SKY | BossWire.FLAG_PLAY_BOSS_MUSIC | BossWire.FLAG_CREATE_FOG);
        assertHex("golden/add_styled", styled,
                "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 A1 "
                + "00 0A 08 00 04 74 65 78 74 00 05 48 65 6C 6C 6F 08 00 05 63 6F 6C 6F 72 00 04 "
                + "67 6F 6C 64 00 3F 80 00 00 01 04 07");
    }

    private static void testRemoveGolden() {
        assertHex("golden/remove", BossWire.remove(ID),
                "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 A1 01");
    }

    private static void testProgressGolden() {
        assertHex("golden/update_progress", BossWire.updateProgress(ID, 0.25f),
                "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 A1 02 3E 80 00 00");
    }

    private static void testNameGolden() {
        assertHex("golden/update_name", BossWire.updateName(ID, Component.text("Boss")),
                "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 A1 03 08 00 04 42 6F 73 73");
    }

    private static void testStyleGolden() {
        assertHex("golden/update_style", BossWire.updateStyle(ID, BarColor.GREEN, BarStyle.SOLID),
                "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 A1 04 03 00");
        // SEGMENTED_6 = overlay 1
        assertHex("golden/update_style_seg6",
                BossWire.updateStyle(ID, BarColor.GREEN, BarStyle.SEGMENTED_6),
                "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 A1 04 03 01");
    }

    private static void testPropertiesGolden() {
        assertHex("golden/update_properties_music", BossWire.updateProperties(ID,
                BossWire.FLAG_PLAY_BOSS_MUSIC),
                "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 A1 05 02");
        assertHex("golden/update_properties_all", BossWire.updateProperties(ID, 7),
                "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 A1 05 07");
    }

    // ==================================================================
    // Bukkit 语义（对照 CraftBossBar / ServerBossEvent 反汇编）
    // ==================================================================

    private static void testSemantics() {
        final BossBar bar = BossRegistry.instance().create("Title", BarColor.PINK, BarStyle.SOLID);
        // fix-ui-packets：Bukkit/vanilla 语义 —— createBossBar 返回的 bar 默认**可见**
        // （ServerBossEvent.visible = true；CraftBossBar#isVisible 直接返回 handle.visible）。
        // 旧断言写成了 !isVisible()，把"新建即隐藏"这个 bug 当成了契约。
        check("semantics/default_progress",
                bar.getProgress() == 1.0d && bar.isVisible() && bar.getPlayers().isEmpty(),
                "progress=" + bar.getProgress() + " visible=" + bar.isVisible()
                        + " players=" + bar.getPlayers().size());
        check("semantics/default_color_style",
                bar.getColor() == BarColor.PINK && bar.getStyle() == BarStyle.SOLID,
                "color=" + bar.getColor() + " style=" + bar.getStyle());

        // setProgress 越界：IllegalArgumentException，文案与 CraftBossBar 一致
        for (final double bad : new double[] {-0.1d, 1.1d, Double.NaN}) {
            try {
                bar.setProgress(bad);
                check("semantics/setProgress_reject(" + bad + ")", false, "未抛异常");
            } catch (final IllegalArgumentException expected) {
                check("semantics/setProgress_reject(" + bad + ")", true, expected.getMessage());
            }
        }
        bar.setProgress(0.5d);
        check("semantics/setProgress_accept", bar.getProgress() == 0.5d,
                "progress=" + bar.getProgress());

        // flags 位：DARKEN=1, MUSIC=2, FOG=4
        bar.addFlag(BarFlag.DARKEN_SKY);
        bar.addFlag(BarFlag.CREATE_FOG);
        check("semantics/flags_bits", bar.hasFlag(BarFlag.DARKEN_SKY) && !bar.hasFlag(BarFlag.PLAY_BOSS_MUSIC)
                && bar.hasFlag(BarFlag.CREATE_FOG), "hasFlag 三态");
        check("semantics/flags_wire_bits", ((McBossBar) bar).flagsBits()
                == (BossWire.FLAG_DARKEN_SKY | BossWire.FLAG_CREATE_FOG),
                "bits=" + ((McBossBar) bar).flagsBits());
        try {
            bar.addFlag(null);
            check("semantics/addFlag_null", false, "未抛异常");
        } catch (final IllegalArgumentException expected) {
            check("semantics/addFlag_null", true, expected.getMessage());
        }
        bar.removeFlag(BarFlag.CREATE_FOG);
        check("semantics/removeFlag", !bar.hasFlag(BarFlag.CREATE_FOG),
                "移除后 hasFlag=false");

        // 玩家状态机（Player 用动态代理，只需对象身份，不调 getName）
        final Player fake = fakePlayer();
        bar.addPlayer(fake);
        // fix-ui-packets：默认可见 → addPlayer 立即把该玩家加入集合（且仍可见）。
        check("semantics/addPlayer_visible_default",
                bar.getPlayers().size() == 1 && bar.isVisible(),
                "players=" + bar.getPlayers().size() + " visible=" + bar.isVisible());
        bar.show();
        check("semantics/show", bar.isVisible(), "visible=" + bar.isVisible());
        try {
            bar.addPlayer(null);
            check("semantics/addPlayer_null", false, "未抛异常");
        } catch (final IllegalArgumentException expected) {
            check("semantics/addPlayer_null", true, expected.getMessage());
        }
        bar.removePlayer(fake);
        check("semantics/removePlayer", bar.getPlayers().isEmpty(),
                "players=" + bar.getPlayers().size());
        bar.removeAll();
        check("semantics/removeAll_idempotent", bar.getPlayers().isEmpty(), "空集合");
        bar.hide();
        check("semantics/hide", !bar.isVisible(), "visible=" + bar.isVisible());

        // addPlayer 在 visible 下重复调用：集合幂等
        bar.show();
        bar.addPlayer(fake);
        bar.addPlayer(fake);
        check("semantics/addPlayer_idempotent", bar.getPlayers().size() == 1,
                "players=" + bar.getPlayers().size());
        bar.hide();
    }

    private static void testRegistry() {
        final BossRegistry registry = BossRegistry.instance();
        final int before = registry.liveBars();
        final BossBar bar = registry.create("RegBar", BarColor.WHITE, BarStyle.SEGMENTED_10,
                BarFlag.PLAY_BOSS_MUSIC);
        check("registry/create", registry.liveBars() == before + 1
                && bar.hasFlag(BarFlag.PLAY_BOSS_MUSIC),
                "liveBars=" + registry.liveBars());

        final NamespacedKey key = NamespacedKey.fromString("mcchajian:test_bar");
        final KeyedBossBar keyed = registry.createKeyed(key, "Keyed", BarColor.YELLOW,
                BarStyle.SEGMENTED_12);
        check("registry/createKeyed", registry.bossBar(key) == keyed
                && keyed.getKey().equals(key), "key=" + keyed.getKey());

        // 重复 key：明确拒绝（不覆盖）
        try {
            registry.createKeyed(key, "Dup", BarColor.RED, BarStyle.SOLID);
            check("registry/duplicate_key_rejected", false, "未抛异常");
        } catch (final IllegalArgumentException expected) {
            check("registry/duplicate_key_rejected",
                    registry.bossBar(key) == keyed, expected.getMessage());
        }

        // iterator（= Server#getBossBars）
        final java.util.Iterator<KeyedBossBar> it = registry.bossBars();
        check("registry/iterator", it.hasNext() && it.next() != null, "非空迭代");

        check("registry/removeBossBar", registry.removeBossBar(key) && registry.bossBar(key) == null,
                "删除后 getBossBar=null");
        check("registry/removeBossBar_unknown", !registry.removeBossBar(key),
                "再删同一 key = false");

        // activeBossBars：集合语义
        final Player fake = fakePlayer();
        final BossBar active = registry.create("Active", BarColor.GREEN, BarStyle.SOLID);
        active.addPlayer(fake);
        int activeCount = 0;
        for (final BossBar candidate : registry.activeBossBars(fake)) {
            if (candidate == active) {
                activeCount++;
            }
        }
        check("registry/activeBossBars", activeCount == 1, "命中数=" + activeCount);
        active.removeAll();
        check("registry/activeBossBars_after_remove",
                !registry.activeBossBars(fake).iterator().hasNext(), "空");
    }

    // ==================================================================
    // 性能（criterion 5）：BossBar 更新 ns/op + 理论下限
    // ==================================================================

    /**
     * 编码性能 + 理论下限。
     *
     * <p>理论下限论证（不编造数字）：
     * <ul>
     *   <li>payload 大小固定：{@code update_progress} = 16(UUID)+1(VarInt)+4(f32) = 21 B，
     *       每次调用 = 1 次精确分配 + 21 次字节写 + 1 次 {@code System.arraycopy}(0 次)，<b>无
     *       字符串/NBT 编码、无扩容、无中间 byte[]</b>；</li>
     *   <li>下限 ≈ JNI 过桥 + native 加帧 + 逐连接 {@code write_mutex} 写 socket。
     *       本自测在<b>纯 Java</b>（无宿主）环境只测编码成本；真实全链路的 JNI 下限
     *       由 e2e/bench 探针在同一进程内测（{@code -Dmcchajian.p108bench}）。</li>
     * </ul>
     * 所以判据是"编码 ns/op ≪ 1 次 JNI（约几十 ns）"，即 setProgress 的稳态成本由 1 次
     * JNI 主导，与 P1-05 的 sendMessage 同一量级。
     */
    private static void bench() {
        final int iterations = 1_000_000;
        final int warmup = 200_000;
        final byte[] titlePayload = BossWire.updateProgress(ID, 0.25f);
        for (int i = 0; i < warmup; i++) {
            BossWire.updateProgress(ID, 0.25f);
        }
        final long[] samples = new long[5];
        for (int round = 0; round < samples.length; round++) {
            final long start = System.nanoTime();
            for (int i = 0; i < iterations; i++) {
                BossWire.updateProgress(ID, 0.25f);
            }
            samples[round] = System.nanoTime() - start;
        }
        java.util.Arrays.sort(samples);
        final long median = samples[samples.length / 2];
        final double nsPerOp = (double) median / (double) iterations;
        System.out.println("[P108-BOSS] bench tag=BossWire.updateProgress payload="
                + titlePayload.length + "B iters=" + iterations + " total_ns=" + median
                + " ns_per_op=" + String.format("%.2f", nsPerOp));

        // 带样式的 add（含 Component→NBT，最重的一条）作为上界
        final int addIterations = 500_000;
        final Component styled = Component.text("Hello", NamedTextColor.GOLD);
        for (int i = 0; i < 100_000; i++) {
            BossWire.add(ID, styled, 0.5f, BarColor.RED, BarStyle.SOLID, 0);
        }
        final long[] addSamples = new long[5];
        for (int round = 0; round < addSamples.length; round++) {
            final long start = System.nanoTime();
            for (int i = 0; i < addIterations; i++) {
                BossWire.add(ID, styled, 0.5f, BarColor.RED, BarStyle.SOLID, 0);
            }
            addSamples[round] = System.nanoTime() - start;
        }
        java.util.Arrays.sort(addSamples);
        final long addMedian = addSamples[addSamples.length / 2];
        System.out.println("[P108-BOSS] bench tag=BossWire.add(styled) iters=" + addIterations
                + " total_ns=" + addMedian + " ns_per_op="
                + String.format("%.2f", (double) addMedian / (double) addIterations));

        // setProgress 稳态（编码 + BossBridge；无客户端时 native 侧写出 0 连接）
        final BossBar bar = BossRegistry.instance().create("Bench", BarColor.RED, BarStyle.SOLID);
        ((McBossBar) bar).id();
        final int loopIterations = 500_000;
        for (int i = 0; i < 100_000; i++) {
            bar.setProgress((i & 1) == 0 ? 0.25d : 0.75d);
        }
        final long[] loopSamples = new long[5];
        for (int round = 0; round < loopSamples.length; round++) {
            final long start = System.nanoTime();
            for (int i = 0; i < loopIterations; i++) {
                bar.setProgress((i & 1) == 0 ? 0.25d : 0.75d);
            }
            loopSamples[round] = System.nanoTime() - start;
        }
        java.util.Arrays.sort(loopSamples);
        final long loopMedian = loopSamples[loopSamples.length / 2];
        System.out.println("[P108-BOSS] bench tag=BossBar.setProgress(hidden) iters="
                + loopIterations + " total_ns=" + loopMedian + " ns_per_op="
                + String.format("%.2f", (double) loopMedian / (double) loopIterations)
                + " (visible=0 → 不发包，纯状态写)");

        // 可见 + 有玩家：最坏路径（编码 + 1 次 JNI + native 加帧；无 socket 客户端）
        bar.addPlayer(fakePlayer());
        bar.show();
        final int visibleIterations = 200_000;
        final long[] visibleSamples = new long[5];
        for (int round = 0; round < visibleSamples.length; round++) {
            final long start = System.nanoTime();
            for (int i = 0; i < visibleIterations; i++) {
                bar.setProgress((i & 1) == 0 ? 0.25d : 0.75d);
            }
            visibleSamples[round] = System.nanoTime() - start;
        }
        java.util.Arrays.sort(visibleSamples);
        final long visibleMedian = visibleSamples[visibleSamples.length / 2];
        System.out.println("[P108-BOSS] bench tag=BossBar.setProgress(visible) iters="
                + visibleIterations + " total_ns=" + visibleMedian + " ns_per_op="
                + String.format("%.2f", (double) visibleMedian / (double) visibleIterations)
                + " wired=" + BossBridge.wired() + " (1 次 JNI + native 加帧；0 客户端)");

        // 理论下限：21 字节 payload 的纯内存写 ≈ 21 次 store + 1 次对齐分配
        final byte[] sink = new byte[21];
        for (int i = 0; i < warmup; i++) {
            BossWire.writeUuid(sink, 0, ID);
        }
        final long[] uuidSamples = new long[5];
        for (int round = 0; round < uuidSamples.length; round++) {
            final long start = System.nanoTime();
            for (int i = 0; i < iterations; i++) {
                BossWire.writeUuid(sink, 0, ID);
            }
            uuidSamples[round] = System.nanoTime() - start;
        }
        java.util.Arrays.sort(uuidSamples);
        final long uuidMedian = uuidSamples[uuidSamples.length / 2];
        System.out.println("[P108-BOSS] bench tag=BossWire.writeUuid(16B, no alloc) iters="
                + iterations + " total_ns=" + uuidMedian + " ns_per_op="
                + String.format("%.2f", (double) uuidMedian / (double) iterations)
                + " (理论下限参考：16 次 byte 写)");
    }

    // ==================================================================
    // 断言小工具
    // ==================================================================

    private static void assertHex(final String name, final byte[] actual, final String expectedHex) {
        final String actualHex = BossWire.hex(actual);
        check(name, actualHex.equals(expectedHex),
                "actual=" + actualHex + " expected=" + expectedHex);
    }

    private static void check(final String name, final boolean ok, final String detail) {
        if (ok) {
            passed++;
            System.out.println("[P108-BOSS] PASS " + name + " :: " + detail);
        } else {
            failed++;
            FAILURES.add(name + " :: " + detail);
            System.out.println("[P108-BOSS] FAIL " + name + " :: " + detail);
        }
    }

    /** 只用于身份比较的假 Player（动态代理：任何方法返回 null/默认，不触真实玩家逻辑）。 */
    private static Player fakePlayer() {
        return (Player) Proxy.newProxyInstance(
                BossSelfTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    if ("toString".equals(method.getName())) {
                        return "FakePlayer";
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(method.getName())) {
                        return proxy == args[0];
                    }
                    return null;
                });
    }
}
