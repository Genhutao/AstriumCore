package com.mcchajian.rt.playerdata;

import java.util.Locale;
import java.util.UUID;

/**
 * L-P1-04：玩家统计/成就的真实实现（数据源 = {@code world/stats/<uuid>.json}，vanilla 格式）。
 *
 * <p>文件布局（vanilla 1.21）：
 * <pre>{@code
 * {"stats":{"minecraft:custom":{"minecraft:play_time":123,...},
 *           "minecraft:mined":{"minecraft:stone":7},
 *           "minecraft:used":{...},"minecraft:killed":{...}, ...},
 *  "DataVersion":4671}
 * }</pre>
 *
 * <p>映射（{@link org.bukkit.Statistic} 类型 → JSON 分类）：
 * <ul>
 *   <li>UNTYPED → {@code minecraft:custom}（键名 = API 键；其中
 *       {@code play_one_minute} 在 stats 文件里叫 {@code play_time}，按 vanilla 真实键名重映射）；</li>
 *   <li>BLOCK → {@code minecraft:mined}（子键 = 方块 id）；</li>
 *   <li>ITEM → {@code used}/{@code crafted}/{@code broken}/{@code picked_up}/{@code dropped}；</li>
 *   <li>ENTITY → {@code killed}/{@code killed_by}。</li>
 * </ul>
 *
 * <p>读/写都走 native（{@code mc_stats_get/mc_stats_set}，读-改-写整个 JSON、原子替换，
 * 保留未知分类/键与 DataVersion）。读文件失败（损坏）抛 {@link IllegalStateException}
 * 并带 native 错误文本 —— 不静默返回 0；文件不存在返回 0（Bukkit 语义：没有该统计）。
 */
public final class PlayerStatistics {

    private PlayerStatistics() {
    }

    // ------------------------------------------------------------------ UNTYPED
    /** 读无子键统计（文件不存在/未记录 = 0）。 */
    public static int get(final UUID uuid, final org.bukkit.Statistic statistic) {
        final String[] location = requireUntyped(statistic);
        return read(uuid, location[0], location[1]);
    }

    /** 设置无子键统计（立即原子写回 stats 文件）。 */
    public static void set(final UUID uuid, final org.bukkit.Statistic statistic,
                           final int value) {
        if (statistic == null) {
            throw new IllegalArgumentException("statistic 不能为 null");
        }
        final String[] location = locate(statistic, null);
        write(uuid, location[0], location[1], value);
    }

    public static void increment(final UUID uuid, final org.bukkit.Statistic statistic,
                                 final int amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("amount 不能为负: " + amount);
        }
        add(uuid, statistic, amount);
    }

    public static void decrement(final UUID uuid, final org.bukkit.Statistic statistic,
                                 final int amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("amount 不能为负: " + amount);
        }
        add(uuid, statistic, -amount);
    }

    private static void add(final UUID uuid, final org.bukkit.Statistic statistic,
                            final int delta) {
        final String[] location = requireUntyped(statistic);
        final int current = read(uuid, location[0], location[1]);
        write(uuid, location[0], location[1], Math.max(0, current + delta));
    }

    // ------------------------------------------------------------------ 带子键
    public static int get(final UUID uuid, final org.bukkit.Statistic statistic,
                          final org.bukkit.Material material) {
        final String[] location = locate(statistic, materialKey(material));
        return read(uuid, location[0], location[1]);
    }

    public static void set(final UUID uuid, final org.bukkit.Statistic statistic,
                           final org.bukkit.Material material, final int value) {
        final String[] location = locate(statistic, materialKey(material));
        write(uuid, location[0], location[1], value);
    }

    public static void increment(final UUID uuid, final org.bukkit.Statistic statistic,
                                 final org.bukkit.Material material, final int amount) {
        adjust(uuid, statistic, materialKey(material), amount);
    }

    public static void decrement(final UUID uuid, final org.bukkit.Statistic statistic,
                                 final org.bukkit.Material material, final int amount) {
        adjust(uuid, statistic, materialKey(material), -amount);
    }

    public static int get(final UUID uuid, final org.bukkit.Statistic statistic,
                          final org.bukkit.entity.EntityType entityType) {
        final String[] location = locate(statistic, entityKey(entityType));
        return read(uuid, location[0], location[1]);
    }

    public static void set(final UUID uuid, final org.bukkit.Statistic statistic,
                           final org.bukkit.entity.EntityType entityType, final int value) {
        final String[] location = locate(statistic, entityKey(entityType));
        write(uuid, location[0], location[1], value);
    }

    public static void increment(final UUID uuid, final org.bukkit.Statistic statistic,
                                 final org.bukkit.entity.EntityType entityType,
                                 final int amount) {
        adjust(uuid, statistic, entityKey(entityType), amount);
    }

    public static void decrement(final UUID uuid, final org.bukkit.Statistic statistic,
                                 final org.bukkit.entity.EntityType entityType,
                                 final int amount) {
        adjust(uuid, statistic, entityKey(entityType), -amount);
    }

    private static void adjust(final UUID uuid, final org.bukkit.Statistic statistic,
                               final String subKey, final int delta) {
        final String[] location = locate(statistic, subKey);
        final int current = read(uuid, location[0], location[1]);
        write(uuid, location[0], location[1], Math.max(0, current + delta));
    }

    // ------------------------------------------------------------------ 映射
    /**
     * {@link org.bukkit.Statistic} → {JSON 分类, JSON 键}。
     *
     * @param subKey 子键（方块/物品/实体 id）；UNTYPED 统计必须为 null
     * @throws IllegalArgumentException 类型与子键不匹配（Bukkit 契约）
     */
    static String[] locate(final org.bukkit.Statistic statistic, final String subKey) {
        if (statistic == null) {
            throw new IllegalArgumentException("statistic 不能为 null");
        }
        // 用带命名空间的完整 key（stats JSON 里键名是 minecraft:xxx）
        final String apiKey = statistic.getKey().toString();
        switch (statistic.getType()) {
            case UNTYPED:
                if (subKey != null) {
                    throw new IllegalArgumentException(statistic.name()
                                                               + " 是无子键统计，不接受 material/entityType");
                }
                return new String[] {"minecraft:custom", remapCustomKey(apiKey)};
            case BLOCK:
                if (subKey == null) {
                    throw new IllegalArgumentException(statistic.name()
                                                               + " 是方块统计，需要 material 子键");
                }
                return new String[] {"minecraft:mined", subKey};
            case ITEM:
                if (subKey == null) {
                    throw new IllegalArgumentException(statistic.name()
                                                               + " 是物品统计，需要 material 子键");
                }
                return new String[] {"minecraft:" + itemCategory(statistic), subKey};
            case ENTITY:
                if (subKey == null) {
                    throw new IllegalArgumentException(statistic.name()
                                                               + " 是实体统计，需要 entityType 子键");
                }
                return new String[] {
                        "minecraft:" + (statistic == org.bukkit.Statistic.ENTITY_KILLED_BY
                                                ? "killed_by"
                                                : "killed"),
                        subKey};
            default:
                throw new IllegalArgumentException("未知统计类型：" + statistic);
        }
    }

    /** vanilla stats 文件里的真实键名（与 API 常量名有个别历史重命名）。 */
    static String remapCustomKey(final String apiKey) {
        if ("minecraft:play_one_minute".equals(apiKey)) {
            // API: PLAY_ONE_MINUTE；stats JSON: minecraft:play_time（vanilla 真实文件键）
            return "minecraft:play_time";
        }
        return apiKey;
    }

    private static String itemCategory(final org.bukkit.Statistic statistic) {
        switch (statistic) {
            case BREAK_ITEM:
                return "broken";
            case CRAFT_ITEM:
                return "crafted";
            case DROP:
                return "dropped";
            case PICKUP:
                return "picked_up";
            default:
                return "used";
        }
    }

    private static String[] requireUntyped(final org.bukkit.Statistic statistic) {
        return locate(statistic, null);
    }

    /** Material → vanilla id（Material 名与小写 id 一致；无 NamespacedKey 生成物可用）。 */
    static String materialKey(final org.bukkit.Material material) {
        if (material == null) {
            throw new IllegalArgumentException("material 不能为 null");
        }
        return "minecraft:" + material.name().toLowerCase(Locale.ROOT);
    }

    /** EntityType → vanilla id。 */
    static String entityKey(final org.bukkit.entity.EntityType entityType) {
        if (entityType == null) {
            throw new IllegalArgumentException("entityType 不能为 null");
        }
        return "minecraft:" + entityType.name().toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ native 读写
    private static int read(final UUID uuid, final String category, final String key) {
        final String uuidText = PlayerBans.uuidText(uuid);
        if (uuidText == null) {
            throw new IllegalArgumentException("uuid 不能为 null");
        }
        final int value = NativePlayerData.statsGet(uuidText, category, key);
        if (value < 0) {
            throw new IllegalStateException("读取统计失败（native rc=" + value + "）："
                                                    + NativePlayerData.playerdataLastError());
        }
        return value;
    }

    private static void write(final UUID uuid, final String category, final String key,
                              final int value) {
        final String uuidText = PlayerBans.uuidText(uuid);
        if (uuidText == null) {
            throw new IllegalArgumentException("uuid 不能为 null");
        }
        final int rc = NativePlayerData.statsSet(uuidText, category, key, value);
        if (rc != 0) {
            throw new IllegalStateException("写入统计失败（native rc=" + rc + "）："
                                                    + NativePlayerData.playerdataLastError());
        }
    }

    /** stats 文件路径（诊断）。 */
    public static String statsPath(final UUID uuid) {
        return NativePlayerData.statsPath(PlayerBans.uuidText(uuid));
    }

    /** stats 文件是否存在（诊断）。 */
    public static boolean statsFileExists(final UUID uuid) {
        return NativePlayerData.statsExists(PlayerBans.uuidText(uuid));
    }

    /** 统计条目总数（诊断；-1 = 读取失败）。 */
    public static int statsEntryCount(final UUID uuid) {
        return NativePlayerData.statsCount(PlayerBans.uuidText(uuid));
    }
}
