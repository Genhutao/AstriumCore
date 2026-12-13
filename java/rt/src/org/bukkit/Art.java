// ============================================================================
//  org.bukkit.Art —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//
//  数据真源：reference/mcdata/art.json（1.21.11 客户端 jar 的 data/minecraft/**，由
//  build/tmp/bukkit-uoe4/tools/export_mcdata4.py 导出，可复跑）。
//  方法语义：与 paper-api 字节码 + Paper 服务端 CraftArt 逐指令对照。
//  生成器：build/tmp/bukkit-uoe4/tools/gen_java_data_classes.py（勿手改生成段）
// ============================================================================

package org.bukkit;

public interface Art extends org.bukkit.util.OldEnum<Art>, org.bukkit.Keyed {


    // 说明：NamedTextColor 仅在实现类中使用（完全限定名，避免接口 import 污染）。

    /** {@code minecraft:alban}（注册表 id=0，1x1）。 */
    Art ALBAN = ArtSupport.make(0);

    /** {@code minecraft:aztec}（注册表 id=1，1x1）。 */
    Art AZTEC = ArtSupport.make(1);

    /** {@code minecraft:aztec2}（注册表 id=2，1x1）。 */
    Art AZTEC2 = ArtSupport.make(2);

    /** {@code minecraft:backyard}（注册表 id=3，3x4）。 */
    Art BACKYARD = ArtSupport.make(3);

    /** {@code minecraft:baroque}（注册表 id=4，2x2）。 */
    Art BAROQUE = ArtSupport.make(4);

    /** {@code minecraft:bomb}（注册表 id=5，1x1）。 */
    Art BOMB = ArtSupport.make(5);

    /** {@code minecraft:bouquet}（注册表 id=6，3x3）。 */
    Art BOUQUET = ArtSupport.make(6);

    /** {@code minecraft:burning_skull}（注册表 id=7，4x4）。 */
    Art BURNING_SKULL = ArtSupport.make(7);

    /** {@code minecraft:bust}（注册表 id=8，2x2）。 */
    Art BUST = ArtSupport.make(8);

    /** {@code minecraft:cavebird}（注册表 id=9，3x3）。 */
    Art CAVEBIRD = ArtSupport.make(9);

    /** {@code minecraft:changing}（注册表 id=10，4x2）。 */
    Art CHANGING = ArtSupport.make(10);

    /** {@code minecraft:cotan}（注册表 id=11，3x3）。 */
    Art COTAN = ArtSupport.make(11);

    /** {@code minecraft:courbet}（注册表 id=12，2x1）。 */
    Art COURBET = ArtSupport.make(12);

    /** {@code minecraft:creebet}（注册表 id=13，2x1）。 */
    Art CREEBET = ArtSupport.make(13);

    /** {@code minecraft:dennis}（注册表 id=14，3x3）。 */
    Art DENNIS = ArtSupport.make(14);

    /** {@code minecraft:donkey_kong}（注册表 id=15，4x3）。 */
    Art DONKEY_KONG = ArtSupport.make(15);

    /** {@code minecraft:earth}（注册表 id=16，2x2）。 */
    Art EARTH = ArtSupport.make(16);

    /** {@code minecraft:endboss}（注册表 id=17，3x3）。 */
    Art ENDBOSS = ArtSupport.make(17);

    /** {@code minecraft:fern}（注册表 id=18，3x3）。 */
    Art FERN = ArtSupport.make(18);

    /** {@code minecraft:fighters}（注册表 id=19，4x2）。 */
    Art FIGHTERS = ArtSupport.make(19);

    /** {@code minecraft:finding}（注册表 id=20，4x2）。 */
    Art FINDING = ArtSupport.make(20);

    /** {@code minecraft:fire}（注册表 id=21，2x2）。 */
    Art FIRE = ArtSupport.make(21);

    /** {@code minecraft:graham}（注册表 id=22，1x2）。 */
    Art GRAHAM = ArtSupport.make(22);

    /** {@code minecraft:humble}（注册表 id=23，2x2）。 */
    Art HUMBLE = ArtSupport.make(23);

    /** {@code minecraft:kebab}（注册表 id=24，1x1）。 */
    Art KEBAB = ArtSupport.make(24);

    /** {@code minecraft:lowmist}（注册表 id=25，4x2）。 */
    Art LOWMIST = ArtSupport.make(25);

    /** {@code minecraft:match}（注册表 id=26，2x2）。 */
    Art MATCH = ArtSupport.make(26);

    /** {@code minecraft:meditative}（注册表 id=27，1x1）。 */
    Art MEDITATIVE = ArtSupport.make(27);

    /** {@code minecraft:orb}（注册表 id=28，4x4）。 */
    Art ORB = ArtSupport.make(28);

    /** {@code minecraft:owlemons}（注册表 id=29，3x3）。 */
    Art OWLEMONS = ArtSupport.make(29);

    /** {@code minecraft:passage}（注册表 id=30，4x2）。 */
    Art PASSAGE = ArtSupport.make(30);

    /** {@code minecraft:pigscene}（注册表 id=31，4x4）。 */
    Art PIGSCENE = ArtSupport.make(31);

    /** {@code minecraft:plant}（注册表 id=32，1x1）。 */
    Art PLANT = ArtSupport.make(32);

    /** {@code minecraft:pointer}（注册表 id=33，4x4）。 */
    Art POINTER = ArtSupport.make(33);

    /** {@code minecraft:pond}（注册表 id=34，3x4）。 */
    Art POND = ArtSupport.make(34);

    /** {@code minecraft:pool}（注册表 id=35，2x1）。 */
    Art POOL = ArtSupport.make(35);

    /** {@code minecraft:prairie_ride}（注册表 id=36，1x2）。 */
    Art PRAIRIE_RIDE = ArtSupport.make(36);

    /** {@code minecraft:sea}（注册表 id=37，2x1）。 */
    Art SEA = ArtSupport.make(37);

    /** {@code minecraft:skeleton}（注册表 id=38，4x3）。 */
    Art SKELETON = ArtSupport.make(38);

    /** {@code minecraft:skull_and_roses}（注册表 id=39，2x2）。 */
    Art SKULL_AND_ROSES = ArtSupport.make(39);

    /** {@code minecraft:stage}（注册表 id=40，2x2）。 */
    Art STAGE = ArtSupport.make(40);

    /** {@code minecraft:sunflowers}（注册表 id=41，3x3）。 */
    Art SUNFLOWERS = ArtSupport.make(41);

    /** {@code minecraft:sunset}（注册表 id=42，2x1）。 */
    Art SUNSET = ArtSupport.make(42);

    /** {@code minecraft:tides}（注册表 id=43，3x3）。 */
    Art TIDES = ArtSupport.make(43);

    /** {@code minecraft:unpacked}（注册表 id=44，4x4）。 */
    Art UNPACKED = ArtSupport.make(44);

    /** {@code minecraft:void}（注册表 id=45，2x2）。 */
    Art VOID = ArtSupport.make(45);

    /** {@code minecraft:wanderer}（注册表 id=46，1x2）。 */
    Art WANDERER = ArtSupport.make(46);

    /** {@code minecraft:wasteland}（注册表 id=47，1x1）。 */
    Art WASTELAND = ArtSupport.make(47);

    /** {@code minecraft:water}（注册表 id=48，2x2）。 */
    Art WATER = ArtSupport.make(48);

    /** {@code minecraft:wind}（注册表 id=49，2x2）。 */
    Art WIND = ArtSupport.make(49);

    /** {@code minecraft:wither}（注册表 id=50，2x2）。 */
    Art WITHER = ArtSupport.make(50);


    // ---------------------------------------------------------------- 静态查表
    // paper-api 语义：getById 遍历注册表（wire 顺序）比较 getId()；
    // getByName 走 NamespacedKey 查表（未命中返回 null）；valueOf 未命中抛 IllegalArgumentException。

    static Art getById(int id) { return ArtSupport.getById(id); }

    static Art getByName(String name) { return ArtSupport.getByName(name); }

    static Art valueOf(String name) { return ArtSupport.valueOf(name); }

    static Art[] values() { return ArtSupport.VALUES.clone(); }

    // ---------------------------------------------------------------- 接口方法

    int getBlockWidth();

    int getBlockHeight();

    int getId();

    @Override
    NamespacedKey getKey();

    @Override
    default net.kyori.adventure.key.Key key() { return getKey(); }

    net.kyori.adventure.text.Component title();

    net.kyori.adventure.text.Component author();

    net.kyori.adventure.key.Key assetId();
}

/** Art 的真实数据表与实现（paper-api 常量顺序 = 注册表 wire 顺序）。 */
final class ArtSupport {

    private static final int N = 51;

    /** 每行：name, keyPath, width, height, titleTranslate, titleColor, authorTranslate, authorColor, id。 */
    private static final Object[] DATA = {
                        "ALBAN", "alban", 1, 1, "painting.minecraft.alban.title", "YELLOW", "painting.minecraft.alban.author", "GRAY", 0,
                "AZTEC", "aztec", 1, 1, "painting.minecraft.aztec.title", "YELLOW", "painting.minecraft.aztec.author", "GRAY", 1,
                "AZTEC2", "aztec2", 1, 1, "painting.minecraft.aztec2.title", "YELLOW", "painting.minecraft.aztec2.author", "GRAY", 2,
                "BACKYARD", "backyard", 3, 4, "painting.minecraft.backyard.title", "YELLOW", "painting.minecraft.backyard.author", "GRAY", 3,
                "BAROQUE", "baroque", 2, 2, "painting.minecraft.baroque.title", "YELLOW", "painting.minecraft.baroque.author", "GRAY", 4,
                "BOMB", "bomb", 1, 1, "painting.minecraft.bomb.title", "YELLOW", "painting.minecraft.bomb.author", "GRAY", 5,
                "BOUQUET", "bouquet", 3, 3, "painting.minecraft.bouquet.title", "YELLOW", "painting.minecraft.bouquet.author", "GRAY", 6,
                "BURNING_SKULL", "burning_skull", 4, 4, "painting.minecraft.burning_skull.title", "YELLOW", "painting.minecraft.burning_skull.author", "GRAY", 7,
                "BUST", "bust", 2, 2, "painting.minecraft.bust.title", "YELLOW", "painting.minecraft.bust.author", "GRAY", 8,
                "CAVEBIRD", "cavebird", 3, 3, "painting.minecraft.cavebird.title", "YELLOW", "painting.minecraft.cavebird.author", "GRAY", 9,
                "CHANGING", "changing", 4, 2, "painting.minecraft.changing.title", "YELLOW", "painting.minecraft.changing.author", "GRAY", 10,
                "COTAN", "cotan", 3, 3, "painting.minecraft.cotan.title", "YELLOW", "painting.minecraft.cotan.author", "GRAY", 11,
                "COURBET", "courbet", 2, 1, "painting.minecraft.courbet.title", "YELLOW", "painting.minecraft.courbet.author", "GRAY", 12,
                "CREEBET", "creebet", 2, 1, "painting.minecraft.creebet.title", "YELLOW", "painting.minecraft.creebet.author", "GRAY", 13,
                "DENNIS", "dennis", 3, 3, "painting.minecraft.dennis.title", "YELLOW", "painting.minecraft.dennis.author", "GRAY", 14,
                "DONKEY_KONG", "donkey_kong", 4, 3, "painting.minecraft.donkey_kong.title", "YELLOW", "painting.minecraft.donkey_kong.author", "GRAY", 15,
                "EARTH", "earth", 2, 2, "painting.minecraft.earth.title", "YELLOW", null, null, 16,
                "ENDBOSS", "endboss", 3, 3, "painting.minecraft.endboss.title", "YELLOW", "painting.minecraft.endboss.author", "GRAY", 17,
                "FERN", "fern", 3, 3, "painting.minecraft.fern.title", "YELLOW", "painting.minecraft.fern.author", "GRAY", 18,
                "FIGHTERS", "fighters", 4, 2, "painting.minecraft.fighters.title", "YELLOW", "painting.minecraft.fighters.author", "GRAY", 19,
                "FINDING", "finding", 4, 2, "painting.minecraft.finding.title", "YELLOW", "painting.minecraft.finding.author", "GRAY", 20,
                "FIRE", "fire", 2, 2, "painting.minecraft.fire.title", "YELLOW", null, null, 21,
                "GRAHAM", "graham", 1, 2, "painting.minecraft.graham.title", "YELLOW", "painting.minecraft.graham.author", "GRAY", 22,
                "HUMBLE", "humble", 2, 2, "painting.minecraft.humble.title", "YELLOW", "painting.minecraft.humble.author", "GRAY", 23,
                "KEBAB", "kebab", 1, 1, "painting.minecraft.kebab.title", "YELLOW", "painting.minecraft.kebab.author", "GRAY", 24,
                "LOWMIST", "lowmist", 4, 2, "painting.minecraft.lowmist.title", "YELLOW", "painting.minecraft.lowmist.author", "GRAY", 25,
                "MATCH", "match", 2, 2, "painting.minecraft.match.title", "YELLOW", "painting.minecraft.match.author", "GRAY", 26,
                "MEDITATIVE", "meditative", 1, 1, "painting.minecraft.meditative.title", "YELLOW", "painting.minecraft.meditative.author", "GRAY", 27,
                "ORB", "orb", 4, 4, "painting.minecraft.orb.title", "YELLOW", "painting.minecraft.orb.author", "GRAY", 28,
                "OWLEMONS", "owlemons", 3, 3, "painting.minecraft.owlemons.title", "YELLOW", "painting.minecraft.owlemons.author", "GRAY", 29,
                "PASSAGE", "passage", 4, 2, "painting.minecraft.passage.title", "YELLOW", "painting.minecraft.passage.author", "GRAY", 30,
                "PIGSCENE", "pigscene", 4, 4, "painting.minecraft.pigscene.title", "YELLOW", "painting.minecraft.pigscene.author", "GRAY", 31,
                "PLANT", "plant", 1, 1, "painting.minecraft.plant.title", "YELLOW", "painting.minecraft.plant.author", "GRAY", 32,
                "POINTER", "pointer", 4, 4, "painting.minecraft.pointer.title", "YELLOW", "painting.minecraft.pointer.author", "GRAY", 33,
                "POND", "pond", 3, 4, "painting.minecraft.pond.title", "YELLOW", "painting.minecraft.pond.author", "GRAY", 34,
                "POOL", "pool", 2, 1, "painting.minecraft.pool.title", "YELLOW", "painting.minecraft.pool.author", "GRAY", 35,
                "PRAIRIE_RIDE", "prairie_ride", 1, 2, "painting.minecraft.prairie_ride.title", "YELLOW", "painting.minecraft.prairie_ride.author", "GRAY", 36,
                "SEA", "sea", 2, 1, "painting.minecraft.sea.title", "YELLOW", "painting.minecraft.sea.author", "GRAY", 37,
                "SKELETON", "skeleton", 4, 3, "painting.minecraft.skeleton.title", "YELLOW", "painting.minecraft.skeleton.author", "GRAY", 38,
                "SKULL_AND_ROSES", "skull_and_roses", 2, 2, "painting.minecraft.skull_and_roses.title", "YELLOW", "painting.minecraft.skull_and_roses.author", "GRAY", 39,
                "STAGE", "stage", 2, 2, "painting.minecraft.stage.title", "YELLOW", "painting.minecraft.stage.author", "GRAY", 40,
                "SUNFLOWERS", "sunflowers", 3, 3, "painting.minecraft.sunflowers.title", "YELLOW", "painting.minecraft.sunflowers.author", "GRAY", 41,
                "SUNSET", "sunset", 2, 1, "painting.minecraft.sunset.title", "YELLOW", "painting.minecraft.sunset.author", "GRAY", 42,
                "TIDES", "tides", 3, 3, "painting.minecraft.tides.title", "YELLOW", "painting.minecraft.tides.author", "GRAY", 43,
                "UNPACKED", "unpacked", 4, 4, "painting.minecraft.unpacked.title", "YELLOW", "painting.minecraft.unpacked.author", "GRAY", 44,
                "VOID", "void", 2, 2, "painting.minecraft.void.title", "YELLOW", "painting.minecraft.void.author", "GRAY", 45,
                "WANDERER", "wanderer", 1, 2, "painting.minecraft.wanderer.title", "YELLOW", "painting.minecraft.wanderer.author", "GRAY", 46,
                "WASTELAND", "wasteland", 1, 1, "painting.minecraft.wasteland.title", "YELLOW", "painting.minecraft.wasteland.author", "GRAY", 47,
                "WATER", "water", 2, 2, "painting.minecraft.water.title", "YELLOW", null, null, 48,
                "WIND", "wind", 2, 2, "painting.minecraft.wind.title", "YELLOW", null, null, 49,
                "WITHER", "wither", 2, 2, "painting.minecraft.wither.title", "YELLOW", null, null, 50
    };

    /** 注册表 wire 顺序（= 数据文件按 key 字典序，与 native/src/net/tags_data.cpp 逐条一致）。 */
    static final Art[] VALUES = new Art[N];

    private static final java.util.Map<String, Art> BY_KEY = new java.util.HashMap<>(N * 2);

    static {
        for (int i = 0; i < N; i++) {
           int p = i * 9;
           final Art art = new Impl(
                  (String) DATA[p], (String) DATA[p + 1], (int) DATA[p + 2], (int) DATA[p + 3],
                  (String) DATA[p + 4], (String) DATA[p + 5], (String) DATA[p + 6],
                  (String) DATA[p + 7], (int) DATA[p + 8]);
           VALUES[i] = art;
           BY_KEY.put((String) DATA[p + 1], art);
        }
    }

    private ArtSupport() {
    }

    static Art make(int i) {
        return VALUES[i];
    }

    static Art getById(final int id) {
        for (final Art art : VALUES) {
           if (art.getId() == id) {
               return art;
           }
        }
        return null;
    }

    static Art getByName(final String name) {
        if (name == null) {
           throw new NullArgumentException("Name cannot be null");
        }
        final NamespacedKey key = parseKey(name);
        return key == null ? null : BY_KEY.get(key.getKey());
    }

    static Art valueOf(final String name) {
        final Art art = getByName(name);
        if (art == null) {
           throw new IllegalArgumentException("No art found with the name " + name);
        }
        return art;
    }

    private static NamespacedKey parseKey(final String name) {
        try {
           return NamespacedKey.fromString(name.toLowerCase(java.util.Locale.ROOT));
        } catch (final IllegalArgumentException invalid) {
           return null;
        }
    }

    /** 空指针异常包装（Guava Preconditions.checkArgument 的 null 分支在 Bakkit 中表现为 NPE）。 */
    private static final class NullArgumentException extends IllegalArgumentException {
        NullArgumentException(final String message) { super(message); }
    }

    private static final class Impl implements Art {

        private final String name;
        private final String path;
        private final int width;
        private final int height;
        private final String titleTranslate;
        private final net.kyori.adventure.text.format.NamedTextColor titleColor;
        private final String authorTranslate;
        private final net.kyori.adventure.text.format.NamedTextColor authorColor;
        private final int id;
        private final NamespacedKey key;
        private final net.kyori.adventure.key.Key assetId;

        Impl(final String name, final String path, final int width, final int height,
               final String titleTranslate, final String titleColorName,
               final String authorTranslate, final String authorColorName, final int id) {
           this.name = name;
           this.path = path;
           this.width = width;
           this.height = height;
           this.titleTranslate = titleTranslate;
           this.titleColor = titleColorName == null ? null
                  : net.kyori.adventure.text.format.NamedTextColor.NAMES.value(titleColorName);
           this.authorTranslate = authorTranslate;
           this.authorColor = authorColorName == null ? null
                  : net.kyori.adventure.text.format.NamedTextColor.NAMES.value(authorColorName);
           this.id = id;
           this.key = NamespacedKey.minecraft(path);
           this.assetId = net.kyori.adventure.key.Key.key("minecraft", path);
        }

        @Override
        public int getBlockWidth() { return width; }

        @Override
        public int getBlockHeight() { return height; }

        @Override
        public int getId() { return id; }

        @Override
        public NamespacedKey getKey() { return key; }

        @Override
        public net.kyori.adventure.key.Key key() { return key; }

        @Override
        public net.kyori.adventure.text.Component title() {
           final net.kyori.adventure.text.Component c =
                  net.kyori.adventure.text.Component.translatable(titleTranslate);
           return titleColor == null ? c : c.color(titleColor);
        }

        @Override
        public net.kyori.adventure.text.Component author() {
           if (authorTranslate == null) {
               return null;
           }
           final net.kyori.adventure.text.Component c =
                  net.kyori.adventure.text.Component.translatable(authorTranslate);
           return authorColor == null ? c : c.color(authorColor);
        }

        @Override
        public net.kyori.adventure.key.Key assetId() { return assetId; }

        @Override
        public String name() { return name; }

        @Override
        public int ordinal() { return id; }

        @Override
        public int compareTo(final Art other) { return id - other.ordinal(); }

        @Override
        public String toString() { return "Art:" + name; }
    }
}
