package com.mcchajian.rt.bukkit;

import org.bukkit.NamespacedKey;
import org.bukkit.block.Biome;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * P1-12：生物群系进程内注册表（{@link McBiome} 的唯一真源）。
 *
 * <p><b>为什么单独一个类</b>：它<b>不实现</b> {@link Biome} 接口，因此接口静态初始化时
 * 调用本类不会形成「接口 → 实例类 → 接口」的类初始化环（详见 {@link McBiome} 注释）。
 *
 * <p>数据内容全部真实：65 个 1.21.11 群系的 {@code minecraft key} 逐条取自 paper-api
 * jar 的 {@code Biome.class static{}}（不是按常量名猜的），常量名由 key path 大写得到，
 * ordinal = 注册顺序 = paper-api 常量声明顺序。
 *
 * <p>线程：类初始化由 JVM 保证线程安全；运行期对未知 key 的登记
 * （datapack 群系）用 {@code synchronized}（低频，只在第一次见到某 key 时发生）。
 * 读路径无锁。
 */
public final class McBiomeRegistry {

    /** 规范化 key（{@code namespace:path}）-> 实例（注册顺序 = 迭代顺序）。 */
    private static final Map<String, McBiome> BY_KEY = new LinkedHashMap<>();
    /** 常量名（如 {@code PLAINS}）-> 实例（{@code valueOf} 用）。 */
    private static final Map<String, McBiome> BY_NAME = new LinkedHashMap<>();
    /** 注册顺序表（{@code values()} + ordinal）。 */
    private static final List<McBiome> VALUES = new ArrayList<>();
    /** legacy custom-biome 标记（{@code Biome.CUSTOM}，不属于 values()）。 */
    private static McBiome custom;

    private McBiomeRegistry() {
    }

    /**
     * 按 key 取（必要时登记）群系实例。
     *
     * @param rawKey {@code "minecraft:plains"} 或 {@code "plains"}（无命名空间按 minecraft）；
     *               不能为 {@code null}/空
     * @return 该 key 的<b>唯一</b>实例（同一 key 恒返回同一对象）
     */
    public static synchronized McBiome of(final String rawKey) {
        if (rawKey == null || rawKey.isEmpty()) {
            throw new IllegalArgumentException("McBiomeRegistry.of: key 不能为 null/空");
        }
        final String normalized = normalize(rawKey);
        final McBiome existing = BY_KEY.get(normalized);
        if (existing != null) {
            return existing;
        }
        final int colon = normalized.indexOf(':');
        final String path = normalized.substring(colon + 1);
        final NamespacedKey nsKey = NamespacedKey.fromString(normalized);
        if (nsKey == null) {
            throw new IllegalArgumentException("McBiomeRegistry.of: 非法 key '" + rawKey + "'");
        }
        final McBiome created = new McBiome(nsKey, path.toUpperCase(Locale.ROOT), VALUES.size());
        BY_KEY.put(normalized, created);
        BY_NAME.put(created.name(), created);
        VALUES.add(created);
        return created;
    }

    /** legacy custom-biome 标记（{@code Biome.CUSTOM}）；不属于 {@code values()}。 */
    public static synchronized McBiome custom() {
        if (custom == null) {
            final NamespacedKey nsKey = NamespacedKey.fromString("minecraft:custom");
            custom = new McBiome(nsKey, "CUSTOM", -1);
        }
        return custom;
    }

    /** {@link Biome#getBiome(String)}：按 key 查，未知 key 抛 IllegalArgumentException。 */
    public static Biome getBiome(final String key) {
        final McBiome found = lookup(key);
        if (found == null) {
            throw new IllegalArgumentException("No biome found with the name " + key);
        }
        return found;
    }

    /** 按 key 查（未知返回 {@code null}，不抛）。 */
    public static synchronized McBiome lookup(final String rawKey) {
        if (rawKey == null || rawKey.isEmpty()) {
            return null;
        }
        return BY_KEY.get(normalize(rawKey));
    }

    /** {@link Biome#valueOf(String)}：按常量名查，未知抛 IllegalArgumentException。 */
    public static synchronized Biome valueOf(final String name) {
        if ("CUSTOM".equals(name)) {
            return custom();
        }
        if (name == null) {
            throw new IllegalArgumentException("McBiomeRegistry.valueOf: name == null");
        }
        final McBiome found = BY_NAME.get(name.toUpperCase(Locale.ROOT));
        if (found == null) {
            throw new IllegalArgumentException("No biome found with the name " + name);
        }
        return found;
    }

    /** {@link Biome#values()}：按注册顺序返回全部已知群系（不含 CUSTOM）。 */
    public static synchronized Biome[] values() {
        return VALUES.toArray(new Biome[0]);
    }

    /** 当前已注册群系数量（诊断用）。 */
    public static synchronized int count() {
        return VALUES.size();
    }

    private static String normalize(final String rawKey) {
        final String trimmed = rawKey.trim();
        if (trimmed.indexOf(':') >= 0) {
            return trimmed.toLowerCase(Locale.ROOT);
        }
        return "minecraft:" + trimmed.toLowerCase(Locale.ROOT);
    }
}
