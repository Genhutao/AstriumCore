// ============================================================================
//  org.bukkit.inventory.meta.trim.TrimMaterial —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//
//  数据真源：reference/mcdata/trim_materials.json（1.21.11 客户端 jar 的 data/minecraft/**，由
//  build/tmp/bukkit-uoe4/tools/export_mcdata4.py 导出，可复跑）。
//  方法语义：与 paper-api 字节码 + Paper 服务端 CraftTrimMaterial 逐指令对照。
//  生成器：build/tmp/bukkit-uoe4/tools/gen_java_data_classes.py（勿手改生成段）
// ============================================================================
package org.bukkit.inventory.meta.trim;

public interface TrimMaterial extends org.bukkit.Keyed, org.bukkit.Translatable {

    /** {@code minecraft:amethyst}（注册表 id=0，颜色 {@code #9A5CC6}）。 */
    TrimMaterial AMETHYST = TrimMaterialSupport.make(0);

    /** {@code minecraft:copper}（注册表 id=1，颜色 {@code #B4684D}）。 */
    TrimMaterial COPPER = TrimMaterialSupport.make(1);

    /** {@code minecraft:diamond}（注册表 id=2，颜色 {@code #6EECD2}）。 */
    TrimMaterial DIAMOND = TrimMaterialSupport.make(2);

    /** {@code minecraft:emerald}（注册表 id=3，颜色 {@code #11A036}）。 */
    TrimMaterial EMERALD = TrimMaterialSupport.make(3);

    /** {@code minecraft:gold}（注册表 id=4，颜色 {@code #DEB12D}）。 */
    TrimMaterial GOLD = TrimMaterialSupport.make(4);

    /** {@code minecraft:iron}（注册表 id=5，颜色 {@code #ECECEC}）。 */
    TrimMaterial IRON = TrimMaterialSupport.make(5);

    /** {@code minecraft:lapis}（注册表 id=6，颜色 {@code #416E97}）。 */
    TrimMaterial LAPIS = TrimMaterialSupport.make(6);

    /** {@code minecraft:netherite}（注册表 id=7，颜色 {@code #625859}）。 */
    TrimMaterial NETHERITE = TrimMaterialSupport.make(7);

    /** {@code minecraft:quartz}（注册表 id=8，颜色 {@code #E3D4C4}）。 */
    TrimMaterial QUARTZ = TrimMaterialSupport.make(8);

    /** {@code minecraft:redstone}（注册表 id=9，颜色 {@code #971607}）。 */
    TrimMaterial REDSTONE = TrimMaterialSupport.make(9);

    /** {@code minecraft:resin}（注册表 id=10，颜色 {@code #FC7812}）。 */
    TrimMaterial RESIN = TrimMaterialSupport.make(10);


    private static TrimMaterial getTrimMaterial(final String name) {
        return TrimMaterialSupport.byKeyPath(name);
    }

    net.kyori.adventure.text.Component description();

    String getTranslationKey();

    @Override
    org.bukkit.NamespacedKey getKey();

    @Override
    default net.kyori.adventure.key.Key key() { return getKey(); }
}

/** TrimMaterial 真实数据表（wire 顺序 = 数据文件按 key 字典序）。 */
final class TrimMaterialSupport {

    private static final int N = 11;

    /** 每行：name, keyPath, translationKey, color(#RRGGBB), id。 */
    private static final Object[] DATA = {
                "AMETHYST", "amethyst", "trim_material.minecraft.amethyst", "#9A5CC6", 0,
                "COPPER", "copper", "trim_material.minecraft.copper", "#B4684D", 1,
                "DIAMOND", "diamond", "trim_material.minecraft.diamond", "#6EECD2", 2,
                "EMERALD", "emerald", "trim_material.minecraft.emerald", "#11A036", 3,
                "GOLD", "gold", "trim_material.minecraft.gold", "#DEB12D", 4,
                "IRON", "iron", "trim_material.minecraft.iron", "#ECECEC", 5,
                "LAPIS", "lapis", "trim_material.minecraft.lapis", "#416E97", 6,
                "NETHERITE", "netherite", "trim_material.minecraft.netherite", "#625859", 7,
                "QUARTZ", "quartz", "trim_material.minecraft.quartz", "#E3D4C4", 8,
                "REDSTONE", "redstone", "trim_material.minecraft.redstone", "#971607", 9,
                "RESIN", "resin", "trim_material.minecraft.resin", "#FC7812", 10
    };

    static final TrimMaterial[] VALUES = new TrimMaterial[N];

    private static final java.util.Map<String, TrimMaterial> BY_KEY_PATH =
            new java.util.HashMap<>(N * 2);

    static {
        for (int i = 0; i < N; i++) {
            int p = i * 5;
            final TrimMaterial material = new Impl(
                    (String) DATA[p], (String) DATA[p + 1], (String) DATA[p + 2],
                    (String) DATA[p + 3], (int) DATA[p + 4]);
            VALUES[i] = material;
            BY_KEY_PATH.put((String) DATA[p + 1], material);
        }
    }

    private TrimMaterialSupport() {
    }

    static TrimMaterial make(final int i) { return VALUES[i]; }

    static TrimMaterial byKeyPath(final String path) { return BY_KEY_PATH.get(path); }

    private static final class Impl implements TrimMaterial {

        private final String name;
        private final String path;
        private final String translationKey;
        private final net.kyori.adventure.text.format.TextColor color;
        private final int id;
        private final org.bukkit.NamespacedKey key;

        Impl(final String name, final String path, final String translationKey,
                final String colorHex, final int id) {
            this.name = name;
            this.path = path;
            this.translationKey = translationKey;
            this.color = colorHex == null ? null
                    : net.kyori.adventure.text.format.TextColor.fromHexString(colorHex);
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
            final net.kyori.adventure.text.Component c =
                    net.kyori.adventure.text.Component.translatable(translationKey);
            return color == null ? c : c.color(color);
        }

        @Override
        public String toString() { return "TrimMaterial:" + name; }
    }
}
