// ============================================================================
//  org.bukkit.inventory.meta.trim.TrimPattern —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//
//  数据真源：reference/mcdata/trim_patterns.json（1.21.11 客户端 jar 的 data/minecraft/**，由
//  build/tmp/bukkit-uoe4/tools/export_mcdata4.py 导出，可复跑）。
//  方法语义：与 paper-api 字节码 + Paper 服务端 CraftTrimPattern 逐指令对照。
//  生成器：build/tmp/bukkit-uoe4/tools/gen_java_data_classes.py（勿手改生成段）
// ============================================================================
package org.bukkit.inventory.meta.trim;

public interface TrimPattern extends org.bukkit.Keyed, org.bukkit.Translatable {

    /** {@code minecraft:bolt}（注册表 id=0）。 */
    TrimPattern BOLT = TrimPatternSupport.make(0);

    /** {@code minecraft:coast}（注册表 id=1）。 */
    TrimPattern COAST = TrimPatternSupport.make(1);

    /** {@code minecraft:dune}（注册表 id=2）。 */
    TrimPattern DUNE = TrimPatternSupport.make(2);

    /** {@code minecraft:eye}（注册表 id=3）。 */
    TrimPattern EYE = TrimPatternSupport.make(3);

    /** {@code minecraft:flow}（注册表 id=4）。 */
    TrimPattern FLOW = TrimPatternSupport.make(4);

    /** {@code minecraft:host}（注册表 id=5）。 */
    TrimPattern HOST = TrimPatternSupport.make(5);

    /** {@code minecraft:raiser}（注册表 id=6）。 */
    TrimPattern RAISER = TrimPatternSupport.make(6);

    /** {@code minecraft:rib}（注册表 id=7）。 */
    TrimPattern RIB = TrimPatternSupport.make(7);

    /** {@code minecraft:sentry}（注册表 id=8）。 */
    TrimPattern SENTRY = TrimPatternSupport.make(8);

    /** {@code minecraft:shaper}（注册表 id=9）。 */
    TrimPattern SHAPER = TrimPatternSupport.make(9);

    /** {@code minecraft:silence}（注册表 id=10）。 */
    TrimPattern SILENCE = TrimPatternSupport.make(10);

    /** {@code minecraft:snout}（注册表 id=11）。 */
    TrimPattern SNOUT = TrimPatternSupport.make(11);

    /** {@code minecraft:spire}（注册表 id=12）。 */
    TrimPattern SPIRE = TrimPatternSupport.make(12);

    /** {@code minecraft:tide}（注册表 id=13）。 */
    TrimPattern TIDE = TrimPatternSupport.make(13);

    /** {@code minecraft:vex}（注册表 id=14）。 */
    TrimPattern VEX = TrimPatternSupport.make(14);

    /** {@code minecraft:ward}（注册表 id=15）。 */
    TrimPattern WARD = TrimPatternSupport.make(15);

    /** {@code minecraft:wayfinder}（注册表 id=16）。 */
    TrimPattern WAYFINDER = TrimPatternSupport.make(16);

    /** {@code minecraft:wild}（注册表 id=17）。 */
    TrimPattern WILD = TrimPatternSupport.make(17);


    private static TrimPattern getTrimPattern(final String name) {
        return TrimPatternSupport.byKeyPath(name);
    }

    net.kyori.adventure.text.Component description();

    String getTranslationKey();

    @Override
    org.bukkit.NamespacedKey getKey();

    @Override
    default net.kyori.adventure.key.Key key() { return getKey(); }
}

/** TrimPattern 真实数据表（wire 顺序 = 数据文件按 key 字典序）。 */
final class TrimPatternSupport {

    private static final int N = 18;

    /** 每行：name, keyPath, translationKey, decal, id。 */
    private static final Object[] DATA = {
                "BOLT", "bolt", "trim_pattern.minecraft.bolt", false, 0,
                "COAST", "coast", "trim_pattern.minecraft.coast", false, 1,
                "DUNE", "dune", "trim_pattern.minecraft.dune", false, 2,
                "EYE", "eye", "trim_pattern.minecraft.eye", false, 3,
                "FLOW", "flow", "trim_pattern.minecraft.flow", false, 4,
                "HOST", "host", "trim_pattern.minecraft.host", false, 5,
                "RAISER", "raiser", "trim_pattern.minecraft.raiser", false, 6,
                "RIB", "rib", "trim_pattern.minecraft.rib", false, 7,
                "SENTRY", "sentry", "trim_pattern.minecraft.sentry", false, 8,
                "SHAPER", "shaper", "trim_pattern.minecraft.shaper", false, 9,
                "SILENCE", "silence", "trim_pattern.minecraft.silence", false, 10,
                "SNOUT", "snout", "trim_pattern.minecraft.snout", false, 11,
                "SPIRE", "spire", "trim_pattern.minecraft.spire", false, 12,
                "TIDE", "tide", "trim_pattern.minecraft.tide", false, 13,
                "VEX", "vex", "trim_pattern.minecraft.vex", false, 14,
                "WARD", "ward", "trim_pattern.minecraft.ward", false, 15,
                "WAYFINDER", "wayfinder", "trim_pattern.minecraft.wayfinder", false, 16,
                "WILD", "wild", "trim_pattern.minecraft.wild", false, 17
    };

    static final TrimPattern[] VALUES = new TrimPattern[N];

    private static final java.util.Map<String, TrimPattern> BY_KEY_PATH =
            new java.util.HashMap<>(N * 2);

    static {
        for (int i = 0; i < N; i++) {
            int p = i * 5;
            final TrimPattern pattern = new Impl(
                    (String) DATA[p], (String) DATA[p + 1], (String) DATA[p + 2],
                    (Boolean) DATA[p + 3], (int) DATA[p + 4]);
            VALUES[i] = pattern;
            BY_KEY_PATH.put((String) DATA[p + 1], pattern);
        }
    }

    private TrimPatternSupport() {
    }

    static TrimPattern make(final int i) { return VALUES[i]; }

    static TrimPattern byKeyPath(final String path) { return BY_KEY_PATH.get(path); }

    private static final class Impl implements TrimPattern {

        private final String name;
        private final String path;
        private final String translationKey;
        private final boolean decal;
        private final int id;
        private final org.bukkit.NamespacedKey key;

        Impl(final String name, final String path, final String translationKey,
                final boolean decal, final int id) {
            this.name = name;
            this.path = path;
            this.translationKey = translationKey;
            this.decal = decal;
            this.id = id;
            this.key = org.bukkit.NamespacedKey.minecraft(path);
        }

        @Override
        public org.bukkit.NamespacedKey getKey() { return key; }

        @Override
        public net.kyori.adventure.key.Key key() { return key; }

        @Override
        public String getTranslationKey() { return translationKey; }

        @Override
        public net.kyori.adventure.text.Component description() {
            return net.kyori.adventure.text.Component.translatable(translationKey);
        }

        @Override
        public String toString() { return "TrimPattern:" + name; }
    }
}
