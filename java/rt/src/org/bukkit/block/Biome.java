package org.bukkit.block;

/**
 * 生物群系（1.21.11 的 holder/registry 形态：本类在 Bukkit API 里是<b>接口</b>，
 * 常量由服务端 registry 提供）。
 *
 * <p>本文件是<b>手写最小实现</b>（tools/codegen/skip-runtime.txt 白名单）：
 * <ul>
 *   <li>65 个真实 1.21.11 群系常量 + CUSTOM 标记；常量名→minecraft key 的映射
 *       逐条取自 paper-api jar 的 {@code Biome.class static{}}（javap 解析），
 *       不是按名字猜的；</li>
 *   <li>{@link #getBiome(String)} / {@link #valueOf(String)} / {@link #values()}
 *       走 {@code com.mcchajian.rt.bukkit.McBiomeRegistry} 进程内注册表（key / 常量名 /
 *       ordinal / translate key 全真实）；</li>
 *   <li>{@link #translationKey()} 与 vanilla 一致：{@code biome.minecraft.<path>}。</li>
 * </ul>
 *
 * <p>运行期 Java 读到的群系来自 native 真实存档数据（P1-12 JNI 通道），
 * id→key→本接口常量为<b>同一个实例</b>（{@code ==} 可比较）。
 */
public interface Biome extends org.bukkit.util.OldEnum<Biome>, org.bukkit.Keyed,
        net.kyori.adventure.translation.Translatable {

    Biome BADLANDS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:badlands");
    Biome BAMBOO_JUNGLE = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:bamboo_jungle");
    Biome BASALT_DELTAS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:basalt_deltas");
    Biome BEACH = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:beach");
    Biome BIRCH_FOREST = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:birch_forest");
    Biome CHERRY_GROVE = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:cherry_grove");
    Biome COLD_OCEAN = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:cold_ocean");
    Biome CRIMSON_FOREST = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:crimson_forest");
    Biome DARK_FOREST = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:dark_forest");
    Biome DEEP_COLD_OCEAN = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:deep_cold_ocean");
    Biome DEEP_DARK = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:deep_dark");
    Biome DEEP_FROZEN_OCEAN = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:deep_frozen_ocean");
    Biome DEEP_LUKEWARM_OCEAN = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:deep_lukewarm_ocean");
    Biome DEEP_OCEAN = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:deep_ocean");
    Biome DESERT = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:desert");
    Biome DRIPSTONE_CAVES = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:dripstone_caves");
    Biome END_BARRENS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:end_barrens");
    Biome END_HIGHLANDS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:end_highlands");
    Biome END_MIDLANDS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:end_midlands");
    Biome ERODED_BADLANDS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:eroded_badlands");
    Biome FLOWER_FOREST = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:flower_forest");
    Biome FOREST = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:forest");
    Biome FROZEN_OCEAN = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:frozen_ocean");
    Biome FROZEN_PEAKS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:frozen_peaks");
    Biome FROZEN_RIVER = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:frozen_river");
    Biome GROVE = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:grove");
    Biome ICE_SPIKES = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:ice_spikes");
    Biome JAGGED_PEAKS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:jagged_peaks");
    Biome JUNGLE = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:jungle");
    Biome LUKEWARM_OCEAN = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:lukewarm_ocean");
    Biome LUSH_CAVES = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:lush_caves");
    Biome MANGROVE_SWAMP = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:mangrove_swamp");
    Biome MEADOW = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:meadow");
    Biome MUSHROOM_FIELDS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:mushroom_fields");
    Biome NETHER_WASTES = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:nether_wastes");
    Biome OCEAN = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:ocean");
    Biome OLD_GROWTH_BIRCH_FOREST = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:old_growth_birch_forest");
    Biome OLD_GROWTH_PINE_TAIGA = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:old_growth_pine_taiga");
    Biome OLD_GROWTH_SPRUCE_TAIGA = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:old_growth_spruce_taiga");
    Biome PALE_GARDEN = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:pale_garden");
    Biome PLAINS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:plains");
    Biome RIVER = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:river");
    Biome SAVANNA = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:savanna");
    Biome SAVANNA_PLATEAU = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:savanna_plateau");
    Biome SMALL_END_ISLANDS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:small_end_islands");
    Biome SNOWY_BEACH = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:snowy_beach");
    Biome SNOWY_PLAINS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:snowy_plains");
    Biome SNOWY_SLOPES = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:snowy_slopes");
    Biome SNOWY_TAIGA = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:snowy_taiga");
    Biome SOUL_SAND_VALLEY = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:soul_sand_valley");
    Biome SPARSE_JUNGLE = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:sparse_jungle");
    Biome STONY_PEAKS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:stony_peaks");
    Biome STONY_SHORE = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:stony_shore");
    Biome SUNFLOWER_PLAINS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:sunflower_plains");
    Biome SWAMP = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:swamp");
    Biome TAIGA = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:taiga");
    Biome THE_END = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:the_end");
    Biome THE_VOID = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:the_void");
    Biome WARM_OCEAN = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:warm_ocean");
    Biome WARPED_FOREST = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:warped_forest");
    Biome WINDSWEPT_FOREST = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:windswept_forest");
    Biome WINDSWEPT_GRAVELLY_HILLS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:windswept_gravelly_hills");
    Biome WINDSWEPT_HILLS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:windswept_hills");
    Biome WINDSWEPT_SAVANNA = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:windswept_savanna");
    Biome WOODED_BADLANDS = com.mcchajian.rt.bukkit.McBiomeRegistry.of("minecraft:wooded_badlands");

    /** Bukkit 的 legacy custom-biome 标记（{@link #valueOf(String)} 的 "CUSTOM" 用）。 */
    Biome CUSTOM = com.mcchajian.rt.bukkit.McBiomeRegistry.custom();

    /** 按 key（{@code "minecraft:plains"} / {@code "plains"}）取群系；未知 key 抛 IllegalArgumentException。 */
    static Biome getBiome(final String key) {
        return com.mcchajian.rt.bukkit.McBiomeRegistry.getBiome(key);
    }

    /** 按常量名（{@code "PLAINS"}）取群系；未知名字抛 IllegalArgumentException。 */
    static Biome valueOf(final String name) {
        return com.mcchajian.rt.bukkit.McBiomeRegistry.valueOf(name);
    }

    /** 全部已注册群系（按注册顺序；含运行时从存档发现的未知命名空间群系）。 */
    static Biome[] values() {
        return com.mcchajian.rt.bukkit.McBiomeRegistry.values();
    }

    @Override
    default String translationKey() {
        final org.bukkit.NamespacedKey key = getKey();
        return "biome." + key.getNamespace() + "." + key.getKey();
    }
}
