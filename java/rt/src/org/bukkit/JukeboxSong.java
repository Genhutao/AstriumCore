// ============================================================================
//  org.bukkit.JukeboxSong —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//
//  数据真源：reference/mcdata/jukebox_songs.json（1.21.11 客户端 jar 的 data/minecraft/**，由
//  build/tmp/bukkit-uoe4/tools/export_mcdata4.py 导出，可复跑）。
//  方法语义：与 paper-api 字节码 + Paper 服务端 CraftJukeboxSong 逐指令对照。
//  生成器：build/tmp/bukkit-uoe4/tools/gen_java_data_classes.py（勿手改生成段）
// ============================================================================
package org.bukkit;

public interface JukeboxSong extends org.bukkit.Keyed, org.bukkit.Translatable {

    /** {@code minecraft:11}（注册表 id=0）。 */
    JukeboxSong ELEVEN = JukeboxSongSupport.make(0);

    /** {@code minecraft:13}（注册表 id=1）。 */
    JukeboxSong THIRTEEN = JukeboxSongSupport.make(1);

    /** {@code minecraft:5}（注册表 id=2）。 */
    JukeboxSong FIVE = JukeboxSongSupport.make(2);

    /** {@code minecraft:blocks}（注册表 id=3）。 */
    JukeboxSong BLOCKS = JukeboxSongSupport.make(3);

    /** {@code minecraft:cat}（注册表 id=4）。 */
    JukeboxSong CAT = JukeboxSongSupport.make(4);

    /** {@code minecraft:chirp}（注册表 id=5）。 */
    JukeboxSong CHIRP = JukeboxSongSupport.make(5);

    /** {@code minecraft:creator}（注册表 id=6）。 */
    JukeboxSong CREATOR = JukeboxSongSupport.make(6);

    /** {@code minecraft:creator_music_box}（注册表 id=7）。 */
    JukeboxSong CREATOR_MUSIC_BOX = JukeboxSongSupport.make(7);

    /** {@code minecraft:far}（注册表 id=8）。 */
    JukeboxSong FAR = JukeboxSongSupport.make(8);

    /** {@code minecraft:lava_chicken}（注册表 id=9）。 */
    JukeboxSong LAVA_CHICKEN = JukeboxSongSupport.make(9);

    /** {@code minecraft:mall}（注册表 id=10）。 */
    JukeboxSong MALL = JukeboxSongSupport.make(10);

    /** {@code minecraft:mellohi}（注册表 id=11）。 */
    JukeboxSong MELLOHI = JukeboxSongSupport.make(11);

    /** {@code minecraft:otherside}（注册表 id=12）。 */
    JukeboxSong OTHERSIDE = JukeboxSongSupport.make(12);

    /** {@code minecraft:pigstep}（注册表 id=13）。 */
    JukeboxSong PIGSTEP = JukeboxSongSupport.make(13);

    /** {@code minecraft:precipice}（注册表 id=14）。 */
    JukeboxSong PRECIPICE = JukeboxSongSupport.make(14);

    /** {@code minecraft:relic}（注册表 id=15）。 */
    JukeboxSong RELIC = JukeboxSongSupport.make(15);

    /** {@code minecraft:stal}（注册表 id=16）。 */
    JukeboxSong STAL = JukeboxSongSupport.make(16);

    /** {@code minecraft:strad}（注册表 id=17）。 */
    JukeboxSong STRAD = JukeboxSongSupport.make(17);

    /** {@code minecraft:tears}（注册表 id=18）。 */
    JukeboxSong TEARS = JukeboxSongSupport.make(18);

    /** {@code minecraft:wait}（注册表 id=19）。 */
    JukeboxSong WAIT = JukeboxSongSupport.make(19);

    /** {@code minecraft:ward}（注册表 id=20）。 */
    JukeboxSong WARD = JukeboxSongSupport.make(20);


    private static JukeboxSong get(final String name) {
        return JukeboxSongSupport.byKeyPath(name);
    }

    String getTranslationKey();

    org.bukkit.Sound getSound();

    net.kyori.adventure.text.Component getDescription();

    float getLengthInSeconds();

    int getComparatorOutput();
}

/** JukeboxSong 真实数据表（wire 顺序 = 数据文件按 key 字典序）。 */
final class JukeboxSongSupport {

    private static final int N = 21;

    /** 每行：name, keyPath, translationKey, soundEvent, lengthInSeconds, comparatorOutput。 */
    private static final Object[] DATA = {
                "ELEVEN", "11", "jukebox_song.minecraft.11", "minecraft:music_disc.11", 71.0f, 11,
                "THIRTEEN", "13", "jukebox_song.minecraft.13", "minecraft:music_disc.13", 178.0f, 1,
                "FIVE", "5", "jukebox_song.minecraft.5", "minecraft:music_disc.5", 178.0f, 15,
                "BLOCKS", "blocks", "jukebox_song.minecraft.blocks", "minecraft:music_disc.blocks", 345.0f, 3,
                "CAT", "cat", "jukebox_song.minecraft.cat", "minecraft:music_disc.cat", 185.0f, 2,
                "CHIRP", "chirp", "jukebox_song.minecraft.chirp", "minecraft:music_disc.chirp", 185.0f, 4,
                "CREATOR", "creator", "jukebox_song.minecraft.creator", "minecraft:music_disc.creator", 176.0f, 12,
                "CREATOR_MUSIC_BOX", "creator_music_box", "jukebox_song.minecraft.creator_music_box", "minecraft:music_disc.creator_music_box", 73.0f, 11,
                "FAR", "far", "jukebox_song.minecraft.far", "minecraft:music_disc.far", 174.0f, 5,
                "LAVA_CHICKEN", "lava_chicken", "jukebox_song.minecraft.lava_chicken", "minecraft:music_disc.lava_chicken", 134.0f, 9,
                "MALL", "mall", "jukebox_song.minecraft.mall", "minecraft:music_disc.mall", 197.0f, 6,
                "MELLOHI", "mellohi", "jukebox_song.minecraft.mellohi", "minecraft:music_disc.mellohi", 96.0f, 7,
                "OTHERSIDE", "otherside", "jukebox_song.minecraft.otherside", "minecraft:music_disc.otherside", 195.0f, 14,
                "PIGSTEP", "pigstep", "jukebox_song.minecraft.pigstep", "minecraft:music_disc.pigstep", 149.0f, 13,
                "PRECIPICE", "precipice", "jukebox_song.minecraft.precipice", "minecraft:music_disc.precipice", 299.0f, 13,
                "RELIC", "relic", "jukebox_song.minecraft.relic", "minecraft:music_disc.relic", 218.0f, 14,
                "STAL", "stal", "jukebox_song.minecraft.stal", "minecraft:music_disc.stal", 150.0f, 8,
                "STRAD", "strad", "jukebox_song.minecraft.strad", "minecraft:music_disc.strad", 188.0f, 9,
                "TEARS", "tears", "jukebox_song.minecraft.tears", "minecraft:music_disc.tears", 175.0f, 10,
                "WAIT", "wait", "jukebox_song.minecraft.wait", "minecraft:music_disc.wait", 238.0f, 12,
                "WARD", "ward", "jukebox_song.minecraft.ward", "minecraft:music_disc.ward", 251.0f, 10
    };

    static final JukeboxSong[] VALUES = new JukeboxSong[N];

    private static final java.util.Map<String, JukeboxSong> BY_KEY_PATH =
            new java.util.HashMap<>(N * 2);

    static {
        for (int i = 0; i < N; i++) {
            int p = i * 6;
            final JukeboxSong song = new Impl(
                    (String) DATA[p], (String) DATA[p + 1], (String) DATA[p + 2],
                    (String) DATA[p + 3], (Float) DATA[p + 4], (Integer) DATA[p + 5]);
            VALUES[i] = song;
            BY_KEY_PATH.put((String) DATA[p + 1], song);
        }
    }

    private JukeboxSongSupport() {
    }

    static JukeboxSong make(final int i) { return VALUES[i]; }

    static JukeboxSong byKeyPath(final String path) { return BY_KEY_PATH.get(path); }

    private static final class Impl implements JukeboxSong {

        private final String name;
        private final String path;
        private final String translationKey;
        private final String soundEvent;
        private final float lengthInSeconds;
        private final int comparatorOutput;
        private final NamespacedKey key;

        Impl(final String name, final String path, final String translationKey,
                final String soundEvent, final float lengthInSeconds, final int comparatorOutput) {
            this.name = name;
            this.path = path;
            this.translationKey = translationKey;
            this.soundEvent = soundEvent;
            this.lengthInSeconds = lengthInSeconds;
            this.comparatorOutput = comparatorOutput;
            this.key = NamespacedKey.minecraft(path);
        }

        @Override
        public NamespacedKey getKey() { return key; }

        @Override
        public net.kyori.adventure.key.Key key() { return key; }

        /** 真实语义：返回 {@code ##soundEvent}（org.bukkit.Sound 注册表未实现，见报告 B 类）。 */
        @Override
        public org.bukkit.Sound getSound() {
            throw new UnsupportedOperationException(
                    "not implemented: JukeboxSong.getSound（缺 org.bukkit.Sound 注册表实现，"
                            + "本运行时未装载声音注册表；sound key 数据已有："
                            + soundEvent + "）");
        }

        @Override
        public String getTranslationKey() { return translationKey; }

        @Override
        public net.kyori.adventure.text.Component getDescription() {
            return net.kyori.adventure.text.Component.translatable(translationKey);
        }

        @Override
        public float getLengthInSeconds() { return lengthInSeconds; }

        @Override
        public int getComparatorOutput() { return comparatorOutput; }

        @Override
        public String toString() { return "JukeboxSong:" + name; }
    }
}
