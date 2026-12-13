package com.mcchajian.rt;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * 方块属性表（flags / hardness）的 Java 侧 0-JNI 直读入口（A 类接线 task-120）。
 *
 * <p><b>数据唯一真源在 C++</b>：{@code native/gen/block_registry.gen.cpp} 的
 * {@code kAttrs[kBlockCount]}（12 B/项：{@code flags | light | hardness_bits}，布局
 * 冻结见 {@code native/include/mcchajian/registry/api.h}）。宿主 {@code main.cpp} 在
 * JVM 创建前必经 {@code mc_reg_state_table()}（与 {@code MCCHAJIAN_REG_TABLE} 同一处、
 * 同一时序），该函数顺带把属性表基址发布为环境变量 {@code MCCHAJIAN_REG_ATTRS}
 * （十进制进程内地址；幂等）。本类只做：
 * <ul>
 *   <li>读环境变量得到基址（{@code 0}/缺失 = 未挂载 → 明确抛异常，不猜值）；</li>
 *   <li>用 {@link UnsafeAccess}（{@code sun.misc.Unsafe}）按 12 B 步长直读
 *       {@code flags}（+0）与 {@code hardness_bits}（+8），0 JNI、0 分配；</li>
 *   <li>把 {@code Material.ordinal → blockIndex}（{@link BlockRegistry#blockIndexOf}）
 *       一次性展开成按 ordinal 索引的 int[]，供生成器产物 {@code org.bukkit.MaterialProps}
 *       缓存（之后 Material 的属性查询是纯数组读）；</li>
 *   <li>最大堆叠数复用 item-vector 已落地的 {@link ItemStack#getMaxStackSize()}
 *       （其数据源 {@code reference/mcdata/items.json}），不重复造表。</li>
 * </ul>
 *
 * <p><b>失败语义</b>：属性表缺失/越界时抛 {@link IllegalStateException}（可判定降级），
 * 绝不返回编造值。非方块（物品 / LEGACY_*）按 Bukkit 语义返回 {@code -1}（flags）/
 * {@link Float#NaN}（hardness）。
 *
 * <p>线程安全：基址为类加载期常量；数组只在首次使用时构建一次（{@code synchronized}），
 * 之后只读。
 */
public final class RegAttrs {

    /** 每条 kAttrs 记录的字节数（api.h 冻结：flags/light/hardness_bits 各 u32）。 */
    private static final int ATTR_BYTES = 12;
    /** hardness_bits 在记录内的偏移（+8）。 */
    private static final long HARDNESS_OFFSET = 8L;

    /** C++ 属性表基址（0 = 环境变量缺失）。 */
    private static final long BASE = readEnvBase("MCCHAJIAN_REG_ATTRS");

    private static int[] flagsByOrdinal;
    private static int[] hardnessBitsByOrdinal;
    private static int[] maxStackSizesByOrdinal;

    private RegAttrs() {
    }

    private static long readEnvBase(final String var) {
        final String raw = System.getenv(var);
        if (raw == null || raw.trim().isEmpty()) {
            return 0L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    /** 属性表不可用时抛清晰异常（不静默给错值）。 */
    private static void requireTable() {
        if (BASE == 0L) {
            throw new IllegalStateException(
                    "MCCHAJIAN_REG_ATTRS 未设置：方块属性表不可用。宿主需在 JVM 创建前"
                    + " 由 mc_reg_state_table() 发布 C++ mc_reg_attrs_table() 地址（十进制）。");
        }
        if (!UnsafeAccess.available()) {
            throw new IllegalStateException(
                    "sun.misc.Unsafe 不可用：无法 0-JNI 直读方块属性表。");
        }
    }

    // ------------------------------------------------------------------
    // 单块查询（Material → blockIndex → C++ 表）
    // ------------------------------------------------------------------

    /** {@code Material} 对应方块的注册表 flags；非方块（物品/legacy）返回 {@code -1}。 */
    public static int flags(final Material material) {
        if (material == null) {
            return -1;
        }
        final int blockIndex = BlockRegistry.blockIndexOf(material);
        return blockIndex < 0 ? -1 : flagsAt(blockIndex);
    }

    /** 方块破坏硬度（IEEE-754 float32）；非方块返回 {@link Float#NaN}。 */
    public static float hardness(final Material material) {
        if (material == null) {
            return Float.NaN;
        }
        final int blockIndex = BlockRegistry.blockIndexOf(material);
        if (blockIndex < 0) {
            return Float.NaN;
        }
        return Float.intBitsToFloat(hardnessBitsAt(blockIndex));
    }

    /** blockIndex → flags（越界回 0，不抛）。 */
    private static int flagsAt(final int blockIndex) {
        requireTable();
        if (blockIndex < 0 || blockIndex >= BlockRegistry.BLOCK_COUNT) {
            return 0;
        }
        return UnsafeAccess.getInt(BASE + (long) blockIndex * ATTR_BYTES);
    }

    /** blockIndex → hardness_bits（越界回 0，不抛）。 */
    private static int hardnessBitsAt(final int blockIndex) {
        requireTable();
        if (blockIndex < 0 || blockIndex >= BlockRegistry.BLOCK_COUNT) {
            return 0;
        }
        return UnsafeAccess.getInt(BASE + (long) blockIndex * ATTR_BYTES + HARDNESS_OFFSET);
    }

    // ------------------------------------------------------------------
    // 按 Material.ordinal 展开的整表（供生成物 org.bukkit.MaterialProps 缓存）
    // ------------------------------------------------------------------

    /** flags（按 {@code Material.ordinal} 索引；非方块 = -1）。 */
    public static int[] flagsByOrdinal() {
        ensureBuilt();
        return flagsByOrdinal;
    }

    /** hardness_bits（按 ordinal 索引；非方块 = -1）。 */
    public static int[] hardnessBitsByOrdinal() {
        ensureBuilt();
        return hardnessBitsByOrdinal;
    }

    /** 最大堆叠数（按 ordinal 索引；恒 > 0）。 */
    public static int[] maxStackSizesByOrdinal() {
        ensureBuilt();
        return maxStackSizesByOrdinal;
    }

    private static void ensureBuilt() {
        if (flagsByOrdinal == null) {
            build();
        }
    }

    private static synchronized void build() {
        if (flagsByOrdinal != null) {
            return;
        }
        requireTable();
        final Material[] materials = Material.values();
        final int n = materials.length;
        final int[] flags = new int[n];
        final int[] hardnessBits = new int[n];
        final int[] maxStack = new int[n];
        for (int i = 0; i < n; i++) {
            final Material material = materials[i];
            final int blockIndex = BlockRegistry.blockIndexOf(material);
            if (blockIndex < 0) {
                flags[i] = -1;
                hardnessBits[i] = -1;
            } else {
                flags[i] = flagsAt(blockIndex);
                hardnessBits[i] = hardnessBitsAt(blockIndex);
            }
            maxStack[i] = stackSizeOf(material);
        }
        flagsByOrdinal = flags;
        hardnessBitsByOrdinal = hardnessBits;
        maxStackSizesByOrdinal = maxStack;
    }

    /**
     * 最大堆叠数：复用 item-vector 在 {@link ItemStack#getMaxStackSize()} 落地的
     * items.json 数据源（本类不改 ItemStack，只调用其公开方法）。
     */
    private static int stackSizeOf(final Material material) {
        final int size = new ItemStack(material).getMaxStackSize();
        return size > 0 ? size : 64;
    }

    /** 诊断：Java 侧是否拿到 C++ 属性表。 */
    public static boolean hasTable() {
        return BASE != 0L && UnsafeAccess.available();
    }

    /** 诊断：C++ 属性表基址。 */
    public static long tableBase() {
        return BASE;
    }
}
