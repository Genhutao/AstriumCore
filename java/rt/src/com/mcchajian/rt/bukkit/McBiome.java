package com.mcchajian.rt.bukkit;

import org.bukkit.NamespacedKey;
import org.bukkit.block.Biome;

/**
 * P1-12：{@link Biome} 的最小真实实现（1.21.11 的 Registry 形态）—— 单个群系实例。
 *
 * <p>注册表（key→实例、常量名→实例、values()/ordinal）在 {@link McBiomeRegistry}，
 * 本类只持有实例字段。**为什么拆成两个类**：{@code Biome} 接口的静态常量在
 * {@code Biome.<clinit>} 里创建实例；如果实例类自己持有静态注册表，就会形成
 * 「接口初始化 → 实例类初始化（含注册表字段）→ 接口初始化」的类初始化环
 * （JVM 会跳过正在初始化的类，导致字段还是 null，实测 NPE）。把注册表放在
 * <b>不实现 Biome 的</b> {@link McBiomeRegistry} 里，环就断在「纯数据类」上：
 * 接口初始化 → registry 初始化 → new Biome 实例（此时接口在初始化中，JVM 跳过）→ 完成。
 *
 * <p>实例唯一性：同一个 key 永远返回同一个实例（{@code ==} 可比较）；65 个
 * {@code Biome.*} 常量在接口初始化时经 {@link McBiomeRegistry#of(String)} 注册，
 * ordinal 即注册顺序（与 paper-api 常量声明顺序一致）。
 *
 * <p>与存档的桥：native {@code mc_attrs_biome()} 返回 first-seen 数值 id，
 * JNI {@code worldBiomeAt/worldBiomeKey} 把 id 翻译成 key，再经
 * {@link McBiomeRegistry#of(String)} 得到<b>同一个</b>常量实例
 * （{@code world.getBiome(0,64,0) == Biome.PLAINS}）。存档里出现未知命名空间群系
 * （datapack）时按同一 key 新建实例并登记进 {@code values()}（不伪造、不映射到别的群系）。
 */
public final class McBiome implements Biome {

    private final NamespacedKey key;
    private final String name;
    private final int ordinal;

    /** 只允许 {@link McBiomeRegistry} 构造（注册表负责实例唯一性与 ordinal）。 */
    McBiome(final NamespacedKey key, final String name, final int ordinal) {
        this.key = key;
        this.name = name;
        this.ordinal = ordinal;
    }

    /** 按 key 取（必要时登记）群系实例；等价于 {@link McBiomeRegistry#of(String)}。 */
    public static McBiome byKey(final String rawKey) {
        return McBiomeRegistry.of(rawKey);
    }

    /** {@link Biome#getBiome(String)} 的实现（未知 key 抛 IllegalArgumentException）。 */
    public static Biome getBiome(final String key) {
        return McBiomeRegistry.getBiome(key);
    }

    /** {@link Biome#valueOf(String)} 的实现（未知常量名抛 IllegalArgumentException）。 */
    public static Biome valueOf(final String name) {
        return McBiomeRegistry.valueOf(name);
    }

    /** {@link Biome#values()} 的实现（注册顺序，不含 CUSTOM）。 */
    public static Biome[] values() {
        return McBiomeRegistry.values();
    }

    /** 当前已注册群系数量（诊断用）。 */
    public static int count() {
        return McBiomeRegistry.count();
    }

    // ------------------------------------------------------------------
    // org.bukkit.block.Biome / OldEnum / Keyed / Translatable
    // ------------------------------------------------------------------

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public int ordinal() {
        return ordinal;
    }

    @Override
    public int compareTo(final Biome other) {
        if (other == null) {
            throw new NullPointerException("compareTo(null)");
        }
        return Integer.compare(ordinal, other.ordinal());
    }

    @Override
    public String translationKey() {
        return "biome." + key.getNamespace() + "." + key.getKey();
    }

    @Override
    public String toString() {
        return "McBiome{" + key.asString() + "}";
    }

    @Override
    public boolean equals(final Object obj) {
        return this == obj; // registry 实例唯一：同一 key 恒为同一对象
    }

    @Override
    public int hashCode() {
        return key.hashCode();
    }
}
