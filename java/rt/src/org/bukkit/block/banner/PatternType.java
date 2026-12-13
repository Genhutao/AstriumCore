// ============================================================================
//  org.bukkit.block.banner.PatternType —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//
//  数据真源：reference/mcdata/banner_patterns.json（1.21.11 客户端 jar 的 data/minecraft/**，由
//  build/tmp/bukkit-uoe4/tools/export_mcdata4.py 导出，可复跑）。
//  方法语义：与 paper-api 字节码 + Paper 服务端 CraftPatternType 逐指令对照。
//  生成器：build/tmp/bukkit-uoe4/tools/gen_java_data_classes.py（勿手改生成段）
// ============================================================================
package org.bukkit.block.banner;

public interface PatternType extends org.bukkit.util.OldEnum<PatternType>, org.bukkit.Keyed {

    /** {@code minecraft:base}（identifier={@code b}，注册表 id=0）。 */
    PatternType BASE = PatternTypeSupport.make(0);

    /** {@code minecraft:border}（identifier={@code bo}，注册表 id=1）。 */
    PatternType BORDER = PatternTypeSupport.make(1);

    /** {@code minecraft:bricks}（identifier={@code bri}，注册表 id=2）。 */
    PatternType BRICKS = PatternTypeSupport.make(2);

    /** {@code minecraft:circle}（identifier={@code mc}，注册表 id=3）。 */
    PatternType CIRCLE = PatternTypeSupport.make(3);

    /** {@code minecraft:creeper}（identifier={@code cre}，注册表 id=4）。 */
    PatternType CREEPER = PatternTypeSupport.make(4);

    /** {@code minecraft:cross}（identifier={@code cr}，注册表 id=5）。 */
    PatternType CROSS = PatternTypeSupport.make(5);

    /** {@code minecraft:curly_border}（identifier={@code cbo}，注册表 id=6）。 */
    PatternType CURLY_BORDER = PatternTypeSupport.make(6);

    /** {@code minecraft:diagonal_left}（identifier={@code ld}，注册表 id=7）。 */
    PatternType DIAGONAL_LEFT = PatternTypeSupport.make(7);

    /** {@code minecraft:diagonal_right}（identifier={@code rd}，注册表 id=8）。 */
    PatternType DIAGONAL_RIGHT = PatternTypeSupport.make(8);

    /** {@code minecraft:diagonal_up_left}（identifier={@code lud}，注册表 id=9）。 */
    PatternType DIAGONAL_UP_LEFT = PatternTypeSupport.make(9);

    /** {@code minecraft:diagonal_up_right}（identifier={@code rud}，注册表 id=10）。 */
    PatternType DIAGONAL_UP_RIGHT = PatternTypeSupport.make(10);

    /** {@code minecraft:flow}（identifier={@code flw}，注册表 id=11）。 */
    PatternType FLOW = PatternTypeSupport.make(11);

    /** {@code minecraft:flower}（identifier={@code flo}，注册表 id=12）。 */
    PatternType FLOWER = PatternTypeSupport.make(12);

    /** {@code minecraft:globe}（identifier={@code glb}，注册表 id=13）。 */
    PatternType GLOBE = PatternTypeSupport.make(13);

    /** {@code minecraft:gradient}（identifier={@code gra}，注册表 id=14）。 */
    PatternType GRADIENT = PatternTypeSupport.make(14);

    /** {@code minecraft:gradient_up}（identifier={@code gru}，注册表 id=15）。 */
    PatternType GRADIENT_UP = PatternTypeSupport.make(15);

    /** {@code minecraft:guster}（identifier={@code gus}，注册表 id=16）。 */
    PatternType GUSTER = PatternTypeSupport.make(16);

    /** {@code minecraft:half_horizontal}（identifier={@code hh}，注册表 id=17）。 */
    PatternType HALF_HORIZONTAL = PatternTypeSupport.make(17);

    /** {@code minecraft:half_horizontal_bottom}（identifier={@code hhb}，注册表 id=18）。 */
    PatternType HALF_HORIZONTAL_BOTTOM = PatternTypeSupport.make(18);

    /** {@code minecraft:half_vertical}（identifier={@code vh}，注册表 id=19）。 */
    PatternType HALF_VERTICAL = PatternTypeSupport.make(19);

    /** {@code minecraft:half_vertical_right}（identifier={@code vhr}，注册表 id=20）。 */
    PatternType HALF_VERTICAL_RIGHT = PatternTypeSupport.make(20);

    /** {@code minecraft:mojang}（identifier={@code moj}，注册表 id=21）。 */
    PatternType MOJANG = PatternTypeSupport.make(21);

    /** {@code minecraft:piglin}（identifier={@code pig}，注册表 id=22）。 */
    PatternType PIGLIN = PatternTypeSupport.make(22);

    /** {@code minecraft:rhombus}（identifier={@code mr}，注册表 id=23）。 */
    PatternType RHOMBUS = PatternTypeSupport.make(23);

    /** {@code minecraft:skull}（identifier={@code sku}，注册表 id=24）。 */
    PatternType SKULL = PatternTypeSupport.make(24);

    /** {@code minecraft:small_stripes}（identifier={@code ss}，注册表 id=25）。 */
    PatternType SMALL_STRIPES = PatternTypeSupport.make(25);

    /** {@code minecraft:square_bottom_left}（identifier={@code bl}，注册表 id=26）。 */
    PatternType SQUARE_BOTTOM_LEFT = PatternTypeSupport.make(26);

    /** {@code minecraft:square_bottom_right}（identifier={@code br}，注册表 id=27）。 */
    PatternType SQUARE_BOTTOM_RIGHT = PatternTypeSupport.make(27);

    /** {@code minecraft:square_top_left}（identifier={@code tl}，注册表 id=28）。 */
    PatternType SQUARE_TOP_LEFT = PatternTypeSupport.make(28);

    /** {@code minecraft:square_top_right}（identifier={@code tr}，注册表 id=29）。 */
    PatternType SQUARE_TOP_RIGHT = PatternTypeSupport.make(29);

    /** {@code minecraft:straight_cross}（identifier={@code sc}，注册表 id=30）。 */
    PatternType STRAIGHT_CROSS = PatternTypeSupport.make(30);

    /** {@code minecraft:stripe_bottom}（identifier={@code bs}，注册表 id=31）。 */
    PatternType STRIPE_BOTTOM = PatternTypeSupport.make(31);

    /** {@code minecraft:stripe_center}（identifier={@code cs}，注册表 id=32）。 */
    PatternType STRIPE_CENTER = PatternTypeSupport.make(32);

    /** {@code minecraft:stripe_downleft}（identifier={@code dls}，注册表 id=33）。 */
    PatternType STRIPE_DOWNLEFT = PatternTypeSupport.make(33);

    /** {@code minecraft:stripe_downright}（identifier={@code drs}，注册表 id=34）。 */
    PatternType STRIPE_DOWNRIGHT = PatternTypeSupport.make(34);

    /** {@code minecraft:stripe_left}（identifier={@code ls}，注册表 id=35）。 */
    PatternType STRIPE_LEFT = PatternTypeSupport.make(35);

    /** {@code minecraft:stripe_middle}（identifier={@code ms}，注册表 id=36）。 */
    PatternType STRIPE_MIDDLE = PatternTypeSupport.make(36);

    /** {@code minecraft:stripe_right}（identifier={@code rs}，注册表 id=37）。 */
    PatternType STRIPE_RIGHT = PatternTypeSupport.make(37);

    /** {@code minecraft:stripe_top}（identifier={@code ts}，注册表 id=38）。 */
    PatternType STRIPE_TOP = PatternTypeSupport.make(38);

    /** {@code minecraft:triangle_bottom}（identifier={@code bt}，注册表 id=39）。 */
    PatternType TRIANGLE_BOTTOM = PatternTypeSupport.make(39);

    /** {@code minecraft:triangle_top}（identifier={@code tt}，注册表 id=40）。 */
    PatternType TRIANGLE_TOP = PatternTypeSupport.make(40);

    /** {@code minecraft:triangles_bottom}（identifier={@code bts}，注册表 id=41）。 */
    PatternType TRIANGLES_BOTTOM = PatternTypeSupport.make(41);

    /** {@code minecraft:triangles_top}（identifier={@code tts}，注册表 id=42）。 */
    PatternType TRIANGLES_TOP = PatternTypeSupport.make(42);


    // ---------------------------------------------------------------- 静态查表
    // paper-api 语义：getByIdentifier 遍历注册表比较 getIdentifier()（大小写敏感）；
    // valueOf 走 NamespacedKey 查表，未命中抛 IllegalArgumentException。

    static PatternType getByIdentifier(final String identifier) {
        return PatternTypeSupport.getByIdentifier(identifier);
    }

    static PatternType getType(final String name) {
        return PatternTypeSupport.getByKeyPath(name);
    }

    static PatternType valueOf(final String name) { return PatternTypeSupport.valueOf(name); }

    static PatternType[] values() { return PatternTypeSupport.VALUES.clone(); }

    // ---------------------------------------------------------------- 接口方法

    @Override
    default net.kyori.adventure.key.Key key() { return getKey(); }

    @Override
    org.bukkit.NamespacedKey getKey();

    String getIdentifier();
}

/** PatternType 真实数据表（wire 顺序 = 数据文件按 key 字典序，与 native tags_data 一致）。 */
final class PatternTypeSupport {

    private static final int N = 43;

    /** 每行：name, keyPath, assetId, identifier, id。 */
    private static final Object[] DATA = {
                "BASE", "base", "base", "b", 0,
                "BORDER", "border", "border", "bo", 1,
                "BRICKS", "bricks", "bricks", "bri", 2,
                "CIRCLE", "circle", "circle", "mc", 3,
                "CREEPER", "creeper", "creeper", "cre", 4,
                "CROSS", "cross", "cross", "cr", 5,
                "CURLY_BORDER", "curly_border", "curly_border", "cbo", 6,
                "DIAGONAL_LEFT", "diagonal_left", "diagonal_left", "ld", 7,
                "DIAGONAL_RIGHT", "diagonal_right", "diagonal_right", "rd", 8,
                "DIAGONAL_UP_LEFT", "diagonal_up_left", "diagonal_up_left", "lud", 9,
                "DIAGONAL_UP_RIGHT", "diagonal_up_right", "diagonal_up_right", "rud", 10,
                "FLOW", "flow", "flow", "flw", 11,
                "FLOWER", "flower", "flower", "flo", 12,
                "GLOBE", "globe", "globe", "glb", 13,
                "GRADIENT", "gradient", "gradient", "gra", 14,
                "GRADIENT_UP", "gradient_up", "gradient_up", "gru", 15,
                "GUSTER", "guster", "guster", "gus", 16,
                "HALF_HORIZONTAL", "half_horizontal", "half_horizontal", "hh", 17,
                "HALF_HORIZONTAL_BOTTOM", "half_horizontal_bottom", "half_horizontal_bottom", "hhb", 18,
                "HALF_VERTICAL", "half_vertical", "half_vertical", "vh", 19,
                "HALF_VERTICAL_RIGHT", "half_vertical_right", "half_vertical_right", "vhr", 20,
                "MOJANG", "mojang", "mojang", "moj", 21,
                "PIGLIN", "piglin", "piglin", "pig", 22,
                "RHOMBUS", "rhombus", "rhombus", "mr", 23,
                "SKULL", "skull", "skull", "sku", 24,
                "SMALL_STRIPES", "small_stripes", "small_stripes", "ss", 25,
                "SQUARE_BOTTOM_LEFT", "square_bottom_left", "square_bottom_left", "bl", 26,
                "SQUARE_BOTTOM_RIGHT", "square_bottom_right", "square_bottom_right", "br", 27,
                "SQUARE_TOP_LEFT", "square_top_left", "square_top_left", "tl", 28,
                "SQUARE_TOP_RIGHT", "square_top_right", "square_top_right", "tr", 29,
                "STRAIGHT_CROSS", "straight_cross", "straight_cross", "sc", 30,
                "STRIPE_BOTTOM", "stripe_bottom", "stripe_bottom", "bs", 31,
                "STRIPE_CENTER", "stripe_center", "stripe_center", "cs", 32,
                "STRIPE_DOWNLEFT", "stripe_downleft", "stripe_downleft", "dls", 33,
                "STRIPE_DOWNRIGHT", "stripe_downright", "stripe_downright", "drs", 34,
                "STRIPE_LEFT", "stripe_left", "stripe_left", "ls", 35,
                "STRIPE_MIDDLE", "stripe_middle", "stripe_middle", "ms", 36,
                "STRIPE_RIGHT", "stripe_right", "stripe_right", "rs", 37,
                "STRIPE_TOP", "stripe_top", "stripe_top", "ts", 38,
                "TRIANGLE_BOTTOM", "triangle_bottom", "triangle_bottom", "bt", 39,
                "TRIANGLE_TOP", "triangle_top", "triangle_top", "tt", 40,
                "TRIANGLES_BOTTOM", "triangles_bottom", "triangles_bottom", "bts", 41,
                "TRIANGLES_TOP", "triangles_top", "triangles_top", "tts", 42
    };

    static final PatternType[] VALUES = new PatternType[N];

    private static final java.util.Map<String, PatternType> BY_KEY_PATH =
            new java.util.HashMap<>(N * 2);

    static {
        for (int i = 0; i < N; i++) {
            int p = i * 5;
            final PatternType type = new Impl(
                    (String) DATA[p], (String) DATA[p + 1], (String) DATA[p + 2],
                    (String) DATA[p + 3], (int) DATA[p + 4]);
            VALUES[i] = type;
            BY_KEY_PATH.put((String) DATA[p + 1], type);
        }
    }

    private PatternTypeSupport() {
    }

    static PatternType make(final int i) { return VALUES[i]; }

    static PatternType getByKeyPath(final String path) { return BY_KEY_PATH.get(path); }

    static PatternType getByIdentifier(final String identifier) {
        if (identifier == null) {
            return null;
        }
        for (final PatternType type : VALUES) {
            if (identifier.equals(type.getIdentifier())) {
                return type;
            }
        }
        return null;
    }

    static PatternType valueOf(final String name) {
        final String lower = name.toLowerCase(java.util.Locale.ROOT);
        final org.bukkit.NamespacedKey key;
        try {
            key = org.bukkit.NamespacedKey.fromString(lower);
        } catch (final IllegalArgumentException invalid) {
            throw new IllegalArgumentException("No pattern type found with the name " + name);
        }
        final PatternType type = key == null ? null : BY_KEY_PATH.get(key.getKey());
        if (type == null) {
            throw new IllegalArgumentException("No pattern type found with the name " + name);
        }
        return type;
    }

    private static final class Impl implements PatternType {

        private final String name;
        private final String path;
        private final String assetId;
        private final String identifier;
        private final int id;
        private final org.bukkit.NamespacedKey key;

        Impl(final String name, final String path, final String assetId,
                final String identifier, final int id) {
            this.name = name;
            this.path = path;
            this.assetId = assetId;
            this.identifier = identifier;
            this.id = id;
            this.key = org.bukkit.NamespacedKey.minecraft(path);
        }

        @Override
        public org.bukkit.NamespacedKey getKey() { return key; }

        @Override
        public net.kyori.adventure.key.Key key() { return key; }

        @Override
        public String getIdentifier() { return identifier; }

        @Override
        public String name() { return name; }

        @Override
        public int ordinal() { return id; }

        @Override
        public int compareTo(final PatternType other) { return id - other.ordinal(); }

        @Override
        public String toString() { return "PatternType:" + name; }
    }
}
